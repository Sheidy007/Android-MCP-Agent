package dev.local.mcpagent;

import android.graphics.Rect;
import android.os.SystemClock;
import android.util.Xml;
import org.json.*;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.*;

/**
 * Compatibility UI backend. Uses only the device's supported ADB shell
 * commands. No custom app_process launch, server, extra privileges, or
 * replay of possibly completed actions. One batch is local to the device.
 */
final class DumpUiBatch {
    private static final int MAX_NODES=3000, MAX_RESULT=220000;
    private static final Pattern BOUNDS=Pattern.compile("\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]");
    private static final Pattern FOREGROUND=Pattern.compile("\\bu\\d+\\s+([A-Za-z0-9_.]+)/");
    private final AdbOperations adb;
    private final BooleanSupplier allowed;
    private Tree cached;
    private long deadline;
    private String lastPackage="";
    private int dumps=0,actions=0;
    private long dumpMs=0;
    DumpUiBatch(AdbOperations adb,BooleanSupplier allowed){this.adb=adb;this.allowed=allowed;}
    private static final class Node{
        JSONObject data;
        boolean hidden;
        Rect bounds;
    }
    private static final class Tree{
        String pkg="";
        Rect window=new Rect();
        final ArrayList<Node> nodes=new ArrayList<>();
        long stamp;
        boolean truncated,verbose;
    }
    private static int number(JSONObject o,String key,int fallback,int lo,int hi)throws IOException{
        int n=o.optInt(key,fallback);
        if(n<lo||n>hi)throw new IOException(key+" out of range");
        return n;
    }
    private void check()throws IOException{
        if(Thread.currentThread().isInterrupted()||!allowed.getAsBoolean())throw new InterruptedIOException("Session stopped, screen locked or inactive");
        if(SystemClock.elapsedRealtime()>=deadline)throw new InterruptedIOException("Batch deadline reached");
    }
    private String command(String s)throws Exception{
        check();AdbOperations.Result r=adb.shell(s);
        if(r.exit!=0||r.truncated)throw new IOException("ADB command failed, exit="+r.exit);
        return r.stdout;
    }
    private static Rect bounds(String value){
        Matcher m=BOUNDS.matcher(value==null?"":value);
        if(!m.matches())return new Rect();
        try{return new Rect(Integer.parseInt(m.group(1)),Integer.parseInt(m.group(2)),Integer.parseInt(m.group(3)),Integer.parseInt(m.group(4)));}
        catch(NumberFormatException e){return new Rect();}
    }
    private static boolean flag(XmlPullParser p,String key){return "true".equals(p.getAttributeValue(null,key));}
    private static String attr(XmlPullParser p,String key){
        String s=p.getAttributeValue(null,key);return s==null?"":s;
    }
    private static String foreground(String output)throws IOException{
        Matcher m=FOREGROUND.matcher(output);
        String result="";while(m.find())result=m.group(1);
        if(result.isEmpty())throw new IOException("Cannot verify foreground activity");
        return result;
    }
    private String currentPackage()throws Exception{
        return foreground(command("dumpsys activity activities | grep 'topResumedActivity=' | tail -1"));
    }
    private static void expect(String expected,String actual)throws IOException{
        if(!expected.isEmpty()&&!expected.equals(actual))throw new IOException("Foreground package changed: "+actual);
    }
    private String guard(String expected)throws Exception{
        String actual=currentPackage();
        String required=expected.isEmpty()?lastPackage:expected;
        if(required.isEmpty())throw new IOException("Specify package or read a snapshot before changing UI");
        expect(required,actual);return actual;
    }
    private Tree capture(boolean verbose)throws Exception{
        check();
        long start=SystemClock.elapsedRealtime();
        String path="/data/local/tmp/mcp_ui_"+Long.toHexString(System.nanoTime())+".xml";
        String xml=command("uiautomator dump "+(verbose?"":"--compressed ")+path+" >/dev/null && cat "+path+"; rc=$?; rm -f "+path+"; exit $rc");
        dumps++;dumpMs+=SystemClock.elapsedRealtime()-start;
        XmlPullParser p=Xml.newPullParser();p.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);
        p.setInput(new StringReader(xml));
        Tree t=new Tree();t.verbose=verbose;
        int rootDepth=-1,hiddenDepth=-1,editableDepth=-1;
        ArrayDeque<Integer> parents=new ArrayDeque<>();
        for(int ev=p.getEventType();ev!=XmlPullParser.END_DOCUMENT;ev=p.next()){
            check();
            if(ev==XmlPullParser.END_TAG&&"node".equals(p.getName())){
                if(p.getDepth()==hiddenDepth)hiddenDepth=-1;
                if(p.getDepth()==editableDepth)editableDepth=-1;
                if(!parents.isEmpty())parents.pop();
                continue;
            }
            if(ev!=XmlPullParser.START_TAG||!"node".equals(p.getName()))continue;
            if(t.nodes.size()>=MAX_NODES){t.truncated=true;break;}
            if(rootDepth<0){rootDepth=p.getDepth();t.pkg=attr(p,"package");t.window=bounds(attr(p,"bounds"));}
            int parent=parents.isEmpty()?-1:parents.peek();
            boolean hidden=hiddenDepth>=0||flag(p,"password");
            if(flag(p,"password")&&hiddenDepth<0)hiddenDepth=p.getDepth();
            boolean editable=attr(p,"class").contains("EditText");
            if(editable&&editableDepth<0)editableDepth=p.getDepth();
            if(hidden){parents.push(-1);continue;}
            JSONObject n=new JSONObject().put("i",t.nodes.size()).put("parent",parent);
            for(String k:new String[]{"resource-id","class","bounds","package","text","content-desc"}){
                if(editableDepth>=0&&(k.equals("text")||k.equals("content-desc")))continue;
                String v=attr(p,k);
                if(!v.isEmpty())n.put(k,v.substring(0,Math.min(3000,v.length())));
            }
            for(String k:new String[]{"clickable","scrollable","focused","selected","checked","checkable","long-clickable"}){
                if(flag(p,k))n.put(k,true);
            }
            if(editable)n.put("editable",true);
            if(!flag(p,"enabled"))n.put("enabled",false);
            Node item=new Node();item.data=n;item.bounds=bounds(attr(p,"bounds"));
            t.nodes.add(item);parents.push(t.nodes.size()-1);
        }
        if(t.pkg.isEmpty()||t.nodes.isEmpty())throw new IOException("No accessible active window");
        t.stamp=SystemClock.elapsedRealtime();cached=t;lastPackage=t.pkg;return t;
    }
    private Tree tree(String pkg,boolean verbose,boolean fresh)throws Exception{
        check();
        Tree t=cached;
        if(fresh||t==null||(verbose&&!t.verbose)||SystemClock.elapsedRealtime()-t.stamp>700){
            t=capture(verbose);
        }
        expect(pkg,t.pkg);lastPackage=t.pkg;return t;
    }
    private static boolean idMatches(String v,String wanted){return v.equals(wanted)||v.endsWith(":id/"+wanted);}
    private static boolean matches(Node n,JSONObject s){
        JSONObject x=n.data;
        if(s.length()==0)return false;
        boolean constrained=false;
        if(s.has("text")){constrained=true;if(!x.optString("text").equals(s.optString("text")))return false;}
        if(s.has("contains")){constrained=true;if(!x.optString("text").toLowerCase(Locale.ROOT).contains(s.optString("contains").toLowerCase(Locale.ROOT)))return false;}
        if(s.has("description")){constrained=true;if(!x.optString("content-desc").equals(s.optString("description")))return false;}
        if(s.has("id")){constrained=true;if(!idMatches(x.optString("resource-id"),s.optString("id")))return false;}
        if(s.has("class")){constrained=true;String c=x.optString("class"),wanted=s.optString("class");if(!c.equals(wanted)&&!c.endsWith("."+wanted))return false;}
        for(String k:new String[]{"clickable","scrollable","editable"})if(s.has(k)){constrained=true;if(x.optBoolean(k)!=s.optBoolean(k))return false;}
        return constrained;
    }
    private Node find(Tree t,JSONObject selector,boolean unique)throws Exception{
        ArrayList<Node> hits=new ArrayList<>();
        for(Node n:t.nodes)if(matches(n,selector))hits.add(n);
        int index=number(selector,"index",0,0,100);
        if(hits.size()<=index)return null;
        if(unique&&!selector.has("index")&&hits.size()>1)throw new IOException("Ambiguous selector; specify index or exact id/text");
        return hits.get(index);
    }
    private Node waitNode(String pkg,JSONObject step,boolean unique)throws Exception{
        JSONObject selector=step.getJSONObject("selector");
        long until=Math.min(deadline,SystemClock.elapsedRealtime()+number(step,"timeout_ms",2500,0,12000));
        do{
            Node n=find(tree(pkg,false,false),selector,unique);
            if(n!=null)return n;
            if(SystemClock.elapsedRealtime()>=until)break;
            cached=null;SystemClock.sleep(100);
        }while(SystemClock.elapsedRealtime()<until);
        throw new IOException("UI selector not found");
    }
    private JSONObject snapshot(Tree t,JSONObject opts)throws Exception{
        int max=number(opts,"max_nodes",350,1,700),textLimit=number(opts,"text_limit",1000,40,3000);
        JSONArray out=new JSONArray();boolean truncated=t.truncated;
        int chars=0;
        for(Node n:t.nodes){
            JSONObject v=n.data;
            if(!opts.optBoolean("include_layout")&&!v.optBoolean("clickable")&&!v.optBoolean("scrollable")&&!v.optBoolean("editable")
                &&v.optString("text").isEmpty()&&v.optString("content-desc").isEmpty()&&v.optString("resource-id").isEmpty())continue;
            JSONObject copy=new JSONObject(v.toString());
            for(String k:new String[]{"text","content-desc"})if(copy.has(k)){
                String s=copy.getString(k);if(s.length()>textLimit)copy.put(k,s.substring(0,textLimit));
            }
            int len=copy.toString().length();
            if(out.length()>=max||chars+len>MAX_RESULT){truncated=true;break;}
            out.put(copy);chars+=len;
        }
        return new JSONObject().put("engine","compressed_batch").put("package",t.pkg).put("window_bounds",t.window.toShortString())
            .put("nodes",out).put("truncated",truncated).put("dump_count",dumps).put("dump_ms",dumpMs);
    }
    private void action(String pkg,String cmd)throws Exception{
        guard(pkg);cached=null;command(cmd);actions++;
    }
    private void click(String pkg,Node n)throws Exception{
        if(!n.data.optBoolean("enabled",true)||n.bounds.isEmpty())throw new IOException("Element disabled or outside screen");
        action(pkg,"input tap "+n.bounds.centerX()+" "+n.bounds.centerY());
    }
    private boolean scroll(String pkg,JSONObject step)throws Exception{
        Tree t=tree(pkg,false,false);
        JSONObject sel=step.optJSONObject("selector");
        if(sel==null)sel=new JSONObject().put("scrollable",true);
        Node n=find(t,sel,true);
        if(n==null||!n.data.optBoolean("scrollable")||n.bounds.width()<30||n.bounds.height()<80)return false;
        Rect r=n.bounds;
        int top=r.top+r.height()/5,bottom=r.bottom-r.height()/5,x=r.centerX();
        String dir=step.optString("direction","forward");
        if(!dir.equals("forward")&&!dir.equals("backward"))throw new IOException("Invalid scroll direction");
        if(dir.equals("backward")){int temp=top;top=bottom;bottom=temp;}
        action(pkg,"input swipe "+x+" "+bottom+" "+x+" "+top+" 220");return true;
    }
    private JSONObject collect(String pkg,JSONObject step)throws Exception{
        int pages=number(step,"pages",5,1,15),settle=number(step,"settle_ms",250,50,2000);
        JSONArray out=new JSONArray();String prior="",reason="page_limit";int size=0;
        for(int i=0;i<pages;i++){
            Tree t=tree(pkg,false,i!=0);
            JSONObject snap=snapshot(t,step);String signature=snap.getJSONArray("nodes").toString();
            if(i>0&&signature.equals(prior)){reason="unchanged";break;}
            int len=snap.toString().length();if(size+len>MAX_RESULT){reason="output_limit";break;}
            out.put(snap);size+=len;prior=signature;
            if(i+1==pages)break;
            if(!scroll(pkg,step)){reason="no_scrollable";break;}
            SystemClock.sleep(settle);
        }
        return new JSONObject().put("pages",out).put("page_count",out.length()).put("stop_reason",reason);
    }
    JSONObject run(JSONObject req)throws Exception{
        long start=SystemClock.elapsedRealtime();deadline=start+number(req,"max_ms",45000,1000,80000);
        JSONArray steps=req.getJSONArray("steps");
        if(steps.length()<1||steps.length()>40)throw new IOException("Provide 1–40 steps");
        String pkg=req.optString("package","");boolean readOnly=req.optBoolean("read_only");
        JSONArray results=new JSONArray();int completed=0,size=0;String error=null;
        for(int i=0;i<steps.length();i++){
            try{
                check();JSONObject s=steps.getJSONObject(i);
                String op=s.getString("op"),p=s.optString("package",pkg);
                if(readOnly&&!Set.of("snapshot","find","wait","sleep").contains(op))throw new IOException("Input not authorized");
                JSONObject result=new JSONObject().put("step",i).put("op",op);
                boolean mutate=false;
                switch(op){
                    case "snapshot":result.put("data",snapshot(tree(p,s.optBoolean("include_layout"),true),s));break;
                    case "find":case "wait":result.put("data",waitNode(p,s,false).data);break;
                    case "click":click(p,waitNode(p,s,true));mutate=true;result.put("accepted",true);break;
                    case "tap":{
                        int x=s.getInt("x"),y=s.getInt("y");
                        if(x<0||y<0||x>10000||y>10000)throw new IOException("Invalid pixel coordinates");
                        if(cached!=null&&!cached.window.isEmpty()&&!cached.window.contains(x,y))throw new IOException("Tap outside window");
                        action(p,"input tap "+x+" "+y);mutate=true;result.put("accepted",true);break;
                    }
                    case "back":case "home":action(p,"input keyevent "+(op.equals("back")?"4":"3"));mutate=true;result.put("accepted",true);break;
                    case "scroll":if(!scroll(p,s))throw new IOException("Scrollable element not found");mutate=true;result.put("accepted",true);break;
                    case "collect":result.put("data",collect(p,s));break;
                    case "sleep":SystemClock.sleep(number(s,"ms",200,0,2000));break;
                    case "set_text":throw new IOException("Unicode set_text unavailable in compressed_batch; do not replay via share intent");
                    default:throw new IOException("Unsupported operation: "+op);
                }
                completed++;size+=result.toString().length();
                if(size>MAX_RESULT){error="Output limit after completed step "+i;break;}
                results.put(result);
                if(mutate)SystemClock.sleep(number(s,"settle_ms",120,0,2000));
            }catch(Exception e){
                String m=e.getMessage();error=e.getClass().getSimpleName()+(m==null?"":": "+m.substring(0,Math.min(240,m.length())));break;
            }
        }
        JSONObject response=new JSONObject().put("ok",error==null).put("engine","compressed_batch")
            .put("completed",completed).put("results",results).put("elapsed_ms",SystemClock.elapsedRealtime()-start)
            .put("dump_count",dumps).put("dump_ms",dumpMs).put("actions",actions);
        if(error!=null)response.put("error",error);
        return response;
    }
}

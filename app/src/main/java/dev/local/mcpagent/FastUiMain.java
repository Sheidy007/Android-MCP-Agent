package dev.local.mcpagent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.UiAutomation;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityEvent;
import org.json.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.security.MessageDigest;

/**
 * ADB-shell UI worker. Runs under app_process over the existing ADB stream,
 * not as an AccessibilityService, web server, or background application.
 * All output is returned on the same stream; no UI data is persisted.
 */
public final class FastUiMain {
    private static final String PREFIX="MCPUI:";
    private static final int WALK_LIMIT=2400, OUTPUT_LIMIT=480000;
    private final UiAutomation ui;
    // Only a counter is kept by the asynchronous event callback. Screen text
    // is collected on demand, not recorded or pushed in the background.
    private final Object changeLock=new Object();
    private long eventSeq=0,lastStructuralMs=0;
    private JSONObject observation;
    private String observationKey="",observationId="";
    private long observedSeq=-1;
    FastUiMain(UiAutomation ui){
        this.ui=ui;
        ui.setOnAccessibilityEventListener(event->{
            int type=event.getEventType();
            if(type==AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED||
                type==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED||
                type==AccessibilityEvent.TYPE_WINDOWS_CHANGED||
                type==AccessibilityEvent.TYPE_VIEW_SCROLLED||
                type==AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED||
                type==AccessibilityEvent.TYPE_VIEW_FOCUSED||
                type==AccessibilityEvent.TYPE_VIEW_SELECTED||
                type==AccessibilityEvent.TYPE_VIEW_CLICKED){
                synchronized(changeLock){
                    eventSeq++;
                    if(type==AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED||
                        type==AccessibilityEvent.TYPE_WINDOWS_CHANGED||
                        type==AccessibilityEvent.TYPE_VIEW_SCROLLED){
                        lastStructuralMs=SystemClock.uptimeMillis();
                    }
                    changeLock.notifyAll();
                }
            }
        });
    }
    private long revision(){synchronized(changeLock){return eventSeq;}}
    private boolean awaitChange(long after,long until)throws InterruptedIOException{
        synchronized(changeLock){
            while(eventSeq==after){
                long remaining=until-SystemClock.uptimeMillis();
                if(remaining<=0)return false;
                try{changeLock.wait(remaining);}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException("UI wait interrupted");}
            }
            return true;
        }
    }
    /**
     * Wait for a short structural quiet interval, not just the first event.
     * Content-only churn (video, clocks, counters) cannot extend the budget.
     * Explicit settle_ms remains an exact user-controlled delay.
     */
    private void settle(JSONObject step,long before,long deadline,int fallback)throws Exception{
        if(step.has("settle_ms")){
            SystemClock.sleep(Math.min(bounded(step,"settle_ms",fallback,0,2000),Math.max(0,deadline-SystemClock.uptimeMillis())));
            return;
        }
        long start=SystemClock.uptimeMillis(),end=Math.min(deadline,start+Math.max(fallback,350));
        synchronized(changeLock){
            for(;;){
                long now=SystemClock.uptimeMillis();
                boolean changed=eventSeq!=before;
                long quietUntil=lastStructuralMs>=start-50?lastStructuralMs+100:start+70;
                long minUntil=start+(changed?70:Math.min(fallback,100));
                long readyAt=Math.max(quietUntil,minUntil);
                if(now>=end||now>=readyAt)return;
                try{changeLock.wait(Math.max(1,Math.min(end,readyAt)-now));}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException("UI settle interrupted");}
            }
        }
    }
    public static void main(String[] args){
        // app_process does not initialize the application main Looper.
        // Android 15 AccessibilityInteractionClient constructs a Handler
        // using Looper.getMainLooper() even on the UiAutomation callback thread.
        // Without this initialization the callback dies with NPE (exit 137).
        try{
            if(Looper.getMainLooper()==null)Looper.prepareMainLooper();
            Thread commandThread=new Thread(()->serve(),"MCP-UI-Commands");
            commandThread.start();
            // Keep the real main looper dispatching while shell stdin blocks
            // on the separate command thread. The worker exits on EOF.
            Looper.loop();
        }catch(Throwable e){
            try{emit(error("UI main looper: "+safeError(e)));}catch(Exception ignored){}
            System.exit(1);
        }
    }
    private static void serve(){
        HandlerThread thread=new HandlerThread("MCP-UI");thread.start();
        UiAutomation ui=null;
        try {
            ui=connectAutomation(thread.getLooper());
            FastUiMain engine=new FastUiMain(ui);
            emit(new JSONObject().put("ok",true).put("engine","persistent_uiautomation").put("protocol",1));
            BufferedReader in=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
            for(String line;(line=in.readLine())!=null;){
                if(line.length()>100000){emit(error("Request too large"));continue;}
                JSONObject response;
                try{response=engine.run(new JSONObject(line));}
                catch(Exception e){response=error(safeError(e));}
                emit(response);
            }
        }catch(Throwable e){
            try{emit(error("UiAutomation startup: "+safeError(e)));}catch(Exception ignored){}
        }finally{
            if(ui!=null)try{UiAutomation.class.getMethod("disconnect").invoke(ui);}catch(Exception ignored){}
            thread.quitSafely();
        }
        System.exit(0);
    }
    static UiAutomation connectAutomation(Looper looper)throws Exception{
        Class<?> connectionType=Class.forName("android.app.IUiAutomationConnection");
        Object connection=Class.forName("android.app.UiAutomationConnection").getDeclaredConstructor().newInstance();
        UiAutomation ui=(UiAutomation)UiAutomation.class.getConstructor(Looper.class,connectionType).newInstance(looper,connection);
        UiAutomation.class.getMethod("connect",int.class).invoke(ui,UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        AccessibilityServiceInfo info=ui.getServiceInfo();
        if(info!=null){info.flags|=AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;ui.setServiceInfo(info);}
        return ui;
    }
    private static void emit(JSONObject o){System.out.println(PREFIX+o.toString());System.out.flush();}
    private static JSONObject error(String message){try{return new JSONObject().put("ok",false).put("error",message);}catch(Exception e){return new JSONObject();}}
    private static String safeError(Throwable e){
        Throwable t=e instanceof java.lang.reflect.InvocationTargetException&&e.getCause()!=null?e.getCause():e;
        String m=t.getMessage();return t.getClass().getSimpleName()+(m==null?"":": "+m.substring(0,Math.min(180,m.length())));
    }
    private static void checkTime(long deadline)throws IOException{if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("Batch interrupted");if(SystemClock.uptimeMillis()>=deadline)throw new IOException("Batch deadline reached");}
    private static String str(CharSequence c){return c==null?"":c.toString();}
    private static String limit(String s,int n){return s.length()<=n?s:s.substring(0,n);}
    private static int bounded(JSONObject j,String key,int fallback,int min,int max)throws JSONException{
        int x=j.optInt(key,fallback);if(x<min||x>max)throw new JSONException(key+" out of range");return x;
    }
    private AccessibilityNodeInfo root(String pkg,long deadline)throws Exception{
        // The connection callback can precede the first accessible window.
        // Wait briefly for the root instead of treating that race as a crash.
        long until=Math.min(deadline,SystemClock.uptimeMillis()+2000);
        AccessibilityNodeInfo r;
        do{
            checkTime(deadline);
            r=ui.getRootInActiveWindow();
            if(r!=null)break;
            long remaining=until-SystemClock.uptimeMillis();
            if(remaining<=0)throw new IOException("No active window");
            SystemClock.sleep(Math.min(50,remaining));
        }while(true);
        String actual=str(r.getPackageName());
        if(!pkg.isEmpty()&&!pkg.equals(actual)){r.recycle();throw new IOException("Unexpected active package: "+actual);}
        return r;
    }
    private static String digest(String value){
        try{
            byte[] b=MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder s=new StringBuilder(24);
            final String hex="0123456789abcdef";
            for(int i=0;i<12;i++){s.append(hex.charAt((b[i]>>>4)&15));s.append(hex.charAt(b[i]&15));}
            return s.toString();
        }catch(Exception e){throw new IllegalStateException(e);}
    }
    // Semantic reference: no editable/password contents, no absolute node index.
    // Identical semantic elements intentionally share a reference; live lookup
    // rejects ambiguity instead of selecting the first matching element.
    private static String nodeRef(AccessibilityNodeInfo n){
        String t=n.isEditable()||n.isPassword()?"":str(n.getText());
        String d=n.isEditable()||n.isPassword()?"":str(n.getContentDescription());
        return digest(str(n.getPackageName())+"\u001f"+n.getWindowId()+"\u001f"+str(n.getViewIdResourceName())+
            "\u001f"+str(n.getClassName())+"\u001f"+t+"\u001f"+d+"\u001f"+n.isEditable());
    }
    private static boolean matches(AccessibilityNodeInfo n,JSONObject sel){
        if(n.isPassword()||!n.isVisibleToUser())return false;
        if(sel.has("ref")&&!nodeRef(n).equals(sel.optString("ref")))return false;
        String id=str(n.getViewIdResourceName()),text=n.isEditable()?"":str(n.getText()),desc=n.isEditable()?"":str(n.getContentDescription()),cls=str(n.getClassName());
        if(sel.has("text")&&!text.equals(sel.optString("text")))return false;
        if(sel.has("contains")&&!text.toLowerCase(Locale.ROOT).contains(sel.optString("contains").toLowerCase(Locale.ROOT)))return false;
        if(sel.has("description")&&!desc.equals(sel.optString("description")))return false;
        if(sel.has("id")){String target=sel.optString("id");if(!id.equals(target)&&!id.endsWith(":id/"+target))return false;}
        if(sel.has("class")&&!cls.equals(sel.optString("class"))&&!cls.endsWith("."+sel.optString("class")))return false;
        if(sel.has("clickable")&&n.isClickable()!=sel.optBoolean("clickable"))return false;
        if(sel.has("scrollable")&&n.isScrollable()!=sel.optBoolean("scrollable"))return false;
        if(sel.has("editable")&&n.isEditable()!=sel.optBoolean("editable"))return false;
        return sel.has("ref")||sel.has("text")||sel.has("contains")||sel.has("description")||sel.has("id")||sel.has("class")||sel.has("clickable")||sel.has("scrollable")||sel.has("editable");
    }
    private static JSONObject node(AccessibilityNodeInfo n,int index,int parent,int textLimit)throws Exception{
        Rect b=new Rect();n.getBoundsInScreen(b);
        JSONObject o=new JSONObject().put("i",index).put("parent",parent).put("ref",nodeRef(n)).put("bounds","["+b.left+","+b.top+"]["+b.right+","+b.bottom+"]");
        String id=str(n.getViewIdResourceName()),cls=str(n.getClassName());
        if(!id.isEmpty())o.put("resource-id",id);
        if(!cls.isEmpty())o.put("class",cls);
        if(n.isClickable())o.put("clickable",true);
        if(n.isScrollable())o.put("scrollable",true);
        if(n.isEditable())o.put("editable",true);
        if(n.isFocused())o.put("focused",true);
        if(n.isSelected())o.put("selected",true);
        if(n.isCheckable())o.put("checked",n.isChecked());
        if(!n.isEnabled())o.put("enabled",false);
        if(!n.isPassword()&&!n.isEditable()){
            String t=str(n.getText()),d=str(n.getContentDescription());
            if(!t.isEmpty())o.put("text",limit(t,textLimit));
            if(!d.isEmpty())o.put("content-desc",limit(d,textLimit));
        }
        return o;
    }
    private static final class Entry{
        final AccessibilityNodeInfo n;final int parent;
        Entry(AccessibilityNodeInfo n,int parent){this.n=n;this.parent=parent;}
    }
    private JSONObject snapshot(String pkg,JSONObject opts,long deadline)throws Exception{
        long start=SystemClock.uptimeMillis();
        int max=bounded(opts,"max_nodes",350,1,700),textMax=bounded(opts,"text_limit",1000,40,3000);
        boolean layout=opts.optBoolean("include_layout",false);
        AccessibilityNodeInfo r=root(pkg,deadline);
        String actual=str(r.getPackageName());Rect window=new Rect();r.getBoundsInScreen(window);
        ArrayDeque<Entry> q=new ArrayDeque<>();q.push(new Entry(r,-1));
        JSONArray nodes=new JSONArray();int visited=0,chars=0;boolean truncated=false;long before=revision();
        try{
            while(!q.isEmpty()){
                checkTime(deadline);
                if(visited++>=WALK_LIMIT||nodes.length()>=max||chars>OUTPUT_LIMIT/2){truncated=true;break;}
                Entry e=q.pop();AccessibilityNodeInfo n=e.n;int parent=e.parent;
                try{
                    if(n.isPassword()||!n.isVisibleToUser())continue;
                    boolean useful=layout||n.isEditable()||n.isClickable()||n.isScrollable()||
                        !str(n.getText()).isEmpty()||!str(n.getContentDescription()).isEmpty()||!str(n.getViewIdResourceName()).isEmpty();
                    if(useful){
                        JSONObject item=node(n,nodes.length(),parent,textMax);parent=nodes.length();
                        chars+=item.toString().length();nodes.put(item);
                    }
                    for(int i=n.getChildCount()-1;i>=0;i--){AccessibilityNodeInfo c=n.getChild(i);if(c!=null)q.push(new Entry(c,parent));}
                }finally{n.recycle();}
            }
        }finally{while(!q.isEmpty())q.pop().n.recycle();}
        return new JSONObject().put("package",actual).put("window_bounds","["+window.left+","+window.top+"]["+window.right+","+window.bottom+"]")
            .put("nodes",nodes).put("visited",visited).put("truncated",truncated).put("changed_during_read",revision()!=before).put("elapsed_ms",SystemClock.uptimeMillis()-start);
    }
    private AccessibilityNodeInfo findOnce(String pkg,JSONObject sel,long deadline)throws Exception{
        AccessibilityNodeInfo r=root(pkg,deadline);
        ArrayDeque<AccessibilityNodeInfo> q=new ArrayDeque<>();q.push(r);
        int wanted=bounded(sel,"index",0,0,100),match=0,visited=0;
        boolean uniqueRef=sel.has("ref");AccessibilityNodeInfo refHit=null;
        if(uniqueRef&&wanted!=0){r.recycle();throw new IOException("ref cannot be combined with nonzero index");}
        try{
            // Fully qualified resource IDs have a native lookup path. Only
            // use a unique refreshed result; ambiguous matches retain DFS order.
            String id=sel.optString("id","");
            if(!uniqueRef&&wanted==0&&id.contains(":id/")){
                List<AccessibilityNodeInfo> nativeHits=r.findAccessibilityNodeInfosByViewId(id);
                if(nativeHits!=null){
                    AccessibilityNodeInfo unique=null;int count=0;
                    try{
                        for(AccessibilityNodeInfo hit:nativeHits){
                            if(hit.refresh()&&matches(hit,sel)&&
                               (pkg.isEmpty()||pkg.equals(str(hit.getPackageName())))){unique=hit;count++;}
                        }
                        if(count==1)return AccessibilityNodeInfo.obtain(unique);
                    }finally{for(AccessibilityNodeInfo hit:nativeHits)hit.recycle();}
                }
            }
            while(!q.isEmpty()&&visited++<WALK_LIMIT){
                checkTime(deadline);AccessibilityNodeInfo n=q.pop();boolean keep=false;
                try{
                    if(n.isPassword()||!n.isVisibleToUser())continue;
                    if(matches(n,sel)){
                        if(uniqueRef){
                            if(refHit!=null)throw new IOException("Ambiguous UI ref; use a more specific selector");
                            refHit=AccessibilityNodeInfo.obtain(n);
                        }else if(match++==wanted){keep=true;return n;}
                    }
                    for(int i=n.getChildCount()-1;i>=0;i--){AccessibilityNodeInfo c=n.getChild(i);if(c!=null)q.push(c);}
                }finally{if(!keep)n.recycle();}
            }
            if(uniqueRef){
                if(!q.isEmpty())throw new IOException("UI ref uniqueness not verified within traversal limit");
                if(refHit!=null&&refHit.refresh()&&matches(refHit,sel)){
                    AccessibilityNodeInfo result=refHit;refHit=null;return result;
                }
            }
            return null;
        }finally{if(refHit!=null)refHit.recycle();while(!q.isEmpty())q.pop().recycle();}
    }
    private AccessibilityNodeInfo waitFind(String pkg,JSONObject selector,int timeout,long deadline)throws Exception{
        long stop=Math.min(deadline,SystemClock.uptimeMillis()+timeout);
        do{
            checkTime(deadline);long before=revision();AccessibilityNodeInfo n;
            try{n=findOnce(pkg,selector,deadline);}
            catch(IOException e){if(timeout==0)throw e;n=null;}
            if(n!=null)return n;
            if(SystemClock.uptimeMillis()>=stop)break;
            awaitChange(before,Math.min(stop,SystemClock.uptimeMillis()+100));
        }while(true);
        throw new IOException("UI selector not found before timeout");
    }
    private static boolean clickNode(AccessibilityNodeInfo source){
        AccessibilityNodeInfo n=AccessibilityNodeInfo.obtain(source);
        try{
            for(int i=0;i<12&&n!=null;i++){
                if(n.isEnabled()&&!n.isPassword()&&n.isClickable()&&n.performAction(AccessibilityNodeInfo.ACTION_CLICK))return true;
                AccessibilityNodeInfo parent=n.getParent();n.recycle();n=parent;
            }
            return false;
        }finally{if(n!=null)n.recycle();}
    }
    private boolean tap(int x,int y){
        long down=SystemClock.uptimeMillis();
        MotionEvent a=MotionEvent.obtain(down,down,MotionEvent.ACTION_DOWN,x,y,0);
        MotionEvent b=MotionEvent.obtain(down,down+20,MotionEvent.ACTION_UP,x,y,0);
        a.setSource(InputDevice.SOURCE_TOUCHSCREEN);b.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try{return ui.injectInputEvent(a,true)&&ui.injectInputEvent(b,true);}finally{a.recycle();b.recycle();}
    }
    private boolean click(AccessibilityNodeInfo n){
        if(!n.refresh()||!n.isVisibleToUser()||!n.isEnabled()||n.isPassword())return false;
        if(clickNode(n))return true;
        Rect b=new Rect();n.getBoundsInScreen(b);return !b.isEmpty()&&tap(b.centerX(),b.centerY());
    }
    private boolean scroll(String pkg,JSONObject selector,String direction,long deadline)throws Exception{
        int action="backward".equals(direction)?AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD:AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
        AccessibilityNodeInfo n;
        if(selector!=null){n=waitFind(pkg,selector,500,deadline);}
        else{n=findOnce(pkg,new JSONObject().put("scrollable",true),deadline);}
        if(n==null)return false;
        try{return n.refresh()&&n.isVisibleToUser()&&n.isEnabled()&&n.performAction(action);}finally{n.recycle();}
    }
    private boolean overlappingScroll(String pkg,JSONObject selector,String direction,long deadline)throws Exception{
        if(selector==null)throw new IOException("Overlap scrolling requires a specific scrollable selector");
        AccessibilityNodeInfo n=waitFind(pkg,selector,500,deadline);
        Rect b=new Rect();
        try{
            if(!n.refresh()||!n.isVisibleToUser()||!n.isEnabled()||!n.isScrollable())return false;
            n.getBoundsInScreen(b);
        }finally{n.recycle();}
        AccessibilityNodeInfo r=root(pkg,deadline);Rect window=new Rect();
        try{r.getBoundsInScreen(window);}finally{r.recycle();}
        if(!b.intersect(window)||b.height()<160||b.width()<80)return false;
        int x=b.centerX();
        int top=b.top+(int)(b.height()*0.22),bottom=b.top+(int)(b.height()*0.78);
        int y1="forward".equals(direction)?bottom:top,y2="forward".equals(direction)?top:bottom;
        long down=SystemClock.uptimeMillis();
        boolean pressed=false;
        try{
            for(int i=0;i<=8;i++){
                checkTime(deadline);
                if(i>0)SystemClock.sleep(28);
                int action=i==0?MotionEvent.ACTION_DOWN:i==8?MotionEvent.ACTION_UP:MotionEvent.ACTION_MOVE;
                float y=y1+(y2-y1)*(i/8f);
                MotionEvent event=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0);
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                boolean ok;
                try{ok=ui.injectInputEvent(event,true);}finally{event.recycle();}
                if(!ok)throw new IOException("Scroll gesture rejected; inspect before retrying");
                pressed=i<8;
            }
            return true;
        }finally{
            if(pressed){
                MotionEvent cancel=MotionEvent.obtain(down,SystemClock.uptimeMillis(),MotionEvent.ACTION_CANCEL,x,y2,0);
                cancel.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                try{ui.injectInputEvent(cancel,true);}finally{cancel.recycle();}
            }
        }
    }
    private JSONObject collect(String pkg,JSONObject step,long deadline)throws Exception{
        int pages=bounded(step,"pages",5,1,15),settle=bounded(step,"settle_ms",250,0,2000);
        String dir=step.optString("direction","forward");
        String mode=step.optString("scroll_mode","accessibility");
        if(!dir.equals("forward")&&!dir.equals("backward"))throw new IOException("Invalid scroll direction");
        if(!mode.equals("accessibility")&&!mode.equals("overlap"))throw new IOException("Invalid scroll mode");
        JSONArray out=new JSONArray();String last=null;int chars=0,scrolls=0;String reason="page_limit";
        boolean truncated=false;
        // Preserve partial pages on errors and pin the original package even
        // when the caller omitted a package guard.
        String guard=pkg;
        for(int i=0;i<pages;i++){
            try{
                JSONObject snap=snapshot(guard,step,deadline);
                if(guard.isEmpty())guard=snap.getString("package");
                String sig=snap.getJSONArray("nodes").toString();
                if(sig.equals(last)){
                    // A scroll can be accepted before the next layout arrives.
                    // Re-read, never repeat the gesture merely because of lag.
                    SystemClock.sleep(Math.min(180,Math.max(0,deadline-SystemClock.uptimeMillis())));
                    snap=snapshot(guard,step,deadline);sig=snap.getJSONArray("nodes").toString();
                    if(sig.equals(last)){reason="unchanged_after_recheck";break;}
                }
                if(chars+snap.toString().length()>OUTPUT_LIMIT/2){reason="output_limit";break;}
                out.put(snap);chars+=snap.toString().length();last=sig;
                truncated|=snap.optBoolean("truncated");
                if(i+1>=pages)break;
                long before=revision();
                boolean moved=mode.equals("overlap")?overlappingScroll(guard,step.optJSONObject("selector"),dir,deadline):
                    scroll(guard,step.optJSONObject("selector"),dir,deadline);
                if(!moved){reason="end_or_scroll_rejected";break;}
                scrolls++;settle(step,before,deadline,settle);
            }catch(Exception e){
                reason="interrupted: "+safeError(e);break;
            }
        }
        JSONObject result=new JSONObject().put("pages",out).put("stop_reason",reason).put("page_count",out.length())
            .put("scrolls",scrolls).put("scroll_mode",mode).put("truncated",truncated||!reason.equals("end_or_scroll_rejected"))
            .put("coverage","not_verified").put("package",guard);
        if(step.has("row_id")){
            String rowId=step.getString("row_id");
            if(rowId.isEmpty()||rowId.length()>200)throw new IOException("Invalid row_id");
            LinkedHashMap<String,JSONObject> unique=new LinkedHashMap<>();
            int total=0;boolean limited=false;int extra=0;
            for(int p=0;p<out.length();p++){
                JSONArray nodes=out.getJSONObject(p).getJSONArray("nodes");
                for(int i=0;i<nodes.length();i++){
                    JSONObject row=nodes.getJSONObject(i);
                    String id=row.optString("resource-id");
                    if(!id.equals(rowId)&&!id.endsWith(":id/"+rowId))continue;
                    JSONArray content=new JSONArray();Set<Integer> descendants=new HashSet<>();
                    descendants.add(row.getInt("i"));
                    for(int j=i;j<nodes.length();j++){
                        JSONObject node=nodes.getJSONObject(j);
                        if(j!=i&&!descendants.contains(node.optInt("parent",-1)))break;
                        descendants.add(node.getInt("i"));
                        JSONObject clean=new JSONObject();
                        for(String k:new String[]{"resource-id","class","text","content-desc","checked","selected","editable"})if(node.has(k))clean.put(k,node.get(k));
                        content.put(clean);
                    }
                    if(content.length()==0)continue;
                    String key=digest(content.toString());total++;
                    JSONObject old=unique.get(key);
                    if(old!=null)old.put("seen",old.optInt("seen",1)+1);
                    else if(unique.size()<200&&extra+content.toString().length()<60000){
                        JSONObject entry=new JSONObject().put("key",key).put("first_page",p).put("first_node",i).put("seen",1).put("content",content);
                        unique.put(key,entry);extra+=entry.toString().length();
                    }else limited=true;
                }
            }
            JSONArray rows=new JSONArray();for(JSONObject item:unique.values())rows.put(item);
            result.put("unique_rows",rows).put("row_occurrences",total).put("dedup_limited",limited)
                .put("dedup_note","Exact visible row content only; distinct identical or partially clipped rows may merge or differ. Raw pages retained.");
        }
        return result;
    }
    /**
     * Request-driven delta stream. Only the last bounded, redacted observation
     * is kept in process memory. IDs are scoped to this worker and view options.
     * Never use a previous tree to perform a UI action.
     */
    private JSONObject observe(String pkg,JSONObject opts,long deadline)throws Exception{
        String since=opts.optString("since","");
        int wait=bounded(opts,"wait_ms",0,0,3000);
        String key=pkg+"|"+bounded(opts,"max_nodes",350,1,700)+"|"+
            bounded(opts,"text_limit",1000,40,3000)+"|"+opts.optBoolean("include_layout",false);
        boolean base=observation!=null&&!since.isEmpty()&&since.equals(observationId)&&key.equals(observationKey);
        if(base&&wait>0&&revision()==observedSeq){
            awaitChange(observedSeq,Math.min(deadline,SystemClock.uptimeMillis()+wait));
        }
        // Always reread the current window; the event counter is only a wait
        // hint, never an authority for a cached window or input decision.
        long before=revision();
        JSONObject fresh=snapshot(pkg,opts,deadline);
        JSONArray current=fresh.getJSONArray("nodes");
        String id=UUID.randomUUID().toString();
        JSONObject full=new JSONObject(fresh.toString()).put("mode","full")
            .put("observation_id",id).put("event_seq",before).put("node_count",current.length());
        JSONObject answer=full;
        if(base&&observation.optString("package").equals(fresh.optString("package"))&&
            observation.optString("window_bounds").equals(fresh.optString("window_bounds"))&&
            !observation.optBoolean("truncated")&&!fresh.optBoolean("truncated")){
            JSONArray prior=observation.getJSONArray("nodes"),upsert=new JSONArray(),removed=new JSONArray();
            for(int i=0;i<current.length();i++){
                JSONObject n=current.getJSONObject(i);
                if(i>=prior.length()||!prior.getJSONObject(i).toString().equals(n.toString()))upsert.put(n);
            }
            for(int i=current.length();i<prior.length();i++)removed.put(i);
            JSONObject delta=new JSONObject().put("mode","delta").put("base_id",observationId)
                .put("observation_id",id).put("event_seq",before)
                .put("package",fresh.getString("package")).put("window_bounds",fresh.getString("window_bounds"))
                .put("node_count",current.length()).put("upsert",upsert).put("removed",removed)
                .put("unchanged",upsert.length()==0&&removed.length()==0)
                .put("truncated",false).put("elapsed_ms",fresh.optLong("elapsed_ms"));
            delta.put("changed_during_read",fresh.optBoolean("changed_during_read"));
            if(delta.toString().length()<full.toString().length())answer=delta;
        }
        observation=fresh;observationId=id;observationKey=key;observedSeq=before;
        return answer;
    }
    JSONObject run(JSONObject req)throws Exception{
        long start=SystemClock.uptimeMillis(),deadline=start+bounded(req,"max_ms",45000,1000,80000);
        String pkg=req.optString("package","");
        JSONArray steps=req.optJSONArray("steps");
        if(steps==null||steps.length()==0||steps.length()>40)throw new IOException("Provide 1–40 steps");
        boolean readOnly=req.optBoolean("read_only",false);
        JSONArray results=new JSONArray();String error=null;int completed=0,output=0;
        for(int i=0;i<steps.length();i++){
            try{
                checkTime(deadline);long before=revision();
                JSONObject s=steps.getJSONObject(i);String op=s.getString("op"),guard=s.optString("package",pkg);
                JSONObject result=new JSONObject().put("step",i).put("op",op);
                if(readOnly&&!Set.of("snapshot","observe","find","wait").contains(op))throw new IOException("Input not authorized");
                switch(op){
                    case "snapshot":result.put("data",snapshot(guard,s,deadline));break;
                    case "observe":result.put("data",observe(guard,s,deadline));break;
                    case "find":case "wait":{
                        JSONObject sel=s.getJSONObject("selector");
                        AccessibilityNodeInfo n=waitFind(guard,sel,bounded(s,"timeout_ms",op.equals("wait")?3000:0,0,12000),deadline);
                        try{result.put("data",node(n,0,-1,1000));}finally{n.recycle();}break;
                    }
                    case "click":{
                        AccessibilityNodeInfo n=waitFind(guard,s.getJSONObject("selector"),bounded(s,"timeout_ms",2500,0,12000),deadline);
                        try{if(!n.refresh()||!matches(n,s.getJSONObject("selector"))||!click(n))throw new IOException("Click rejected or stale selector");result.put("accepted",true);}finally{n.recycle();}break;
                    }
                    case "set_text":{
                        String value=s.getString("value");if(value.length()>8000)throw new IOException("Text too long");
                        AccessibilityNodeInfo n;
                        if(s.has("selector"))n=waitFind(guard,s.getJSONObject("selector"),bounded(s,"timeout_ms",2500,0,12000),deadline);
                        else{
                            AccessibilityNodeInfo r=root(guard,deadline);
                            try{n=r.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);}finally{r.recycle();}
                        }
                        if(n==null)throw new IOException("No focused input");
                        try{
                            if(!n.refresh()||!n.isVisibleToUser()||n.isPassword()||!n.isEditable()||!n.isEnabled())throw new IOException("Field is not a normal editable field");
                            Bundle b=new Bundle();b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,value);
                            if(!n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,b))throw new IOException("App rejected Unicode set_text");
                            result.put("accepted",true).put("characters",value.length());
                        }finally{n.recycle();}break;
                    }
                    case "tap":{
                        AccessibilityNodeInfo r=root(guard,deadline);Rect bounds=new Rect();
                        try{r.getBoundsInScreen(bounds);}finally{r.recycle();}
                        int x=s.getInt("x"),y=s.getInt("y");if(!bounds.contains(x,y))throw new IOException("Tap outside active window");
                        if(!tap(x,y))throw new IOException("Tap rejected");result.put("accepted",true);break;
                    }
                    case "scroll":{
                        String dir=s.optString("direction","forward");
                        if(!dir.equals("forward")&&!dir.equals("backward"))throw new IOException("Invalid direction");
                        if(!scroll(guard,s.optJSONObject("selector"),dir,deadline))throw new IOException("Scroll rejected or end of list");
                        result.put("accepted",true);break;
                    }
                    case "collect":result.put("data",collect(guard,s,deadline));break;
                    case "back":case "home":case "notifications":{
                        AccessibilityNodeInfo r=root(guard,deadline);r.recycle();
                        int action=op.equals("back")?AccessibilityService.GLOBAL_ACTION_BACK:op.equals("home")?AccessibilityService.GLOBAL_ACTION_HOME:AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS;
                        if(!ui.performGlobalAction(action))throw new IOException("Global action rejected");
                        result.put("accepted",true);break;
                    }
                    case "sleep":SystemClock.sleep(bounded(s,"ms",200,0,2000));break;
                    default:throw new IOException("Unsupported operation: "+op);
                }
                completed++;
                output+=result.toString().length();
                if(output>OUTPUT_LIMIT){error="Response limit reached after completed step "+i;break;}
                results.put(result);
                if(!Set.of("sleep","snapshot","observe","find","wait","collect").contains(op))
                    settle(s,before,deadline,120);
            }catch(Exception e){error=safeError(e);break;}
        }
        JSONObject response=new JSONObject().put("ok",error==null).put("engine","persistent_uiautomation")
            .put("completed",completed).put("results",results).put("elapsed_ms",SystemClock.uptimeMillis()-start);
        if(error!=null)response.put("error",error);
        return response;
    }
}

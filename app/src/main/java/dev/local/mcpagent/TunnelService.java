package dev.local.mcpagent;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.*;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Xml;
import android.view.WindowManager;
import org.json.*;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import mobilebridge.Bridge;
import mobilebridge.Mobilebridge;
import mobilebridge.Session;

public final class TunnelService extends Service implements Bridge {
    static final String START="dev.local.mcpagent.START", STOP="dev.local.mcpagent.STOP";
    static volatile String status="Остановлен";
    static volatile boolean running=false;
    static volatile boolean ready=false;
    private volatile String lastDiagnostic="";
    private volatile boolean adbVerified=false;
    private volatile boolean active=false, allowInput=false, allowShell=false;
    private volatile Session session;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService commands=Executors.newSingleThreadExecutor();
    private final ExecutorService tunnel=Executors.newSingleThreadExecutor();
    private static final String CHANNEL="adb_session";
    private static final int ID=42;
    @Override public IBinder onBind(Intent i){return null;}
    @Override public void onCreate(){
        super.onCreate();
        NotificationChannel c=new NotificationChannel(CHANNEL,"ADB / MCP session",NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(c);
    }
    private Notification note(String text){
        int f=PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),f);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,TunnelService.class).setAction(STOP),f);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_status_mcp)
                .setContentTitle("Android ADB MCP — активная сессия").setContentText(text)
                .setContentIntent(open).setOngoing(true).addAction(new Notification.Action.Builder(null,"STOP",stop).build()).build();
    }
    @Override public int onStartCommand(Intent i,int flags,int startId){
        if(i==null||STOP.equals(i.getAction())){end("Остановлен");return START_NOT_STICKY;}
        if(!START.equals(i.getAction())||active)return START_NOT_STICKY;
        String id=i.getStringExtra("id"), key=i.getStringExtra("key");
        if(id==null||!id.matches("tunnel_([a-z0-9]{4}_)?[a-z0-9]{32}")){
            status="Ошибка: некорректный Tunnel ID";stopSelf();return START_NOT_STICKY;
        }
        if(key==null||key.isEmpty()){
            status="Ошибка: отсутствует runtime API Key";stopSelf();return START_NOT_STICKY;
        }
        lastDiagnostic="";adbVerified=false;ready=false;
        allowInput=i.getBooleanExtra("input",false);
        allowShell=i.getBooleanExtra("shell",false);
        active=true;running=true;status="Подключение";
        startForeground(ID,note(status));
        tunnel.execute(()->{
            try {
                if(!active)return;
                if(!LocalAdb.get().isConnected()){
                    main.post(()->end("ADB не подключён. Нажми «Подключить по порту»."));return;
                }
                adbVerified=true;
                Session s=Mobilebridge.newSession();session=s;
                if(!active){s.stop();return;}
                s.run(id,key,"",this);
                main.post(()->end(lastDiagnostic.isEmpty()?"Сессия завершена":lastDiagnostic));
            }catch(LinkageError e){
                main.post(()->end("Ошибка загрузки Go SDK: "+e.getClass().getSimpleName()));
            }catch(Exception e){
                String msg=e.getMessage();
                String safe=msg!=null&&msg.matches("TUNNEL:[a-z0-9_]+")?diagnosticText(msg.substring(7)):
                        !adbVerified?"Ошибка ADB: "+e.getClass().getSimpleName():"Ошибка SDK: "+e.getClass().getSimpleName();
                main.post(()->end(lastDiagnostic.isEmpty()?safe:lastDiagnostic));
            }
        });
        return START_NOT_STICKY;
    }
    private void end(String why){
        if(!active){stopSelf();return;}
        status=why;active=false;running=false;ready=false;
        Session s=session;if(s!=null)s.stop();
        stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
    }
    @Override public void onDestroy(){
        active=false;running=false;ready=false;main.removeCallbacksAndMessages(null);
        Session s=session;if(s!=null)s.stop();
        commands.shutdownNow();tunnel.shutdownNow();
        super.onDestroy();
    }
    @Override public void state(String value){
        main.post(()->{
            if(!active)return;
            if(value.startsWith("diagnostic:")){
                lastDiagnostic=diagnosticText(value.substring(11));
                status=lastDiagnostic;ready=false;
            }else if(value.equals("ready")){
                lastDiagnostic="";status="Туннель подключён";ready=true;
            }else if(lastDiagnostic.isEmpty()){status="Подключение к OpenAI";}

            getSystemService(NotificationManager.class).notify(ID,note(status));
        });
    }
    private static String diagnosticText(String code){
        return switch(code){
            case "http_401"->"HTTP 401: runtime API Key не принят";
            case "http_403"->"HTTP 403: проверь Tunnels Read + Use и организацию";
            case "http_404"->"HTTP 404: Tunnel ID не найден или недоступен организации";
            case "http_429"->"HTTP 429: ограничение частоты запросов";
            case "invalid_id"->"Некорректный формат Tunnel ID";
            case "missing_key"->"Отсутствует runtime API Key";
            case "tls"->"TLS: проверь системное время и сертификаты сети";
            case "dns"->"DNS: не удаётся разрешить адрес OpenAI";
            case "network"->"Сетевая ошибка подключения к OpenAI";
            case "timeout","not_ready"->"Ожидание ответа OpenAI — повтор подключения";
            case "sdk_config"->"Ошибка конфигурации Go SDK";
            case "sdk_start"->"Ошибка запуска Go SDK";
            case "sdk_stopped"->"Go SDK завершил работу";
            case "mcp_server"->"Локальный MCP-сервер завершил работу";
            default->code.matches("http_[1-5][0-9]{2}")?"OpenAI HTTP "+code.substring(5):"Неизвестная ошибка SDK";
        };
    }
    @Override public String call(String name,String args){
        if(!active)return fail("Session stopped");
        Future<String> f;
        try {f=commands.submit(()->execute(name,new JSONObject(args)));}
        catch(RejectedExecutionException e){return fail("Session stopped");}
        int timeout=25;
        if(name.equals("adb_install")||name.equals("adb_push"))timeout=100;
        else if(name.equals("adb_shell")){try{timeout=Math.max(1,Math.min(90,new JSONObject(args).optInt("timeout_seconds",30)));}catch(Exception ignored){}}
        try{return f.get(timeout,TimeUnit.SECONDS);}
        catch(TimeoutException e){f.cancel(true);return fail("ADB operation timed out. Check result before retrying.");}
        catch(InterruptedException e){f.cancel(true);Thread.currentThread().interrupt();return fail("Interrupted");}
        catch(ExecutionException e){
            Throwable cause=e.getCause();String msg=cause.getMessage();
            if(name.startsWith("adb_")&&msg!=null)return fail("ADB: "+msg.substring(0,Math.min(400,msg.length())));
            return fail("ADB command failed: "+cause.getClass().getSimpleName());
        }
    }
    private String execute(String name,JSONObject a)throws Exception{
        if(!active)throw new IOException("Stopped");
        LocalAdb adb=LocalAdb.get();
        if(!adb.isConnected())return fail("ADB disconnected; reconnect locally");
        if(name.equals("device_info"))return ok(Build.MANUFACTURER+" "+Build.MODEL+"; Android "+Build.VERSION.RELEASE+"; ADB connected; input="+allowInput+"; shell="+allowShell);
        if(name.equals("agent_info"))return ok(new AdbOperations(this,adb).agentInfo().toString());
        if(name.startsWith("adb_")){
            if(!allowShell)return fail("Enable Full ADB access on the phone and reconnect");
            AdbOperations ops=new AdbOperations(this,adb);
            switch(name){
                case "adb_shell": {AdbOperations.Result r=ops.shell(a.getString("command"));return reply(r.exit==0,r.json().toString());}
                case "adb_push": return ok(ops.push(a).toString());
                case "adb_pull": return ok(ops.pull(a.getString("path")).toString());
                case "adb_install": {AdbOperations.Result r=ops.install(a);return reply(r.exit==0,r.json().toString());}
                default: return fail("Unknown ADB operation");
            }
        }
        if(getSystemService(KeyguardManager.class).isKeyguardLocked()||!getSystemService(PowerManager.class).isInteractive())return fail("Unlock and wake phone manually");
        if(!allowInput&&!Set.of("get_screen","get_ui_tree","list_apps").contains(name))return fail("Input not authorized for this session");
        DisplayMetrics m=new DisplayMetrics();getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(m);
        if(m.widthPixels<=0||m.heightPixels<=0)throw new IOException("No display");
        switch(name){
            case "list_apps": {
                JSONArray array=new JSONArray();
                Intent query=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                Set<String> seen=new HashSet<>();
                for(ResolveInfo r:getPackageManager().queryIntentActivities(query,0)){
                    String p=r.activityInfo.packageName;
                    if(seen.add(p))array.put(new JSONObject().put("package",p).put("label",r.loadLabel(getPackageManager()).toString()));
                }
                return ok(array.toString());
            }
            case "open_app": {
                String p=a.getString("package");
                if(!p.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))return fail("Invalid package");
                if(p.equals(getPackageName()))return fail("Agent configuration is local only");
                Intent launch=getPackageManager().getLaunchIntentForPackage(p);
                if(launch==null||launch.getComponent()==null)return fail("App not launchable");
                String component=launch.getComponent().flattenToShortString();
                if(!component.matches("[A-Za-z0-9_.$/]+"))return fail("Unsupported activity name");
                return ok(adb.shell("am start -n "+component));
            }
            case "get_screen": return screenshot(adb);
            case "get_ui_tree": return uiTree(adb);
            case "tap": return ok(adb.shell("input tap "+coord(a,"x",m.widthPixels)+" "+coord(a,"y",m.heightPixels)));
            case "swipe": return ok(adb.shell("input swipe "+coord(a,"x1",m.widthPixels)+" "+coord(a,"y1",m.heightPixels)+" "+coord(a,"x2",m.widthPixels)+" "+coord(a,"y2",m.heightPixels)+" "+integer(a,"duration_ms",100,1000)));
            case "type_text": {
                String s=a.getString("text");
                if(!s.matches("[A-Za-z0-9 .,_@!?-]{1,60}"))return fail("Only short ASCII text; no passwords or shell syntax");
                return ok(adb.shell("input text '"+s.replace(" ","%s")+"'"));
            }
            case "press_back": return ok(adb.shell("input keyevent 4"));
            case "press_home": return ok(adb.shell("input keyevent 3"));
            case "press_enter": return ok(adb.shell("input keyevent 66"));
            default: return fail("Unknown tool");
        }
    }
    private static int integer(JSONObject a,String name,int lo,int hi)throws JSONException{
        Object v=a.get(name);if(!(v instanceof Number))throw new JSONException("Invalid integer");
        double d=((Number)v).doubleValue();if(d<lo||d>hi||d!=Math.rint(d))throw new JSONException("Out of range");return (int)d;
    }
    private static int coord(JSONObject a,String name,int size)throws JSONException{return (int)Math.round(integer(a,name,0,1000)*(size-1)/1000.0);}
    private String screenshot(LocalAdb adb)throws Exception{
        byte[] raw=adb.readService("exec:screencap -p",32*1024*1024);
        Bitmap b=BitmapFactory.decodeByteArray(raw,0,raw.length);
        if(b==null)return fail("ADB screenshot unavailable");
        int w=b.getWidth(),h=b.getHeight();double scale=Math.min(1,1200.0/Math.max(w,h));
        Bitmap reduced=scale<1?Bitmap.createScaledBitmap(b,Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)),true):b;
        try(ByteArrayOutputStream out=new ByteArrayOutputStream()){
            if(!reduced.compress(Bitmap.CompressFormat.JPEG,80,out))return fail("JPEG encode failed");
            if(out.size()>2_000_000)return fail("Screenshot too large");
            return new JSONObject().put("ok",true).put("message","ADB screen "+w+"×"+h+"; normalized coordinates 0–1000").put("image",Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP)).put("mime","image/jpeg").toString();
        }finally{if(reduced!=b)reduced.recycle();b.recycle();}
    }
    private String uiTree(LocalAdb adb)throws Exception{
        String path="/data/local/tmp/mcp_ui_"+Long.toHexString(System.nanoTime())+".xml";
        byte[] data;
        try{
            adb.shell("uiautomator dump "+path);
            data=adb.readService("exec:cat "+path,1024*1024);
        }finally{try{adb.shell("rm "+path);}catch(Exception ignored){}}
        XmlPullParser p=Xml.newPullParser();p.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL,false);p.setInput(new ByteArrayInputStream(data),"UTF-8");
        JSONArray result=new JSONArray();
        for(int event=p.getEventType();event!=XmlPullParser.END_DOCUMENT&&result.length()<150;event=p.next()){
            if(event!=XmlPullParser.START_TAG||!"node".equals(p.getName()))continue;
            if("true".equals(p.getAttributeValue(null,"password")))continue;
            String cls=p.getAttributeValue(null,"class");
            boolean editable=cls!=null&&cls.contains("EditText");
            JSONObject node=new JSONObject();
            for(String field:new String[]{"package","class","resource-id","bounds","clickable","text","content-desc"}){
                if(editable&&(field.equals("text")||field.equals("content-desc")))continue;
                String v=p.getAttributeValue(null,field);if(v!=null&&!v.isEmpty())node.put(field,v.substring(0,Math.min(160,v.length())));
            }
            result.put(node);
        }
        return ok(result.toString());
    }
    private static String ok(String text){return reply(true,text.isEmpty()?"ADB command sent":text);}
    private static String fail(String text){return reply(false,text);}
    private static String reply(boolean ok,String text){try{return new JSONObject().put("ok",ok).put("message",text).toString();}catch(JSONException e){return "{\"ok\":false,\"message\":\"Encoding failed\"}";}}
}

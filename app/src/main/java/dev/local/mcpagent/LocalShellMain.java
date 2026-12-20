package dev.local.mcpagent;

import android.app.UiAutomation;
import android.content.AttributionSource;
import android.os.*;
import org.json.JSONObject;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/**
 * A shell-UID process launched by the existing authorized ADB connection.
 * No TCP/Unix socket, service registry or boot startup. One verified app
 * process owns the binder capability and its lifetime.
 */
public final class LocalShellMain {
    private static final String AUTHORITY="dev.local.mcpagent.local_shell";
    private static final int MAX_FILE=256*1024*1024, MAX_PULL=1024*1024;
    private static final int MAX_SHELL=256*1024, MAX_SCREEN=32*1024*1024;
    private static volatile java.lang.Process child;
    private static volatile boolean stopping;
    private static void stop(){
        stopping=true;
        java.lang.Process p=child;if(p!=null)p.destroyForcibly();
        android.os.Process.killProcess(android.os.Process.myPid());
    }
    public static void main(String[] args){
        if(android.os.Process.myUid()!=2000||args.length!=5||!args[0].matches("[a-f0-9]{64}"))return;
        try{
            int uid=Integer.parseInt(args[1]),pid=Integer.parseInt(args[2]);
            if(uid<10000||pid<=0)return;
            if(Looper.getMainLooper()==null)Looper.prepareMainLooper();
            Worker worker=new Worker(uid,pid,"1".equals(args[3]),"1".equals(args[4]));
            // If delivery fails or the app dies, the worker terminates.
            Thread starter=new Thread(()->{
                try{
                    Bundle attached=deliver(args[0],worker,uid/100000);
                    if(attached==null||attached.getInt("uid")!=uid||attached.getInt("pid")!=pid)throw new SecurityException("Wrong owner");
                    IBinder lease=attached.getBinder("lease");if(lease==null)throw new SecurityException("No owner lease");
                    worker.ownerLease=lease;
                    lease.linkToDeath(LocalShellMain::stop,0);worker.authorized.countDown();
                }catch(Throwable e){Throwable cause=e instanceof InvocationTargetException&&e.getCause()!=null?e.getCause():e;android.util.Log.e("AndroidMCP-local","Binder attach failed: "+cause.getClass().getName());stop();}
            },"Local-shell-attach");
            starter.start();
            Thread timeout=new Thread(()->{
                try{if(!worker.authorized.await(15,TimeUnit.SECONDS))stop();}
                catch(InterruptedException e){stop();}
            },"Local-shell-startup-timeout");timeout.start();
            Looper.loop();
        }catch(Throwable e){stop();}
    }
    private static Bundle deliver(String nonce,IBinder worker,int user)throws Exception{
        Bundle b=new Bundle();
        b.putBinder("worker",worker);
        return providerCall(AUTHORITY,"attach",nonce,b,user);
    }

    private static Bundle providerCall(String authority,String method,String arg,Bundle b,int user)throws Exception{
        Class<?> am=Class.forName("android.app.IActivityManager");
        Object manager=Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
        Object holder=am.getMethod("getContentProviderExternal",String.class,int.class,IBinder.class,String.class)
            .invoke(manager,authority,user,null,authority);
        if(holder==null)throw new IOException("Provider unavailable");
        try{
            Object provider=holder.getClass().getField("provider").get(holder);
            Class<?> type=Class.forName("android.content.IContentProvider");
            if(Build.VERSION.SDK_INT>=31){
                AttributionSource source=new AttributionSource.Builder(2000).setPackageName("com.android.shell").build();
                return (Bundle)type.getMethod("call",AttributionSource.class,String.class,String.class,String.class,Bundle.class)
                    .invoke(provider,source,authority,method,arg,b);
            }
            return (Bundle)type.getMethod("call",String.class,String.class,String.class,String.class,String.class,Bundle.class)
                .invoke(provider,"com.android.shell",null,authority,method,arg,b);
        }finally{
            try{am.getMethod("removeContentProviderExternalAsUser",String.class,IBinder.class,int.class).invoke(manager,authority,null,user);}
            catch(Exception e){try{am.getMethod("removeContentProviderExternal",String.class,IBinder.class).invoke(manager,authority,null);}catch(Exception ignored){}}
        }
    }
    private static String path(JSONObject r)throws Exception{
        String p=r.getString("path");
        if(!p.startsWith("/")||p.getBytes(StandardCharsets.UTF_8).length>1024||p.indexOf('\0')>=0||p.indexOf('\n')>=0||p.indexOf('\r')>=0)
            throw new IOException("Invalid path");
        return p;
    }
    private static void copy(InputStream in,OutputStream out,long max)throws Exception{
        byte[] b=new byte[65536];long count=0;for(int n;(n=in.read(b))!=-1;){
            if(stopping||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            count+=n;if(count>max)throw new IOException("File exceeds limit");out.write(b,0,n);
        }
    }
    private static final class Worker extends Binder {
        private final int ownerUid,ownerPid;
        private final boolean input,shell;
        private final CountDownLatch authorized=new CountDownLatch(1);
        private volatile IBinder ownerLease;
        private final Object serial=new Object();
        private FastUiMain engine;
        private HandlerThread uiThread;
        Worker(int uid,int pid,boolean input,boolean shell){ownerUid=uid;ownerPid=pid;this.input=input;this.shell=shell;}
        @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags)throws RemoteException{
            if(code!=LocalShellClient.CALL&&code!=LocalShellClient.STOP)return super.onTransact(code,data,reply,flags);
            int callerPid=Binder.getCallingPid();
            // For a one-way Binder STOP, Android may report caller PID 0.
            // The same unique owner UID may always revoke its own worker.
            if(Binder.getCallingUid()!=ownerUid||
                (callerPid!=ownerPid&&!(code==LocalShellClient.STOP&&callerPid==0)))
                throw new SecurityException("Not the session owner");
            data.enforceInterface(LocalShellClient.DESCRIPTOR);
            if(code==LocalShellClient.STOP){stop();return true;}
            long identity=Binder.clearCallingIdentity();
            String error="";
            try{
                if(!authorized.await(3,TimeUnit.SECONDS)||stopping)throw new IOException("Local session not active");
                String json=data.readString();
                if(json==null||json.length()>100000)throw new IOException("Request too large");
                try(ParcelFileDescriptor source=data.readInt()==0?null:ParcelFileDescriptor.CREATOR.createFromParcel(data);
                    ParcelFileDescriptor target=ParcelFileDescriptor.CREATOR.createFromParcel(data)){
                    synchronized(serial){execute(new JSONObject(json),source,target);}
                }
            }catch(Exception e){String m=e.getMessage();error=e.getClass().getSimpleName()+(m==null?"":": "+m.substring(0,Math.min(220,m.length())));}
            finally{Binder.restoreCallingIdentity(identity);}
            reply.writeNoException();reply.writeString(error);return true;
        }
        private void sculpt(JSONObject req,OutputStream out)throws Exception{
            if(!shell)throw new SecurityException("Full ADB access required");
            String authority="org.sculptforge.app.adbbridge";
            String method=req.getString("method");
            Bundle options=new Bundle();
            options.putBoolean("bulk",true);
            if(method.equals("status")||method.equals("open")){
                Bundle result=providerCall(authority,method,null,options,ownerUid/100000);
                if(method.equals("status")&&result.getInt("sculptProtocol")!=1)
                    throw new IOException("Update SculptForge ADB bridge");
                String state=result.getBoolean("pending")?"pending":result.getString("status","error");
                if(method.equals("open")&&state.equals("error"))
                    throw new IOException("SculptForge Live is not listening. After a cold start open SculptForge once and check status. Do not replay commands.");
                out.write(state.getBytes(StandardCharsets.UTF_8));
                return;
            }
            String line=req.getString("line");
            String arg=null;
            if(method.equals("exchange")){
                String id=new JSONObject(line).optString("id","");
                if(!id.isEmpty())options.putString("requestKey",id);
                arg=java.util.Base64.getEncoder().encodeToString(line.getBytes(StandardCharsets.UTF_8));
            }else if(method.equals("recover")&&!line.isEmpty()){
                options.putString("requestKey",line);
            }else throw new IOException("Unknown SculptForge operation");
            long deadline=SystemClock.elapsedRealtime()+60000;
            int bytes=0;
            while(!stopping && SystemClock.elapsedRealtime()<deadline){
                Bundle result=providerCall(authority,method,arg,options,ownerUid/100000);
                // The request may already have executed. Only poll from this point.
                method="poll";
                arg=null;
                String status=result.getString("status","");
                if(status.equals("waiting"))continue;
                if(!status.equals("data"))throw new IOException("SculptForge bridge: "+status);
                byte[] chunk=java.util.Base64.getDecoder().decode(result.getString("data"));
                bytes+=chunk.length;
                // Drain even an oversized response so it cannot block every subsequent request.
                if(bytes<=8*1024*1024)out.write(chunk);
                if(result.getBoolean("complete")){
                    if(bytes>8*1024*1024)throw new IOException("SculptForge reply exceeds 8 MiB");
                    return;
                }
            }
            throw new IOException("SculptForge reply pending; do not replay");
        }

        private void execute(JSONObject req,ParcelFileDescriptor source,ParcelFileDescriptor target)throws Exception{
            if(stopping)throw new IOException("Session stopped");
            String op=req.getString("op");
            // Duplicate descriptors for stream ownership, close original descriptors
            // in onTransact. No paths in the application sandbox are exposed.
            try(OutputStream out=new ParcelFileDescriptor.AutoCloseOutputStream(ParcelFileDescriptor.dup(target.getFileDescriptor()))){
                switch(op){
                    case "sculpt":sculpt(req,out);return;
                    case "ping":out.write(new JSONObject().put("uid",android.os.Process.myUid()).put("protocol",1).toString().getBytes(StandardCharsets.UTF_8));return;
                    case "ui":{
                        if(engine==null){
                            uiThread=new HandlerThread("Local-shell-UI");uiThread.start();
                            try{engine=new FastUiMain(FastUiMain.connectAutomation(uiThread.getLooper()));}
                            catch(Exception ex){uiThread.quitSafely();uiThread=null;throw ex;}
                        }
                        JSONObject r=req.getJSONObject("request");
                        if(!input)r.put("read_only",true);
                        out.write(engine.run(r).toString().getBytes(StandardCharsets.UTF_8));break;
                    }
                    case "shell":{
                        String command=req.getString("command");
                        boolean privileged=req.optBoolean("privileged",true);
                        if(privileged&&!shell)throw new SecurityException("Full ADB access not authorized");
                        if(!privileged&&!fixedCommand(command,input))throw new SecurityException("UI command not authorized");
                        runShell(command,req.optInt("max",MAX_SHELL),req.optInt("timeout",25),out);break;
                    }
                    case "push":{
                        if(!shell||source==null)throw new SecurityException("File transfer not authorized");
                        // Do not follow a non-regular destination (e.g. device/FIFO).
                        File dest=new File(path(req));
                        if(dest.exists()&&!dest.isFile())throw new IOException("Destination is not a regular file");
                        try(InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(source.getFileDescriptor()));
                            OutputStream file=new FileOutputStream(dest)){copy(in,file,MAX_FILE);}
                        break;
                    }
                    case "pull":{
                        if(!shell)throw new SecurityException("File transfer not authorized");
                        File file=new File(path(req));
                        if(!file.isFile()||file.length()>MAX_PULL)throw new IOException("Not a regular file or exceeds 1 MiB");
                        try(InputStream in=new FileInputStream(file)){copy(in,out,MAX_PULL);}break;
                    }
                    default:throw new IOException("Unknown local operation");
                }
            }
        }
    }
    private static boolean fixedCommand(String c,boolean input){
        if(c.equals("screencap -p"))return true;
        if(!input)return false;
        return c.matches("am start -n [A-Za-z0-9_.$/]+")||
            c.matches("input tap [0-9]+ [0-9]+")||
            c.matches("input swipe [0-9]+ [0-9]+ [0-9]+ [0-9]+ [0-9]+")||
            c.matches("input keyevent (4|3|66)")||
            c.matches("input text '[A-Za-z0-9 .,_@!?%\\-]{1,180}'");
    }
    private static final class Capture{
        private final int max;
        private final ByteArrayOutputStream a=new ByteArrayOutputStream(),b=new ByteArrayOutputStream();
        private boolean truncated;
        Capture(int max){this.max=max;}
        synchronized void add(boolean err,byte[] data,int n){
            int keep=Math.min(n,Math.max(0,max-a.size()-b.size()));
            (err?b:a).write(data,0,keep);if(keep<n)truncated=true;
        }
        synchronized void write(int rc,OutputStream out)throws IOException{
            DataOutputStream d=new DataOutputStream(out);
            d.writeInt(rc);d.writeBoolean(truncated);d.writeInt(a.size());d.writeInt(b.size());a.writeTo(d);b.writeTo(d);d.flush();
        }
    }
    private static void drain(InputStream in,Capture cap,boolean err)throws IOException{
        try(InputStream s=in){byte[] b=new byte[8192];for(int n;(n=s.read(b))!=-1;)cap.add(err,b,n);}
    }
    private static void runShell(String command,int max,int timeout,OutputStream out)throws Exception{
        if(command.isEmpty()||command.getBytes(StandardCharsets.UTF_8).length>8192||command.indexOf('\0')>=0)
            throw new IOException("Invalid command");
        if(max<1||max>(command.equals("screencap -p")?MAX_SCREEN:MAX_SHELL)||timeout<1||timeout>90)
            throw new IOException("Invalid limits");
        Capture cap=new Capture(max);
        java.lang.Process p=new ProcessBuilder("/system/bin/sh","-c",command).start();child=p;
        ExecutorService pool=Executors.newFixedThreadPool(2);
        try{
            p.getOutputStream().close();
            Future<?> a=pool.submit(()->{drain(p.getInputStream(),cap,false);return null;});
            Future<?> b=pool.submit(()->{drain(p.getErrorStream(),cap,true);return null;});
            long deadline=SystemClock.elapsedRealtime()+timeout*1000L;
            if(!p.waitFor(timeout,TimeUnit.SECONDS))throw new IOException("Local shell timeout; result uncertain");
            a.get(Math.max(1,deadline-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);
            b.get(Math.max(1,deadline-SystemClock.elapsedRealtime()),TimeUnit.MILLISECONDS);
            cap.write(p.exitValue(),out);
        }finally{
            p.destroyForcibly();child=null;
            try{p.getInputStream().close();}catch(IOException ignored){}
            try{p.getErrorStream().close();}catch(IOException ignored){}
            pool.shutdownNow();
        }
    }
}

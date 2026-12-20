package dev.local.mcpagent;

import android.content.Context;
import android.os.*;
import org.json.JSONObject;
import java.io.*;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;

/**
 * Session-scoped local Binder transport. Only a local UI activation may
 * create a client. Never stores the bootstrap nonce or shell authorization.
 * Bulk data uses private temporary files passed as file descriptors.
 */
final class LocalShellClient implements Closeable {
    static final String DESCRIPTOR="dev.local.mcpagent.LocalShell.v1";
    static final int CALL=IBinder.FIRST_CALL_TRANSACTION, STOP=CALL+1;
    private static LocalShellClient pending;
    private final Context context;
    private final Binder lease=new Binder();
    private final CountDownLatch attached=new CountDownLatch(1);
    private final String nonce;
    private final java.util.function.Consumer<LocalShellClient> onDeath;
    private final IBinder.DeathRecipient deathRecipient=this::binderDied;
    private volatile IBinder remote;
    private volatile boolean closed;
    private LocalShellClient(Context c,java.util.function.Consumer<LocalShellClient> onDeath){
        context=c.getApplicationContext();this.onDeath=onDeath;
        byte[] b=new byte[32];new SecureRandom().nextBytes(b);
        StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format(java.util.Locale.ROOT,"%02x",x&255));
        nonce=s.toString();
    }
    private void binderDied(){
        boolean notify;
        synchronized(this){notify=!closed;closed=true;remote=null;}
        attached.countDown();
        if(notify&&onDeath!=null)onDeath.accept(this);
    }
    static synchronized Bundle accept(String token,IBinder worker){
        LocalShellClient c=pending;
        if(c==null||c.closed||worker==null||token==null||
            !java.security.MessageDigest.isEqual(c.nonce.getBytes(StandardCharsets.US_ASCII),token.getBytes(StandardCharsets.US_ASCII)))
            throw new SecurityException("No matching local activation");
        pending=null;
        synchronized(c){
            if(c.closed)throw new SecurityException("Local activation closed");
            c.remote=worker;
            try{worker.linkToDeath(c.deathRecipient,0);}
            catch(RemoteException ex){c.remote=null;c.closed=true;c.attached.countDown();throw new SecurityException("Shell worker died");}
        }
        Bundle result=new Bundle();result.putBinder("lease",c.lease);
        result.putInt("uid",android.os.Process.myUid());result.putInt("pid",android.os.Process.myPid());
        c.attached.countDown();return result;
    }
    static LocalShellClient start(Context context,LocalAdb adb,boolean input,boolean shell,java.util.function.Consumer<LocalShellClient> onDeath)throws Exception{
        LocalShellClient c=new LocalShellClient(context,onDeath);
        synchronized(LocalShellClient.class){
            if(pending!=null)throw new IOException("Local activation already pending");
            pending=c;
        }
        boolean success=false;
        try{
            String apk=context.getApplicationInfo().sourceDir;
            if(!apk.startsWith("/")||apk.contains("\n"))throw new IOException("Invalid APK path");
            String quoted="'"+apk.replace("'","'\\''")+"'";
            // Detached from the command stream, not Android's adbd process group.
            // An OEM adbd restart may kill it; the app receives Binder death.
            String cmd="nohup setsid /system/bin/env CLASSPATH="+quoted+
                " /system/bin/app_process /system/bin --nice-name=AndroidMCP-local dev.local.mcpagent.LocalShellMain "+
                c.nonce+" "+android.os.Process.myUid()+" "+android.os.Process.myPid()+" "+(input?1:0)+" "+(shell?1:0)+
                " </dev/null >/dev/null 2>&1 &";
            try{AdbOperations.Result launch=new AdbOperations(context,adb).shell(cmd,5,true);if(launch.exit!=0)android.util.Log.w("AndroidMCP-local","Shell launch exit "+launch.exit);}catch(IOException ignored){
                // EOF does not prove that the launch failed. The handshake is authoritative.
            }
            if(!c.attached.await(12,TimeUnit.SECONDS)||!c.isAlive())throw new IOException("Local shell did not attach");
            JSONObject health=new JSONObject(new String(c.invoke(new JSONObject().put("op","ping"),null,1024),StandardCharsets.UTF_8));
            if(health.optInt("uid",-1)!=2000||health.optInt("protocol")!=1)
                throw new IOException("Local shell UID/protocol probe failed");
            success=true;return c;
        }finally{
            synchronized(LocalShellClient.class){if(pending==c)pending=null;}
            if(!success)c.close();
        }
    }
    boolean isAlive(){IBinder b=remote;return !closed&&b!=null&&b.isBinderAlive();}
    private File temp()throws IOException{return File.createTempFile("local-ipc-",".tmp",context.getCacheDir());}
    private static byte[] readBounded(InputStream source,int max)throws IOException{
        try(InputStream in=source;ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[8192];for(int n;(n=in.read(buf))!=-1;){
                if(out.size()+n>max)throw new IOException("Local response exceeds limit");out.write(buf,0,n);
            }return out.toByteArray();
        }
    }
    private static void closeFd(ParcelFileDescriptor p){
        if(p!=null)try{p.close();}catch(IOException ignored){}
    }
    String sculpt(String method,String line)throws Exception{
        JSONObject request=new JSONObject().put("op","sculpt").put("method",method).put("line",line);
        return new String(invoke(request,null,8*1024*1024),StandardCharsets.UTF_8);
    }
    // Synchronous Binder.transact cannot be interrupted by Future.cancel.
    // Isolate it and its Parcels from the command queue. Bound stranded workers.
    private static final ThreadPoolExecutor ipc=new ThreadPoolExecutor(0,2,30,TimeUnit.SECONDS,
        new SynchronousQueue<>(),r->new Thread(r,"MCP-IPC"));
    private byte[] invoke(JSONObject req,File source,int max)throws Exception{
        Future<byte[]> call=ipc.submit(()->invokeBlocking(req,source,max));
        try{
            return call.get("ping".equals(req.optString("op"))?5:90,TimeUnit.SECONDS);
        }catch(ExecutionException e){
            if(e.getCause() instanceof Exception cause)throw cause;
            throw new IOException("Local IPC failed",e.getCause());
        }catch(InterruptedException|TimeoutException e){
            call.cancel(true);
            close();
            throw e;
        }
    }
    private byte[] invokeBlocking(JSONObject req,File source,int max)throws Exception{
        if(Thread.interrupted())throw new InterruptedIOException("IPC cancelled");
        IBinder b=remote;if(!isAlive()||b==null)throw new IOException("Local shell is not active");
        ParcelFileDescriptor[] response=ParcelFileDescriptor.createPipe();
        ParcelFileDescriptor[] upload=null;
        ExecutorService io=Executors.newFixedThreadPool(2);
        Parcel data=Parcel.obtain(),reply=Parcel.obtain();
        try{
            // Both ends are anonymous pipes, not app-private inode handles.
            // Drain concurrently, so Binder never blocks on the pipe capacity.
            Future<byte[]> read=io.submit(()->readBounded(new ParcelFileDescriptor.AutoCloseInputStream(response[0]),max));
            Future<?> write=null;
            if(source!=null){
                upload=ParcelFileDescriptor.createPipe();
                final ParcelFileDescriptor send=upload[1];
                write=io.submit(()->{
                    try(InputStream in=new FileInputStream(source);OutputStream out=new ParcelFileDescriptor.AutoCloseOutputStream(send)){
                        byte[] buf=new byte[65536];long count=0;
                        for(int n;(n=in.read(buf))!=-1;){
                            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                            count+=n;if(count>256L*1024*1024)throw new IOException("File too large");out.write(buf,0,n);
                        }
                    }return null;
                });
            }
            data.writeInterfaceToken(DESCRIPTOR);data.writeString(req.toString());
            data.writeInt(upload==null?0:1);if(upload!=null)upload[0].writeToParcel(data,0);
            response[1].writeToParcel(data,0);
            if(closed||Thread.interrupted())throw new InterruptedIOException("IPC cancelled");
            if(!b.transact(CALL,data,reply,0))throw new IOException("Local IPC transaction rejected");
            // Release the client's copies of the worker endpoints and Parcel FDs
            // before waiting for EOF on the reader.
            data.recycle();data=null;
            closeFd(response[1]);if(upload!=null)closeFd(upload[0]);
            reply.readException();String err=reply.readString();if(err!=null&&!err.isEmpty())throw new IOException(err);
            if(write!=null)write.get(5,TimeUnit.SECONDS);
            return read.get(5,TimeUnit.SECONDS);
        }finally{
            if(data!=null)data.recycle();reply.recycle();
            closeFd(response[0]);closeFd(response[1]);
            if(upload!=null){closeFd(upload[0]);closeFd(upload[1]);}
            io.shutdownNow();
        }
    }
    JSONObject ui(JSONObject req)throws Exception{
        byte[] raw=invoke(new JSONObject().put("op","ui").put("request",req),null,3*1024*1024);
        return new JSONObject(new String(raw,StandardCharsets.UTF_8));
    }
    AdbOperations.RawResult shell(String command,int max,int timeout,boolean privileged)throws Exception{
        byte[] raw=invoke(new JSONObject().put("op","shell").put("command",command)
            .put("max",max).put("timeout",timeout).put("privileged",privileged),null,max+32);
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(raw))){
            AdbOperations.RawResult r=new AdbOperations.RawResult();
            r.exit=in.readInt();r.truncated=in.readBoolean();int a=in.readInt(),b=in.readInt();
            if(a<0||b<0||(long)a+b>max||a+b!=in.available())throw new IOException("Invalid local shell result");
            r.stdout=new byte[a];r.stderr=new byte[b];in.readFully(r.stdout);in.readFully(r.stderr);return r;
        }
    }
    void push(String path,InputStream source)throws Exception{
        File tmp=temp();
        try{
            try(OutputStream out=new FileOutputStream(tmp)){
                byte[] buf=new byte[65536];long nBytes=0;
                for(int n;(n=source.read(buf))!=-1;){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    nBytes+=n;if(nBytes>256L*1024*1024)throw new IOException("File too large");out.write(buf,0,n);
                }
            }
            invoke(new JSONObject().put("op","push").put("path",path),tmp,1024);
        }finally{tmp.delete();}
    }
    byte[] pull(String path)throws Exception{
        return invoke(new JSONObject().put("op","pull").put("path",path),null,1024*1024);
    }
    @Override public void close(){
        IBinder b;
        synchronized(LocalShellClient.class){
            if(pending==this)pending=null;
            synchronized(this){closed=true;b=remote;remote=null;}
        }
        attached.countDown();
        if(b!=null){
            try{b.unlinkToDeath(deathRecipient,0);}catch(Exception ignored){}
            Parcel d=Parcel.obtain();try{d.writeInterfaceToken(DESCRIPTOR);b.transact(STOP,d,null,IBinder.FLAG_ONEWAY);}
            catch(Exception ignored){}finally{d.recycle();}
        }
    }
}

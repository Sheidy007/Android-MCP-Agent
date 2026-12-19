package dev.local.mcpagent;

import android.content.Context;
import android.os.*;
import org.json.JSONObject;
import java.io.*;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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
    private volatile IBinder remote;
    private volatile boolean closed;
    private LocalShellClient(Context c){
        context=c.getApplicationContext();
        byte[] b=new byte[32];new SecureRandom().nextBytes(b);
        StringBuilder s=new StringBuilder();for(byte x:b)s.append(String.format(java.util.Locale.ROOT,"%02x",x&255));
        nonce=s.toString();
    }
    static synchronized Bundle accept(String token,IBinder worker){
        LocalShellClient c=pending;
        if(c==null||c.closed||worker==null||token==null||
            !java.security.MessageDigest.isEqual(c.nonce.getBytes(StandardCharsets.US_ASCII),token.getBytes(StandardCharsets.US_ASCII)))
            throw new SecurityException("No matching local activation");
        pending=null;
        try{worker.linkToDeath(()->{c.remote=null;c.closed=true;},0);}
        catch(RemoteException ex){throw new SecurityException("Shell worker died");}
        c.remote=worker;
        Bundle result=new Bundle();result.putBinder("lease",c.lease);
        result.putInt("uid",android.os.Process.myUid());result.putInt("pid",android.os.Process.myPid());
        c.attached.countDown();return result;
    }
    static LocalShellClient start(Context context,LocalAdb adb,boolean input,boolean shell)throws Exception{
        LocalShellClient c=new LocalShellClient(context);
        synchronized(LocalShellClient.class){
            if(pending!=null)throw new IOException("Local activation already pending");
            pending=c;
        }
        boolean success=false;
        try{
            String apk=context.getApplicationInfo().sourceDir;
            if(!apk.startsWith("/")||apk.contains("\n"))throw new IOException("Invalid APK path");
            String quoted="'"+apk.replace("'","'\\''")+"'";
            // The process is independent of adbd's command stream, but is
            // bound to the live application by a Binder death recipient.
            String cmd="nohup setsid /system/bin/env CLASSPATH="+quoted+
                " /system/bin/app_process /system/bin --nice-name=AndroidMCP-local dev.local.mcpagent.LocalShellMain "+
                c.nonce+" "+android.os.Process.myUid()+" "+android.os.Process.myPid()+" "+(input?1:0)+" "+(shell?1:0)+
                " </dev/null >/dev/null 2>&1 &";
            try{new AdbOperations(context,adb).shell(cmd);}catch(IOException ignored){
                // EOF does not prove that the launch failed. The handshake is authoritative.
            }
            if(!c.attached.await(12,TimeUnit.SECONDS)||!c.isAlive())throw new IOException("Local shell did not attach");
            c.invoke(new JSONObject().put("op","ping"),null,1024);
            success=true;return c;
        }finally{
            synchronized(LocalShellClient.class){if(pending==c)pending=null;}
            if(!success)c.close();
        }
    }
    boolean isAlive(){IBinder b=remote;return !closed&&b!=null&&b.isBinderAlive();}
    private File temp()throws IOException{return File.createTempFile("local-ipc-",".tmp",context.getCacheDir());}
    private static byte[] readBounded(File f,int max)throws IOException{
        if(f.length()>max)throw new IOException("Local response exceeds limit");
        try(InputStream in=new FileInputStream(f);ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] buf=new byte[8192];for(int n;(n=in.read(buf))!=-1;){
                if(out.size()+n>max)throw new IOException("Local response exceeds limit");out.write(buf,0,n);
            }return out.toByteArray();
        }
    }
    private byte[] invoke(JSONObject req,File source,int max)throws Exception{
        IBinder b=remote;if(!isAlive()||b==null)throw new IOException("Local shell is not active");
        File target=temp();
        Parcel data=Parcel.obtain(),reply=Parcel.obtain();
        try(ParcelFileDescriptor out=ParcelFileDescriptor.open(target,ParcelFileDescriptor.MODE_WRITE_ONLY|ParcelFileDescriptor.MODE_TRUNCATE);
            ParcelFileDescriptor in=source==null?null:ParcelFileDescriptor.open(source,ParcelFileDescriptor.MODE_READ_ONLY)){
            data.writeInterfaceToken(DESCRIPTOR);data.writeString(req.toString());
            data.writeInt(in==null?0:1);if(in!=null)in.writeToParcel(data,0);
            out.writeToParcel(data,0);
            if(!b.transact(CALL,data,reply,0))throw new IOException("Local IPC transaction rejected");
            reply.readException();String err=reply.readString();if(err!=null&&!err.isEmpty())throw new IOException(err);
            return readBounded(target,max);
        }finally{data.recycle();reply.recycle();target.delete();}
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
        closed=true;
        synchronized(LocalShellClient.class){if(pending==this)pending=null;}
        IBinder b=remote;remote=null;attached.countDown();
        if(b!=null){
            Parcel d=Parcel.obtain();try{d.writeInterfaceToken(DESCRIPTOR);b.transact(STOP,d,null,IBinder.FLAG_ONEWAY);}
            catch(Exception ignored){}finally{d.recycle();}
        }
    }
}

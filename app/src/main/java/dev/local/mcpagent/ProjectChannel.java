package dev.local.mcpagent;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;

/** One immutable endpoint per operation. Never switch transports after dispatch. */
final class ProjectChannel {
    private static final String API="org.sculptforge.app.Project.v1";
    private static final String PKG="org.sculptforge.app";
    private static final byte[] CERT=Base64.getDecoder().decode("dnogoeoB/WgQA9PmphFrvHvgp8YkssmaHyY6tXw7zkQ=");
    // Binder calls cannot be cancelled in the kernel. Bound stranded threads and
    // reject additional work instead of queuing a late edit behind a hung call.
    private static final ThreadPoolExecutor IPC=new ThreadPoolExecutor(0,2,15,TimeUnit.SECONDS,
        new SynchronousQueue<>(),r->new Thread(r,"SculptForge-IPC"));
    final IBinder peer;
    private ProjectChannel(IBinder peer){this.peer=peer;}

    static ProjectChannel discover(Context context,IBinder peer)throws Exception{
        if(peer==null||!peer.isBinderAlive())return null;
        if(!context.getPackageManager().hasSigningCertificate(PKG,CERT,PackageManager.CERT_INPUT_SHA256))
            throw new SecurityException("Untrusted SculptForge signer");
        Future<String> probe=IPC.submit(peer::getInterfaceDescriptor);
        try{return API.equals(probe.get(2,TimeUnit.SECONDS))?new ProjectChannel(peer):null;}
        finally{probe.cancel(true);}
    }

    private Bundle request(String method,String arg,String key,BooleanSupplier current)throws Exception{
        Future<Bundle> f=IPC.submit(()->{
            Parcel in=Parcel.obtain(),out=Parcel.obtain();
            try{
                in.writeInterfaceToken(API);
                in.writeString(method);in.writeString(arg);in.writeString(key);
                if(Thread.currentThread().isInterrupted()||!current.getAsBoolean())
                    throw new InterruptedIOException("Project session changed");
                if(!peer.transact(IBinder.FIRST_CALL_TRANSACTION,in,out,0))
                    throw new IOException("Unsupported project protocol");
                out.readException();
                Bundle result=out.readBundle();
                if(result==null)throw new IOException("Empty project response");
                return result;
            }finally{out.recycle();in.recycle();}
        });
        try{return f.get(6,TimeUnit.SECONDS);}
        catch(TimeoutException e){throw new IOException("Project Binder timeout. Inspect status before continuing.");}
        finally{f.cancel(true);}
    }

    String call(String method,String line,BooleanSupplier current)throws Exception{
        if("status".equals(method)||"open".equals(method)){
            Bundle b=request(method,null,null,current);
            if("status".equals(method)&&b.getInt("sculptProtocol")!=1)
                throw new IOException("Unsupported project protocol");
            String state=b.getBoolean("pending")?"pending":b.getString("status","error");
            if("open".equals(method)&&"error".equals(state)&&b.getString("detail","").startsWith("Live control is not listening"))
                throw new IOException("SculptForge Live is not listening");
            return state;
        }
        String key=null,arg=null;
        if("exchange".equals(method)){
            String id=new JSONObject(line).optString("id","");
            if(!id.isEmpty())key=id;
            arg=Base64.getEncoder().encodeToString(line.getBytes(StandardCharsets.UTF_8));
        }else if("recover".equals(method)&&!line.isEmpty())key=line;
        else throw new IOException("Invalid project method");
        long until=SystemClock.elapsedRealtime()+60000;
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        int total=0;
        while(SystemClock.elapsedRealtime()<until){
            if(Thread.currentThread().isInterrupted()||!current.getAsBoolean())throw new InterruptedIOException();
            Bundle b=request(method,arg,key,current);
            method="poll";arg=null;
            String state=b.getString("status","");
            if("waiting".equals(state))continue;
            if(!"data".equals(state))throw new IOException("Project channel: "+state);
            byte[] chunk=Base64.getDecoder().decode(b.getString("data"));
            total+=chunk.length;
            if(total<=8388608)bytes.write(chunk);
            if(b.getBoolean("complete")){
                if(total>8388608)throw new IOException("Project response exceeds 8 MiB");
                return new String(bytes.toByteArray(),StandardCharsets.UTF_8);
            }
        }
        throw new IOException("Project response pending. Do not replay.");
    }
}

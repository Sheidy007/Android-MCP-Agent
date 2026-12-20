package dev.local.mcpagent;
import android.content.Context;
import android.content.pm.*;
import android.util.Base64;
import io.github.muntashirakon.adb.AdbStream;
import org.json.JSONObject;
import java.io.*;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.HttpsURLConnection;

/** Generic device-side ADB shell and single-device file/package operations. */
final class AdbOperations {
    private static final int MAX_OUTPUT=256*1024, MAX_INLINE=1024*1024, MAX_DOWNLOAD=256*1024*1024;
    private static final ScheduledThreadPoolExecutor TIMER=new ScheduledThreadPoolExecutor(1,r->{Thread t=new Thread(r,"ADB-deadline");t.setDaemon(true);return t;});
    static {TIMER.setRemoveOnCancelPolicy(true);}
    private final Context context;
    private final LocalAdb adb;
    private final LocalShellClient local;
    AdbOperations(Context context,LocalAdb adb){this(context,adb,null);}
    AdbOperations(Context context,LocalAdb adb,LocalShellClient local){this.context=context;this.adb=adb;this.local=local;}
    static final class Result {
        int exit=-1;
        boolean truncated,timedOut;
        String stdout="",stderr="";
        JSONObject json()throws Exception{return new JSONObject().put("exit_code",exit).put("stdout",stdout).put("stderr",stderr).put("truncated",truncated).put("outcome",exit<0?"unknown":exit==0?"success":"failed").put("timed_out",timedOut);}
    }
    static final class RawResult{
        int exit=-1;boolean truncated,timedOut;byte[] stdout,stderr;
    }
    Result shell(String command)throws Exception{return shell(command,30,true);}
    Result shell(String command,int timeout,boolean privileged)throws Exception{
        RawResult raw=runRaw(command,MAX_OUTPUT,timeout,privileged);
        Result result=new Result();result.exit=raw.exit;result.truncated=raw.truncated;result.timedOut=raw.timedOut;
        result.stdout=new String(raw.stdout,StandardCharsets.UTF_8);result.stderr=new String(raw.stderr,StandardCharsets.UTF_8);return result;
    }
    byte[] capturePng()throws Exception{
        RawResult raw=runRaw("screencap -p",32*1024*1024,20,false);
        if(raw.exit!=0||raw.truncated||raw.stdout.length==0)throw new IOException("screencap failed");
        return raw.stdout;
    }
    byte[] captureClip(int w,int h)throws Exception{
        if(w<16||h<16||w>720||h>720||w%16!=0||h%16!=0)throw new IOException("Invalid video size");
        String path="/data/local/tmp/mcp-frame-"+UUID.randomUUID()+".mp4";
        // Restrict file mode and remove temporary clip on normal shell exit.
        String cmd="umask 077; trap 'rm -f "+path+"' EXIT; screenrecord --size "+w+"x"+h+
            " --bit-rate 400000 --time-limit 2 "+path+" && cat "+path;
        try{
            RawResult r=runRaw(cmd,MAX_OUTPUT,12,true);
            if(r.exit!=0||r.truncated||r.stdout==null||r.stdout.length<12||
                r.stdout[4]!='f'||r.stdout[5]!='t'||r.stdout[6]!='y'||r.stdout[7]!='p')
                throw new IOException("H.264 capture did not return a complete MP4");
            return r.stdout;
        }finally{
            if(!Thread.currentThread().isInterrupted())try{shell("rm -f "+path,3,true);}catch(Exception ignored){}
        }
    }
    private RawResult runRaw(String command,int maxOutput,int timeout,boolean privileged)throws Exception{
        byte[] utf=command.getBytes(StandardCharsets.UTF_8);
        if(utf.length==0||utf.length>8192||command.indexOf('\0')>=0)throw new IOException("Command must contain 1–8192 UTF-8 bytes");
        if(local!=null)return local.shell(command,maxOutput,timeout,privileged);
        // ASCII destination avoids LibADB's character-vs-byte allocation problem.
        String encoded=Base64.encodeToString(utf,Base64.NO_WRAP);
        String destination="shell,v2,raw:sh -c \"$(printf %s "+encoded+" | base64 -d)\"";
        if(destination.length()+1>adb.maxData())throw new IOException("Command exceeds negotiated ADB packet size");
        RawResult result=new RawResult();
        long budget=TimeUnit.SECONDS.toNanos(Math.max(1,Math.min(90,timeout)));
        long started=System.nanoTime();
        AdbStream stream=adb.service(destination,timeout);
        AtomicBoolean expired=new AtomicBoolean(false);
        ScheduledFuture<?> alarm=TIMER.schedule(()->{
            expired.set(true);try{stream.close();}catch(IOException ignored){}
        },Math.max(1,budget-(System.nanoTime()-started)),TimeUnit.NANOSECONDS);
        try{
            byte[] eof={4,0,0,0,0};
            try{stream.write(eof,0,eof.length);stream.flush();}catch(IOException ignored){}
            ShellV2Reader.Decoded decoded=ShellV2Reader.read(stream.openInputStream(),maxOutput);
            result.exit=decoded.exit;result.truncated=decoded.truncated;
            result.stdout=decoded.stdout;result.stderr=decoded.stderr;
            result.timedOut=expired.get()&&decoded.exit<0;
        }catch(IOException e){
            if(!expired.get())throw e;
            result.timedOut=true;result.stdout=new byte[0];result.stderr=new byte[0];
        }finally{
            alarm.cancel(false);
            try{stream.close();}catch(IOException ignored){}
        }
        return result;
    }
    JSONObject agentInfo()throws Exception{
        PackageInfo info=context.getPackageManager().getPackageInfo(context.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
        JSONObject result=new JSONObject().put("package",info.packageName).put("version_name",info.versionName).put("version_code",info.getLongVersionCode());
        if(info.signingInfo!=null&&info.signingInfo.getApkContentsSigners().length>0)
            result.put("certificate_sha256",hex(MessageDigest.getInstance("SHA-256").digest(info.signingInfo.getApkContentsSigners()[0].toByteArray())));
        return result;
    }
    JSONObject push(JSONObject args)throws Exception{
        String remote=path(args.getString("path"));
        boolean url=args.has("url"),data=args.has("data_base64");
        if(url==data)throw new IOException("Provide either url and sha256, or data_base64");
        if(url){
            File tmp=download(args.getString("url"),args.getString("sha256"));
            try(FileInputStream in=new FileInputStream(tmp)){sendFile(remote,in);return new JSONObject().put("path",remote).put("bytes",tmp.length());}
            finally{tmp.delete();}
        }
        String raw=args.getString("data_base64");
        if(raw.length()>1400000)throw new IOException("Inline file exceeds 1 MiB");
        byte[] bytes=Base64.decode(raw,Base64.DEFAULT);
        if(bytes.length>MAX_INLINE)throw new IOException("Inline file exceeds 1 MiB");
        try(InputStream in=new ByteArrayInputStream(bytes)){sendFile(remote,in);}
        return new JSONObject().put("path",remote).put("bytes",bytes.length);
    }
    JSONObject pull(String remote)throws Exception{
        remote=path(remote);
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        if(local!=null){
            byte[] b=local.pull(remote);
            return new JSONObject().put("path",remote).put("bytes",b.length).put("sha256",hex(MessageDigest.getInstance("SHA-256").digest(b))).put("data_base64",Base64.encodeToString(b,Base64.NO_WRAP));
        }
        try(AdbStream s=adb.service("sync:");DataInputStream in=new DataInputStream(s.openInputStream())){
            sendPacket(s,"RECV",remote.getBytes(StandardCharsets.UTF_8));
            for(;;){
                Header h=readHeader(in);
                if(h.id.equals("DONE"))break;
                if(h.id.equals("FAIL"))throw new IOException("ADB sync RECV failed");
                if(!h.id.equals("DATA")||h.value<0||h.value>65536||out.size()+h.value>MAX_INLINE)throw new IOException("File exceeds 1 MiB or invalid sync response");
                byte[] b=new byte[h.value];in.readFully(b);out.write(b);
            }
        }
        byte[] b=out.toByteArray();
        return new JSONObject().put("path",remote).put("bytes",b.length).put("sha256",hex(MessageDigest.getInstance("SHA-256").digest(b))).put("data_base64",Base64.encodeToString(b,Base64.NO_WRAP));
    }
    Result install(JSONObject args)throws Exception{
        boolean url=args.has("url"),local=args.has("path");
        if(url==local)throw new IOException("Provide either an APK path or HTTPS URL and SHA-256");
        String remote=local?path(args.getString("path")):"/data/local/tmp/mcp-"+UUID.randomUUID()+".apk";
        try {
            if(url){
                File tmp=download(args.getString("url"),args.getString("sha256"));
                try(FileInputStream in=new FileInputStream(tmp)){
                    PackageManager pm=context.getPackageManager();
                    PackageInfo incoming=pm.getPackageArchiveInfo(tmp.getAbsolutePath(),PackageManager.GET_SIGNING_CERTIFICATES);
                    if(incoming==null)throw new IOException("Not a valid APK");
                    if(incoming.packageName.equals(context.getPackageName())){
                        PackageInfo current=pm.getPackageInfo(context.getPackageName(),PackageManager.GET_SIGNING_CERTIFICATES);
                        if(current.signingInfo==null||incoming.signingInfo==null||
                            !Arrays.equals(current.signingInfo.getApkContentsSigners(),incoming.signingInfo.getApkContentsSigners()))
                            throw new IOException("Agent certificate mismatch; cannot update in place");
                        if(incoming.getLongVersionCode()<current.getLongVersionCode())throw new IOException("APK downgrade");
                    }
                    sendFile(remote,in);
                }finally{tmp.delete();}
            }
            return shell("pm install -r "+quote(remote),90,true);
        }finally{if(url)try{shell("rm -f "+quote(remote));}catch(Exception ignored){}}
    }
    private File download(String address,String checksum)throws Exception{
        if(!checksum.matches("[a-fA-F0-9]{64}"))throw new IOException("Expected SHA-256 is required");
        URL u=new URL(address);
        if(!"https".equalsIgnoreCase(u.getProtocol())||u.getUserInfo()!=null)throw new IOException("Use HTTPS without embedded credentials");
        File tmp=File.createTempFile("mcp-transfer-",".apk",context.getCacheDir());
        HttpsURLConnection c=(HttpsURLConnection)u.openConnection();
        c.setConnectTimeout(12000);c.setReadTimeout(20000);c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent","Android-MCP-Agent/0.4.2");
        boolean ok=false;
        try{
            int code=c.getResponseCode();if(code!=200)throw new IOException("Download HTTP "+code);
            if(c.getContentLengthLong()>MAX_DOWNLOAD)throw new IOException("File exceeds 256 MiB");
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(InputStream in=c.getInputStream();FileOutputStream out=new FileOutputStream(tmp)){
                byte[] b=new byte[65536];long count=0;
                for(int n;(n=in.read(b))!=-1;){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    count+=n;if(count>MAX_DOWNLOAD)throw new IOException("File exceeds 256 MiB");
                    digest.update(b,0,n);out.write(b,0,n);
                }
            }
            if(!hex(digest.digest()).equalsIgnoreCase(checksum))throw new IOException("SHA-256 mismatch");
            ok=true;return tmp;
        }finally{c.disconnect();if(!ok)tmp.delete();}
    }
    private void sendFile(String remote,InputStream source)throws Exception{
        if(local!=null){local.push(remote,source);return;}
        try(AdbStream s=adb.service("sync:");DataInputStream in=new DataInputStream(s.openInputStream())){
            sendPacket(s,"SEND",(remote+",33188").getBytes(StandardCharsets.UTF_8)); // S_IFREG | 0644
            int chunk=Math.min(32768,adb.maxData()-8);
            if(chunk<=0)throw new IOException("Invalid ADB payload size");
            byte[] b=new byte[chunk];
            for(int n;(n=source.read(b))!=-1;){
                if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                sendPacket(s,"DATA",Arrays.copyOf(b,n));
            }
            byte[] done=packet("DONE",(int)(System.currentTimeMillis()/1000L),null);
            s.write(done,0,done.length);s.flush();
            if(!readHeader(in).id.equals("OKAY"))throw new IOException("ADB sync SEND failed");
        }
    }
    private void sendPacket(AdbStream s,String id,byte[] data)throws Exception{
        byte[] b=packet(id,data.length,data);
        if(b.length>adb.maxData())throw new IOException("Sync packet exceeds negotiated size");
        s.write(b,0,b.length);s.flush();
    }
    private static byte[] packet(String id,int value,byte[] data){
        ByteBuffer b=ByteBuffer.allocate(8+(data==null?0:data.length)).order(ByteOrder.LITTLE_ENDIAN);
        b.put(id.getBytes(StandardCharsets.US_ASCII));b.putInt(value);if(data!=null)b.put(data);return b.array();
    }
    private static final class Header{String id;int value;Header(String id,int value){this.id=id;this.value=value;}}
    private static Header readHeader(DataInputStream in)throws IOException{
        byte[] b=new byte[8];in.readFully(b);return new Header(new String(b,0,4,StandardCharsets.US_ASCII),ByteBuffer.wrap(b,4,4).order(ByteOrder.LITTLE_ENDIAN).getInt());
    }
    private static String path(String s)throws IOException{
        if(!s.startsWith("/")||s.getBytes(StandardCharsets.UTF_8).length>1024||s.indexOf('\0')>=0||s.indexOf('\n')>=0||s.indexOf('\r')>=0)throw new IOException("Use an absolute Android file path");
        return s;
    }
    private static String quote(String s){return "'"+s.replace("'","'\\''")+"'";}
    private static String hex(byte[] b){StringBuilder out=new StringBuilder();for(byte x:b)out.append(String.format(Locale.ROOT,"%02x",x&255));return out.toString();}
}

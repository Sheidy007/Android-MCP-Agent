package dev.local.mcpagent;

import android.content.Context;
import io.github.muntashirakon.adb.AdbStream;
import org.json.JSONObject;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** One reusable shell-v2 connection, with no TCP listener or external daemon. */
final class FastUiClient implements Closeable {
    private final Context context;
    private final LocalAdb adb;
    private volatile AdbStream stream;
    private DataInputStream input;
    private final ByteArrayOutputStream line=new ByteArrayOutputStream();
    private byte[] packet=new byte[0];
    private int cursor=0;
    private static final String PREFIX="MCPUI:";
    FastUiClient(Context context,LocalAdb adb){this.context=context;this.adb=adb;}
    private void ensureStarted()throws Exception{
        if(stream!=null&&!stream.isClosed())return;
        close();
        String apk=context.getApplicationInfo().sourceDir;
        if(!apk.startsWith("/")||apk.indexOf('\n')>=0)throw new IOException("Invalid APK path");
        String quoted="'"+apk.replace("'","'\\''")+"'";
        String command="shell,v2,raw:CLASSPATH="+quoted+" app_process /system/bin dev.local.mcpagent.FastUiMain";
        stream=adb.service(command);
        input=new DataInputStream(stream.openInputStream());line.reset();packet=new byte[0];cursor=0;
        JSONObject hello=readReply();
        if(!hello.optBoolean("ok")||hello.optInt("protocol")!=1)throw new IOException(hello.optString("error","Fast UI protocol unavailable"));
    }
    synchronized JSONObject request(JSONObject req)throws Exception{
        try{
            ensureStarted();
            byte[] bytes=(req.toString()+"\n").getBytes(StandardCharsets.UTF_8);
            if(bytes.length>95000)throw new IOException("UI request exceeds 95 KB");
            AdbStream s=stream;int max=Math.min(adb.maxData()-5,16384);
            if(max<=0)throw new IOException("Invalid ADB packet limit");
            for(int offset=0;offset<bytes.length;){
                int n=Math.min(max,bytes.length-offset);
                byte[] frame=ByteBuffer.allocate(5+n).order(ByteOrder.LITTLE_ENDIAN).put((byte)0).putInt(n).put(bytes,offset,n).array();
                s.write(frame,0,frame.length);s.flush();offset+=n;
            }
            return readReply();
        }catch(Exception e){close();throw e;}
    }
    private JSONObject readReply()throws Exception{
        for(;;){
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("UI request interrupted");
            if(cursor>=packet.length){
                byte[] h=new byte[5];input.readFully(h);
                int id=h[0]&255,n=ByteBuffer.wrap(h,1,4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                if(n<0||n>4*1024*1024)throw new IOException("Invalid shell packet");
                byte[] p=new byte[n];input.readFully(p);
                if(id==3)throw new IOException("Fast UI worker exited (code "+(p.length==1?(p[0]&255):"unknown")+")");
                if(id!=1)continue;
                packet=p;cursor=0;
            }
            while(cursor<packet.length){
                int b=packet[cursor++]&255;
                if(b=='\n'){
                    String s=line.toString("UTF-8");line.reset();
                    if(s.startsWith(PREFIX))return new JSONObject(s.substring(PREFIX.length()));
                }else{
                    if(line.size()>3*1024*1024)throw new IOException("Fast UI response exceeds limit");
                    line.write(b);
                }
            }
        }
    }
    @Override public void close(){
        AdbStream s=stream;stream=null;
        if(s!=null)try{s.close();}catch(IOException ignored){}
    }
}

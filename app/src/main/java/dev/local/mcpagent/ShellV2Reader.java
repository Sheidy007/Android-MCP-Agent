package dev.local.mcpagent;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Bounded streaming decoder. EOF without EXIT is unknown, never success. */
final class ShellV2Reader {
    static final class Decoded {
        int exit=-1;
        boolean truncated,incomplete;
        byte[] stdout,stderr;
    }
    static Decoded read(InputStream input,int max)throws IOException{
        if(max<1)throw new IllegalArgumentException("Invalid output limit");
        Decoded r=new Decoded();
        ByteArrayOutputStream stdout=new ByteArrayOutputStream(),stderr=new ByteArrayOutputStream();
        DataInputStream in=new DataInputStream(input);
        byte[] h=new byte[5],buf=new byte[8192];
        try{
            for(;;){
                in.readFully(h);
                int id=h[0]&255,n=ByteBuffer.wrap(h,1,4).order(ByteOrder.LITTLE_ENDIAN).getInt();
                if(n<0||n>16*1024*1024)throw new IOException("Invalid shell-v2 packet length");
                if(id==3){
                    if(n!=1)throw new IOException("Invalid shell exit packet");
                    r.exit=in.readUnsignedByte();break;
                }
                ByteArrayOutputStream out=id==1?stdout:id==2?stderr:null;
                while(n>0){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    int read=in.read(buf,0,Math.min(n,buf.length));
                    if(read<0)throw new EOFException();
                    if(read==0)continue;
                    n-=read;
                    if(out!=null){
                        int keep=Math.min(read,Math.max(0,max-stdout.size()-stderr.size()));
                        out.write(buf,0,keep);if(keep<read)r.truncated=true;
                    }
                }
            }
        }catch(EOFException e){r.incomplete=true;}
        r.stdout=stdout.toByteArray();r.stderr=stderr.toByteArray();
        return r;
    }
}

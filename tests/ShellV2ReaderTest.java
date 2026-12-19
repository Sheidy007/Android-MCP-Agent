package dev.local.mcpagent;
import java.io.*;
import java.nio.charset.StandardCharsets;

public final class ShellV2ReaderTest {
    static byte[] frame(int id,byte[] b)throws IOException{
        ByteArrayOutputStream out=new ByteArrayOutputStream();out.write(id);
        int n=b.length;for(int i=0;i<4;i++)out.write((n>>>(8*i))&255);
        out.write(b);return out.toByteArray();
    }
    static byte[] bytes(String s){return s.getBytes(StandardCharsets.UTF_8);}
    static ShellV2Reader.Decoded run(int max,byte[]... packets)throws IOException{
        ByteArrayOutputStream b=new ByteArrayOutputStream();for(byte[] p:packets)b.write(p);
        return ShellV2Reader.read(new ByteArrayInputStream(b.toByteArray()),max);
    }
    static void check(boolean ok){if(!ok)throw new AssertionError();}
    public static void main(String[] args)throws Exception{
        var r=run(100,frame(1,bytes("out")),frame(2,bytes("err")),frame(3,new byte[]{7}));
        check(r.exit==7&&!r.incomplete&&new String(r.stdout).equals("out")&&new String(r.stderr).equals("err"));
        r=run(100,frame(1,bytes("done")));check(r.exit==-1&&r.incomplete&&new String(r.stdout).equals("done"));
        r=run(3,frame(1,bytes("12345")),frame(2,bytes("err")),frame(3,new byte[]{0}));
        check(r.exit==0&&r.truncated&&r.stdout.length==3&&r.stderr.length==0);
        r=run(100,new byte[]{1,5,0,0,0,65,66});check(r.exit==-1&&r.incomplete&&new String(r.stdout).equals("AB"));
        try{run(100,new byte[]{1,-1,-1,-1,-1});throw new AssertionError("invalid length accepted");}catch(IOException expected){}
        try{run(100,frame(3,new byte[]{0,1}));throw new AssertionError("invalid exit accepted");}catch(IOException expected){}
        System.out.println("ShellV2Reader: six regression checks passed");
    }
}

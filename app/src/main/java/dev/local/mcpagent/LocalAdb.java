package dev.local.mcpagent;

import android.os.Build;
import android.util.Base64;
import java.security.KeyFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import io.github.muntashirakon.adb.AbsAdbConnectionManager;
import io.github.muntashirakon.adb.AdbStream;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.util.concurrent.TimeUnit;
import java.util.Date;
import java.text.SimpleDateFormat;
import java.util.Locale;
import java.util.TimeZone;
import javax.security.auth.x500.X500Principal;

/** Loopback-only ADB. The identity persists in encrypted local settings. */
final class LocalAdb extends AbsAdbConnectionManager {
    private static volatile LocalAdb instance;
    private final KeyPair identity;
    private final Certificate cert;
    static synchronized LocalAdb get() throws Exception {
        if (instance == null) instance = new LocalAdb();
        return instance;
    }
    static void disconnectExisting(){
        LocalAdb c;
        c=instance;
        if(c!=null)new Thread(()->{try{c.disconnect();}catch(Exception ignored){}},"ADB-stop").start();
    }
    private LocalAdb() throws Exception {
        setApi(Build.VERSION.SDK_INT);
        setHostAddress("127.0.0.1");
        setTimeout(12, TimeUnit.SECONDS);
        String stored=LocalStore.getSecret("adb_private"), certificate=LocalStore.get("adb_certificate","");
        if(!stored.isEmpty()&&!certificate.isEmpty()){
            cert=CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(Base64.decode(certificate,Base64.NO_WRAP)));
            identity=new KeyPair(cert.getPublicKey(),KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.decode(stored,Base64.NO_WRAP))));
        }else{
            KeyPairGenerator g=KeyPairGenerator.getInstance("RSA");g.initialize(2048);
            identity=g.generateKeyPair();cert=selfSigned(identity);
            LocalStore.putSecret("adb_private",Base64.encodeToString(identity.getPrivate().getEncoded(),Base64.NO_WRAP));
            LocalStore.prefs().edit().putString("adb_certificate",Base64.encodeToString(cert.getEncoded(),Base64.NO_WRAP)).commit();
        }
    }
    @Override protected PrivateKey getPrivateKey() { return identity.getPrivate(); }
    @Override protected Certificate getCertificate() { return cert; }
    @Override protected String getDeviceName() { return "Android ADB MCP"; }
    boolean pairSelf(int port, String code) throws Exception { return pair("127.0.0.1", port, code); }
    boolean connectAuto(android.content.Context context)throws Exception{
        if(!LocalStore.prefs().getBoolean("paired",false))throw new IOException("Initial pairing required");
        if(isConnected())return true;
        int port=SelfAdbDiscovery.discover(context,5000);
        // Never connect to the resolved network address, even when local.
        // The existing paired identity authenticates the loopback connection.
        return connectSelf(port);
    }
    boolean connectSelf(int port) throws Exception {
        // Dispose of a stale connection even if isConnected() is already false.
        // Calls during MCP run on the service's serial command executor.
        try{disconnect();}catch(IOException ignored){}
        boolean ok=connect("127.0.0.1", port);
        if(ok)LocalStore.prefs().edit().putInt("adb_port",port).apply();
        return ok;
    }
    // Fixed UI tools and raw ADB services.
    byte[] readService(String service, int max) throws Exception {
        if (service.getBytes(StandardCharsets.UTF_8).length > 100)
            throw new IOException("ADB command too long for LibADB 3.1.1");
        try (AdbStream stream = service(service); InputStream in = stream.openInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) != -1;) {
                if (out.size() + n > max) throw new IOException("ADB response exceeds limit");
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        }
    }
    String shell(String cmd) throws Exception {
        return new String(readService("shell:" + cmd, 128 * 1024), StandardCharsets.UTF_8).trim();
    }
    AdbStream service(String destination)throws Exception{return service(destination,8);}
    AdbStream service(String destination,int seconds)throws Exception{
        return TransportDeadline.open(1000L*Math.max(1,Math.min(8,seconds)),()->openStream(destination));
    }
    int maxData()throws Exception{return getAdbConnection().getMaxData();}
    // Minimal RFC 5280 self-signed certificate using standard Java crypto.
    private static Certificate selfSigned(KeyPair pair) throws Exception {
        byte[] alg = {0x30,0x0d,0x06,0x09,0x2a,(byte)0x86,0x48,(byte)0x86,(byte)0xf7,0x0d,0x01,0x01,0x0b,0x05,0x00};
        byte[] name = new X500Principal("CN=Android ADB MCP").getEncoded();
        long now = System.currentTimeMillis();
        byte[] validity = der(0x30, join(time(now-86400000L), time(now+365L*86400000L)));
        byte[] serial = java.math.BigInteger.valueOf(now).toByteArray();
        byte[] tbs = der(0x30, join(der(0x02,serial),alg,name,validity,name,pair.getPublic().getEncoded()));
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(pair.getPrivate()); signature.update(tbs);
        byte[] encoded = der(0x30,join(tbs,alg,der(0x03,join(new byte[]{0},signature.sign()))));
        Certificate result = CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(encoded));
        result.verify(pair.getPublic());
        return result;
    }
    private static byte[] time(long ms) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMddHHmmss'Z'",Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return der(0x18,f.format(new Date(ms)).getBytes(StandardCharsets.US_ASCII));
    }
    private static byte[] join(byte[]... arrays) throws IOException {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        for(byte[] a:arrays)out.write(a); return out.toByteArray();
    }
    private static byte[] der(int tag,byte[] value) {
        ByteArrayOutputStream out=new ByteArrayOutputStream(); out.write(tag);
        int n=value.length;
        if(n<128)out.write(n); else {
            int bytes=0; for(int v=n;v!=0;v>>>=8)bytes++;
            out.write(0x80|bytes); for(int i=bytes-1;i>=0;i--)out.write(n>>>(8*i));
        }
        out.write(value,0,n); return out.toByteArray();
    }
}

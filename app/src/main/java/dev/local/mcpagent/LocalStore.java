package dev.local.mcpagent;
import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import java.security.KeyStore;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

final class LocalStore {
    private static final String ALIAS="mcp-local-settings-v1";
    static SharedPreferences prefs(){return AgentApp.get().getSharedPreferences("mcp_local",Context.MODE_PRIVATE);}
    static String get(String name,String fallback){return prefs().getString(name,fallback);}
    static synchronized void putSecret(String name,String value)throws Exception{
        if(value==null||value.isEmpty()){prefs().edit().remove(name).apply();return;}
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,key());
        c.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        byte[] iv=c.getIV(), data=c.doFinal(value.getBytes(StandardCharsets.UTF_8));
        if(iv.length!=12)throw new IllegalStateException("IV");
        byte[] encoded=new byte[iv.length+data.length];
        System.arraycopy(iv,0,encoded,0,iv.length);
        System.arraycopy(data,0,encoded,iv.length,data.length);
        if(!prefs().edit().putString(name,Base64.encodeToString(encoded,Base64.NO_WRAP)).commit())throw new IllegalStateException("Settings write failed");
    }
    static synchronized String getSecret(String name)throws Exception{
        String text=get(name,"");if(text.isEmpty())return "";
        byte[] blob=Base64.decode(text,Base64.NO_WRAP);
        if(blob.length<29)throw new IllegalStateException("Settings damaged");
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Arrays.copyOfRange(blob,0,12)));
        c.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        return new String(c.doFinal(blob,12,blob.length-12),StandardCharsets.UTF_8);
    }
    private static SecretKey key()throws Exception{
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(ks.containsAlias(ALIAS))return (SecretKey)ks.getKey(ALIAS,null);
        KeyGenerator g=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
          .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }
}

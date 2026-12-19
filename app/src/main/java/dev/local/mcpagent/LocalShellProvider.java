package dev.local.mcpagent;

import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.*;

/** One-shot binder delivery from the explicitly started local shell worker. */
public final class LocalShellProvider extends ContentProvider {
    @Override public boolean onCreate(){return true;}
    @Override public Bundle call(String method,String arg,Bundle extras){
        if(Binder.getCallingUid()!=2000||!"attach".equals(method)||extras==null)
            throw new SecurityException("Only the pending local shell activation may attach");
        return LocalShellClient.accept(arg,extras.getBinder("worker"));
    }
    @Override public Cursor query(Uri uri,String[] p,String s,String[] a,String sort){throw new UnsupportedOperationException();}
    @Override public String getType(Uri uri){throw new UnsupportedOperationException();}
    @Override public Uri insert(Uri uri,ContentValues v){throw new UnsupportedOperationException();}
    @Override public int delete(Uri uri,String s,String[] a){throw new UnsupportedOperationException();}
    @Override public int update(Uri uri,ContentValues v,String s,String[] a){throw new UnsupportedOperationException();}
}

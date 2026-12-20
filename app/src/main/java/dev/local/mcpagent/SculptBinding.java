package dev.local.mcpagent;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.IBinder;

/** Main thread owns registration. Never opens an activity, a scene or a bridge socket. */
final class SculptBinding {
    private static final String PKG="org.sculptforge.app";
    private final Context owner;
    private final Runnable changed, retry;
    private ServiceConnection registration;
    private volatile boolean bound;
    SculptBinding(Context owner,Runnable changed,Runnable retry){this.owner=owner;this.changed=changed;this.retry=retry;}
    boolean connected(){return bound;}
    void attach(){
        if(registration!=null)return;
        Intent intent=new Intent("org.sculptforge.app.SCULPT_SESSION")
            .setClassName(PKG,PKG+".SculptSessionService");
        ServiceConnection link=new ServiceConnection(){
            @Override public void onServiceConnected(ComponentName name,IBinder binder){
                if(registration!=this)return;
                bound=true;changed.run();
            }
            @Override public void onServiceDisconnected(ComponentName name){
                if(registration!=this)return;
                bound=false;changed.run(); // Android reconnects an existing binding.
            }
            @Override public void onBindingDied(ComponentName name){
                if(registration==this){detach();changed.run();retry.run();}
            }
            @Override public void onNullBinding(ComponentName name){
                if(registration==this){detach();changed.run();}
            }
        };
        registration=link;
        try{
            if(owner.bindService(intent,link,Context.BIND_AUTO_CREATE))return;
        }catch(RuntimeException ignored){ /* older or disabled bridge */ }
        detach();
    }
    void detach(){
        ServiceConnection old=registration;
        registration=null;bound=false;
        if(old!=null)try{owner.unbindService(old);}catch(RuntimeException ignored){}
    }
}

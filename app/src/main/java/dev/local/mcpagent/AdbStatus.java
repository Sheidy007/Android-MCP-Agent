package dev.local.mcpagent;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Single-flight snapshot. No UI or diagnostic caller ever waits for LibADB. */
final class AdbStatus {
    private static final ExecutorService probe=Executors.newSingleThreadExecutor();
    private static final AtomicBoolean pending=new AtomicBoolean();
    private static volatile Boolean last;
    private static volatile long sampled;
    static Boolean snapshot(){
        long age=System.nanoTime()-sampled;
        if((last==null||age>700_000_000L)&&pending.compareAndSet(false,true)){
            probe.execute(()->{
                try{last=LocalAdb.get().isConnected();}
                catch(Exception|LinkageError e){last=false;}
                finally{sampled=System.nanoTime();pending.set(false);}
            });
        }
        return age>3_000_000_000L?null:last;
    }
}

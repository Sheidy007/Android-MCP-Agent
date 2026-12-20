package dev.local.mcpagent;

import java.io.Closeable;
import java.io.InterruptedIOException;
import java.util.concurrent.*;

/** Interrupt LibADB's Object.wait during OPEN, before the read timer exists.
 * The monitor prevents a late timer interrupting a subsequent command. */
final class TransportDeadline {
    private static final ScheduledThreadPoolExecutor timer=new ScheduledThreadPoolExecutor(1,r->{
        Thread t=new Thread(r,"ADB-open-deadline");t.setDaemon(true);return t;
    });
    static {timer.setRemoveOnCancelPolicy(true);}
    private final Thread owner=Thread.currentThread();
    private boolean done,expired;
    private synchronized void alarm(){
        if(!done){expired=true;owner.interrupt();}
    }
    private synchronized boolean finish(){
        done=true;
        return expired;
    }
    static <T extends Closeable> T open(long millis,Callable<T> task)throws Exception{
        if(Thread.currentThread().isInterrupted())throw new InterruptedIOException("ADB cancelled");
        TransportDeadline guard=new TransportDeadline();
        ScheduledFuture<?> alarm=timer.schedule(guard::alarm,millis,TimeUnit.MILLISECONDS);
        T result=null;
        try{
            result=task.call();
        }catch(Exception e){
            if(!guard.finish())throw e;
            throw timeout(e);
        }finally{
            guard.finish();
            alarm.cancel(false);
        }
        if(guard.expired||Thread.currentThread().isInterrupted()){
            if(result!=null)try{result.close();}catch(Exception ignored){}
            if(guard.expired)throw timeout(null);
            throw new InterruptedIOException("ADB cancelled after open; outcome unknown");
        }
        return result;
    }
    private static InterruptedIOException timeout(Exception cause){
        Thread.interrupted();
        InterruptedIOException e=new InterruptedIOException("ADB stream open timed out; outcome unknown, do not replay");
        if(cause!=null)e.initCause(cause);
        return e;
    }
}

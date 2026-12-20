package dev.local.mcpagent;

import java.io.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class TransportDeadlineTest {
    public static void main(String[] args)throws Exception{
        Object monitor=new Object();
        long start=System.nanoTime();
        try{
            TransportDeadline.open(60,()->{
                synchronized(monitor){monitor.wait(5000);}
                return (Closeable)()->{};
            });
            throw new AssertionError("hung open accepted");
        }catch(InterruptedIOException expected){}
        if(Thread.interrupted()||System.nanoTime()-start>3000000000L)throw new AssertionError("deadline missed");
        AtomicBoolean closed=new AtomicBoolean();
        try{
            TransportDeadline.open(60,()->{
                try{Thread.sleep(5000);}catch(InterruptedException ignored){}
                return (Closeable)()->closed.set(true);
            });
            throw new AssertionError("late stream accepted");
        }catch(InterruptedIOException expected){}
        if(!closed.get())throw new AssertionError("late stream leaked");
        for(int i=0;i<200;i++)TransportDeadline.open(200,()->(Closeable)()->{}).close();
        Thread.sleep(300);
        if(Thread.interrupted())throw new AssertionError("late alarm hit next command");
    }
}

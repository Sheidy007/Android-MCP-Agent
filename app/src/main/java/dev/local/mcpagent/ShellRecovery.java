package dev.local.mcpagent;

/** In-memory retry state for a user-authorized, running foreground session. */
final class ShellRecovery {
    private boolean enabled;
    private long next;
    private long delay=2000;
    synchronized void enable(){enabled=true;next=0;delay=2000;}
    synchronized void disable(){enabled=false;next=0;delay=2000;}
    synchronized boolean enabled(){return enabled;}
    synchronized boolean due(long now){return enabled&&now>=next;}
    synchronized void failed(long now){
        if(!enabled)return;
        next=now+delay;
        delay=Math.min(60000,delay*2);
    }
    synchronized void succeeded(){if(enabled){next=0;delay=2000;}}
    // A real transport or screen-state change may bring back ADB early. Keep the
    // exponential delay for subsequent failures, and never reauthorize STOP.
    synchronized void retryNow(){if(enabled)next=0;}
    synchronized long remaining(long now){return enabled?Math.max(0,next-now):0;}
}

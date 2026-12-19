package dev.local.mcpagent;

public final class ShellRecoveryTest {
    private static void check(boolean b){if(!b)throw new AssertionError();}
    public static void main(String[] args){
        ShellRecovery r=new ShellRecovery();
        check(!r.enabled()&&!r.due(100));
        r.enable();check(r.due(100));
        r.failed(100);check(!r.due(2099)&&r.due(2100)&&r.remaining(100)==2000);
        r.failed(2100);check(r.remaining(2100)==4000);
        r.retryNow();check(r.due(2100));r.failed(2100);check(r.remaining(2100)==8000);
        r.succeeded();r.failed(2100);r.failed(4100);check(r.remaining(4100)==4000);
        r.retryNow();check(r.due(4100));r.succeeded();
        long now=6100;
        for(int i=0;i<12;i++){check(r.due(now));r.failed(now);long wait=r.remaining(now);check(wait<=60000);now+=wait;}
        check(r.remaining(now)==0);
        r.succeeded();check(r.due(now));r.failed(now);check(r.remaining(now)==2000);
        r.disable();r.failed(now);r.retryNow();r.succeeded();check(!r.enabled()&&!r.due(Long.MAX_VALUE));
        r.enable();check(r.due(now));r.failed(now);check(r.remaining(now)==2000);
        System.out.println("ShellRecoveryTest OK");
    }
}

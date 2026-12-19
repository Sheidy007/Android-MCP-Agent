package dev.local.mcpagent;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.SystemClock;
import android.os.Build;
import java.io.IOException;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Discover only this phone's advertised wireless-debugging connect service. */
@SuppressWarnings("deprecation")
final class SelfAdbDiscovery {
    private static final String TYPE="_adb-tls-connect._tcp.";
    private static boolean local(InetAddress host){
        if(host==null||host.isAnyLocalAddress()||host.isMulticastAddress())return false;
        if(host.isLoopbackAddress())return true;
        try{return NetworkInterface.getByInetAddress(host)!=null;}
        catch(SocketException e){return false;}
    }
    private static boolean localService(NsdServiceInfo info){
        if(Build.VERSION.SDK_INT>=34){
            for(InetAddress addr:info.getHostAddresses())if(local(addr))return true;
            return false;
        }
        return local(info.getHost());
    }
    static int discover(Context context,int timeoutMs)throws Exception{
        NsdManager nsd=context.getSystemService(NsdManager.class);
        if(nsd==null)throw new IOException("mDNS unavailable");
        WifiManager wifi=context.getApplicationContext().getSystemService(WifiManager.class);
        WifiManager.MulticastLock multicast=null;
        BlockingQueue<NsdServiceInfo> queue=new LinkedBlockingQueue<>(32);
        Set<String> seen=ConcurrentHashMap.newKeySet();
        final boolean[] failed={false};
        NsdManager.DiscoveryListener listener=new NsdManager.DiscoveryListener(){
            public void onDiscoveryStarted(String type){}
            public void onDiscoveryStopped(String type){}
            public void onStartDiscoveryFailed(String type,int error){synchronized(failed){failed[0]=true;}}
            public void onStopDiscoveryFailed(String type,int error){}
            public void onServiceFound(NsdServiceInfo info){
                String type=info.getServiceType();
                if(type==null||!type.replaceFirst("\\.$","").equals("_adb-tls-connect._tcp"))return;
                if(seen.add(info.getServiceName()))queue.offer(info);
            }
            public void onServiceLost(NsdServiceInfo info){seen.remove(info.getServiceName());}
        };
        boolean started=false;
        try{
            if(wifi!=null){multicast=wifi.createMulticastLock("AndroidMCP-ADB-discovery");multicast.setReferenceCounted(false);multicast.acquire();}
            nsd.discoverServices(TYPE,NsdManager.PROTOCOL_DNS_SD,listener);started=true;
            long deadline=SystemClock.elapsedRealtime()+timeoutMs;
            while(SystemClock.elapsedRealtime()<deadline){
                synchronized(failed){if(failed[0])break;}
                NsdServiceInfo found=queue.poll(Math.min(200,Math.max(1,deadline-SystemClock.elapsedRealtime())),TimeUnit.MILLISECONDS);
                if(found==null)continue;
                CompletableFuture<NsdServiceInfo> result=new CompletableFuture<>();
                try{nsd.resolveService(found,new NsdManager.ResolveListener(){
                    public void onResolveFailed(NsdServiceInfo info,int error){result.complete(null);}
                    public void onServiceResolved(NsdServiceInfo info){result.complete(info);}
                });}catch(IllegalArgumentException e){continue;}
                NsdServiceInfo info;
                try{info=result.get(Math.min(2000,Math.max(1,deadline-SystemClock.elapsedRealtime())),TimeUnit.MILLISECONDS);}
                catch(TimeoutException e){break;}
                if(info!=null&&localService(info)&&info.getPort()>0&&info.getPort()<=65535)
                    return info.getPort();
            }
            throw new IOException("Local ADB port not discovered; enable wireless debugging or enter port manually");
        }finally{
            if(started)try{nsd.stopServiceDiscovery(listener);}catch(Exception ignored){}
            if(multicast!=null&&multicast.isHeld())multicast.release();
        }
    }
}

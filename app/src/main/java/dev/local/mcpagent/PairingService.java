package dev.local.mcpagent;

import android.app.*;
import android.content.*;
import android.os.*;
import java.util.UUID;
import java.util.concurrent.*;

/** User-started, time-limited discovery and one-time local pairing notification. */
public final class PairingService extends Service {
    static final String START="dev.local.mcpagent.PAIR_START",SUBMIT="dev.local.mcpagent.PAIR_SUBMIT",STOP="dev.local.mcpagent.PAIR_STOP";
    static volatile boolean running;
    static volatile String status="";
    private static final String CHANNEL="local_pairing", CODE="pair_code";
    private static final int ID=43;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService work=Executors.newSingleThreadExecutor();
    private volatile String token="";
    private volatile int port;
    private volatile long deadline;
    private volatile boolean pairing;
    @Override public IBinder onBind(Intent i){return null;}
    @Override public void onCreate(){
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(CHANNEL,"ADB pairing",NotificationManager.IMPORTANCE_HIGH));
    }
    private Notification notification(String message,boolean input){
        int imm=PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent cancel=PendingIntent.getService(this,10,new Intent(this,PairingService.class).setAction(STOP),imm);
        Notification.Builder b=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_status_mcp)
            .setContentTitle("Сопряжение Android MCP").setContentText(message).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(PendingIntent.getActivity(this,11,new Intent(this,MainActivity.class),imm))
            .addAction(new Notification.Action.Builder(null,"Отмена",cancel).build());
        if(input){
            Intent i=new Intent(this,PairingService.class).setAction(SUBMIT).putExtra("token",token).putExtra("port",port);
            PendingIntent p=PendingIntent.getForegroundService(this,12,i,PendingIntent.FLAG_MUTABLE|PendingIntent.FLAG_CANCEL_CURRENT);
            b.addAction(new Notification.Action.Builder(null,"Ввести код",p)
                .addRemoteInput(new RemoteInput.Builder(CODE).setLabel("6 цифр из окна Android").build()).build());
        }
        return b.build();
    }
    private void show(String s,boolean input){
        status=s;getSystemService(NotificationManager.class).notify(ID,notification(s,input));
    }
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(i==null){stopSelf();return START_NOT_STICKY;}
        String a=i.getAction();
        if(STOP.equals(a)){finish("Сопряжение отменено");return START_NOT_STICKY;}
        if(START.equals(a)){
            if(running)return START_NOT_STICKY;
            if(TunnelService.running||!getSystemService(NotificationManager.class).areNotificationsEnabled()){stopSelf();return START_NOT_STICKY;}
            running=true;pairing=false;token=UUID.randomUUID().toString();port=0;deadline=SystemClock.elapsedRealtime()+120000;
            status="Открой окно сопряжения в беспроводной отладке";
            startForeground(ID,notification(status,false));
            work.execute(()->discover());
            main.postDelayed(()->{if(running&&!pairing)finish("Время сопряжения истекло");},120000);
        }else if(SUBMIT.equals(a)){
            if(!running||pairing||port==0||SystemClock.elapsedRealtime()>deadline||
                !token.equals(i.getStringExtra("token"))||port!=i.getIntExtra("port",0)||TunnelService.running)return START_NOT_STICKY;
            Bundle r=RemoteInput.getResultsFromIntent(i);
            String code=r==null?"":String.valueOf(r.getCharSequence(CODE,"")).trim();
            if(!code.matches("[0-9]{6}")){show("Нужен шестизначный код",true);return START_NOT_STICKY;}
            pairing=true;token="";show("Сопряжение…",false);
            final int p=port;
            work.execute(()->{
                String message;
                try{
                    boolean ok=LocalAdb.get().pairSelf(p,code);
                    if(ok)LocalStore.prefs().edit().putBoolean("paired",true).apply();
                    message=ok?"Сопряжено. Открой Android MCP и нажми «Подключить всё».":"Код отклонён. Начни сопряжение заново.";
                }catch(Exception|LinkageError e){message="Сопряжение: "+e.getClass().getSimpleName()+". Повтори с новым кодом.";}
                final String result=message;main.post(()->{if(running)finish(result);});
            });
        }
        return START_NOT_STICKY;
    }
    private void discover(){
        while(running&&!Thread.currentThread().isInterrupted()&&SystemClock.elapsedRealtime()<deadline){
            try{
                int p=SelfAdbDiscovery.discoverPairing(this,4000);
                main.post(()->{if(running&&!pairing){port=p;show("Порт найден. Введи код из окна Android.",true);}});
                return;
            }catch(InterruptedException e){Thread.currentThread().interrupt();return;}
            catch(Exception e){SystemClock.sleep(350);}
        }
    }
    private void finish(String s){
        running=false;pairing=false;token="";port=0;status=s;
        stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
    }
    @Override public void onDestroy(){
        running=false;token="";port=0;main.removeCallbacksAndMessages(null);work.shutdownNow();super.onDestroy();
    }
}

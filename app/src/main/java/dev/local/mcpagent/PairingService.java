package dev.local.mcpagent;

import android.app.*;
import android.content.*;
import android.graphics.drawable.Icon;
import android.os.*;
import io.github.muntashirakon.adb.android.AdbMdns;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.regex.Pattern;
import java.util.regex.Matcher;

/** Explicit, short-lived local pairing. No remote tool can start this service. */
public final class PairingService extends Service {
    static final String CHANNEL="adb_pairing";
    static final String START="dev.local.mcpagent.PAIR_START";
    private static final String REPLY="dev.local.mcpagent.PAIR_REPLY", CANCEL="dev.local.mcpagent.PAIR_CANCEL";
    private static final String KEY="pairing_input";
    private static final int ID=43;
    static volatile boolean running=false;
    static volatile String status="не запущено";
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private boolean active=false, submitting=false;
    private String nonce="";
    private volatile int pairingPort=-1;
    private AdbMdns discovery;
    private final Runnable timeout=()->finish("Время сопряжения истекло",false);

    static void createChannel(Context c){
        NotificationChannel channel=new NotificationChannel(CHANNEL,"ADB pairing",NotificationManager.IMPORTANCE_DEFAULT);
        channel.setDescription("Ввод кода локального ADB-сопряжения");
        channel.setLockscreenVisibility(Notification.VISIBILITY_SECRET);
        c.getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }
    @Override public IBinder onBind(Intent i){return null;}
    @Override public void onCreate(){super.onCreate();createChannel(this);}

    private PendingIntent action(String name,int request,boolean mutable){
        Intent i=new Intent(this,PairingService.class).setAction(name).putExtra("nonce",nonce);
        int flags=PendingIntent.FLAG_UPDATE_CURRENT;
        if(mutable){if(Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;}
        else flags|=PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getService(this,request,i,flags);
    }
    private Notification notification(String message,boolean ask,boolean ongoing){
        PendingIntent open=PendingIntent.getActivity(this,43,new Intent(this,MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b=new Notification.Builder(this,CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("ADB: сопряжение с телефоном")
                .setContentText(message).setStyle(new Notification.BigTextStyle().bigText(message))
                .setVisibility(Notification.VISIBILITY_SECRET).setContentIntent(open)
                .setOnlyAlertOnce(true).setOngoing(ongoing).setAutoCancel(!ongoing);
        if(ask){
            RemoteInput input=new RemoteInput.Builder(KEY).setLabel(pairingPort>0?"6 цифр":"Код или порт и код").build();
            Notification.Action.Builder reply=new Notification.Action.Builder((Icon)null,
                    "Ввести код",action(REPLY,431,true)).addRemoteInput(input);
            if(Build.VERSION.SDK_INT>=31)reply.setAuthenticationRequired(true);
            b.addAction(reply.build());
        }
        if(ongoing)b.addAction(new Notification.Action.Builder((Icon)null,"Отмена",action(CANCEL,432,false)).build());
        return b.build();
    }
    private void update(String message,boolean ask){
        status=message;
        getSystemService(NotificationManager.class).notify(ID,notification(message,ask,true));
    }
    @Override public int onStartCommand(Intent i,int flags,int startId){
        if(i==null){stopSelf();return START_NOT_STICKY;}
        String action=i.getAction();
        if(START.equals(action)){
            if(active)return START_NOT_STICKY;
            if(TunnelService.running){stopSelf();return START_NOT_STICKY;}
            active=true;running=true;submitting=false;nonce=UUID.randomUUID().toString();
            pairingPort=-1;
            status="Открой беспроводную отладку → Сопряжение с помощью кода. Введи 6 цифр через уведомление.";
            startForeground(ID,notification(status,true,true));
            discovery=new AdbMdns(this,AdbMdns.SERVICE_TYPE_TLS_PAIRING,(address,port)->main.post(()->{
                if(!active)return;
                pairingPort=port;
                if(port>0&&!submitting)update("Порт найден автоматически. Введи 6 цифр из настроек.",true);
            }));
            try{discovery.start();}catch(Exception ignored){}
            main.postDelayed(timeout,300000L);
            return START_NOT_STICKY;
        }
        if(!active){stopSelf();return START_NOT_STICKY;}
        if(!nonce.equals(i.getStringExtra("nonce")))return START_NOT_STICKY;
        if(CANCEL.equals(action)){finish("Сопряжение отменено",false);return START_NOT_STICKY;}
        if(!REPLY.equals(action)||submitting)return START_NOT_STICKY;
        if(getSystemService(KeyguardManager.class).isKeyguardLocked()||TunnelService.running){
            finish("Разблокируй телефон и начни сопряжение заново",false);return START_NOT_STICKY;
        }
        Bundle input=RemoteInput.getResultsFromIntent(i);
        CharSequence value=input==null?null:input.getCharSequence(KEY);
        String entered=value==null?"":value.toString().trim();
        Matcher match=Pattern.compile("^(\\d{1,5})\\s+(\\d{6})$").matcher(entered);
        final int port;final String pin;
        if(match.matches()){port=Integer.parseInt(match.group(1));pin=match.group(2);}
        else if(entered.matches("[0-9]{6}")&&pairingPort>0){port=pairingPort;pin=entered;}
        else{update("Введи 6 цифр. Если порт не найден автоматически: порт, пробел, код.",true);return START_NOT_STICKY;}
        if(port<1||port>65535){update("Недопустимый порт.",true);return START_NOT_STICKY;}
        submitting=true;update("Выполняется локальное ADB-сопряжение…",false);
        worker.execute(()->{
            boolean success=false;
            String message;
            try{
                success=LocalAdb.get().pairSelf(port,pin);
                if(success){
                    LocalStore.prefs().edit().putBoolean("paired",true).apply();
                    try{
                        boolean connected=LocalAdb.get().autoConnectSelf(this);
                        message=connected?"ADB подключён. Вернись в приложение и нажми Подключить.":"Сопряжено. Вернись в приложение для подключения ADB.";
                    }catch(Exception e){message="Сопряжено. Вернись в приложение для подключения ADB.";}
                }else message="Сопряжение отклонено. Открой новый код и повтори ввод.";
            }catch(Exception|LinkageError e){
                message="Ошибка ADB: "+e.getClass().getSimpleName()+". Проверь новый код и порт.";
            }
            final boolean ok=success; final String result=message;
            main.post(()->{if(!active)return;submitting=false;if(ok)finish(result,true);else update(result,true);});
        });
        return START_NOT_STICKY;
    }
    private void finish(String message,boolean success){
        if(!active)return;
        active=false;running=false;status=message;main.removeCallbacks(timeout);
        stopForeground(STOP_FOREGROUND_REMOVE);
        getSystemService(NotificationManager.class).notify(ID,notification(message,false,false));
        stopSelf();
    }
    @Override public void onDestroy(){
        if(active)status="Сопряжение остановлено";
        active=false;running=false;main.removeCallbacksAndMessages(null);
        if(discovery!=null)try{discovery.stop();}catch(Exception ignored){}
        worker.shutdownNow();super.onDestroy();
    }
}

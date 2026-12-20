package dev.local.mcpagent;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import java.util.regex.Pattern;
import java.util.regex.Matcher;
import android.os.*;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Xml;
import android.view.WindowManager;
import org.json.*;
import org.xmlpull.v1.XmlPullParser;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import mobilebridge.Bridge;
import mobilebridge.Mobilebridge;
import mobilebridge.Session;

public final class TunnelService extends Service implements Bridge {
    static final String START="dev.local.mcpagent.START", STOP="dev.local.mcpagent.STOP";
    static volatile String status="Остановлен";
    static volatile boolean running=false;
    static volatile boolean ready=false;
    static volatile boolean localStarting=false;
    static volatile String localStatus="не активирован";
    private volatile boolean manageAdb=false;
    // Only enabled by Connect all or an explicit local activation in this
    // running foreground session. Never persisted, never enabled by MCP-only.
    private final SculptBinding sculptBinding=new SculptBinding(this,this::refreshNote,this::scheduleSculptRebind);
    private void scheduleSculptRebind(){
        // Android invalidates a binding during a package upgrade. Retry registration,
        // but never start an Activity or replay pending commands.
        for(long delay:new long[]{1000,4000,12000})main.postDelayed(this::bindSculptIfActive,delay);
    }
    private void bindSculptIfActive(){
        if(active&&allowShell&&localRecovery.enabled())sculptBinding.attach();
    }
    static String backgroundDescription(){
        TunnelService s=instance;
        if(s==null||!backgroundHeld())return "Фоновая служба выключена";
        if(s.sculptBinding.connected())return "MCP и служба SculptForge активны";
        return "Фоновая служба MCP активна";
    }
    private final ShellRecovery localRecovery=new ShellRecovery();
    private volatile long fastRecoveryUntil=0, localLostAt=0, lastRecoveryMs=0;
    private volatile int localRestarts=0;
    private boolean screenReceiverRegistered=false;
    private final BroadcastReceiver screenEvents=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            String action=intent.getAction();
            if(!Intent.ACTION_SCREEN_ON.equals(action)&&!Intent.ACTION_SCREEN_OFF.equals(action))return;
            if(!active||!manageAdb)return;
            // Let USB reconfiguration settle briefly. Do not wake/unlock the display.
            main.removeCallbacks(screenRecoveryHint);
            main.postDelayed(screenRecoveryHint,350);
        }
    };
    private final Runnable screenRecoveryHint=()->{
        try{this.commands.execute(()->{
            if(!this.active||!manageAdb)return;
            fastRecoveryUntil=SystemClock.elapsedRealtime()+20000;
            if(!localAlive())localRecovery.retryNow();
            try{if(!LocalAdb.get().isConnected())this.lastAdbAttempt=0;}
            catch(Exception|LinkageError ignored){}
            maintainLocalTransport();
        });}catch(RejectedExecutionException ignored){}
    };
    private static volatile TunnelService instance;
    static boolean reconnectLocally(int port,java.util.function.BiConsumer<Boolean,String> callback){
        TunnelService s=instance;
        if(s==null||!s.active)return false;
        try{
            s.commands.execute(()->{
                boolean ok=false;String message;
                try{
                    if(!s.active)throw new IOException("Session stopped");
                    s.manageAdb=true;
                    s.closeFastUi();s.workerDisabled=false;s.adbVerified=false;
                    s.lastAdbAttempt=SystemClock.elapsedRealtime();
                    LocalAdb adb=LocalAdb.get();
                    if(port==0)ok=adb.connectAuto(s);
                    else{
                        LocalStore.prefs().edit().putInt("adb_port",port).apply();
                        ok=adb.connectSelf(port);
                    }
                    s.adbVerified=ok&&LocalAdb.get().isConnected();ok=s.adbVerified;
                    message=ok?"ADB восстановлен; MCP не остановлен":"ADB не подключён. Проверь порт и сопряжение.";
                }catch(Exception|LinkageError ex){message="ADB: "+ex.getClass().getSimpleName();}
                final boolean connected=ok;final String result=message;
                s.main.post(()->{s.refreshNote();callback.accept(connected,result);});
            });
            return true;
        }catch(RejectedExecutionException ex){return false;}
    }
    static boolean localReady(){
        TunnelService s=instance;return s!=null&&s.active&&s.localAlive();
    }
    static boolean activateLocal(java.util.function.BiConsumer<Boolean,String> callback){
        TunnelService s=instance;
        if(s==null)return false;
        synchronized(s){
            if(!s.active||localStarting)return false;
            s.localRecovery.enable();
            localStarting=true;localStatus="Активация shell";
        }
        try{
            s.commands.execute(()->{
                boolean ok=s.startLocalNow(true);
                final String result=localStatus;
                s.main.post(()->{s.refreshNote();callback.accept(ok,result);});
            });
            return true;
        }catch(RejectedExecutionException e){s.localRecovery.disable();localStarting=false;localStatus="сессия остановлена";return false;}
    }
    private boolean startLocalNow(boolean manual){
        try{
            if(!active||!localRecovery.enabled())throw new IOException("сессия остановлена");
            if(localAlive()){localRecovery.succeeded();localStatus="активен";return true;}
            manageAdb=true;
            LocalAdb adb=LocalAdb.get();
            localStatus="Подключение ADB";
            if(manual&&!adb.isConnected())lastAdbAttempt=0;
            if(!ensureAdb(adb))throw new IOException("ADB не подключён: проверь беспроводную отладку или ручной порт");
            if(!active||!localRecovery.enabled())throw new IOException("сессия остановлена");
            localStatus=manual?"Активация локального shell":"Восстановление локального shell";
            closeFastUi();closeLocal();
            LocalShellClient c=LocalShellClient.start(this,adb,allowInput,allowShell,this::onLocalWorkerDied);
            synchronized(this){
                // STOP and publication of the new worker are mutually exclusive.
                if(!active||!localRecovery.enabled()){c.close();throw new IOException("сессия остановлена");}
                localShell=c;localRecovery.succeeded();localStatus="активен";
                main.post(this::bindSculptIfActive);
                if(localLostAt!=0){lastRecoveryMs=SystemClock.elapsedRealtime()-localLostAt;localLostAt=0;localRestarts++;trace("shell_restored "+lastRecoveryMs);}
            }
            return true;
        }catch(Exception|LinkageError e){
            String msg=e.getMessage();
            synchronized(this){
                if(active&&localRecovery.enabled()){
                    localRecovery.failed(SystemClock.elapsedRealtime());
                    localStatus="Автовосстановление: "+e.getClass().getSimpleName()+
                        (msg!=null?": "+msg.substring(0,Math.min(140,msg.length())):"");
                }
            }
            return false;
        }finally{
            localStarting=false;
            main.post(this::refreshNote);
        }
    }
    private boolean localAlive(){
        LocalShellClient c=localShell;boolean alive=c!=null&&c.isAlive();
        if(active&&c!=null&&!alive&&"активен".equals(localStatus))
            localStatus=localRecovery.enabled()?"Ожидание автовосстановления":"процесс завершён";
        return alive;
    }
    private synchronized void closeLocal(){LocalShellClient c=localShell;localShell=null;if(c!=null)c.close();}
    private synchronized void closeLocalIfSame(LocalShellClient expected){
        if(expected!=null&&localShell==expected){
            closeLocal();
            if(active&&localRecovery.enabled())localStatus="Ожидание автовосстановления";
        }
    }
    // A real Binder death is an immediate recovery signal; never replay the
    // interrupted command. A stale callback cannot close a replacement worker.
    private void onLocalWorkerDied(LocalShellClient dead){
        trace("shell_binder_died");
        try{commands.execute(()->{
            if(!active||!localRecovery.enabled()||localShell!=dead||dead.isAlive())return;
            if(localLostAt==0)localLostAt=SystemClock.elapsedRealtime();
            fastRecoveryUntil=SystemClock.elapsedRealtime()+20000;
            localRecovery.retryNow();lastAdbAttempt=0;
            closeLocalIfSame(dead);
            android.util.Log.i("AndroidMCP-local","Binder worker died; reconnecting authorized local transport");
            // isConnected can lag a daemon restart. Verify a still-reported
            // connection with a bounded, read-only shell command, never a user action.
            try{
                LocalAdb adb=LocalAdb.get();
                if(adb.isConnected()){
                    boolean healthy=false;
                    try{healthy=new AdbOperations(this,adb).shell("true",2,false).exit==0;}
                    catch(Exception ignored){}
                    if(!healthy){adbVerified=false;try{adb.disconnect();}catch(Exception ignored){}}
                }
            }catch(Exception|LinkageError ignored){}
            maintainLocalTransport();
        });}catch(RejectedExecutionException ignored){}
    }
    // This watchdog runs on the same serial executor as commands. It only
    // establishes a new transport; it never resubmits a user/tool operation.
    private void maintainLocalTransport(){
        if(!active||localStarting)return;
        if(localAlive()){
            // The Binder worker can also outlive ADB. Restore ADB after a
            // recent screen transition, without restarting a healthy worker.
            if(manageAdb&&SystemClock.elapsedRealtime()<fastRecoveryUntil){
                try{ensureAdb(LocalAdb.get());}catch(Exception|LinkageError ignored){}
            }
            return;
        }
        final boolean recover;
        synchronized(this){
            if(!active||localStarting||localAlive())return;
            recover=localRecovery.enabled();
            if(recover){
                if(!localRecovery.due(SystemClock.elapsedRealtime()))return;
                localStarting=true;
                localStatus="Восстановление локального shell";
            }
        }
        if(recover){
            startLocalNow(false);
        }else if(manageAdb){
            try{ensureAdb(LocalAdb.get());}catch(Exception|LinkageError ignored){}
        }
    }
    private AdbOperations operations(LocalAdb adb){return new AdbOperations(this,adb,localAlive()?localShell:null);}
    private volatile String lastDiagnostic="";
    private volatile boolean adbVerified=false;
    private volatile boolean active=false, allowInput=false, allowShell=false;
    private volatile Session session;
    private volatile FastUiClient fastUi;
    private volatile LocalShellClient localShell;
    // The main-looper initialization fix applies to all devices.
    // Retain a read-only startup probe and disable only after actual failure.
    private volatile boolean workerDisabled=false;
    private boolean workerReady=false;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ScheduledThreadPoolExecutor commands=new ScheduledThreadPoolExecutor(1);
    private final ExecutorService diagnostics=Executors.newSingleThreadExecutor();
    private volatile long operationStarted;
    private volatile String operation="";
    // Session-local timings only. Never retain arguments, batch content, URLs, keys or results.
    private final java.util.ArrayDeque<String> traceEvents=new java.util.ArrayDeque<>();
    private final java.util.concurrent.atomic.AtomicLong callSeq=new java.util.concurrent.atomic.AtomicLong();
    private void trace(String event){
        synchronized(traceEvents){
            if(traceEvents.size()>=64)traceEvents.removeFirst();
            traceEvents.addLast(System.currentTimeMillis()+" "+SystemClock.elapsedRealtime()+" "+event);
        }
    }
    private volatile int timeouts;
    static String transportDetails(){
        TunnelService s=instance;
        if(s==null)return "";
        String task=s.projectTask.isEmpty()?s.operation:s.projectTask;
        return "\nВосстановлений Shell: "+s.localRestarts+" · Таймаутов: "+s.timeouts+
            (task.isEmpty()?"":"\n"+task+" · "+Math.max(0,SystemClock.elapsedRealtime()-(s.projectTask.isEmpty()?s.operationStarted:s.projectStarted))/1000+" с");
    }
    private volatile PowerManager.WakeLock wakeLock;
    static boolean backgroundHeld(){
        TunnelService s=instance;
        PowerManager.WakeLock w=s==null?null:s.wakeLock;
        return w!=null&&s.active&&w.isHeld();
    }
    static String shortActivity(){
        TunnelService s=instance;
        if(s==null||!s.active)return "Сессия остановлена";
        String task=s.projectTask.isEmpty()?s.operation:s.projectTask;
        return (task.isEmpty()?"Нет активных команд":task)+" · Таймаутов: "+s.timeouts;
    }
    private volatile long lastAdbAttempt=0;
    private static final long ADB_RETRY_MS=15000, FAST_ADB_RETRY_MS=2000;
    private static final String RESUME="resume_session";
    private final ExecutorService tunnel=Executors.newSingleThreadExecutor();
    private static final String CHANNEL="adb_session";
    private static final int ID=42;
    @Override public IBinder onBind(Intent i){return null;}
    @Override public void onCreate(){
        super.onCreate();instance=this;commands.setRemoveOnCancelPolicy(true);
        projects.execute(()->sculpt.attach(getNoBackupFilesDir()));
        NotificationChannel c=new NotificationChannel(CHANNEL,"ADB / MCP session",NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(c);
    }
    private Notification note(String text){
        int f=PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE;
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),f);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,TunnelService.class).setAction(STOP),f);
        return new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_status_mcp)
                .setContentTitle("Android ADB MCP — активная сессия").setContentText(text)
                .setContentIntent(open).setOngoing(true).addAction(new Notification.Action.Builder(null,"STOP",stop).build()).build();
    }
    @Override public int onStartCommand(Intent i,int flags,int startId){
        if(i!=null&&STOP.equals(i.getAction())){
            boolean disconnect=i.getBooleanExtra("disconnect_adb",true);
            end("Остановлен");
            if(disconnect)LocalAdb.disconnectExisting();
            return START_NOT_STICKY;
        }
        if(active)return LocalStore.prefs().getBoolean(RESUME,false)?START_STICKY:START_NOT_STICKY;
        String id,key;
        boolean restore=i==null;
        boolean startAll=!restore&&i.getBooleanExtra("start_all",false);
        if(restore){
            // Only Android's own sticky restart of a user-authorized session.
            // No boot receiver and no restart after an explicit STOP / force-stop.
            if(!LocalStore.prefs().getBoolean(RESUME,false)||!LocalStore.prefs().getBoolean("remember",false)){
                stopSelf();return START_NOT_STICKY;
            }
            id=LocalStore.get("resume_id","");
            if(!id.equals(LocalStore.get("tunnel_id",""))){end("Настройки изменились — запусти MCP вручную");return START_NOT_STICKY;}
            key=null; // AndroidKeyStore may block. Load only after entering the foreground.
            allowInput=LocalStore.prefs().getBoolean("resume_input",false);
            allowShell=LocalStore.prefs().getBoolean("resume_shell",false);
            manageAdb=LocalStore.prefs().getBoolean("resume_adb",false);
        }else{
            if(!START.equals(i.getAction())){stopSelf();return START_NOT_STICKY;}
            id=i.getStringExtra("id");key=i.getStringExtra("key");
            allowInput=i.getBooleanExtra("input",false);
            allowShell=i.getBooleanExtra("shell",false);
            manageAdb=startAll;
        }
        if(id==null||!id.matches("tunnel_([a-z0-9]{4}_)?[a-z0-9]{32}")){
            end("Ошибка: некорректный Tunnel ID");return START_NOT_STICKY;
        }
        if(!restore&&(key==null||key.isEmpty())){end("Ошибка: отсутствует runtime API Key");return START_NOT_STICKY;}
        if(!getSystemService(NotificationManager.class).areNotificationsEnabled()){
            end("Включи уведомления для активной сессии");return START_NOT_STICKY;
        }
        boolean sticky=LocalStore.prefs().getBoolean("remember",false)&&id.equals(LocalStore.get("tunnel_id",""));
        if(!restore)LocalStore.prefs().edit().remove(RESUME).apply();
        lastDiagnostic="";adbVerified=false;ready=false;
        active=true;running=true;status=restore?"Восстановление сессии":"Подключение";
        if(startAll)localRecovery.enable();else localRecovery.disable();
        localStarting=startAll;localStatus=startAll?"Подключение ADB":restore?"требуется ручная активация":"не запущен (только MCP)";
        try{startForeground(ID,note(status));}catch(RuntimeException e){end("Android отклонил запуск сервиса");return START_NOT_STICKY;}
        try{
            wakeLock=getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"AndroidMCP:ActiveSession");
            wakeLock.setReferenceCounted(false);wakeLock.acquire();
        }catch(RuntimeException e){end("Не удалось удерживать активную сессию");return START_NOT_STICKY;}
        registerScreenRecovery();
        if(startAll){bindSculptIfActive();commands.execute(()->startLocalNow(true));}
        commands.scheduleWithFixedDelay(()->{
            try{maintainLocalTransport();}
            catch(RuntimeException|LinkageError e){
                localStarting=false;
                localRecovery.failed(SystemClock.elapsedRealtime());
                android.util.Log.w("AndroidMCP-local","Recovery interrupted: "+e.getClass().getSimpleName());
            }
        },0,2,TimeUnit.SECONDS);
        final String tunnelId=id,runtimeKey=key;
        int generation=++startup;
        Runnable expired=()->{
            if(active&&generation==startup)end("Превышено время доступа к настройкам. Запусти MCP заново");
        };
        main.postDelayed(expired,15000);
        tunnel.execute(()->{
            String saved="";
            if(sticky)try{saved=LocalStore.getSecret("runtime_key");}catch(Exception ignored){}
            final String credential=restore?saved:runtimeKey;
            boolean resume=sticky&&credential!=null&&!credential.isEmpty()&&credential.equals(saved);
            main.post(()->{
                main.removeCallbacks(expired);
                if(!active||startup!=generation)return; // STOP wins over late key access.
                if(restore&&(!resume||!LocalStore.prefs().getBoolean(RESUME,false)||
                    !LocalStore.prefs().getBoolean("remember",false)||!tunnelId.equals(LocalStore.get("tunnel_id","")))){
                    end("Введи API Key заново");return;
                }
                LocalStore.prefs().edit().putBoolean(RESUME,resume).putString("resume_id",resume?tunnelId:"")
                    .putBoolean("resume_input",resume&&allowInput).putBoolean("resume_shell",resume&&allowShell)
                    .putBoolean("resume_adb",resume&&manageAdb).apply();
                tunnel.execute(()->runTunnel(tunnelId,credential));
            });
        });
        return sticky?START_STICKY:START_NOT_STICKY;
    }
    private int startup;
    private void runTunnel(String id,String key){
        int backoff=2;
        while(active&&!Thread.currentThread().isInterrupted()){
            String problem="sdk_stopped";
            long started=SystemClock.elapsedRealtime();
            Session s=null;
            try{
                s=Mobilebridge.newSession();session=s;
                if(!active){s.stop();return;}
                s.run(id,key,"",this);
            }catch(LinkageError e){
                main.post(()->end("Ошибка загрузки Go SDK"));return;
            }catch(Exception e){
                String m=e.getMessage();
                if(m!=null&&m.matches("TUNNEL:[a-z0-9_]+"))problem=m.substring(7);
                else problem="sdk_start";
            }finally{
                if(s!=null)s.stop();
                if(session==s)session=null;
            }
            if(!active)return;
            trace("tunnel_stopped "+problem);
            if(Set.of("invalid_id","missing_key","http_400","http_401","http_403","http_404","sdk_config").contains(problem)){
                final String why=diagnosticText(problem);
                main.post(()->end(why));return;
            }
            if(SystemClock.elapsedRealtime()-started>60000)backoff=2;
            final int delay=backoff;
            final String why=diagnosticText(problem);
            main.post(()->{if(active){ready=false;status=why+" — переподключение";refreshNote();}});
            try{Thread.sleep(delay*1000L);}catch(InterruptedException e){Thread.currentThread().interrupt();return;}
            backoff=Math.min(60,backoff*2);
        }
    }
    // Runs on the same executor as all ADB commands; never replays a failed action.
    // Only reconnect to the explicitly saved loopback port, with the existing ADB identity.
    private boolean ensureAdb(LocalAdb adb)throws Exception{
        if(!active)return false;
        if(adb.isConnected()){adbVerified=true;return true;}
        adbVerified=false;
        if(!manageAdb)return false;
        closeFastUi();
        long now=SystemClock.elapsedRealtime();
        long retryMs=now<fastRecoveryUntil?FAST_ADB_RETRY_MS:ADB_RETRY_MS;
        if(lastAdbAttempt!=0&&now-lastAdbAttempt<retryMs)return false;
        lastAdbAttempt=now;
        int port=LocalStore.prefs().getInt("adb_port",0);
        try{
            if(LocalStore.prefs().getBoolean("adb_auto",true)){
                try{adbVerified=adb.connectAuto(this)&&adb.isConnected();}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw e;}
                catch(Exception e){adbVerified=false;}
            }
            if(!adbVerified&&port>0&&port<=65535)
                adbVerified=adb.connectSelf(port)&&adb.isConnected();
        }finally{main.post(this::refreshNote);}
        return active&&adbVerified;
    }
    private void refreshNote(){
        if(!active)return;
        String message=status+(localAlive()?"; локальный shell":localRecovery.enabled()?"; shell: восстановление":adbVerified?"":"; ADB: проверь сохранённый порт");
        if(sculptBinding.connected())message+=" · SculptForge в фоне";
        try{getSystemService(NotificationManager.class).notify(ID,note(message));}
        catch(RuntimeException e){android.util.Log.w("AndroidMCP","Notification unavailable");}
    }
    private void registerScreenRecovery(){
        if(screenReceiverRegistered)return;
        IntentFilter filter=new IntentFilter();filter.addAction(Intent.ACTION_SCREEN_OFF);filter.addAction(Intent.ACTION_SCREEN_ON);
        try{
            if(Build.VERSION.SDK_INT>=33)registerReceiver(screenEvents,filter,Context.RECEIVER_NOT_EXPORTED);
            else registerReceiver(screenEvents,filter);
            screenReceiverRegistered=true;
        }catch(RuntimeException e){android.util.Log.w("AndroidMCP-local","Screen recovery receiver unavailable");}
    }
    private void unregisterScreenRecovery(){
        main.removeCallbacks(screenRecoveryHint);
        if(screenReceiverRegistered){screenReceiverRegistered=false;try{unregisterReceiver(screenEvents);}catch(IllegalArgumentException ignored){}}
    }
    private void clearResume(){
        LocalStore.prefs().edit().remove(RESUME).remove("resume_id").remove("resume_input").remove("resume_shell").remove("resume_adb").commit();
    }
    private void releaseWakeLock(){
        PowerManager.WakeLock w=wakeLock;wakeLock=null;
        if(w!=null&&w.isHeld())try{w.release();}catch(RuntimeException ignored){}
    }
    private void end(String why){
        ++startup;
        synchronized(this){
            active=false;localRecovery.disable();closeLocal();
            status=why;running=false;ready=false;adbVerified=false;localStarting=false;localStatus="остановлен";
        }
        sculptBinding.detach();
        unregisterScreenRecovery();
        clearResume();
        Session s=session;if(s!=null)s.stop();
        closeLocal();closeFastUi();releaseWakeLock();
        stopForeground(STOP_FOREGROUND_REMOVE);stopSelf();
    }
    @Override public void onDestroy(){
        if(instance==this)instance=null;
        synchronized(this){
            active=false;localRecovery.disable();closeLocal();
            running=false;ready=false;adbVerified=false;localStarting=false;localStatus="остановлен";
        }
        sculptBinding.detach();
        unregisterScreenRecovery();
        main.removeCallbacksAndMessages(null);
        Session s=session;if(s!=null)s.stop();
        closeLocal();closeFastUi();
        for(ExecutorService pool:new ExecutorService[]{projects,commands,diagnostics,tunnel})
            for(Runnable queued:pool.shutdownNow())if(queued instanceof Future<?> f)f.cancel(false);
        releaseWakeLock();
        super.onDestroy();
    }
    @Override public void state(String value){
        if(value.equals("trace:busy")||value.equals("trace:canceled_after_call")){trace(value);return;}
        if(value.matches("ready|connecting|diagnostic:[a-z0-9_]{1,32}"))trace("tunnel "+value);
        main.post(()->{
            if(!active)return;
            if(value.startsWith("diagnostic:")){
                lastDiagnostic=diagnosticText(value.substring(11));
                status=lastDiagnostic;ready=false;
            }else if(value.equals("ready")){
                lastDiagnostic="";status="Туннель подключён";ready=true;
            }else if(lastDiagnostic.isEmpty()){status="Подключение к OpenAI";}

            refreshNote();
        });
    }
    private static String diagnosticText(String code){
        return switch(code){
            case "http_401"->"HTTP 401: runtime API Key не принят";
            case "http_403"->"HTTP 403: проверь Tunnels Read + Use и организацию";
            case "http_404"->"HTTP 404: Tunnel ID не найден или недоступен организации";
            case "http_429"->"HTTP 429: ограничение частоты запросов";
            case "invalid_id"->"Некорректный формат Tunnel ID";
            case "missing_key"->"Отсутствует runtime API Key";
            case "tls"->"TLS: проверь системное время и сертификаты сети";
            case "dns"->"DNS: не удаётся разрешить адрес OpenAI";
            case "network"->"Сетевая ошибка подключения к OpenAI";
            case "timeout","not_ready"->"Ожидание ответа OpenAI — повтор подключения";
            case "sdk_config"->"Ошибка конфигурации Go SDK";
            case "sdk_start"->"Ошибка запуска Go SDK";
            case "sdk_stopped"->"Go SDK завершил работу";
            case "mcp_server"->"Локальный MCP-сервер завершил работу";
            default->code.matches("http_[1-5][0-9]{2}")?"OpenAI HTTP "+code.substring(5):"Неизвестная ошибка SDK";
        };
    }
    // Project journal has one writer even while the ADB watchdog is reconnecting.
    private final ThreadPoolExecutor projects=new ThreadPoolExecutor(1,1,0,TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(8),r->new Thread(r,"SculptForge-projects"));
    private volatile String projectRoute="idle",projectTask="";
    private volatile long projectStarted;
    private final SculptClient sculpt = new SculptClient();
    @Override public String call(String name,String args){
        if(!active)return fail("Session stopped");
        boolean diagnostic=name.equals("device_info")||name.equals("agent_info")||name.equals("system_status");
        if(diagnostic)return dispatch(name,args,true,0);
        long id=callSeq.incrementAndGet();
        trace("received "+id+" "+(name.matches("[a-z_]{1,48}")?name:"unknown"));
        return dispatch(name,args,false,id);
    }
    private String dispatch(String name,String args,boolean diagnostic,long id){
        Future<String> f;
        // Record the worker at dispatch, not at queue submission or timeout.
        // A queued call must not kill another call's worker or a new activation.
        java.util.concurrent.atomic.AtomicReference<LocalShellClient> dispatchedLocal=new java.util.concurrent.atomic.AtomicReference<>();
        boolean project=SculptAccess.nativeTool(name);
        try {f=(diagnostic?diagnostics:project?projects:commands).submit(()->{
            if(!diagnostic)trace("start "+id);
            if(!diagnostic&&!project)dispatchedLocal.set(localShell);
            if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
            if(project){projectStarted=SystemClock.elapsedRealtime();projectTask=name;}
            else if(!diagnostic){operationStarted=SystemClock.elapsedRealtime();operation=name;}
            try{return execute(name,new JSONObject(args));}
            finally{if(project)projectTask="";else if(!diagnostic)operation="";}
        });}
        catch(RejectedExecutionException e){trace("rejected "+id);return fail("Session stopped");}
        int timeout=25;
        if(name.startsWith("sculpt_")||name.equals("adb_install")||name.equals("adb_push")||name.equals("ui_batch")||name.equals("ui_snapshot")||name.equals("ui_observe"))timeout=90;
        else if(name.equals("adb_shell")){try{timeout=Math.max(1,Math.min(90,new JSONObject(args).optInt("timeout_seconds",30)));}catch(Exception ignored){}}
        try{
            String result=f.get(timeout,TimeUnit.SECONDS);
            if(!diagnostic)trace("returned "+id+(project?" "+projectRoute:""));
            return result;
        }
        catch(TimeoutException e){if(!diagnostic){timeouts++;trace("timeout "+id);}f.cancel(true);closeLocalIfSame(dispatchedLocal.get());if(name.startsWith("ui_")||name.equals("get_ui_tree"))closeFastUi();if(project)return fail("Project timeout. Inspect sculpt_status. Do not replay.");return fail("ADB operation timed out. Check result before retrying. The transport may recover automatically; the command is not replayed.");}
        catch(CancellationException e){trace("canceled "+id);return fail("Session stopped; check outcome before retrying");}
        catch(InterruptedException e){trace("interrupted "+id);f.cancel(true);Thread.currentThread().interrupt();return fail("Interrupted");}
        catch(ExecutionException e){
            trace("exception "+id);
            Throwable cause=e.getCause();String msg=cause.getMessage();
            if(cause instanceof android.os.DeadObjectException||cause instanceof TimeoutException)
                closeLocalIfSame(dispatchedLocal.get());
            if((name.startsWith("adb_")||name.startsWith("ui_"))&&msg!=null)return fail("ADB: "+msg.substring(0,Math.min(400,msg.length())));
            return fail("ADB command failed: "+cause.getClass().getSimpleName());
        }
    }
    private String execute(String name,JSONObject a)throws Exception{
        if(!active)throw new IOException("Stopped");
        if(name.equals("agent_info"))return ok(new AdbOperations(this,null).agentInfo().toString());
        if(name.equals("system_status")){
            JSONObject result=systemStatus();
            if(a.optBoolean("trace",false)){
                synchronized(traceEvents){result.put("transport_trace",new JSONArray(traceEvents));}
            }
            return ok(result.toString());
        }
        if(name.equals("app_info"))return ok(appInfo(a.getString("package")).toString());
        if(name.equals("device_info")){
            Boolean sample=AdbStatus.snapshot();
            boolean connected=Boolean.TRUE.equals(sample);
            PowerManager pm=getSystemService(PowerManager.class);
            return ok(Build.MANUFACTURER+" "+Build.MODEL+"; Android "+Build.VERSION.RELEASE+"; ADB "+(sample==null?"checking":connected?"connected":"disconnected")
                +"; input="+allowInput+"; shell="+allowShell+"; wake_lock="+(wakeLock!=null&&wakeLock.isHeld())
                +"; battery_exempt="+pm.isIgnoringBatteryOptimizations(getPackageName())+"; foreground_session="+active
                +"; local_shell="+localAlive()+"; local_starting="+localStarting+"; local_status="+localStatus
                +"; interactive="+pm.isInteractive()+"; local_restarts="+localRestarts+"; last_recovery_ms="+lastRecoveryMs
                +"; local_auto_recovery="+localRecovery.enabled()+"; local_retry_ms="+localRecovery.remaining(SystemClock.elapsedRealtime())
                +"; transport="+(localAlive()?"binder":connected?"adb":"none"));
        }
        LocalAdb adb=LocalAdb.get();
        if(!SculptAccess.nativeTool(name)&&!localAlive()&&!ensureAdb(adb))return fail(localRecovery.enabled()?"Local shell recovery pending; ADB unavailable. Enable wireless debugging and restore paired ADB.":"Local shell inactive; ADB disconnected. Activate locally with Wi-Fi.");
        if(name.startsWith("adb_")){
            if(!allowShell)return fail("Enable Full ADB access on the phone and reconnect");
            AdbOperations ops=operations(adb);
            switch(name){
                case "adb_shell": {AdbOperations.Result r=ops.shell(a.getString("command"),Math.max(1,Math.min(90,a.optInt("timeout_seconds",30))),true);return reply(r.exit==0,r.json().toString());}
                case "adb_push": return ok(ops.push(a).toString());
                case "adb_pull": return ok(ops.pull(a.getString("path")).toString());
                case "adb_install": {AdbOperations.Result r=ops.install(a);return reply(r.exit==0,r.json().toString());}
                default: return fail("Unknown ADB operation");
            }
        }
        if(SculptAccess.nativeTool(name)){
            main.post(this::bindSculptIfActive);
            LocalShellClient worker=localShell;
            if(!allowShell)return fail("Full ADB access required");
            if(!localRecovery.enabled())return fail("Start an authorized local session first");
            ProjectChannel channel=ProjectChannel.discover(this,sculptBinding.endpoint());
            java.util.function.BooleanSupplier current=()->SculptAccess.session(active,allowShell,localRecovery.enabled(),
                SculptAccess.routeAlive(channel!=null,sculptBinding.current(channel),worker!=null&&worker==localShell&&worker.isAlive()),
                Thread.currentThread().isInterrupted());
            if(!current.getAsBoolean())return fail("Project channel unavailable. Check local session.");
            projectRoute=channel!=null?"direct_binder":"shell_binder";
            SculptClient.Transport route=(method,line)->channel!=null?channel.call(method,line,current):worker.sculpt(method,line);
            ActivityManager.MemoryInfo memory=new ActivityManager.MemoryInfo();
            getSystemService(ActivityManager.class).getMemoryInfo(memory);
            int thermal=getSystemService(PowerManager.class).getCurrentThermalStatus();
            boolean scaled=memory.lowMemory && (name.equals("sculpt_batch")||name.equals("sculpt_review"))
                && !a.has("recent") && a.optInt("size",384)>256;
            if(scaled)a.put("size",256);
            String result=sculpt.run(name,a,(method,line)->{
                if(!current.getAsBoolean())
                    throw new IOException("Project session changed or interrupted. Inspect status before continuing.");
                try {
                    return route.call(method,line);
                } catch(IOException error) {
                    // Only retry listener discovery after a definite negative answer.
                    // Never retry a send, a timed out open or an interrupted edit.
                    if(!"open".equals(method) || !"sculpt_status".equals(name) || !a.optBoolean("start_if_closed")
                        || !String.valueOf(error.getMessage()).contains("Live is not listening") || !current.getAsBoolean())
                        throw error;
                    if(worker==null||worker!=localShell||!worker.isAlive())
                        throw new IOException("Open SculptForge once. Cold start needs the local shell.");
                    AdbOperations.RawResult launch=worker.shell(
                        "am start --user current -n org.sculptforge.app/.SculptForgeActivity",4096,4,true);
                    if(launch.exit!=0)throw new IOException("Android declined SculptForge startup. Check the device.");
                    for(int attempt=0;attempt<16;attempt++){
                        Thread.sleep(350);
                        if(!current.getAsBoolean())throw new IOException("Session changed during startup");
                        try{return route.call("open","");}
                        catch(IOException e){
                            if(!String.valueOf(e.getMessage()).contains("Live is not listening"))throw e;
                        }
                    }
                    throw new IOException("SculptForge listener unavailable. Check AI Live and Android lock state. No edit sent.");
                }
            });
            if(!current.getAsBoolean())return fail("Session changed. Check scene before continuing.");
            if(name.equals("sculpt_status")||scaled){
                JSONObject envelope=new JSONObject(result);
                if(envelope.optBoolean("ok")){
                    String message=envelope.getString("message");
                    String hint="Low memory: reduced review to 256 px per tile";
                    if(name.equals("sculpt_review")) {
                        if(message.startsWith("{"))message=new JSONObject(message).put("quality",hint).toString();
                        else message=hint+" "+message;
                    } else {
                        JSONObject data=new JSONObject(message);
                        data.put("available_memory_mb",memory.availMem/(1024*1024)).put("thermal_status",thermal)
                            .put("screen_interactive",getSystemService(PowerManager.class).isInteractive())
                            .put("sculpt_service_bound",sculptBinding.connected()).put("sculpt_transport",projectRoute);
                        if(scaled)data.put("quality",hint);
                        message=data.toString();
                    }
                    result=envelope.put("message",message).toString();
                }
            }
            return result;
        }
        if(!uiAllowed())return fail("Unlock and wake phone manually");
        if(!allowInput&&!Set.of("get_screen","get_ui_tree","list_apps","ui_snapshot","ui_observe","ui_batch","ui_capture","get_node_screen","get_screen_sequence").contains(name))return fail("Input not authorized for this session");
        if(name.equals("ui_batch")){
            JSONObject req=new JSONObject(a.toString()).put("read_only",!allowInput);
            return ok(fastRequest(adb,req).toString());
        }
        if(name.equals("ui_snapshot")||name.equals("ui_observe")){
            JSONObject step=new JSONObject(a.toString()).put("op",name.equals("ui_observe")?"observe":"snapshot");
            JSONObject req=new JSONObject().put("read_only",true).put("steps",new JSONArray().put(step));
            JSONObject response=fastRequest(adb,req);
            if(!response.optBoolean("ok"))return fail(response.optString("error","Snapshot failed"));
            JSONObject data=response.getJSONArray("results").getJSONObject(0).getJSONObject("data");
            if(!data.has("engine"))data.put("engine",response.optString("engine","persistent_uiautomation"));
            return ok(data.toString());
        }
        DisplayMetrics m=new DisplayMetrics();getSystemService(WindowManager.class).getDefaultDisplay().getRealMetrics(m);
        if(m.widthPixels<=0||m.heightPixels<=0)throw new IOException("No display");
        switch(name){
            case "list_apps": {
                JSONArray array=new JSONArray();
                Intent query=new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                Set<String> seen=new HashSet<>();
                for(ResolveInfo r:getPackageManager().queryIntentActivities(query,0)){
                    String p=r.activityInfo.packageName;
                    if(seen.add(p))array.put(new JSONObject().put("package",p).put("label",r.loadLabel(getPackageManager()).toString()));
                }
                return ok(array.toString());
            }
            case "open_app": {
                String p=a.getString("package");
                if(!p.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))return fail("Invalid package");
                if(p.equals(getPackageName()))return fail("Agent configuration is local only");
                Intent launch=getPackageManager().getLaunchIntentForPackage(p);
                if(launch==null||launch.getComponent()==null)return fail("App not launchable");
                String component=launch.getComponent().flattenToShortString();
                if(!component.matches("[A-Za-z0-9_.$/]+"))return fail("Unsupported activity name");
                return shellReply(adb,"am start -n "+component);
            }
            case "get_screen": return screenshot(adb);
            case "ui_capture":return captureUi(adb,a);
            case "get_node_screen":return captureNode(adb,a);
            case "get_screen_sequence":{
                if(!allowShell)return fail("Full ADB access required for short H.264 capture");
                JSONObject result=ScreenFrames.capture(this,operations(adb),m.widthPixels,m.heightPixels,a.has("count")?integer(a,"count",1,3):3);
                if(!uiAllowed())return fail("Screen locked or session stopped during capture");
                return result.toString();
            }
            case "open_notifications":{
                JSONObject req=new JSONObject().put("steps",new JSONArray().put(new JSONObject().put("op","notifications")));
                JSONObject result=fastRequest(adb,req);
                return reply(result.optBoolean("ok"),result.toString());
            }
            case "get_ui_tree": return uiTree(adb);
            case "tap": return shellReply(adb,"input tap "+coord(a,"x",m.widthPixels)+" "+coord(a,"y",m.heightPixels));
            case "swipe": return shellReply(adb,"input swipe "+coord(a,"x1",m.widthPixels)+" "+coord(a,"y1",m.heightPixels)+" "+coord(a,"x2",m.widthPixels)+" "+coord(a,"y2",m.heightPixels)+" "+integer(a,"duration_ms",100,1000));
            case "type_text": {
                String s=a.getString("text");
                if(!s.matches("[A-Za-z0-9 .,_@!?-]{1,60}"))return fail("Only short ASCII text; no passwords or shell syntax");
                return shellReply(adb,"input text '"+s.replace(" ","%s")+"'");
            }
            case "press_back": return shellReply(adb,"input keyevent 4");
            case "press_home": return shellReply(adb,"input keyevent 3");
            case "press_enter": return shellReply(adb,"input keyevent 66");
            default: return fail("Unknown tool");
        }
    }
    private JSONObject systemStatus()throws Exception{
        BatteryManager bm=getSystemService(BatteryManager.class);
        ActivityManager am=getSystemService(ActivityManager.class);
        ActivityManager.MemoryInfo mem=new ActivityManager.MemoryInfo();am.getMemoryInfo(mem);
        StatFs fs=new StatFs(getFilesDir().getAbsolutePath());
        ConnectivityManager cm=getSystemService(ConnectivityManager.class);
        NetworkCapabilities nc=cm.getNetworkCapabilities(cm.getActiveNetwork());
        JSONArray transports=new JSONArray();
        if(nc!=null){
            if(nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI))transports.put("wifi");
            if(nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))transports.put("cellular");
            if(nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))transports.put("ethernet");
            if(nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN))transports.put("vpn");
        }
        return new JSONObject().put("battery_percent",bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("charging",bm.isCharging()).put("ram_available_bytes",mem.availMem).put("ram_total_bytes",mem.totalMem)
            .put("low_memory",mem.lowMemory).put("storage_available_bytes",fs.getAvailableBytes())
            .put("storage_total_bytes",fs.getTotalBytes()).put("uptime_ms",SystemClock.elapsedRealtime())
            .put("network_transports",transports).put("internet_validated",nc!=null&&nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
            .put("local_shell",localAlive()).put("mcp_ready",ready)
            .put("sculpt_service_bound",sculptBinding.connected()).put("sculpt_transport",projectRoute).put("screen_interactive",getSystemService(PowerManager.class).isInteractive())
            .put("active_tool",projectTask.isEmpty()?operation:projectTask).put("active_ms",projectTask.isEmpty()&&operation.isEmpty()?0:Math.max(0,SystemClock.elapsedRealtime()-(projectTask.isEmpty()?operationStarted:projectStarted)))
            .put("command_timeouts",timeouts).put("local_restarts",localRestarts).put("last_recovery_ms",lastRecoveryMs);
    }
    private JSONObject appInfo(String p)throws Exception{
        if(!p.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))throw new IOException("Invalid package");
        PackageManager pm=getPackageManager();
        if(pm.getLaunchIntentForPackage(p)==null&&!p.equals(getPackageName()))throw new IOException("App not launchable");
        PackageInfo info=pm.getPackageInfo(p,0);
        return new JSONObject().put("package",p).put("label",info.applicationInfo.loadLabel(pm).toString())
            .put("version_name",info.versionName==null?"":info.versionName).put("version_code",info.getLongVersionCode())
            .put("enabled",info.applicationInfo.enabled).put("target_sdk",info.applicationInfo.targetSdkVersion);
    }
    private JSONObject uiRead(LocalAdb adb,JSONObject step)throws Exception{
        JSONObject req=new JSONObject().put("read_only",true).put("steps",new JSONArray().put(step));
        JSONObject result=fastRequest(adb,req);
        if(!result.optBoolean("ok"))throw new IOException(result.optString("error","UI read failed"));
        return result.getJSONArray("results").getJSONObject(0).getJSONObject("data");
    }
    private static JSONObject imageReply(Bitmap source,Rect crop,String message)throws Exception{
        Bitmap clipped=source,reduced=source;
        try{
            if(crop!=null){
                if(!crop.intersect(0,0,source.getWidth(),source.getHeight())||crop.isEmpty())throw new IOException("Element outside screenshot");
                clipped=Bitmap.createBitmap(source,crop.left,crop.top,crop.width(),crop.height());
            }
            double scale=Math.min(1,1200.0/Math.max(clipped.getWidth(),clipped.getHeight()));
            reduced=scale<1?Bitmap.createScaledBitmap(clipped,Math.max(1,(int)(clipped.getWidth()*scale)),Math.max(1,(int)(clipped.getHeight()*scale)),true):clipped;
            try(ByteArrayOutputStream out=new ByteArrayOutputStream()){
                if(!reduced.compress(Bitmap.CompressFormat.JPEG,80,out)||out.size()>2000000)throw new IOException("JPEG encode failed or exceeds limit");
                return new JSONObject().put("ok",true).put("message",message).put("image",Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP)).put("mime","image/jpeg");
            }
        }finally{
            if(reduced!=source&&reduced!=clipped)reduced.recycle();
            if(clipped!=source)clipped.recycle();
        }
    }
    private Bitmap rawScreen(LocalAdb adb)throws Exception{
        byte[] raw=operations(adb).capturePng();
        Bitmap b=BitmapFactory.decodeByteArray(raw,0,raw.length);
        if(b==null)throw new IOException("Screenshot unavailable");
        return b;
    }
    private String captureUi(LocalAdb adb,JSONObject a)throws Exception{
        String pkg=a.optString("package","");
        JSONObject step=new JSONObject(a.toString()).put("op","snapshot");
        JSONObject before=uiRead(adb,step);
        String actual=before.getString("package");
        Bitmap b=rawScreen(adb);
        try{
            JSONObject after=uiRead(adb,new JSONObject().put("op","snapshot").put("package",actual).put("max_nodes",1));
            if(!uiAllowed()||!actual.equals(after.optString("package"))||
                !before.optString("window_bounds").equals(after.optString("window_bounds")))
                return fail("UI changed during capture; inspect and retry");
            before.put("capture_note","Tree and image are adjacent reads, not atomic; package and window bounds rechecked.");
            return imageReply(b,null,before.toString()).toString();
        }finally{b.recycle();}
    }
    private String captureNode(LocalAdb adb,JSONObject a)throws Exception{
        String pkg=a.getString("package");if(pkg.isEmpty())throw new IOException("Expected package required");
        JSONObject step=new JSONObject().put("op","find").put("package",pkg).put("selector",a.getJSONObject("selector"));
        JSONObject node=uiRead(adb,step);
        String bounds=node.getString("bounds");
        Matcher m=Pattern.compile("\\[(-?\\d+),(-?\\d+)\\]\\[(-?\\d+),(-?\\d+)\\]").matcher(bounds);
        if(!m.matches())throw new IOException("Invalid bounds");
        Rect crop=new Rect(Integer.parseInt(m.group(1)),Integer.parseInt(m.group(2)),Integer.parseInt(m.group(3)),Integer.parseInt(m.group(4)));
        Bitmap b=rawScreen(adb);
        try{
            JSONObject after=uiRead(adb,step);
            if(!uiAllowed()||!bounds.equals(after.optString("bounds"))||
                !node.optString("ref").equals(after.optString("ref"))||
                !node.optString("text").equals(after.optString("text"))||
                !node.optString("content-desc").equals(after.optString("content-desc")))
                return fail("Element changed during capture; inspect and retry");
            node.put("capture_note","Cropped screen coordinates; target rechecked, reads are not atomic.");
            return imageReply(b,crop,node.toString()).toString();
        }finally{b.recycle();}
    }
    private static int integer(JSONObject a,String name,int lo,int hi)throws JSONException{
        Object v=a.get(name);if(!(v instanceof Number))throw new JSONException("Invalid integer");
        double d=((Number)v).doubleValue();if(d<lo||d>hi||d!=Math.rint(d))throw new JSONException("Out of range");return (int)d;
    }
    private static int coord(JSONObject a,String name,int size)throws JSONException{return (int)Math.round(integer(a,name,0,1000)*(size-1)/1000.0);}
    private String screenshot(LocalAdb adb)throws Exception{
        byte[] raw=operations(adb).capturePng();
        Bitmap b=BitmapFactory.decodeByteArray(raw,0,raw.length);
        if(b==null)return fail("ADB screenshot unavailable");
        int w=b.getWidth(),h=b.getHeight();double scale=Math.min(1,1200.0/Math.max(w,h));
        Bitmap reduced=scale<1?Bitmap.createScaledBitmap(b,Math.max(1,(int)(w*scale)),Math.max(1,(int)(h*scale)),true):b;
        try(ByteArrayOutputStream out=new ByteArrayOutputStream()){
            if(!reduced.compress(Bitmap.CompressFormat.JPEG,80,out))return fail("JPEG encode failed");
            if(out.size()>2_000_000)return fail("Screenshot too large");
            return new JSONObject().put("ok",true).put("message","ADB screen "+w+"×"+h+"; normalized coordinates 0–1000").put("image",Base64.encodeToString(out.toByteArray(),Base64.NO_WRAP)).put("mime","image/jpeg").toString();
        }finally{if(reduced!=b)reduced.recycle();b.recycle();}
    }
    private void closeFastUi(){
        FastUiClient c=fastUi;fastUi=null;workerReady=false;if(c!=null)c.close();
    }
    private boolean uiAllowed(){
        return active&&!getSystemService(KeyguardManager.class).isKeyguardLocked()
            &&getSystemService(PowerManager.class).isInteractive();
    }
    private JSONObject fastRequest(LocalAdb adb,JSONObject req)throws Exception{
        if(!uiAllowed())throw new IOException("Unlock and wake phone manually");
        LocalShellClient local=localShell;
        if(local!=null&&local.isAlive())return local.ui(req);
        if(!workerDisabled){
            FastUiClient c=fastUi;
            if(c==null){c=new FastUiClient(this,adb);fastUi=c;workerReady=false;}
            if(!workerReady){
                try{
                    JSONObject probe=new JSONObject().put("read_only",true).put("max_ms",3000)
                        .put("steps",new JSONArray().put(new JSONObject().put("op","snapshot").put("max_nodes",1)));
                    JSONObject result=c.request(probe);
                    if(!result.optBoolean("ok")){
                        String why=result.optString("error","unknown");
                        if(why.contains("No active window")||why.contains("Batch deadline")){
                            // Temporary lack of an accessible window is not a worker failure.
                            // No user action has executed; preserve the process for the next call.
                            return new JSONObject().put("ok",false).put("engine","persistent_uiautomation")
                                .put("completed",0).put("error","UI window not ready; retry when the screen is active")
                                .put("results",new JSONArray());
                        }
                        throw new IOException("Fast UI probe rejected: "+why);
                    }
                    workerReady=true;
                }catch(Exception ex){
                    workerDisabled=true;closeFastUi();
                    if(!adb.isConnected())throw new IOException("UI worker stopped and ADB disconnected; no actions executed");
                }
            }
            if(!workerDisabled){
                try{return c.request(req);}
                catch(Exception ex){
                    workerDisabled=true;closeFastUi();
                    // A request could have already changed UI. Never replay it.
                    throw new IOException("Fast UI stopped; result uncertain. Inspect UI before a new action.");
                }
            }
        }
        JSONArray steps=req.optJSONArray("steps");
        if(steps!=null)for(int i=0;i<steps.length();i++){
            JSONObject step=steps.getJSONObject(i),selector=step.optJSONObject("selector");
            if(step.has("row_id")||"overlap".equals(step.optString("scroll_mode"))||
                (selector!=null&&selector.has("ref"))||"notifications".equals(step.optString("op")))
                return new JSONObject().put("ok",false).put("engine","compressed_batch").put("completed",0)
                    .put("error","This operation requires the persistent UI worker").put("results",new JSONArray());
            if("observe".equals(step.optString("op")))
                return new JSONObject().put("ok",false).put("engine","compressed_batch").put("completed",0)
                    .put("error","Delta observation requires the persistent UI worker; use ui_snapshot").put("results",new JSONArray());
        }
        return new DumpUiBatch(new AdbOperations(this,adb),this::uiAllowed).run(req);
    }
    private String shellReply(LocalAdb adb,String command)throws Exception{
        AdbOperations.Result r=operations(adb).shell(command,20,false);
        return r.exit==0?ok(r.stdout.trim()):r.exit<0?fail("Command dispatched; exit not confirmed. Inspect current state before retrying.") :fail("ADB exit "+r.exit+": "+r.stderr.substring(0,Math.min(350,r.stderr.length())));
    }
    private String uiTree(LocalAdb adb)throws Exception{
        JSONObject req=new JSONObject().put("read_only",true).put("max_ms",15000)
            .put("steps",new JSONArray().put(new JSONObject().put("op","snapshot").put("max_nodes",350)));
        JSONObject result=fastRequest(adb,req);
        if(!result.optBoolean("ok"))return fail(result.optString("error","UI snapshot failed"));
        JSONObject data=result.getJSONArray("results").getJSONObject(0).getJSONObject("data");
        if(!data.has("engine"))data.put("engine",result.optString("engine","persistent_uiautomation"));
        return ok(data.toString());
    }
    private static String ok(String text){return reply(true,text.isEmpty()?"ADB command sent":text);}
    private static String fail(String text){return reply(false,text);}
    private static String reply(boolean ok,String text){try{return new JSONObject().put("ok",ok).put("message",text).toString();}catch(JSONException e){return "{\"ok\":false,\"message\":\"Encoding failed\"}";}}
}

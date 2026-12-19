package dev.local.mcpagent;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.*;
import android.provider.Settings;
import android.text.*;
import android.text.method.PasswordTransformationMethod;
import android.view.*;
import android.widget.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    // Flat, opaque graphite surfaces on a diffuse violet background.
    private static final int BG=0xff101119, SURFACE=0xff1d1e2b, HIGH=0xff272838,
        FIELD=0xff161722, INK=0xfff0eff7, MUTED=0xffb3b3c5, PRIMARY=0xffbba8ff,
        ON_PRIMARY=0xff221744, SECONDARY=0xff302b48, LINE=0xff38394b, GREEN=0xff63dda2,
        ERROR=0xffffb4ab, OFF=0xff8e90a3;
    private static final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private LinearLayout root,advanced,manual,config,adbDetails;
    private TextView adbState,tunnelState,shellState,headline,primary,adbButton,diagnostic,saved,localButton,summary,manualButton,mcpButton;
    private ConnectionRing ring;
    private TextView ringDetail;
    private EditText tunnelId,key,port,pairPort,pin;
    private Switch remember,input,fullAdb,autoAdb;
    private boolean busy=false,adbConnected=false;
    private String localMessage="";
    private final Runnable refresh=new Runnable(){public void run(){update();main.postDelayed(this,800);}};

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        Window w=getWindow();w.setStatusBarColor(BG);w.setNavigationBarColor(BG);
        w.getDecorView().setSystemUiVisibility(0);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        root=vertical();root.setPadding(dp(20),dp(12),dp(20),dp(24));
        root.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets i=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.ime());
            v.setPadding(dp(20),dp(12)+i.top,dp(20),dp(24)+i.bottom);
            return insets;
        });
        scroll.addView(root);
        FrameLayout scene=new FrameLayout(this);
        scene.setBackground(new AmbientBackground());
        scene.addView(scroll,new FrameLayout.LayoutParams(-1,-1));
        setContentView(scene);
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark=new ImageView(this);mark.setImageResource(R.drawable.ic_launcher_badge);
        mark.setScaleType(ImageView.ScaleType.FIT_CENTER);mark.setContentDescription("Android MCP");
        top.addView(mark,new LinearLayout.LayoutParams(dp(42),dp(42)));
        LinearLayout titles=vertical();LinearLayout.LayoutParams titleParams=new LinearLayout.LayoutParams(0,-2,1);titleParams.leftMargin=dp(14);
        titles.addView(text("Android MCP",23,INK,true));titles.addView(text("Local device agent",12,MUTED,false));
        top.addView(titles,titleParams);TextView ver=text("0.4.2",11,MUTED,false);
        ver.setPadding(dp(9),dp(5),dp(9),dp(5));ver.setBackground(shape(SURFACE,10,LINE));top.addView(ver);root.addView(top);
        space(root,12);

        LinearLayout hero=vertical();root.addView(hero,new LinearLayout.LayoutParams(-1,-2));
        FrameLayout ringFrame=new FrameLayout(this);
        ring=new ConnectionRing(this);
        ringFrame.addView(ring,new FrameLayout.LayoutParams(dp(208),dp(208),Gravity.CENTER));
        LinearLayout ringCopy=vertical();ringCopy.setGravity(Gravity.CENTER);
        headline=text("Не подключено",18,INK,true);headline.setGravity(Gravity.CENTER);
        ringCopy.addView(headline,new LinearLayout.LayoutParams(-1,-2));
        space(ringCopy,4);
        ringDetail=text("Готов к запуску",12,MUTED,false);ringDetail.setGravity(Gravity.CENTER);
        ringCopy.addView(ringDetail,new LinearLayout.LayoutParams(-1,-2));
        ringCopy.setTranslationY(dp(21));ringFrame.addView(ringCopy,new FrameLayout.LayoutParams(dp(166),-2,Gravity.CENTER));
        hero.addView(ringFrame,new LinearLayout.LayoutParams(-1,dp(214)));
        space(hero,8);
        LinearLayout statusRow=new LinearLayout(this);
        adbState=statusTile("ADB",statusRow);
        statusRow.addView(new Space(this),new LinearLayout.LayoutParams(dp(8),1));
        tunnelState=statusTile("MCP",statusRow);
        statusRow.addView(new Space(this),new LinearLayout.LayoutParams(dp(8),1));
        shellState=statusTile("Shell",statusRow);hero.addView(statusRow);
        space(hero,12);primary=action("Подключить всё",PRIMARY,ON_PRIMARY,this::primaryAction);
        hero.addView(primary,new LinearLayout.LayoutParams(-1,dp(52)));
        space(hero,8);summary=text("",12,MUTED,false);summary.setGravity(Gravity.CENTER);hero.addView(summary);

        space(root,12);adbDetails=fold(root,"ADB и локальный shell",false);
        autoAdb=toggle(adbDetails,"Автоматический поиск порта ADB",LocalStore.prefs().getBoolean("adb_auto",true));
        autoAdb.setOnCheckedChangeListener((v,checked)->{
            LocalStore.prefs().edit().putBoolean("adb_auto",checked).apply();
            update();
        });
        adbButton=action("Найти и подключить ADB",SECONDARY,PRIMARY,()->connectAdb(true));
        adbDetails.addView(adbButton,new LinearLayout.LayoutParams(-1,dp(50)));
        space(adbDetails,8);
        localButton=action("Активировать локальный shell",SECONDARY,PRIMARY,this::activateLocal);
        adbDetails.addView(localButton,new LinearLayout.LayoutParams(-1,dp(50)));
        space(adbDetails,8);adbDetails.addView(text("ADB активирует локальный shell. MCP передаёт команды через интернет. Shell работает с разрешениями текущей сессии. Без активного MCP shell не запускается.",12,MUTED,false));

        space(adbDetails,10);manual=fold(adbDetails,"Ручное подключение по порту",false);
        fieldLabel(manual,"Порт подключения ADB");
        port=field(manual,"Например, 46199",false);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);port.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        port.setTypeface(Typeface.MONOSPACE);port.setTextSize(18);
        int last=LocalStore.prefs().getInt("adb_port",0);
        if(last>0)port.setText(Integer.toString(last));
        space(manual,8);
        manualButton=action("Подключить по порту",SECONDARY,PRIMARY,()->connectAdb(false));
        manual.addView(manualButton,new LinearLayout.LayoutParams(-1,dp(50)));
        space(manual,6);manual.addView(text("Ручное подключение не требует отключать автопоиск.",12,MUTED,false));

        space(adbDetails,10);advanced=fold(adbDetails,"Первичное сопряжение: порт и код",false);
        advanced.addView(text("После установки или отзыва ADB-ключа открой окно сопряжения в беспроводной отладке.",12,MUTED,false));
        space(advanced,8);addButton(advanced,"Сопряжение через уведомление",SECONDARY,PRIMARY,this::notificationPair);
        space(advanced,10);fieldLabel(advanced,"Порт сопряжения");pairPort=field(advanced,"Порт из окна сопряжения",false);pairPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        space(advanced,10);fieldLabel(advanced,"Код сопряжения");pin=field(advanced,"6 цифр",true);pin.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        space(advanced,10);addButton(advanced,"Сопрячь",SECONDARY,PRIMARY,this::manualPair);
        space(adbDetails,8);addButton(adbDetails,"Настройки разработчика",HIGH,INK,this::openDeveloper);

        space(root,12);config=fold(root,"OpenAI и разрешения",LocalStore.get("tunnel_id","").isEmpty());
        mcpButton=action("Подключить только MCP",SECONDARY,PRIMARY,this::mcpOnlyAction);
        config.addView(mcpButton,new LinearLayout.LayoutParams(-1,dp(50)));
        space(config,8);config.addView(text("Запускает туннель без автоматического подключения ADB и shell. STOP завершает текущую MCP-сессию и связанный локальный shell.",12,MUTED,false));
        space(config,12);
        fieldLabel(config,"Tunnel ID");tunnelId=field(config,"tunnel_…",false);tunnelId.setText(LocalStore.get("tunnel_id",""));
        tunnelId.setTypeface(Typeface.MONOSPACE);
        space(config,14);fieldLabel(config,"Runtime API Key");
        LinearLayout keyRow=new LinearLayout(this);keyRow.setGravity(Gravity.CENTER_VERTICAL);
        key=makeField("sk-…",true);key.setTypeface(Typeface.MONOSPACE);
        keyRow.addView(key,new LinearLayout.LayoutParams(0,dp(54),1));
        TextView reveal=action("Показать",HIGH,PRIMARY,()->{
            boolean hidden=key.getTransformationMethod()!=null;
            key.setTransformationMethod(hidden?null:PasswordTransformationMethod.getInstance());
            key.setSelection(key.length());
            View v=keyRow.getChildAt(1);((TextView)v).setText(hidden?"Скрыть":"Показать");
        });
        LinearLayout.LayoutParams rp=new LinearLayout.LayoutParams(dp(96),dp(54));rp.leftMargin=dp(8);keyRow.addView(reveal,rp);config.addView(keyRow);
        space(config,12);
        remember=toggle(config,"Запомнить API Key",LocalStore.prefs().getBoolean("remember",true));
        input=toggle(config,"Управление экраном",LocalStore.prefs().getBoolean("input_enabled",true));
        fullAdb=toggle(config,"Полный ADB-доступ",LocalStore.prefs().getBoolean("full_adb",false));
        config.addView(text("Shell, файлы и установка APK. Разрешение действует до остановки MCP, без запросов на каждую команду.",12,MUTED,false));
        try{if(remember.isChecked())key.setText(LocalStore.getSecret("runtime_key"));}catch(Exception e){localMessage="Введи API Key заново.";}
        space(config,10);addButton(config,"Сохранить настройки",SECONDARY,PRIMARY,()->saveSettings(true));
        saved=text("",12,MUTED,false);config.addView(saved);

        space(root,12);LinearLayout powerCard=fold(root,"Работа в фоне",false);
        powerCard.addView(text("Активная MCP-сессия удерживает процессор, восстанавливает туннель, ADB и ранее активированный локальный shell в текущей сессии. Повышает расход батареи. STOP прекращает работу. После завершения процесса, принудительной остановки или перезагрузки shell активируется вручную.",13,MUTED,false));
        space(powerCard,10);addButton(powerCard,"Настройки энергосбережения",SECONDARY,PRIMARY,()->{
            try{startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}
            catch(Exception e){startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+getPackageName())));}
        });
        space(root,12);LinearLayout diagCard=fold(root,"Диагностика",false);
        diagnostic=text("Готово к подключению",13,INK,false);diagnostic.setTextIsSelectable(true);diagCard.addView(diagnostic);
        space(diagCard,10);addButton(diagCard,"Копировать статус",HIGH,INK,()->{
            ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("MCP status",diagnostic.getText()));toast("Скопировано");
        });

        space(root,16);TextView footer=text(Build.MANUFACTURER+" "+Build.MODEL+"  ·  Android "+Build.VERSION.RELEASE,11,OFF,false);footer.setGravity(Gravity.CENTER);root.addView(footer);
    }
    @Override protected void onStart(){super.onStart();ring.setForeground(true);main.removeCallbacks(refresh);main.post(refresh);}
    @Override protected void onStop(){ring.setForeground(false);main.removeCallbacks(refresh);super.onStop();}
    private void update(){
        if(!busy){try{adbConnected=LocalAdb.get().isConnected();}catch(Exception|LinkageError e){adbConnected=false;}}
        boolean local=TunnelService.localReady();
        boolean starting=TunnelService.localStarting;
        boolean running=TunnelService.running;
        boolean online=TunnelService.ready&&(adbConnected||local);
        int mode=TunnelService.ready&&local?ConnectionRing.READY:
            starting||busy||running&&!TunnelService.ready?ConnectionRing.STARTING:
            running||adbConnected?ConnectionRing.DEGRADED:ConnectionRing.OFF;
        ring.setState(mode);
        String title=mode==ConnectionRing.READY?"Система активна":mode==ConnectionRing.STARTING?"Подключение":
            online?"Режим ADB":TunnelService.ready?"Только MCP":adbConnected?"ADB подключён":running?"Ожидание":"Не подключено";
        String hint=mode==ConnectionRing.READY?"Связь через Binder":mode==ConnectionRing.STARTING?"Запуск компонентов":
            online?"Shell не активен":TunnelService.ready?"Нет локального доступа":adbConnected?"MCP остановлен":"Готов к запуску";
        setLabel(headline,title);setLabel(ringDetail,hint);
        headline.setTextColor(INK);
        setLabel(adbState,adbConnected?"● В сети":"○ Нет связи");adbState.setTextColor(adbConnected?GREEN:MUTED);
        setLabel(tunnelState,TunnelService.ready?"● В сети":running?"◌ Запуск":"○ Стоп");
        tunnelState.setTextColor(TunnelService.ready?GREEN:MUTED);
        setLabel(shellState,local?"● Активен":starting?"◌ Запуск":"○ Неактивен");
        shellState.setTextColor(local?GREEN:starting?PRIMARY:MUTED);
        String detail;
        if(local)detail=adbConnected?"Binder активен · ADB доступен":"Binder активен · ADB отключён";
        else if(starting)detail=TunnelService.localStatus;
        else if(running)detail="Shell: "+TunnelService.localStatus+". "+(adbConnected?"Транспорт ADB.":"Нет локального транспорта.");
        else detail="ADB, локальный shell и MCP";
        if(!localMessage.isEmpty()&&!starting&&!detail.contains(localMessage))detail+="\n"+localMessage;
        if(!PairingService.status.isEmpty()&&!running)detail+="\n"+PairingService.status;
        setLabel(summary,detail);
        setLabel(primary,running?"Остановить всё":busy?"Подключение…":"Подключить всё");
        primary.setEnabled(running||!busy);
        primary.setTextColor(running?INK:ON_PRIMARY);
        if(primary.getTag()==null||!primary.getTag().equals(running)){
            primary.setTag(running);primary.setBackground(buttonBackground(running?HIGH:PRIMARY));
        }
        setLabel(mcpButton,running?"Остановить MCP":"Подключить только MCP");
        mcpButton.setEnabled(running||!busy);
        adbButton.setEnabled(!busy&&!starting&&!local);
        manualButton.setEnabled(!busy&&!starting&&!local);
        if(!busy&&adbConnected){
            int current=LocalStore.prefs().getInt("adb_port",0);
            if(current>0&&!port.hasFocus()&&!port.getText().toString().equals(Integer.toString(current)))port.setText(Integer.toString(current));
        }
        localButton.setEnabled(!busy&&!starting&&!local&&running);
        localButton.setText(local?"Локальный shell активен":starting?"Активация…":running?"Активировать локальный shell":"Запусти MCP или всё");
        diagnostic.setText("ADB: "+(adbConnected?"подключён":"не подключён")+"\nLocal IPC: "+(local?"активен":TunnelService.localStatus)+"\nТранспорт: "+(local?"Binder":adbConnected?"ADB":"нет")+"\nMCP: "+TunnelService.status+(localMessage.isEmpty()?"":"\n"+localMessage));
    }
    private static void setLabel(TextView view,String value){
        if(!android.text.TextUtils.equals(view.getText(),value))view.setText(value);
    }
    private void activateLocal(){
        if(busy||!TunnelService.running||TunnelService.localStarting||TunnelService.localReady())return;
        busy=true;localMessage="";update();
        if(!TunnelService.activateLocal((ok,msg)->{
            if(isDestroyed())return;busy=false;localMessage=msg;update();
        })){busy=false;localMessage="MCP не активен или shell запускается";update();}
    }
    private boolean notifications(){
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},5);toast("Разреши уведомления и повтори действие");return false;
        }
        if(!getSystemService(NotificationManager.class).areNotificationsEnabled()){toast("Включи уведомления приложения");return false;}
        return true;
    }
    private void primaryAction(){
        if(TunnelService.running){stopSession(true);return;}
        if(busy||PairingService.running||!saveSettings(false)||!notifications())return;
        startTunnel(true);
    }
    private void mcpOnlyAction(){
        if(TunnelService.running){stopSession(false);return;}
        if(busy||PairingService.running||!saveSettings(false)||!notifications())return;
        startTunnel(false);
    }
    private void stopSession(boolean all){
        localMessage="";
        startService(new Intent(this,TunnelService.class).setAction(TunnelService.STOP).putExtra("disconnect_adb",all));
        update();
    }
    private boolean saveSettings(boolean notify){
        String id=value(tunnelId),secret=value(key);
        if(!id.matches("tunnel_([a-z0-9]{4}_)?[a-z0-9]{32}")){expand(config,"OpenAI и разрешения");toast("Вставь полный Tunnel ID");return false;}
        if(secret.isEmpty()){expand(config,"OpenAI и разрешения");toast("Введи API Key");return false;}
        try{
            LocalStore.putSecret("runtime_key",remember.isChecked()?secret:"");
            LocalStore.prefs().edit().putString("tunnel_id",id).remove("organization")
                .putBoolean("remember",remember.isChecked()).putBoolean("input_enabled",input.isChecked()).putBoolean("full_adb",fullAdb.isChecked()).apply();
            saved.setText(remember.isChecked()?"Настройки сохранены":"API Key не сохраняется");
            if(notify)toast("Настройки сохранены");return true;
        }catch(Exception e){toast("Ошибка сохранения настроек");return false;}
    }
    private void startTunnel(boolean all){
        if(TunnelService.running)return;
        Intent i=new Intent(this,TunnelService.class).setAction(TunnelService.START)
            .putExtra("id",value(tunnelId)).putExtra("key",value(key)).putExtra("input",input.isChecked()).putExtra("shell",fullAdb.isChecked()).putExtra("start_all",all);
        try{startForegroundService(i);localMessage="";}catch(Exception e){localMessage="Ошибка запуска: "+e.getClass().getSimpleName();}update();
    }
    private void connectAdb(boolean automatic){
        if(busy||PairingService.running)return;
        final int p;try{p=automatic?0:parsePort(port);}catch(Exception e){toast("Введи порт ADB от 1 до 65535");return;}
        busy=true;localMessage=p==0?"Поиск локального ADB через mDNS…":"Подключение к 127.0.0.1:"+p;update();
        if(TunnelService.running){
            if(!TunnelService.reconnectLocally(p,(ok,msg)->{
                if(isDestroyed())return;busy=false;adbConnected=ok;localMessage=msg;update();
            })){busy=false;localMessage="Сервис MCP остановлен. Повтори подключение.";update();}
            return;
        }
        if(p>0)LocalStore.prefs().edit().putInt("adb_port",p).apply();
        io.execute(()->{
            boolean ok=false;String msg;
            try{LocalAdb adb=LocalAdb.get();ok=p==0?adb.connectAuto(this):adb.connectSelf(p);msg=ok?"ADB подключён":"ADB не подключён. Проверь порт и сопряжение.";}
            catch(Exception|LinkageError e){msg="ADB: "+e.getClass().getSimpleName()+". Проверь порт и сопряжение.";}
            final boolean success=ok;final String result=msg;
            runOnUiThread(()->{if(isDestroyed())return;busy=false;adbConnected=success;localMessage=result;update();});
        });
    }
    private void notificationPair(){
        if(busy||TunnelService.running||PairingService.running){toast("Останови текущую сессию или сопряжение");return;}
        if(!notifications())return;
        startForegroundService(new Intent(this,PairingService.class).setAction(PairingService.START));
        openDeveloper();
    }
    private void manualPair(){
        if(busy||TunnelService.running||PairingService.running){toast("Сначала заверши текущее сопряжение или MCP");return;}
        try{
            int p=parsePort(pairPort);String c=value(pin);if(!c.matches("[0-9]{6}"))throw new IllegalArgumentException();
            pin.setText("");busy=true;localMessage="Сопряжение…";update();
            io.execute(()->{String msg;try{
                boolean ok=LocalAdb.get().pairSelf(p,c);if(ok)LocalStore.prefs().edit().putBoolean("paired",true).apply();
                msg=ok?"Сопряжено. Нажми «Подключить всё».":"Сопряжение отклонено";
            }catch(Exception|LinkageError e){msg="ADB: "+e.getClass().getSimpleName();}
                final String result=msg;runOnUiThread(()->{if(isDestroyed())return;busy=false;localMessage=result;update();});
            });
        }catch(Exception e){toast("Проверь порт и 6 цифр");}
    }
    private void openDeveloper(){try{startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));}catch(Exception e){toast("Открой параметры разработчика вручную");}}
    private int parsePort(EditText f){int p=Integer.parseInt(value(f));if(p<1||p>65535)throw new IllegalArgumentException();return p;}
    private String value(EditText e){return e.getText().toString().trim();}
    private int dp(int x){return Math.round(x*getResources().getDisplayMetrics().density);}
    private GradientDrawable shape(int color,int radius,int stroke){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));if(stroke!=0)d.setStroke(dp(1),stroke);return d;}
    private LinearLayout vertical(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private TextView text(String s,int size,int color,boolean bold){TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(color);if(bold)v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));return v;}
    private void space(LinearLayout parent,int height){parent.addView(new Space(this),new LinearLayout.LayoutParams(1,dp(height)));}
    private void section(LinearLayout parent,String name){TextView v=text(name,19,INK,true);v.setPadding(dp(4),0,0,dp(10));parent.addView(v);}
    private LinearLayout panel(LinearLayout parent,int radius,int color,int pad){LinearLayout l=vertical();l.setBackground(shape(color,radius,0));l.setPadding(dp(pad),dp(pad),dp(pad),dp(pad));parent.addView(l,new LinearLayout.LayoutParams(-1,-2));return l;}
    private void expand(LinearLayout body,String label){
        body.setVisibility(View.VISIBLE);
        TextView header=(TextView)((LinearLayout)body.getParent()).getChildAt(0);
        header.setCompoundDrawablesWithIntrinsicBounds(null,null,new Chevron(this,true),null);
        header.setContentDescription(label+", развёрнуто");
    }
    private LinearLayout fold(LinearLayout parent,String label,boolean expanded){
        LinearLayout card=panel(parent,14,SURFACE,6);
        card.setBackground(shape(SURFACE,14,LINE));
        LinearLayout body=vertical();body.setPadding(dp(9),dp(6),dp(9),dp(8));
        TextView header=action(label,SURFACE,INK,()->{
            boolean open=body.getVisibility()!=View.VISIBLE;
            body.setVisibility(open?View.VISIBLE:View.GONE);
            TextView h=(TextView)card.getChildAt(0);
            h.setCompoundDrawablesWithIntrinsicBounds(null,null,new Chevron(this,open),null);
            h.setContentDescription(label+(open?", развёрнуто":", свёрнуто"));
        });
        header.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);header.setTextSize(15);header.setCompoundDrawablePadding(dp(8));
        header.setCompoundDrawablesWithIntrinsicBounds(null,null,new Chevron(this,expanded),null);
        header.setContentDescription(label+(expanded?", развёрнуто":", свёрнуто"));
        card.addView(header,new LinearLayout.LayoutParams(-1,dp(48)));
        card.addView(body);body.setVisibility(expanded?View.VISIBLE:View.GONE);
        return body;
    }
    private static final class Chevron extends android.graphics.drawable.Drawable {
        private final android.graphics.Paint p=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final boolean up;private final int size;
        Chevron(Context c,boolean up){
            this.up=up;size=Math.round(20*c.getResources().getDisplayMetrics().density);
            p.setColor(MUTED);p.setStyle(android.graphics.Paint.Style.STROKE);
            p.setStrokeWidth(Math.max(1,size*.075f));p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            p.setStrokeJoin(android.graphics.Paint.Join.ROUND);
        }
        @Override public int getIntrinsicWidth(){return size;}
        @Override public int getIntrinsicHeight(){return size;}
        @Override public void draw(android.graphics.Canvas c){
            android.graphics.Rect b=getBounds();float x=b.exactCenterX(),y=b.exactCenterY(),d=size*.2f;
            android.graphics.Path path=new android.graphics.Path();
            path.moveTo(x-d,y+(up?d/2:-d/2));path.lineTo(x,y+(up?-d/2:d/2));path.lineTo(x+d,y+(up?d/2:-d/2));c.drawPath(path,p);
        }
        @Override public void setAlpha(int a){p.setAlpha(a);}
        @Override public void setColorFilter(android.graphics.ColorFilter f){p.setColorFilter(f);}
        @Override public int getOpacity(){return android.graphics.PixelFormat.TRANSLUCENT;}
    }
    private TextView statusTile(String label,LinearLayout row){
        LinearLayout tile=vertical();tile.setPadding(dp(11),dp(13),dp(5),dp(12));tile.setBackground(shape(SURFACE,14,LINE));
        row.addView(tile,new LinearLayout.LayoutParams(0,-2,1));
        tile.addView(text(label,13,INK,true));space(tile,6);
        TextView result=text("○ Нет связи",12,MUTED,false);tile.addView(result);return result;
    }
    private TextView action(String s,int bg,int fg,Runnable run){
        TextView v=text(s,15,fg,true);v.setGravity(Gravity.CENTER);v.setMinHeight(dp(48));v.setPadding(dp(12),dp(8),dp(12),dp(8));
        v.setBackground(buttonBackground(bg));
        v.setClickable(true);v.setFocusable(true);v.setOnClickListener(x->run.run());return v;
    }
    private RippleDrawable buttonBackground(int bg){
        return new RippleDrawable(ColorStateList.valueOf(0x24c7b7ff),shape(bg,13,0),shape(0xffffffff,13,0));
    }
    private void addButton(LinearLayout l,String s,int bg,int fg,Runnable r){l.addView(action(s,bg,fg,r),new LinearLayout.LayoutParams(-1,dp(50)));}
    private void fieldLabel(LinearLayout l,String s){TextView t=text(s,13,MUTED,true);t.setPadding(0,0,0,dp(7));l.addView(t);}
    private EditText makeField(String hint,boolean secret){
        EditText e=new EditText(this);e.setSingleLine(true);e.setTextSize(15);e.setTextColor(INK);e.setHintTextColor(OFF);e.setHint(hint);
        e.setPadding(dp(14),dp(10),dp(14),dp(10));e.setBackground(shape(FIELD,14,LINE));
        e.setInputType(InputType.TYPE_CLASS_TEXT|(secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        if(secret){e.setSaveEnabled(false);e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);}
        e.setOnFocusChangeListener((v,hasFocus)->e.setBackground(shape(FIELD,14,hasFocus?PRIMARY:LINE)));
        return e;
    }
    private EditText field(LinearLayout l,String hint,boolean secret){EditText e=makeField(hint,secret);l.addView(e,new LinearLayout.LayoutParams(-1,dp(54)));return e;}
    private Switch toggle(LinearLayout l,String s,boolean enabled){
        Switch v=new Switch(this);v.setText(s);v.setTextSize(14);v.setTextColor(INK);v.setMinHeight(dp(48));v.setChecked(enabled);
        l.addView(v,new LinearLayout.LayoutParams(-1,-2));return v;
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    @Override protected void onDestroy(){main.removeCallbacksAndMessages(null);super.onDestroy();}
}

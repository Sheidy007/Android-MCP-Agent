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
    // Flat, opaque graphite surfaces on a diffuse indigo background.
    private static final int BG=0xff0b1019, SURFACE=0xff171f2e, HIGH=0xff242e42,
        FIELD=0xff101724, INK=0xfff4f7ff, MUTED=0xffb6c3d8, PRIMARY=0xffb4c6ff,
        ON_PRIMARY=0xff102957, SECONDARY=0xff233554, LINE=0xff344155, GREEN=0xff63e4bf,
        WAIT=0xffffcf88, OFF=0xff97a9c2;
    private static final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private LinearLayout root,advanced,manual,config,adbDetails;
    private TextView adbState,tunnelState,shellState,headline,primary,adbButton,diagnostic,saved,localButton,summary,manualButton,mcpButton;
    private final TextView[] sections=new TextView[4];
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
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setClipToPadding(true);
        scroll.setVerticalScrollBarEnabled(false);
        root=vertical();root.setPadding(dp(20),dp(12),dp(20),dp(24));
        scroll.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets i=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.ime());
            int side=Math.max(0,(v.getWidth()-i.left-i.right-dp(600))/2);
            v.setPadding(i.left+side,i.top,i.right+side,i.bottom);
            return insets;
        });
        scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(r-l!=or-ol)v.requestApplyInsets();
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
        titles.addView(text("Android MCP",23,INK,true));titles.addView(text("Агент устройства",12,MUTED,false));
        top.addView(titles,titleParams);String version="";
        try{version=getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(Exception ignored){}
        TextView ver=text(version,12,PRIMARY,true);
        ver.setPadding(dp(9),dp(5),dp(9),dp(5));ver.setBackground(shape(SECONDARY,20,0));top.addView(ver);root.addView(top);
        space(root,24);
        LinearLayout hero=panel(root,32,0xff1c293e,16);
        boolean stacked=getResources().getConfiguration().fontScale>1.3f||
            getResources().getConfiguration().screenWidthDp<340;
        LinearLayout stateRow=new LinearLayout(this);
        stateRow.setOrientation(stacked?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        stateRow.setGravity(Gravity.CENTER);hero.addView(stateRow,new LinearLayout.LayoutParams(-1,-2));
        ring=new ConnectionRing(this);ring.iconOnly=true;
        stateRow.addView(ring,new LinearLayout.LayoutParams(dp(88),dp(88)));
        LinearLayout ringCopy=vertical();
        int align=stacked?Gravity.CENTER:Gravity.START;
        ringCopy.setGravity(align);
        headline=text("Не подключено",22,INK,true);headline.setGravity(align);
        headline.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        ringCopy.addView(headline);space(ringCopy,4);
        ringDetail=text("Запустите ADB, MCP и Shell",14,MUTED,false);ringDetail.setGravity(align);ringCopy.addView(ringDetail);
        LinearLayout.LayoutParams copyParams=stacked?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-2,1);
        if(!stacked)copyParams.setMarginStart(dp(12));
        stateRow.addView(ringCopy,copyParams);
        space(hero,16);
        LinearLayout statusRow=new LinearLayout(this);
        if(stacked)statusRow.setOrientation(LinearLayout.VERTICAL);
        adbState=statusTile("ADB",statusRow);
        statusRow.addView(new Space(this),new LinearLayout.LayoutParams(stacked?1:dp(4),stacked?dp(4):1));
        tunnelState=statusTile("MCP",statusRow);
        statusRow.addView(new Space(this),new LinearLayout.LayoutParams(stacked?1:dp(4),stacked?dp(4):1));
        shellState=statusTile("Shell",statusRow);hero.addView(statusRow,new LinearLayout.LayoutParams(-1,-2));
        space(hero,16);primary=action("Подключить всё",PRIMARY,ON_PRIMARY,this::primaryAction);
        primary.setMinHeight(dp(56));primary.setTextSize(17);hero.addView(primary,new LinearLayout.LayoutParams(-1,-2));
        summary=text("",13,MUTED,false);summary.setGravity(Gravity.CENTER);
        summary.setPadding(dp(8),dp(12),dp(8),0);hero.addView(summary);

        space(root,24);section(root,"Управление");adbDetails=fold(root,"ADB и локальный shell",false);
        autoAdb=toggle(adbDetails,"Автоматический поиск порта ADB",LocalStore.prefs().getBoolean("adb_auto",true));
        autoAdb.setOnCheckedChangeListener((v,checked)->{
            LocalStore.prefs().edit().putBoolean("adb_auto",checked).apply();
            update();
        });
        adbButton=action("Найти и подключить ADB",SECONDARY,PRIMARY,()->connectAdb(true));
        adbDetails.addView(adbButton,new LinearLayout.LayoutParams(-1,-2));
        space(adbDetails,8);
        localButton=action("Активировать локальный shell",SECONDARY,PRIMARY,this::activateLocal);
        adbDetails.addView(localButton,new LinearLayout.LayoutParams(-1,-2));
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
        manual.addView(manualButton,new LinearLayout.LayoutParams(-1,-2));
        space(manual,6);manual.addView(text("Ручное подключение не требует отключать автопоиск.",12,MUTED,false));

        space(adbDetails,10);advanced=fold(adbDetails,"Первичное сопряжение: порт и код",false);
        advanced.addView(text("После установки или отзыва ADB-ключа открой окно сопряжения в беспроводной отладке.",12,MUTED,false));
        space(advanced,8);addButton(advanced,"Сопряжение через уведомление",SECONDARY,PRIMARY,this::notificationPair);
        space(advanced,10);fieldLabel(advanced,"Порт сопряжения");pairPort=field(advanced,"Порт из окна сопряжения",false);pairPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        space(advanced,10);fieldLabel(advanced,"Код сопряжения");pin=field(advanced,"6 цифр",true);pin.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        space(advanced,10);addButton(advanced,"Сопрячь",SECONDARY,PRIMARY,this::manualPair);
        space(adbDetails,8);addButton(adbDetails,"Настройки разработчика",HIGH,INK,this::openDeveloper);

        space(root,4);config=fold(root,"OpenAI и разрешения",LocalStore.get("tunnel_id","").isEmpty());
        fieldLabel(config,"Настройка в браузере");
        setupLink("Создать туннель","https://platform.openai.com/settings/organization/tunnels");
        setupLink("Создать API-ключ","https://platform.openai.com/api-keys");
        config.addView(text("Для создания туннеля нужны права Tunnels Read + Manage. Для ключа в приложении достаточно Tunnels Read + Use.",13,MUTED,false));
        space(config,12);
        setupLink("Подключить туннель в ChatGPT","https://chatgpt.com/plugins");
        config.addView(text("После запуска MCP нажми «+» в ChatGPT, выбери Add custom MCP server, затем Connection → Tunnel и свой туннель.",13,MUTED,false));
        space(config,16);
        mcpButton=action("Подключить только MCP",SECONDARY,PRIMARY,this::mcpOnlyAction);
        config.addView(mcpButton,new LinearLayout.LayoutParams(-1,-2));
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
        if(remember.isChecked())io.execute(()->{
            try{
                String secret=LocalStore.getSecret("runtime_key");
                main.post(()->{if(!isDestroyed()&&remember.isChecked()&&key.length()==0&&!key.hasFocus())key.setText(secret);});
            }catch(Exception e){main.post(()->localMessage="Введи API Key заново.");}
        });
        space(config,10);addButton(config,"Сохранить настройки",SECONDARY,PRIMARY,()->saveSettings(true,false));
        saved=text("",12,MUTED,false);config.addView(saved);

        space(root,4);LinearLayout powerCard=fold(root,"Работа в фоне",false);
        powerCard.addView(text("Активная MCP-сессия удерживает процессор, восстанавливает туннель, ADB и ранее активированный локальный shell в текущей сессии. Повышает расход батареи. STOP прекращает работу. После завершения процесса, принудительной остановки или перезагрузки shell активируется вручную.",13,MUTED,false));
        space(powerCard,10);addButton(powerCard,"Настройки энергосбережения",SECONDARY,PRIMARY,()->{
            try{startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}
            catch(Exception e){try{startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+getPackageName())));}catch(Exception ignored){toast("Открой настройки батареи вручную");}}
        });
        space(root,4);LinearLayout diagCard=fold(root,"Диагностика",false);
        diagnostic=text("Готово к подключению",13,INK,false);diagnostic.setTextIsSelectable(true);diagCard.addView(diagnostic);
        space(diagCard,10);addButton(diagCard,"Копировать статус",HIGH,INK,()->{
            ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("MCP status",diagnostic.getText()));toast("Скопировано");
        });

        space(root,16);TextView footer=text(Build.MANUFACTURER+" "+Build.MODEL+"  ·  Android "+Build.VERSION.RELEASE,11,OFF,false);footer.setGravity(Gravity.CENTER);root.addView(footer);
    }
    @Override protected void onStart(){super.onStart();ring.setForeground(true);main.removeCallbacks(refresh);main.post(refresh);}
    @Override protected void onStop(){ring.setForeground(false);main.removeCallbacks(refresh);super.onStop();}
    private void update(){
        Boolean sample=AdbStatus.snapshot();
        if(!busy)adbConnected=Boolean.TRUE.equals(sample);
        boolean local=TunnelService.localReady();
        boolean starting=TunnelService.localStarting;
        boolean running=TunnelService.running;
        boolean online=TunnelService.ready&&(adbConnected||local);
        int mode=TunnelService.ready&&local?ConnectionRing.READY:
            starting||busy||running&&!TunnelService.ready?ConnectionRing.STARTING:
            running||adbConnected?ConnectionRing.DEGRADED:ConnectionRing.OFF;
        ring.setState(mode);
        String title=mode==ConnectionRing.READY?"Подключено":mode==ConnectionRing.STARTING?"Подключение":
            online?"Режим ADB":TunnelService.ready?"Только MCP":adbConnected?"ADB подключён":running?"Ожидание":"Не подключено";
        String hint=mode==ConnectionRing.READY?"Связь через Binder":mode==ConnectionRing.STARTING?"Запуск компонентов":
            online?"Shell не активен":TunnelService.ready?"Нет локального доступа":adbConnected?"MCP остановлен":"Запустите ADB, MCP и Shell";
        setLabel(headline,title);setLabel(ringDetail,hint);
        headline.setTextColor(INK);
        boolean checking=sample==null;
        boolean ready=TunnelService.ready;
        String adb=checking?"Проверка":adbConnected?"В сети":"Нет связи";
        String mcp=ready?"В сети":running?"Запуск":"Выключен";
        String shell=local?"Активен":starting?"Запуск":"Неактивен";
        showStatus(adbState,adb,Boolean.TRUE.equals(sample),checking);
        showStatus(tunnelState,mcp,ready,running&&!ready);
        showStatus(shellState,shell,local,starting&&!local);
        sectionDetail(sections[0],"ADB · "+adb+"    Shell · "+shell);
        sectionDetail(sections[1],ready?"Туннель подключён":running?"Подключение к OpenAI":"Туннель отключён");
        sectionDetail(sections[2],TunnelService.backgroundHeld()?"Фоновая служба активна":"Фоновая служба выключена");
        sectionDetail(sections[3],TunnelService.shortActivity());
        String detail="";
        if(local&&Boolean.FALSE.equals(sample))detail="Shell работает через Binder без ADB";
        else if(starting)detail=TunnelService.localStatus;
        else if(running&&!local)detail="Shell: "+TunnelService.localStatus+". "+(adbConnected?"Транспорт ADB.":"Нет локального транспорта.");

        if(!localMessage.isEmpty()&&!starting&&!detail.contains(localMessage))detail+="\n"+localMessage;
        if(!PairingService.status.isEmpty()&&!running)detail+="\n"+PairingService.status;
        detail=detail.trim();
        setLabel(summary,detail);
        summary.setVisibility(detail.isEmpty()?View.GONE:View.VISIBLE);
        setLabel(primary,running?"Остановить всё":busy?"Подключение…":"Подключить всё");
        primary.setEnabled(running||!busy);
        primary.setTextColor(running?PRIMARY:ON_PRIMARY);
        if(primary.getTag()==null||!primary.getTag().equals(running)){
            primary.setTag(running);primary.setBackground(running
                ?new RippleDrawable(ColorStateList.valueOf(0x24b4c6ff),shape(0x001c293e,28,0xff718abb),shape(0xffffffff,28,0))
                :buttonBackground(PRIMARY));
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
        setLabel(localButton,local?"Локальный shell активен":starting?"Активация…":running?"Активировать локальный shell":"Запусти MCP или всё");
        setLabel(diagnostic,"ADB: "+(sample==null?"проверка":adbConnected?"подключён":"не подключён")+"\nLocal IPC: "+(local?"активен":TunnelService.localStatus)+"\nТранспорт: "+(local?"Binder":adbConnected?"ADB":"нет")+"\nMCP: "+TunnelService.status+TunnelService.transportDetails()+(localMessage.isEmpty()?"":"\n"+localMessage));
    }
    private static void showStatus(TextView view,String label,boolean connected,boolean waiting){
        setLabel(view,(connected?"✓ ":waiting?"◌ ":"○ ")+label);
        view.setTextColor(connected?GREEN:waiting?WAIT:MUTED);
    }
    private static void sectionDetail(TextView header,String detail){
        if(header==null)return;
        String label=(String)header.getTag();
        String display=label+"\n"+detail;
        if(TextUtils.equals(header.getText(),display))return;
        SpannableString copy=new SpannableString(display);
        copy.setSpan(new android.text.style.ForegroundColorSpan(MUTED),label.length()+1,copy.length(),0);
        copy.setSpan(new android.text.style.RelativeSizeSpan(.82f),label.length()+1,copy.length(),0);
        header.setText(copy);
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
        if(busy||PairingService.running||!notifications())return;
        saveSettings(false,true);
    }
    private void mcpOnlyAction(){
        if(TunnelService.running){stopSession(false);return;}
        if(busy||PairingService.running||!notifications())return;
        saveSettings(false,false);
    }
    private void stopSession(boolean all){
        localMessage="";
        try{startService(new Intent(this,TunnelService.class).setAction(TunnelService.STOP).putExtra("disconnect_adb",all));}catch(RuntimeException e){localMessage="Ошибка остановки сервиса";}
        update();
    }
    private void saveSettings(boolean notify,boolean all){
        if(busy)return;
        String id=value(tunnelId),secret=value(key);
        if(!id.matches("tunnel_([a-z0-9]{4}_)?[a-z0-9]{32}")){expand(config,"OpenAI и разрешения");toast("Вставь полный Tunnel ID");return;}
        if(secret.isEmpty()){expand(config,"OpenAI и разрешения");toast("Введи API Key");return;}
        boolean keep=remember.isChecked(),control=input.isChecked(),shell=fullAdb.isChecked();
        busy=true;update();
        io.execute(()->{
            try{
                LocalStore.putSecret("runtime_key",keep?secret:"");
                LocalStore.prefs().edit().putString("tunnel_id",id).remove("organization")
                    .putBoolean("remember",keep).putBoolean("input_enabled",control).putBoolean("full_adb",shell).apply();
                main.post(()->{
                    if(isDestroyed()||isFinishing())return;
                    busy=false;update();
                    if(!id.equals(value(tunnelId))||!secret.equals(value(key))||keep!=remember.isChecked()||
                       control!=input.isChecked()||shell!=fullAdb.isChecked()){toast("Параметры изменились. Сохрани ещё раз.");return;}
                    saved.setText(keep?"Настройки сохранены":"API Key не сохраняется");
                    if(notify)toast("Настройки сохранены");
                    else if(hasWindowFocus()&&!PairingService.running)startTunnel(all);
                });
            }catch(Exception e){main.post(()->{if(!isDestroyed()){busy=false;update();toast("Ошибка сохранения настроек");}});}
        });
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
    private void setupLink(String label,String url){
        addButton(config,label+"  ↗",HIGH,PRIMARY,()->openSetupPage(url));
        space(config,8);
    }
    private void openSetupPage(String url){
        // Resolve a generic web destination first so ChatGPT app links cannot intercept setup.
        try{
            PackageManager pm=getPackageManager();
            Intent probe=new Intent(Intent.ACTION_VIEW,android.net.Uri.parse("https://example.invalid/"))
                .addCategory(Intent.CATEGORY_BROWSABLE);
            android.content.pm.ResolveInfo preferred=pm.resolveActivity(probe,PackageManager.MATCH_DEFAULT_ONLY);
            java.util.ArrayList<Intent> choices=new java.util.ArrayList<>();
            java.util.HashSet<String> seen=new java.util.HashSet<>();
            for(android.content.pm.ResolveInfo browser:pm.queryIntentActivities(probe,PackageManager.MATCH_DEFAULT_ONLY)){
                if(browser.activityInfo==null||!browser.activityInfo.exported)continue;
                String pkg=browser.activityInfo.packageName;
                if(!seen.add(pkg))continue;
                Intent page=new Intent(probe).setPackage(pkg).setData(android.net.Uri.parse(url));
                if(preferred!=null&&preferred.activityInfo!=null&&pkg.equals(preferred.activityInfo.packageName)){
                    startActivity(page);return;
                }
                choices.add(page);
            }
            if(choices.size()==1){startActivity(choices.get(0));return;}
            if(!choices.isEmpty()){
                Intent chooser=Intent.createChooser(choices.remove(0),"Открыть в браузере");
                chooser.putExtra(Intent.EXTRA_INITIAL_INTENTS,choices.toArray(new Intent[0]));
                startActivity(chooser);return;
            }
        }catch(RuntimeException ignored){}
        new AlertDialog.Builder(this).setTitle("Не удалось открыть браузер").setMessage(url)
            .setPositiveButton("Скопировать ссылку",(dialog,which)->{
                getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Ссылка",url));
                toast("Ссылка скопирована");
            }).setNegativeButton("Закрыть",null).show();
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
        header.setCompoundDrawablesWithIntrinsicBounds(header.getCompoundDrawables()[0],null,new Chevron(this,true),null);
        header.setStateDescription("Развёрнуто");
    }
    private LinearLayout fold(LinearLayout parent,String label,boolean expanded){
        LinearLayout card=panel(parent,22,SURFACE,5);
        boolean first=label.startsWith("ADB"),last=label.equals("Диагностика");
        card.setBackground(parent==root?groupSurface(first,last,SURFACE):shape(SURFACE,20,LINE));
        LinearLayout body=vertical();body.setPadding(dp(9),dp(6),dp(9),dp(8));
        TextView header=action(label,SURFACE,INK,()->{
            boolean open=body.getVisibility()!=View.VISIBLE;
            body.setVisibility(open?View.VISIBLE:View.GONE);
            TextView h=(TextView)card.getChildAt(0);
            h.setCompoundDrawablesWithIntrinsicBounds(h.getCompoundDrawables()[0],null,new Chevron(this,open),null);
            h.setStateDescription(open?"Развёрнуто":"Свёрнуто");
        });
        header.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);header.setTextSize(15);header.setCompoundDrawablePadding(dp(8));
        int kind=label.startsWith("ADB")?0:label.startsWith("OpenAI")?1:label.startsWith("Работа")?2:3;
        if(parent==root){
            sections[kind]=header;header.setTag(label);
            header.setTextSize(16);header.setLineSpacing(dp(3),1);
            header.setPadding(dp(12),dp(12),dp(12),dp(12));
        }
        header.setCompoundDrawablePadding(dp(14));
        header.setCompoundDrawablesWithIntrinsicBounds(parent==root?new SectionIcon(this,kind):null,null,new Chevron(this,expanded),null);
        header.setMinHeight(dp(54));
        header.setStateDescription(expanded?"Развёрнуто":"Свёрнуто");
        card.addView(header,new LinearLayout.LayoutParams(-1,-2));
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
    private GradientDrawable groupSurface(boolean first,boolean last,int color){
        GradientDrawable d=shape(color,0,0);
        float a=dp(first?24:6),b=dp(last?24:6);
        d.setCornerRadii(new float[]{a,a,a,a,b,b,b,b});
        return d;
    }
    private TextView statusTile(String label,LinearLayout row){
        LinearLayout tile=vertical();tile.setGravity(Gravity.CENTER);tile.setPadding(dp(4),dp(12),dp(4),dp(12));
        boolean vertical=row.getOrientation()==LinearLayout.VERTICAL;
        boolean first=label.equals("ADB"),last=label.equals("Shell");
        GradientDrawable surface=groupSurface(first,last,FIELD);
        if(!vertical){
            float a=dp(first?18:6),b=dp(last?18:6);
            surface.setCornerRadii(new float[]{a,a,b,b,b,b,a,a});
        }
        tile.setBackground(surface);
        row.addView(tile,vertical?new LinearLayout.LayoutParams(-1,-2):new LinearLayout.LayoutParams(0,-2,1));
        tile.setMinimumHeight(dp(72));
        TextView title=text(label,14,INK,true);
        title.setGravity(Gravity.CENTER);
        tile.addView(title,new LinearLayout.LayoutParams(-1,-2));
        space(tile,5);
        TextView result=text("○ Нет связи",12,MUTED,false);result.setGravity(Gravity.CENTER);tile.addView(result,new LinearLayout.LayoutParams(-1,-2));return result;
    }
    private TextView action(String s,int bg,int fg,Runnable run){
        TextView v=text(s,15,fg,true);v.setGravity(Gravity.CENTER);v.setMinHeight(dp(48));v.setPadding(dp(12),dp(8),dp(12),dp(8));
        v.setBackground(buttonBackground(bg));
        v.setClickable(true);v.setFocusable(true);v.setOnClickListener(x->run.run());return v;
    }
    private RippleDrawable buttonBackground(int bg){
        return new RippleDrawable(ColorStateList.valueOf(0x24c7b7ff),shape(bg,24,0),shape(0xffffffff,24,0));
    }
    private void addButton(LinearLayout l,String s,int bg,int fg,Runnable r){l.addView(action(s,bg,fg,r),new LinearLayout.LayoutParams(-1,-2));}
    private void fieldLabel(LinearLayout l,String s){TextView t=text(s,13,MUTED,true);t.setPadding(0,0,0,dp(7));l.addView(t);}
    private EditText makeField(String hint,boolean secret){
        EditText e=new EditText(this);e.setMinHeight(dp(54));e.setSingleLine(true);e.setTextSize(15);e.setTextColor(INK);e.setHintTextColor(OFF);e.setHint(hint);
        e.setPadding(dp(14),dp(10),dp(14),dp(10));e.setBackground(shape(FIELD,14,LINE));
        e.setInputType(InputType.TYPE_CLASS_TEXT|(secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        if(secret){e.setSaveEnabled(false);e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);}
        e.setOnFocusChangeListener((v,hasFocus)->e.setBackground(shape(FIELD,14,hasFocus?PRIMARY:LINE)));
        return e;
    }
    private EditText field(LinearLayout l,String hint,boolean secret){EditText e=makeField(hint,secret);l.addView(e,new LinearLayout.LayoutParams(-1,-2));return e;}
    private Switch toggle(LinearLayout l,String s,boolean enabled){
        Switch v=new Switch(this);v.setText(s);v.setTextSize(14);v.setTextColor(INK);v.setMinHeight(dp(52));v.setSwitchPadding(dp(14));v.setChecked(enabled);
        int[][] states={{android.R.attr.state_checked},{}};
        v.setThumbTintList(new ColorStateList(states,new int[]{PRIMARY,MUTED}));
        v.setTrackTintList(new ColorStateList(states,new int[]{0xff526496,LINE}));
        l.addView(v,new LinearLayout.LayoutParams(-1,-2));return v;
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    @Override protected void onDestroy(){main.removeCallbacksAndMessages(null);super.onDestroy();}
}

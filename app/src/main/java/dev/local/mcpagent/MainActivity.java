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
    // Material 3-inspired dark tonal surfaces.
    private static final int BG=0xff101114, SURFACE=0xff191B20, HIGH=0xff24272E,
        FIELD=0xff15171B, INK=0xffE5E2EA, MUTED=0xffB9B8C4, PRIMARY=0xffBEC6FF,
        ON_PRIMARY=0xff202B68, SECONDARY=0xff303A64, LINE=0xff454650, GREEN=0xff92D8B0,
        ERROR=0xffFFB4AB, OFF=0xff8E919E;
    private static final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private LinearLayout root,advanced;
    private TextView adbState,tunnelState,headline,primary,adbButton,diagnostic,more,saved,localButton;
    private EditText tunnelId,key,port,pairPort,pin;
    private Switch remember,input,fullAdb,autoAdb;
    private boolean busy=false,adbConnected=false,advancedOpen=false;
    private String localMessage="";
    private final Runnable refresh=new Runnable(){public void run(){update();main.postDelayed(this,800);}};

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        Window w=getWindow();w.setStatusBarColor(BG);w.setNavigationBarColor(BG);
        w.getDecorView().setSystemUiVisibility(0);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        root=vertical();root.setBackgroundColor(BG);root.setPadding(dp(20),dp(12),dp(20),dp(28));
        root.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets i=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.ime());
            v.setPadding(dp(20),dp(12)+i.top,dp(28),dp(28)+i.bottom);
            return insets;
        });
        scroll.addView(root);setContentView(scroll);
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView mark=new ImageView(this);mark.setImageResource(R.drawable.ic_launcher_badge);
        mark.setScaleType(ImageView.ScaleType.FIT_CENTER);mark.setContentDescription("Android MCP");
        top.addView(mark,new LinearLayout.LayoutParams(dp(48),dp(48)));
        LinearLayout titles=vertical();LinearLayout.LayoutParams titleParams=new LinearLayout.LayoutParams(0,-2,1);titleParams.leftMargin=dp(14);
        titles.addView(text("Android MCP",25,INK,true));titles.addView(text("LOCAL DEVICE AGENT",10,MUTED,true));
        top.addView(titles,titleParams);TextView ver=text("0.3.2",11,MUTED,true);top.addView(ver);root.addView(top);
        space(root,22);

        LinearLayout hero=panel(root,24,HIGH,20);
        hero.addView(text("ПОДКЛЮЧЕНИЕ",11,MUTED,true));
        space(hero,8);headline=text("Не подключено",27,INK,true);hero.addView(headline);
        space(hero,4);hero.addView(text(Build.MANUFACTURER+" "+Build.MODEL+"  ·  Android "+Build.VERSION.RELEASE,13,MUTED,false));
        space(hero,18);
        LinearLayout statusRow=new LinearLayout(this);
        adbState=statusTile("ADB",statusRow);
        Space gap=new Space(this);statusRow.addView(gap,new LinearLayout.LayoutParams(dp(10),1));
        tunnelState=statusTile("MCP",statusRow);hero.addView(statusRow);
        space(hero,18);primary=action("Подключить MCP",PRIMARY,ON_PRIMARY,this::primaryAction);
        hero.addView(primary,new LinearLayout.LayoutParams(-1,dp(56)));

        space(root,22);section(root,"Устройство");
        LinearLayout adbCard=panel(root,22,SURFACE,16);
        autoAdb=toggle(adbCard,"Автоматический поиск порта ADB",LocalStore.prefs().getBoolean("adb_auto",true));
        autoAdb.setOnCheckedChangeListener((v,checked)->{
            LocalStore.prefs().edit().putBoolean("adb_auto",checked).apply();
            update();
        });
        space(adbCard,8);
        fieldLabel(adbCard,"Порт ADB (ручной резерв)");
        port=field(adbCard,"Например, 46199",false);
        port.setInputType(InputType.TYPE_CLASS_NUMBER);port.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        port.setTypeface(Typeface.MONOSPACE);port.setTextSize(18);
        int last=LocalStore.prefs().getInt("adb_port",0);
        if(last>0)port.setText(Integer.toString(last));
        // Save only a completed port on an explicit connect action.
        // Background reconnect must not read incomplete digits while editing.
        space(adbCard,10);
        adbButton=action("Подключить по порту",SECONDARY,PRIMARY,()->connectAdb(false));
        adbCard.addView(adbButton,new LinearLayout.LayoutParams(-1,dp(50)));
        space(adbCard,9);adbCard.addView(text("При включённом автопоиске порт определяется через mDNS. Если поиск недоступен, отключи автопоиск и введи порт вручную. Первичное сопряжение остаётся ручным.",12,MUTED,false));

        space(adbCard,10);
        localButton=action("Активировать локальный shell",SECONDARY,PRIMARY,this::activateLocal);
        adbCard.addView(localButton,new LinearLayout.LayoutParams(-1,dp(50)));
        space(adbCard,8);adbCard.addView(text("Эксперимент: после активации управление через Binder может работать без Wi-Fi. Только в активной MCP-сессии. STOP прекращает локальный доступ.",12,MUTED,false));
        space(root,22);section(root,"OpenAI");
        LinearLayout config=panel(root,22,SURFACE,16);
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

        space(root,22);section(root,"Работа в фоне");
        LinearLayout powerCard=panel(root,22,SURFACE,16);
        powerCard.addView(text("Активная MCP-сессия удерживает процессор, восстанавливает туннель и ADB по сохранённому порту. Повышает расход батареи. STOP прекращает работу. После принудительной остановки или перезагрузки запуск вручную.",13,MUTED,false));
        space(powerCard,10);addButton(powerCard,"Настройки энергосбережения",SECONDARY,PRIMARY,()->{
            try{startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));}
            catch(Exception e){startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,android.net.Uri.parse("package:"+getPackageName())));}
        });
        space(root,22);section(root,"Диагностика");
        LinearLayout diagCard=panel(root,22,SURFACE,16);
        diagnostic=text("Готово к подключению",13,INK,false);diagnostic.setTextIsSelectable(true);diagCard.addView(diagnostic);
        space(diagCard,10);addButton(diagCard,"Копировать статус",HIGH,INK,()->{
            ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("MCP status",diagnostic.getText()));toast("Скопировано");
        });

        space(root,22);
        LinearLayout extra=panel(root,20,SURFACE,12);
        more=action("Первичное сопряжение   +",SURFACE,INK,()->{
            advancedOpen=!advancedOpen;advanced.setVisibility(advancedOpen?View.VISIBLE:View.GONE);
            more.setText(advancedOpen?"Первичное сопряжение   −":"Первичное сопряжение   +");
        });
        extra.addView(more,new LinearLayout.LayoutParams(-1,dp(50)));
        advanced=vertical();advanced.setVisibility(View.GONE);extra.addView(advanced);
        space(advanced,6);advanced.addView(text("Только после установки или отзыва ADB-ключа. Введи порт и код из окна сопряжения.",13,MUTED,false));
        space(advanced,12);fieldLabel(advanced,"Порт сопряжения");pairPort=field(advanced,"Порт из настроек",false);pairPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        space(advanced,10);fieldLabel(advanced,"Код сопряжения");pin=field(advanced,"6 цифр",true);pin.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        space(advanced,10);addButton(advanced,"Сопрячь",SECONDARY,PRIMARY,this::manualPair);
        space(advanced,8);addButton(advanced,"Настройки разработчика",HIGH,INK,this::openDeveloper);
        space(root,20);TextView footer=text("ADB  /  SECURE MCP TUNNEL",10,OFF,true);footer.setGravity(Gravity.CENTER);root.addView(footer);
    }
    @Override protected void onStart(){super.onStart();main.removeCallbacks(refresh);main.post(refresh);}
    @Override protected void onStop(){main.removeCallbacks(refresh);super.onStop();}
    private void update(){
        if(!busy){try{adbConnected=LocalAdb.get().isConnected();}catch(Exception|LinkageError e){adbConnected=false;}}
        boolean local=TunnelService.localReady();
        boolean online=TunnelService.ready&&(adbConnected||local);
        headline.setText(online?"В сети":TunnelService.running?"Подключение…":adbConnected?"ADB готов":"Не подключено");
        headline.setTextColor(online?GREEN:INK);
        adbState.setText(adbConnected?"●  Подключён":busy?"●  Подключение":"○  Нет связи");adbState.setTextColor(adbConnected?GREEN:MUTED);
        tunnelState.setText(TunnelService.ready?"●  Онлайн":TunnelService.running?"●  Подключение":"○  Остановлен");
        tunnelState.setTextColor(TunnelService.ready?GREEN:MUTED);
        primary.setText(TunnelService.running?"Остановить MCP":busy?"Подключение…":"Подключить MCP");
        primary.setEnabled(!busy);adbButton.setEnabled(!busy);
        boolean automatic=autoAdb.isChecked();
        adbButton.setText(automatic?"Найти и подключить ADB":TunnelService.running?"Переподключить ADB":"Подключить по порту");
        if(!busy&&adbConnected&&automatic){
            int current=LocalStore.prefs().getInt("adb_port",0);
            if(current>0&&!port.hasFocus()&&!port.getText().toString().equals(Integer.toString(current)))port.setText(Integer.toString(current));
        }
        localButton.setEnabled(!busy&&TunnelService.running&&adbConnected&&!local);
        localButton.setText(local?"Локальный shell активен":"Активировать локальный shell");
        diagnostic.setText("ADB: "+(adbConnected?"подключён":"не подключён")+"\nLocal IPC: "+(local?"активен":"не активен")+"\nMCP: "+TunnelService.status+(localMessage.isEmpty()?"":"\n"+localMessage));
    }
    private void activateLocal(){
        if(busy||!TunnelService.running||!adbConnected)return;
        new AlertDialog.Builder(this).setTitle("Локальный shell")
            .setMessage("Активировать локальное управление с текущими разрешениями MCP? Оно может сохраниться после отключения Wi-Fi. STOP завершит сервис. После завершения процесса требуется новая активация.")
            .setNegativeButton("Отмена",null).setPositiveButton("Активировать",(dialog,which)->{
                busy=true;localMessage="Активация локального shell…";update();
                if(!TunnelService.activateLocal((ok,msg)->{
                    if(isDestroyed())return;busy=false;localMessage=msg;update();
                })){busy=false;localMessage="MCP не активен";update();}
            }).show();
    }
    private boolean notifications(){
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},5);toast("Разреши уведомления и повтори действие");return false;
        }
        if(!getSystemService(NotificationManager.class).areNotificationsEnabled()){toast("Включи уведомления приложения");return false;}
        return true;
    }
    private void primaryAction(){
        if(TunnelService.running){startService(new Intent(this,TunnelService.class).setAction(TunnelService.STOP));localMessage="";update();return;}
        if(!saveSettings(false)||!notifications())return;
        if(adbConnected)startTunnel();else connectAdb(true);
    }
    private boolean saveSettings(boolean notify){
        String id=value(tunnelId),secret=value(key);
        if(!id.matches("tunnel_([a-z0-9]{4}_)?[a-z0-9]{32}")){toast("Вставь полный Tunnel ID");return false;}
        if(secret.isEmpty()){toast("Введи API Key");return false;}
        try{
            LocalStore.putSecret("runtime_key",remember.isChecked()?secret:"");
            LocalStore.prefs().edit().putString("tunnel_id",id).remove("organization")
                .putBoolean("remember",remember.isChecked()).putBoolean("input_enabled",input.isChecked()).putBoolean("full_adb",fullAdb.isChecked()).apply();
            saved.setText(remember.isChecked()?"Настройки сохранены":"API Key не сохраняется");
            if(notify)toast("Настройки сохранены");return true;
        }catch(Exception e){toast("Ошибка сохранения настроек");return false;}
    }
    private void startTunnel(){
        if(TunnelService.running)return;
        Intent i=new Intent(this,TunnelService.class).setAction(TunnelService.START)
            .putExtra("id",value(tunnelId)).putExtra("key",value(key)).putExtra("input",input.isChecked()).putExtra("shell",fullAdb.isChecked());
        try{startForegroundService(i);localMessage="Запущено до ручной остановки";}catch(Exception e){localMessage="Ошибка запуска: "+e.getClass().getSimpleName();}update();
    }
    private void connectAdb(boolean thenStart){
        if(busy)return;
        final int p;try{p=autoAdb.isChecked()?0:parsePort(port);}catch(Exception e){toast("Введи порт ADB от 1 до 65535");return;}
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
            runOnUiThread(()->{if(isDestroyed())return;busy=false;adbConnected=success;localMessage=result;update();if(success&&thenStart)startTunnel();});
        });
    }
    private void manualPair(){
        if(busy||TunnelService.running)return;
        try{
            int p=parsePort(pairPort);String c=value(pin);if(!c.matches("[0-9]{6}"))throw new IllegalArgumentException();
            pin.setText("");busy=true;localMessage="Сопряжение…";update();
            io.execute(()->{String msg;try{
                boolean ok=LocalAdb.get().pairSelf(p,c);if(ok)LocalStore.prefs().edit().putBoolean("paired",true).apply();
                msg=ok?"Сопряжено. Введи порт подключения ADB.":"Сопряжение отклонено";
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
    private TextView statusTile(String label,LinearLayout row){
        LinearLayout tile=vertical();tile.setPadding(dp(12),dp(12),dp(8),dp(12));tile.setBackground(shape(SURFACE,16,0));
        row.addView(tile,new LinearLayout.LayoutParams(0,-2,1));tile.addView(text(label,12,MUTED,true));space(tile,5);
        TextView result=text("○  Нет связи",13,MUTED,true);tile.addView(result);return result;
    }
    private TextView action(String s,int bg,int fg,Runnable run){
        TextView v=text(s,15,fg,true);v.setGravity(Gravity.CENTER);v.setMinHeight(dp(48));v.setPadding(dp(12),dp(8),dp(12),dp(8));
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x337C83B0),shape(bg,18,0),shape(0xffffffff,18,0)));
        v.setClickable(true);v.setFocusable(true);v.setOnClickListener(x->run.run());return v;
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

package dev.local.mcpagent;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.*;
import android.provider.Settings;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.*;
import android.widget.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    private static final int BG=0xffF1F5F9, INK=0xff0F172A, MUTED=0xff64748B, BLUE=0xff2563EB,
            BORDER=0xffE2E8F0, GREEN=0xff15803D, WHITE=0xffffffff;
    private static final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private LinearLayout root,advanced,details;
    private TextView adbState,tunnelState,diagnostic,device,pairState,primary,more,saveState;
    private EditText tunnelId,key,org,port,pairPort,pin;
    private Switch remember,input;
    private volatile boolean busy=false;
    private boolean adbConnected=false,advancedOpen=false;
    private String localMessage="";
    private final Runnable refresh=new Runnable(){public void run(){
        update();main.postDelayed(this,800);
    }};
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        Window w=getWindow();w.setStatusBarColor(BG);w.setNavigationBarColor(BG);
        w.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setClipToPadding(false);
        root=vertical();root.setBackgroundColor(BG);root.setPadding(dp(20),dp(12),dp(20),dp(28));
        if(Build.VERSION.SDK_INT>=30)root.setOnApplyWindowInsetsListener((v,insets)->{
            android.graphics.Insets i=insets.getInsets(WindowInsets.Type.systemBars());
            v.setPadding(dp(20),dp(12)+i.top,dp(20),dp(28)+i.bottom);return insets;
        });
        scroll.addView(root);setContentView(scroll);
        TextView title=text("Android MCP",30,INK,true);root.addView(title);
        root.addView(text("Локальный ADB · OpenAI Secure Tunnel",13,MUTED,false));
        space(root,20);
        LinearLayout hero=vertical();hero.setPadding(dp(20),dp(18),dp(20),dp(20));
        hero.setBackground(shape(0xff101D36,24,0));
        root.addView(hero,new LinearLayout.LayoutParams(-1,-2));
        hero.addView(text("ПОДКЛЮЧЕНИЕ",11,0xffA5B4CC,true));
        space(hero,10);
        device=text(Build.MANUFACTURER+" "+Build.MODEL,23,WHITE,true);hero.addView(device);
        space(hero,16);
        LinearLayout statusRow=new LinearLayout(this);statusRow.setOrientation(LinearLayout.HORIZONTAL);
        adbState=statusTile("ADB","Не подключён",statusRow);
        Space gap=new Space(this);statusRow.addView(gap,new LinearLayout.LayoutParams(dp(10),1));
        tunnelState=statusTile("MCP","Остановлен",statusRow);hero.addView(statusRow);
        space(hero,18);
        primary=action("Подключить",BLUE,WHITE,()->primaryAction());
        hero.addView(primary,new LinearLayout.LayoutParams(-1,dp(54)));
        space(hero,10);pairState=text("Сначала настрой ADB и туннель.",12,0xffCBD5E1,false);hero.addView(pairState);
        space(root,18);
        LinearLayout adbCard=card(root,"Устройство","Беспроводная отладка");
        adbCard.addView(text("Сопряжение выполняется через уведомление. Обычно требуется только шестизначный код.",13,MUTED,false));
        space(adbCard,12);
        addButton(adbCard,"Сопряжение ADB",0xffE8F0FE,BLUE,this::pairViaNotification);
        space(adbCard,8);
        addButton(adbCard,"Найти ADB и подключить",0xffF1F5F9,INK,()->connectAdb(false));
        space(root,14);
        LinearLayout config=card(root,"OpenAI","Параметры туннеля");
        fieldLabel(config,"Tunnel ID");tunnelId=field(config,"tunnel_…",false);tunnelId.setText(LocalStore.get("tunnel_id",""));
        space(config,12);fieldLabel(config,"API Key");key=field(config,"sk-…",true);
        LinearLayout keyrow=new LinearLayout(this);keyrow.setGravity(Gravity.END);
        TextView reveal=text("Показать ключ",12,BLUE,true);reveal.setPadding(dp(6),dp(8),dp(6),dp(8));
        reveal.setOnClickListener(v->{
            boolean hidden=key.getTransformationMethod()!=null;
            key.setTransformationMethod(hidden?null:PasswordTransformationMethod.getInstance());
            key.setSelection(key.length());reveal.setText(hidden?"Скрыть ключ":"Показать ключ");
        });keyrow.addView(reveal);config.addView(keyrow);
        remember=new Switch(this);remember.setText("Запомнить API Key на телефоне");remember.setTextColor(INK);
        remember.setChecked(LocalStore.prefs().getBoolean("remember",true));config.addView(remember);
        input=new Switch(this);input.setText("Разрешить управление экраном");input.setTextColor(INK);
        input.setChecked(LocalStore.prefs().getBoolean("input_enabled",true));config.addView(input);
        space(config,8);saveState=text("",12,MUTED,false);config.addView(saveState);
        try{if(remember.isChecked())key.setText(LocalStore.getSecret("runtime_key"));}catch(Exception e){localMessage="Сохранённый ключ недоступен — введи новый.";}
        addButton(config,"Сохранить настройки",0xffE8F0FE,BLUE,()->saveSettings(true));
        space(root,14);
        LinearLayout diagnosticCard=card(root,"Диагностика","Состояние соединения");
        diagnostic=text("Готово к настройке",13,INK,false);diagnostic.setTextIsSelectable(true);diagnosticCard.addView(diagnostic);
        space(diagnosticCard,10);
        addButton(diagnosticCard,"Копировать диагностику",0xffF1F5F9,INK,()->{
            ((android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("MCP status",diagnostic.getText()));
            toast("Скопировано");
        });
        space(root,14);
        LinearLayout extra=card(root,"Дополнительно","Ручные параметры");
        more=action("Раскрыть настройки  +",0xffF1F5F9,INK,()->{
            advancedOpen=!advancedOpen;advanced.setVisibility(advancedOpen?View.VISIBLE:View.GONE);
            more.setText(advancedOpen?"Свернуть настройки  −":"Раскрыть настройки  +");
        });extra.addView(more,new LinearLayout.LayoutParams(-1,dp(46)));
        advanced=vertical();advanced.setVisibility(View.GONE);extra.addView(advanced);
        space(advanced,12);fieldLabel(advanced,"Organization ID (необязательно)");org=field(advanced,"org-…",false);org.setText(LocalStore.get("organization",""));
        space(advanced,12);fieldLabel(advanced,"Порт подключения ADB");port=field(advanced,"Автоматически",false);port.setInputType(InputType.TYPE_CLASS_NUMBER);
        int last=LocalStore.prefs().getInt("adb_port",0);if(last>0)port.setHint("Последний: "+last);
        space(advanced,8);addButton(advanced,"Подключить по порту",0xffE8F0FE,BLUE,this::manualConnect);
        space(advanced,14);fieldLabel(advanced,"Порт сопряжения");pairPort=field(advanced,"Порт из настроек Android",false);pairPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        fieldLabel(advanced,"Код сопряжения");pin=field(advanced,"6 цифр",true);pin.setInputType(InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        space(advanced,8);addButton(advanced,"Ручное сопряжение",0xffE8F0FE,BLUE,this::manualPair);
        space(advanced,8);addButton(advanced,"Настройки разработчика",0xffF1F5F9,INK,this::openDeveloper);
        space(root,12);TextView footer=text("Android MCP 0.2.0  •  ADB / MCP",11,MUTED,false);footer.setGravity(Gravity.CENTER);root.addView(footer);
        main.post(refresh);
        if(!TunnelService.running&&!PairingService.running&&LocalStore.prefs().getBoolean("paired",false))connectAdb(false);
    }
    private void update(){
        if(!busy&&!PairingService.running){
            try{adbConnected=LocalAdb.get().isConnected();}catch(Exception|LinkageError e){adbConnected=false;}
        }
        adbState.setText(adbConnected?"●  Подключён":busy?"●  Поиск":"○  Нет связи");
        adbState.setTextColor(adbConnected?0xff86EFAC:0xffCBD5E1);
        tunnelState.setText(TunnelService.ready?"●  Онлайн":TunnelService.running?"●  Подключение":"○  Остановлен");
        tunnelState.setTextColor(TunnelService.ready?0xff86EFAC:0xffCBD5E1);
        primary.setText(TunnelService.running?"Остановить":busy?"Подключение…":"Подключить");
        primary.setEnabled(!busy);
        pairState.setText(TunnelService.running?TunnelService.status:PairingService.running?PairingService.status:adbConnected?"ADB готов · нажми «Подключить»":"ADB требует подключения");
        diagnostic.setText("ADB: "+(adbConnected?"подключён":"не подключён")+"\nMCP: "+TunnelService.status+"\nСопряжение: "+PairingService.status+(localMessage.isEmpty()?"":"\n"+localMessage));
    }
    private boolean notifications(){
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},5);toast("Разреши уведомления и повтори действие");return false;
        }
        if(!getSystemService(NotificationManager.class).areNotificationsEnabled()){toast("Включи уведомления приложения");return false;}
        return true;
    }
    private void pairViaNotification(){
        if(busy||TunnelService.running||PairingService.running){toast("Заверши текущую операцию");return;}
        if(!notifications())return;
        PairingService.createChannel(this);
        try{startForegroundService(new Intent(this,PairingService.class).setAction(PairingService.START));openDeveloper();}
        catch(Exception e){localMessage="Не удалось начать сопряжение";update();}
    }
    private void openDeveloper(){try{startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));}catch(Exception e){toast("Открой параметры разработчика вручную");}}
    private void primaryAction(){
        if(TunnelService.running){
            stopService(new Intent(this,TunnelService.class));TunnelService.status="Остановлен";localMessage="";update();return;
        }
        if(PairingService.running){toast("Заверши сопряжение");return;}
        if(!saveSettings(false)||!notifications())return;
        if(adbConnected)startTunnel();else connectAdb(true);
    }
    private boolean saveSettings(boolean notify){
        String id=value(tunnelId),secret=value(key),organization=value(org);
        if(!id.matches("tunnel_([a-z0-9]{4}_)?[a-z0-9]{32}")){toast("Вставь полный Tunnel ID");return false;}
        if(secret.isEmpty()){toast("Введи API Key");return false;}
        if(!organization.isEmpty()&&!organization.matches("org[-_][A-Za-z0-9]{3,128}")){toast("Проверь Organization ID");return false;}
        try{
            LocalStore.putSecret("runtime_key",remember.isChecked()?secret:"");
            LocalStore.prefs().edit().putString("tunnel_id",id).putString("organization",organization)
                .putBoolean("remember",remember.isChecked()).putBoolean("input_enabled",input.isChecked()).apply();
            saveState.setText(remember.isChecked()?"Настройки сохранены на телефоне":"Ключ не сохраняется");
            if(notify)toast("Настройки сохранены");
            return true;
        }catch(Exception e){toast("Не удалось сохранить настройки");return false;}
    }
    private void startTunnel(){
        if(TunnelService.running||PairingService.running)return;
        Intent i=new Intent(this,TunnelService.class).setAction(TunnelService.START)
          .putExtra("id",value(tunnelId)).putExtra("key",value(key)).putExtra("organization",value(org)).putExtra("input",input.isChecked());
        try{startForegroundService(i);localMessage="Запущено до ручной остановки";}catch(Exception e){localMessage="Ошибка запуска: "+e.getClass().getSimpleName();}
        update();
    }
    private void connectAdb(boolean thenStart){
        if(busy||PairingService.running||TunnelService.running)return;
        busy=true;localMessage="Поиск локального ADB через mDNS…";update();
        io.execute(()->{
            boolean ok=false;String msg;
            try{ok=LocalAdb.get().autoConnectSelf(this);msg=ok?"ADB найден автоматически":"ADB не найден. Включи беспроводную отладку или выполни сопряжение.";}
            catch(Exception|LinkageError e){msg="ADB: "+e.getClass().getSimpleName()+". Проверь сопряжение.";}
            final boolean success=ok;final String result=msg;
            runOnUiThread(()->{if(isDestroyed())return;busy=false;adbConnected=success;localMessage=result;update();if(success&&thenStart)startTunnel();});
        });
    }
    private int parsePort(EditText f){int p=Integer.parseInt(value(f));if(p<1||p>65535)throw new IllegalArgumentException();return p;}
    private void manualConnect(){
        if(busy||PairingService.running||TunnelService.running)return;
        try{int p=parsePort(port);runAdb(()->LocalAdb.get().connectSelf(p),"ADB подключён","Подключение отклонено");}catch(Exception e){toast("Введи порт 1–65535");}
    }
    private void manualPair(){
        if(busy||PairingService.running||TunnelService.running)return;
        try{int p=parsePort(pairPort);String c=value(pin);if(!c.matches("[0-9]{6}"))throw new IllegalArgumentException();
            pin.setText("");runAdb(()->{boolean ok=LocalAdb.get().pairSelf(p,c);if(ok)LocalStore.prefs().edit().putBoolean("paired",true).apply();return ok;},"Сопряжено. Найди ADB.","Сопряжение отклонено");
        }catch(Exception e){toast("Проверь порт и 6 цифр");}
    }
    private interface Work{boolean run()throws Exception;}
    private void runAdb(Work work,String success,String failure){
        busy=true;localMessage="Выполняется…";update();
        io.execute(()->{String result;try{result=work.run()?success:failure;}catch(Exception|LinkageError e){result="ADB: "+e.getClass().getSimpleName();}
            final String msg=result;runOnUiThread(()->{if(isDestroyed())return;busy=false;localMessage=msg;update();});});
    }
    private String value(EditText e){return e.getText().toString().trim();}
    private int dp(int x){return Math.round(x*getResources().getDisplayMetrics().density);}
    private GradientDrawable shape(int color,int radius,int stroke){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(radius));if(stroke!=0)d.setStroke(dp(1),stroke);return d;}
    private LinearLayout vertical(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private TextView text(String s,int size,int color,boolean bold){TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(color);if(bold)v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));return v;}
    private void space(LinearLayout parent,int height){parent.addView(new Space(this),new LinearLayout.LayoutParams(1,dp(height)));}
    private LinearLayout card(LinearLayout parent,String heading,String subtitle){
        LinearLayout l=vertical();l.setBackground(shape(WHITE,20,BORDER));l.setPadding(dp(17),dp(16),dp(17),dp(17));
        parent.addView(l,new LinearLayout.LayoutParams(-1,-2));l.addView(text(heading,19,INK,true));l.addView(text(subtitle,12,MUTED,false));space(l,12);return l;
    }
    private TextView statusTile(String label,String value,LinearLayout row){
        LinearLayout tile=vertical();tile.setPadding(dp(12),dp(12),dp(8),dp(12));tile.setBackground(shape(0xff25334B,15,0));
        row.addView(tile,new LinearLayout.LayoutParams(0,-2,1));tile.addView(text(label,11,0xffA5B4CC,true));space(tile,5);
        TextView result=text(value,13,WHITE,true);tile.addView(result);return result;
    }
    private TextView action(String s,int bg,int fg,Runnable run){
        TextView v=text(s,15,fg,true);v.setGravity(Gravity.CENTER);v.setMinHeight(dp(44));v.setPadding(dp(12),dp(8),dp(12),dp(8));
        v.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22475569),shape(bg,13,0),shape(WHITE,13,0)));
        v.setClickable(true);v.setFocusable(true);v.setOnClickListener(x->run.run());return v;
    }
    private void addButton(LinearLayout l,String s,int bg,int fg,Runnable r){l.addView(action(s,bg,fg,r),new LinearLayout.LayoutParams(-1,dp(46)));}
    private void fieldLabel(LinearLayout l,String s){TextView t=text(s,12,INK,true);t.setPadding(0,dp(4),0,dp(5));l.addView(t);}
    private EditText field(LinearLayout l,String hint,boolean secret){
        EditText e=new EditText(this);e.setSingleLine(true);e.setTextSize(14);e.setTextColor(INK);e.setHintTextColor(MUTED);e.setHint(hint);
        e.setPadding(dp(12),dp(10),dp(12),dp(10));e.setBackground(shape(0xffF8FAFC,12,BORDER));
        e.setInputType(InputType.TYPE_CLASS_TEXT|(secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        if(secret){e.setSaveEnabled(false);e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);}
        l.addView(e,new LinearLayout.LayoutParams(-1,dp(49)));return e;
    }
    private void toast(String s){Toast.makeText(this,s,Toast.LENGTH_LONG).show();}
    @Override protected void onDestroy(){main.removeCallbacksAndMessages(null);super.onDestroy();}
}

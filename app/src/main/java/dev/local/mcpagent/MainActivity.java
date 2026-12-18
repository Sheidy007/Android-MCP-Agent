package dev.local.mcpagent;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.*;
import android.provider.Settings;
import android.text.InputType;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.*;
import android.widget.*;
import java.util.concurrent.*;

public final class MainActivity extends Activity {
    private static final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private LinearLayout root; private TextView status;
    private EditText pairPort,code,adbPort,id,key,organization; private CheckBox consent,enableInput;
    private volatile boolean busy=false; private String adbStatus="ADB: не проверен";
    private final Runnable refresh=new Runnable(){public void run(){
        status.setText(adbStatus+"\nСопряжение: "+PairingService.status+"\nMCP: "+TunnelService.status);main.postDelayed(this,1000);
    }};
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);
        root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(20),dp(18),dp(20),dp(24));root.setBackgroundColor(Color.rgb(244,246,250));scroll.addView(root);setContentView(scroll);
        label("Android ADB MCP",26);label("ADB → MCP → OpenAI Secure Tunnel",15);
        status=label("ADB: не проверен",16);status.setPadding(0,dp(12),0,dp(12));
        label("1. Сопряжение Wireless Debugging",19);
        label("Включи беспроводную отладку. Для сопряжения без переключения приложений используй уведомление. Ручной ввод ниже оставлен как запасной вариант.",14);
        button("Сопряжение через уведомление",this::pairViaNotification);
        button("Параметры разработчика",()->{try{startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));}catch(Exception e){toast("Открой параметры разработчика вручную");}});
        pairPort=field("Порт СОПРЯЖЕНИЯ (не порт ADB)",InputType.TYPE_CLASS_NUMBER,false);
        code=field("Код из 6 цифр",InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_VARIATION_PASSWORD,true);
        button("PAIR с 127.0.0.1",()->{
            if(TunnelService.running||PairingService.running){toast("Сначала заверши активную сессию или сопряжение");return;}
            try{int port=port(pairPort);String pin=value(code);if(!pin.matches("[0-9]{6}"))throw new IllegalArgumentException("Нужны 6 цифр");code.setText("");
                task(()->LocalAdb.get().pairSelf(port,pin)?"ADB: сопряжение успешно":"ADB: ошибка сопряжения");
            }catch(Exception e){toast(e.getMessage());}
        });
        label("2. Подключение к adbd",19);label("На основном экране беспроводной отладки указан другой порт IP-адреса. Введи только этот порт.",14);
        adbPort=field("Порт ADB TLS",InputType.TYPE_CLASS_NUMBER,false);
        button("CONNECT с 127.0.0.1",()->{
            if(TunnelService.running||PairingService.running){toast("Сначала заверши активную сессию или сопряжение");return;}
            try{int port=port(adbPort);task(()->LocalAdb.get().connectSelf(port)?"ADB: подключён / "+LocalAdb.get().shell("id"):"ADB: подключение не установлено");}catch(Exception e){toast(e.getMessage());}
        });
        button("Проверка ADB (getprop)",()->{
            if(TunnelService.running||PairingService.running){toast("Сначала заверши активную сессию или сопряжение");return;}
            task(()->"ADB: "+LocalAdb.get().shell("getprop ro.product.model"));
        });
        label("3. OpenAI Secure MCP Tunnel",19);
        id=field("tunnel_...",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,false);
        key=field("OpenAI tunnel runtime API key",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD,true);
        organization=field("Organization ID (необязательно, org-...)",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,false);
        label("При нескольких организациях укажи ID организации Platform, которой принадлежит туннель. Это не ID проекта и не ChatGPT workspace ID.",14);
        label("Ключ остаётся в памяти процесса. Используй выделенный ключ с правами только на туннель. Не отправляй ключ в чат.",14);
        label("Скриншоты доступны, когда поля API Key и кода сопряжения пусты. При необходимости очисти их перед отправкой скриншота.",14);
        consent=new CheckBox(this);consent.setText("Разрешаю удалённо получать экран, структуру интерфейса и список приложений в течение 30 минут.");root.addView(consent);
        enableInput=new CheckBox(this);enableInput.setText("Разрешаю ADB-нажатия, жесты, запуск приложений и ввод текста.");root.addView(enableInput);
        button("START MCP",this::start);
        button("STOP MCP",()->{
            stopService(new Intent(this,TunnelService.class));
            TunnelService.status="Остановлен";adbStatus="ADB: после остановки требуется CONNECT";
        });
        label("Во время сессии Android показывает уведомление STOP. Приложение не обходит блокировку устройства или защищённые окна, не предоставляет произвольную shell-команду. После перезапуска процесса требуется новое сопряжение.",14);
        TextWatcher secretWatcher=new TextWatcher(){
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after){
                if(after>0)getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
            }
            @Override public void onTextChanged(CharSequence s,int start,int before,int count){}
            @Override public void afterTextChanged(Editable e){updateScreenshotProtection();}
        };
        key.addTextChangedListener(secretWatcher);code.addTextChangedListener(secretWatcher);
        updateScreenshotProtection();
        main.post(refresh);
    }
    private void updateScreenshotProtection(){
        boolean hasSecret=key.length()>0||code.length()>0;
        if(hasSecret)getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
    private void pairViaNotification(){
        if(TunnelService.running||PairingService.running||busy){toast("Заверши активную операцию");return;}
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},5);
            toast("Разреши уведомления и снова нажми кнопку");return;
        }
        NotificationManager nm=getSystemService(NotificationManager.class);
        if(!nm.areNotificationsEnabled()){toast("Включи уведомления приложения");return;}
        PairingService.createChannel(this);
        if(nm.getNotificationChannel(PairingService.CHANNEL).getImportance()==NotificationManager.IMPORTANCE_NONE){
            toast("Включи канал уведомлений ADB pairing");return;
        }
        try{
            startForegroundService(new Intent(this,PairingService.class).setAction(PairingService.START));
            startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
        }catch(Exception e){toast("Открой параметры разработчика вручную");}
    }
    private void start(){
        if(TunnelService.running||PairingService.running||busy){toast("Уже выполняется операция");return;}
        if(!consent.isChecked()){toast("Подтверди разрешение на сессию");return;}
        String tunnel=value(id),secret=value(key),org=value(organization);
        if(!tunnel.matches("tunnel_([a-z0-9]{4}_)?[a-z0-9]{32}")){toast("Некорректный Tunnel ID: скопируй идентификатор целиком из Platform");return;}
        if(secret.isEmpty()){toast("Введи runtime API Key");return;}
        if(!org.isEmpty()&&!org.matches("org[-_][A-Za-z0-9]{3,128}")){toast("Некорректный Organization ID");return;}
        if(Build.VERSION.SDK_INT>=33&&checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED){requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},4);toast("Разреши уведомления, затем нажми START");return;}
        if(!getSystemService(NotificationManager.class).areNotificationsEnabled()){toast("Включи уведомления приложения для управления сессией");return;}
        Intent i=new Intent(this,TunnelService.class).setAction(TunnelService.START).putExtra("id",tunnel).putExtra("key",secret).putExtra("organization",org).putExtra("input",enableInput.isChecked());
        try{startForegroundService(i);key.setText("");consent.setChecked(false);enableInput.setChecked(false);}catch(Exception e){toast("Не удалось запустить сервис");}
    }
    private interface Task{String run()throws Exception;}
    private void task(Task t){
        if(busy){toast("ADB занят");return;}busy=true;adbStatus="ADB: выполнение";
        io.execute(()->{String result;try{result=t.run();}catch(Exception|LinkageError e){result="ADB: ошибка "+e.getClass().getSimpleName();}String message=result;runOnUiThread(()->{busy=false;adbStatus=message;status.setText(message+"\nMCP: "+TunnelService.status);});});
    }
    private int port(EditText e){int p;try{p=Integer.parseInt(value(e));}catch(Exception x){throw new IllegalArgumentException("Введи порт 1–65535");}if(p<1||p>65535)throw new IllegalArgumentException("Порт вне диапазона");return p;}
    private String value(EditText e){return e.getText().toString().trim();}
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView label(String s,int size){TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(Color.rgb(22,31,45));v.setPadding(0,dp(6),0,dp(6));root.addView(v);return v;}
    private EditText field(String hint,int type,boolean secret){EditText e=new EditText(this);e.setSingleLine(true);e.setInputType(type);e.setHint(hint);e.setTextSize(15);if(secret){e.setSaveEnabled(false);e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);}root.addView(e,new LinearLayout.LayoutParams(-1,-2));return e;}
    private void button(String text,Runnable action){Button b=new Button(this);b.setText(text);b.setAllCaps(false);b.setOnClickListener(v->action.run());root.addView(b,new LinearLayout.LayoutParams(-1,-2));}
    private void toast(String s){Toast.makeText(this,s==null?"Ошибка":s,Toast.LENGTH_LONG).show();}
    @Override protected void onDestroy(){main.removeCallbacksAndMessages(null);super.onDestroy();}
}

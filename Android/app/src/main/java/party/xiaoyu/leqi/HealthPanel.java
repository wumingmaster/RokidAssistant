package party.xiaoyu.leqi;

import android.app.*;
import android.content.Intent;
import android.os.*;
import android.widget.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.*;
import org.json.JSONObject;

final class HealthPanel {
  static final int REQUEST=741, SCAN=742, BLE=743;
  private static final String[] RADIO={"android.permission.BLUETOOTH_ADVERTISE","android.permission.BLUETOOTH_CONNECT"};
  private static final String RECEIVE="蓝牙接收 Apple Watch HRV";
  private final Button receive,forget;
  private final TextView automatic;
  private WatchReceiver receiver;
  private AlertDialog confirmation;
  static final String[] PERMISSIONS={"android.permission.health.READ_STEPS",
    "android.permission.health.READ_HEART_RATE","android.permission.health.READ_ACTIVE_CALORIES_BURNED",
    "android.permission.health.READ_EXERCISE","android.permission.health.READ_SLEEP",
    "android.permission.health.READ_HEART_RATE_VARIABILITY"};
  interface Host { boolean open(); boolean send(String command); }
  private final Activity a;
  private final Host host;
  private final TextView data, status;
  private final Handler handler=new Handler(Looper.getMainLooper());
  private final ExecutorService io=Executors.newSingleThreadExecutor();
  private Future<?> current;
  private int generation;
  private String pending;
  private final Button clear;
  private final Button send;

  HealthPanel(Activity a, AssistantTabs tabs, LinearLayout box, Host host) {
    this.a=a;
    this.host=host;
    tabs.heading(box,"运动健康");
    data=label(box,"可直接接收手表 HRV，或读取健康连接中的运动数据。");
    status=label(box,"手表直连小米，仅在手机保存最新一条 HRV。");
    automatic=label(box,"");
    receive=tabs.action(box,RECEIVE,this::toggleReceiver,true);
    forget=tabs.action(box,"解除手表配对",()->new AlertDialog.Builder(a)
      .setTitle("解除手表配对？").setMessage("停止同步并删除配对密钥。请同时在手表点忘记小米。")
      .setPositiveButton("解除",(d,w)->{WatchSync.disable(a,true);syncState();})
      .setNegativeButton("取消",null).show(),false);
    syncState();
    tabs.action(box,"授权健康连接",this::authorize,false);
    tabs.action(box,"刷新运动健康",()->refresh(false),false);
    send=tabs.action(box,"在眼镜上显示",()->refresh(true),true);
    tabs.action(box,"扫描 iPhone HRV",()->a.startActivityForResult(new Intent(a,HealthScan.class),SCAN),false);
    clear=tabs.action(box,"清除导入的 HRV",()->{
      stop();
      a.getSharedPreferences("watch-hrv",0).edit().clear().apply();
      clearImported();
      refresh(false);
    },false);
    clearImported();
    label(box,"心率取近 24 小时最新值，睡眠统计昨晚 18 点至今天中午。HRV 显示近 7 天最新样本。SDNN 和 RMSSD 为不同指标，均非压力评分。");
  }
  private boolean permitted(){
    if(Build.VERSION.SDK_INT>=31)for(String p:RADIO)if(a.checkSelfPermission(p)!=android.content.pm.PackageManager.PERMISSION_GRANTED)return false;
    return true;
  }
  void localReceipt(){
    if(!WatchSync.enabled(a))return;
    syncState();
    int g=generation;
    io.execute(()->{
      try{
        String raw=WatchStore.load(a);
        if(!valid(raw))return;
        String[] x=raw.split(":");
        String line="手表直连 · SDNN  "+ms(Integer.parseInt(x[3]))+"    "+when(Long.parseLong(x[2]));
        handler.post(()->{if(g==generation && WatchSync.enabled(a))data.setText(line);});
      }catch(Exception ignored){}
    });
  }
  void foreground(){
    WatchSync.attach(this,true);
    if(WatchSync.enabled(a)&&permitted()){WatchSync.enable(a);localReceipt();}
    syncState();
  }
  void syncState(){
    boolean paired=WatchSync.paired(a);
    automatic.setVisibility(paired ? android.view.View.VISIBLE : android.view.View.GONE);
    automatic.setText(WatchSync.summary(a));
    if(clear!=null)clearImported();
    forget.setVisibility(paired ? android.view.View.VISIBLE : android.view.View.GONE);
    if(receiver==null)receive.setText(!paired?RECEIVE:WatchSync.enabled(a)?"暂停手表自动同步":"开启手表自动同步");
  }
  private void toggleReceiver(){
    if(WatchSync.enabled(a)){WatchSync.disable(a,false);syncState();return;}
    if(receiver!=null){stopReceiver();status.setText("已停止接收");return;}
    if(!permitted()){a.requestPermissions(RADIO,BLE);return;}
    permissionResult();
  }
  void permissionResult(){
    if(!permitted()){status.setText("请允许附近设备权限后重试。");return;}
    stop();
    if(WatchSync.paired(a)){WatchSync.enable(a);syncState();return;}
    receive.setKeepScreenOn(true);
    receive.setText("停止蓝牙接收");
    status.setText("正在启动蓝牙接收…");
    receiver=new WatchReceiver(new WatchReceiver.Listener(){
      public void update(String text){status.setText(text);}
      public void ended(String text){stopReceiver();status.setText(text);}
      public void received(String code,String raw,byte[] pairing){
        status.setText("手表数据已收到，请核对后保存。");
        confirmation=new AlertDialog.Builder(a).setTitle("手表核对码  "+code)
          .setMessage("仅当数字与刚才手表上一致时确认。记住手表并在后台自动接收 HRV，仅在本机保存。可以随时暂停。")
          .setPositiveButton("配对并自动同步",(d,w)->{
            try{
              WatchStore.write(a,WatchSync.PAIR,android.util.Base64.encodeToString(pairing,android.util.Base64.NO_WRAP));
              WatchSync.enable(a);
              savePaired(raw);syncState();
            }catch(Exception e){stopReceiver();status.setText("保存配对失败，请重新配对。");}
          })
          .setNegativeButton("取消",(d,w)->stop()).setOnCancelListener(d->stop()).show();
        handler.postDelayed(()->{if(confirmation!=null)stop();},60000);
      }
    });
    receiver.start(a);
  }
  private void stopReceiver(){
    if(confirmation!=null){confirmation.dismiss();confirmation=null;}
    if(receiver!=null){receiver.close();receiver=null;}
    receive.setKeepScreenOn(false);
    syncState();
  }
  private void savePaired(String raw){
    stop();
    if(!valid(raw)){status.setText("样本已过期，请重新读取。");return;}
    int g=generation;
    status.setText("正在加密保存 HRV…");
    current=io.submit(()->{
      try{
        String old=WatchStore.load(a);
        String[] x=raw.split(":");
        if(valid(old) && old.split(":")[2].compareTo(x[2])>0){
          handler.post(()->{if(g==generation)status.setText("手表样本较早，已保留手机上的较新记录。");});
          return;
        }
        WatchStore.save(a,raw);
        JSONObject msg=new JSONObject().put("ts",Instant.now().getEpochSecond())
          .put("sdnnt",Long.parseLong(x[2])).put("sdnn",Integer.parseInt(x[3]));
        handler.post(()->{
          if(g!=generation)return;
          clearImported();
          data.setText("手表直连 · SDNN  "+ms(msg.optInt("sdnn"))+"    "+when(msg.optLong("sdnnt")));
          status.setText("配对成功 · HRV 已保存到本机");
        });
      }catch(Exception e){handler.post(()->{if(g==generation)status.setText("保存失败，请解锁后重试。");});}
    });
  }
  private void clearImported(){
    clear.setVisibility(a.getSharedPreferences("watch-hrv",0).contains("sealed") ? android.view.View.VISIBLE : android.view.View.GONE);
  }
  private TextView label(LinearLayout b,String s) {
    TextView v=new TextView(a);
    v.setTextSize(15); v.setTextColor(0xff254d40); v.setText(s);v.setPadding(8,9,8,10);
    b.addView(v);return v;
  }
  private void authorize(){
    if(Build.VERSION.SDK_INT<34){status.setText("系统健康连接需要 Android 14 或更高版本。");return;}
    a.requestPermissions(PERMISSIONS,REQUEST);
  }
  private static String when(long epoch){
    return DateTimeFormatter.ofPattern("MM/dd HH:mm").format(Instant.ofEpochSecond(epoch).atZone(ZoneId.systemDefault()));
  }
  static boolean valid(String raw){
    if(raw==null||!raw.matches("LEQI1:SDNN:[0-9]{10}:[0-9]{1,6}"))return false;
    String[] x=raw.split(":");
    return LeqiCore.hrv(Instant.now().getEpochSecond(),Long.parseLong(x[2]),Integer.parseInt(x[3]));
  }
  void imported(String raw){
    if(!valid(raw)){status.setText("请扫描 iPhone 乐奇助手中的近 7 天 HRV 码。");return;}
    String[] x=raw.split(":");
    new AlertDialog.Builder(a).setTitle("导入 Apple 健康 HRV")
      .setMessage(when(Long.parseLong(x[2]))+"  ·  SDNN "+ms(Integer.parseInt(x[3]))+"\n仅在这台手机加密保留一条，替换此前导入值。")
      .setPositiveButton("导入",(d,w)->{
        try { WatchStore.save(a,raw); clearImported(); refresh(false); }
        catch(Exception e){ status.setText("无法安全保存，请重试。"); }
      }).setNegativeButton("取消",null).show();
  }
  private static String ms(int value){return String.format(Locale.CHINA,"%.1f ms",value/100.0);}
  private static String item(JSONObject o,String k,String unit){
    return o.has(k)?o.optInt(k)+unit:"—";
  }
  private void render(JSONObject o,int grants,boolean publish){
    String s="今日  "+item(o,"steps"," 步")+"    活动 "+item(o,"kcal"," 千卡")+
      "\n运动  "+item(o,"exercise"," 分钟")+"    昨晚睡眠 "+item(o,"sleep"," 分钟")+
      "\n心率  "+item(o,"bpm"," 次/分")+(o.has("bt")?"    "+when(o.optLong("bt")):"")+
      "\n苹果 SDNN  "+(o.has("sdnn")?ms(o.optInt("sdnn"))+"    "+when(o.optLong("sdnnt")):"未导入")+
      "\n健康连接 RMSSD  "+(o.has("rmssd")?ms(o.optInt("rmssd"))+"    "+when(o.optLong("rmssdt")):"—");
    data.setText(s);
    String info="已授权 "+grants+"/6 项 · 横线表示暂无可读记录";
    if(o.optInt("failed")>0)info+=" · "+o.optInt("failed")+" 项读取失败";
    boolean any=false;
    for(String k:new String[]{"steps","exercise","kcal","sleep","bpm","sdnn","rmssd"})any|=o.has(k);
    if(!any){status.setText(grants==0?"请先授权健康连接或导入 iPhone HRV。":info+"。请在小米运动健康中同步后刷新。");return;}
    status.setText(info);
    if(publish)publish(o);
  }
  private void publish(JSONObject o){
    if(!host.open()){status.setText("请先在设备页连接眼镜，确认配套已升级至 0.72。");return;}
    pending=UUID.randomUUID().toString().replace("-","").substring(0,16);
    try {o.put("id",pending);o.remove("failed");}catch(Exception e){pending=null;return;}
    String cmd="LEQI_HEALTH1:"+o;
    int g=generation;
    status.setText("等待眼镜显示确认…");
    for(int delay:new int[]{800,2200,4500})handler.postDelayed(()->{
      if(g==generation && pending!=null)host.send(cmd);
    },delay);
    handler.postDelayed(()->{
      if(g==generation && pending!=null){pending=null;status.setText("未收到显示确认，请唤醒眼镜并检查配套版本。");}
    },7500);
  }
  void ack(String msg){
    if(pending!=null && msg.equals("LEQI_HEALTH_OK:"+pending)){
      pending=null;status.setText("眼镜已显示 · 轻点镜腿返回");
    }
  }
  void refresh(boolean publish){
    stop();
    int g=generation;
    status.setText("正在读取健康连接…");
    current=io.submit(()->{
      try {
        int count=0;
        for(String p:PERMISSIONS)if(a.checkSelfPermission(p)==android.content.pm.PackageManager.PERMISSION_GRANTED)count++;
        int grants=count;
        JSONObject o=(Build.VERSION.SDK_INT>=34 && count>0)?new HealthReader(a).read():new JSONObject().put("ts",Instant.now().getEpochSecond());
        String raw=WatchStore.load(a);
        if(valid(raw)){
          String[] x=raw.split(":");
          o.put("sdnn",Integer.parseInt(x[3])).put("sdnnt",Long.parseLong(x[2]));
        }
        handler.post(()->{if(g==generation)render(o,grants,publish);});
      } catch(Exception e) {handler.post(()->{if(g==generation)status.setText("读取失败，请检查授权并重试。");});}
    });
  }
  void stop(){
    stopReceiver();
    generation++;pending=null;
    if(current!=null)current.cancel(true);
    handler.removeCallbacksAndMessages(null);
    data.setText("刷新查看最新摘要。");status.setText("读取结果仅在前台显示。");
  }
  void close(){WatchSync.detach(this);stop();io.shutdownNow();}
}

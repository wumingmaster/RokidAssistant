package party.xiaoyu.leqi;

import android.app.*;
import android.content.*;
import android.os.*;
import android.util.Base64;
import android.util.Log;
import java.lang.ref.WeakReference;

import android.bluetooth.BluetoothAdapter;
import java.text.SimpleDateFormat;
import java.util.Locale;

/** Maintains a paired GATT endpoint without launching phone UI from the background. */
public final class WatchSync extends Service implements WatchReceiver.Listener {
    static final String PAIR="hrv-pair-v1";
    private static final String CHANNEL="watch-sync";
    private static final String TAG="WatchSync";
    private static WeakReference<HealthPanel> panel=new WeakReference<>(null);
    private static WatchSync current;
    private static volatile boolean visible;
    private final Handler main=new Handler(Looper.getMainLooper());
    private WatchReceiver receiver;

    private String state="正在连接手表…";
    private volatile boolean closing;
    private int failures;
    private final Runnable restart=this::startRadio;
    private final BroadcastReceiver bluetoothState=new BroadcastReceiver(){
        @Override public void onReceive(Context context,Intent intent){
            if(closing || !BluetoothAdapter.ACTION_STATE_CHANGED.equals(intent.getAction()))return;
            int state=intent.getIntExtra(BluetoothAdapter.EXTRA_STATE,-1);
            if(state!=BluetoothAdapter.STATE_ON && state!=BluetoothAdapter.STATE_OFF)return;
            main.removeCallbacks(restart);
            if(receiver!=null)receiver.close();
            receiver=null;
            failures=0;
            if(state==BluetoothAdapter.STATE_ON)main.postDelayed(restart,700);
            else update("蓝牙已关闭 · 开启后自动恢复");
        }
    };
    @Override public void onCreate(){
        super.onCreate();
        IntentFilter filter=new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(bluetoothState,filter,Context.RECEIVER_EXPORTED);
        else registerReceiver(bluetoothState,filter);
    }
    static boolean paired(Context c){return c.getSharedPreferences(PAIR,0).contains("sealed");}
    static boolean enabled(Context c){return paired(c)&&c.getSharedPreferences(PAIR,0).getBoolean("enabled",false);}
    static void attach(HealthPanel p,boolean foreground){
        visible=foreground;
        panel=new WeakReference<>(p);
    }
    static void detach(HealthPanel p){if(panel.get()==p){panel.clear();visible=false;}}
    static String summary(Context c){
        String state=current!=null?current.state:enabled(c)?"接收服务启动中":"自动同步已暂停";
        long at=c.getSharedPreferences(PAIR,0).getLong("last_ok",0);
        return at==0?state:state+"\n最近确认 "+new SimpleDateFormat("MM/dd HH:mm:ss",Locale.CHINA).format(new java.util.Date(at));
    }
    static void enable(Context c){
        if(!paired(c))return;
        c.getSharedPreferences(PAIR,0).edit().putBoolean("enabled",true).apply();
        try{c.startForegroundService(new Intent(c,WatchSync.class));}
        catch(RuntimeException e){disable(c,false);}
    }
    static void disable(Context c,boolean forget){
        SharedPreferences.Editor e=c.getSharedPreferences(PAIR,0).edit();
        if(forget)e.clear();else e.putBoolean("enabled",false);
        e.commit();
        if(current!=null)current.shutdown();
        c.stopService(new Intent(c,WatchSync.class));
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent i,int flags,int id){
        if(!enabled(this)){stopSelf();return START_NOT_STICKY;}
        if(receiver!=null&&!closing)return START_STICKY;
        closing=false;
        current=this;
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"手表同步",NotificationManager.IMPORTANCE_LOW));
        PendingIntent open=PendingIntent.getActivity(this,0,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE);
        Notification n=new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("乐奇助手 · 手表同步").setContentText("正在接收已配对手表的数据，可在日常页暂停")
            .setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(true).setContentIntent(open).build();
        startForeground(341,n);
        startRadio();
        return START_STICKY;
    }
    private void startRadio(){
        main.removeCallbacks(restart);
        if(closing || !enabled(this) || receiver!=null)return;
        try{
            byte[] saved=Base64.decode(WatchStore.read(this,PAIR),Base64.NO_WRAP);
            if(saved.length!=32)throw new IllegalStateException();
            receiver=new WatchReceiver(this,saved);
            receiver.start(this);
            update("自动同步已开启 · 等待手表");

        }catch(Exception e){ended("请解锁手机并检查权限");}
    }
    @Override public void ended(String reason){
        if(closing)return;
        if(receiver!=null)receiver.close();
        receiver=null;
        int delay=Math.min(60,2<<Math.min(failures++,5));
        update(reason+" · "+delay+" 秒后重试");
        main.removeCallbacks(restart);
        main.postDelayed(restart,delay*1000L);
    }
    @Override public void update(String text){
        if(text.startsWith("正在接收")){failures=0;Log.i(TAG,"BLE listening");}
        state=text;
        HealthPanel p=panel.get();
        if(visible&&p!=null)p.syncState();
    }
    @Override public void received(String ignored,String packet,byte[] unused){
        String raw=packet.substring(2);
        String cause=packet.substring(0,2);
        try{
            if(closing||!enabled(this))throw new IllegalStateException();
            String result=WatchStore.acceptLatest(this,raw);
            if(!getSharedPreferences(PAIR,0).edit().remove("pending")
                    .putLong("last_ok",System.currentTimeMillis()).commit())throw new IllegalStateException();
            Log.i(TAG,"authenticated trigger="+cause+" phoneBackground="+!visible+" result="+result);
            main.post(()->{
                if(closing)return;
                update("updated".equals(result)?"同步成功 · 已保存在小米":
                    "older".equals(result)?"已保留手机较新的记录":"同步成功 · 已是最新");
                HealthPanel p=panel.get();
                if(visible && p!=null)p.localReceipt();
            });
        }catch(Exception e){throw new IllegalStateException();}
    }
    private void shutdown(){
        closing=true;
        if(current==this)current=null;
        if(receiver!=null)receiver.close();
        receiver=null;
        main.removeCallbacksAndMessages(null);
        stopForeground(STOP_FOREGROUND_REMOVE);
    }
    @Override public void onDestroy(){unregisterReceiver(bluetoothState);shutdown();super.onDestroy();}
}

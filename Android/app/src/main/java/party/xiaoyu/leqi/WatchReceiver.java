package party.xiaoyu.leqi;

import android.bluetooth.*;
import android.bluetooth.le.*;
import android.content.Context;
import android.os.*;
import java.util.*;

final class WatchReceiver extends BluetoothGattServerCallback {
    private static final UUID SERVICE=UUID.fromString("8a39cd61-15ab-4ded-af55-83e75e32bc01");
    private static final UUID READ=UUID.fromString("8a39cd61-15ab-4ded-af55-83e75e32bc02");
    private static final UUID WRITE=UUID.fromString("8a39cd61-15ab-4ded-af55-83e75e32bc03");
    interface Listener {
        void update(String text);
        void received(String code,String raw,byte[] pairing);
        void ended(String text);
    }
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Listener listener;
    private BluetoothGattServer server;
    private BluetoothLeAdvertiser radio;
    private HrvSession session;
    private final byte[] saved;
    private final Runnable idle=()->resetPeer();
    private synchronized void resetPeer(){
        ui.removeCallbacks(idle);
        session=null;peer=null;
    }
    private BluetoothDevice peer;
    private boolean finished,closed;
    private final Map<BluetoothDevice,Integer> mtu=new HashMap<>();
    private final AdvertiseCallback advert=new AdvertiseCallback(){
        @Override public void onStartSuccess(AdvertiseSettings s){
            ui.post(()->{if(!closed && peer==null)listener.update(saved!=null?"正在接收 · 已配对":"等待手表 · 请打开「乐奇 HRV」点连接小米（3 分钟内）");});
        }
        @Override public void onStartFailure(int reason){fail("无法广播，请检查蓝牙并重试（"+reason+"）");}
    };

    WatchReceiver(Listener listener){this(listener,null);}
    WatchReceiver(Listener listener,byte[] saved){this.listener=listener;this.saved=saved;}
    synchronized void start(Context context){
        try{
            BluetoothManager m=context.getSystemService(BluetoothManager.class);
            if(m==null || m.getAdapter()==null || (radio=m.getAdapter().getBluetoothLeAdvertiser())==null){
                fail("请开启小米蓝牙并确认支持 BLE 广播");return;
            }

            server=m.openGattServer(context,this);
            BluetoothGattService service=new BluetoothGattService(SERVICE,BluetoothGattService.SERVICE_TYPE_PRIMARY);
            service.addCharacteristic(new BluetoothGattCharacteristic(READ,BluetoothGattCharacteristic.PROPERTY_READ,BluetoothGattCharacteristic.PERMISSION_READ));
            service.addCharacteristic(new BluetoothGattCharacteristic(WRITE,BluetoothGattCharacteristic.PROPERTY_WRITE,BluetoothGattCharacteristic.PERMISSION_WRITE));
            if(server==null || !server.addService(service)){fail("无法启动蓝牙服务");return;}
            if(saved==null)ui.postDelayed(()->fail("接收已超时，请重试"),180000);
        }catch(SecurityException denied){fail("附近设备权限已关闭");}catch(Exception ex){fail("蓝牙启动失败，请检查附近设备权限");}
    }
    @Override public synchronized void onServiceAdded(int status,BluetoothGattService service){
        if(closed)return;
        if(status!=0){fail("蓝牙服务注册失败");return;}
        try{
            radio.startAdvertising(new AdvertiseSettings.Builder().setConnectable(true)
                .setAdvertiseMode(saved==null?AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY:AdvertiseSettings.ADVERTISE_MODE_BALANCED).build(),
                new AdvertiseData.Builder().addServiceUuid(new ParcelUuid(SERVICE)).build(),advert);
        }catch(SecurityException denied){fail("附近设备权限已关闭");}catch(Exception e){fail("无法启动蓝牙广播");}
    }
    @Override public synchronized void onMtuChanged(BluetoothDevice d,int size){if(!closed)mtu.put(d,Math.max(23,size));}
    @Override public synchronized void onConnectionStateChange(BluetoothDevice d,int status,int state){
        if(state==BluetoothProfile.STATE_DISCONNECTED){
            mtu.remove(d);
            if(saved!=null && d.equals(peer)){resetPeer();return;}
            if(d.equals(peer) && !finished && !closed){
                resetPeer();
                android.util.Log.i("WatchSync","pair disconnected before sample");
                ui.post(()->{if(!closed && peer==null)listener.update("连接中断，仍在等待手表 · 请在表上重新连接");});
            }
        }
    }
    @Override public synchronized void onCharacteristicReadRequest(BluetoothDevice d,int id,int offset,BluetoothGattCharacteristic c){
        if(closed)return;
        if(!finished && offset==0 && READ.equals(c.getUuid()) && (peer==null || d.equals(peer))){
            if(saved==null){
                try{session=new HrvSession();}catch(Exception e){reply(d,id,257,0,null);return;}
            }else{
                try{session=new HrvSession(saved);}catch(Exception e){reply(d,id,257,0,null);return;}
                android.util.Log.i("WatchSync","challenge ready");
                ui.removeCallbacks(idle);ui.postDelayed(idle,15000);
            }
        }
        if(session==null){reply(d,id,257,0,null);return;}
        byte[] bytes=session.publicBytes();
        if(finished || !READ.equals(c.getUuid()) || offset<0 || offset>bytes.length || (peer!=null&&!peer.equals(d))){
            reply(d,id,257,0,null);return;
        }
        peer=d;
        int end=Math.min(bytes.length,offset+mtu.getOrDefault(d,23)-1);
        reply(d,id,0,offset,Arrays.copyOfRange(bytes,offset,end));
    }
    @Override public synchronized void onCharacteristicWriteRequest(BluetoothDevice d,int id,BluetoothGattCharacteristic c,
        boolean prepared,boolean response,int offset,byte[] bytes){
        if(closed)return;
        if(finished || !WRITE.equals(c.getUuid()) || !d.equals(peer) || prepared || !response || offset!=0){
            if(response)reply(d,id,257,0,null);return;
        }
        try{
            if(saved==null && bytes!=null && bytes.length>1 && (bytes[0]&127)==2 && bytes[1]==0)
                android.util.Log.i("WatchSync","pair encrypted transfer started");
            session.accept(bytes);
            String code=session.code, raw=session.sample;
            if(raw!=null && saved!=null){
                if(raw.length()<3 || "MHRTFA".indexOf(raw.charAt(0))<0 ||
                   "bf".indexOf(raw.charAt(1))<0 || !HealthPanel.valid(raw.substring(2)))
                    throw new IllegalArgumentException();
                // Acknowledge only after durable acceptance.
                listener.received(null,raw,null);
                reply(d,id,0,0,null);
                resetPeer();
                return;
            }
            if(raw!=null && !HealthPanel.valid(raw))throw new IllegalArgumentException();
            if(!reply(d,id,0,0,null))return;
            if(raw!=null){
                android.util.Log.i("WatchSync","pair waiting for user confirmation");
                finished=true;
                ui.removeCallbacksAndMessages(null);
                ui.post(()->{if(!closed)listener.received(code,raw,session.pairing);});
                ui.postDelayed(this::close,1500);
            }else if(code!=null && (bytes[0]&127)==1){
                android.util.Log.i("WatchSync","pair digits ready");
                ui.post(()->{if(!closed)listener.update("核对码  "+code+"  · 与手表相同请点表上「一致，配对」");});
            }
        }catch(Exception e){
            reply(d,id,257,0,null);if(saved!=null){android.util.Log.w("WatchSync","transfer not accepted");resetPeer();return;}fail("手表数据校验失败，请重试。");
        }
    }
    private boolean reply(BluetoothDevice d,int id,int status,int offset,byte[] bytes){
        try{if(server.sendResponse(d,id,status,offset,bytes))return true;}catch(SecurityException denied){fail("附近设备权限已关闭");return false;}catch(Exception ignored){}
        fail("蓝牙应答失败，请重试");return false;
    }
    private void fail(String msg){
        ui.post(()->{if(!closed && !finished){close();listener.ended(msg);}});
    }
    synchronized void close(){
        if(closed)return;
        closed=true;
        ui.removeCallbacksAndMessages(null);
        try{if(radio!=null)radio.stopAdvertising(advert);}catch(SecurityException revoked){/* Permission revoked during teardown. */}catch(Exception ignored){}
        try{if(server!=null)server.close();}catch(SecurityException revoked){/* Permission revoked during teardown. */}catch(Exception ignored){}
        session=null;
        peer=null;
        mtu.clear();
    }
}

package party.xiaoyu.glasses.wakeprobe;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Bitmap;
import android.hardware.HardwareBuffer;
import android.os.*;
import android.util.Base64;
import android.view.Display;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;
import party.xiaoyu.leqi.media.AlbumWire;

/** Paired phone pulls one display frame at a time. No camera or local media files. */
final class DisplayStream {
    static final String COMMAND = "LEQI_DISPLAY_V1:";
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final LinkedHashSet<String> used = new LinkedHashSet<>();
    private static volatile Socket active;

    static void receive(String cmd) {
        main.post(() -> {
            String[] f = cmd.split(":", -1);
            if (f.length != 6 || !f[1].matches("[a-f0-9]{32}") || !NativePhotoParallelTransfer.privateAddress(f[2])
                    || !f[3].matches("[0-9]{1,5}") || !f[4].matches("[A-Za-z0-9_-]{43}")
                    || !f[5].matches("[0-9]{13}")) return;
            int port = Integer.parseInt(f[3]);
            if (port == 0 || port > 65535 || Math.abs(System.currentTimeMillis()-Long.parseLong(f[5])) > 15000
                    || !used.add(f[1])) return;
            if (used.size()>64) used.remove(used.iterator().next());
            GlassesScreenshotService service = GlassesScreenshotService.instance();
            if (service == null || Build.VERSION.SDK_INT < 30) { error(f[1], "permission"); return; }
            if (active != null) { error(f[1], "busy"); return; }
            Socket socket = new Socket();
            active = socket;
            new Thread(() -> run(service, socket, f, port), "leqi-hud").start();
        });
    }
    static void release() {
        Socket s = active;
        if (s != null) try { s.close(); } catch (IOException ignored) {}
    }
    private static void error(String id,String reason) {
        MainActivity.sendProcessReply("LEQI_DISPLAY_ERROR:" + id + ":" + reason);
    }
    private static void run(GlassesScreenshotService service, Socket socket, String[] f, int port) {
        PowerManager.WakeLock wake = null;
        byte[] key = Base64.decode(f[4], Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);
        Runnable deadline = () -> {try {socket.close();} catch(IOException ignored){}};
        main.postDelayed(deadline, 135000);
        int frames = 0;
        try (Socket s = socket) {
            s.connect(new InetSocketAddress(f[2],port),4000);
            s.setSoTimeout(4000);
            s.setTcpNoDelay(true);
            AlbumWire wire = new AlbumWire(s,key,f[1],true);
            if (!f[1].equals(wire.message().optString("session"))) return;
            wake = service.getSystemService(PowerManager.class).newWakeLock(
                    PowerManager.SCREEN_DIM_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "Leqi:DisplayRecording");
            wake.acquire(130000);
            long next = SystemClock.elapsedRealtime()+300;
            while (wire.receive()[0]==1 && !s.isClosed()) {
                long delay = next-SystemClock.elapsedRealtime();
                if (delay>0) Thread.sleep(delay);
                if (s.isClosed() || service!=GlassesScreenshotService.instance()) break;
                long now = SystemClock.elapsedRealtime();
                next = now + 365;
                byte[] data = grab(service);
                if(data==null) { wire.message(new JSONObject().put("retry",true)); continue; }
                wire.message(new JSONObject().put("n",data.length).put("time",now));
                for(int pos=0;pos<data.length;pos+=AlbumWire.CHUNK) {
                    int n=Math.min(AlbumWire.CHUNK,data.length-pos);
                    wire.send(pos==0?data:Arrays.copyOfRange(data,pos,pos+n),n);
                }
                frames++;
            }
        } catch(Exception e) {
            if(frames==0) error(f[1], e instanceof ExecutionException ? "display":"network");
            android.util.Log.i("LeqiDisplay","stream closed: "+e.getClass().getSimpleName());
        } finally {
            main.removeCallbacks(deadline);
            if(wake!=null && wake.isHeld()) wake.release();
            Arrays.fill(key,(byte)0);
            active=null;
            android.util.Log.i("LeqiDisplay","frames="+frames);
        }
    }

    private static byte[] grab(GlassesScreenshotService service) throws Exception {
        CompletableFuture<byte[]> result = new CompletableFuture<>();
        service.takeScreenshot(Display.DEFAULT_DISPLAY, Runnable::run, new AccessibilityService.TakeScreenshotCallback(){
            public void onSuccess(AccessibilityService.ScreenshotResult r) {
                try(HardwareBuffer b=r.getHardwareBuffer()) {
                    Bitmap hw=Bitmap.wrapHardwareBuffer(b,r.getColorSpace());
                    if(hw==null) throw new IOException();
                    Bitmap copy;
                    try {copy=hw.copy(Bitmap.Config.ARGB_8888,false);} finally {hw.recycle();}
                    if(copy==null) throw new IOException();
                    try {
                        ByteArrayOutputStream out=new ByteArrayOutputStream();
                        if(!copy.compress(Bitmap.CompressFormat.PNG,100,out)) throw new IOException();
                        result.complete(out.toByteArray());
                    } finally {copy.recycle();}
                } catch(Exception e){result.completeExceptionally(e);}
            }
            public void onFailure(int code) {
                if(code==AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) result.complete(null);
                else result.completeExceptionally(new IOException("display "+code));
            }
        });
        return result.get(2400,TimeUnit.MILLISECONDS);
    }
}

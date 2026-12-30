package party.xiaoyu.leqi;

import android.content.Context;
import android.os.SystemClock;
import android.util.Base64;
import com.rokid.cxr.link.CXRLink;
import com.rokid.cxr.link.callbacks.IAudioStreamCbk;
import java.io.*;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;
import org.json.JSONObject;
import party.xiaoyu.leqi.media.AlbumWire;

/** Foreground session. No microphone until the authenticated display stream supplies a frame. */
final class DisplayRecording implements IAudioStreamCbk {
  interface Host {
    boolean send(String command);
    void status(String text, boolean finished);
  }
  private static final int MAX_BYTES = 120 * 2 * DisplayMovie.RATE;
  private static final String NETWORK = "请让眼镜和手机连接同一 Wi-Fi 或手机直连网络";
  private final String id = UUID.randomUUID().toString().replace("-","");
  private final ByteArrayOutputStream pcm = new ByteArrayOutputStream();
  private final ArrayList<Long> times = new ArrayList<>();
  private final Context context;
  private final CXRLink link;
  private final Host host;
  private final String ip;
  private volatile boolean stopped, listening;
  private volatile long firstAudio, lastAudio;
  private volatile ServerSocket server;
  private volatile Socket peer;
  private volatile String error;
  private int peak, overallPeak;
  private synchronized String level() {
    int value=peak;
    peak=0;
    if (value < 100) return "很轻";
    return Math.round(20*Math.log10(value/32768.0))+" dBFS";
  }

  DisplayRecording(Context context, CXRLink link, String ip, Host host) {
    this.context = context.getApplicationContext();
    this.link = link;
    this.ip = ip;
    this.host = host;
  }

  void start() { new Thread(this::run,"leqi-screen").start(); }

  void stop() {
    stopped = true;
    close(server);
    close(peer);
  }

  private static void close(Closeable c) {
    try { if (c != null) c.close(); } catch (IOException ignored) {}
  }

  void failure(String msg) {
    if (stopped || !msg.startsWith("LEQI_DISPLAY_ERROR:"+id+":")) return;
    error = msg.endsWith(":permission") ? "请先开启「乐奇助手截图」权限"
        : msg.endsWith(":busy") ? "眼镜正在录屏，请稍后重试"
        : msg.endsWith(":display") ? "未能读取眼镜屏幕" : NETWORK;
    stop();
  }

  @Override public synchronized void onAudioReceived(byte[] data,int offset,int length) {
    if (!listening || stopped || data==null || length<=0 || offset<0 || offset>data.length-length) return;
    lastAudio = SystemClock.elapsedRealtime();
    if (pcm.size()==0) firstAudio = lastAudio - length*500L/DisplayMovie.RATE;
    peak=Math.max(peak,DisplayAudio.peak(data,offset,length));
    overallPeak=Math.max(overallPeak,peak);
    pcm.write(data,offset,Math.min(length,MAX_BYTES-pcm.size()));
    if (pcm.size()>=MAX_BYTES) stop();
  }
  @Override public void onAudioError(int code,String message) {
    if (listening && !stopped) { error = "眼镜麦克风连接失败（"+code+"）"; stop(); }
  }
  @Override public void onAudioStreamStateChanged(boolean started) {
    if (!started && listening && !stopped && firstAudio!=0) {
      error = "眼镜麦克风已断开";
      stop();
    }
  }

  private void capture(TimelapseVideoEncoder encoder) throws Exception {
    byte[] key = new byte[32];
    new SecureRandom().nextBytes(key);
    try {
      server = new ServerSocket(0,2,InetAddress.getByName(ip));
      server.setSoTimeout(8000);
      String secret = Base64.encodeToString(key,Base64.URL_SAFE|Base64.NO_WRAP|Base64.NO_PADDING);
      if (stopped) return;
      if (!host.send("LEQI_DISPLAY_V1:"+id+":"+ip+":"+server.getLocalPort()+":"+secret+":"+System.currentTimeMillis())) {
        error="录屏请求未发出，请重新连接眼镜";
        return;
      }
      peer=server.accept();
      close(server);
      if (stopped) return;
      peer.setSoTimeout(4000);
      peer.setTcpNoDelay(true);
      AlbumWire wire = new AlbumWire(peer,key,id,false);
      wire.message(new JSONObject().put("session",id));
      long deadline = SystemClock.elapsedRealtime()+6000, base=0, lastSecond=-1;
      boolean waitingForLight = false;
      while (!stopped) {
        if (SystemClock.elapsedRealtime()>deadline) {
          if (times.isEmpty()) error=waitingForLight
              ? "镜片画面全黑，未开始录屏。请点亮眼镜后重试" : "眼镜没有返回画面";
          break;
        }
        wire.send(new byte[]{1},1);
        JSONObject info = wire.message();
        if (info.optBoolean("retry")) continue;
        int n=info.getInt("n");
        long time=info.getLong("time");
        if(n<24 || n>2097152) throw new IOException();
        byte[] png=new byte[n];
        for (int offset=0;offset<n;) {
          byte[] chunk=wire.receive();
          if (!LeqiCore.block(n,offset,chunk.length)) throw new IOException();
          System.arraycopy(chunk,0,png,offset,chunk.length);
          offset+=chunk.length;
        }
        if (stopped) break;
        if (png[0]!=(byte)137 || png[1]!=80 || png[2]!=78 || png[3]!=71) throw new IOException();
        long now=SystemClock.elapsedRealtime();
        if (times.isEmpty()) {
          // Never open the microphone or start the movie clock on a sleeping display.
          // Keep the original deadline, even when the stream keeps returning black frames.
          if (!DisplayFrame.visible(png)) {
            if (!waitingForLight) host.status("等待镜片画面，请点亮眼镜。尚未开始录屏或收音",false);
            waitingForLight = true;
            continue;
          }
          if (stopped) break;
          base=now-time;
          encoder.append(png);
          times.add(0L);
          if (stopped) break;
          host.status("已收到镜片画面，正在连接眼镜麦克风…",false);
          deadline=now+120000;
          link.setCXRAudioCbk(this);
          listening=true;
          if (!link.startAudioStream(1)) { error="请重新授权眼镜麦克风"; break; }
        } else if (firstAudio!=0 && now-lastAudio<3000) {
          long ms=time+base-firstAudio;
          if (ms*1000L <= times.get(times.size()-1)) continue;
          encoder.append(png);
          times.add(ms*1000L);
          if (lastSecond != ms/1000) {
            lastSecond=ms/1000;
            host.status("录屏中  "+lastSecond+" / 120 秒  ·  麦克风 "+level(),false);
          }
        } else if (now > deadline-115000) {
          error="未收到眼镜声音，请检查麦克风授权或占用情况";
          break;
        }
      }
    } catch (SocketException e) {
      if (!stopped) error = times.isEmpty() ? NETWORK : "眼镜已断开";
    } finally {
      stop();
      Arrays.fill(key,(byte)0);
      if (listening) {
        listening=false;
        try {link.stopAudioStream();} catch(Exception ignored) {}
        try {link.setCXRAudioCbk(null);} catch(Exception ignored) {}
      }
    }
  }

  private void run() {
    File silent=null, result=null;
    String message="录屏保存失败，请检查手机存储空间";
    try {
      silent=File.createTempFile("leqi-display-", ".mp4",context.getCacheDir());
      byte[] sound;
      try (TimelapseVideoEncoder encoder=new TimelapseVideoEncoder(silent,false)) {
        try {capture(encoder);}
        catch(Exception e) {
          if (error==null) {
            error=e instanceof IOException ? NETWORK : "眼镜画面接收或编码失败";
            android.util.Log.w("LeqiDisplay","capture "+e.getClass().getSimpleName());
          }
        }
        synchronized(this) {sound=pcm.toByteArray();pcm.reset();}
        if (times.size()<2 || sound.length<16000) {
          message=error!=null?error:"录屏已取消或时间过短";
          return;
        }
        host.status("正在合成镜片画面和声音…",false);
        encoder.finish();
      }
      result=File.createTempFile("leqi-movie-", ".mp4",context.getCacheDir());
      DisplayAudio.normalize(sound);
      DisplayMovie.write(silent,result,times,sound);
      try (FileInputStream in=new FileInputStream(result)) {
        MediaFiles.save(context,in,"乐奇录屏-"+System.currentTimeMillis()+".mp4","video/mp4");
      }
      message=(error==null?"录屏已保存到手机相册":"录屏中断，已保存可用片段")+" · "+Math.round(sound.length/32000f)+" 秒"+(overallPeak<100?" · 声音很轻":"");
    } catch(Exception e) {
      android.util.Log.w("LeqiDisplay","save",e);
    } finally {
      if(silent!=null) silent.delete();
      if(result!=null) result.delete();
      host.status(message,true);
    }
  }
}

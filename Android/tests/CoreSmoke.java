package party.xiaoyu.leqi;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaMetadataRetriever;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.time.Instant;
import java.util.ArrayList;

/** Runs in a temporary shell process, loading actual classes and native code from the built APK. */
public class CoreSmoke {
  static int checks;
  static void check(boolean ok, String label) {
    if (!ok) throw new AssertionError(label);
    checks++;
  }

  static void policies() {
    check(LeqiCore.linkAction(true,true,false,false)==LeqiCore.OPEN &&
          LeqiCore.linkAction(true,false,true,true)==LeqiCore.WAIT_BT, "disconnect");
    check(LeqiCore.updateDue(-1,false,10,5) && !LeqiCore.updateDue(0,false,10,5), "update");
    check(LeqiCore.eventVisible(100,300,200,1000) && !LeqiCore.eventVisible(1,2,200,1000), "agenda");
    check(LeqiCore.block(500,400,100) && !LeqiCore.block(500,400,101), "recording chunk");
    check(LeqiCore.homeAvailable("23.5") && !LeqiCore.homeAvailable(" Unknown "), "home");
    check(LeqiCore.photoId("saved:12345678901")==12345678901L &&
          LeqiCore.photoId("saved:10a")<0 && LeqiCore.photoId("busy")<0, "shutter");
    check(LeqiCore.audioStatus("no_playback")==LeqiCore.NO_PLAYBACK, "BT status");
    check(LeqiCore.viewfinder(1048576,29) && !LeqiCore.viewfinder(1048577,29), "preview");
    check(LeqiCore.fragment(1025,4,3)==254 && LeqiCore.fragment(20,0,0)==-1, "fragment");
    check(LeqiCore.snapshot(240,240,278,278)==38 && LeqiCore.snapshot(0,240,278,-1)<0, "notes");
    check(LeqiCore.resume(950,951)==0 && LeqiCore.resume(950,870)==870, "album");
    check(LeqiCore.mediaProgress(Long.MAX_VALUE,Long.MAX_VALUE-1)==99, "large progress");
    check(LeqiCore.hrv(900000,899999,4312) && !LeqiCore.hrv(900000,1,4312), "HRV");
    String test = "LEQI1:SDNN:" + Instant.now().getEpochSecond() + ":1234";
    check(HealthPanel.valid(test) && !HealthPanel.valid(test+"000"), "QR validation");
    check(LeqiCore.retrySeconds(0)==2 && LeqiCore.retrySeconds(7)==60, "watch retry");
    check(LeqiCore.frames(5,30)==6 && LeqiCore.nextSlot(0,12000,5000)==3, "slots");
    check(LeqiCore.slowRatio(120)==4 && LeqiCore.slowRatio(30)==0, "slow motion");
    check(LeqiCore.panoSamples(2.5,240)==15 && LeqiCore.stackCount(16), "panorama");
    check(LeqiCore.panShift(10,0,100,100) && !LeqiCore.panShift(1,0,100,100), "motion");
    float[] weights = new float[64*48];
    LeqiCore.feather(weights,64,48);
    check(weights[0]>0 && weights[0]<0.1 && weights[32+24*64]==1, "blend");
  }

  static void displayFrames() throws Exception {
    Bitmap b = Bitmap.createBitmap(480,380,Bitmap.Config.ARGB_8888);
    ByteArrayOutputStream png = new ByteArrayOutputStream();
    try {
      b.eraseColor(Color.BLACK);
      b.compress(Bitmap.CompressFormat.PNG,100,png);
      byte[] blank = png.toByteArray();
      check(!DisplayFrame.visible(blank), "do not begin recording on black");
      try {
        CameraTransfer.displayPng(blank);
        throw new AssertionError("saved a sleeping display");
      } catch (java.io.IOException expected) {
        check(expected.getMessage().contains("点亮眼镜"), "wake prompt");
      }
      b.setPixel(479,379,Color.rgb(0,8,0));
      png.reset();
      b.compress(Bitmap.CompressFormat.PNG,100,png);
      check(DisplayFrame.visible(CameraTransfer.displayPng(png.toByteArray())), "keep dim HUD");
      try {
        DisplayFrame.visible(new byte[]{1,2,3});
        throw new AssertionError("accepted invalid display PNG");
      } catch (java.io.IOException expected) {
        check(true,"invalid PNG rejected");
      }
    } finally { b.recycle(); }
  }

  static byte[] audio() {
    byte[] pcm = new byte[32000];
    ByteBuffer b=ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN);
    for(int i=0;i<16000;i++) b.putShort((short)(1000*Math.sin(Math.PI*i/8)));
    check(DisplayAudio.peak(pcm,0,pcm.length)==1000, "peak");
    check(DisplayAudio.normalize(pcm)==23 && DisplayAudio.peak(pcm,0,pcm.length)==23000, "gain");
    byte[] h=LeqiCore.wave(pcm.length);
    check(h.length==44 && ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).getInt(40)==32000,"WAV");
    check(LeqiCore.intercom(640,64000) && !LeqiCore.intercom(641,64000), "intercom");
    short[] samples = {1000,-1000,1000,-1000};
    float[] levels=new float[2];
    LeqiCore.levels(samples,4,levels);
    check(levels[0]==1000 && levels[1]==1000, "levels");
    check(LeqiCore.feedback(.6,.3f,.6f,.1,true)>.65,"guard");
    check(LeqiCore.monitor(samples,4,new short[3],0,1,true)==1 && samples[0]>900, "monitor");
    try { LeqiCore.peak(pcm,1,32000); throw new AssertionError("bounds"); }
    catch (IllegalArgumentException expected) { checks++; }
    return pcm;
  }

  // Use the classes packaged in the APK rather than a second OpenCV dependency.
  static void photos() throws Exception {
    System.loadLibrary("opencv_java4");
    System.loadLibrary("leqi_panorama");
    Class<?> mat=Class.forName("org.opencv.core.Mat");
    var create=mat.getConstructor(int.class,int.class,int.class);
    int rgb=Class.forName("org.opencv.core.CvType").getField("CV_8UC3").getInt(null);
    Object first=create.newInstance(480,640,rgb);
    Object second=create.newInstance(480,640,rgb);
    Object result=mat.getConstructor().newInstance();
    var address=mat.getMethod("getNativeObjAddr");
    var put=mat.getMethod("put",int.class,int.class,byte[].class);
    var get=mat.getMethod("get",int.class,int.class);
    var release=mat.getMethod("release");
    try {
      byte[] textured=new byte[480*640*3];
      new java.util.Random(47).nextBytes(textured);
      put.invoke(first,0,0,textured);
      put.invoke(second,0,0,textured);
      long[] inputs={(Long)address.invoke(first),(Long)address.invoke(second)};
      double[] reference=(double[])get.invoke(first,240,320);
      for (int mode=0;mode<=1;mode++) {
        CameraLab.compose(inputs,mode,(Long)address.invoke(result));
        double[] center=(double[])get.invoke(result,240,320);
        check(java.util.Arrays.equals(reference,center),mode==0?"night stack":"trails");
      }
    } finally {
      release.invoke(result);release.invoke(second);release.invoke(first);
    }
  }

  static void video(File work,byte[] pcm) throws Exception {
    File raw=new File(work,"test.mp4"), movie=new File(work,"display.mp4");
    ArrayList<Long> pts=new ArrayList<>();
    try (TimelapseVideoEncoder encoder=new TimelapseVideoEncoder(raw,false)) {
      Bitmap bitmap=Bitmap.createBitmap(640,480,Bitmap.Config.ARGB_8888);
      for(int i=0;i<24;i++) {
        bitmap.eraseColor(i<12?Color.RED:Color.BLUE);
        ByteArrayOutputStream jpeg=new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG,95,jpeg);
        encoder.append(jpeg.toByteArray());
        pts.add(i*1000000L/24);
      }
      bitmap.recycle();
      encoder.finish();
      check(encoder.frameCount()==24,"frame count");
    }
    DisplayMovie.write(raw,movie,pts,pcm);
    MediaExtractor ex=new MediaExtractor();
    try {
      ex.setDataSource(movie.getPath());
      check(ex.getTrackCount()==2,"track count");
      for(int i=0;i<2;i++) {
        String mime=ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
        System.out.println("track="+mime);
        boolean video="video/avc".equals(mime);
        check(video || "audio/mp4a-latm".equals(mime),"codec");
        ex.selectTrack(i);
        int n=0;
        long last=-1;
        while(ex.getSampleTime()>=0) {
          check(ex.getSampleTime()>last,"timestamps");
          last=ex.getSampleTime();
          n++;
          if(!ex.advance())break;
        }
        check(video ? n==24 : n>10,"samples");
        System.out.println("samples="+n+" lastUs="+last);
        ex.unselectTrack(i);
        ex.seekTo(0,MediaExtractor.SEEK_TO_CLOSEST_SYNC);
      }
    } finally { ex.release(); }
    try (MediaMetadataRetriever r=new MediaMetadataRetriever()) {
      byte[] clip=java.nio.file.Files.readAllBytes(movie.toPath());
      r.setDataSource(new android.media.MediaDataSource() {
        public long getSize() { return clip.length; }
        public void close() {}
        public int readAt(long pos, byte[] out, int start, int count) {
          if (pos<0 || pos>=clip.length) return -1;
          int size=Math.min(count,clip.length-(int)pos);
          System.arraycopy(clip,(int)pos,out,start,size);
          return size;
        }
      });
      Bitmap first=r.getFrameAtTime(0,MediaMetadataRetriever.OPTION_CLOSEST);
      Bitmap last=r.getFrameAtTime(850000,MediaMetadataRetriever.OPTION_CLOSEST);
      check(Color.red(first.getPixel(320,240))>200 && Color.blue(first.getPixel(320,240))<50, "red");
      check(Color.blue(last.getPixel(320,240))>200 && Color.red(last.getPixel(320,240))<50, "blue");
    }
  }

  public static void main(String[] args) {
    try { run(args); } catch (Throwable t) { t.printStackTrace(); System.exit(1); }
  }

  private static void run(String[] args) throws Exception {
    policies();
    displayFrames();
    byte[] pcm=audio();
    System.out.println("core checks="+checks);
    photos();
    video(new File(args[0]),pcm);
    System.out.println("PASS checks="+checks);
  }
}

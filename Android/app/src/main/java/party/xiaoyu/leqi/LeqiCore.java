package party.xiaoyu.leqi;

import java.nio.ByteBuffer;

/** Synchronous, local Rust kernels. Time units are explicit at each call site. */
final class LeqiCore {
  static { System.loadLibrary("leqi_core_jni"); }
  private LeqiCore() {}

  static final int AUTH=0, WAIT_BT=1, OPEN=2, PENDING=3, READY=4;
  static final int PAUSED=1, NO_PLAYBACK=2, UNCONFIRMED=3, BUSY=4, OPENED=5;
  static native int linkAction(boolean auth, boolean bluetooth, boolean started, boolean ready);
  static native boolean updateDue(long ageMs, boolean checking, long nowMs, long retryMs);
  static native boolean eventVisible(long start, long end, long now, long until);
  static native boolean block(long total, long offset, long length);
  static native boolean homeAvailable(String state);
  static native long photoId(String reply);
  static native int audioStatus(String reply);

  static native long fragment(long total, int parts, int index);
  static native int snapshot(long received, long offset, long total, long expected);
  static native boolean viewfinder(long length, int minimum);
  static native long resume(long size, long partial);
  static native int mediaProgress(long size, long done);
  static native boolean hrv(long now, long measured, int hundredths);
  static native int retrySeconds(int failures);
  static native int frames(long interval, long duration);
  static native long nextSlot(long slot, long elapsed, long interval);
  static native double feedback(double previous, float rms, float peak, double duration, boolean speaker);
  static native boolean intercom(long length, int limit);
  static native double slowRatio(double fps);
  static native int panoSamples(double seconds, int limit);
  static native boolean stackCount(long count);
  static native boolean panShift(double dx, double dy, int w, int h);

  static native byte[] wave(long bytes);
  static native int peak(byte[] pcm, int offset, int count);
  static native float normalize(byte[] pcm);
  static native void levels(short[] pcm, int n, float[] rmsAndPeak);
  static native int monitor(short[] pcm, int n, short[] delay, int pos, float gain, boolean reverb);
  static native void feather(float[] weights, int width, int height);
  static native void yuv(int[] colors, int w, int h, ByteBuffer y, ByteBuffer u, ByteBuffer v,
                         int yr, int ur, int vr, int yp, int up, int vp);
}

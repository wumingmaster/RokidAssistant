package party.xiaoyu.leqi;

import android.media.*;
import android.os.SystemClock;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.List;

/** Keep the capture timestamps instead of the intermediate encoder's timelapse clock. */
final class DisplayMovie {
  static final int RATE = 16000;

  static void write(File silent, File output, List<Long> timesUs, byte[] pcm) throws Exception {
    MediaExtractor video = new MediaExtractor();
    MediaCodec audio = null;
    MediaMuxer mux = null;
    try {
      video.setDataSource(silent.getAbsolutePath());
      video.selectTrack(0);
      MediaFormat fmt = MediaFormat.createAudioFormat("audio/mp4a-latm", RATE, 1);
      fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC);
      fmt.setInteger(MediaFormat.KEY_BIT_RATE, 64000);
      audio = MediaCodec.createEncoderByType("audio/mp4a-latm");
      audio.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
      audio.start();
      mux = new MediaMuxer(output.getAbsolutePath(), MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
      int vt = mux.addTrack(video.getTrackFormat(0)), at = -1;
      MediaCodec.BufferInfo a = new MediaCodec.BufferInfo(), v = new MediaCodec.BufferInfo();
      ByteBuffer frame = ByteBuffer.allocateDirect(2 * 1024 * 1024);
      int pos = 0, index = 0, samples = 0;
      boolean sentEnd = false;
      long deadline = SystemClock.elapsedRealtime() + 30000;
      long duration = pcm.length * 500000L / RATE;
      while (true) {
        if (SystemClock.elapsedRealtime() > deadline) throw new IOException("编码超时");
        if (!sentEnd) {
          int in = audio.dequeueInputBuffer(5000);
          if (in >= 0) {
            ByteBuffer input = audio.getInputBuffer(in);
            input.clear();
            int n = Math.min(Math.min(input.remaining(),2048),pcm.length-pos);
            sentEnd = pos == pcm.length;
            input.put(pcm,pos,n);
            audio.queueInputBuffer(in,0,n,pos*500000L/RATE,
                sentEnd ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
            pos += n;
          }
        }
        int out = audio.dequeueOutputBuffer(a,5000);
        if (out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
          at = mux.addTrack(audio.getOutputFormat());
          mux.start();
        } else if (out >= 0) {
          boolean end = (a.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
          if (at >= 0 && (a.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
            long limit = end ? duration : Math.min(a.presentationTimeUs,duration);
            while (index < timesUs.size() && timesUs.get(index) <= limit) {
              frame.clear();
              int n = video.readSampleData(frame,0);
              if (n <= 0) throw new IOException("画面编码不完整");
              int flags = (video.getSampleFlags() & MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                  ? MediaCodec.BUFFER_FLAG_KEY_FRAME : 0;
              v.set(0,n,timesUs.get(index++),flags);
              mux.writeSampleData(vt,frame,v);
              video.advance();
            }
            if (a.size > 0) {
              mux.writeSampleData(at,audio.getOutputBuffer(out),a);
              samples++;
            }
          }
          audio.releaseOutputBuffer(out,false);
          if (end) break;
        }
      }
      if (samples == 0 || index < 2) throw new IOException("有效录屏过短");
      if (duration > timesUs.get(index-1)) {
        v.set(0,0,duration,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
        mux.writeSampleData(vt,frame,v);
      }
      mux.stop();
      android.util.Log.i("LeqiDisplay","saved frames="+index+" pcmBytes="+pcm.length);
    } finally {
      video.release();
      if (audio != null) audio.release();
      if (mux != null) mux.release();
    }
  }
}

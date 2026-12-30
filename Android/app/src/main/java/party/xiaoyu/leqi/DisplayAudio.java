package party.xiaoyu.leqi;

/** One gain per take. Leave near-silence and already loud recordings alone. */
final class DisplayAudio {
  static int peak(byte[] pcm, int offset, int count) {
    int peak = 0;
    for (int i=offset; i<offset+count-1; i+=2) {
      int sample=(pcm[i]&255) | (pcm[i+1]<<8);
      peak=Math.max(peak,Math.abs(sample));
    }
    return peak;
  }

  static float normalize(byte[] pcm) {
    int peak=peak(pcm,0,pcm.length);
    if (peak<100 || peak>=23000) return 1f;
    float gain=Math.min(32f,23000f/peak);
    for (int i=0; i<pcm.length-1; i+=2) {
      int sample=(pcm[i]&255) | (pcm[i+1]<<8);
      int scaled=Math.round(sample*gain);
      pcm[i]=(byte)scaled;
      pcm[i+1]=(byte)(scaled>>8);
    }
    return gain;
  }
}

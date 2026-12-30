package party.xiaoyu.leqi;

/** One gain per take. Leave near-silence and already loud recordings alone. */
final class DisplayAudio {
  static int peak(byte[] pcm, int offset, int count) {
    return LeqiCore.peak(pcm, offset, count);
  }

  static float normalize(byte[] pcm) {
    return LeqiCore.normalize(pcm);
  }
}

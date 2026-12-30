package party.xiaoyu.leqi;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import java.io.IOException;

/** The glasses can return a valid, completely black PNG while the display sleeps. */
final class DisplayFrame {
  private DisplayFrame() {}

  static boolean hasLight(Bitmap bitmap) {
    // Even a small, dim HUD element counts. Don't use average brightness or a sparse grid.
    int[] row = new int[bitmap.getWidth()];
    for (int y = 0; y < bitmap.getHeight(); y++) {
      bitmap.getPixels(row, 0, row.length, 0, y, row.length, 1);
      for (int pixel : row)
        if ((pixel >>> 24) != 0 && (pixel & 0x00ffffff) != 0) return true;
    }
    return false;
  }

  static Bitmap decode(byte[] png) throws IOException {
    BitmapFactory.Options bounds = new BitmapFactory.Options();
    bounds.inJustDecodeBounds = true;
    BitmapFactory.decodeByteArray(png, 0, png.length, bounds);
    if (!"image/png".equals(bounds.outMimeType) || bounds.outWidth < 1 || bounds.outHeight < 1
        || (long) bounds.outWidth * bounds.outHeight > 4096L * 2160)
      throw new IOException("收到的不是有效的眼镜截屏，未保存");
    Bitmap screen = BitmapFactory.decodeByteArray(png, 0, png.length);
    if (screen == null) throw new IOException("眼镜截屏解码失败，未保存");
    return screen;
  }

  static boolean visible(byte[] png) throws IOException {
    Bitmap screen = decode(png);
    try {
      return hasLight(screen);
    } finally {
      screen.recycle();
    }
  }
}

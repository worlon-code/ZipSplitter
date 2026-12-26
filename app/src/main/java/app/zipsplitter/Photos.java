package app.zipsplitter;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Locale;

/** Makes JPEG photos smaller. What the camera wrote in them (the date, the place, which way is up) stays. */
final class Photos {
    private static final int LEAST = 300_000, MOST = 60_000_000; // bytes: a smaller file has nothing to give
    private static final double PIXELS = 5_000_000;              // about 2560 by 1920, sharp on any phone and in a small print
    private static final int SHORT = 1080, QUALITY = 82;         // a long screenshot or a panorama keeps a short side that can be read
    private Photos() {}

    static boolean can(Zip.Entry e) {
        if (e.folder || e.locked || e.method != 0 && e.method != 8 || e.usize < LEAST || e.usize > MOST) return false;
        String s = e.text.toLowerCase(Locale.ROOT);
        return s.endsWith(".jpg") || s.endsWith(".jpeg");
    }

    /** The smaller photo, or null when it wouldn't be much smaller or can't be read. The photo then stays as it is. */
    static byte[] smaller(byte[] jpeg) {
        Bitmap b = null;
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
            int w = o.outWidth, h = o.outHeight;
            if (w <= 0 || h <= 0 || !"image/jpeg".equals(o.outMimeType)) return null;
            double scale = Math.min(1, Math.max(Math.sqrt(PIXELS / ((double) w * h)), (double) SHORT / Math.min(w, h)));
            o = new BitmapFactory.Options();
            o.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
            o.inSampleSize = 1;
            while (scale * o.inSampleSize * 2 <= 1) o.inSampleSize *= 2;
            b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
            if (b == null) return null;
            int nw = Math.max(1, (int) Math.round(w * scale)), nh = Math.max(1, (int) Math.round(h * scale));
            if (nw < b.getWidth() || nh < b.getHeight()) {
                Bitmap s = Bitmap.createScaledBitmap(b, nw, nh, true);
                if (s != b) b.recycle();
                b = s;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
            if (!b.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) return null;
            byte[] all = withExif(out.toByteArray(), exif(jpeg));
            return all.length <= jpeg.length * 0.9 ? all : null;
        } catch (OutOfMemoryError | RuntimeException e) { // a huge or odd photo stays as it is
            return null;
        } finally {
            if (b != null) b.recycle();
        }
    }

    /** The part of a JPEG that holds the camera's notes, with its marker, or null. */
    static byte[] exif(byte[] j) {
        int o = 2;
        while (o + 10 < j.length && (j[o] & 255) == 0xFF) {
            int kind = j[o + 1] & 255, len = (j[o + 2] & 255) << 8 | j[o + 3] & 255;
            if (kind == 0xDA || kind == 0xD9 || len < 2 || o + 2 + len > j.length) return null; // the picture itself starts
            if (kind == 0xE1 && len > 8 && j[o + 4] == 'E' && j[o + 5] == 'x' && j[o + 6] == 'i' && j[o + 7] == 'f' && j[o + 8] == 0) return Arrays.copyOfRange(j, o, o + 2 + len);
            o += 2 + len;
        }
        return null;
    }

    static byte[] withExif(byte[] j, byte[] exif) {
        if (exif == null) return j;
        byte[] all = new byte[j.length + exif.length];
        System.arraycopy(j, 0, all, 0, 2);
        System.arraycopy(exif, 0, all, 2, exif.length);
        System.arraycopy(j, 2, all, 2 + exif.length, j.length - 2);
        return all;
    }
}

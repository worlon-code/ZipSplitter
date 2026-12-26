package app.zipsplitter;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Makes photos and screenshots smaller, and takes out where they were taken. What else the camera wrote in them (such as the date and which way is up) stays. */
final class Photos {
    private static final int LEAST = 300_000, MOST = 60_000_000; // bytes: a smaller file has nothing to give
    private static final double PIXELS = 5_000_000;              // about 2560 by 1920, sharp on any phone and in a small print
    private static final int SHORT = 1080, QUALITY = 82, SHARP = 90;         // a long screenshot or a panorama keeps a short side that can be read, and SHARP is for its small letters
    private Photos() {}

    static boolean can(Zip.Entry e) {
        return e.usize >= LEAST && kind(e) != null;
    }

    /** Whether its place can be taken out, if it has one. A screenshot has none. */
    static boolean tells(Zip.Entry e) {
        String k = kind(e);
        return k != null && !k.equals("png");
    }

    /** "jpg", "heic" (what iPhones make), "png" (what most screenshots are) or null. */
    private static String kind(Zip.Entry e) {
        if (e.folder || e.locked || e.method != 0 && e.method != 8 || e.usize < 100 || e.usize > MOST) return null;
        String s = e.text.toLowerCase(Locale.ROOT);
        return s.endsWith(".jpg") || s.endsWith(".jpeg") ? "jpg" : s.endsWith(".heic") || s.endsWith(".heif") ? "heic" : s.endsWith(".png") ? "png" : null;
    }

    /** The names for the photos that become JPEGs once they are smaller, by their place in the zip. No two files get the same name. */
    static Map<Integer, String> names(List<Zip.Entry> all) {
        Map<Integer, String> names = new HashMap<>();
        Set<String> taken = new HashSet<>();
        for (Zip.Entry e : all) taken.add(e.text.toLowerCase(Locale.ROOT));
        for (Zip.Entry e : all) {
            if (!can(e) || kind(e).equals("jpg")) continue;
            String stem = e.text.substring(0, e.text.lastIndexOf('.')), name = stem + ".jpg";
            for (int k = 2; !taken.add(name.toLowerCase(Locale.ROOT)); k++) name = stem + " (" + k + ").jpg";
            names.put(e.i, name);
        }
        return names;
    }

    private static boolean heic(byte[] b) { return b.length > 12 && b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p'; }

    /** The smaller photo, always a JPEG, or null when it wouldn't be much smaller or can't be read. The photo then stays as it is. The phone's memory can run out on the way. */
    static byte[] smaller(byte[] photo) {
        Bitmap b = null;
        try {
            byte[] notes;
            boolean sharp = false;
            if (heic(photo)) {
                b = upright(photo);
                notes = notes(photo);
            } else {
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(photo, 0, photo.length, o);
                int w = o.outWidth, h = o.outHeight;
                sharp = "image/png".equals(o.outMimeType);
                if (w <= 0 || h <= 0 || !sharp && !"image/jpeg".equals(o.outMimeType)) return null;
                double scale = scale(w, h);
                o = new BitmapFactory.Options();
                o.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB);
                o.inSampleSize = 1;
                while (scale * o.inSampleSize * 2 <= 1) o.inSampleSize *= 2;
                b = BitmapFactory.decodeByteArray(photo, 0, photo.length, o);
                if (b == null || sharp && clear(b)) return null;
                int nw = Math.max(1, (int) Math.round(w * scale)), nh = Math.max(1, (int) Math.round(h * scale));
                if (nw < b.getWidth() || nh < b.getHeight()) {
                    Bitmap s = Bitmap.createScaledBitmap(b, nw, nh, true);
                    if (s != b) b.recycle();
                    b = s;
                }
                notes = sharp ? null : exif(photo);
            }
            Page out = new Page();
            if (!b.compress(Bitmap.CompressFormat.JPEG, sharp ? SHARP : QUALITY, out)) {
                if (out.full) throw new OutOfMemoryError(); // Android only says that it didn't work
                return null;
            }
            b.recycle();
            Zip.room(2L * out.size());
            byte[] all = withExif(out.toByteArray(), notes);
            return all.length <= photo.length * 0.9 ? all : null;
        } catch (IOException | RuntimeException e) { // an odd photo stays as it is
            return null;
        } finally {
            if (b != null) b.recycle();
        }
    }

    /** Takes a photo, for as long as there is memory for it. */
    private static final class Page extends ByteArrayOutputStream {
        boolean full;
        @Override public synchronized void write(byte[] b, int off, int len) {
            try {
                if (count + len > buf.length) Zip.room(2L * buf.length + len);
                super.write(b, off, len);
            } catch (OutOfMemoryError e) {
                full = true;
                throw e;
            }
        }
    }

    private static double scale(int w, int h) { return Math.min(1, Math.max(Math.sqrt(PIXELS / ((double) w * h)), (double) SHORT / Math.min(w, h))); }

    /** An iPhone photo, turned the right way up. */
    private static Bitmap upright(byte[] heic) throws IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(heic)), new ImageDecoder.OnHeaderDecodedListener() {
            @Override public void onHeaderDecoded(ImageDecoder d, ImageDecoder.ImageInfo info, ImageDecoder.Source s) {
                int w = info.getSize().getWidth(), h = info.getSize().getHeight();
                double scale = scale(w, h);
                d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
                if (scale < 1) d.setTargetSize(Math.max(1, (int) Math.round(w * scale)), Math.max(1, (int) Math.round(h * scale)));
            }
        });
    }

    /** Whether one can look through some of the picture. A JPEG can't do that. */
    private static boolean clear(Bitmap b) {
        if (!b.hasAlpha()) return false;
        int[] line = new int[b.getWidth()];
        for (int y = 0; y < b.getHeight(); y++) {
            b.getPixels(line, 0, line.length, 0, y, line.length, 1);
            for (int p : line) if (p >>> 24 != 255) return true;
        }
        return false;
    }

    /** The camera's notes of an iPhone photo, in the form that a JPEG holds them, or null. */
    static byte[] notes(byte[] heic) {
        for (int[] at : items(heic)) {
            int len = at[1] - at[0];
            if (at[2] != 0 || len < 14 || len > 65000) continue;
            byte[] n = new byte[len + 10];
            n[0] = (byte) 0xFF; n[1] = (byte) 0xE1; n[2] = (byte) (len + 8 >> 8); n[3] = (byte) (len + 8);
            n[4] = 'E'; n[5] = 'x'; n[6] = 'i'; n[7] = 'f';
            System.arraycopy(heic, at[0], n, 10, len);
            ByteBuffer b = ByteBuffer.wrap(n, 10, len).slice();
            b.order(b.get(0) == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
            long t = b.getInt(4) & 0xFFFFFFFFL;
            for (int i = 0; t >= 8 && t + 2 <= len && i < (b.getShort((int) t) & 0xFFFF) && t + 14 + i * 12 <= len; i++) {
                int e = (int) t + 2 + i * 12;
                if (b.getShort(e) == 0x112) b.putShort(e + 8, (short) 1); // the picture is the right way up by now
            }
            return n;
        }
        return null;
    }

    /**
     * Where a HEIC file keeps what goes with the picture: {from, to, 0} for the camera's notes, and {from, to, 1} for XMP.
     * Its boxes: "meta" holds "iinf", which names the items, and "iloc", which tells where they are.
     */
    private static List<int[]> items(byte[] f) {
        List<int[]> found = new ArrayList<>();
        try {
            ByteBuffer b = ByteBuffer.wrap(f);
            int[] meta = box(b, 0, f.length, "meta");
            if (meta == null) return found;
            int[] info = box(b, meta[0] + 4, meta[1], "iinf"), place = box(b, meta[0] + 4, meta[1], "iloc"), data = box(b, meta[0] + 4, meta[1], "idat");
            if (info == null || place == null) return found;
            Map<Integer, Integer> kinds = new HashMap<>();
            for (int o = info[0] + (b.get(info[0]) == 0 ? 6 : 8); o + 20 <= info[1]; o += Math.max(8, b.getInt(o))) {
                int version = b.get(o + 8), id = version > 2 ? b.getInt(o + 12) : b.getShort(o + 12) & 0xFFFF, t = o + (version > 2 ? 18 : 16);
                String kind = new String(f, t, 4, StandardCharsets.ISO_8859_1);
                if (kind.equals("Exif")) kinds.put(id, 0); else if (kind.equals("mime")) kinds.put(id, 1);
            }
            int o = place[0], version = b.get(o), sizes = b.getShort(o + 4) & 0xFFFF;
            int off = sizes >> 12, len = sizes >> 8 & 15, base = sizes >> 4 & 15, index = version > 0 ? sizes & 15 : 0;
            long count = version < 2 ? b.getShort(o + 6) & 0xFFFF : b.getInt(o + 6);
            o += version < 2 ? 8 : 10;
            for (long i = 0; i < count; i++) {
                int id = version < 2 ? b.getShort(o) & 0xFFFF : b.getInt(o), how = 0;
                o += version < 2 ? 2 : 4;
                if (version > 0) { how = b.getShort(o) & 15; o += 2; }
                o += 2;
                long start = number(b, o, base);
                o += base;
                int parts = b.getShort(o) & 0xFFFF;
                o += 2;
                for (int k = 0; k < parts; k++) {
                    long from = start + number(b, o + index, off), size = number(b, o + index + off, len);
                    o += index + off + len;
                    if (how == 1 && data != null) from += data[0];
                    if (!kinds.containsKey(id) || parts > 1 || how > 1 || from < 0 || size < 14 || size > f.length || from > f.length - size) continue;
                    int kind = kinds.get(id);
                    if (kind == 0) { long skip = 4 + (b.getInt((int) from) & 0xFFFFFFFFL); from += skip; size -= skip; }
                    if (size >= 14) found.add(new int[] {(int) from, (int) (from + size), kind});
                }
            }
        } catch (RuntimeException odd) { // not the boxes that it should have
            return found;
        }
        return found;
    }

    private static long number(ByteBuffer b, int at, int size) { return size == 0 ? 0 : size == 4 ? b.getInt(at) & 0xFFFFFFFFL : b.getLong(at); }

    /** The inside of a box, from and to, or null. */
    private static int[] box(ByteBuffer b, int from, int to, String kind) {
        for (long o = from; o + 8 <= to; ) {
            int at = (int) o, head = 8;
            long size = b.getInt(at) & 0xFFFFFFFFL;
            if (size == 1) { size = b.getLong(at + 8); head = 16; } else if (size == 0) size = to - o;
            if (size < head || o + size > to) return null;
            boolean same = true;
            for (int i = 0; i < 4; i++) same &= b.get(at + 4 + i) == kind.charAt(i);
            if (same) return new int[] {at + head, (int) (o + size)};
            o += size;
        }
        return null;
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

    // ---- The place where a photo was taken

    private static final Pattern XMP = Pattern.compile("[\\w-]+:GPS\\w*\\s*=\\s*(\"[^\"]*\"|'[^']*')|<([\\w-]+:GPS\\w*)\\b[^>]*>.*?</\\2\\s*>", Pattern.DOTALL);
    private static final byte[] XMP_HEAD = "http://ns.adobe.com/x".getBytes(StandardCharsets.US_ASCII); // xap/1.0/ and the longer xmp/extension/

    /** Takes the place out of these bytes and gives them back, or gives null when there is none. Every other byte stays, so the photo keeps its quality and its size. */
    static byte[] withoutPlace(byte[] j) {
        boolean any = false;
        if (heic(j)) {
            for (int[] at : items(j)) any |= at[2] == 0 ? blank(j, at[0], at[1]) : space(j, at[0], at[1]);
            return any ? j : null;
        }
        int o = 2;
        while (o + 10 < j.length && (j[o] & 255) == 0xFF) {
            int kind = j[o + 1] & 255, len = (j[o + 2] & 255) << 8 | j[o + 3] & 255, end = o + 2 + len;
            if (kind == 0xDA || kind == 0xD9 || len < 2 || end > j.length) break; // the picture itself starts
            if (kind == 0xE1 && len > 16 && j[o + 4] == 'E' && j[o + 5] == 'x' && j[o + 6] == 'i' && j[o + 7] == 'f' && j[o + 8] == 0) any |= blank(j, o + 10, end);
            else if (kind == 0xE1 && len > XMP_HEAD.length + 2 && Arrays.equals(Arrays.copyOfRange(j, o + 4, o + 4 + XMP_HEAD.length), XMP_HEAD)) any |= space(j, o + 4, end);
            o = end;
        }
        for (int i = Math.max(o, 8); i + 9 < j.length; i++) { // a moving photo ends with a small video, which has the place in a box named ©xyz
            if (j[i] != (byte) 0xA9 || j[i + 1] != 'x' || j[i + 2] != 'y' || j[i + 3] != 'z') continue;
            int size = ByteBuffer.wrap(j, i - 4, 4).getInt();
            if (size < 14 || size > 100 || i - 4 + size > j.length || j[i + 8] != '+' && j[i + 8] != '-') continue;
            System.arraycopy(new byte[] {'f', 'r', 'e', 'e'}, 0, j, i, 4); // players skip such a box
            Arrays.fill(j, i + 4, i - 4 + size, (byte) 0);
            any = true;
        }
        return any ? j : null;
    }

    /** Puts spaces over the place in XMP. */
    private static boolean space(byte[] j, int from, int to) {
        Matcher m = XMP.matcher(new String(j, from, to - from, StandardCharsets.ISO_8859_1));
        boolean any = false;
        while (m.find()) { Arrays.fill(j, from + m.start(), from + m.end(), (byte) ' '); any = true; }
        return any;
    }

    /** Takes the table with the place out of the camera's notes, which are at [at, end). */
    private static boolean blank(byte[] j, int at, int end) {
        ByteBuffer b = ByteBuffer.wrap(j, at, end - at).slice();
        if (b.limit() < 14) return false;
        b.order(b.get(0) == 'I' ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
        boolean any = false;
        long table = b.getInt(4) & 0xFFFFFFFFL;
        for (int turn = 0; turn < 4 && table >= 8 && table + 6 <= b.limit(); turn++) { // the photo's table, and the one of its small picture
            int t = (int) table, n = b.getShort(t) & 0xFFFF;
            if (t + 6 + n * 12 > b.limit()) return any;
            for (int i = 0; i < n; i++) {
                int e = t + 2 + i * 12;
                if ((b.getShort(e) & 0xFFFF) != 0x8825 || !holds(b, b.getInt(e + 8) & 0xFFFFFFFFL)) continue;
                wipe(b, b.getInt(e + 8) & 0xFFFFFFFFL);
                int after = t + 6 + n * 12;
                for (int k = e; k < after - 12; k++) b.put(k, b.get(k + 12)); // the next lines move up
                for (int k = after - 12; k < after; k++) b.put(k, (byte) 0);
                b.putShort(t, (short) --n);
                any = true;
                i--;
            }
            table = b.getInt(t + 2 + n * 12) & 0xFFFFFFFFL;
        }
        return any;
    }

    /** Whether the table says more than its own version, which some cameras write with no place. */
    private static boolean holds(ByteBuffer b, long table) {
        if (table < 8 || table + 2 > b.limit()) return false;
        int t = (int) table, n = b.getShort(t) & 0xFFFF;
        for (int i = 0; i < n && t + 14 + i * 12 <= b.limit(); i++) if (b.getShort(t + 2 + i * 12) != 0) return true;
        return false;
    }

    /** Puts zeros over the table with the place, and over what it points to. */
    private static void wipe(ByteBuffer b, long table) {
        int t = (int) table, n = b.getShort(t) & 0xFFFF;
        int[] each = {0, 1, 1, 2, 4, 8, 1, 1, 2, 4, 8, 4, 8};
        for (int i = 0; i < n && t + 14 + i * 12 <= b.limit(); i++) {
            int e = t + 2 + i * 12, type = b.getShort(e + 2) & 0xFFFF;
            long size = (type < each.length ? each[type] : 0) * (b.getInt(e + 4) & 0xFFFFFFFFL), from = b.getInt(e + 8) & 0xFFFFFFFFL;
            if (size > 4 && from >= 8 && from + size <= b.limit()) for (int k = (int) from; k < from + size; k++) b.put(k, (byte) 0);
            for (int k = e; k < e + 12; k++) b.put(k, (byte) 0);
        }
        b.putShort(t, (short) 0);
    }
}

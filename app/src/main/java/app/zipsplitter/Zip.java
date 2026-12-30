package app.zipsplitter;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/**
 * Splits a zip into smaller, ordinary zips. Compressed bytes are copied as they are: nothing is
 * unpacked, so any compression method and any password still works, and memory use stays low.
 * Only a photo that the person wants smaller is unpacked, and then its new bytes stand in for the old ones.
 * This class uses no Android code, so it can be tested on a computer.
 */
public final class Zip {
    private Zip() {}

    /** What can go wrong. The app has a sentence for each, in the person's language. */
    public enum Why {
        DAMAGED, DAMAGED_AT, CUT_SHORT, LIST_LONG, LIST_BAD, INCOMPLETE, MULTI, STRONG, TOO_SMALL, TOO_MANY, WENT_AWAY, CHECK_FAILED,
        ZIP_BAD, NO_SUM, ALL_LOCKED, CANT_OPEN, NO_DOWNLOADS, NO_PLACE, WRONG_PASSWORD
    }

    /** A problem that the person can be told about. what: the names and sizes that its sentence needs. */
    public static final class Problem extends IOException {
        public final Why why;
        final Object[] what;
        public Problem(Why why, Object... what) { super(why + " " + Arrays.toString(what)); this.why = why; this.what = what; }
        /** Whether some of the files may still be whole. */
        boolean damaged() { return why == Why.DAMAGED || why == Why.DAMAGED_AT || why == Why.CUT_SHORT || why == Why.LIST_BAD || why == Why.INCOMPLETE; }
    }

    /** Thrown when the person stops the work. */
    public static final class Stopped extends IOException {}

    /** Bytes that can be read from any place. */
    public interface Source {
        long size() throws IOException;
        /** Fills buf[0..len) from pos. Gives the number of bytes read, less than len only at the end. */
        int read(long pos, byte[] buf, int off, int len) throws IOException;
    }

    /** Told how far the work is, from 0 to 1. Throw Stopped to stop. */
    public interface Progress { void at(double share) throws IOException; }

    public static final class Entry {
        int i, flags, made, need, method, time, attrs, ext, crc;
        long usize, csize, at, data;
        byte[] name, extra, lextra, comment;
        public String text;
        boolean locked;
        Source from; // where its bytes are, when that isn't the zip itself
        public boolean folder;
        public long unpacked() { return usize; }
    }

    public static final class Archive {
        public final List<Entry> entries = new ArrayList<>();
        byte[] comment = NONE;
        public long size;
        /** The list of files at its end is gone, so nothing tells how many there were. */
        boolean stops;
    }

    public enum Kind { ZIP, WHOLE, PIECE }

    public static final class Part {
        public Kind kind;
        public long size;
        public List<Entry> list;
        /** Gmail refuses what is in it, so it goes another way. */
        public boolean apart;
        /** The main folder that it is made for, or null. */
        public String folder;
        byte[] comment = NONE;
        int first;
        // Only for a piece of a file that is cut.
        public Entry entry;
        public String name;
        public int i, n;
        long from, to, whole;
        public int files() { int c = 0; for (Entry e : list) if (!e.folder) c++; return c; }
    }

    private static final byte[] NONE = new byte[0];
    private static final long M32 = 0xFFFFFFFFL;
    private static final int M16 = 0xFFFF, CHUNK = 1 << 20;
    private static final String CP437 = "ÇüéâäàåçêëèïîìÄÅÉæÆôöòûùÿÖÜ¢£¥₧ƒáíóúñÑªº¿⌐¬½¼¡«»░▒▓│┤╡╢╖╕╣║╗╝╜╛┐└┴┬├─┼╞╟╚╔╩╦╠═╬╧╨╤╥╙╘╒╓╫╪┘┌█▄▌▐▀αßΓπΣσµτΦΘΩδ∞φε∩≡±≥≤⌠⌡÷≈°∙·√ⁿ²■\u00A0";

    // ---- Small helpers

    private static byte[] utf8(String s) { return s.getBytes(StandardCharsets.UTF_8); }
    private static ByteBuffer le(byte[] b) { return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN); }
    private static ByteBuffer le(int size) { return le(new byte[size]); }
    private static int u16(ByteBuffer b, int o) { return b.getShort(o) & M16; }
    private static long u32(ByteBuffer b, int o) { return b.getInt(o) & M32; }
    private static long u64(ByteBuffer b, int o) throws Problem {
        long n = b.getLong(o);
        if (n < 0 || n > 1L << 53) throw new Problem(Why.DAMAGED);
        return n;
    }

    static String decode(byte[] b) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(b)).toString();
        } catch (CharacterCodingException e) {
            StringBuilder s = new StringBuilder();
            for (byte x : b) s.append(x >= 0 ? (char) x : CP437.charAt((x & 255) - 128));
            return s.toString();
        }
    }

    /**
     * Stops in time when this many more bytes would leave too little memory. The screen needs some of it as well,
     * and an app whose screen finds none is closed by the phone.
     */
    static void room(long bytes) {
        Runtime r = Runtime.getRuntime();
        long need = bytes + Math.min(r.maxMemory() / 8, 8000000);
        if (r.maxMemory() - r.totalMemory() + r.freeMemory() >= need) return;
        r.gc(); // so that only what is in use counts
        if (r.maxMemory() - r.totalMemory() + r.freeMemory() < need) throw new OutOfMemoryError("Too little is left");
    }

    private static byte[] bytes(Source f, long from, long to) throws IOException {
        long size = f.size();
        from = Math.max(0, Math.min(from, size));
        to = Math.max(from, Math.min(to, size));
        if (to - from > 1 << 30) throw new Problem(Why.LIST_LONG);
        byte[] b = new byte[(int) (to - from)];
        int n = fill(f, from, b, b.length);
        return n == b.length ? b : Arrays.copyOf(b, n);
    }

    static int fill(Source f, long pos, byte[] b, int len) throws IOException {
        int n = 0;
        while (n < len) {
            int r = f.read(pos + n, b, n, len - n);
            if (r <= 0) break;
            n += r;
        }
        return n;
    }

    /** Splits an extra field into {everything else, the Zip64 record or null}. */
    private static byte[][] splitExtra(byte[] x) {
        ByteBuffer v = le(x), keep = le(x.length);
        byte[] z64 = null;
        int o = 0;
        while (o + 4 <= x.length) {
            int end = o + 4 + u16(v, o + 2);
            if (end > x.length) break;
            if (u16(v, o) == 1) z64 = Arrays.copyOfRange(x, o + 4, end); else keep.put(x, o, end - o);
            o = end;
        }
        if (z64 == null) return new byte[][] {x, null};
        keep.put(x, o, x.length - o);
        return new byte[][] {Arrays.copyOf(keep.array(), keep.position()), z64};
    }

    // ---- Reading

    public static Archive read(Source file, Progress progress) throws IOException { return read(file, progress, null); }

    /** starts: for a zip that comes in parts such as .z01, where each part starts in the file. Its list counts from there. Else null. */
    static Archive read(Source file, Progress progress, long[] starts) throws IOException {
        long size = file.size(), tailAt = Math.max(0, size - 22 - M16);
        byte[] tail = bytes(file, tailAt, size);
        ByteBuffer tv = le(tail);
        Archive zip = new Archive();
        zip.size = size;
        long dirAt = -1, dirLen = 0, dirCount = 0, shift = 0;
        boolean sawEnd = false;
        for (int p = tail.length - 22; p >= 0 && dirAt < 0; p--) {
            if (tv.getInt(p) != 0x06054b50 || p + 22 + u16(tv, p + 20) > tail.length) continue;
            sawEnd = true;
            long at = tailAt + p, disk = u16(tv, p + 4), first = u16(tv, p + 6), count = u16(tv, p + 10), len = u32(tv, p + 12), start = u32(tv, p + 16), end = at;
            boolean z64 = false;
            if (at >= 76) {
                ByteBuffer loc = le(bytes(file, at - 20, at));
                if (loc.getInt(0) == 0x07064b50) {
                    if (starts == null && u32(loc, 16) > 1) throw new Problem(Why.MULTI);
                    for (long where : new long[] {from(starts, u32(loc, 4)) + u64(loc, 8), at - 76}) { // the second is for a zip with something put in front of it
                        if (where + 56 > at) continue;
                        ByteBuffer r = le(bytes(file, where, where + 56));
                        if (r.getInt(0) != 0x06064b50) continue;
                        disk = u32(r, 16); first = u32(r, 20); count = u64(r, 32); len = u64(r, 40); start = u64(r, 48); end = where; z64 = true;
                        break;
                    }
                }
            }
            if (starts == null && disk != 0 && !(disk == M16 && !z64)) throw new Problem(Why.MULTI);
            if (starts != null) start += from(starts, first);
            long real = starts == null ? end - len : start;
            if (real < 0 || real + len > end) continue;
            if (count > 0) {
                byte[] s = bytes(file, real, real + 4);
                if (s.length < 4 || le(s).getInt(0) != 0x02014b50) continue;
            }
            dirAt = real; dirLen = len; dirCount = count; shift = real - start;
            zip.comment = Arrays.copyOfRange(tail, p + 22, p + 22 + u16(tv, p + 20));
        }
        if (dirAt < 0) throw new Problem(sawEnd ? Why.LIST_BAD : Why.INCOMPLETE);

        // The file list is read in windows, so a long one never sits in memory whole.
        long o = dirAt, dirEnd = dirAt + dirLen, winAt = dirAt, look = dirAt;
        byte[] win = NONE;
        ByteBuffer v = le(win);
        while (o + 46 <= dirEnd) {
            if (o >= look) { room(CHUNK); look = o + 65536; }
            if (o + 46 > winAt + win.length) { win = bytes(file, o, Math.min(dirEnd, o + CHUNK)); v = le(win); winAt = o; }
            int w = (int) (o - winAt);
            if (win.length - w < 46 || v.getInt(w) != 0x02014b50) break;
            int n = u16(v, w + 28), x = u16(v, w + 30), c = u16(v, w + 32), all = 46 + n + x + c;
            if (o + all > dirEnd) break;
            if (w + all > win.length) { win = bytes(file, o, Math.min(dirEnd, o + CHUNK)); v = le(win); winAt = o; w = 0; }
            Entry e = new Entry();
            byte[][] ex = splitExtra(Arrays.copyOfRange(win, w + 46 + n, w + 46 + n + x));
            e.usize = u32(v, w + 24); e.csize = u32(v, w + 20); e.at = u32(v, w + 42);
            long part = u16(v, w + 34);
            if (ex[1] != null) {
                ByteBuffer z = le(ex[1]);
                int q = 0;
                if (e.usize == M32) { e.usize = big(z, q); q += 8; }
                if (e.csize == M32) { e.csize = big(z, q); q += 8; }
                if (e.at == M32) { e.at = big(z, q); q += 8; }
                if (part == M16 && q + 4 <= z.capacity()) part = u32(z, q);
            }
            e.at += from(starts, part);
            e.i = zip.entries.size();
            e.name = Arrays.copyOfRange(win, w + 46, w + 46 + n);
            e.text = decode(e.name);
            e.at += shift;
            e.extra = ex[0].length == 0 ? NONE : ex[0];
            e.comment = c == 0 ? NONE : Arrays.copyOfRange(win, w + 46 + n + x, w + all);
            e.made = u16(v, w + 4); e.need = u16(v, w + 6); e.flags = u16(v, w + 8); e.method = u16(v, w + 10);
            e.time = v.getInt(w + 12); e.crc = v.getInt(w + 16); e.attrs = u16(v, w + 36); e.ext = v.getInt(w + 38);
            e.locked = (e.flags & 1) != 0;
            e.folder = (e.text.endsWith("/") || e.text.endsWith("\\")) && e.usize == 0;
            zip.entries.add(e);
            o += all;
        }
        int found = zip.entries.size();
        if (found != dirCount && found % 65536 != dirCount) throw new Problem(Why.LIST_BAD);

        // Read each file's own header, many in one go where files are small.
        room(CHUNK + 8L * found);
        List<Entry> order = new ArrayList<>(zip.entries);
        Collections.sort(order, new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) { return Long.compare(a.at, b.at); }
        });
        byte[] near = NONE;
        long nearAt = 0;
        for (int k = 0; k < found; k++) {
            if (k % 512 == 0) room(CHUNK);
            Entry e = order.get(k);
            if (e.at < 0 || e.at + 30 > size) throw damaged(e);
            if (e.at < nearAt || e.at + 30 > nearAt + near.length) {
                boolean crowd = k + 1 < found && order.get(k + 1).at - e.at < 65536;
                near = bytes(file, e.at, e.at + (crowd ? 262144 : 1024));
                nearAt = e.at;
            }
            ByteBuffer h = le(near);
            int w = (int) (e.at - nearAt);
            if (near.length - w < 30 || h.getInt(w) != 0x04034b50) throw damaged(e);
            int nl = u16(h, w + 26), xl = u16(h, w + 28), head = 30 + nl + xl;
            if (w + head > near.length) { near = bytes(file, e.at, e.at + Math.max(head, 1024)); nearAt = e.at; h = le(near); w = 0; }
            if (head > near.length) throw damaged(e);
            if ((u16(h, w + 6) & 0x2000) != 0) throw new Problem(Why.STRONG);
            e.lextra = xl == 0 ? NONE : splitExtra(Arrays.copyOfRange(near, w + 30 + nl, w + head))[0];
            e.data = e.at + head;
            if (e.data + e.csize > dirAt) throw new Problem(Why.CUT_SHORT, e.text);
            if (progress != null && k % 256 == 0) progress.at((double) k / found);
        }
        return zip;
    }

    private static long from(long[] starts, long part) throws Problem {
        if (starts == null) return 0;
        if (part >= starts.length) throw new Problem(Why.LIST_BAD);
        return starts[(int) part];
    }

    /** How many parts a zip came in, by what the last of them says. 1 for a zip that isn't in parts. */
    static int parts(Source last) throws IOException {
        byte[] t = bytes(last, last.size() - 22 - M16, last.size());
        ByteBuffer v = le(t);
        for (int p = t.length - 22; p >= 0; p--) if (v.getInt(p) == 0x06054b50 && p + 22 + u16(v, p + 20) <= t.length) return u16(v, p + 4) == M16 ? 1 : u16(v, p + 4) + 1;
        return 1;
    }

    // ---- A damaged zip. Its files are looked for one by one, and only those that are whole count.

    /**
     * The whole files of a zip that can't be read the usual way, or null when it has none.
     * lost gets the names of the others, as far as the zip still tells them.
     */
    static Archive rescue(Source file, Collection<String> lost, final Progress progress) throws IOException {
        final long size = file.size();
        Archive zip = new Archive();
        zip.size = size;
        zip.comment = NONE;
        Set<String> all = new LinkedHashSet<>(), good = new HashSet<>();
        Map<String, Entry> listed = new HashMap<>();
        OutputStream nowhere = new OutputStream() { @Override public void write(int b) {} @Override public void write(byte[] b, int off, int len) {} };
        byte[] win = NONE;
        long winAt = 0, o = 0;
        int heads = 0;
        while (o + 30 <= size) {
            int w = (int) (o - winAt);
            if (w + 4 > win.length) {
                win = bytes(file, o, o + CHUNK); winAt = o; w = 0;
                if (win.length < 30) break;
                if (progress != null) progress.at((double) o / size);
            }
            if (win[w] != 'P' || win[w + 1] != 'K' || !(win[w + 2] == 3 && win[w + 3] == 4 || win[w + 2] == 1 && win[w + 3] == 2)) { o++; continue; }
            if (heads++ % 512 == 0) room(CHUNK);
            boolean list = win[w + 2] == 1;
            final Entry e = list ? line(file, o) : head(file, o);
            if (e == null) { o += 4; continue; }
            if (list) { listed.put(e.text, e); if (!e.folder) all.add(e.text); o = e.at; continue; }
            final long at = o;
            Progress inside = progress == null ? null : new Progress() {
                @Override public void at(double s) throws IOException { progress.at((at + s * Math.min(e.csize, size - at)) / size); }
            };
            long next = o + 30;
            boolean known = e.csize >= 0, ok = e.folder;
            if (known || measure(file, e, inside)) {
                long end = e.data + e.csize;
                boolean ends = end <= size && follows(file, end);
                if (!known && e.method == 8 && !e.locked) ok = true; // it was looked at from start to end already
                else if (!ok && opens(e) && end <= size) {
                    try { unpack(file, e, nowhere, inside); ok = true; } catch (Problem bad) { ok = false; }
                } else if (!ok) ok = ends;
                if (ok || ends) next = end;
            }
            if (!e.folder) all.add(e.text);
            if (ok) { e.i = zip.entries.size(); zip.entries.add(e); good.add(e.text); }
            o = Math.max(o + 4, next);
        }
        boolean any = false;
        for (Entry e : zip.entries) {
            any |= !e.folder;
            Entry l = listed.get(e.text);
            if (l != null && (l.crc == e.crc || e.folder)) { e.made = l.made; e.attrs = l.attrs; e.ext = l.ext; e.comment = l.comment; e.extra = l.extra; }
        }
        for (String s : all) if (!good.contains(s)) lost.add(s);
        zip.stops = listed.isEmpty();
        return any ? zip : null;
    }

    /** A file by its own header, or null when there is none. csize is -1 when the header doesn't tell it. */
    private static Entry head(Source file, long o) throws IOException {
        byte[] b = bytes(file, o, o + 30);
        if (b.length < 30) return null;
        ByteBuffer h = le(b);
        int n = u16(h, 26), x = u16(h, 28);
        b = bytes(file, o + 30, o + 30 + n + x);
        Entry e = new Entry();
        e.need = u16(h, 4); e.made = e.need; e.flags = u16(h, 6); e.method = u16(h, 8);
        if (n == 0 || b.length < n + x || (e.need & 255) > 63 || e.method > 99 || (e.flags & 0x2000) != 0) return null;
        e.name = Arrays.copyOf(b, n);
        e.text = decode(e.name);
        if (odd(e.text)) return null;
        byte[][] ex = splitExtra(Arrays.copyOfRange(b, n, n + x));
        e.time = h.getInt(10); e.crc = h.getInt(14); e.csize = u32(h, 18); e.usize = u32(h, 22);
        if (ex[1] != null && ex[1].length >= 16 && (e.usize == M32 || e.csize == M32)) {
            e.usize = le(ex[1]).getLong(0); e.csize = le(ex[1]).getLong(8);
            if (e.usize < 0 || e.csize < 0) return null;
        }
        e.lextra = ex[0]; e.extra = e.comment = NONE;
        e.at = o; e.data = o + 30 + n + x;
        e.locked = (e.flags & 1) != 0;
        e.folder = (e.text.endsWith("/") || e.text.endsWith("\\")) && e.usize == 0;
        if ((e.flags & 8) != 0 && e.csize == 0 && !e.folder) e.csize = -1;
        return e;
    }

    /** A line of the list at the end of the zip, for what only the list tells. at is where the next line starts. */
    private static Entry line(Source file, long o) throws IOException {
        byte[] b = bytes(file, o, o + 46);
        if (b.length < 46) return null;
        ByteBuffer h = le(b);
        int n = u16(h, 28), x = u16(h, 30), c = u16(h, 32);
        b = bytes(file, o + 46, o + 46 + n + x + c);
        if (n == 0 || b.length < n + x + c || (u16(h, 6) & 255) > 63) return null;
        Entry e = new Entry();
        e.text = decode(Arrays.copyOf(b, n));
        if (odd(e.text)) return null;
        e.made = u16(h, 4); e.crc = h.getInt(16); e.attrs = u16(h, 36); e.ext = h.getInt(38);
        e.extra = splitExtra(Arrays.copyOfRange(b, n, n + x))[0];
        e.comment = Arrays.copyOfRange(b, n + x, b.length);
        e.folder = (e.text.endsWith("/") || e.text.endsWith("\\")) && u32(h, 24) == 0;
        e.at = o + 46 + n + x + c;
        return e;
    }

    /** No file has such a name, so the bytes only look like part of a zip. */
    private static boolean odd(String name) {
        for (int i = 0; i < name.length(); i++) if (name.charAt(i) < ' ') return true;
        return false;
    }

    /** Whether something that belongs to a zip starts right after a file. */
    private static boolean follows(Source file, long end) throws IOException {
        byte[] b = bytes(file, end, end + 4);
        if (b.length < 4 || b[0] != 'P' || b[1] != 'K') return false;
        return b[2] == 3 && b[3] == 4 || b[2] == 1 && b[3] == 2 || b[2] == 7 && b[3] == 8 || b[2] == 5 && b[3] == 6 || b[2] == 6 && b[3] == 8;
    }

    /** Works out how long a file is that was packed before that was known. A few bytes after it tell. */
    private static boolean measure(Source file, Entry e, Progress progress) throws IOException {
        long size = file.size(), pos = e.data;
        if (e.method == 8 && !e.locked) {
            Inflater z = new Inflater(true);
            byte[] in = new byte[1 << 16], out = new byte[1 << 17];
            CRC32 crc = new CRC32();
            try {
                while (!z.finished()) {
                    if (z.needsDictionary()) return false;
                    if (z.needsInput()) {
                        int n = fill(file, pos, in, in.length);
                        if (n <= 0) return false;
                        z.setInput(in, 0, n);
                        pos += n;
                        if (progress != null) progress.at(0);
                    }
                    crc.update(out, 0, z.inflate(out));
                }
            } catch (DataFormatException bad) {
                return false;
            } finally {
                e.csize = z.getBytesRead(); e.usize = z.getBytesWritten();
                z.end();
            }
            byte[] b = bytes(file, e.data + e.csize, e.data + e.csize + 8);
            if (b.length < 8) { e.csize = -1; return false; }
            e.crc = (int) crc.getValue();
            return e.crc == le(b).getInt(le(b).getInt(0) == 0x08074b50 ? 4 : 0);
        }
        byte[] win = bytes(file, pos, pos + CHUNK);
        while (win.length >= 16) {
            ByteBuffer v = le(win);
            for (int i = 0; i + 16 <= win.length; i++) {
                if (win[i] != 'P' || win[i + 1] != 'K' || win[i + 2] != 7 || win[i + 3] != 8) continue;
                long at = pos + i - e.data;
                boolean far = i + 24 <= win.length && v.getLong(i + 8) == at;
                if (!far && u32(v, i + 8) != at) continue;
                e.crc = v.getInt(i + 4); e.csize = at; e.usize = far ? v.getLong(i + 16) : u32(v, i + 12);
                return true;
            }
            if (win.length < CHUNK) break;
            pos += win.length - 23;
            if (progress != null) progress.at(0);
            win = bytes(file, pos, pos + CHUNK);
        }
        return false;
    }

    private static Problem damaged(Entry e) { return new Problem(Why.DAMAGED_AT, e.text); }

    private static long big(ByteBuffer z, int q) throws Problem {
        if (q + 8 > z.capacity()) throw new Problem(Why.DAMAGED);
        return u64(z, q);
    }

    // ---- Sizes. zipSize gives the size of the finished zip, to the byte.

    private static boolean huge(Entry e) { return e.usize >= M32 || e.csize >= M32; }
    private static int trailer(Entry e) { return e.locked && (e.flags & 8) != 0 ? (huge(e) ? 24 : 16) : 0; }
    private static long localSize(Entry e) { return 30L + e.name.length + e.lextra.length + (huge(e) ? 20 : 0) + e.csize + trailer(e); }
    private static long centralSize(Entry e, boolean far) {
        return 46L + e.name.length + e.extra.length + e.comment.length + (huge(e) || far ? 4 + (huge(e) ? 16 : 0) + (far ? 8 : 0) : 0);
    }
    private static long endSize(long count, boolean far, byte[] comment) { return 22 + comment.length + (count >= M16 || far ? 76 : 0); }

    static long zipSize(List<Entry> list, byte[] comment) {
        long l = 0, c = 0;
        for (Entry e : list) { c += centralSize(e, l >= M32); l += localSize(e); }
        return l + c + endSize(list.size(), l >= M32 || c >= M32, comment);
    }

    private static byte[] pieceNote(int i, int n, long total) { return utf8("zip-splitter piece " + (i + 1) + " of " + n + ", " + total + " bytes in all"); }

    private static byte[] howTo(String name, int n) {
        return utf8("\"" + name + "\" was too big for one zip, so it was cut into " + n + " pieces.\r\n\r\n"
                + "To put it back together, open Zip splitter, choose Open zips together and pick all the zips that hold its pieces.\r\n\r\n"
                + "Without the app, unpack all the pieces into one folder. Then either:\r\n"
                + "- open " + name + ".zip.001 with 7-Zip or another app that opens split archives, or\r\n"
                + "- on Windows, run:  copy /b \"" + name + ".zip.*\" \"" + name + ".zip\"\r\n"
                + "- on Mac or Linux, run:  cat \"" + name + "\".zip.* > \"" + name + ".zip\"\r\n");
    }

    private static final class Bin {
        final List<Entry> list = new ArrayList<>();
        long used;
    }

    /**
     * Decides what goes where. Every zip is smaller than limit, but for a file kept whole.
     * few: make as few zips as it can, else keep the zip's own order. whole: do not cut a file that is too big.
     */
    public static List<Part> plan(Archive zip, long limit, boolean few, boolean whole) throws Problem { return plan(zip, zip.entries, limit, few, whole); }
    public static List<Part> plan(Archive zip, List<Entry> entries, long limit, boolean few, boolean whole) throws Problem {
        room(200L * entries.size());
        List<List<Entry>> each = new ArrayList<>(entries.size());
        for (Entry e : entries) each.add(Collections.singletonList(e));
        return planTogether(zip, each, limit, few, whole);
    }

    /** The same for groups of files. Each group stays in one zip, unless it is too big for that. */
    static List<Part> planTogether(Archive zip, List<List<Entry>> groups, long limit, boolean few, boolean whole) throws Problem {
        long max = limit - 1;
        final boolean far = max >= M32;
        byte[] comment = zip.comment.length < limit / 20 ? zip.comment : NONE;
        List<Bin> todo = new ArrayList<>(groups.size());
        for (List<Entry> g : groups) {
            Bin b = new Bin();
            b.list.addAll(g);
            for (Entry e : g) b.used += localSize(e) + centralSize(e, far);
            todo.add(b);
        }
        if (few) {
            Collections.sort(todo, new Comparator<Bin>() { @Override public int compare(Bin a, Bin b) { return Long.compare(b.used, a.used); } });
        }
        List<Bin> bins = new ArrayList<>(), open = new ArrayList<>();
        List<Entry> over = new ArrayList<>();
        List<Part> parts = new ArrayList<>();
        for (Bin g : todo) {
            long c = g.used;
            int n = g.list.size();
            if (c > max - endSize(n, far, comment)) {
                if (n == 1) over.add(g.list.get(0)); else parts.addAll(plan(zip, g.list, limit, few, whole));
                continue;
            }
            Bin b = null;
            if (few) {
                for (Bin x : open) if (x.used + c <= max - endSize(x.list.size() + n, far, comment)) { b = x; break; }
            } else if (!bins.isEmpty()) {
                b = bins.get(bins.size() - 1);
                if (b.used + c > max - endSize(b.list.size() + n, far, comment)) b = null;
            }
            if (b == null) { b = new Bin(); bins.add(b); open.add(b); }
            b.list.addAll(g.list);
            b.used += c;
            if (few && max - endSize(b.list.size() + 1, far, comment) - b.used < 80) open.remove(b);
        }
        Comparator<Entry> own = new Comparator<Entry>() {
            @Override public int compare(Entry a, Entry b) { return Integer.compare(a.i, b.i); }
        };
        for (Bin b : bins) {
            Collections.sort(b.list, own);
            parts.add(part(b.list, comment));
        }
        Collections.sort(over, own);
        Set<String> taken = new HashSet<>();
        for (Entry e : over) {
            List<Entry> alone = Collections.singletonList(e);
            long full = zipSize(alone, NONE);
            if (whole) {
                Part p = new Part();
                p.kind = Kind.WHOLE; p.list = alone; p.size = full; p.first = e.i;
                parts.add(p);
                continue;
            }
            String base = plainName(e.text), name = base;
            for (int k = 2; !taken.add(name.toLowerCase(Locale.ROOT)); k++) name = base + " (" + k + ")";
            int nameLen = utf8(name + ".zip.0001").length;
            long spare = 30 + 46 + 2 * nameLen + 22 + 80, readme = 30 + 46 + 2 * utf8(readmeName(name)).length + howTo(name, 9999).length;
            long cap = max - spare, first = cap - readme;
            if (first < 1024) throw new Problem(Why.TOO_SMALL);
            long rest = Math.max(0, full - first), n = 1 + (rest + cap - 1) / cap;
            if (n > 9999) throw new Problem(Why.TOO_MANY);
            long from = 0;
            for (int i = 0; i < n; i++) {
                Part p = new Part();
                p.kind = Kind.PIECE; p.list = alone; p.entry = e; p.name = name; p.i = i; p.n = (int) n; p.whole = full; p.first = e.i;
                p.from = from; p.to = from = Math.min(full, from + (i == 0 ? first : cap));
                p.size = 22 + pieceNote(i, p.n, full).length + 76 + 2 * utf8(pieceName(p)).length + (p.to - p.from);
                if (i == 0) p.size += 76 + 2 * utf8(readmeName(name)).length + howTo(name, p.n).length;
                parts.add(p);
            }
        }
        Collections.sort(parts, new Comparator<Part>() { // stable, so the pieces of a file stay in order
            @Override public int compare(Part a, Part b) { return Integer.compare(a.first, b.first); }
        });
        return parts;
    }

    private static Part part(List<Entry> list, byte[] comment) {
        Part p = new Part();
        p.kind = Kind.ZIP; p.list = list; p.comment = comment; p.size = zipSize(list, comment); p.first = list.get(0).i;
        return p;
    }

    /** Makes two zips of one, about as big as each other. It has to hold more than one file. */
    static List<Part> halves(Part p) {
        long half = 0, used = 0;
        for (Entry e : p.list) half += localSize(e);
        half /= 2;
        int k = 1;
        for (used = localSize(p.list.get(0)); k < p.list.size() - 1 && used + localSize(p.list.get(k)) / 2 <= half; k++) used += localSize(p.list.get(k));
        return Arrays.asList(part(new ArrayList<>(p.list.subList(0, k)), p.comment), part(new ArrayList<>(p.list.subList(k, p.list.size())), p.comment));
    }

    /** The last part of a path, with no character that a phone or Windows refuses. */
    static String plainName(String path) {
        String[] s = path.split("[/\\\\]");
        String last = "";
        for (String x : s) if (!x.isEmpty()) last = x;
        last = last.replaceAll("[:*?\"<>|\\u0000-\\u001f]", "_");
        return last.isEmpty() ? "file" : last;
    }
    private static String readmeName(String name) { return "How to rejoin " + name + ".txt"; }
    static String pieceName(Part p) {
        int width = Math.max(3, String.valueOf(p.n).length());
        return p.name + ".zip." + String.format(Locale.ROOT, "%0" + width + "d", p.i + 1);
    }

    // ---- Writing. A layout is a list of byte arrays and of ranges in the source file.

    private static final class Seg {
        final byte[] b; final Source file; final long from, to; // file: null for the zip itself
        Seg(byte[] b) { this(b, null, 0, b.length); }
        Seg(byte[] b, Source file, long from, long to) { this.b = b; this.file = file; this.from = from; this.to = to; }
        long length() { return to - from; }
    }

    private static List<Seg> layout(List<Entry> list, byte[] comment) {
        List<Seg> out = new ArrayList<>();
        long at = 0;
        int count = list.size();
        room(300L * count);
        long[] starts = new long[count];
        for (int k = 0; k < count; k++) {
            Entry e = list.get(k);
            boolean z = huge(e);
            int tail = trailer(e), flags = tail > 0 ? e.flags : e.flags & ~8, x = e.lextra.length + (z ? 20 : 0);
            starts[k] = at;
            ByteBuffer v = le(30 + e.name.length + x);
            v.putInt(0x04034b50).putShort((short) need(e, z)).putShort((short) flags).putShort((short) e.method).putInt(e.time);
            v.putInt(tail > 0 ? 0 : e.crc).putInt((int) (z ? M32 : tail > 0 ? 0 : e.csize)).putInt((int) (z ? M32 : tail > 0 ? 0 : e.usize));
            v.putShort((short) e.name.length).putShort((short) x).put(e.name);
            if (z) v.putShort((short) 1).putShort((short) 16).putLong(tail > 0 ? 0 : e.usize).putLong(tail > 0 ? 0 : e.csize);
            v.put(e.lextra);
            out.add(new Seg(v.array()));
            if (e.csize > 0) out.add(new Seg(null, e.from, e.data, e.data + e.csize));
            if (tail > 0) {
                ByteBuffer t = le(tail);
                t.putInt(0x08074b50).putInt(e.crc);
                if (z) t.putLong(e.csize).putLong(e.usize); else t.putInt((int) e.csize).putInt((int) e.usize);
                out.add(new Seg(t.array()));
            }
            at += v.capacity() + e.csize + tail;
        }
        long cdAt = at;
        for (int k = 0; k < count; k++) {
            Entry e = list.get(k);
            boolean z = huge(e), far = starts[k] >= M32;
            int tail = trailer(e), flags = tail > 0 ? e.flags : e.flags & ~8, zl = z || far ? 4 + (z ? 16 : 0) + (far ? 8 : 0) : 0;
            ByteBuffer v = le(46 + e.name.length + zl + e.extra.length + e.comment.length);
            v.putInt(0x02014b50).putShort((short) e.made).putShort((short) need(e, z || far)).putShort((short) flags).putShort((short) e.method).putInt(e.time);
            v.putInt(e.crc).putInt((int) (z ? M32 : e.csize)).putInt((int) (z ? M32 : e.usize));
            v.putShort((short) e.name.length).putShort((short) (zl + e.extra.length)).putShort((short) e.comment.length).putShort((short) 0);
            v.putShort((short) e.attrs).putInt(e.ext).putInt((int) (far ? M32 : starts[k])).put(e.name);
            if (zl > 0) {
                v.putShort((short) 1).putShort((short) (zl - 4));
                if (z) v.putLong(e.usize).putLong(e.csize);
                if (far) v.putLong(starts[k]);
            }
            v.put(e.extra).put(e.comment);
            out.add(new Seg(v.array()));
            at += v.capacity();
        }
        long cdLen = at - cdAt;
        if (count >= M16 || cdAt >= M32 || cdLen >= M32) {
            ByteBuffer v = le(76);
            v.putInt(0x06064b50).putLong(44).putShort((short) 45).putShort((short) 45).putInt(0).putInt(0).putLong(count).putLong(count).putLong(cdLen).putLong(cdAt);
            v.putInt(0x07064b50).putInt(0).putLong(at).putInt(1);
            out.add(new Seg(v.array()));
        }
        ByteBuffer v = le(22 + comment.length);
        v.putInt(0x06054b50).putInt(0).putShort((short) Math.min(count, M16)).putShort((short) Math.min(count, M16));
        v.putInt((int) Math.min(cdLen, M32)).putInt((int) Math.min(cdAt, M32)).putShort((short) comment.length).put(comment);
        out.add(new Seg(v.array()));
        return out;
    }

    private static int need(Entry e, boolean z64) { return z64 ? Math.max(e.need & 255, 45) | (e.need & 0xFF00) : e.need; }

    /** The bytes [from, to) of a layout, as a layout. */
    private static List<Seg> cut(List<Seg> segs, long from, long to) {
        List<Seg> out = new ArrayList<>();
        long at = 0;
        for (Seg s : segs) {
            long a = Math.max(from - at, 0), b = Math.min(to - at, s.length());
            if (a < b) out.add(new Seg(s.b, s.file, s.from + a, s.from + b));
            at += s.length();
        }
        return out;
    }

    /** Copies segments to an output, with one small buffer for the whole job. */
    private static final class Copier {
        final Source file; final Progress progress; final double total;
        final byte[] buf = new byte[CHUNK];
        Source bufOf; long bufAt = 0; int bufLen = 0; // what the buffer holds
        double done = 0;
        Copier(Source file, Progress progress, double total) { this.file = file; this.progress = progress; this.total = Math.max(1, total); }

        void copy(List<Seg> segs, OutputStream out, CRC32 crc) throws IOException {
            for (Seg s : segs) {
                if (s.b != null) { give(s.b, (int) s.from, (int) s.length(), out, crc); continue; }
                long pos = s.from;
                Source of = s.file == null ? file : s.file;
                if (of != bufOf) { bufOf = of; bufLen = 0; }
                while (pos < s.to) {
                    if (pos < bufAt || pos >= bufAt + bufLen) {
                        long left = of.size() - pos; // read on past this file: small files lie side by side
                        int want = (int) Math.min(buf.length, Math.max(left, 0));
                        bufLen = fill(of, pos, buf, want);
                        bufAt = pos;
                        if (bufLen <= 0) { bufLen = 0; throw new Problem(Why.WENT_AWAY); }
                        tell();
                    }
                    int o = (int) (pos - bufAt), n = (int) Math.min(bufLen - o, s.to - pos);
                    give(buf, o, n, out, crc);
                    pos += n;
                }
            }
        }
        private void give(byte[] b, int o, int n, OutputStream out, CRC32 crc) throws IOException {
            if (crc != null) crc.update(b, o, n);
            if (out != null) { out.write(b, o, n); done += n; }
        }
        void tell() throws IOException { if (progress != null) progress.at(Math.min(1, done / total)); }
    }

    /** The unpacked bytes of a file in the zip, or null when this can't unpack it or it is damaged. */
    static byte[] content(Source f, Entry e) throws IOException {
        if (e.locked || e.usize > 1 << 28 || e.csize > 1 << 28 || e.method != 0 && e.method != 8) return null;
        room(e.usize);
        byte[] b = new byte[(int) e.usize];
        if (e.method == 0) {
            if (e.csize != e.usize || fill(f, e.data, b, b.length) < b.length) return null;
        } else {
            Inflater z = new Inflater(true);
            byte[] in = new byte[1 << 16];
            long at = e.data, end = Math.min(e.data + e.csize, f.size());
            try {
                for (int n = 0; n < b.length; ) {
                    int k = z.inflate(b, n, b.length - n);
                    n += k;
                    if (k > 0) continue;
                    if (!z.needsInput() || at >= end) return null;
                    int got = fill(f, at, in, (int) Math.min(in.length, end - at));
                    if (got <= 0) return null;
                    at += got;
                    z.setInput(in, 0, got);
                }
            } catch (DataFormatException bad) {
                return null;
            } finally {
                z.end();
            }
        }
        CRC32 c = new CRC32();
        c.update(b, 0, b.length);
        return (int) c.getValue() == e.crc ? b : null;
    }

    /** The same file with other bytes, which are at a place in another source. Its date and place in the zip stay, and its name if there is no new one. */
    static Entry instead(Entry e, Source from, long at, byte[] b, String name) {
        CRC32 c = new CRC32();
        c.update(b, 0, b.length);
        Entry n = new Entry();
        n.i = e.i; n.name = e.name; n.text = e.text; n.extra = e.extra; n.lextra = e.lextra; n.comment = e.comment;
        n.made = e.made; n.need = e.need; n.time = e.time; n.attrs = e.attrs; n.ext = e.ext;
        n.flags = e.flags & 0x800; n.method = 0; n.crc = (int) c.getValue(); n.usize = n.csize = b.length;
        n.from = from; n.data = at;
        if (name != null) {
            n.text = name; n.name = utf8(name); n.flags = 0x800;
            n.extra = nameless(e.extra); n.lextra = nameless(e.lextra);
        }
        return n;
    }

    /** An extra field with no second name in it. */
    private static byte[] nameless(byte[] x) {
        ByteBuffer v = le(x), keep = le(x.length);
        for (int o = 0; o + 4 <= x.length && o + 4 + u16(v, o + 2) <= x.length; o += 4 + u16(v, o + 2)) if (u16(v, o) != 0x7075) keep.put(x, o, 4 + u16(v, o + 2));
        return Arrays.copyOf(keep.array(), keep.position());
    }

    private static Entry stored(String name, int crc, long size) {
        Entry e = new Entry();
        e.name = utf8(name); e.text = name; e.flags = 0x800; e.usize = e.csize = size; e.crc = crc; e.made = e.need = 20;
        e.extra = e.lextra = e.comment = NONE;
        Calendar c = Calendar.getInstance();
        e.time = (c.get(Calendar.YEAR) - 1980) << 25 | (c.get(Calendar.MONTH) + 1) << 21 | c.get(Calendar.DAY_OF_MONTH) << 16
                | c.get(Calendar.HOUR_OF_DAY) << 11 | c.get(Calendar.MINUTE) << 5 | c.get(Calendar.SECOND) >> 1;
        return e;
    }

    /** Writes one part. The output gets exactly part.size bytes. */
    public static void write(Source file, Part p, OutputStream out, Progress progress) throws IOException {
        Copier copier = new Copier(file, progress, p.size);
        if (p.kind != Kind.PIECE) {
            copier.copy(layout(p.list, p.comment), out, null);
        } else {
            List<Seg> inner = cut(layout(p.list, NONE), p.from, p.to);
            CRC32 crc = new CRC32();
            copier.copy(inner, null, crc);
            List<Entry> list = new ArrayList<>();
            list.add(stored(pieceName(p), (int) crc.getValue(), p.to - p.from));
            List<Seg> note = null;
            if (p.i == 0) {
                byte[] t = howTo(p.name, p.n);
                CRC32 c = new CRC32();
                c.update(t, 0, t.length);
                list.add(stored(readmeName(p.name), (int) c.getValue(), t.length));
                note = Collections.singletonList(new Seg(t));
            }
            // Lay it out with stand-in ranges, then put the real bytes where the ranges are.
            List<Seg> all = new ArrayList<>();
            boolean seen = false;
            for (Seg s : layout(list, pieceNote(p.i, p.n, p.whole))) {
                if (s.b != null) all.add(s);
                else { all.addAll(seen ? note : inner); seen = true; }
            }
            copier.copy(all, out, null);
        }
        if (progress != null) progress.at(1);
    }

    /** Opens a finished zip again and compares it with its plan. */
    public static void check(Source done, Part p) throws IOException {
        boolean ok = done.size() == p.size;
        if (ok) {
            Archive back = read(done, null);
            if (p.kind != Kind.PIECE) {
                ok = back.entries.size() == p.list.size();
                for (int i = 0; ok && i < p.list.size(); i++) {
                    Entry a = back.entries.get(i), b = p.list.get(i);
                    ok = a.crc == b.crc && a.csize == b.csize && a.usize == b.usize && Arrays.equals(a.name, b.name);
                }
            } else ok = back.entries.size() == (p.i == 0 ? 2 : 1) && back.entries.get(0).csize == p.to - p.from;
        }
        if (!ok) throw new Problem(Why.CHECK_FAILED);
    }

    // ---- Opening

    private static final Pattern NOTE = Pattern.compile("^zip-splitter piece (\\d{1,5}) of (\\d{1,5}), (\\d{1,17}) bytes");

    /** For a zip that holds a piece of a cut file: its place from 1, how many there are, and the bytes in all. Else null. */
    static long[] piece(Archive z) {
        Matcher m = NOTE.matcher(decode(z.comment));
        if (!m.find() || z.entries.isEmpty()) return null;
        long i = Long.parseLong(m.group(1)), n = Long.parseLong(m.group(2));
        return i < 1 || i > n || n > 9999 ? null : new long[] {i, n, Long.parseLong(m.group(3))};
    }

    /** Several stored files read as one. In the right order, the pieces of a cut file are a zip with that file in it. */
    static Source chain(List<? extends Source> files, List<Entry> pieces) {
        long[] at = new long[pieces.size()], len = new long[at.length];
        for (int i = 0; i < at.length; i++) { at[i] = pieces.get(i).data; len[i] = pieces.get(i).csize; }
        return chain(files, at, len);
    }

    /** Several whole files read as one. */
    static Source chain(List<? extends Source> files) throws IOException {
        long[] len = new long[files.size()];
        for (int i = 0; i < len.length; i++) len[i] = files.get(i).size();
        return chain(files, new long[len.length], len);
    }

    private static Source chain(final List<? extends Source> files, final long[] at, final long[] len) {
        final long[] end = new long[len.length];
        long all = 0;
        for (int i = 0; i < end.length; i++) end[i] = all += len[i];
        final long size = all;
        return new Source() {
            @Override public long size() { return size; }
            @Override public int read(long pos, byte[] b, int off, int n) throws IOException {
                if (pos >= size) return -1;
                int i = 0;
                while (end[i] <= pos) i++;
                return files.get(i).read(at[i] + len[i] - (end[i] - pos), b, off, (int) Math.min(n, end[i] - pos));
            }
        };
    }

    static boolean opens(Entry e) { return !e.locked && (e.method == 0 && e.csize == e.usize || e.method == 8); }

    /** Unpacks one file, and checks that it is whole. */
    static void unpack(Source f, Entry e, OutputStream out, Progress progress) throws IOException { unpack(f, e, out, progress, null); }

    /** password: for a locked file, else null. */
    static void unpack(Source f, Entry e, OutputStream out, Progress progress, String password) throws IOException {
        Lock.Open lock = null;
        if (e.locked) {
            lock = Lock.open(f, e, password);
            if (lock == null) throw new Problem(Why.WRONG_PASSWORD, e.text);
        }
        int method = lock == null ? e.method : lock.method;
        CRC32 crc = new CRC32();
        byte[] in = new byte[1 << 16], b = method == 0 ? in : new byte[1 << 17];
        long pos = lock == null ? e.data : lock.pos, end = lock == null ? e.data + e.csize : lock.end, done = 0;
        Inflater z = method == 0 ? null : new Inflater(true);
        try {
            while (done < e.usize) {
                if (progress != null) progress.at((double) done / e.usize);
                int n;
                if (z == null || z.needsInput()) {
                    n = pos >= end ? 0 : fill(f, pos, in, (int) Math.min(in.length, end - pos));
                    if (n <= 0) throw new Problem(Why.DAMAGED_AT, e.text);
                    pos += n;
                    if (lock != null) lock.clear(in, n);
                    if (z != null) z.setInput(in, 0, n);
                } else n = 0;
                if (z != null) {
                    n = z.inflate(b);
                    if (n == 0 && (z.finished() || z.needsDictionary())) throw new Problem(Why.DAMAGED_AT, e.text);
                }
                if (done + n > e.usize) throw new Problem(Why.DAMAGED_AT, e.text);
                crc.update(b, 0, n);
                out.write(b, 0, n);
                done += n;
            }
        } catch (DataFormatException bad) {
            throw new Problem(Why.DAMAGED_AT, e.text);
        } finally {
            if (z != null) z.end();
        }
        if (lock != null) { // AES's tag is over all its bytes, also those that unpacking didn't need
            while (pos < end) {
                int n = fill(f, pos, in, (int) Math.min(in.length, end - pos));
                if (n <= 0) throw new Problem(Why.DAMAGED_AT, e.text);
                pos += n;
                lock.clear(in, n);
            }
            if (!lock.sound(f)) throw new Problem(Why.DAMAGED_AT, e.text);
            if (!lock.crc) return;
        }
        if ((int) crc.getValue() != e.crc) throw new Problem(Why.DAMAGED_AT, e.text);
    }
}

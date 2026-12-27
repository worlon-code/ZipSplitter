package app.zipsplitter;

import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

import javax.crypto.Mac;

/**
 * Makes a new zip from files, with or without a password. The files are read once, from start to end, so their sizes
 * go after their bytes. It uses no Android code.
 */
final class Pack {
    private Pack() {}

    static final int NO_LOCK = 0, STRONG = 1, WEAK = 2;
    private static final long M32 = 0xFFFFFFFFL, BIG = 0xF0000000L;

    interface Input { InputStream open() throws IOException; }

    static final class Item {
        final String name;   // with its folders, such as "Trip/a.jpg". A folder's ends in a slash
        final long size;     // -1 when nothing tells
        final long time;     // in milliseconds, or 0 for now
        final Input input;   // null for a folder
        Item(String name, long size, long time, Input input) { this.name = name; this.size = size; this.time = time; this.input = input; }
    }

    /** A name that no other has, since phones don't tell a.txt from A.txt. It is added to the set. */
    static String unique(Set<String> taken, String name) {
        String stem = name, end = "";
        int dot = name.lastIndexOf('.');
        if (dot > name.lastIndexOf('/') + 1) { stem = name.substring(0, dot); end = name.substring(dot); }
        String s = name;
        for (int k = 2; !taken.add(s.toLowerCase(Locale.ROOT)); k++) s = stem + " (" + k + ")" + end;
        return s;
    }

    private static final class Count extends FilterOutputStream {
        long at;
        Count(OutputStream out) { super(out); }
        @Override public void write(int b) throws IOException { out.write(b); at++; }
        @Override public void write(byte[] b, int o, int n) throws IOException { out.write(b, o, n); at += n; }
    }

    private static ByteBuffer le(int n) { return ByteBuffer.allocate(n).order(ByteOrder.LITTLE_ENDIAN); }

    private static int dos(long time) {
        Calendar c = Calendar.getInstance();
        if (time > 0) c.setTimeInMillis(time);
        if (c.get(Calendar.YEAR) < 1980) return 1 << 21 | 1 << 16;
        return (c.get(Calendar.YEAR) - 1980) << 25 | (c.get(Calendar.MONTH) + 1) << 21 | c.get(Calendar.DAY_OF_MONTH) << 16
                | c.get(Calendar.HOUR_OF_DAY) << 11 | c.get(Calendar.MINUTE) << 5 | c.get(Calendar.SECOND) >> 1;
    }

    /** level: Deflater's, from 0 for no shrinking to 9. total: the bytes of all files, for the progress. */
    static void write(List<Item> items, OutputStream to, String password, int lock, int level, long total, Zip.Progress progress) throws IOException {
        if (password == null || password.isEmpty()) lock = NO_LOCK;
        Count out = new Count(to);
        ByteArrayOutputStream list = new ByteArrayOutputStream();
        Deflater z = new Deflater(level, true);
        byte[] in = new byte[1 << 16], packed = new byte[1 << 16];
        long done = 0;
        try {
            for (Item it : items) {
                boolean folder = it.input == null, locked = !folder && lock != NO_LOCK, aes = locked && lock == STRONG;
                boolean big = !folder && (it.size < 0 || it.size >= BIG);
                byte[] name = it.name.getBytes(StandardCharsets.UTF_8);
                if (name.length > 0xFFFF) throw new IOException("A name is too long");
                int time = dos(it.time), flags = 0x800 | (folder ? 0 : 8) | (locked ? 1 : 0);
                int method = folder ? 0 : aes ? Lock.AES : 8, need = aes ? 51 : big ? 45 : 20;
                byte[] extra = new byte[0];
                if (aes) extra = le(11).putShort((short) 0x9901).putShort((short) 7).putShort((short) 2).put((byte) 'A').put((byte) 'E').put((byte) 3).putShort((short) 8).array();
                long start = out.at, sizeField = big ? M32 : 0;
                int zl = big ? 20 : 0;
                ByteBuffer h = le(30 + name.length + zl + extra.length);
                h.putInt(0x04034b50).putShort((short) need).putShort((short) flags).putShort((short) method).putInt(time);
                h.putInt(0).putInt((int) sizeField).putInt((int) sizeField).putShort((short) name.length).putShort((short) (zl + extra.length)).put(name);
                if (big) h.putShort((short) 1).putShort((short) 16).putLong(0).putLong(0);
                h.put(extra);
                out.write(h.array());

                long from = out.at, size = 0;
                CRC32 crc = new CRC32();
                if (!folder) {
                    Lock.Ctr ctr = null;
                    Lock.Old old = null;
                    Mac mac = null;
                    if (aes) {
                        byte[] salt = Lock.random(16);
                        byte[][] keys = Lock.derive(password.getBytes(StandardCharsets.UTF_8), salt, 32);
                        ctr = new Lock.Ctr(keys[0]);
                        mac = Lock.mac(keys[1]);
                        out.write(salt);
                        out.write(keys[2]);
                    } else if (locked) {
                        old = new Lock.Old(password.getBytes(StandardCharsets.UTF_8));
                        byte[] head = Lock.random(12);
                        head[11] = (byte) (time >>> 8);
                        old.encrypt(head, head.length);
                        out.write(head);
                    }
                    z.reset();
                    try (InputStream data = it.input.open()) {
                        for (boolean more = true; more || !z.finished(); ) {
                            if (more && z.needsInput()) {
                                int n = data.read(in);
                                if (n < 0) { more = false; z.finish(); }
                                else if (n > 0) {
                                    crc.update(in, 0, n);
                                    z.setInput(in, 0, n);
                                    size += n;
                                    done += n;
                                    if (progress != null) progress.at(Math.min(1, (double) done / Math.max(1, total)));
                                }
                            }
                            int got = z.deflate(packed);
                            if (got == 0) continue;
                            if (ctr != null) { ctr.run(packed, got); mac.update(packed, 0, got); }
                            if (old != null) old.encrypt(packed, got);
                            out.write(packed, 0, got);
                        }
                    }
                    if (mac != null) out.write(mac.doFinal(), 0, 10);
                }
                long csize = out.at - from;
                if (!big && (size >= M32 || csize >= M32)) throw new IOException("A file grew while it was read");
                int sum = folder || aes ? 0 : (int) crc.getValue(); // AE-2 keeps no checksum, which could tell about the file
                if (!folder) {
                    ByteBuffer t = le(big ? 24 : 16).putInt(0x08074b50).putInt(sum);
                    if (big) t.putLong(csize).putLong(size); else t.putInt((int) csize).putInt((int) size);
                    out.write(t.array());
                }

                boolean wide = size >= M32 || csize >= M32, far = start >= M32;
                int cl = wide || far ? 4 + (wide ? 16 : 0) + (far ? 8 : 0) : 0;
                ByteBuffer c = le(46 + name.length + cl + extra.length);
                c.putInt(0x02014b50).putShort((short) Math.max(need, 20)).putShort((short) (wide || far ? Math.max(need, 45) : need));
                c.putShort((short) flags).putShort((short) method).putInt(time).putInt(sum);
                c.putInt((int) (wide ? M32 : csize)).putInt((int) (wide ? M32 : size)).putShort((short) name.length).putShort((short) (cl + extra.length));
                c.putShort((short) 0).putShort((short) 0).putShort((short) 0).putInt(folder ? 0x10 : 0).putInt((int) (far ? M32 : start)).put(name);
                if (cl > 0) {
                    c.putShort((short) 1).putShort((short) (cl - 4));
                    if (wide) c.putLong(size).putLong(csize);
                    if (far) c.putLong(start);
                }
                c.put(extra);
                list.write(c.array());
                Zip.room(0);
            }
        } finally {
            z.end();
        }
        long at = out.at, len = list.size(), count = items.size();
        list.writeTo(out);
        if (count >= 0xFFFF || at >= M32 || len >= M32) {
            long end = out.at;
            ByteBuffer v = le(76);
            v.putInt(0x06064b50).putLong(44).putShort((short) 45).putShort((short) 45).putInt(0).putInt(0).putLong(count).putLong(count).putLong(len).putLong(at);
            v.putInt(0x07064b50).putInt(0).putLong(end).putInt(1);
            out.write(v.array());
        }
        ByteBuffer v = le(22);
        v.putInt(0x06054b50).putInt(0).putShort((short) Math.min(count, 0xFFFF)).putShort((short) Math.min(count, 0xFFFF));
        v.putInt((int) Math.min(len, M32)).putInt((int) Math.min(at, M32)).putShort((short) 0);
        out.write(v.array());
        out.flush();
    }
}

package app.zipsplitter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The two common ways to put a password on a file in a zip: WinZip's AES, and the old ZipCrypto. It uses no Android code.
 * PKWARE's "strong encryption" is neither, and stays closed.
 */
final class Lock {
    private Lock() {}

    static final int AES = 99; // the method of a file that AES locks; the real one is in its extra field
    private static final int ROUNDS = 1000, TAG = 10, HEADER = 12;

    /** What AES's extra field says. */
    static final class Kind {
        final int version, strength, method;
        private Kind(int version, int strength, int method) { this.version = version; this.strength = strength; this.method = method; }
        int salt() { return 4 + 4 * strength; }
    }

    private static Kind aes(Zip.Entry e) {
        byte[] x = e.extra;
        for (int o = 0; o + 4 <= x.length; ) {
            int id = u16(x, o), len = u16(x, o + 2);
            if (o + 4 + len > x.length) break;
            if (id == 0x9901 && len >= 7) return new Kind(u16(x, o + 4), x[o + 8] & 255, u16(x, o + 9));
            o += 4 + len;
        }
        return null;
    }

    private static int u16(byte[] b, int o) { return b[o] & 255 | (b[o + 1] & 255) << 8; }

    /** Whether a password can open this file. */
    static boolean can(Zip.Entry e) {
        if (!e.locked || (e.flags & 0x40) != 0) return false;
        if (e.method == AES) {
            Kind k = aes(e);
            return k != null && k.strength >= 1 && k.strength <= 3 && (k.method == 0 || k.method == 8) && e.csize >= k.salt() + 2 + TAG;
        }
        return e.method == 0 && e.csize == e.usize + HEADER || e.method == 8 && e.csize >= HEADER;
    }

    /** One locked file, opened with a password: where its bytes are, and what turns them back. */
    static final class Open {
        long pos, end;        // the locked bytes, with no header and no tag
        int method;           // how they are packed
        boolean crc = true;   // whether the zip keeps a checksum of the file. AE-2 doesn't, and has only its tag
        private Ctr ctr;
        private Mac mac;
        private Old old;

        /** Turns the next bytes back, in place. */
        void clear(byte[] b, int n) throws IOException {
            if (old != null) old.decrypt(b, n);
            else {
                mac.update(b, 0, n);
                ctr.run(b, n);
            }
        }

        /** After all bytes: whether they are what was locked. */
        boolean sound(Zip.Source f) throws IOException {
            if (mac == null) return true;
            byte[] tag = new byte[TAG];
            return Zip.fill(f, end, tag, TAG) == TAG && MessageDigest.isEqual(tag, Arrays.copyOf(mac.doFinal(), TAG));
        }
    }

    /**
     * The quick look: whether this password may open the file. For AES it works out only the block of PBKDF2 that holds
     * the 2 check bytes, so it costs a quarter or a half of opening, which matters with thousands of files.
     */
    static boolean fits(Zip.Source f, Zip.Entry e, String password) throws IOException {
        if (password == null || password.isEmpty() || !can(e)) return false;
        if (e.method != AES) return open(f, e, password) != null;
        Kind k = aes(e);
        byte[] head = new byte[k.salt() + 2];
        if (Zip.fill(f, e.data, head, head.length) < head.length) return false;
        int at = 2 * (8 + 8 * k.strength);
        byte[] b = block(mac(password.getBytes(StandardCharsets.UTF_8)), Arrays.copyOf(head, k.salt()), at / 20 + 1);
        return b[at % 20] == head[k.salt()] && b[at % 20 + 1] == head[k.salt() + 1];
    }

    /**
     * Null when the password is wrong. A yes isn't proof: of wrong passwords, 1 in 256 passes the old lock's check and 1 in
     * 65,536 passes AES's. Only unpacking the whole file proves it.
     */
    static Open open(Zip.Source f, Zip.Entry e, String password) throws IOException {
        if (password == null || password.isEmpty() || !can(e)) return null;
        Open o = new Open();
        byte[] pw = password.getBytes(StandardCharsets.UTF_8);
        if (e.method == AES) {
            Kind k = aes(e);
            byte[] head = new byte[k.salt() + 2];
            if (Zip.fill(f, e.data, head, head.length) < head.length) return null;
            byte[][] keys = derive(pw, Arrays.copyOf(head, k.salt()), 8 + 8 * k.strength);
            if (keys[2][0] != head[k.salt()] || keys[2][1] != head[k.salt() + 1]) return null;
            o.pos = e.data + head.length;
            o.end = e.data + e.csize - TAG;
            o.method = k.method;
            o.crc = k.version != 2;
            o.ctr = new Ctr(keys[0]);
            o.mac = mac(keys[1]);
        } else {
            byte[] head = new byte[HEADER];
            if (Zip.fill(f, e.data, head, HEADER) < HEADER) return null;
            o.old = new Old(pw);
            o.old.decrypt(head, HEADER);
            // With the length after the file, the check byte comes from the time, because the checksum wasn't known yet.
            int want = (e.flags & 8) != 0 ? e.time >>> 8 & 255 : e.crc >>> 24;
            if ((head[HEADER - 1] & 255) != want) return null;
            o.pos = e.data + HEADER;
            o.end = e.data + e.csize;
            o.method = e.method;
        }
        return o;
    }

    static Mac mac(byte[] key) {
        try {
            Mac m = Mac.getInstance("HmacSHA1");
            m.init(new SecretKeySpec(key, "HmacSHA1"));
            return m;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** PBKDF2 with HMAC-SHA1, over the password's bytes: {the file's key, the tag's key, 2 bytes to check the password}. */
    static byte[][] derive(byte[] password, byte[] salt, int len) {
        Mac m = mac(password);
        byte[] out = new byte[2 * len + 2];
        for (int block = 1, at = 0; at < out.length; block++) {
            byte[] t = block(m, salt, block);
            int n = Math.min(t.length, out.length - at);
            System.arraycopy(t, 0, out, at, n);
            at += n;
        }
        return new byte[][] {Arrays.copyOf(out, len), Arrays.copyOfRange(out, len, 2 * len), Arrays.copyOfRange(out, 2 * len, out.length)};
    }

    private static byte[] block(Mac m, byte[] salt, int number) {
        m.update(salt);
        m.update(new byte[] {0, 0, 0, (byte) number});
        byte[] u = m.doFinal(), t = u.clone();
        for (int i = 1; i < ROUNDS; i++) {
            u = m.doFinal(u);
            for (int k = 0; k < t.length; k++) t[k] ^= u[k];
        }
        return t;
    }

    static byte[] random(int n) {
        byte[] b = new byte[n];
        new SecureRandom().nextBytes(b);
        return b;
    }

    /** AES in counter mode as WinZip does it: the counter is little-endian and starts at 1, so Java's own mode doesn't fit. */
    static final class Ctr {
        private final Cipher aes;
        private final byte[] counter = new byte[16], plain = new byte[4096], stream = new byte[4096 + 32];
        private int at = 4096;

        Ctr(byte[] key) {
            try {
                aes = Cipher.getInstance("AES/ECB/NoPadding");
                aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
        }

        /** Locks or unlocks the next bytes, in place. */
        void run(byte[] b, int n) {
            for (int i = 0; i < n; i++) {
                if (at == plain.length) more();
                b[i] ^= stream[at++];
            }
        }

        private void more() {
            for (int o = 0; o < plain.length; o += 16) {
                for (int i = 0; i < 16 && ++counter[i] == 0; i++) { /* carry */ }
                System.arraycopy(counter, 0, plain, o, 16);
            }
            try {
                if (aes.doFinal(plain, 0, plain.length, stream, 0) != plain.length) throw new IllegalStateException("AES");
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
            at = 0;
        }
    }

    /** The old ZipCrypto. It is weak, but opens almost anywhere. */
    static final class Old {
        private static final int[] TABLE = new int[256];
        static {
            for (int i = 0; i < 256; i++) {
                int c = i;
                for (int k = 0; k < 8; k++) c = (c & 1) != 0 ? 0xEDB88320 ^ c >>> 1 : c >>> 1;
                TABLE[i] = c;
            }
        }
        private int a = 0x12345678, b = 0x23456789, c = 0x34567890;

        Old(byte[] password) { for (byte x : password) turn(x); }

        private void turn(int x) {
            a = TABLE[(a ^ x) & 255] ^ a >>> 8;
            b = (b + (a & 255)) * 134775813 + 1;
            c = TABLE[(c ^ b >>> 24) & 255] ^ c >>> 8;
        }

        private int pad() { int t = c & 0xFFFF | 2; return t * (t ^ 1) >>> 8 & 255; }

        void decrypt(byte[] d, int n) {
            for (int i = 0; i < n; i++) { d[i] ^= pad(); turn(d[i]); }
        }

        void encrypt(byte[] d, int n) {
            for (int i = 0; i < n; i++) { int plain = d[i]; d[i] ^= pad(); turn(plain); }
        }
    }
}

package app.zipsplitter;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** Passwords and new zips. The two zips below were made by 7-Zip with the password secret123. */
public class LockTest {
    private static final String AES = "UEsDBDMAAQBjAC9/m10AAAAAHAAAAAAAAAAJAAsAZW1wdHkudHh0AZkHAAIAQUUDAADUtgnG5RMpqblxmp184md0xw+EMbrrfWqZR2w4UEsDBDMAAQBjAC9/m10AAAAAQwAAAOABAAAJAAsAaGVsbG8udHh0AZkHAAIAQUUDCACFs9Zsf2f+ZOUn54hQy1iMTnkkSmS+66FBHZO3WFMOcMjj4sj+NX2nSfV4mJDLDOH02sFw22XKX5gc8lBk3rC+IM0yUEsDBDMAAQBjAC9/m10AAAAAJgAAAAoAAAAIAAsAdGlueS5iaW4BmQcAAgBBRQMAADmavEMj1G74Fx4i+uUJkLAxup4zR6EyhkA5ADQCHukDD7kwnUFwUEsBAj8AMwABAGMAL3+bXQAAAAAcAAAAAAAAAAkALwAAAAAAAAAgAAAAAAAAAGVtcHR5LnR4dAoAIAAAAAAAAQAYAIDfn9/sld0BAAAAAAAAAAAAAAAAAAAAAAGZBwACAEFFAwAAUEsBAj8AMwABAGMAL3+bXQAAAABDAAAA4AEAAAkALwAAAAAAAAAgAAAATgAAAGhlbGxvLnR4dAoAIAAAAAAAAQAYAAAVXeDsld0BAAAAAAAAAAAAAAAAAAAAAAGZBwACAEFFAwgAUEsBAj8AMwABAGMAL3+bXQAAAAAmAAAACgAAAAgALwAAAAAAAAAgAAAAwwAAAHRpbnkuYmluCgAgAAAAAAABABgAABVd4OyV3QEAAAAAAAAAAAAAAAAAAAAAAZkHAAIAQUUDAABQSwUGAAAAAAMAAwAxAQAAGgEAAAAA";
    private static final String OLD = "UEsDBBQAAQAAAC9/m10AAAAADAAAAAAAAAAJAAAAZW1wdHkudHh0onstW/Um8DHSVnK5UEsDBBQAAQAIAC9/m10qp26aMwAAAOABAAAJAAAAaGVsbG8udHh0vxeB37pB/7D9lNjC+17bqg8zIcyiJu5Rw+pRkqksZQBWci0p62Wt5LV1UowsTs7olA1LUEsDBBQAAQAAAC9/m11G12xFFgAAAAoAAAAIAAAAdGlueS5iaW5RxBXopkDBNO4+zDwaXQDcJwSrst0GUEsBAj8AFAABAAAAL3+bXQAAAAAMAAAAAAAAAAkAJAAAAAAAAAAgAAAAAAAAAGVtcHR5LnR4dAoAIAAAAAAAAQAYAIDfn9/sld0BAAAAAAAAAAAAAAAAAAAAAFBLAQI/ABQAAQAIAC9/m10qp26aMwAAAOABAAAJACQAAAAAAAAAIAAAADMAAABoZWxsby50eHQKACAAAAAAAAEAGAAAFV3g7JXdAQAAAAAAAAAAAAAAAAAAAABQSwECPwAUAAEAAAAvf5tdRtdsRRYAAAAKAAAACAAkAAAAAAAAACAAAACNAAAAdGlueS5iaW4KACAAAAAAAAEAGAAAFV3g7JXdAQAAAAAAAAAAAAAAAAAAAABQSwUGAAAAAAMAAwAQAQAAyQAAAAAA";

    private static Zip.Source source(final byte[] b) {
        return new Zip.Source() {
            @Override public long size() { return b.length; }
            @Override public int read(long pos, byte[] d, int off, int len) {
                if (pos >= b.length) return -1;
                int n = (int) Math.min(len, b.length - pos);
                System.arraycopy(b, (int) pos, d, off, n);
                return n;
            }
        };
    }

    private static byte[] hello() {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < 20; i++) s.append("hello from another tool\n");
        return s.toString().getBytes();
    }

    private static Map<String, byte[]> theirs() {
        Map<String, byte[]> m = new LinkedHashMap<>();
        m.put("empty.txt", new byte[0]);
        m.put("hello.txt", hello());
        m.put("tiny.bin", new byte[] {0, 1, 2, 3, 4, 5, 6, 7, 8, 9});
        return m;
    }

    private static byte[] unpack(Zip.Source f, Zip.Entry e, String password) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Zip.unpack(f, e, out, null, password);
        return out.toByteArray();
    }

    private static void opens(byte[] zip, Map<String, byte[]> want, String password) throws IOException {
        Zip.Source f = source(zip);
        Zip.Archive z = Zip.read(f, null);
        assertEquals(want.size(), z.entries.size());
        for (Zip.Entry e : z.entries) {
            if (e.folder) continue;
            assertTrue(e.text, Lock.can(e));
            assertArrayEquals(e.text, want.get(e.text), unpack(f, e, password));
        }
    }

    private static void refuses(byte[] zip, String password) throws IOException {
        Zip.Source f = source(zip);
        for (Zip.Entry e : Zip.read(f, null).entries) {
            if (e.folder || e.usize == 0) continue;
            try { unpack(f, e, password); fail(e.text); } catch (Zip.Problem p) { assertTrue(p.why == Zip.Why.WRONG_PASSWORD || p.why == Zip.Why.DAMAGED_AT); }
        }
    }

    @Test public void opensWhatAnotherToolLockedWithAes() throws IOException {
        byte[] zip = Base64.getDecoder().decode(AES);
        opens(zip, theirs(), "secret123");
        refuses(zip, "secret124");
        refuses(zip, "");
        refuses(zip, null);
    }

    @Test public void opensWhatAnotherToolLockedTheOldWay() throws IOException {
        byte[] zip = Base64.getDecoder().decode(OLD);
        opens(zip, theirs(), "secret123");
        refuses(zip, "nope");
    }

    @Test public void seesAChangedByte() throws IOException {
        for (String s : new String[] {AES, OLD}) {
            byte[] zip = Base64.getDecoder().decode(s);
            Zip.Archive z = Zip.read(source(zip), null);
            Zip.Entry e = z.entries.get(1);
            zip[(int) (e.data + e.csize - 12)] ^= 1;
            try { unpack(source(zip), e, "secret123"); fail(); } catch (Zip.Problem p) { assertEquals(Zip.Why.DAMAGED_AT, p.why); }
        }
    }

    private static Map<String, byte[]> mine() {
        Map<String, byte[]> m = new LinkedHashMap<>();
        m.put("empty folder/", new byte[0]);
        m.put("empty.txt", new byte[0]);
        m.put("words.txt", hello());
        byte[] big = new byte[300000];
        new Random(7).nextBytes(big);
        m.put("Goa/\u092b\u093c\u094b\u091f\u094b.jpg", big);
        return m;
    }

    private static byte[] pack(Map<String, byte[]> files, String password, int lock, int level, boolean sizes) throws IOException {
        List<Pack.Item> items = new ArrayList<>();
        long total = 0;
        for (final Map.Entry<String, byte[]> f : files.entrySet()) {
            boolean folder = f.getKey().endsWith("/");
            total += f.getValue().length;
            items.add(new Pack.Item(f.getKey(), sizes ? f.getValue().length : -1, 0, folder ? null : new Pack.Input() {
                @Override public InputStream open() { return new ByteArrayInputStream(f.getValue()); }
            }));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Pack.write(items, out, password, lock, level, total, null);
        return out.toByteArray();
    }

    /** Keeps what was made, so another tool can be tried on it. */
    private static byte[] keep(String name, byte[] zip) throws IOException {
        File dir = new File("build/made");
        dir.mkdirs();
        try (FileOutputStream out = new FileOutputStream(new File(dir, name))) { out.write(zip); }
        return zip;
    }

    @Test public void makesZips() throws IOException {
        for (boolean sizes : new boolean[] {true, false}) {
            for (int level : new int[] {0, 9}) {
                String tail = (sizes ? "" : "-unsized") + "-" + level + ".zip";
                byte[] plain = keep("plain" + tail, pack(mine(), "", Pack.STRONG, level, sizes));
                Zip.Source f = source(plain);
                for (Zip.Entry e : Zip.read(f, null).entries) if (!e.folder) {
                    assertTrue(!e.locked);
                    assertArrayEquals(mine().get(e.text), unpack(f, e, null));
                }
                for (int lock : new int[] {Pack.STRONG, Pack.WEAK}) {
                    byte[] zip = keep((lock == Pack.STRONG ? "strong" : "weak") + tail, pack(mine(), "Pass word 9!", lock, level, sizes));
                    opens(zip, mine(), "Pass word 9!");
                    opens(pack(mine(), "p\u0101ss", lock, level, sizes), mine(), "p\u0101ss");
                    refuses(zip, "pass word");
                }
            }
        }
    }

    @Test public void keepsZipsWithAHindiPassword() throws IOException {
        for (int lock : new int[] {Pack.STRONG, Pack.WEAK}) {
            byte[] zip = pack(mine(), "\u092a\u093e\u0938123", lock, 6, true);
            new File("build/hindi").mkdirs();
            try (FileOutputStream out = new FileOutputStream("build/hindi/" + lock + ".zip")) { out.write(zip); }
            opens(zip, mine(), "\u092a\u093e\u0938123");
        }
    }

    @Test public void findsTheRightPassword() throws IOException {
        Map<String, byte[]> files = new LinkedHashMap<>();
        for (int i = 0; i < 40; i++) files.put("f" + i + ".txt", hello());
        files.put("none.txt", new byte[0]);
        for (int lock : new int[] {Pack.STRONG, Pack.WEAK}) {
            Merge m = Merge.of(Arrays.asList(source(pack(files, "right", lock, 6, true))), Arrays.asList("a.zip"), null);
            String[] keys = new String[m.items.size()];
            for (boolean guess : new boolean[] {true, false}) assertEquals(0, m.unlock(keys, "wrong", guess, null));
            assertEquals(m.items.size(), m.unlock(keys, "right", true, null));
            assertTrue(m.proven);
        }
    }

    @Test public void looksAtEveryFileWhenThePasswordsDiffer() throws IOException {
        Map<String, byte[]> first = new LinkedHashMap<>(), second = new LinkedHashMap<>();
        for (int i = 0; i < 60; i++) (i < 30 ? first : second).put("f" + i + ".txt", hello());
        Merge m = Merge.of(Arrays.asList(source(pack(first, "one", Pack.STRONG, 6, true)), source(pack(second, "two", Pack.STRONG, 6, true))), Arrays.asList("a.zip", "b.zip"), null);
        String[] keys = new String[m.items.size()];
        int one = m.unlock(keys, "one", false, null), two = m.unlock(keys, "two", false, null);
        assertEquals(m.items.size(), one + two);
        assertTrue(one > 0 && two > 0);
    }

    @Test public void splitsAZipItMade() throws IOException {
        for (int lock : new int[] {Pack.NO_LOCK, Pack.STRONG, Pack.WEAK}) {
            Map<String, byte[]> files = new LinkedHashMap<>();
            for (int i = 0; i < 6; i++) { byte[] b = new byte[40000]; new Random(i).nextBytes(b); files.put("f" + i + ".bin", b); }
            Zip.Source f = source(pack(files, "pw", lock, 6, false));
            List<Zip.Part> parts = Zip.plan(Zip.read(f, null), 100000, false, false);
            assertTrue(parts.size() > 1);
            int seen = 0;
            for (Zip.Part p : parts) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                Zip.write(f, p, out, null);
                Zip.check(source(out.toByteArray()), p);
                Zip.Source part = source(out.toByteArray());
                for (Zip.Entry e : Zip.read(part, null).entries) { assertArrayEquals(files.get(e.text), unpack(part, e, "pw")); seen++; }
            }
            assertEquals(files.size(), seen);
        }
    }

    @Test public void givesEveryFileItsOwnName() {
        Set<String> taken = new HashSet<>();
        assertEquals("a.txt", Pack.unique(taken, "a.txt"));
        assertEquals("A (2).txt", Pack.unique(taken, "A.txt"));
        assertEquals("x.y/a", Pack.unique(taken, "x.y/a"));
        assertEquals("x.y/a (2)", Pack.unique(taken, "x.y/a"));
    }
}

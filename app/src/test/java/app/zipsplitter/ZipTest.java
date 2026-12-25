package app.zipsplitter;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public class ZipTest {
    @Test public void newerVersions() {
        for (String[] v : new String[][] {{"v1.1", "1.0"}, {"1.10", "1.9"}, {"2", "1.9.9"}, {"1.0.1", "1.0"}}) {
            assertTrue(v[0], Update.newer(v[0], v[1]));
            assertTrue(v[1], !Update.newer(v[1], v[0]));
        }
        for (String same : new String[] {"1.1", "v1.1", "1.1.0", "1.1-beta", "", "nightly"}) assertTrue(same, !Update.newer(same, "1.1"));
    }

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

    private static byte[] random(int seed, int size) { byte[] b = new byte[size]; new Random(seed).nextBytes(b); return b; }

    private static Map<String, byte[]> files() {
        Map<String, byte[]> m = new LinkedHashMap<>();
        m.put("empty folder/", new byte[0]);
        m.put("empty.txt", new byte[0]);
        for (int i = 0; i < 40; i++) m.put("फ़ोटो/तस्वीर " + i + ".jpg", random(i, 1000 + i * 700));
        m.put("ఫోటోలు/big.mp4", random(99, 250000));
        m.put("notes.txt", "hello ".repeat(9000).getBytes());
        return m;
    }

    private static byte[] zip(Map<String, byte[]> files) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(out)) {
            for (Map.Entry<String, byte[]> f : files.entrySet()) { z.putNextEntry(new ZipEntry(f.getKey())); z.write(f.getValue()); z.closeEntry(); }
        }
        return out.toByteArray();
    }

    private static Map<String, byte[]> unzip(byte[] b) throws IOException {
        Map<String, byte[]> m = new LinkedHashMap<>();
        try (ZipInputStream z = new ZipInputStream(new ByteArrayInputStream(b))) {
            for (ZipEntry e; (e = z.getNextEntry()) != null; ) assertEquals(null, m.put(e.getName(), z.readAllBytes()));
        }
        return m;
    }

    private static void split(boolean few, boolean whole, long limit) throws IOException {
        Map<String, byte[]> want = files(), got = new LinkedHashMap<>();
        Zip.Source s = source(zip(want));
        List<Zip.Source> pieces = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Zip.Part p : Zip.plan(Zip.read(s, null), limit, few, whole)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Zip.write(s, p, out, null);
            byte[] b = out.toByteArray();
            assertEquals(p.size, b.length);
            Zip.check(source(b), p);
            if (p.kind != Zip.Kind.WHOLE) assertTrue(b.length < limit);
            if (p.kind == Zip.Kind.PIECE) { pieces.add(source(b)); names.add("piece"); }
            else got.putAll(unzip(b));
        }
        assertEquals(whole || limit > 300000, pieces.isEmpty());
        if (!pieces.isEmpty()) {
            assertNotEquals(1, pieces.size());
            assertEquals(Collections.singletonList(1), Zip.pieces(pieces.subList(1, pieces.size()), names).missing);
            Collections.reverse(pieces); // any order will do
            Zip.Joined j = Zip.pieces(pieces, names);
            assertEquals("big.mp4", j.name);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Zip.rejoin(j, out, null);
            got.putAll(unzip(out.toByteArray()));
        }
        assertEquals(want.keySet(), new java.util.LinkedHashSet<>(sorted(got, want)));
        for (String k : want.keySet()) assertArrayEquals(k, want.get(k), got.get(k));
    }
    private static List<String> sorted(Map<String, byte[]> got, Map<String, byte[]> want) {
        List<String> all = new ArrayList<>(got.keySet()), order = new ArrayList<>(want.keySet());
        all.sort((a, b) -> order.indexOf(a) - order.indexOf(b));
        return all;
    }

    @Test public void cutsABigFile() throws IOException { split(false, false, 100000); split(true, false, 60000); }
    @Test public void keepsABigFileWhole() throws IOException { split(false, true, 100000); split(true, true, 60000); }
    @Test public void needsNoCut() throws IOException { split(false, false, 400000); split(true, false, 5000000); }

    @Test public void refusesWhatIsNoWholeZip() throws IOException {
        byte[] b = zip(files());
        for (byte[] bad : new byte[][] {Arrays.copyOf(b, b.length - 5000), random(1, 50000), new byte[0]}) {
            try { Zip.read(source(bad), null); fail(); } catch (Zip.Problem e) { assertTrue(e.getMessage().contains("complete zip")); }
        }
    }

    @Test public void readsTheSize() {
        assertEquals(30000000, Prefs.limit("30"));
        assertEquals(24500000, Prefs.limit("24,5"));
        assertEquals(0, Prefs.limit(""));
        assertEquals(0, Prefs.limit("0"));
        assertEquals("29.9 MB", Work.mb(29999999).replace(',', '.'));
    }
}

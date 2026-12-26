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
import java.util.BitSet;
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

    @Test public void readsTheReleaseNotes() {
        String made = "## What's Changed\n* Version 1.4: smaller photos by @someone in https://github.com/a/b/pull/9\n\n## New Contributors\n* @x made it\n\n**Full Changelog**: https://github.com/a/b/compare/v1...v2";
        assertEquals("Photos can be smaller.\nA note with each zip.", Update.news("- Photos can be [smaller](https://a.b/c).\r\n- A **note** with each zip.\r\n\r\n" + made).replace("**", ""));
        assertEquals("smaller photos", Update.news(made));
        assertEquals("", Update.news(""));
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

    private static Tree.Node named(List<Tree.Node> rows, String name) {
        for (Tree.Node n : rows) if (n.name.equals(name)) return n;
        throw new AssertionError(name);
    }

    @Test public void leavesFilesOut() throws IOException {
        Zip.Source s = source(zip(files()));
        Zip.Archive z = Zip.read(s, null);
        Tree t = new Tree(z.entries, new BitSet());
        assertEquals(43, t.root.files);
        assertTrue(t.out().isEmpty() && t.start == t.root);
        Tree.Node photos = named(t.root.rows(), "फ़ोटो");
        t.tick(photos, false);
        t.tick(photos.rows().get(3), true);
        t.tick(named(t.root.rows(), "notes.txt"), false);
        t.tick(named(t.root.rows(), "empty folder"), false);
        assertEquals(1, photos.on);
        assertTrue(!photos.all() && !t.none());
        BitSet out = t.out();
        assertEquals(41, out.cardinality());
        assertEquals(3, new Tree(z.entries, out).root.on); // the ticks come back
        List<Zip.Entry> in = new ArrayList<>();
        for (Zip.Entry e : z.entries) if (!out.get(e.i)) in.add(e);
        Map<String, byte[]> got = new LinkedHashMap<>();
        for (Zip.Part p : Zip.plan(z, in, 300000, true, true)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            Zip.write(s, p, o, null);
            Zip.check(source(o.toByteArray()), p);
            got.putAll(unzip(o.toByteArray()));
        }
        assertEquals(new java.util.HashSet<>(Arrays.asList("empty.txt", "फ़ोटो/तस्वीर 3.jpg", "ఫోటోలు/big.mp4")), got.keySet());
        t.tick(t.root, false);
        assertTrue(t.none());
    }

    @Test public void opensTheFolderThatHoldsAll() throws IOException {
        Map<String, byte[]> m = new LinkedHashMap<>();
        m.put("Trip/", new byte[0]);
        m.put("Trip/a/1.txt", new byte[5]);
        m.put("Trip/b\\2.txt", new byte[5]);
        m.put("Trip/b/", new byte[0]);
        List<Zip.Entry> all = Zip.read(source(zip(m)), null).entries;
        Tree t = new Tree(all, new BitSet());
        assertEquals("Trip", t.start.name);
        assertEquals(2, t.start.folders.size());
        t.tick(named(t.start.folders, "b"), false);
        BitSet out = t.out();
        assertTrue(!out.get(0) && !out.get(1) && out.get(2) && out.get(3)); // Trip stays, for the file still in it
    }

    @Test public void refusesWhatIsNoWholeZip() throws IOException {
        byte[] b = zip(files());
        for (byte[] bad : new byte[][] {Arrays.copyOf(b, b.length - 5000), random(1, 50000), new byte[0]}) {
            try { Zip.read(source(bad), null); fail(); } catch (Zip.Problem e) { assertEquals(Zip.Why.INCOMPLETE, e.why); }
        }
    }

    @Test public void takesASmallerPhoto() throws IOException {
        Map<String, byte[]> want = files();
        Zip.Source s = source(zip(want));
        Zip.Archive z = Zip.read(s, null);
        final byte[] small = random(7, 900);
        List<Zip.Entry> all = new ArrayList<>();
        for (Zip.Entry e : z.entries) {
            byte[] b = Zip.content(s, e);
            if (!e.folder) assertArrayEquals(e.text, want.get(e.text), b);
            boolean photo = e.text.equals("फ़ोटो/तस्वीर 39.jpg");
            all.add(photo ? Zip.instead(e, source(small), 0, small) : e);
            if (photo) want.put(e.text, small);
        }
        Map<String, byte[]> got = new LinkedHashMap<>();
        for (Zip.Part p : Zip.plan(z, all, 300000, false, true)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            Zip.write(s, p, o, null);
            assertEquals(p.size, o.size());
            Zip.check(source(o.toByteArray()), p);
            got.putAll(unzip(o.toByteArray()));
        }
        assertEquals(want.keySet(), new java.util.LinkedHashSet<>(sorted(got, want)));
        for (String k : want.keySet()) assertArrayEquals(k, want.get(k), got.get(k));
    }

    @Test public void seesADamagedPhoto() throws IOException {
        byte[] b = zip(files());
        Zip.Entry e = Zip.read(source(b), null).entries.get(10);
        b[(int) e.data + 20] ^= 1;
        assertEquals(null, Zip.content(source(b), e));
    }

    @Test public void keepsWhatTheCameraWrote() {
        byte[] start = {(byte) 0xFF, (byte) 0xD8}, jfif = {(byte) 0xFF, (byte) 0xE0, 0, 6, 1, 2, 3, 4};
        byte[] exif = {(byte) 0xFF, (byte) 0xE1, 0, 12, 'E', 'x', 'i', 'f', 0, 0, 9, 9, 9, 9}, rest = {(byte) 0xFF, (byte) 0xDA, 0, 4, 5, 5, 5, 5, 5, 5, 5, 5};
        assertArrayEquals(exif, Photos.exif(join(start, jfif, exif, rest)));
        assertEquals(null, Photos.exif(join(start, jfif, rest)));
        assertEquals(null, Photos.exif(join(start, Arrays.copyOf(exif, 11)))); // cut short
        assertArrayEquals(join(start, exif, jfif, rest), Photos.withExif(join(start, jfif, rest), exif));
        assertArrayEquals(join(start, rest), Photos.withExif(join(start, rest), null));
    }
    private static byte[] join(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }

    @Test public void readsTheSize() {
        assertEquals(30000000, Prefs.limit("30"));
        assertEquals(24500000, Prefs.limit("24,5"));
        assertEquals(0, Prefs.limit(""));
        assertEquals(0, Prefs.limit("0"));
        assertEquals("29.9 MB", Work.mb(29999999).replace(',', '.'));
    }
}

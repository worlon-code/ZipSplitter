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
            Merge half = Merge.of(pieces.subList(1, pieces.size()), names, null);
            assertEquals("big.mp4", half.half);
            assertEquals(pieces.size(), half.pieces);
            assertEquals(Collections.singletonList(1), half.missing);
            Collections.reverse(pieces); // any order will do
            Merge m = Merge.of(pieces, names, null);
            assertEquals(1, m.cuts);
            got.putAll(open(m));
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
            all.add(photo ? Zip.instead(e, source(small), 0, small, null) : e);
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

    // ---- Opening zips together

    private static Map<String, byte[]> open(Merge m) throws IOException {
        Map<String, byte[]> got = new LinkedHashMap<>();
        for (Merge.Item i : m.items) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Zip.unpack(i.from, i.entry, out, null);
            assertEquals(null, got.put(i.folder + i.name, out.toByteArray()));
        }
        return got;
    }

    private static Merge merge(Object... namesAndZips) throws IOException {
        List<Zip.Source> all = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (int i = 0; i < namesAndZips.length; i += 2) { names.add((String) namesAndZips[i]); all.add(source((byte[]) namesAndZips[i + 1])); }
        return Merge.of(all, names, null);
    }

    private static byte[] zipOf(String... namesAndTexts) throws IOException {
        Map<String, byte[]> m = new LinkedHashMap<>();
        for (int i = 0; i < namesAndTexts.length; i += 2) m.put(namesAndTexts[i], namesAndTexts[i + 1].getBytes());
        return zip(m);
    }

    @Test public void opensAWholeSplitTogether() throws IOException {
        Map<String, byte[]> want = files();
        Zip.Source s = source(zip(want));
        List<Zip.Source> all = new ArrayList<>();
        List<String> names = new ArrayList<>();
        for (Zip.Part p : Zip.plan(Zip.read(s, null), 100000, false, false)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Zip.write(s, p, out, null);
            all.add(source(out.toByteArray()));
            names.add("Trip-part" + names.size() + ".zip");
        }
        Merge m = Merge.of(all, names, null);
        Map<String, byte[]> got = open(m);
        want.remove("empty folder/");
        assertEquals(want.keySet().size(), got.size());
        long size = 0;
        for (String k : want.keySet()) { assertArrayEquals(k, want.get(k), got.get(k)); size += want.get(k).length; }
        assertEquals(size, m.size);
        assertEquals(1, m.cuts);
    }

    @Test public void keepsBothWhenNamesClash() throws IOException {
        Merge m = merge("a.zip", zipOf("bill.pdf", "one", "same.txt", "x"), "b.zip", zipOf("BILL.pdf", "two", "same.txt", "x"), "c.zip", zipOf("bill.pdf", "three"));
        assertEquals(1, m.twins);
        assertEquals(new java.util.HashSet<>(Arrays.asList("bill.pdf", "same.txt", "BILL (2).pdf", "bill (3).pdf")), open(m).keySet());
    }

    @Test public void staysInItsFolder() throws IOException {
        Merge m = merge("a.zip", zipOf("../../etc/passwd", "1", "/root.txt", "2", "a/./b\\..\\c?.txt", "3", "...", "4"));
        for (String k : open(m).keySet()) assertTrue(k, !k.startsWith("/") && !k.contains("..") && !k.contains("\\") && !k.contains("?"));
        assertTrue(open(m).containsKey("etc/passwd") && open(m).containsKey("a/b/c_.txt"));
    }

    @Test public void leavesLockedFilesBehind() throws IOException {
        byte[] b = zipOf("open.txt", "1", "secret.txt", "2");
        Zip.Entry e = Zip.read(source(b), null).entries.get(1);
        int list = new String(b, java.nio.charset.StandardCharsets.ISO_8859_1).lastIndexOf("PK\1\2");
        b[list + 8] |= 1; // the sign for a password, in the list and before the file
        b[(int) e.data - 30 - "secret.txt".length() + 6] |= 1;
        Merge m = merge("a.zip", b);
        assertEquals("secret.txt", Gmail.names(m.locked, 3));
        assertEquals(Collections.singleton("open.txt"), open(m).keySet());
        assertTrue(Gmail.refuses(m.locked.get(0)));
    }

    // ---- Damaged zips

    private static Map<String, byte[]> many() {
        Map<String, byte[]> m = new LinkedHashMap<>();
        for (int i = 0; i < 8; i++) m.put("Trip/" + i + (i % 2 == 0 ? ".txt" : ".jpg"), i % 2 == 0 ? new String(new char[4000]).replace("\0", "day " + i).getBytes() : random(i, 9000));
        return m;
    }

    /** The files that come out of what is left of a zip have to be the ones that went in. */
    private static List<String> rescued(byte[] b, Map<String, byte[]> want, int good) throws IOException {
        List<String> lost = new ArrayList<>();
        Zip.Archive z = Zip.rescue(source(b), lost, null);
        if (good == 0) { assertEquals(null, z); return lost; }
        assertEquals(good, z.entries.size());
        for (Zip.Entry e : z.entries) assertArrayEquals(e.text, want.get(e.text), Zip.content(source(b), e));
        // and they can be split like any others
        for (Zip.Part p : Zip.plan(z, 20000, false, false)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Zip.write(source(b), p, out, null);
            Zip.check(source(out.toByteArray()), p);
        }
        return lost;
    }

    @Test public void savesTheGoodFiles() throws IOException {
        Map<String, byte[]> want = many();
        byte[] whole = zip(want);
        List<Zip.Entry> list = Zip.read(source(whole), null).entries;
        assertEquals(Collections.emptyList(), rescued(whole, want, 8));
        assertEquals(Collections.singletonList("Trip/5.jpg"), rescued(Arrays.copyOf(whole, (int) list.get(5).data + 100), want, 5)); // the download stopped
        assertEquals(Collections.emptyList(), rescued(Arrays.copyOf(whole, (int) (list.get(7).data + list.get(7).csize) + 16), want, 8)); // only the list is gone
        byte[] b = whole.clone();
        Arrays.fill(b, (int) list.get(2).data + 5, (int) list.get(2).data + 25, (byte) 0x55);
        b[(int) list.get(3).data + 5000] ^= 16;
        assertEquals(Arrays.asList("Trip/2.txt", "Trip/3.jpg"), rescued(b, want, 6));
        b = whole.clone();
        Arrays.fill(b, (int) list.get(4).at, (int) list.get(4).data, (byte) 0); // its own header is gone, so only the list knows it
        assertEquals(Collections.singletonList("Trip/4.txt"), rescued(b, want, 7));
        assertEquals(Collections.emptyList(), rescued(random(1, 50000), want, 0));
        assertEquals(Collections.singletonList("Trip/0.txt"), rescued(Arrays.copyOf(whole, 60), want, 0));
    }

    @Test public void savesFilesWithNoLengthInFront() throws IOException { // stored, with the length after the file
        byte[] data = random(4, 3000);
        java.util.zip.CRC32 c = new java.util.zip.CRC32();
        c.update(data);
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(30 + 5 + 3000 + 16).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        b.putInt(0x04034b50).putShort((short) 20).putShort((short) 8).putShort((short) 0).putInt(0).putInt(0).putInt(0).putInt(0).putShort((short) 5).putShort((short) 0).put("a.bin".getBytes());
        b.put(data).putInt(0x08074b50).putInt((int) c.getValue()).putInt(3000).putInt(3000);
        assertEquals(Collections.emptyList(), rescued(b.array(), Collections.singletonMap("a.bin", data), 1));
    }

    @Test public void opensWhatIsGoodInADamagedZip() throws IOException {
        byte[] good = zipOf("a.txt", "1"), whole = zip(many());
        Merge m = merge("good.zip", good, "bad.zip", Arrays.copyOf(whole, whole.length * 2 / 3));
        assertEquals(Collections.singletonList("bad.zip"), m.damaged);
        assertEquals(1, m.lost.size());
        assertTrue(m.items.size() > 3 && open(m).containsKey("a.txt") && open(m).containsKey("Trip/0.txt"));
        try { merge("bad.zip", random(2, 5000)); fail(); }
        catch (Zip.Problem p) { assertEquals(Zip.Why.ZIP_BAD, p.why); assertEquals("bad.zip", p.what[0]); }
        byte[] bent = good.clone();
        bent[(int) Zip.read(source(good), null).entries.get(0).data] ^= 16;
        m = merge("bent.zip", bent, "good.zip", good); // the same file is whole in the other zip
        try { open(m); fail(); } catch (Zip.Problem p) { assertEquals(Zip.Why.DAMAGED_AT, p.why); assertEquals("a.txt", p.what[0]); }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Zip.unpack(m.items.get(0).spare.from, m.items.get(0).spare.entry, out, null);
        assertEquals("1", out.toString());
    }

    // ---- Zips in parts

    /** Cuts a zip the way WinZip and Info-ZIP do: .z01, .z02 and .zip, with a list that counts from each part's own start. */
    private static byte[][] spanned(byte[] whole, int... cuts) throws IOException {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(whole.clone()).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int end = whole.length - 22, list = b.getInt(end + 16), o = list;
        for (int at = end + 16; ; ) {
            int place = b.getInt(at), part = 0;
            while (part < cuts.length && cuts[part] <= place) part++;
            b.putInt(at, place - (part == 0 ? 0 : cuts[part - 1]));
            if (at == end + 16) b.putShort(end + 6, (short) part); else b.putShort(at - 8, (short) part);
            if (o >= end) break;
            at = o + 42;
            o += 46 + b.getShort(o + 28) + b.getShort(o + 30) + b.getShort(o + 32);
        }
        b.putShort(end + 4, (short) cuts.length);
        byte[][] parts = new byte[cuts.length + 1][];
        for (int i = 0; i < parts.length; i++) parts[i] = Arrays.copyOfRange(b.array(), i == 0 ? 0 : cuts[i - 1], i == cuts.length ? whole.length : cuts[i]);
        return parts;
    }

    @Test public void opensAZipInParts() throws IOException {
        Map<String, byte[]> want = many();
        byte[] w = zip(want);
        List<Zip.Entry> list = Zip.read(source(w), null).entries;
        int a = (int) list.get(1).data + 100, b = (int) list.get(5).data + 4000;
        byte[] p1 = Arrays.copyOf(w, a), p2 = Arrays.copyOfRange(w, a, b), p3 = Arrays.copyOfRange(w, b, w.length);
        Merge m = merge("Trip.zip.003", p3, "Trip.zip.001", p1, "Trip.zip.002", p2, "more.zip", zipOf("a.txt", "1"));
        Map<String, byte[]> got = open(m);
        assertEquals(9, got.size());
        for (String k : want.keySet()) assertArrayEquals(k, want.get(k), got.get(k));
        assertEquals(Arrays.asList("Trip.zip.002"), merge("Trip.zip.003", p3, "Trip.zip.001", p1).parts);
        assertEquals(Arrays.asList("Trip.zip.003"), merge("Trip.zip.002", p2, "Trip.zip.001", p1).parts);
        try { merge("Trip.zip.001", random(1, 900)); fail(); } catch (Zip.Problem p) { assertEquals(Zip.Why.ZIP_BAD, p.why); }

        byte[][] z = spanned(w, a, b, (int) list.get(7).at);
        m = merge("Trip.zip", z[3], "Trip.Z01", z[0], "Trip.z02", z[1], "Trip.z03", z[2]);
        got = open(m);
        assertEquals(8, got.size());
        for (String k : want.keySet()) assertArrayEquals(k, want.get(k), got.get(k));
        assertEquals("Trip.zip", merge("Trip.zip", z[3], "Trip.z02", z[1]).set);
        assertEquals(Arrays.asList("Trip.z01", "Trip.z03"), merge("Trip.zip", z[3], "Trip.z02", z[1]).parts);
        assertEquals(Arrays.asList("Trip.z01", "Trip.z02", "Trip.z03"), merge("Trip.zip", z[3]).parts);
        assertEquals(Arrays.asList("Trip.z01", "Trip.zip"), merge("Trip.z02", z[1]).parts);
        try { Zip.read(source(z[3]), null); fail(); } catch (Zip.Problem p) { assertEquals(Zip.Why.MULTI, p.why); }
    }

    @Test public void namesTheFolder() {
        assertEquals("Trip", Merge.title(Arrays.asList("Trip-part01", "Trip-part02-Bills", "Trip-part03 (1)")));
        assertEquals("Bills +1", Merge.title(Arrays.asList("Trip-part01", "Bills")));
        assertEquals("Trip", Merge.title(Arrays.asList("Trip.zip.001", "Trip.zip.002")));
        assertEquals("Trip", Merge.title(Arrays.asList("Trip.z01", "Trip")));
        assertEquals("one", Merge.title(Collections.singletonList("one")));
    }

    // ---- What goes where

    private static byte[] folders() throws IOException {
        Map<String, byte[]> m = new LinkedHashMap<>();
        for (int i = 0; i < 6; i++) for (String f : new String[] {"Photos", "Bills", "Notes"}) m.put("Backup/" + f + "/" + i + ".bin", random(i, f.equals("Photos") ? 40000 : 9000));
        m.put("Backup/readme.txt", random(3, 500));
        return zip(m);
    }

    private static List<Zip.Part> parts(byte[] b, int fill, int into, long limit) throws IOException {
        Plan how = new Plan();
        how.fill = fill; how.into = into; how.limit = limit;
        Zip.Archive z = Zip.read(source(b), null);
        List<Zip.Part> all = how.make(z, z.entries, new ArrayList<Zip.Entry>());
        int n = 0;
        for (Zip.Part p : all) {
            n += p.kind == Zip.Kind.PIECE ? 0 : p.files();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Zip.write(source(b), p, out, null);
            Zip.check(source(out.toByteArray()), p);
        }
        for (Zip.Part p : all) if (p.kind == Zip.Kind.PIECE && p.i == 0) n++;
        int want = 0;
        for (Zip.Entry e : z.entries) if (!e.folder) want++;
        assertEquals(want, n);
        return all;
    }

    @Test public void makesAZipForEachFolder() throws IOException {
        List<String> got = new ArrayList<>();
        for (Zip.Part p : parts(folders(), Plan.EACH, 0, 100000)) got.add(p.folder);
        assertEquals(Arrays.asList("Photos", "Photos", "Photos", "Bills", "Notes", ""), got);
    }

    @Test public void keepsFoldersTogether() throws IOException {
        for (Zip.Part p : parts(folders(), Plan.TOGETHER, 0, 260000)) {
            java.util.Set<String> in = new java.util.HashSet<>();
            for (Zip.Entry e : p.list) in.add(e.text.split("/")[1]);
            assertTrue(in.toString(), !in.contains("Photos") || !in.contains("Notes") || !in.contains("Bills") || in.size() > 2);
        }
        int bills = 0;
        for (Zip.Part p : parts(folders(), Plan.TOGETHER, 0, 70000)) { boolean any = false; for (Zip.Entry e : p.list) any |= e.text.contains("/Bills/"); if (any) bills++; }
        assertEquals(1, bills);
    }

    @Test public void makesTheNumberAskedFor() throws IOException {
        for (int n : new int[] {2, 3, 5, 19}) assertEquals(n, parts(folders(), Plan.ORDER, n, 0).size());
        for (int n : new int[] {2, 4, 10}) assertEquals(n, parts(zip(files()), Plan.FEW, n, 0).size());
        assertEquals(6, parts(zip(Collections.singletonMap("one film.mp4", random(5, 300000))), Plan.ORDER, 6, 0).size());
        for (Zip.Part p : parts(folders(), Plan.ORDER, 3, 0)) assertTrue("" + p.size, p.size > 60000 && p.size < 160000);
    }

    @Test public void putsWhatGmailRefusesApart() throws IOException {
        Zip.Source s = source(zipOf("app.APK", "1", "a.pdf", "2", "run.js", "3", "b.pdf", "4", "exe", "5", "x.exe/plan.txt", "6"));
        Zip.Archive z = Zip.read(s, null);
        List<Zip.Entry> in = new ArrayList<>(), apart = new ArrayList<>();
        for (Zip.Entry e : z.entries) (Gmail.refuses(e) ? apart : in).add(e);
        assertEquals("app.APK, run.js", Gmail.names(apart, 9));
        Plan how = new Plan();
        how.limit = 18000000;
        List<Zip.Part> all = how.make(z, in, apart);
        assertEquals(2, all.size());
        assertTrue(!all.get(0).apart && all.get(1).apart);
        assertEquals(2, all.get(1).files());
    }

    // ---- The place in a photo

    /** The camera's notes with a maker, a place and a small table after it, in either byte order. */
    private static byte[] notes(java.nio.ByteOrder order) {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocate(120).order(order);
        b.put((order == java.nio.ByteOrder.LITTLE_ENDIAN ? "II" : "MM").getBytes()).putShort((short) 42).putInt(8);
        b.putShort((short) 3);
        b.putShort((short) 0x010F).putShort((short) 2).putInt(4).put("Cam\0".getBytes());
        b.putShort((short) 0x8825).putShort((short) 4).putInt(1).putInt(50);
        b.putShort((short) 0x9999).putShort((short) 3).putInt(1).putInt(7);
        b.putInt(0);
        b.position(50);
        b.putShort((short) 2);
        b.putShort((short) 1).putShort((short) 2).putInt(2).put("N\0\0\0".getBytes());
        b.putShort((short) 2).putShort((short) 5).putInt(3).putInt(90);
        b.putInt(0);
        b.position(90);
        for (int v : new int[] {16, 1, 10, 1, 30, 1}) b.putInt(v);
        byte[] head = {(byte) 0xFF, (byte) 0xE1, 0, (byte) (120 + 8), 'E', 'x', 'i', 'f', 0, 0};
        return join(head, b.array());
    }

    @Test public void takesThePlaceOut() {
        byte[] start = {(byte) 0xFF, (byte) 0xD8}, rest = {(byte) 0xFF, (byte) 0xDA, 0, 4, 5, 5, 5, 5, 5, 5, 5, 5, (byte) 0xFF, (byte) 0xD9};
        for (java.nio.ByteOrder order : new java.nio.ByteOrder[] {java.nio.ByteOrder.LITTLE_ENDIAN, java.nio.ByteOrder.BIG_ENDIAN}) {
            byte[] photo = join(start, notes(order), rest), clean = Photos.withoutPlace(photo.clone());
            assertEquals(photo.length, clean.length);
            java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(clean, 12, 120).slice().order(order);
            assertEquals(2, b.getShort(8));
            assertEquals(0x010F, b.getShort(10));
            assertEquals((short) 0x9999, b.getShort(22));
            assertEquals(7, b.getInt(30));
            for (int i = 50; i < 114; i++) assertEquals(0, b.get(i));
            assertArrayEquals(rest, Arrays.copyOfRange(clean, clean.length - rest.length, clean.length));
            assertEquals(null, Photos.withoutPlace(clean));
        }
        assertEquals(null, Photos.withoutPlace(join(start, rest)));
        assertEquals(null, Photos.withoutPlace(join(start, Arrays.copyOf(notes(java.nio.ByteOrder.BIG_ENDIAN), 60)))); // cut short
    }

    @Test public void takesThePlaceOutOfXmpAndVideo() {
        byte[] start = {(byte) 0xFF, (byte) 0xD8}, rest = {(byte) 0xFF, (byte) 0xDA, 0, 4, 5, 5, 5, 5, (byte) 0xFF, (byte) 0xD9};
        byte[] xmp = "http://ns.adobe.com/xap/1.0/\0<x a:Make=\"Cam\" exif:GPSLatitude=\"16,10N\"><exif:GPSLongitude>81,8E</exif:GPSLongitude></x>".getBytes();
        byte[] head = {(byte) 0xFF, (byte) 0xE1, 0, (byte) (xmp.length + 2)}, box = {0, 0, 0, 30, (byte) 0xA9, 'x', 'y', 'z', 0, 18, 0x15, (byte) 0xC7};
        byte[] photo = join(start, head, xmp, rest, box, "+16.1700+081.1300/".getBytes(), new byte[] {1, 2, 3}), clean = Photos.withoutPlace(photo.clone());
        String text = new String(clean, java.nio.charset.StandardCharsets.ISO_8859_1);
        assertEquals(photo.length, clean.length);
        assertTrue(text, text.contains("a:Make=\"Cam\"") && !text.contains("16") && !text.contains("81") && text.contains("free"));
        assertArrayEquals(new byte[] {1, 2, 3}, Arrays.copyOfRange(clean, clean.length - 3, clean.length));
    }

    // ---- iPhone photos

    private static byte[] box(String kind, byte[]... inside) {
        byte[] in = join(inside);
        return join(java.nio.ByteBuffer.allocate(4).putInt(in.length + 8).array(), kind.getBytes(), in);
    }

    /** The boxes of a HEIC file that tell where the camera's notes are, with those notes after them. */
    private static byte[] heic(byte[] tiff) {
        byte[] exif = join(new byte[] {0, 0, 0, 6, 'E', 'x', 'i', 'f', 0, 0}, tiff), head = box("ftyp", "heic0000mif1".getBytes());
        for (int at = 0; ; ) {
            byte[] place = java.nio.ByteBuffer.allocate(8 + 14).putInt(0).putShort((short) 0x4400).putShort((short) 1)
                    .putShort((short) 7).putShort((short) 0).putShort((short) 1).putInt(at).putInt(exif.length).array();
            byte[] all = join(head, box("meta", new byte[4], box("iinf", new byte[] {0, 0, 0, 0, 0, 1}, box("infe", new byte[] {2, 0, 0, 0, 0, 7, 0, 0}, "Exif".getBytes(), new byte[1])), box("iloc", place)), box("mdat", exif));
            if (at == all.length - exif.length) return all;
            at = all.length - exif.length;
        }
    }

    @Test public void readsTheNotesOfAnIPhonePhoto() {
        for (java.nio.ByteOrder order : new java.nio.ByteOrder[] {java.nio.ByteOrder.LITTLE_ENDIAN, java.nio.ByteOrder.BIG_ENDIAN}) {
            byte[] all = notes(order), tiff = Arrays.copyOfRange(all, 10, all.length), photo = heic(tiff), n = Photos.notes(photo);
            assertEquals(tiff.length + 10, n.length);
            byte[] jpeg = Photos.withExif(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9}, n);
            assertArrayEquals(n, Photos.exif(jpeg));
            byte[] clean = Photos.withoutPlace(photo.clone());
            assertEquals(photo.length, clean.length);
            assertEquals(null, Photos.withoutPlace(clean));
            assertTrue(Photos.withoutPlace(jpeg) != null);
        }
        assertEquals(null, Photos.notes(random(3, 4000)));
    }

    /** Changes a few bytes, or leaves the end out. */
    private static byte[] spoil(byte[] b, Random r) {
        b = b.clone();
        for (int k = r.nextInt(8); k >= 0; k--) b[r.nextInt(3) > 0 ? r.nextInt(b.length) : b.length - 1 - r.nextInt(Math.min(b.length, 3000))] = (byte) (r.nextBoolean() ? r.nextInt(256) : r.nextInt(3) - 1);
        return r.nextInt(5) == 0 ? Arrays.copyOf(b, r.nextInt(b.length) + 1) : b;
    }

    /** Nothing that a broken photo holds may stop the search for its place halfway. */
    @Test public void copesWithBrokenPhotos() {
        Random r = new Random(5);
        List<byte[]> good = new ArrayList<>();
        for (java.nio.ByteOrder order : new java.nio.ByteOrder[] {java.nio.ByteOrder.LITTLE_ENDIAN, java.nio.ByteOrder.BIG_ENDIAN}) {
            byte[] all = notes(order);
            good.add(heic(Arrays.copyOfRange(all, 10, all.length)));
            good.add(Photos.withExif(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9, 0, 0, 0, 0, 0, 0, 0, 0}, all));
        }
        for (int i = 0; i < 400000; i++) {
            byte[] b = spoil(good.get(i % good.size()), r);
            Photos.notes(b);
            Photos.exif(b);
            Photos.withoutPlace(b);
        }
    }

    /** A broken zip gives its good files or a reason, and what is made of it is as large as planned. */
    @Test public void copesWithBrokenZips() throws IOException {
        Random r = new Random(6);
        byte[][] good = {folders(), zip(many()), zip(files())};
        for (int i = 0; i < 1500; i++) {
            Zip.Source f = source(spoil(good[i % 3], r));
            Zip.Archive z = null;
            try {
                try { z = Zip.read(f, null); } catch (Zip.Problem p) { z = Zip.rescue(f, new ArrayList<String>(), null); }
                if (z != null && !z.entries.isEmpty()) {
                    Plan how = new Plan();
                    how.fill = i % 4; how.into = i % 5 == 0 ? 6 : 0; how.limit = 5000 + r.nextInt(200000);
                    List<Zip.Part> parts = how.make(z, z.entries, new ArrayList<Zip.Entry>());
                    Zip.Part p = parts.get(r.nextInt(parts.size()));
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    Zip.write(f, p, out, null);
                    assertEquals(p.size, out.size());
                    new Tree(z.entries, new java.util.BitSet()).out();
                }
                Merge m = Merge.of(Collections.singletonList(f), Collections.singletonList("a.zip"), null);
                for (Merge.Item it : m.items) try { Zip.unpack(it.from, it.entry, new ByteArrayOutputStream(), null); } catch (Zip.Problem damaged) { /* it says so */ }
            } catch (Zip.Problem reason) { /* the person gets to read it */ }
        }
    }

    @Test public void givesNewNames() throws IOException {
        Map<String, byte[]> m = new LinkedHashMap<>();
        for (String n : new String[] {"a/IMG_1.HEIC", "a/img_1.jpg", "a/IMG_1.png", "b.png", "small.png"}) m.put(n, random(1, n.startsWith("small") ? 5000 : 300000));
        Zip.Archive z = Zip.read(source(zip(m)), null);
        Map<Integer, String> names = Photos.names(z.entries);
        assertEquals(new java.util.HashSet<>(Arrays.asList("a/IMG_1 (2).jpg", "a/IMG_1 (3).jpg", "b.jpg")), new java.util.HashSet<>(names.values()));
        byte[] small = random(9, 1000);
        Zip.Entry e = Zip.instead(z.entries.get(0), source(small), 0, small, names.get(z.entries.get(0).i));
        List<Zip.Entry> one = Collections.singletonList(e);
        Zip.Part p = Zip.plan(z, one, 100000, false, false).get(0);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Zip.write(source(zip(m)), p, out, null);
        assertArrayEquals(small, unzip(out.toByteArray()).get(e.text));
        assertEquals(p.size, out.size());
    }
}

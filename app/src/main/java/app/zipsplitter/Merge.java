package app.zipsplitter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Works out what comes out when several zips are opened together: where each file goes, which ones are there twice, and which
 * pieces belong to one cut file. This class uses no Android code, so it can be tested on a computer.
 */
final class Merge {
    static final class Item {
        final Zip.Source from;
        final Zip.Entry entry;
        final String folder, name; // folder: such as "Trip/Day 1/", or "" for none
        Item spare;                // the same file in another zip
        private Item(Zip.Source from, Zip.Entry entry, String folder, String name) { this.from = from; this.entry = entry; this.folder = folder; this.name = name; }
    }

    /** The pieces of one cut file. */
    private static final class Cut {
        String name;
        Zip.Source[] from;
        Zip.Entry[] entry;
        long all;
    }

    final List<Item> items = new ArrayList<>();
    final List<Zip.Entry> locked = new ArrayList<>(); // they need a password, or an app that knows their method
    int twins;       // the same file in more than one zip
    int cuts;        // files that were in pieces
    long size;       // of all items
    String half;     // a cut file with pieces missing
    int pieces;      // how many it should have
    final List<Integer> missing = new ArrayList<>();
    String set;      // a zip in parts, such as .z01 or .zip.001, with parts missing
    final List<String> parts = new ArrayList<>();   // the file names of those
    final List<String> damaged = new ArrayList<>(); // zips that gave only some of their files
    final List<String> lost = new ArrayList<>();    // files that are damaged, as far as is known
    boolean stops;                                  // the end of one of the zips is missing
    private final Map<String, Item> known = new HashMap<>();

    static Merge of(List<? extends Zip.Source> files, List<String> names, Zip.Progress progress) throws IOException {
        Merge m = new Merge();
        Map<String, Cut> cuts = new LinkedHashMap<>();
        List<One> all = whole(files, names, m);
        if (m.set != null) return m;
        for (One o : all) {
            Zip.Source f = o.from;
            Zip.Archive z = m.open(o, progress);
            if (m.set != null) return m;
            if (z == null) continue;
            long[] piece = Zip.piece(z);
            if (piece == null) { m.add(f, z); continue; }
            Zip.Entry e = z.entries.get(0);
            String name = e.text.replaceAll("\\.\\d+$", "").replaceAll("\\.zip$", ""), key = name + "/" + piece[1] + "/" + piece[2];
            Cut c = cuts.get(key);
            if (c == null) {
                cuts.put(key, c = new Cut());
                c.name = name; c.all = piece[2];
                c.from = new Zip.Source[(int) piece[1]]; c.entry = new Zip.Entry[(int) piece[1]];
            }
            c.from[(int) piece[0] - 1] = f;
            c.entry[(int) piece[0] - 1] = e;
        }
        for (Cut c : cuts.values()) {
            List<Zip.Source> from = new ArrayList<>();
            List<Zip.Entry> entries = new ArrayList<>();
            for (int i = 0; i < c.from.length; i++) if (c.from[i] == null) m.missing.add(i + 1); else { from.add(c.from[i]); entries.add(c.entry[i]); }
            if (!m.missing.isEmpty()) { m.half = c.name; m.pieces = c.from.length; return m; }
            Zip.Source whole = Zip.chain(from, entries);
            if (whole.size() != c.all) throw new Zip.Problem(Zip.Why.NO_SUM);
            try { m.add(whole, Zip.read(whole, progress)); } catch (Zip.Problem p) { throw new Zip.Problem(Zip.Why.NO_SUM); }
            m.cuts++;
        }
        if (m.items.isEmpty() && !m.damaged.isEmpty()) throw new Zip.Problem(Zip.Why.ZIP_BAD, m.damaged.get(0));
        if (m.items.isEmpty() && !m.locked.isEmpty()) throw new Zip.Problem(Zip.Why.ALL_LOCKED);
        return m;
    }

    /** One zip, whether it was one file or came in parts. */
    private static final class One {
        final String name;
        Zip.Source from;
        long[] starts;      // for .z01: where each part starts
        TreeMap<Integer, Zip.Source> parts; // by their number, till they are put together
        Zip.Source last;    // for .z01: the part that ends in .zip
        boolean spanned;
        One(String name) { this.name = name; }
    }

    private static final Pattern PART = Pattern.compile("(?is)(.+)\\.(z?)(\\d{2,4})");

    /** Whether a file is one part of a zip in parts, by its name. */
    static boolean part(String name) {
        Matcher p = PART.matcher(name);
        return p.matches() && (!p.group(2).isEmpty() || p.group(3).length() > 2 && p.group(1).toLowerCase(Locale.ROOT).endsWith(".zip"));
    }

    /** Finds which files are parts of the same zip, and puts those in their order. */
    private static List<One> whole(List<? extends Zip.Source> files, List<String> names, Merge m) throws IOException {
        Map<String, One> sets = new LinkedHashMap<>();
        for (int k = 0; k < files.size(); k++) {
            if (!part(names.get(k))) continue;
            Matcher p = PART.matcher(names.get(k));
            p.matches();
            boolean spanned = !p.group(2).isEmpty();
            String name = p.group(1) + (spanned ? ".zip" : ""), key = (spanned ? "z/" : "n/") + name.toLowerCase(Locale.ROOT);
            One o = sets.get(key);
            if (o == null) { sets.put(key, o = new One(name)); o.spanned = spanned; o.parts = new TreeMap<>(); }
            o.parts.put(Integer.parseInt(p.group(3)), files.get(k));
        }
        List<One> all = new ArrayList<>();
        for (int k = 0; k < files.size(); k++) {
            if (part(names.get(k))) continue;
            One set = sets.get("z/" + names.get(k).toLowerCase(Locale.ROOT));
            if (set != null && set.last == null) { set.last = files.get(k); continue; }
            One o = new One(names.get(k));
            o.from = files.get(k);
            all.add(o);
        }
        for (One o : sets.values()) {
            if (o.parts.containsKey(0) && !o.spanned) { // some apps count from .000
                TreeMap<Integer, Zip.Source> up = new TreeMap<>();
                for (Map.Entry<Integer, Zip.Source> e : o.parts.entrySet()) up.put(e.getKey() + 1, e.getValue());
                o.parts = up;
            }
            int count = o.parts.lastKey();
            if (o.spanned && o.last != null) count = Math.max(count, Zip.parts(o.last) - 1);
            for (int i = 1; i <= count; i++) if (!o.parts.containsKey(i)) m.parts.add(named(o, i));
            if (o.spanned && o.last == null) m.parts.add(o.name);
            if (!m.parts.isEmpty()) { m.set = o.name; return all; }
            List<Zip.Source> from = new ArrayList<>(o.parts.values());
            if (o.spanned) {
                from.add(o.last);
                o.starts = new long[from.size()];
                for (int i = 1; i < o.starts.length; i++) o.starts[i] = o.starts[i - 1] + from.get(i - 1).size();
            }
            o.from = Zip.chain(from);
            all.add(o);
        }
        return all;
    }

    private static String named(One o, int i) {
        return o.spanned ? o.name.substring(0, o.name.length() - 4) + String.format(Locale.ROOT, ".z%02d", i) : o.name + String.format(Locale.ROOT, ".%03d", i);
    }

    /** Reads one zip. Of a damaged one, only the whole files. Null when it has none, or when parts are missing. */
    private Zip.Archive open(One o, Zip.Progress progress) throws IOException {
        try {
            return Zip.read(o.from, progress, o.starts);
        } catch (Zip.Problem p) {
            if (p.why == Zip.Why.MULTI && o.parts == null) { // only the last part was chosen
                int n = Zip.parts(o.from);
                boolean zip = o.name.toLowerCase(Locale.ROOT).endsWith(".zip");
                String stem = zip ? o.name.substring(0, o.name.length() - 4) : o.name;
                for (int i = 1; i < n; i++) parts.add(stem + String.format(Locale.ROOT, ".z%02d", i));
                if (parts.isEmpty()) throw p;
                set = o.name;
                return null;
            }
            if (!p.damaged()) throw p;
            if (p.why == Zip.Why.INCOMPLETE && o.parts != null && !o.spanned) { // the end isn't there, so there should be a part after the last one
                byte[] b = new byte[4];
                if (o.from.read(0, b, 0, 4) == 4 && b[0] == 'P' && b[1] == 'K') { set = o.name; parts.add(named(o, o.parts.lastKey() + 1)); return null; }
                throw new Zip.Problem(Zip.Why.ZIP_BAD, o.name);
            }
            damaged.add(o.name);
            Zip.Archive z = Zip.rescue(o.from, lost, progress);
            stops |= z == null || z.stops;
            if (z != null) for (Zip.Entry e : z.entries) if (part(e.text)) throw new Zip.Problem(Zip.Why.ZIP_BAD, o.name); // a piece of a cut file has to be whole
            return z;
        }
    }

    private void add(Zip.Source from, Zip.Archive z) {
        int n = 0;
        for (Zip.Entry e : z.entries) {
            if (n++ % 512 == 0) Zip.room(0);
            if (e.folder) continue;
            if (!Zip.opens(e)) { locked.add(e); continue; }
            StringBuilder folder = new StringBuilder();
            String name = null;
            for (String s : e.text.split("[/\\\\]")) {
                String clean = clean(s);
                if (clean.isEmpty()) continue;
                if (name != null) folder.append(name).append('/');
                name = clean;
            }
            if (name == null) name = "file";
            String stem = name, end = "";
            int dot = name.lastIndexOf('.');
            if (dot > 0) { stem = name.substring(0, dot); end = name.substring(dot); }
            Item twin = null;
            for (int k = 2; ; k++) { // phones don't tell a.txt from A.txt
                Item have = known.get((folder + name).toLowerCase(Locale.ROOT));
                if (have == null) break;
                if (have.entry.crc == e.crc && have.entry.usize == e.usize) { twin = have; break; }
                name = stem + " (" + k + ")" + end;
            }
            Item it = new Item(from, e, folder.toString(), name);
            if (twin != null) { twins++; it.spare = twin.spare; twin.spare = it; continue; }
            known.put((folder + name).toLowerCase(Locale.ROOT), it);
            items.add(it);
            size += e.usize;
        }
    }

    /** One name of a path, with nothing that leads out of the folder or that a phone refuses. */
    private static String clean(String s) {
        s = s.replaceAll("[:*?\"<>|\\u0000-\\u001f\\u007f]", "_").trim();
        while (s.endsWith(".") || s.endsWith(" ")) s = s.substring(0, s.length() - 1); // also "." and ".."
        while (s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 200) { // the ending stays
            int dot = s.lastIndexOf('.');
            int cut = dot > 1 && s.length() - dot < 12 ? dot : s.length();
            s = s.substring(0, s.offsetByCodePoints(cut, -1)) + s.substring(cut);
        }
        return s;
    }

    /** A name for the folder that the files go into, such as "Trip" for the zips of one split, or "Bills +2". names: with no ".zip". */
    static String title(List<String> names) {
        Map<String, String> all = new TreeMap<>();
        for (String n : names) {
            String s = n.replaceAll("(?is)(\\.zip\\.\\d{3,4}|\\.z\\d{2,4})$", "").replaceAll("(?s)-part\\d{2,5}(-.*| ?\\(\\d+\\))?$", "").trim();
            if (s.isEmpty()) s = n;
            if (!all.containsKey(s.toLowerCase(Locale.ROOT))) all.put(s.toLowerCase(Locale.ROOT), s);
        }
        String first = all.isEmpty() ? "file" : all.values().iterator().next();
        return all.size() < 2 ? first : first + " +" + (all.size() - 1);
    }
}

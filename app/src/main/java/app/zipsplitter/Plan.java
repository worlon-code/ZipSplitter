package app.zipsplitter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Decides how a zip is split: under a size or into a number of zips, and by its files or by its main folders.
 * This class uses no Android code, so it can be tested on a computer.
 */
final class Plan {
    /** How the zips are filled: in the zip's order, as few as possible, main folders kept together, or a zip for each main folder. */
    static final int ORDER = 0, FEW = 1, TOGETHER = 2, EACH = 3;
    static final int MOST = 100; // the largest number of zips that can be asked for

    long limit;      // in bytes, when into is 0
    int into;        // the number of zips, or 0
    int fill;
    boolean whole;   // don't cut a file that is over the size. A number of zips goes by how many files there are

    /** apart: files that go in zips of their own, after the others. */
    List<Zip.Part> make(Zip.Archive zip, List<Zip.Entry> files, List<Zip.Entry> apart) throws Zip.Problem {
        List<Zip.Part> parts = files.isEmpty() ? new ArrayList<Zip.Part>() : into > 0 ? number(zip, files) : size(zip, files, limit, whole, fill);
        if (!apart.isEmpty()) for (Zip.Part p : Zip.plan(zip, apart, limit, true, whole)) { p.apart = true; parts.add(p); }
        return parts;
    }

    private static List<Zip.Part> size(Zip.Archive zip, List<Zip.Entry> files, long limit, boolean whole, int fill) throws Zip.Problem {
        if (fill == ORDER || fill == FEW) return Zip.plan(zip, files, limit, fill == FEW, whole);
        Map<String, List<Zip.Entry>> folders = folders(files);
        List<Zip.Part> parts = new ArrayList<>();
        if (fill == EACH) {
            for (Map.Entry<String, List<Zip.Entry>> f : folders.entrySet())
                for (Zip.Part p : Zip.plan(zip, f.getValue(), limit, false, whole)) { p.folder = f.getKey(); parts.add(p); }
            return parts;
        }
        List<List<Zip.Entry>> groups = new ArrayList<>();
        for (Map.Entry<String, List<Zip.Entry>> f : folders.entrySet()) {
            if (!f.getKey().isEmpty()) groups.add(f.getValue()); else for (Zip.Entry e : f.getValue()) groups.add(Collections.singletonList(e));
        }
        return Zip.planTogether(zip, groups, limit, false, whole);
    }

    /** Looks for the smallest size that gives no more than the number of zips asked for. That makes them about equally big. */
    private List<Zip.Part> number(Zip.Archive zip, List<Zip.Entry> files) throws Zip.Problem {
        int real = 0;
        for (Zip.Entry e : files) if (!e.folder) real++;
        boolean keep = real >= into; // with enough files there is no need to cut one
        int how = fill == EACH ? TOGETHER : fill;
        long high = Zip.zipSize(files, zip.comment) + 1000, low = 1;
        List<Zip.Part> best = size(zip, files, high, keep, how);
        while (low < high) {
            long mid = low + (high - low) / 2;
            List<Zip.Part> p = null;
            try { p = size(zip, files, mid, keep, how); } catch (Zip.Problem tooSmall) { /* a larger one then */ }
            if (p != null && p.size() <= into) { best = p; high = mid; } else low = mid + 1;
            if (high - low < high / 2000) break; // no one sees such a small difference
        }
        best = new ArrayList<>(best);
        for (Zip.Part p : best) if (p.kind == Zip.Kind.WHOLE) p.kind = Zip.Kind.ZIP; // there is no size to be over
        while (best.size() < into) {
            int big = -1;
            for (int i = 0; i < best.size(); i++) if (best.get(i).kind == Zip.Kind.ZIP && best.get(i).files() > 1 && (big < 0 || best.get(i).size > best.get(big).size)) big = i;
            if (big < 0) break;
            best.addAll(big, Zip.halves(best.remove(big)));
        }
        return best;
    }

    /** The files by main folder, each in the zip's order. A folder that holds the whole zip doesn't count. Files in no main folder have the key "". */
    static Map<String, List<Zip.Entry>> folders(List<Zip.Entry> files) {
        List<String> top = null;
        for (Zip.Entry e : files) {
            if (e.folder) continue;
            List<String> in = dirs(e);
            int k = 0;
            while (top != null && k < Math.min(top.size(), in.size()) && top.get(k).equals(in.get(k))) k++;
            top = top == null ? in : top.subList(0, k);
        }
        int depth = top == null ? 0 : top.size();
        Map<String, List<Zip.Entry>> all = new LinkedHashMap<>();
        for (Zip.Entry e : files) {
            List<String> in = dirs(e);
            String key = in.size() > depth ? in.get(depth) : "";
            List<Zip.Entry> l = all.get(key);
            if (l == null) all.put(key, l = new ArrayList<>());
            l.add(e);
        }
        return all;
    }

    /** The folders that a file is in, from the outside in. For a folder's own entry, that folder too. */
    private static List<String> dirs(Zip.Entry e) {
        List<String> names = new ArrayList<>(Arrays.asList(e.text.split("[/\\\\]")));
        names.removeAll(Collections.singleton(""));
        return e.folder || names.isEmpty() ? names : names.subList(0, names.size() - 1);
    }
}

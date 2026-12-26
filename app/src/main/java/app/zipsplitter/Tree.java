package app.zipsplitter;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The folders and files of a zip, each with a tick for whether it goes into the smaller zips. It uses no Android code. */
final class Tree {
    static final class Node {
        final String name;
        final Node up;
        final Zip.Entry file;                      // null for a folder
        final List<Node> folders = new ArrayList<>(0), leaves = new ArrayList<>(0);
        private final List<Zip.Entry> own = new ArrayList<>(0); // a folder's own entries in the zip
        boolean ticked = true;                     // counts for a file, and for a folder with no files in it
        int files, on;                             // of a folder, with those of the folders in it
        long size, onSize;
        private Node(String name, Node up, Zip.Entry file) { this.name = name; this.up = up; this.file = file; }

        boolean all() { return files == 0 ? ticked : on == files; }
        /** The folders in it, then the files, each in the zip's order. */
        List<Node> rows() { List<Node> l = new ArrayList<>(folders); l.addAll(leaves); return l; }
    }

    final Node root = new Node("", null, null);
    /** Where the list starts: a folder that holds the whole zip is opened already. */
    final Node start;
    private final List<Node> folders = new ArrayList<>(); // each after the one that holds it

    Tree(List<Zip.Entry> entries, BitSet out) {
        Zip.room(200L * entries.size());
        folders.add(root);
        Map<String, Node> known = new HashMap<>();
        for (Zip.Entry e : entries) {
            List<String> names = new ArrayList<>();
            for (String s : e.text.split("[/\\\\]")) if (!s.isEmpty()) names.add(s);
            int depth = e.folder ? names.size() : names.size() - 1;
            Node at = root;
            if (depth > 0) {
                Node have = known.get(join(names, depth));
                if (have != null) at = have;
                else {
                    StringBuilder path = new StringBuilder();
                    for (int k = 0; k < depth; k++) {
                        String key = path.append('/').append(names.get(k)).toString();
                        Node next = known.get(key);
                        if (next == null) { next = new Node(names.get(k), at, null); at.folders.add(next); folders.add(next); known.put(key, next); }
                        at = next;
                    }
                }
            }
            if (e.folder) { at.own.add(e); at.ticked = !out.get(e.i); continue; }
            Node leaf = new Node(names.isEmpty() ? "file" : names.get(names.size() - 1), at, e);
            leaf.ticked = !out.get(e.i);
            at.leaves.add(leaf);
        }
        count();
        Node s = root;
        while (s.leaves.isEmpty() && s.folders.size() == 1 && s.folders.get(0).files > 0) s = s.folders.get(0);
        start = s;
    }

    private static String join(List<String> names, int depth) {
        StringBuilder s = new StringBuilder();
        for (int k = 0; k < depth; k++) s.append('/').append(names.get(k));
        return s.toString();
    }

    private void count() {
        for (int k = folders.size() - 1; k >= 0; k--) { // the inner ones first
            Node n = folders.get(k);
            n.files = n.on = 0;
            n.size = n.onSize = 0;
            for (Node f : n.folders) { n.files += f.files; n.on += f.on; n.size += f.size; n.onSize += f.onSize; }
            for (Node f : n.leaves) {
                n.files++; n.size += f.file.csize;
                if (f.ticked) { n.on++; n.onSize += f.file.csize; }
            }
        }
    }

    /** Ticks a file, or a folder with all that is in it. */
    void tick(Node n, boolean on) {
        ArrayDeque<Node> todo = new ArrayDeque<>();
        todo.add(n);
        while (!todo.isEmpty()) {
            Node x = todo.poll();
            x.ticked = on;
            todo.addAll(x.folders);
            for (Node f : x.leaves) f.ticked = on;
        }
        count();
    }

    boolean none() {
        if (root.files > 0) return root.on == 0;
        for (Node n : folders) if (!n.own.isEmpty() && n.ticked) return false;
        return true;
    }

    /** The entries that stay behind, by their place in the zip. A folder goes along when a file in it does. */
    BitSet out() {
        BitSet out = new BitSet();
        for (Node n : folders) {
            for (Node f : n.leaves) if (!f.ticked) out.set(f.file.i);
            if (n.files > 0 ? n.on == 0 : !n.ticked) for (Zip.Entry e : n.own) out.set(e.i);
        }
        return out;
    }
}

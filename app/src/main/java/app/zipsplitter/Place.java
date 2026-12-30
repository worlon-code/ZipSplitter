package app.zipsplitter;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.StatFs;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import android.util.Log;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Where new files go: Downloads, or a folder that the person chose, such as one on an SD card.
 * A folder is named as "Download/Zip splitter/Trip/", or in a chosen place as that place's address, a line break, and "Zip splitter/Trip/".
 */
final class Place {
    static final String STORAGE = "com.android.externalstorage.documents";
    private static final String OURS = "Zip splitter";
    private static final int BOTH = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
    private static volatile boolean lost; // the chosen folder or its SD card is gone for now
    private static final Map<String, String> made = new HashMap<>(); // the folders that are surely there, by their names here
    private Place() {}

    /** Whether it is a folder in a chosen place, and not in Downloads. */
    static boolean far(String folder) { return folder.startsWith("content://"); }
    private static Uri tree(String folder) { return Uri.parse(folder.substring(0, folder.indexOf('\n'))); }
    private static String rest(String folder) { return folder.substring(folder.indexOf('\n') + 1); }

    private static boolean held(Context c, Uri tree) {
        for (UriPermission p : c.getContentResolver().getPersistedUriPermissions()) if (p.getUri().equals(tree) && p.isWritePermission() && p.isReadPermission()) return true;
        return false;
    }

    /** The folder that the person chose, or null for Downloads. */
    static Uri chosen(Context c) {
        String s = Prefs.place(c);
        return s == null || !held(c, Uri.parse(s)) ? null : Uri.parse(s);
    }

    /** Whether files go to Downloads for now, though the person chose another place. */
    static boolean gone(Context c) { return Prefs.place(c) != null && (lost || chosen(c) == null); }

    /** Looks whether the chosen folder is still there. Not for the main thread: a slow SD card takes a while. */
    static void look(Context c) {
        synchronized (made) { made.clear(); }
        Uri t = chosen(c);
        lost = t != null && !there(c, DocumentsContract.buildDocumentUriUsingTree(t, DocumentsContract.getTreeDocumentId(t)));
    }

    /** The folder that all new ones go in. */
    static String home(Context c) {
        Uri t = lost ? null : chosen(c);
        return t == null ? Files.HOME : home(t);
    }
    private static String home(Uri tree) { return tree + "\n" + (last(DocumentsContract.getTreeDocumentId(tree)).equalsIgnoreCase(OURS) ? "" : OURS + "/"); }
    private static String last(String id) { return id.substring(Math.max(id.lastIndexOf('/'), id.indexOf(':')) + 1); }

    /** Where the phone's picker opens. Its own Downloads list gives no folder that lasts, so it starts in the phone's storage. */
    static Uri start(Context c) {
        Uri t = chosen(c);
        return DocumentsContract.buildDocumentUri(STORAGE, t == null ? "primary:" : DocumentsContract.getTreeDocumentId(t));
    }

    /** Keeps a folder that the person chose in the phone's picker. False for one that isn't on the phone or an SD card. */
    static boolean take(Context c, Uri tree) {
        if (!STORAGE.equals(tree.getAuthority())) return false;
        String id = DocumentsContract.getTreeDocumentId(tree);
        if (id.equalsIgnoreCase("primary:Download") || id.equalsIgnoreCase("primary:Download/" + OURS)) { Prefs.place(c, null); return true; } // the usual place
        try {
            c.getContentResolver().takePersistableUriPermission(tree, BOTH);
        } catch (SecurityException e) {
            Log.w("ZipSplitter", e);
            return false;
        }
        lost = false;
        Prefs.place(c, tree.toString());
        return true;
    }

    /** A folder in words, such as "Download/Zip splitter/Trip" or "SD card/Zips/Zip splitter/Trip". */
    static String words(Context c, String folder) {
        String s = folder;
        if (far(folder)) {
            String id = DocumentsContract.getTreeDocumentId(tree(folder)), volume = id.substring(0, Math.max(0, id.indexOf(':'))), root = id.substring(id.indexOf(':') + 1);
            s = (root.isEmpty() ? "" : root + "/") + rest(folder);
            if (!volume.equals("primary")) s = card(c, volume) + "/" + s;
        }
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private static String card(Context c, String volume) {
        for (StorageVolume v : c.getSystemService(StorageManager.class).getStorageVolumes()) if (volume.equalsIgnoreCase(v.getUuid())) return v.getDescription(c);
        return volume;
    }

    /** What the phone's Files app calls a folder. */
    static Uri view(String folder) {
        String path = far(folder) ? child(DocumentsContract.getTreeDocumentId(tree(folder)), rest(folder)) : "primary:" + folder;
        return DocumentsContract.buildDocumentUri(STORAGE, path.endsWith("/") ? path.substring(0, path.length() - 1) : path);
    }

    private static String child(String parent, String name) { return parent.endsWith(":") || parent.endsWith("/") ? parent + name : parent + "/" + name; }

    static long free(String folder) {
        String id = far(folder) ? DocumentsContract.getTreeDocumentId(tree(folder)) : "primary:";
        if (id.startsWith("primary:")) return Files.free();
        try {
            return new StatFs("/storage/" + id.substring(0, id.indexOf(':'))).getAvailableBytes();
        } catch (RuntimeException e) { // it doesn't say, and saving fails if there is too little
            return Long.MAX_VALUE;
        }
    }

    private static boolean there(Context c, Uri doc) {
        try (Cursor q = c.getContentResolver().query(doc, new String[] {Document.COLUMN_DOCUMENT_ID}, null, null, null)) {
            return q != null && q.moveToFirst();
        } catch (RuntimeException none) { // that is how a missing file is told
            return false;
        }
    }

    /** Whether a folder in a chosen place is there already. */
    static boolean there(Context c, String folder) {
        Uri t = tree(folder);
        String id = DocumentsContract.getTreeDocumentId(t);
        for (String name : rest(folder).split("/")) if (!name.isEmpty()) id = child(id, plain(name));
        return there(c, DocumentsContract.buildDocumentUriUsingTree(t, id));
    }

    /** A name without what an SD card can't take. The phone would change the same letters by itself. */
    private static String plain(String name) {
        String s = name.replaceAll("[\\x00-\\x1f\\x7f\"*/:<>?\\\\|]", "_");
        while (s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 240) s = s.substring(0, s.offsetByCodePoints(s.length(), -1));
        return s.equals(".") || s.equals("..") ? "_" : s;
    }

    /** The address of a folder in a chosen place. Makes the ones that aren't there yet. */
    private static Uri folder(Context c, String folder) throws IOException {
        Uri t = tree(folder);
        String id = DocumentsContract.getTreeDocumentId(t), at = t + "\n";
        for (String name : rest(folder).split("/")) {
            if (name.isEmpty()) continue;
            at += name + "/";
            String next;
            synchronized (made) { next = made.get(at); }
            if (next == null) {
                next = child(id, plain(name));
                if (!there(c, DocumentsContract.buildDocumentUriUsingTree(t, next))) {
                    Uri now = DocumentsContract.createDocument(c.getContentResolver(), DocumentsContract.buildDocumentUriUsingTree(t, id), Document.MIME_TYPE_DIR, plain(name));
                    if (now == null) throw new FileNotFoundException();
                    next = DocumentsContract.getDocumentId(now);
                }
                synchronized (made) { made.put(at, next); }
            }
            id = next;
        }
        return DocumentsContract.buildDocumentUriUsingTree(t, id);
    }

    /** Saves one file in a chosen place. While it isn't checked yet its name ends in .part. */
    static Uri save(Context c, String folder, String name, String kind, Files.Writer writer, Files.Check check) throws IOException {
        ContentResolver r = c.getContentResolver();
        Uri uri;
        try {
            uri = DocumentsContract.createDocument(r, folder(c, folder), check == null ? kind : "application/octet-stream", check == null ? plain(name) : plain(name) + ".part");
        } catch (FileNotFoundException | RuntimeException e) {
            Log.w("ZipSplitter", e);
            throw new Zip.Problem(Zip.Why.NO_PLACE);
        }
        if (uri == null) throw new Zip.Problem(Zip.Why.NO_PLACE);
        boolean ok = false;
        try {
            Files.fill(c, uri, writer, check);
            if (check != null) {
                Uri now = DocumentsContract.renameDocument(r, uri, plain(name));
                if (now != null) uri = now;
            }
            ok = true;
            return uri;
        } finally {
            if (!ok) Files.remove(c, uri);
        }
    }

    /** The splits in all the places that the person ever chose. all: gets the number of each zip. False when a place can't be read now. */
    static boolean past(Context c, List<Files.Split> to, java.util.Set<String> all) {
        boolean whole = true;
        for (UriPermission p : c.getContentResolver().getPersistedUriPermissions()) {
            Uri t = p.getUri();
            if (!STORAGE.equals(t.getAuthority()) || !p.isReadPermission() || !DocumentsContract.isTreeUri(t)) continue;
            String home = home(t), id = DocumentsContract.getTreeDocumentId(t), ours = home.endsWith("\n") ? id : child(id, OURS);
            if (!there(c, DocumentsContract.buildDocumentUriUsingTree(t, ours))) { whole &= there(c, DocumentsContract.buildDocumentUriUsingTree(t, id)); continue; }
            try {
                for (String[] dir : list(c, t, ours)) {
                    if (!Document.MIME_TYPE_DIR.equals(dir[2]) || dir[1].equalsIgnoreCase(Files.MADE)) continue;
                    Files.Split s = new Files.Split();
                    s.key = s.path = home + dir[1] + "/";
                    s.title = dir[1];
                    for (String[] f : list(c, t, dir[0])) {
                        if (!f[1].toLowerCase(java.util.Locale.ROOT).endsWith(".zip") || Document.MIME_TYPE_DIR.equals(f[2]) || !all.add(f[0])) continue; // two chosen places can hold the same zip
                        long size = f[3] == null ? 0 : Long.parseLong(f[3]);
                        s.uris.add(DocumentsContract.buildDocumentUriUsingTree(t, f[0]));
                        s.names.add(f[1]);
                        s.sizes.add(size);
                        s.size += size;
                        s.at = Math.max(s.at, f[4] == null ? 0 : Long.parseLong(f[4]));
                    }
                    if (!s.uris.isEmpty()) to.add(s);
                }
            } catch (RuntimeException e) {
                Log.w("ZipSplitter", e);
                whole = false;
            }
        }
        return whole;
    }

    /** What is in a folder, by name: each as {number, name, kind, size, time}. */
    private static List<String[]> list(Context c, Uri tree, String id) {
        List<String[]> l = new ArrayList<>();
        String[] columns = {Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED};
        try (Cursor q = c.getContentResolver().query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), columns, null, null, null)) {
            if (q == null) throw new IllegalStateException("no list");
            while (q.moveToNext()) if (q.getString(1) != null) l.add(new String[] {q.getString(0), q.getString(1), q.getString(2), q.getString(3), q.getString(4)});
        }
        java.util.Collections.sort(l, new java.util.Comparator<String[]>() { @Override public int compare(String[] a, String[] b) { return a[1].compareTo(b[1]); } });
        return l;
    }

    /** Deletes a folder that has nothing in it any more. */
    static void tidy(Context c, String folder) {
        try {
            Uri t = tree(folder);
            String id = DocumentsContract.getTreeDocumentId(t);
            for (String name : rest(folder).split("/")) if (!name.isEmpty()) id = child(id, name);
            if (!id.equals(DocumentsContract.getTreeDocumentId(t)) && list(c, t, id).isEmpty()) Files.remove(c, DocumentsContract.buildDocumentUriUsingTree(t, id));
        } catch (RuntimeException e) { // it can stay
            Log.i("ZipSplitter", "The empty folder stays");
        }
    }
}

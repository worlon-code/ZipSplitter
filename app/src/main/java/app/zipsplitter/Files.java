package app.zipsplitter;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.StatFs;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.util.Log;
import android.webkit.MimeTypeMap;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Reading a picked file from any place in it, and saving new ones to Downloads or to the Place that the person chose. */
final class Files {
    static final String HOME = Environment.DIRECTORY_DOWNLOADS + "/Zip splitter/";
    static final String MADE = "Made";
    private Files() {}

    static final class Picked implements Zip.Source, Closeable {
        private final ParcelFileDescriptor fd;
        private final FileInputStream in;
        private final FileChannel channel;
        private final File copy;
        private Picked(ParcelFileDescriptor fd, File copy) { this.fd = fd; this.copy = copy; in = new FileInputStream(fd.getFileDescriptor()); channel = in.getChannel(); }
        @Override public long size() throws IOException { return channel.size(); }
        @Override public int read(long pos, byte[] b, int off, int len) throws IOException { return channel.read(ByteBuffer.wrap(b, off, len), pos); }
        @Override public void close() {
            try { in.close(); fd.close(); } catch (IOException ignored) { /* only read from */ }
            if (copy != null) copy.delete();
        }
    }

    /** Opens a picked file. One that comes as a stream, such as from some cloud apps, is first copied to the app's cache. */
    static Picked open(Context c, Uri uri, Zip.Progress progress) throws IOException {
        ContentResolver r = c.getContentResolver();
        try {
            ParcelFileDescriptor fd = r.openFileDescriptor(uri, "r");
            if (fd != null) {
                try {
                    Os.lseek(fd.getFileDescriptor(), 0, OsConstants.SEEK_SET);
                    if (OsConstants.S_ISREG(Os.fstat(fd.getFileDescriptor()).st_mode)) return new Picked(fd, null);
                } catch (ErrnoException notSeekable) { /* copy it instead */ }
                fd.close();
            }
            File copy = File.createTempFile("picked", ".zip", c.getCacheDir());
            boolean ok = false;
            try (InputStream in = r.openInputStream(uri); OutputStream out = new FileOutputStream(copy)) {
                if (in == null) throw new FileNotFoundException();
                byte[] b = new byte[1 << 18];
                for (int n; (n = in.read(b)) > 0; ) { out.write(b, 0, n); if (progress != null) progress.at(0); }
                ok = true;
            } finally {
                if (!ok) copy.delete();
            }
            return new Picked(ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY), copy);
        } catch (FileNotFoundException | SecurityException e) {
            throw new Zip.Problem(Zip.Why.CANT_OPEN);
        }
    }

    /** A zip in the app's cache. It is deleted when this closes. */
    static Picked own(File f) throws IOException { return new Picked(ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY), f); }

    /** Holds the changed photos of the open zip. Its file has no name any more, so the phone frees it when this closes or the app ends. */
    static final class Store implements Zip.Source, Closeable {
        private final RandomAccessFile file;
        private final FileChannel channel;
        Store(Context c) throws IOException {
            File f = File.createTempFile("picked", ".photos", c.getCacheDir());
            try { file = new RandomAccessFile(f, "rw"); } finally { if (!f.delete()) Log.w("ZipSplitter", "The photo store kept its name"); }
            channel = file.getChannel();
        }
        /** Adds bytes and gives the place where they start. */
        long add(byte[] b) throws IOException {
            long at = file.length();
            file.seek(at);
            file.write(b);
            return at;
        }
        @Override public long size() throws IOException { return channel.size(); }
        @Override public int read(long pos, byte[] b, int off, int len) throws IOException { return channel.read(ByteBuffer.wrap(b, off, len), pos); }
        @Override public void close() throws IOException { file.close(); }
    }

    static final OutputStream NOWHERE = new OutputStream() {
        @Override public void write(int b) {}
        @Override public void write(byte[] b, int o, int n) {}
    };

    /** A picked file's bytes, from the start. */
    static InputStream stream(Context c, Uri uri) throws IOException {
        try {
            InputStream in = c.getContentResolver().openInputStream(uri);
            if (in != null) return in;
        } catch (SecurityException gone) { /* said below */ }
        throw new Zip.Problem(Zip.Why.CANT_OPEN);
    }

    /** A picked file, for a new zip. */
    static Work.Pick pick(Context c, Uri uri) {
        Work.Pick p = new Work.Pick();
        p.name = fit(name(c, uri));
        long size = -1, time = 0;
        try (Cursor q = c.getContentResolver().query(uri, null, null, null, null)) {
            if (q != null && q.moveToFirst()) {
                int s = q.getColumnIndex(OpenableColumns.SIZE), t = q.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED);
                if (s >= 0 && !q.isNull(s)) size = q.getLong(s);
                if (t >= 0 && !q.isNull(t)) time = q.getLong(t);
            }
        } catch (RuntimeException ignored) { /* some apps tell neither */ }
        p.size = Math.max(0, size);
        p.files = 1;
        p.all.add(new Work.Src("", uri, size, time));
        return p;
    }

    /** A picked folder with all that is in it, for a new zip. */
    static Work.Pick tree(Context c, Uri tree, Zip.Progress progress) throws IOException {
        Work.Pick p = new Work.Pick();
        String root = DocumentsContract.getTreeDocumentId(tree);
        p.folder = true;
        p.name = fit(name(c, DocumentsContract.buildDocumentUriUsingTree(tree, root)));
        p.all.add(new Work.Src("", null, 0, 0));
        ArrayDeque<String[]> todo = new ArrayDeque<>();
        todo.add(new String[] {root, ""});
        String[] columns = {DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED};
        while (!todo.isEmpty()) {
            String[] at = todo.poll();
            progress.at(0);
            Zip.room(400L * p.all.size());
            try (Cursor q = c.getContentResolver().query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, at[0]), columns, null, null, null)) {
                if (q == null) throw new Zip.Problem(Zip.Why.CANT_OPEN);
                while (q.moveToNext()) {
                    String path = at[1] + "/" + fit(q.getString(1));
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(q.getString(2))) {
                        p.all.add(new Work.Src(path, null, 0, q.getLong(4)));
                        todo.add(new String[] {q.getString(0), path});
                    } else {
                        long size = q.isNull(3) ? -1 : q.getLong(3);
                        p.all.add(new Work.Src(path, DocumentsContract.buildDocumentUriUsingTree(tree, q.getString(0)), size, q.getLong(4)));
                        p.size += Math.max(0, size);
                        p.files++;
                    }
                }
            } catch (SecurityException gone) {
                throw new Zip.Problem(Zip.Why.CANT_OPEN);
            }
        }
        return p;
    }

    /** One name in a zip's path, with nothing that would lead elsewhere. */
    private static String fit(String name) {
        String s = name == null ? "" : name.replace('/', '_').replace('\\', '_').trim();
        return s.isEmpty() || s.equals(".") || s.equals("..") ? "file" : s;
    }

    static void clearCache(Context c) {
        File[] old = c.getCacheDir().listFiles();
        if (old != null) for (File f : old) if (f.getName().startsWith("picked")) f.delete();
    }

    static String name(Context c, Uri uri) {
        try (Cursor q = c.getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst() && q.getString(0) != null) return q.getString(0);
        } catch (RuntimeException ignored) { /* some apps give no name */ }
        String last = uri.getLastPathSegment();
        return last == null ? "file.zip" : last;
    }

    /** The picked file's name with no ending, fit for a folder and for the names of its parts. */
    static String base(String name) {
        String s = Zip.plainName(name).replaceAll("(?i)\\.zip$", "").trim();
        while (s.startsWith(".")) s = s.substring(1);
        if (s.length() > 60) s = s.substring(0, s.offsetByCodePoints(0, s.codePointCount(0, 60)));
        while (s.endsWith(".") || s.endsWith(" ")) s = s.substring(0, s.length() - 1);
        return s.isEmpty() ? "file" : s;
    }

    static long free() {
        return new StatFs(Environment.getExternalStorageDirectory().getPath()).getAvailableBytes();
    }

    /** Where the zips that the person makes go. */
    static String newZips(Context c) { return Place.home(c) + MADE + "/"; }

    /** A folder that this app hasn't used yet, so a second go never mixes with the first. */
    static String folder(Context c, String base) {
        for (int k = base.equalsIgnoreCase(MADE) ? 2 : 1; ; k++) { // that folder is for new zips
            String path = Place.home(c) + base + (k == 1 ? "" : " (" + k + ")") + "/";
            if (Place.far(path)) {
                if (Place.there(c, path)) continue;
                return path;
            }
            try (Cursor q = c.getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, new String[] {MediaStore.Downloads._ID},
                    MediaStore.Downloads.RELATIVE_PATH + " LIKE ? ESCAPE '\\'", new String[] {path.replaceAll("[\\\\%_]", "\\\\$0") + "%"}, null)) {
                if (q == null || q.getCount() == 0) return path;
            }
        }
    }

    /** The zips of one earlier split, or one file that was rejoined. */
    static final class Split {
        String key, title, path;
        long size, at;
        final List<Uri> uris = new ArrayList<>();
        final List<String> names = new ArrayList<>();
        final List<Long> sizes = new ArrayList<>();
    }

    /** What this app saved and is still there, the newest first. It needs no permission for its own files. */
    static List<Split> past(Context c) {
        Map<String, Split> all = new HashMap<>();
        List<Split> l = new ArrayList<>();
        Uri home = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        Set<String> there = new HashSet<>();
        try (Cursor q = c.getContentResolver().query(home, new String[] {MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME, MediaStore.Downloads.SIZE, MediaStore.Downloads.DATE_ADDED, MediaStore.Downloads.RELATIVE_PATH},
                MediaStore.Downloads.RELATIVE_PATH + " LIKE ? AND " + MediaStore.Downloads.IS_PENDING + "=0", new String[] {HOME + "%"}, MediaStore.Downloads.DISPLAY_NAME)) {
            if (q == null) return l;
            while (q.moveToNext()) {
                String path = q.getString(4), name = q.getString(1);
                if (path == null || name == null) continue;
                if (path.indexOf('/', HOME.length()) != path.length() - 1 && path.length() > HOME.length()) continue; // files that came out of zips
                if (path.equalsIgnoreCase(HOME + MADE + "/")) continue; // zips that the person made are no split
                boolean alone = path.length() <= HOME.length();
                String key = alone ? path + name : path;
                Split s = all.get(key);
                if (s == null) {
                    s = new Split();
                    s.key = key; s.path = path; s.title = alone ? name : path.substring(HOME.length(), path.length() - 1);
                    all.put(key, s);
                    l.add(s);
                }
                there.add(q.getString(0));
                s.uris.add(Uri.withAppendedPath(home, q.getString(0)));
                s.names.add(name);
                s.sizes.add(q.getLong(2));
                s.size += q.getLong(2);
                s.at = Math.max(s.at, q.getLong(3) * 1000);
            }
        } catch (RuntimeException e) {
            Log.w("ZipSplitter", e);
            return l;
        }
        boolean whole = Place.past(c, l, there);
        Set<String> marked = Prefs.shared(c);
        if (!whole) for (String id : marked) if (id.indexOf(':') >= 0) there.add(id); // an SD card may be out for now
        if (marked.retainAll(there)) Prefs.shared(c, marked); // some were deleted in another app
        java.util.Collections.sort(l, new java.util.Comparator<Split>() {
            @Override public int compare(Split a, Split b) { return Long.compare(b.at, a.at); }
        });
        return l;
    }

    /** Deletes the zips of a split for good, and its folder once that is empty. Gives those that are gone. */
    static List<Uri> delete(Context c, Split s) {
        List<Uri> gone = new ArrayList<>();
        for (Uri u : s.uris) {
            if (remove(c, u)) gone.add(u);
        }
        if (Place.far(s.path)) Place.tidy(c, s.path);
        else if (gone.size() == s.uris.size() && s.path.length() > HOME.length()) {
            @SuppressWarnings("deprecation") File dir = new File(Environment.getExternalStorageDirectory(), s.path);
            if (!dir.delete()) Log.i("ZipSplitter", "The empty folder stays"); // Android 10 keeps it
        }
        return gone;
    }

    /** Deletes one file for good. False when the phone doesn't let this app do it. */
    static boolean remove(Context c, Uri u) {
        try {
            if (DocumentsContract.isDocumentUri(c, u)) return DocumentsContract.deleteDocument(c.getContentResolver(), u);
            c.getContentResolver().delete(u, null, null);
            return true;
        } catch (FileNotFoundException already) {
            return true;
        } catch (RuntimeException e) {
            Log.w("ZipSplitter", e);
            return false;
        }
    }

    /** Whether this app may delete a zip that the person opened: one on the phone or an SD card that came with leave to change it, or one that the app made. */
    static boolean mayRemove(Context c, Uri u) {
        try {
            if (!DocumentsContract.isDocumentUri(c, u)) {
                if (!MediaStore.AUTHORITY.equals(u.getAuthority())) return false;
                try (Cursor q = c.getContentResolver().query(u, new String[] {MediaStore.MediaColumns.OWNER_PACKAGE_NAME}, null, null, null)) {
                    return q != null && q.moveToFirst() && c.getPackageName().equals(q.getString(0));
                }
            }
            String a = u.getAuthority();
            if (!Place.STORAGE.equals(a) && !"com.android.providers.downloads.documents".equals(a) && !"com.android.providers.media.documents".equals(a)) return false; // a cloud app's zip takes no space here
            if (c.checkUriPermission(u, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != PackageManager.PERMISSION_GRANTED) return false;
            try (Cursor q = c.getContentResolver().query(u, new String[] {DocumentsContract.Document.COLUMN_FLAGS}, null, null, null)) {
                return q != null && q.moveToFirst() && (q.getInt(0) & DocumentsContract.Document.FLAG_SUPPORTS_DELETE) != 0;
            }
        } catch (RuntimeException e) {
            return false;
        }
    }

    interface Writer { void write(OutputStream out) throws IOException; }
    /** Reads a saved file back, and throws when it isn't right. */
    interface Check { void check(Picked back) throws IOException; }

    /** The kind of file that a name's ending tells. */
    static String kind(String name) {
        String k = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT));
        return k == null ? "application/octet-stream" : k;
    }

    /** Writes a new file, and reads it back for its check. */
    static void fill(Context c, Uri uri, Writer writer, Check check) throws IOException {
        try (ParcelFileDescriptor fd = c.getContentResolver().openFileDescriptor(uri, "rw")) {
            if (fd == null) throw new Zip.Problem(Zip.Why.NO_DOWNLOADS);
            OutputStream out = new BufferedOutputStream(new FileOutputStream(fd.getFileDescriptor()), 1 << 17);
            writer.write(out);
            out.flush();
            if (check != null) fd.getFileDescriptor().sync();
        }
        if (check != null) try (Picked back = open(c, uri, null)) { check.check(back); }
    }

    /** Saves one file. It shows up in Downloads only once it is whole and has passed its check. kind: null to go by the name's ending. */
    static Uri save(Context c, String folder, String name, String kind, Writer writer, Check check) throws IOException {
        if (kind == null) kind = kind(name);
        if (Place.far(folder)) return Place.save(c, folder, name, kind, writer, check);
        ContentResolver r = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, name);
        v.put(MediaStore.Downloads.MIME_TYPE, kind);
        v.put(MediaStore.Downloads.RELATIVE_PATH, folder);
        v.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri uri = null;
        boolean ok = false;
        try {
            uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new Zip.Problem(Zip.Why.NO_DOWNLOADS);
            fill(c, uri, writer, check);
            v.clear();
            v.put(MediaStore.Downloads.IS_PENDING, 0);
            r.update(uri, v, null, null);
            ok = true;
            return uri;
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw new Zip.Problem(Zip.Why.NO_DOWNLOADS);
        } finally {
            if (!ok && uri != null) r.delete(uri, null, null);
        }
    }
}

package app.zipsplitter;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.os.StatFs;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;

import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;

/** Reading a picked file from any place in it, and saving new ones to Downloads. */
final class Files {
    static final String HOME = Environment.DIRECTORY_DOWNLOADS + "/Zip splitter/";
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
            throw new Zip.Problem("That file can’t be opened. Choose it again.");
        }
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

    /** A folder in Downloads that this app hasn't used yet, so a second go never mixes with the first. */
    static String folder(Context c, String base) {
        for (int k = 1; ; k++) {
            String path = HOME + base + (k == 1 ? "" : " (" + k + ")") + "/";
            try (Cursor q = c.getContentResolver().query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, new String[] {MediaStore.Downloads._ID},
                    MediaStore.Downloads.RELATIVE_PATH + "=?", new String[] {path}, null)) {
                if (q == null || q.getCount() == 0) return path;
            }
        }
    }

    interface Writer { void write(OutputStream out) throws IOException; }

    /** Saves one file. It shows up in Downloads only once it is whole and has passed its check. */
    static Uri save(Context c, String folder, String name, Writer writer, Zip.Part check) throws IOException {
        ContentResolver r = c.getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.Downloads.DISPLAY_NAME, name);
        v.put(MediaStore.Downloads.MIME_TYPE, "application/zip");
        v.put(MediaStore.Downloads.RELATIVE_PATH, folder);
        v.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri uri = null;
        boolean ok = false;
        try {
            uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new Zip.Problem("Your phone didn’t allow a new file in Downloads.");
            try (ParcelFileDescriptor fd = r.openFileDescriptor(uri, "rw")) {
                if (fd == null) throw new Zip.Problem("Your phone didn’t allow a new file in Downloads.");
                OutputStream out = new BufferedOutputStream(new FileOutputStream(fd.getFileDescriptor()), 1 << 17);
                writer.write(out);
                out.flush();
                fd.getFileDescriptor().sync();
            }
            if (check != null) try (Picked back = open(c, uri, null)) { Zip.check(back, check); }
            v.clear();
            v.put(MediaStore.Downloads.IS_PENDING, 0);
            r.update(uri, v, null, null);
            ok = true;
            return uri;
        } catch (IllegalStateException | IllegalArgumentException e) {
            throw new Zip.Problem("Your phone didn’t allow a new file in Downloads.");
        } finally {
            if (!ok && uri != null) r.delete(uri, null, null);
        }
    }
}

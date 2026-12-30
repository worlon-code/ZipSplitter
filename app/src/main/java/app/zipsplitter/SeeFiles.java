package app.zipsplitter;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

/** Lets another app read the one file that the person opens in it from SeeActivity. Nobody else gets in, and nothing can be changed. */
public final class SeeFiles extends ContentProvider {
    private static final String HOST = "app.zipsplitter.see";

    static Uri of(File f, String name) { return new Uri.Builder().scheme("content").authority(HOST).appendPath(f.getName()).appendPath(name).build(); }

    private File file(Uri u) {
        List<String> path = u.getPathSegments();
        if (path.size() != 2 || !path.get(0).matches("picked-see[A-Za-z0-9.-]*")) return null;
        File f = new File(getContext().getCacheDir(), path.get(0));
        return f.isFile() ? f : null;
    }

    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri u) { return Files.kind(String.valueOf(u.getLastPathSegment())); }

    @Override public ParcelFileDescriptor openFile(Uri u, String mode) throws FileNotFoundException {
        File f = file(u);
        if (f == null || !"r".equals(mode)) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri u, String[] columns, String where, String[] args, String order) {
        File f = file(u);
        String[] all = columns != null ? columns : new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor c = new MatrixCursor(all);
        if (f == null) return c;
        MatrixCursor.RowBuilder row = c.newRow();
        for (String s : all) row.add(OpenableColumns.DISPLAY_NAME.equals(s) ? u.getLastPathSegment() : OpenableColumns.SIZE.equals(s) ? (Object) f.length() : null);
        return c;
    }

    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String where, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String where, String[] args) { throw new UnsupportedOperationException(); }
}

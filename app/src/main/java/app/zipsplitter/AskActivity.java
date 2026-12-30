package app.zipsplitter;

import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.view.View;

/** A zip from another app, or picked from the widget: unzip it, or split it? */
public final class AskActivity extends Screen {
    static final String PICK = "app.zipsplitter.PICK";

    private Uri zip;
    private boolean picking; // the file picker is open for a tap on the widget

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.ask, R.string.unzip_or_split);
        row(R.id.go_open, getText(R.string.open_head), getText(R.string.ask_unzip));
        row(R.id.go_split, getText(R.string.ask_split_head), getText(R.string.ask_split));
        taps(R.id.go_open, R.id.go_split);
        if (old != null) { zip = old.getParcelable("zip"); picking = old.getBoolean("picking"); } else take(getIntent());
        if (zip == null && !picking) leave();
    }

    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); b.putParcelable("zip", zip); b.putBoolean("picking", picking); }

    private void take(Intent i) {
        if (i == null || i.getAction() == null || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        if (PICK.equals(i.getAction())) {
            if (work.busy) toast(R.string.still_busy); else picking = pick(ZIP);
            return;
        }
        ClipData c = i.getClipData();
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(i.getAction())) uri = i.getData();
        if (Intent.ACTION_SEND.equals(i.getAction())) uri = c != null && c.getItemCount() > 0 ? c.getItemAt(0).getUri() : (Uri) i.getParcelableExtra(Intent.EXTRA_STREAM);
        if (uri != null && "content".equals(uri.getScheme())) zip = uri;
    }

    @Override void draw() { if (zip != null) text(R.id.name, Files.name(this, zip)); }

    @Override public void onClick(View v) {
        if (work.busy) { toast(R.string.still_busy); return; }
        // the other app let only this screen read the zip, so it has to be passed on
        boolean change = checkUriPermission(zip, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED; // to delete it later, if they want
        startActivity(new Intent(this, v.getId() == R.id.go_open ? OpenActivity.class : SplitActivity.class).setAction(Intent.ACTION_VIEW)
                .setDataAndType(zip, "application/zip").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | (change ? Intent.FLAG_GRANT_WRITE_URI_PERMISSION : 0)));
        finish();
    }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        picking = false;
        if (result == RESULT_OK && data != null) zip = data.getData();
        if (zip == null) leave(); else draw();
    }

    /** Without a zip there is nothing to ask. */
    private void leave() {
        if (isTaskRoot()) startActivity(new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER));
        finish();
    }
}

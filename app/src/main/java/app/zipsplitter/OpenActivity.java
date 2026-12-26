package app.zipsplitter;

import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Opens several zips into one folder, and puts files that were cut into pieces back together. */
public final class OpenActivity extends Screen {
    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.open, R.string.open_head);
        taps(R.id.main, R.id.show);
        if (old == null) take(getIntent());
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); take(i); }

    /** Another app shares some zips with this screen. */
    private void take(Intent i) {
        if (i == null || !Intent.ACTION_SEND_MULTIPLE.equals(i.getAction()) || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        if (work.busy) toast(R.string.still_busy); else open(i);
    }

    private void open(Intent i) {
        List<Uri> all = new ArrayList<>();
        ClipData c = i.getClipData();
        if (c != null) for (int k = 0; k < c.getItemCount(); k++) all.add(c.getItemAt(k).getUri());
        else if (i.getData() != null) all.add(i.getData());
        for (int k = all.size() - 1; k >= 0; k--) if (all.get(k) == null || !"content".equals(all.get(k).getScheme())) all.remove(k);
        work.join(all);
    }

    @Override void draw() {
        boolean mine = work.busy && work.job == Work.Job.JOIN;
        awake(mine && !work.away);
        text(R.id.head, mine ? getString(R.string.listed, work.busyText, work.busyName) + ". " + getString(work.away ? R.string.may_leave : R.string.keep_open) : getText(R.string.open_text));
        show(R.id.busy_bar, mine);
        ((ProgressBar) findViewById(R.id.busy_bar)).setProgress(work.share);
        show(R.id.message, !mine && work.joined != null);
        if (work.joined != null) text(R.id.message, work.joined);
        ((TextView) findViewById(R.id.message)).setTextColor(getColor(work.joinedBad ? R.color.bad : R.color.ink));
        show(R.id.show, !mine && work.joinedFolder != null);
        text(R.id.main, getText(mine ? R.string.stop : R.string.open_pick));
        can(R.id.main, mine || !work.busy);
    }

    @Override public void onClick(View v) {
        if (v.getId() == R.id.show) showFolder(work.joinedFolder);
        else if (work.busy) work.stop();
        else pick(ZIPS);
    }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        if (what == ZIPS && result == RESULT_OK && data != null) open(data);
    }

    /** Back to the first screen, also when another app opened this one. */
    @Override public void onBackPressed() {
        if (isTaskRoot()) startActivity(new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER));
        finish();
    }
}

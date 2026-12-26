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

/** Puts a file that was cut into pieces back together. */
public final class RejoinActivity extends Screen {
    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.rejoin, R.string.rejoin_head);
        taps(R.id.main);
    }

    @Override void draw() {
        boolean mine = work.busy && work.job == Work.Job.REJOIN;
        awake(mine && !work.away);
        text(R.id.head, mine ? getString(R.string.listed, work.busyText, work.busyName) + ". " + getString(work.away ? R.string.may_leave : R.string.keep_open) : getText(R.string.rejoin_text));
        show(R.id.busy_bar, mine);
        ((ProgressBar) findViewById(R.id.busy_bar)).setProgress(work.share);
        show(R.id.message, !mine && work.joined != null);
        if (work.joined != null) text(R.id.message, work.joined);
        ((TextView) findViewById(R.id.message)).setTextColor(getColor(work.joinedBad ? R.color.bad : R.color.ink));
        text(R.id.main, getText(mine ? R.string.stop : R.string.rejoin_pick));
        can(R.id.main, mine || !work.busy);
    }

    @Override public void onClick(View v) { if (work.busy) work.stop(); else pick(PIECES); }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        if (what != PIECES || result != RESULT_OK || data == null) return;
        List<Uri> all = new ArrayList<>();
        ClipData c = data.getClipData();
        if (c != null) for (int i = 0; i < c.getItemCount(); i++) all.add(c.getItemAt(i).getUri());
        else if (data.getData() != null) all.add(data.getData());
        work.rejoin(all);
    }
}

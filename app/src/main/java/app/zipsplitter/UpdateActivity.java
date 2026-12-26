package app.zipsplitter;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** The version there is, what is new in the next one, and the button that gets it. */
public final class UpdateActivity extends Screen {
    private static final int ALLOW = 3;

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.update, R.string.update_head);
        taps(R.id.main);
        if (old == null && Update.get(this).state == Update.State.IDLE) update.check(false);
    }

    @Override protected void onStart() { super.onStart(); update.back(); }

    @Override void draw() {
        Update.State s = update.state;
        boolean moving = s == Update.State.LOADING || s == Update.State.INSTALLING, checking = s == Update.State.CHECKING, failed = s == Update.State.FAILED;
        boolean next = update.version != null;
        String mine = getString(R.string.version_now, update.installed());
        text(R.id.head, next ? getString(R.string.version_ready, update.version) : checking ? getString(R.string.update_checking) : s == Update.State.NEWEST ? getString(R.string.version_newest, update.installed()) : mine);
        show(R.id.sub, moving || failed || next || checking);
        text(R.id.sub, moving ? getString(R.string.update_getting, update.version) : failed ? update.problem : checking && next ? getString(R.string.update_checking) : mine);
        ((TextView) findViewById(R.id.sub)).setTextColor(getColor(failed ? R.color.bad : R.color.on_field));
        show(R.id.busy_bar, moving);
        ((ProgressBar) findViewById(R.id.busy_bar)).setProgress(s == Update.State.INSTALLING ? 1000 : update.share);

        LinearLayout news = findViewById(R.id.news);
        show(R.id.news_box, next && !update.news.isEmpty());
        if (!update.news.equals(news.getTag())) {
            news.setTag(update.news);
            news.removeAllViews();
            for (String l : update.news.split("\n")) {
                View v = getLayoutInflater().inflate(R.layout.row_news, news, false);
                ((TextView) v.findViewById(R.id.n_text)).setText(l);
                news.addView(v);
            }
        }
        text(R.id.main, next ? getString(R.string.update_to, update.version) : getText(R.string.update_check));
        can(R.id.main, !moving && !checking && !(next && work.busy)); // an install closes the app
    }

    @Override public void onClick(View v) { if (update.version == null) update.check(false); else install(); }

    /** Android lets an app install its own updates only once the person has allowed it in Settings. */
    private void install() {
        if (work.busy) return;
        if (getPackageManager().canRequestPackageInstalls()) { update.install(); return; }
        toast(R.string.update_allow);
        try {
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())), ALLOW);
        } catch (ActivityNotFoundException e) {
            toast(R.string.update_never);
        }
    }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        if (what == ALLOW && getPackageManager().canRequestPackageInstalls() && !work.busy) update.install();
    }
}

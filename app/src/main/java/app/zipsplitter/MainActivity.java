package app.zipsplitter;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.View;
import android.widget.TextView;

/** The first screen: the size, the button that picks a zip, and the way to everything else. */
public final class MainActivity extends Screen {
    private static final String SPLIT = "app.zipsplitter.SPLIT"; // from the app's icon, as in shortcuts.xml
    private static final String STAR = "star";
    private boolean star; // it asks for one now

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.home, 0);
        show(R.id.back, false);
        findViewById(R.id.bar).setPaddingRelative(getResources().getDimensionPixelSize(R.dimen.side) - getResources().getDimensionPixelSize(R.dimen.nudge), findViewById(R.id.bar).getPaddingTop(), 0, findViewById(R.id.bar).getPaddingBottom());
        taps(R.id.size_open, R.id.more_sizes, R.id.choose, R.id.go_update, R.id.go_zip, R.id.go_past, R.id.go_open, R.id.go_make, R.id.go_settings, R.id.star_go, R.id.star_no);
        star = old != null && old.getBoolean(STAR);
        row(R.id.go_past, getText(R.string.past_head), getText(R.string.past_text));
        row(R.id.go_settings, getText(R.string.settings), getText(Build.VERSION.SDK_INT >= 33 ? R.string.settings_text : R.string.settings_text_old));
        if (old == null && SPLIT.equals(getIntent().getAction()) && (getIntent().getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) {
            if (work.busy) toast(R.string.still_busy); else pick(ZIP);
        }
        if (old == null) SizeWidget.refresh(this); // it may still show another language
    }

    /** Opens a screen from outside the app, with this one under it. */
    static PendingIntent with(Context c, Intent screen, int code) {
        Intent home = new Intent(c, MainActivity.class).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return PendingIntent.getActivities(c, code, new Intent[] {home, screen}, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    @Override protected void onStart() {
        if (!SPLIT.equals(getIntent().getAction()) && About.ask(Prefs.starred(this), update.installed(), work.busy)) { // from the icon it goes straight to a zip
            star = true;
            Prefs.starred(this, update.installed());
        }
        super.onStart();
        update.checkQuietly();
    }

    @Override protected void onStop() {
        super.onStop();
        if (!isChangingConfigurations()) star = false; // it was there to see, and does not come back
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean(STAR, star);
    }

    @Override void draw() {
        show(R.id.star, star && !work.busy);
        int into = Prefs.into(this);
        String size = into > 0 ? Ui.count(into) : Prefs.size(this);
        int app = Prefs.app(this);
        TextView number = findViewById(R.id.size);
        number.setTextSize(TypedValue.COMPLEX_UNIT_SP, size.length() > 4 ? 48 : 84);
        text(R.id.size, size.isEmpty() ? "?" : size);
        findViewById(R.id.size_open).setContentDescription(getString(into > 0 ? R.string.change_into : R.string.change_size, size));
        text(R.id.size_head, getText(into > 0 ? R.string.split_into : R.string.keep_under));
        text(R.id.size_unit, getText(into > 0 ? R.string.into_unit : R.string.mb));
        show(R.id.size_app, app >= 0);
        if (app >= 0) text(R.id.size_app, Prefs.named(this, app)[0]);
        Keys.draw(this, app < 0 && into == 0 ? size : null, !work.busy, this);
        can(R.id.choose, !work.busy);
        can(R.id.more_sizes, !work.busy);
        findViewById(R.id.size_open).setEnabled(!work.busy);

        show(R.id.go_update, update.version != null);
        row(R.id.go_update, getString(R.string.version_ready, update.version), getText(R.string.see_new));
        boolean mine = work.splitting();
        show(R.id.go_zip, mine || work.zip != null || work.message != null);
        row(R.id.go_zip, work.title == null ? getText(R.string.split_head) : work.title, mine ? work.busyText : work.zip == null ? getText(R.string.now_problem)
                : work.allSaved() ? getText(R.string.now_saved) : getText(R.string.now_unsaved));
        row(R.id.go_open, getText(R.string.open_head), work.busy && work.job == Work.Job.JOIN ? work.busyText : getText(R.string.open_short));
        row(R.id.go_make, getText(R.string.make_head), work.busy && work.job == Work.Job.MAKE ? work.busyText : getText(R.string.make_short));
    }

    @Override public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.key) {
            Prefs.size(this, String.valueOf(v.getTag()));
            SizeWidget.refresh(this);
            draw();
        }
        else if (id == R.id.star_no || id == R.id.star_go) {
            star = false;
            draw();
            if (id == R.id.star_go) web(About.STAR);
        }
        else if (id == R.id.choose) pick(ZIP);
        else if (id == R.id.size_open || id == R.id.more_sizes) go(SizeActivity.class);
        else if (id == R.id.go_zip) go(SplitActivity.class);
        else if (id == R.id.go_past) go(PastActivity.class);
        else if (id == R.id.go_open) go(OpenActivity.class);
        else if (id == R.id.go_make) go(MakeActivity.class);
        else if (id == R.id.go_settings) go(SettingsActivity.class);
        else if (id == R.id.go_update) go(UpdateActivity.class);
    }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        if (what != ZIP || result != RESULT_OK || data == null || data.getData() == null || work.busy) return;
        work.open(data.getData());
        go(SplitActivity.class);
    }
}

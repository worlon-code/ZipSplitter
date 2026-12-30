package app.zipsplitter;

import android.appwidget.AppWidgetManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Switch;

import java.util.Locale;

/** The widget, the language, where to save, updates, the note that goes along with a zip, and who made the app. */
public final class SettingsActivity extends Screen {
    private static final int FOLDER = 3;

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.settings, R.string.settings);
        taps(R.id.go_widget, R.id.go_saved, R.id.go_where, R.id.go_language, R.id.go_update, R.id.note, R.id.inside, R.id.dev, R.id.dev_go, R.id.app_video, R.id.app_html, R.id.app_pdf);
        AppWidgetManager m = getSystemService(AppWidgetManager.class);
        show(R.id.go_widget, m != null && m.isRequestPinAppWidgetSupported());
        show(R.id.go_language, Build.VERSION.SDK_INT >= 33); // older phones have one language for all apps
        row(R.id.go_widget, getText(R.string.widget_head), getText(R.string.widget_text));
        row(R.id.go_saved, getText(R.string.saved_head), getText(R.string.saved_text));
        Locale l = getResources().getConfiguration().getLocales().get(0);
        row(R.id.go_language, getText(R.string.language), new Locale(getString(R.string.language_code)).getDisplayLanguage(l));
        text(R.id.dev_name, About.NAME);
        text(R.id.dev_link, About.SHORT);
        row(R.id.app_video, getText(R.string.app_video), getText(R.string.app_video_text));
        row(R.id.app_html, getText(R.string.app_html), getText(R.string.app_html_text));
        row(R.id.app_pdf, getText(R.string.app_pdf), getText(R.string.app_pdf_text));
        findViewById(R.id.note).setAccessibilityDelegate(new Toggle(R.id.note_on));
        findViewById(R.id.inside).setAccessibilityDelegate(new Toggle(R.id.inside_on));
    }

    /** Tells a screen reader that the whole row is the switch. */
    private final class Toggle extends View.AccessibilityDelegate {
        private final int on;
        Toggle(int on) { this.on = on; }
        @Override public void onInitializeAccessibilityNodeInfo(View v, AccessibilityNodeInfo i) {
            super.onInitializeAccessibilityNodeInfo(v, i);
            i.setClassName(Switch.class.getName());
            i.setCheckable(true);
            i.setChecked(((Switch) v.findViewById(on)).isChecked());
        }
    }

    @Override void draw() {
        row(R.id.go_update, getText(R.string.update_head), update.version != null ? getString(R.string.version_ready, update.version) : getString(R.string.version_now, update.installed()));
        row(R.id.go_where, getText(R.string.place_head), Place.gone(this) ? getText(R.string.place_gone) : Place.words(this, Place.home(this)));
        ((Switch) findViewById(R.id.note_on)).setChecked(Prefs.note(this));
        ((Switch) findViewById(R.id.inside_on)).setChecked(Prefs.inside(this));
        can(R.id.inside, Prefs.note(this)); // it is a part of the note
    }

    @Override public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.note) { Prefs.note(this, !Prefs.note(this)); draw(); }
        else if (id == R.id.inside) { Prefs.inside(this, !Prefs.inside(this)); draw(); }
        else if (id == R.id.go_update) go(UpdateActivity.class);
        else if (id == R.id.go_saved) go(SavedActivity.class);
        else if (id == R.id.go_where) choose(getText(R.string.place_head), new int[] {R.string.place_downloads, R.string.place_other}, Prefs.place(this) == null ? 0 : 1, new Choice() {
            @Override public void take(int answer) { if (answer == 0) { Prefs.place(SettingsActivity.this, null); draw(); } else folder(); }
        });
        else if (id == R.id.dev || id == R.id.dev_go) web(About.HOME);
        else if (id == R.id.app_video) web(About.VIDEO);
        else if (id == R.id.app_html) web(About.HTML);
        else if (id == R.id.app_pdf) web(About.PDF);
        else if (id == R.id.go_language) language();
        else if (id == R.id.go_widget) {
            AppWidgetManager m = getSystemService(AppWidgetManager.class);
            if (m == null || !m.requestPinAppWidget(new ComponentName(this, SizeWidget.class), null, null)) toast(R.string.widget_by_hand);
        }
    }

    private void folder() {
        try {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI, Place.start(this)), FOLDER);
        } catch (ActivityNotFoundException e) {
            toast(R.string.no_picker);
        }
    }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        if (what != FOLDER || result != RESULT_OK || data == null || data.getData() == null) return;
        if (!Place.take(this, data.getData())) toast(R.string.place_bad);
        draw();
    }

    private void language() {
        Uri me = Uri.parse("package:" + getPackageName());
        try {
            startActivity(new Intent(Settings.ACTION_APP_LOCALE_SETTINGS, me));
        } catch (ActivityNotFoundException e) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, me));
        }
    }
}

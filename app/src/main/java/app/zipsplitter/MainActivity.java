package app.zipsplitter;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.Settings;
import android.app.DownloadManager;
import android.Manifest;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class MainActivity extends Activity implements View.OnClickListener {
    static final String PICK = "app.zipsplitter.PICK";
    private static final int ZIP = 1, PIECES = 2, ALLOW = 3, ROWS = 100;

    private static final int OWN = 100; // the tag of the key that adds a size

    private Work work;
    private Update update;
    private EditText size;
    private LinearLayout list, keys;
    private List<Zip.Part> shown; // the parts that the list shows
    private String busyDrawn; // what the screen shows of the running job, besides its progress
    private int editing = -2; // the own size in the form: its place, -1 for a new one, -2 when the form is closed
    private final Runnable watcher = new Runnable() { @Override public void run() { draw(); } };
    private final Runnable replan = new Runnable() { @Override public void run() { work.plan(); } };

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        setContentView(R.layout.main);
        work = Work.get(this);
        update = Update.get(this);
        size = findViewById(R.id.size);
        list = findViewById(R.id.list);
        keys = findViewById(R.id.keys);
        Ui.pad(findViewById(R.id.scroll), findViewById(R.id.field));

        size.setText(Prefs.size(this));
        size.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                if (s.toString().equals(Prefs.size(MainActivity.this))) return;
                Prefs.size(MainActivity.this, s.toString());
                SizeWidget.refresh(MainActivity.this);
                drawKeys();
                size.removeCallbacks(replan);
                size.postDelayed(replan, 350);
            }
        });
        size.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int id, KeyEvent e) { hideKeyboard(); return true; }
        });

        ((TextView) findViewById(R.id.own_mb)).setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int id, KeyEvent e) {
                if (e == null || e.getAction() == KeyEvent.ACTION_DOWN) keepOwn();
                return true;
            }
        });

        RadioGroup modes = findViewById(R.id.modes), bigs = findViewById(R.id.big_modes);
        modes.check(Prefs.few(this) ? R.id.mode_few : R.id.mode_order);
        bigs.check(Prefs.whole(this) ? R.id.big_whole : R.id.big_cut);
        RadioGroup.OnCheckedChangeListener chosen = new RadioGroup.OnCheckedChangeListener() {
            @Override public void onCheckedChanged(RadioGroup g, int id) {
                if (g.getId() == R.id.modes) Prefs.few(MainActivity.this, id == R.id.mode_few); else Prefs.whole(MainActivity.this, id == R.id.big_whole);
                work.plan();
            }
        };
        modes.setOnCheckedChangeListener(chosen);
        bigs.setOnCheckedChangeListener(chosen);

        for (int id : new int[] {R.id.choose, R.id.rejoin, R.id.stop, R.id.save, R.id.share_all, R.id.show, R.id.pin, R.id.fresh_go, R.id.update_check, R.id.files, R.id.share_next, R.id.past, R.id.own_edit, R.id.own_save, R.id.own_cancel, R.id.own_remove}) findViewById(id).setOnClickListener(this);
        AppWidgetManager m = getSystemService(AppWidgetManager.class);
        if (m == null || !m.isRequestPinAppWidgetSupported()) findViewById(R.id.widget_box).setVisibility(View.GONE);
        if (old == null) take(getIntent()); else form(old.getInt("editing", -2), false);
    }

    @Override public void onClick(View v) {
        int id = v.getId();
        if (v.getTag() != null && id == R.id.key) {
            int n = (Integer) v.getTag();
            if (n == OWN) { form(-1, true); return; }
            if (v.getParent() == keys) Prefs.size(this, String.valueOf(n)); else Prefs.app(this, n);
            form(-2, false);
            sized();
        }
        else if (id == R.id.p_share) Share.send(this, Collections.singletonList(work.saved.get((Integer) v.getTag())));
        else if (id == R.id.choose) pick(ZIP);
        else if (id == R.id.rejoin) pick(PIECES);
        else if (id == R.id.stop) work.stop();
        else if (id == R.id.save) save();
        else if (id == R.id.share_all) Share.send(this, work.saved);
        else if (id == R.id.share_next) Share.one(this, work.saved);
        else if (id == R.id.show) showFolder();
        else if (id == R.id.files) startActivity(new Intent(this, FilesActivity.class));
        else if (id == R.id.past) startActivity(new Intent(this, PastActivity.class));
        else if (id == R.id.own_edit) form(Prefs.app(this) - Prefs.APPS.length, true);
        else if (id == R.id.own_cancel) form(-2, false);
        else if (id == R.id.own_save) keepOwn();
        else if (id == R.id.own_remove) { Prefs.drop(this, editing); form(-2, false); sized(); }
        else if (id == R.id.pin) pin();
        else if (id == R.id.update_check) update.check(false);
        else if (id == R.id.fresh_go) update();
    }

    /** A key, or the form for an own size, has set another size. */
    private void sized() {
        size.setText(Prefs.size(this));
        size.removeCallbacks(replan);
        SizeWidget.refresh(this);
        drawKeys();
        hideKeyboard();
        if (!Prefs.size(this).equals(work.plannedFor)) work.plan();
    }

    /** Opens the form for an own size, new or there already, or closes it. fill: with what is known, and not after a turn. */
    private void form(int which, boolean fill) {
        editing = which;
        show(R.id.own_form, which != -2);
        show(R.id.own_remove, which >= 0);
        if (fill) {
            String[] o = which >= 0 ? Prefs.own(this).get(which) : new String[] {"", Prefs.limit(Prefs.size(this)) > 0 ? Prefs.size(this) : ""};
            EditText name = findViewById(R.id.own_name), mb = findViewById(R.id.own_mb);
            name.setText(o[0]); mb.setText(o[1]);
            name.setError(null); mb.setError(null);
            name.requestFocus();
        }
        drawKeys();
    }

    private void keepOwn() {
        EditText name = findViewById(R.id.own_name), mb = findViewById(R.id.own_mb);
        String n = name.getText().toString().trim().replaceAll("\\s+", " "), s = mb.getText().toString().trim();
        if (n.isEmpty()) { name.setError("Type a name, such as Work mail"); name.requestFocus(); return; }
        if (Prefs.limit(s) == 0) { mb.setError("Type a size of 0.1 MB or more"); mb.requestFocus(); return; }
        Prefs.own(this, editing, n, s);
        form(-2, false);
        sized();
    }

    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); b.putInt("editing", editing); }

    /** Saves with the size on the screen: a size typed a moment ago is worked out first. */
    private void save() {
        size.removeCallbacks(replan);
        if (Prefs.size(this).equals(work.plannedFor)) { work.save(); askToShow(); } else work.plan();
    }

    /** Asks once to show notifications. Saving goes on meanwhile, and goes on in the background whatever the answer is. */
    private void askToShow() {
        if (Build.VERSION.SDK_INT < 33 || !work.busy || Prefs.asked(this) || Saver.mayShow(this)) return;
        Prefs.asked(this, true);
        requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 0);
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); take(i); }

    /** What the widget, or an app that shares a zip, asks for. */
    private void take(Intent i) {
        if (i == null || i.getAction() == null || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(i.getAction())) uri = i.getData();
        if (Intent.ACTION_SEND.equals(i.getAction()) && i.getClipData() != null && i.getClipData().getItemCount() > 0) uri = i.getClipData().getItemAt(0).getUri();
        if (uri == null && !PICK.equals(i.getAction())) return;
        if (work.busy) { Toast.makeText(this, "Still busy with the last zip", Toast.LENGTH_SHORT).show(); return; }
        if (uri == null) pick(ZIP); else if ("content".equals(uri.getScheme())) work.open(uri);
    }

    @Override protected void onStart() {
        super.onStart();
        Saver.seen(this);
        work.watcher = watcher;
        Share.watcher = watcher;
        String now = Prefs.size(this); // the widget may have changed it
        if (!size.getText().toString().equals(now)) size.setText(now);
        if (!now.equals(work.plannedFor)) work.plan();
        shown = null;
        busyDrawn = null;
        draw();
        update.watcher = new Runnable() { @Override public void run() { drawUpdate(); } };
        update.back();
        drawUpdate();
        update.checkQuietly();
    }

    @Override protected void onStop() { super.onStop(); work.watcher = null; update.watcher = null; if (Share.watcher == watcher) Share.watcher = null; }

    private void hideKeyboard() {
        size.clearFocus();
        InputMethodManager m = getSystemService(InputMethodManager.class);
        if (m != null) m.hideSoftInputFromWindow(size.getWindowToken(), 0);
    }

    private void pick(int what) {
        hideKeyboard();
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"application/zip", "application/x-zip-compressed", "application/x-zip", "multipart/x-zip", "application/octet-stream"})
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, what == PIECES);
        try {
            startActivityForResult(i, what);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "This phone has no file picker", Toast.LENGTH_LONG).show();
        }
    }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        if (what == ALLOW) { if (getPackageManager().canRequestPackageInstalls() && !work.busy) update.install(); return; }
        if (result != RESULT_OK || data == null) return;
        if (what == ZIP && data.getData() != null) { work.open(data.getData()); return; }
        if (what != PIECES) return;
        List<Uri> all = new ArrayList<>();
        ClipData c = data.getClipData();
        if (c != null) for (int i = 0; i < c.getItemCount(); i++) all.add(c.getItemAt(i).getUri());
        else if (data.getData() != null) all.add(data.getData());
        work.rejoin(all);
    }

    /** Android lets an app install its own updates only once the person has allowed it in Settings. */
    private void update() {
        if (work.busy) return;
        if (getPackageManager().canRequestPackageInstalls()) { update.install(); return; }
        Toast.makeText(this, "Allow Zip splitter here, then go back", Toast.LENGTH_LONG).show();
        try {
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())), ALLOW);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "This phone doesn’t let apps install updates", Toast.LENGTH_LONG).show();
        }
    }

    // ---- What the screen shows

    private void drawUpdate() {
        Update.State s = update.state;
        boolean moving = s == Update.State.LOADING || s == Update.State.INSTALLING;
        show(R.id.fresh, update.version != null);
        text(R.id.fresh_text, moving ? "Getting version " + update.version + ". The app closes when it installs, so open it again after." : s == Update.State.FAILED ? update.problem : "Version " + update.version + " is ready.");
        show(R.id.fresh_bar, moving);
        ((ProgressBar) findViewById(R.id.fresh_bar)).setProgress(s == Update.State.INSTALLING ? 1000 : update.share);
        show(R.id.fresh_go, !moving);
        text(R.id.fresh_go, "Update to " + update.version);
        String mine = "You have version " + update.installed();
        text(R.id.update_state, s == Update.State.CHECKING ? "Checking for updates" : s == Update.State.FAILED ? update.problem
                : update.version != null ? mine + ". Version " + update.version + " is ready above." : s == Update.State.NEWEST ? mine + ", the newest." : mine + ".");
        findViewById(R.id.update_check).setEnabled(!moving && s != Update.State.CHECKING);
    }

    private void drawKeys() {
        keys.removeAllViews();
        long limit = Prefs.limit(Prefs.size(this));
        for (final int mb : Prefs.SIZES) {
            boolean on = Prefs.app(this) < 0 && limit == mb * 1000000L; // else the key with the name is the chosen one
            TextView k = (TextView) LayoutInflater.from(this).inflate(on ? R.layout.key_on : R.layout.key_off, keys, false);
            k.setText(String.valueOf(mb));
            k.setContentDescription(mb + " MB");
            k.setSelected(on);
            k.setEnabled(!work.busy);
            k.setTag(mb);
            k.setOnClickListener(this);
            keys.addView(k);
        }
        LinearLayout names = findViewById(R.id.names), row = null;
        names.removeAllViews();
        int all = Prefs.names(this), chosen = Prefs.app(this);
        boolean more = all - Prefs.APPS.length < Prefs.MOST;
        for (int i = 0; i < all + (more ? 1 : 0); i++) {
            if (i % 2 == 0) { row = (LinearLayout) getLayoutInflater().inflate(R.layout.names_row, names, false); names.addView(row); }
            boolean add = i == all, on = chosen == i && !add;
            TextView k = (TextView) getLayoutInflater().inflate(on ? R.layout.name_on : R.layout.name_off, row, false);
            k.setText(add ? getString(R.string.own_add) : Prefs.appName(this, i));
            k.setSelected(on);
            k.setEnabled(!work.busy);
            k.setTag(add ? OWN : i);
            k.setOnClickListener(this);
            row.addView(k);
        }
        boolean own = chosen >= Prefs.APPS.length && editing == -2;
        show(R.id.own_edit, own);
        if (own) text(R.id.own_edit, "Change “" + Prefs.own(this).get(chosen - Prefs.APPS.length)[0] + "”");
        for (int id : new int[] {R.id.own_edit, R.id.own_save, R.id.own_remove}) findViewById(id).setEnabled(!work.busy);
    }

    private void show(int id, boolean on) { findViewById(id).setVisibility(on ? View.VISIBLE : View.GONE); }
    private void text(int id, String s) { ((TextView) findViewById(id)).setText(s); }

    private void draw() {
        boolean busy = work.busy, ready = work.zip != null && !work.parts.isEmpty();
        String now = busy ? work.busyText + " " + (work.saved.size() - Collections.frequency(work.saved, null)) : null;
        if (busy && now.equals(busyDrawn) && shown == (ready ? work.parts : null)) { // only the progress moved
            ((ProgressBar) findViewById(R.id.busy_bar)).setProgress(work.share);
            return;
        }
        busyDrawn = now;
        findViewById(R.id.fresh_go).setEnabled(!busy);
        if (busy && !work.away) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        drawKeys();
        size.setEnabled(!busy);
        for (int id : new int[] {R.id.choose, R.id.rejoin, R.id.mode_order, R.id.mode_few, R.id.big_cut, R.id.big_whole}) {
            View v = findViewById(id);
            v.setEnabled(!busy);
            v.setAlpha(busy ? 0.45f : 1);
        }
        text(R.id.choose, getString(work.zip == null ? R.string.choose : R.string.choose_other));

        TextView msg = findViewById(R.id.message);
        msg.setVisibility(work.message == null ? View.GONE : View.VISIBLE);
        if (work.message != null && !work.message.contentEquals(msg.getText())) msg.setText(work.message);
        msg.setTextColor(getColor(work.bad ? R.color.bad : R.color.ink));

        show(R.id.busy, busy);
        if (busy) {
            text(R.id.busy_text, work.busyText + (work.away ? ". You can leave the app." : work.busyText.startsWith("Reading") ? "" : ". Keep the app open."));
            ((ProgressBar) findViewById(R.id.busy_bar)).setProgress(work.share);
        }
        show(R.id.result, ready);
        if (!ready) { shown = null; return; }

        List<Zip.Part> parts = work.parts;
        int files = 0, in = 0, big;
        for (Zip.Entry e : work.zip.entries) if (!e.folder) { files++; if (!work.out.get(e.i)) in++; }
        boolean some = !work.out.isEmpty(); // the person left some files out
        long size = 0;
        for (Zip.Part p : parts) size += p.size;
        java.util.HashSet<Zip.Entry> cut = new java.util.HashSet<>();
        for (Zip.Part p : parts) if (p.kind != Zip.Kind.ZIP) cut.add(p.list.get(0));
        big = cut.size();
        String limit = work.plannedFor + " MB";
        boolean fits = parts.size() == 1 && big == 0;
        String what = some && in > 0 ? Ui.many(in, "file") : work.title;
        boolean plural = some && in > 1;
        text(R.id.head, what + (fits ? (plural ? " fit" : " fits") + " in one zip" : (plural ? " become " : " becomes ") + Ui.many(parts.size(), "zip")));
        show(R.id.files, work.zip.entries.size() > 1);
        findViewById(R.id.files).setEnabled(!busy);
        findViewById(R.id.files).setAlpha(busy ? 0.45f : 1);
        if (some) text(R.id.sub, Work.mb(size) + ". You left out " + Ui.many(files - in, "file") + " of " + work.title + ".");
        else text(R.id.sub, Work.mb(work.zip.size) + ", " + Ui.many(files, "file") + (fits ? ". It is already under " + limit + ", or close to it." : ""));
        show(R.id.bigs, big > 0);
        text(R.id.big_text, big == 1 ? "1 file is too big on its own for a zip under " + limit + "." : big + " files are too big on their own for a zip under " + limit + ".");

        boolean done = work.allSaved();
        int left = 0;
        for (Uri u : work.saved) if (u == null) left++;
        show(R.id.save, !done && !busy);
        text(R.id.save, left == parts.size() ? (left == 1 ? "Save the zip" : "Save all " + Ui.many(left, "zip")) : "Save the other " + Ui.many(left, "zip"));
        text(R.id.where, done ? "Saved in " + folder() : (parts.size() == 1 ? "It goes" : "They go") + " to Download/Zip splitter on your phone.");
        show(R.id.after, done);
        java.util.Set<String> marked = Prefs.shared(this);
        if (done) text(R.id.share_next, Share.label(work.saved, marked));
        show(R.id.share_all, parts.size() > 1);
        show(R.id.one_text, parts.size() > 1);

        if (shown != parts) {
            list.removeAllViews();
            for (int i = 0; i < Math.min(ROWS, parts.size()); i++) list.addView(row(parts.get(i), i));
            shown = parts;
        }
        for (int i = 0; i < list.getChildCount(); i++) {
            Uri u = work.saved.get(i);
            list.getChildAt(i).findViewById(R.id.p_share).setVisibility(u == null ? View.GONE : View.VISIBLE);
            list.getChildAt(i).findViewById(R.id.p_shared).setVisibility(u == null || !marked.contains(Share.id(u)) ? View.GONE : View.VISIBLE);
        }
        show(R.id.more, parts.size() > ROWS);
        text(R.id.more, "And " + Ui.many(parts.size() - ROWS, "more zip") + ".");
    }

    private View row(Zip.Part p, final int i) {
        View v = getLayoutInflater().inflate(R.layout.row_part, list, false);
        String info = Work.mb(p.size) + ", ";
        if (p.kind == Zip.Kind.PIECE) info += "piece " + (p.i + 1) + " of " + p.n + " of “" + p.name + "”";
        else if (p.kind == Zip.Kind.WHOLE) info += "over your size, holds “" + Zip.plainName(p.list.get(0).text) + "”";
        else info += Ui.many(p.files(), "file");
        ((TextView) v.findViewById(R.id.p_name)).setText(work.partName(i));
        ((TextView) v.findViewById(R.id.p_info)).setText(info);
        ((ProgressBar) v.findViewById(R.id.p_bar)).setProgress((int) Math.min(1000, p.size * 1000 / Math.max(1, Prefs.limit(work.plannedFor))));
        Button b = v.findViewById(R.id.p_share);
        b.setContentDescription("Share " + work.partName(i));
        b.setTag(i);
        b.setOnClickListener(this);
        return v;
    }

    private String folder() { return work.folder.substring(0, work.folder.length() - 1); }

    private void showFolder() {
        Uri dir = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:" + folder());
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(dir, DocumentsContract.Document.MIME_TYPE_DIR));
        } catch (RuntimeException e) {
            try {
                startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
            } catch (RuntimeException none) {
                Toast.makeText(this, "Open your Files app, then " + folder(), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void pin() {
        AppWidgetManager m = getSystemService(AppWidgetManager.class);
        if (m == null || !m.requestPinAppWidget(new ComponentName(this, SizeWidget.class), null, null))
            Toast.makeText(this, "Hold a finger on your Home screen, tap Widgets, then Zip splitter", Toast.LENGTH_LONG).show();
    }
}

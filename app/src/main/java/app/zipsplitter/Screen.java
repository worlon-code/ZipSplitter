package app.zipsplitter;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.provider.DocumentsContract;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** What the screens have in common: the bar at the top, and being told when a job, a share or an update moves on. */
abstract class Screen extends Activity implements View.OnClickListener {
    static int open; // how many are on the display

    Work work;
    Update update;
    private AlertDialog question;
    private final Runnable watcher = new Runnable() { @Override public void run() { draw(); } };

    /** Shows what there is to show now. Called on each start and after each change. */
    abstract void draw();

    /** Puts a layout with a bar on the display. title: null keeps the one in the layout. */
    void put(int layout, int title) {
        work = Work.get(this);
        update = Update.get(this);
        setContentView(layout);
        if (title != 0) text(R.id.bar_title, getString(title));
        findViewById(R.id.back).setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { onBackPressed(); } });
        final View bar = findViewById(R.id.bar);
        final int top = bar.getPaddingTop();
        findViewById(R.id.screen).setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() { // clear of the phone's bars and keyboard
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                int l, t, r, b;
                if (Build.VERSION.SDK_INT >= 30) {
                    Insets s = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                    l = s.left; t = s.top; r = s.right; b = s.bottom;
                } else {
                    l = in.getSystemWindowInsetLeft(); t = in.getSystemWindowInsetTop(); r = in.getSystemWindowInsetRight(); b = in.getSystemWindowInsetBottom();
                }
                bar.setPadding(bar.getPaddingLeft(), top + t, bar.getPaddingRight(), bar.getPaddingBottom());
                v.setPadding(l, 0, r, b);
                return in;
            }
        });
    }

    @Override protected void onStart() {
        super.onStart();
        open++;
        Saver.seen(this);
        work.watcher = Share.watcher = update.watcher = watcher;
        draw();
        if (Prefs.place(this) != null) look();
    }

    /** Sees whether the folder that the person chose is still there. */
    private void look() {
        new Thread() {
            @Override public void run() {
                boolean was = Place.gone(getApplicationContext());
                Place.look(getApplicationContext());
                if (was != Place.gone(getApplicationContext())) runOnUiThread(new Runnable() { @Override public void run() { if (!isDestroyed()) draw(); } });
            }
        }.start();
    }

    @Override protected void onStop() { // the next screen may have started already
        super.onStop();
        open--;
        if (work.watcher == watcher) work.watcher = null;
        if (Share.watcher == watcher) Share.watcher = null;
        if (update.watcher == watcher) update.watcher = null;
    }

    @Override protected void onDestroy() { super.onDestroy(); if (question != null) question.dismiss(); }

    void taps(int... ids) { for (int id : ids) findViewById(id).setOnClickListener(this); }
    void show(int id, boolean on) { findViewById(id).setVisibility(on ? View.VISIBLE : View.GONE); }
    void text(int id, CharSequence s) {
        TextView v = findViewById(id);
        if (!s.toString().contentEquals(v.getText())) v.setText(s); // the same words again would be read out again
    }
    void can(int id, boolean on) { View v = findViewById(id); v.setEnabled(on); v.setAlpha(on ? 1 : 0.45f); }

    /** A row that opens something: its name, and under it what it stands at. */
    void row(int id, CharSequence title, CharSequence value) {
        View v = findViewById(id);
        ((TextView) v.findViewById(R.id.g_title)).setText(title);
        ((TextView) v.findViewById(R.id.g_value)).setText(value);
    }

    /** Keeps the display on while a job runs that ends when the app closes. */
    void awake(boolean on) {
        if (on) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    void go(Class<? extends Activity> to) { startActivity(new Intent(this, to)); }
    /** Opens a page in the browser. */
    void web(String page) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(page))); } catch (ActivityNotFoundException e) { toast(R.string.no_browser); }
    }
    void toast(int text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    void ask(AlertDialog.Builder b) { if (question != null) question.dismiss(); question = b.show(); }

    interface Choice { void take(int answer); }

    /** A question with a few answers. A tap on one is the answer, by its place from 0 on. */
    void choose(CharSequence title, int[] answers, int now, final Choice then) {
        View v = getLayoutInflater().inflate(R.layout.choice, (ViewGroup) null);
        RadioGroup group = v.findViewById(R.id.answers);
        View.OnClickListener tap = new View.OnClickListener() {
            @Override public void onClick(View v) { question.dismiss(); then.take((Integer) v.getTag()); }
        };
        for (int i = 0; i < answers.length; i++) {
            RadioButton b = (RadioButton) getLayoutInflater().inflate(R.layout.answer, group, false);
            b.setId(View.generateViewId());
            b.setText(getText(answers[i]));
            b.setTag(i);
            b.setOnClickListener(tap);
            group.addView(b);
            if (i == now) group.check(b.getId());
        }
        ask(new AlertDialog.Builder(this).setTitle(title).setView(v).setNegativeButton(R.string.cancel, null));
    }

    /** Asks once to show notifications. The job goes on meanwhile, and goes on in the background whatever the answer is. */
    void askToShow() {
        if (Build.VERSION.SDK_INT < 33 || !work.busy || Prefs.asked(this) || Saver.mayShow(this)) return;
        Prefs.asked(this, true);
        requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 0);
    }

    static final int ZIP = 1, ZIPS = 2;

    /** Opens the phone's file picker. The answer comes to onActivityResult. */
    boolean pick(int what) {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"application/zip", "application/x-zip-compressed", "application/x-zip", "multipart/x-zip", "application/octet-stream"})
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, what == ZIPS);
        try {
            startActivityForResult(i, what);
            return true;
        } catch (ActivityNotFoundException e) {
            toast(R.string.no_picker);
            return false;
        }
    }

    /** Asks before the zip that was split, or those that were unzipped, are deleted. */
    void askOld(final boolean split) {
        List<Uri> all = split ? work.old : work.joinedOld;
        if (all.isEmpty()) return;
        ask(new AlertDialog.Builder(this).setTitle(all.size() == 1 ? Files.name(this, all.get(0)) : getText(R.string.old_zips))
                .setMessage(getString(split ? R.string.old_text_split : R.string.old_text, Work.mb(split ? work.oldSize : work.joinedOldSize)))
                .setNegativeButton(R.string.delete_keep, null)
                .setPositiveButton(R.string.delete, new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int which) { work.dropOld(split); } }));
    }

    /** path: a folder as Place names it. */
    void showFolder(String path) {
        String folder = Place.words(this, path);
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(Place.view(path), DocumentsContract.Document.MIME_TYPE_DIR));
        } catch (RuntimeException e) {
            try {
                startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
            } catch (RuntimeException none) {
                Toast.makeText(this, getString(R.string.open_files, folder), Toast.LENGTH_LONG).show();
            }
        }
    }
}

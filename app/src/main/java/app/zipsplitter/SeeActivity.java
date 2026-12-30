package app.zipsplitter;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageDecoder;
import android.graphics.drawable.AnimatedImageDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.pdf.PdfRenderer;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.util.LruCache;
import android.util.Size;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.VideoView;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One file of a zip, to look at before anything is unzipped. */
public final class SeeActivity extends Screen {
    private static final int TEXT = 100000;       // bytes of a long text that show
    private static final String TEXTS = " txt text md csv tsv json xml html htm css js ts java kt py c h cpp cs php rb go rs sh bat ps1 sql ini cfg conf properties yml yaml toml log srt vtt tex gradle gitignore ";

    /** The file that is open. It outlives a screen that turns. */
    private static final class Look implements Zip.Progress {
        Zip.Source from; // or else zip
        Uri zip;
        Zip.Entry entry;
        String password, name;
        File file;       // once it is unpacked
        String problem;
        volatile boolean stop;
        volatile int share;
        SeeActivity screen;
        private long last;
        @Override public void at(double s) throws IOException {
            if (stop) throw new Zip.Stopped();
            share = (int) (s * 1000);
            long now = System.currentTimeMillis();
            if (now - last < 100) return;
            last = now;
            told();
        }
        void told() { MAIN.post(new Runnable() { @Override public void run() { if (screen != null) screen.draw(); } }); }
    }
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Look now;

    private Look it;
    private boolean drawn;           // the file is on the display
    private PdfRenderer pdf;         // only the painter touches it
    private ExecutorService painter; // paints the pages of a PDF, one after the other

    /** Whether a file can be unpacked at all, with a password that is known. */
    static boolean can(Zip.Entry e, String password) { return Zip.opens(e) || e.locked && password != null; }

    /** from: where the zip's bytes are, or null to open the zip at that address. */
    static void open(Activity a, Zip.Source from, Uri zip, Zip.Entry e, String password, String name) {
        Look l = new Look();
        l.from = from; l.zip = zip; l.entry = e; l.password = password; l.name = name;
        leave();
        now = l;
        a.startActivity(new Intent(a, SeeActivity.class));
    }

    private static void leave() {
        Look l = now;
        now = null;
        if (l == null) return;
        l.stop = true;
        l.screen = null;
        if (l.file != null && !l.file.delete()) Log.w("ZipSplitter", "The file is still in the cache");
    }

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.see, 0);
        it = now;
        if (it == null) { finish(); return; } // the phone cleared the app away meanwhile
        text(R.id.bar_title, it.name);
        taps(R.id.main);
        boolean first = it.screen == null && it.file == null && it.problem == null;
        it.screen = this;
        if (first) unpack(getApplicationContext(), it);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        if (it != null && it.screen == this && isFinishing()) leave();
        if (painter == null) return;
        painter.execute(new Runnable() { @Override public void run() { if (pdf != null) pdf.close(); } });
        painter.shutdown();
    }

    private static void unpack(final Context c, final Look l) {
        new Thread() {
            @Override public void run() {
                String why = null;
                File f = null;
                boolean ok = false;
                try (Files.Picked zip = l.from != null ? null : Files.open(c, l.zip, l)) {
                    if (c.getCacheDir().getUsableSpace() < l.entry.unpacked() + 20000000) why = c.getString(R.string.files_need, Work.mb(l.entry.unpacked()), Work.mb(c.getCacheDir().getUsableSpace()));
                    else {
                        f = File.createTempFile("picked-see", "", c.getCacheDir());
                        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(f), 1 << 17)) { Zip.unpack(zip == null ? l.from : zip, l.entry, out, l, l.password); }
                        ok = true;
                    }
                } catch (Zip.Stopped left) { /* nobody waits for it */
                } catch (Zip.Problem p) {
                    why = Ui.why(c, p);
                } catch (IOException | RuntimeException | OutOfMemoryError e) {
                    Log.w("ZipSplitter", e);
                    why = c.getString(R.string.went_wrong);
                }
                if (!ok && f != null) f.delete();
                final File done = ok ? f : null;
                final String said = why;
                MAIN.post(new Runnable() {
                    @Override public void run() {
                        if (l.stop) { if (done != null) done.delete(); return; }
                        l.file = done;
                        l.problem = said;
                        l.told();
                    }
                });
            }
        }.start();
    }

    @Override void draw() {
        if (it == null) return;
        boolean busy = it.file == null && it.problem == null;
        show(R.id.busy_bar, busy);
        ((ProgressBar) findViewById(R.id.busy_bar)).setProgress(it.share);
        if (!drawn) say(it.problem != null ? it.problem : busy ? getString(R.string.see_opening) : null);
        show(R.id.main, it.file != null);
        if (it.file == null || drawn) return;
        drawn = true;
        String kind = Files.kind(it.name), end = it.name.substring(it.name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        if (kind.startsWith("image/")) image();
        else if (kind.equals("application/pdf")) pages();
        else if (TEXTS.contains(" " + end + " ")) words();
        else if (kind.startsWith("video/") || kind.startsWith("audio/")) play();
        else no();
    }

    private void say(String s) { show(R.id.message, s != null); if (s != null) text(R.id.message, s); }
    private void no() { say(getString(R.string.see_no)); }

    /** Something that is made ready away from the display. */
    private abstract class Load<T> extends Thread {
        abstract T load() throws IOException;
        abstract void ready(T t);
        @Override public final void run() {
            T t = null;
            try { t = load(); } catch (IOException | RuntimeException | OutOfMemoryError e) { Log.i("ZipSplitter", "Can't show it", e); }
            final T got = t;
            runOnUiThread(new Runnable() { @Override public void run() { if (isDestroyed()) return; if (got == null) no(); else ready(got); } });
        }
    }

    private void image() {
        final File f = it.file;
        new Load<Drawable>() {
            @Override Drawable load() throws IOException {
                return ImageDecoder.decodeDrawable(ImageDecoder.createSource(f), new ImageDecoder.OnHeaderDecodedListener() {
                    @Override public void onHeaderDecoded(ImageDecoder d, ImageDecoder.ImageInfo i, ImageDecoder.Source s) {
                        Size size = i.getSize();
                        d.setTargetSampleSize(Math.max(1, Math.max(size.getWidth(), size.getHeight()) / 2048));
                    }
                });
            }
            @Override void ready(Drawable d) {
                show(R.id.picture, true);
                ((ImageView) findViewById(R.id.picture)).setImageDrawable(d);
                findViewById(R.id.picture).setContentDescription(it.name);
                if (d instanceof AnimatedImageDrawable) ((AnimatedImageDrawable) d).start();
            }
        }.start();
    }

    private void words() {
        final File f = it.file;
        new Load<String>() {
            @Override String load() throws IOException {
                byte[] b = new byte[(int) Math.min(TEXT, f.length())];
                int n = 0;
                try (InputStream in = new FileInputStream(f)) { for (int k; n < b.length && (k = in.read(b, n, b.length - n)) > 0; ) n += k; }
                boolean wide = n > 1 && (b[0] == -1 && b[1] == -2 || b[0] == -2 && b[1] == -1);
                return new String(b, 0, n, wide ? "UTF-16" : "UTF-8");
            }
            @Override void ready(String s) {
                show(R.id.words, true);
                text(R.id.text, s);
                if (f.length() > TEXT) say(getString(R.string.see_start));
            }
        }.start();
    }

    private void play() {
        show(R.id.video, true);
        VideoView v = findViewById(R.id.video);
        final MediaController keys = new MediaController(this);
        v.setMediaController(keys);
        v.setOnPreparedListener(new MediaPlayer.OnPreparedListener() { @Override public void onPrepared(MediaPlayer p) { p.start(); if (!isDestroyed() && hasWindowFocus()) keys.show(); } });
        v.setOnErrorListener(new MediaPlayer.OnErrorListener() { @Override public boolean onError(MediaPlayer p, int what, int extra) { show(R.id.video, false); no(); return true; } });
        v.setVideoPath(it.file.getPath());
    }

    // ---- The pages of a PDF

    private void pages() {
        final File f = it.file;
        final int wide = Math.min(1600, Math.max(320, getResources().getDisplayMetrics().widthPixels));
        painter = Executors.newSingleThreadExecutor();
        painter.execute(new Runnable() {
            @Override public void run() {
                int n = 0;
                ParcelFileDescriptor fd = null;
                try {
                    fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
                    pdf = new PdfRenderer(fd);
                    n = pdf.getPageCount();
                } catch (IOException | RuntimeException e) { // damaged, or with a password of its own
                    Log.i("ZipSplitter", "Can't show it", e);
                    try { if (fd != null) fd.close(); } catch (IOException ignored) { /* only read from */ }
                }
                final int count = n;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        if (isDestroyed()) return;
                        if (count == 0) { no(); return; }
                        show(R.id.list, true);
                        ((ListView) findViewById(R.id.list)).setAdapter(new Pages(count, wide));
                    }
                });
            }
        });
    }

    private final class Pages extends BaseAdapter {
        private final int count, wide;
        private final LruCache<Integer, Bitmap> ready = new LruCache<>(5);
        Pages(int count, int wide) { this.count = count; this.wide = wide; }
        @Override public int getCount() { return count; }
        @Override public Object getItem(int i) { return i; }
        @Override public long getItemId(int i) { return i; }
        @Override public boolean isEnabled(int i) { return false; }
        @Override public View getView(final int i, View old, ViewGroup p) {
            final ImageView v = old != null ? (ImageView) old : (ImageView) getLayoutInflater().inflate(R.layout.row_page, p, false);
            v.setTag(i);
            v.setContentDescription(getString(R.string.page_of, Ui.count(i + 1), Ui.count(count)));
            Bitmap b = ready.get(i);
            v.setImageBitmap(b);
            v.setMinimumHeight(b != null ? 0 : (int) (wide * 1.41)); // most pages are about as high as this
            if (b == null) painter.execute(new Runnable() {
                @Override public void run() {
                    Object tag = v.getTag();
                    if (!Integer.valueOf(i).equals(tag)) return; // scrolled past
                    Bitmap made = null;
                    try (PdfRenderer.Page page = pdf.openPage(i)) {
                        int high = (int) Math.min(6000, Math.max(1, (long) page.getHeight() * wide / Math.max(1, page.getWidth())));
                        made = Bitmap.createBitmap(wide, high, Bitmap.Config.ARGB_8888);
                        made.eraseColor(Color.WHITE);
                        page.render(made, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    } catch (RuntimeException | OutOfMemoryError e) { // this page stays blank
                        Log.i("ZipSplitter", "Can't paint a page", e);
                    }
                    final Bitmap done = made;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            if (done == null || isDestroyed()) return;
                            ready.put(i, done);
                            if (Integer.valueOf(i).equals(v.getTag())) { v.setImageBitmap(done); v.setMinimumHeight(0); }
                        }
                    });
                }
            });
            return v;
        }
    }

    @Override public void onClick(View v) {
        if (it.file == null) return;
        Uri u = SeeFiles.of(it.file, it.name);
        try {
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(u, Files.kind(it.name)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (ActivityNotFoundException | SecurityException e) {
            toast(R.string.see_no_app);
        }
    }
}

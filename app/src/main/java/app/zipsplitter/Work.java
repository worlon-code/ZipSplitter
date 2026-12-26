package app.zipsplitter;

import android.app.ActivityManager;
import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.OsConstants;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * The job in hand. It outlives a screen that turns or closes. Everything here is read and changed
 * on the main thread; only the inside of a task runs on the worker.
 */
final class Work {
    enum Job { READ, PHOTOS, SAVE, REJOIN }

    private static Work me;
    static Work get(Context c) {
        if (me == null) me = new Work(c.getApplicationContext());
        return me;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Files.Picked source; // only the worker touches it
    private Files.Store store;   // the smaller photos, and only the worker touches it
    private volatile boolean stop;
    private boolean late;        // Android ended the job after its 6 hours
    private int planned;
    private Map<Integer, Zip.Entry> lighter = new HashMap<>(); // what stands in for a photo, by its place in the zip
    private BitSet tried = new BitSet();                       // the photos that were looked at

    Runnable watcher;            // told of each change
    Job job = Job.READ;          // the one that runs, or that ran last
    String base = "", title;     // of the zip that is open, or that couldn't be opened
    Zip.Archive zip;
    BitSet out = new BitSet();   // the files that stay behind, by their place in the zip
    Tree tree;                   // the ticks while the person chooses files
    Tree.Node at;                // the folder that is open there
    boolean small;               // the person wants smaller photos
    int photos;                  // how many of the chosen files are photos that can be tried
    long was, now;               // what those photos take up in the zip, before and after
    List<Zip.Part> parts = new ArrayList<>();
    List<Uri> saved = new ArrayList<>();
    String folder;               // where the parts went, once all are saved
    boolean busy, planning;
    boolean away;                // the job goes on while another app is open
    String busyText, busyName;
    String message, joined;      // what there is to say about the split, and about rejoining
    boolean bad, joinedBad;      // it is about a problem
    int share;                   // 0 to 1000
    String plannedFor;           // the size, as typed, that the parts are for

    private Work(Context app) {
        this.app = app;
        worker.execute(new Runnable() { @Override public void run() { Files.clearCache(Work.this.app); } });
    }

    private void changed() { if (watcher != null) watcher.run(); Saver.moved(app, this); }

    /** Keeps what there is to say with the screen that it is about. */
    private void say(String text, boolean problem) {
        if (job == Job.REJOIN) { joined = text; joinedBad = problem; } else { message = text; bad = problem; }
    }

    private abstract class Task implements Runnable, Zip.Progress {
        private long last;
        abstract void work() throws IOException;
        void after(boolean ok) {}
        /** For a job that can take long: it goes on in the background, and says so when it is done. */
        void startAway(String text, String name) {
            busy = true; busyText = text; busyName = name; share = 0;
            away = Saver.start(app);
            start(text);
        }
        String doneTitle() { return null; }
        String doneText() { return null; }
        void start(String text) {
            busy = true; stop = false; late = false; busyText = text; share = 0;
            say(null, false);
            changed();
            worker.execute(this);
        }
        @Override public void at(final double s) throws IOException {
            if (stop) throw new Zip.Stopped();
            long now = SystemClock.uptimeMillis();
            if (now - last < 80) return;
            last = now;
            main.post(new Runnable() { @Override public void run() { if (busy) { share = (int) (s * 1000); changed(); } } });
        }
        @Override public final void run() {
            String problem = null;
            boolean halted = false;
            try {
                work();
            } catch (Zip.Stopped e) {
                halted = true;
            } catch (Zip.Problem e) {
                problem = Ui.why(app, e);
            } catch (NoRoom e) {
                problem = e.getMessage();
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                Log.w("ZipSplitter", e);
                problem = app.getString(full(e) ? R.string.no_space : e instanceof OutOfMemoryError ? R.string.no_memory : R.string.went_wrong);
            }
            final String text = problem;
            final boolean ok = problem == null && !halted, stopped = halted;
            main.post(new Runnable() {
                @Override public void run() {
                    busy = false;
                    if (text != null) say(text, true);
                    if (stopped) say(app.getString(late ? R.string.six_hours : R.string.stopped), false);
                    String said = job == Job.REJOIN ? joined : message;
                    after(ok);
                    if (away) {
                        boolean looking = Screen.open > 0, quiet = stopped && !late; // a person who stopped it knows
                        boolean fine = ok && !(job == Job.REJOIN && joinedBad);
                        Saver.end(app, looking || quiet ? null : fine ? doneTitle() : app.getString(R.string.not_finished), fine ? doneText() : said != null ? said : joined);
                        away = false;
                    }
                    changed();
                }
            });
        }
    }

    /** There isn't room enough. The message is for the person. */
    private static final class NoRoom extends IOException { NoRoom(String message) { super(message); } }

    private static boolean full(Throwable e) {
        for (; e != null; e = e.getCause()) {
            if (e instanceof ErrnoException && ((ErrnoException) e).errno == OsConstants.ENOSPC) return true;
            if (e.getMessage() != null && e.getMessage().contains("ENOSPC")) return true;
        }
        return false;
    }

    void stop() { stop = true; }
    void timeUp() { late = true; stop = true; }

    void open(final Uri uri) {
        if (busy) return;
        job = Job.READ;
        zip = null; title = null; tree = null; out = new BitSet();
        small = false; lighter = new HashMap<>(); tried = new BitSet();
        forget();
        new Task() {
            String name;
            Zip.Archive read;
            @Override void work() throws IOException {
                if (source != null) { source.close(); source = null; }
                if (store != null) { store.close(); store = null; }
                name = Files.name(app, uri);
                source = Files.open(app, uri, this);
                read = Zip.read(source, this);
            }
            @Override void after(boolean ok) {
                title = name;
                if (!ok) return;
                base = Files.base(name); zip = read;
                if (read.entries.isEmpty()) { zip = null; say(app.getString(R.string.empty_zip), true); return; }
                plan();
            }
        }.start(app.getString(R.string.reading));
    }

    private void forget() { parts = new ArrayList<>(); saved = new ArrayList<>(); folder = null; planned++; }

    /** The files that go into the zips, with the smaller photos in their places. Counts the photos too. */
    private List<Zip.Entry> chosen() {
        List<Zip.Entry> in = new ArrayList<>(zip.entries.size());
        photos = 0; was = now = 0;
        for (Zip.Entry e : zip.entries) {
            if (out.get(e.i)) continue;
            Zip.Entry light = small ? lighter.get(e.i) : null, use = light == null ? e : light;
            in.add(use);
            if (Photos.can(e)) { photos++; was += e.csize; now += use.csize; }
        }
        return in;
    }

    void small(boolean on) {
        if (busy || zip == null || small == on) return;
        small = on;
        plan();
    }

    /** Makes the chosen photos smaller that weren't tried yet, and then works out the zips. */
    private void shrink(final List<Zip.Entry> todo) {
        job = Job.PHOTOS;
        forget();
        final Map<Integer, Zip.Entry> to = lighter;
        final BitSet seen = tried;
        final String all = Ui.count(todo.size());
        new Task() {
            @Override void work() throws IOException {
                if (store == null) store = new Files.Store(app);
                boolean weak = app.getSystemService(ActivityManager.class).isLowRamDevice(); // each photo takes up to 80 MB while it is worked on
                int hands = weak ? 1 : Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() / 2));
                ExecutorService pool = Executors.newFixedThreadPool(hands);
                Deque<Zip.Entry> which = new ArrayDeque<>();
                Deque<Future<byte[]>> made = new ArrayDeque<>();
                try {
                    for (int i = 0; i < todo.size() || !which.isEmpty(); ) {
                        if (i < todo.size() && which.size() <= hands) {
                            final Zip.Entry e = todo.get(i++);
                            final byte[] b = Zip.content(source, e);
                            which.add(e);
                            made.add(pool.submit(new Callable<byte[]>() { @Override public byte[] call() { return b == null ? null : Photos.smaller(b); } }));
                            continue;
                        }
                        final Zip.Entry e = which.remove();
                        byte[] b;
                        try { b = made.remove().get(); } catch (ExecutionException bad) { b = null; } catch (InterruptedException end) { throw new Zip.Stopped(); }
                        final Zip.Entry light = b == null ? null : Zip.instead(e, store, store.add(b), b);
                        final int done = i - which.size();
                        main.post(new Runnable() {
                            @Override public void run() {
                                seen.set(e.i);
                                if (light != null) to.put(e.i, light);
                                busyText = app.getString(R.string.photos_at, Ui.count(done), all);
                            }
                        });
                        at((double) done / todo.size());
                    }
                } finally {
                    pool.shutdownNow();
                }
            }
            @Override void after(boolean ok) {
                if (!ok) small = false; // what was done stays for another try
                String text = message;
                boolean problem = bad;
                plan();
                say(text, problem);
            }
            @Override String doneTitle() { return app.getString(R.string.done_photos); }
            @Override String doneText() { return app.getString(R.string.done_photos_text); }
        }.startAway(app.getString(R.string.photos_at, Ui.count(0), all), title);
    }

    /** Leaves some files behind, and works out the parts again if that is a change. */
    void leaveOut(BitSet files) {
        if (busy || zip == null || files.equals(out)) return;
        out = files;
        plan();
    }

    /** Some saved zips were deleted. They can be saved again. */
    void gone(List<Uri> uris) {
        if (busy) return;
        boolean any = false;
        for (int i = 0; i < saved.size(); i++) if (saved.get(i) != null && uris.contains(saved.get(i))) { saved.set(i, null); any = true; }
        if (any) { if (Collections.frequency(saved, null) == saved.size()) folder = null; changed(); }
    }

    /** Works out the parts again, after the size or a choice changed. */
    void plan() {
        if (zip == null || busy) return;
        plannedFor = Prefs.size(app);
        List<Zip.Entry> todo = new ArrayList<>();
        if (small) for (Zip.Entry e : zip.entries) if (!out.get(e.i) && !tried.get(e.i) && Photos.can(e)) todo.add(e);
        if (!todo.isEmpty()) { shrink(todo); return; }
        final long limit = Prefs.limit(plannedFor);
        final boolean few = Prefs.few(app), whole = Prefs.whole(app);
        final Zip.Archive z = zip;
        final List<Zip.Entry> in = chosen();
        forget();
        final int turn = planned;
        message = null; bad = false;
        planning = true;
        if (limit == 0) { planning = false; message = app.getString(R.string.size_bad); bad = true; changed(); return; }
        changed();
        worker.execute(new Runnable() {
            @Override public void run() {
                List<Zip.Part> p = new ArrayList<>();
                String problem = null;
                try { p = Zip.plan(z, in, limit, few, whole); } catch (Zip.Problem e) { problem = Ui.why(app, e); }
                final List<Zip.Part> list = p;
                final String text = problem;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (turn != planned) return; // a newer size came in
                        planning = false;
                        parts = list;
                        if (text != null) { message = text; bad = true; }
                        for (int i = 0; i < list.size(); i++) saved.add(null);
                        changed();
                    }
                });
            }
        });
    }

    String partName(int i) {
        int width = Math.max(2, String.valueOf(parts.size()).length());
        return base + "-part" + String.format(Locale.ROOT, "%0" + width + "d", i + 1) + ".zip";
    }

    boolean allSaved() { return !saved.isEmpty() && !saved.contains(null); }

    void save() {
        if (busy || planning || parts.isEmpty() || allSaved()) return;
        job = Job.SAVE;
        final List<Zip.Part> list = parts;
        final List<Uri> had = new ArrayList<>(saved);
        final List<String> names = new ArrayList<>();
        long need = 0;
        for (int i = 0; i < list.size(); i++) { names.add(partName(i)); if (had.get(i) == null) need += list.get(i).size; }
        final long all = need;
        final String was = folder, name = base;
        new Task() {
            @Override void work() throws IOException {
                if (Files.free() < all + 20000000) throw new NoRoom(app.getString(R.string.zips_need, mb(all), mb(Math.max(0, Files.free()))));
                final String to = was != null ? was : Files.folder(app, name);
                main.post(new Runnable() { @Override public void run() { folder = to; } });
                final Task task = this;
                long done = 0;
                for (int i = 0; i < list.size(); i++) {
                    if (had.get(i) != null) continue;
                    final Zip.Part p = list.get(i);
                    final int k = i;
                    final long before = done;
                    main.post(new Runnable() { @Override public void run() { busyText = app.getString(R.string.saving_zip, Ui.count(k + 1), Ui.count(list.size())); } });
                    final Uri uri = Files.save(app, to, names.get(i), new Files.Writer() {
                        @Override public void write(java.io.OutputStream out) throws IOException {
                            Zip.write(source, p, out, new Zip.Progress() {
                                @Override public void at(double s) throws IOException { task.at((before + s * p.size) / all); }
                            });
                        }
                    }, p);
                    done += p.size;
                    main.post(new Runnable() { @Override public void run() { if (parts == list) saved.set(k, uri); } });
                }
            }
            @Override String doneTitle() { return Ui.many(app, R.plurals.done_saved, list.size()); }
            @Override String doneText() { return app.getString(R.string.saved_in, folder.substring(0, folder.length() - 1)); }
        }.startAway(app.getString(R.string.saving), title);
    }

    void rejoin(final List<Uri> files) {
        if (busy || files.isEmpty()) return;
        job = Job.REJOIN;
        new Task() {
            Zip.Joined j;
            Uri made;
            @Override void work() throws IOException {
                List<Zip.Source> all = new ArrayList<>();
                List<String> names = new ArrayList<>();
                try {
                    for (Uri u : files) { all.add(Files.open(app, u, this)); names.add(Files.name(app, u)); }
                    j = Zip.pieces(all, names);
                    if (!j.missing.isEmpty()) return;
                    if (Files.free() < j.size + 20000000) throw new NoRoom(app.getString(R.string.file_needs, mb(j.size)));
                    final Task task = this;
                    made = Files.save(app, Files.HOME, Files.base(j.name) + " rejoined.zip", new Files.Writer() {
                        @Override public void write(java.io.OutputStream out) throws IOException { Zip.rejoin(j, out, task); }
                    }, null);
                } finally {
                    for (Zip.Source s : all) ((Files.Picked) s).close();
                }
            }
            @Override void after(boolean ok) {
                if (!ok) return;
                if (made == null) {
                    StringBuilder s = new StringBuilder();
                    int n = j.missing.size();
                    for (int i = 0; i < Math.min(12, n); i++) s.append(i == 0 ? "" : ", ").append(j.missing.get(i));
                    String which = n > 12 ? app.getString(R.string.and_more, s, Ui.count(n - 12)) : s.toString();
                    say(app.getResources().getQuantityString(R.plurals.pieces_missing, n, j.name, Ui.count(j.pieces), which), true);
                } else {
                    say(app.getString(R.string.rejoined_text, j.name, Files.HOME.substring(0, Files.HOME.length() - 1), Files.base(j.name) + " rejoined.zip"), false);
                }
            }
            @Override String doneTitle() { return app.getString(R.string.rejoined); }
            @Override String doneText() { return joined; }
        }.startAway(app.getString(R.string.rejoining), Ui.many(app, R.plurals.zips, files.size()));
    }

    /** A size in words. It rounds down, so a zip just under the limit never reads as the limit. */
    static String mb(long n) {
        if (n < 1000000) return (n == 0 ? 0 : Math.max(1, n / 1000)) + " KB";
        boolean gb = n >= 1000000000;
        long unit = gb ? 1000000000 : 1000000, tenth = n / (unit / 10);
        if (gb) return String.format(Locale.getDefault(), "%.2f GB", Math.floor(n / 1e7) / 100);
        return tenth % 10 == 0 ? tenth / 10 + " MB" : String.format(Locale.getDefault(), "%.1f MB", tenth / 10.0);
    }
}

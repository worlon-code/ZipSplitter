package app.zipsplitter;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.OsConstants;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The job in hand. It outlives a screen that turns or closes. Everything here is read and changed
 * on the main thread; only the inside of a task runs on the worker.
 */
final class Work {
    private static Work me;
    static Work get(Context c) {
        if (me == null) me = new Work(c.getApplicationContext());
        return me;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Files.Picked source; // only the worker touches it
    private volatile boolean stop;
    private boolean late;        // Android ended the job after its 6 hours
    private int planned;

    Runnable watcher;            // told of each change
    String base = "", title;     // of the zip that is open
    Zip.Archive zip;
    BitSet out = new BitSet();   // the files that stay behind, by their place in the zip
    Tree tree;                   // the ticks while the person chooses files
    Tree.Node at;                // the folder that is open there
    List<Zip.Part> parts = new ArrayList<>();
    List<Uri> saved = new ArrayList<>();
    String folder;               // where the parts went, once all are saved
    Uri joined;                  // a file that was put back together
    boolean busy, planning, bad; // bad: the message is about a problem
    boolean away;                // the job goes on while another app is open
    String busyText, busyName, message;
    int share;                   // 0 to 1000
    String plannedFor;           // the size, as typed, that the parts are for

    private Work(Context app) {
        this.app = app;
        worker.execute(new Runnable() { @Override public void run() { Files.clearCache(Work.this.app); } });
    }

    private void changed() { if (watcher != null) watcher.run(); Saver.moved(app, this); }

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
            busy = true; stop = false; late = false; busyText = text; share = 0; message = null; bad = false;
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
                problem = e.getMessage();
            } catch (IOException | RuntimeException | OutOfMemoryError e) {
                Log.w("ZipSplitter", e);
                problem = full(e) ? "Your phone ran out of space. Free some up and try again." : e instanceof OutOfMemoryError
                        ? "This zip’s file list is too long for this phone’s memory." : "Something went wrong with the file. Try again.";
            }
            final String text = problem;
            final boolean ok = problem == null && !halted, stopped = halted;
            main.post(new Runnable() {
                @Override public void run() {
                    busy = false;
                    if (text != null) { message = text; bad = true; }
                    if (stopped) message = late ? "Android ends a job after 6 hours. Start it again to go on." : "Stopped.";
                    after(ok);
                    if (away) {
                        boolean looking = watcher != null, quiet = stopped && !late; // a person who stopped it knows
                        String title = looking || quiet ? null : ok && !bad ? doneTitle() : "Not finished";
                        Saver.end(app, title, ok && !bad ? doneText() : message);
                        away = false;
                    }
                    changed();
                }
            });
        }
    }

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
        zip = null; joined = null; tree = null; out = new BitSet();
        forget();
        new Task() {
            String name;
            Zip.Archive read;
            @Override void work() throws IOException {
                if (source != null) { source.close(); source = null; }
                name = Files.name(app, uri);
                source = Files.open(app, uri, this);
                read = Zip.read(source, this);
            }
            @Override void after(boolean ok) {
                if (!ok) return;
                title = name; base = Files.base(name); zip = read;
                if (read.entries.isEmpty()) { zip = null; message = "This zip is empty, so there is nothing to split."; return; }
                plan();
            }
        }.start("Reading the zip");
    }

    private void forget() { parts = new ArrayList<>(); saved = new ArrayList<>(); folder = null; planned++; }

    private List<Zip.Entry> chosen() {
        if (out.isEmpty()) return zip.entries;
        List<Zip.Entry> in = new ArrayList<>();
        for (Zip.Entry e : zip.entries) if (!out.get(e.i)) in.add(e);
        return in;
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
        if (any) { if (java.util.Collections.frequency(saved, null) == saved.size()) folder = null; changed(); }
    }

    /** Works out the parts again, after the size or a choice changed. */
    void plan() {
        if (zip == null || busy) return;
        plannedFor = Prefs.size(app);
        final long limit = Prefs.limit(plannedFor);
        final boolean few = Prefs.few(app), whole = Prefs.whole(app);
        final Zip.Archive z = zip;
        final List<Zip.Entry> in = chosen();
        forget();
        final int turn = planned;
        message = null; bad = false;
        planning = true;
        if (limit == 0) { planning = false; message = "Type a size of 0.1 MB or more."; bad = true; changed(); return; }
        changed();
        worker.execute(new Runnable() {
            @Override public void run() {
                List<Zip.Part> p = new ArrayList<>();
                String problem = null;
                try { p = Zip.plan(z, in, limit, few, whole); } catch (Zip.Problem e) { problem = e.getMessage(); }
                final List<Zip.Part> list = p;
                final String text = problem;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (turn != planned) return; // a newer size came in
                        planning = false;
                        parts = list; message = text; bad = text != null;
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
        final List<Zip.Part> list = parts;
        final List<Uri> had = new ArrayList<>(saved);
        final List<String> names = new ArrayList<>();
        long need = 0;
        for (int i = 0; i < list.size(); i++) { names.add(partName(i)); if (had.get(i) == null) need += list.get(i).size; }
        final long all = need;
        final String was = folder, name = base;
        new Task() {
            @Override void work() throws IOException {
                if (Files.free() < all + 20000000) throw new Zip.Problem("The zips need " + mb(all) + ", and your phone has " + mb(Math.max(0, Files.free())) + " free. Free some space up and try again.");
                final String to = was != null ? was : Files.folder(app, name);
                main.post(new Runnable() { @Override public void run() { folder = to; } });
                final Task task = this;
                long done = 0;
                for (int i = 0; i < list.size(); i++) {
                    if (had.get(i) != null) continue;
                    final Zip.Part p = list.get(i);
                    final int k = i;
                    final long before = done;
                    main.post(new Runnable() { @Override public void run() { busyText = "Saving zip " + (k + 1) + " of " + list.size(); } });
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
            @Override String doneTitle() { return list.size() == 1 ? "Your zip is saved" : "All " + list.size() + " zips are saved"; }
            @Override String doneText() { return (list.size() == 1 ? "It is in " : "They are in ") + folder.substring(0, folder.length() - 1); }
        }.startAway("Saving", title);
    }

    void rejoin(final List<Uri> files) {
        if (busy || files.isEmpty()) return;
        joined = null;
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
                    if (Files.free() < j.size + 20000000) throw new Zip.Problem("The file needs " + mb(j.size) + ". Free some space up and try again.");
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
                    for (int i = 0; i < Math.min(12, j.missing.size()); i++) s.append(i == 0 ? "" : ", ").append(j.missing.get(i));
                    if (j.missing.size() > 12) s.append(" and ").append(j.missing.size() - 12).append(" more");
                    message = "“" + j.name + "” has " + j.pieces + " pieces, and " + (j.missing.size() == 1 ? "piece " + s + " is" : "pieces " + s + " are") + " missing. Choose all of them together.";
                    bad = true;
                } else {
                    joined = made;
                    message = "“" + j.name + "” is whole again. It is in Download/Zip splitter as “" + Files.base(j.name) + " rejoined.zip”.";
                }
            }
            @Override String doneTitle() { return "Your file is whole again"; }
            @Override String doneText() { return message; }
        }.startAway("Rejoining the pieces", files.size() + " zips");
    }

    /** A size in words. It rounds down, so a zip just under the limit never reads as the limit. */
    static String mb(long n) {
        if (n < 1000) return n + " bytes";
        if (n < 1000000) return n / 1000 + " KB";
        boolean gb = n >= 1000000000;
        long unit = gb ? 1000000000 : 1000000, tenth = n / (unit / 10);
        if (gb) return String.format(Locale.getDefault(), "%.2f GB", Math.floor(n / 1e7) / 100);
        return tenth % 10 == 0 ? tenth / 10 + " MB" : String.format(Locale.getDefault(), "%.1f MB", tenth / 10.0);
    }
}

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
import java.util.Comparator;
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
    enum Job { READ, PHOTOS, SAVE, JOIN }

    private static Work me;
    static Work get(Context c) {
        if (me == null) me = new Work(c.getApplicationContext());
        return me;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private Files.Picked source; // only the worker touches it
    private Files.Store store;   // the changed photos, and only the worker touches it
    private volatile boolean stop;
    private boolean late;        // Android ended the job after its 6 hours
    private int planned;
    private List<Map<Integer, Zip.Entry>> lighter; // what stands in for a photo, by its place in the zip, for each way()
    private List<BitSet> tried;                    // the photos that were looked at, for each way()
    private BitSet placed;                         // the photos that had a place

    Runnable watcher;            // told of each change
    Job job = Job.READ;          // the one that runs, or that ran last
    String base = "", title;     // of the zip that is open, or that couldn't be opened
    Zip.Archive zip;
    BitSet out = new BitSet();   // the files that stay behind, by their place in the zip
    Tree tree;                   // the ticks while the person chooses files
    Tree.Node at;                // the folder that is open there
    boolean small, noPlace;      // the person wants smaller photos, or photos that don't tell where they were taken
    int photos;                  // how many of the chosen files are photos that can be made smaller
    int folders;                 // the main folders in it, and one more when files are in none
    int jpegs, places;           // how many can lose their place, and how many did
    List<Zip.Entry> refused = new ArrayList<>(); // the chosen files that Gmail refuses, when it is for Gmail
    long was, now;               // what those photos take up in the zip, before and after
    List<Zip.Part> parts = new ArrayList<>();
    List<Uri> saved = new ArrayList<>();
    String folder;               // where the parts went, once all are saved
    String damage;               // what a damaged zip still gave, and what it lost
    String joinedFolder;         // where the files of several zips went
    boolean busy, planning;
    boolean away;                // the job goes on while another app is open
    String busyText, busyName;
    String message, joined;      // what there is to say about the split, and about opening zips together
    boolean bad, joinedBad;      // it is about a problem
    int share;                   // 0 to 1000
    String plannedFor, goal;     // what the parts are for: the size as typed, and all of Prefs.goal

    private Work(Context app) {
        this.app = app;
        forgetPhotos();
        worker.execute(new Runnable() { @Override public void run() { Files.clearCache(Work.this.app); } });
    }

    private void changed() { if (watcher != null) watcher.run(); Saver.moved(app, this); }

    /** Keeps what there is to say with the screen that it is about. */
    private void say(String text, boolean problem) {
        if (job == Job.JOIN) { joined = text; joinedBad = problem; } else { message = text; bad = problem; }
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
        /** What to say when the phone's memory runs out. */
        int tight() { return R.string.no_memory; }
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
                problem = app.getString(full(e) ? R.string.no_space : e instanceof OutOfMemoryError ? tight() : R.string.went_wrong);
            }
            final String text = problem;
            final boolean ok = problem == null && !halted, stopped = halted;
            main.post(new Runnable() {
                @Override public void run() {
                    busy = false;
                    if (text != null) say(text, true);
                    if (stopped) say(app.getString(late ? R.string.six_hours : R.string.stopped), false);
                    String said = job == Job.JOIN ? joined : message;
                    after(ok);
                    if (away) {
                        boolean looking = Screen.open > 0, quiet = stopped && !late; // a person who stopped it knows
                        boolean fine = ok && !(job == Job.JOIN && joinedBad);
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

    boolean saving() { return busy && job == Job.SAVE; }
    void stop() { stop = true; }
    void timeUp() { late = true; stop = true; }

    void open(final Uri uri) {
        if (busy) return;
        job = Job.READ;
        zip = null; title = null; damage = null; tree = null; out = new BitSet();
        small = false; noPlace = Prefs.noPlace(app);
        forgetPhotos();
        forget();
        Share.last(app, null, false, null); // the widget is about this zip from now on
        new Task() {
            String name;
            Zip.Archive read;
            List<String> lost;
            @Override void work() throws IOException {
                if (source != null) { source.close(); source = null; }
                if (store != null) { store.close(); store = null; }
                name = Files.name(app, uri);
                source = Files.open(app, uri, this);
                try {
                    read = Zip.read(source, this);
                } catch (Zip.Problem p) {
                    if (!p.damaged()) throw p;
                    if (Merge.part(name)) throw new Zip.Problem(Zip.Why.MULTI);
                    main.post(new Runnable() { @Override public void run() { busyText = app.getString(R.string.rescuing); changed(); } });
                    lost = new ArrayList<>();
                    read = Zip.rescue(source, lost, this);
                    if (read == null) throw p;
                }
                spare(read.entries.size());
            }
            @Override void after(boolean ok) {
                title = name;
                if (!ok) return;
                base = Files.base(name); zip = read;
                if (lost != null) {
                    int good = 0;
                    for (Zip.Entry e : read.entries) if (!e.folder) good++;
                    damage = Ui.many(app, R.plurals.rescued, good) + left(lost, read.stops);
                }
                if (read.entries.isEmpty()) { zip = null; say(app.getString(R.string.empty_zip), true); return; }
                plan();
            }
        }.start(app.getString(R.string.reading));
    }

    /** A list that only just fits leaves no room to work with it. It is better to say so now than halfway. */
    private static void spare(int files) {
        if (new byte[1000000 + 250 * Math.min(files, 4000000)].length == 0) throw new OutOfMemoryError();
    }

    /** Says which files were left out because they are damaged. */
    private String left(List<String> lost, boolean stops) {
        String s = lost.isEmpty() ? "" : "\n\n" + app.getResources().getQuantityString(R.plurals.lost_files, lost.size(), Ui.count(lost.size()), some(lost, 3));
        return stops ? s + "\n\n" + app.getString(R.string.zip_stops) : s;
    }

    /** The first of these names, with no folders, and how many more there are. */
    private String some(List<String> names, int most) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(most, names.size()); i++) s.append(i == 0 ? "" : ", ").append(names.get(i).substring(names.get(i).replace('\\', '/').lastIndexOf('/') + 1));
        return names.size() > most ? app.getString(R.string.and_more, s, Ui.count(names.size() - most)) : s.toString();
    }

    private void forget() { parts = new ArrayList<>(); saved = new ArrayList<>(); folder = null; planned++; }

    private void forgetPhotos() {
        lighter = new ArrayList<>(); tried = new ArrayList<>(); placed = new BitSet();
        for (int k = 0; k < 4; k++) { lighter.add(new HashMap<Integer, Zip.Entry>()); tried.add(new BitSet()); }
    }

    /** What is done to photos, as a number: 0 for nothing, 1 for smaller, 2 for no place, 3 for both. */
    private int way() { return (small ? 1 : 0) + (noPlace ? 2 : 0); }

    /** The files that go into the zips, with the changed photos in their places. Counts the photos too. */
    private List<Zip.Entry> chosen() {
        List<Zip.Entry> in = new ArrayList<>(zip.entries.size());
        refused = new ArrayList<>();
        boolean gmail = Prefs.gmail(app);
        photos = jpegs = places = 0; was = now = 0;
        for (Zip.Entry e : zip.entries) {
            if (out.get(e.i)) continue;
            if (gmail && Gmail.refuses(e)) { refused.add(e); continue; }
            Zip.Entry light = lighter.get(way()).get(e.i), use = light == null ? e : light;
            in.add(use);
            if (Photos.tells(e)) { jpegs++; if (placed.get(e.i)) places++; }
            if (Photos.can(e)) { photos++; was += e.csize; now += use.csize; }
        }
        return in;
    }

    void small(boolean on) {
        if (busy || zip == null || small == on) return;
        small = on;
        plan();
    }

    void noPlace(boolean on) {
        if (busy || zip == null || noPlace == on) return;
        noPlace = on;
        plan();
    }

    /** Changes the chosen photos that weren't tried yet, and then works out the zips. */
    private void change(final List<Zip.Entry> todo) {
        job = Job.PHOTOS;
        forget();
        final Map<Integer, Zip.Entry> to = lighter.get(way());
        final BitSet seen = tried.get(way()), had = placed;
        final boolean smaller = small, blank = noPlace;
        final int words = smaller ? R.string.photos_at : R.string.places_at;
        final String all = Ui.count(todo.size());
        final Map<Integer, String> names = Photos.names(zip.entries);
        new Task() {
            @Override void work() throws IOException {
                if (store == null) store = new Files.Store(app);
                boolean weak = app.getSystemService(ActivityManager.class).isLowRamDevice(); // each photo takes up to 80 MB while it is worked on
                int hands = weak ? 1 : Math.max(1, Math.min(3, Runtime.getRuntime().availableProcessors() / 2));
                ExecutorService pool = Executors.newFixedThreadPool(hands);
                long room = Runtime.getRuntime().maxMemory() / 4, held = 0; // bytes of the photos that are open at the same time
                Deque<Zip.Entry> left = new ArrayDeque<>(todo), heavy = new ArrayDeque<>(), which = new ArrayDeque<>();
                Deque<Future<byte[][]>> made = new ArrayDeque<>();
                boolean alone = false; // at the end, the photos that ran out of memory get another try, one at a time
                int count = 0;
                try {
                    while (true) {
                        if (left.isEmpty() && which.isEmpty()) {
                            if (alone || heavy.isEmpty()) break;
                            alone = true;
                            left = heavy;
                        }
                        if (!left.isEmpty() && (which.isEmpty() || !alone && which.size() <= hands && held + left.peek().usize <= room)) {
                            final Zip.Entry e = left.remove();
                            final boolean last = alone;
                            byte[] file = null;
                            try {
                                file = Zip.content(source, e);
                            } catch (OutOfMemoryError tight) {
                                if (!last) { heavy.add(e); continue; }
                                if (blank && Photos.tells(e)) throw tight; // never quietly leaves the place in
                            }
                            final byte[] b = file;
                            which.add(e);
                            held += e.usize;
                            made.add(pool.submit(new Callable<byte[][]>() { @Override public byte[][] call() {
                                byte[] small = null;
                                try {
                                    if (b != null && smaller && Photos.can(e)) small = Photos.smaller(b);
                                } catch (OutOfMemoryError tight) {
                                    if (!last) throw tight; // a huge photo stays as it is
                                }
                                byte[] clean = b != null && blank ? Photos.withoutPlace(small == null ? b : small) : null;
                                return new byte[][] {clean == null ? small : clean, clean, small};
                            } }));
                            continue;
                        }
                        final Zip.Entry e = which.remove();
                        held -= e.usize;
                        byte[][] m = new byte[3][];
                        try {
                            m = made.remove().get();
                        } catch (ExecutionException bad) {
                            if (bad.getCause() instanceof OutOfMemoryError) {
                                if (alone) throw (OutOfMemoryError) bad.getCause();
                                heavy.add(e);
                                continue;
                            }
                        } catch (InterruptedException end) {
                            throw new Zip.Stopped();
                        }
                        final byte[] b = m[0];
                        final boolean place = m[1] != null;
                        final Zip.Entry light = b == null ? null : Zip.instead(e, store, store.add(b), b, m[2] == null ? null : names.get(e.i));
                        final int done = ++count;
                        main.post(new Runnable() {
                            @Override public void run() {
                                seen.set(e.i);
                                if (light != null) to.put(e.i, light);
                                if (place) had.set(e.i);
                                busyText = app.getString(words, Ui.count(done), all);
                            }
                        });
                        at((double) done / todo.size());
                    }
                } finally {
                    pool.shutdownNow();
                }
            }
            @Override void after(boolean ok) {
                String text = message;
                if (!ok) { // what was done stays for another try
                    if (noPlace) text += " " + app.getString(R.string.places_left);
                    small = noPlace = false;
                }
                boolean problem = bad;
                plan();
                say(text, problem);
            }
            @Override String doneTitle() { return app.getString(smaller ? R.string.done_photos : R.string.done_places); }
            @Override String doneText() { return app.getString(R.string.done_photos_text); }
            @Override int tight() { return R.string.no_memory_photo; }
        }.startAway(app.getString(words, Ui.count(0), all), title);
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
        goal = Prefs.goal(app);
        List<Zip.Entry> todo = new ArrayList<>();
        if (way() > 0) for (Zip.Entry e : zip.entries) if (!out.get(e.i) && !tried.get(way()).get(e.i) && (noPlace && Photos.tells(e) || small && Photos.can(e))) todo.add(e);
        if (!todo.isEmpty()) { change(todo); return; }
        final Plan how = new Plan();
        how.limit = Prefs.limit(plannedFor); how.into = Prefs.into(app); how.fill = Prefs.fill(app); how.whole = Prefs.whole(app);
        final Zip.Archive z = zip;
        final List<Zip.Entry> in = chosen(), apart = new ArrayList<>();
        int with = Prefs.refused(app);
        if (with == Gmail.APART) apart.addAll(refused);
        else if (with == Gmail.IN && !refused.isEmpty()) { // back to their places
            in.addAll(refused);
            Collections.sort(in, new Comparator<Zip.Entry>() { @Override public int compare(Zip.Entry a, Zip.Entry b) { return Integer.compare(a.i, b.i); } });
        }
        forget();
        final int turn = planned;
        message = null; bad = false;
        planning = true;
        if (how.limit == 0 && how.into == 0) { planning = false; message = app.getString(R.string.size_bad); bad = true; changed(); return; }
        if (in.isEmpty() && apart.isEmpty()) { planning = false; message = app.getString(R.string.none_left); bad = true; changed(); return; }
        changed();
        worker.execute(new Runnable() {
            @Override public void run() {
                List<Zip.Part> p = new ArrayList<>();
                String problem = null;
                int g = 0;
                try {
                    p = how.make(z, in, apart);
                    g = Plan.folders(z.entries).size();
                } catch (Zip.Problem e) {
                    problem = Ui.why(app, e);
                } catch (RuntimeException | OutOfMemoryError e) {
                    Log.w("ZipSplitter", e);
                    p = new ArrayList<>();
                    problem = app.getString(e instanceof OutOfMemoryError ? R.string.no_memory : R.string.went_wrong);
                }
                final int groups = g;
                final List<Zip.Part> list = p;
                final String text = problem;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (turn != planned) return; // a newer size came in
                        planning = false;
                        parts = list;
                        folders = groups;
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
        Zip.Part p = parts.get(i);
        String what = p.apart ? "-not-gmail" : p.folder == null || p.folder.isEmpty() ? "" : "-" + Files.base(p.folder + ".zip");
        String name = base + "-part" + String.format(Locale.ROOT, "%0" + width + "d", i + 1);
        return (name + what).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 230 ? name + ".zip" : name + what + ".zip"; // a phone takes 255
    }

    /** The saved zips that go one after the other: all, or all but those that Gmail refuses. */
    List<Uri> mail() {
        boolean mixed = mixed();
        List<Uri> l = new ArrayList<>();
        for (int i = 0; i < saved.size(); i++) if (!mixed || !parts.get(i).apart) l.add(saved.get(i));
        return l;
    }
    /** Whether some zips are only for the files that Gmail refuses, beside others that it takes. */
    boolean mixed() {
        int n = 0;
        for (Zip.Part p : parts) if (p.apart) n++;
        return n > 0 && n < parts.size();
    }
    boolean cut() {
        for (Zip.Part p : parts) if (p.kind == Zip.Kind.PIECE) return true;
        return false;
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
                    final Uri uri = Files.save(app, to, names.get(i), "application/zip", new Files.Writer() {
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
            @Override void after(boolean ok) { if (!ok) SizeWidget.refresh(app); else Share.last(app, name, cut(), mail()); }
            @Override String doneTitle() { return Ui.many(app, R.plurals.done_saved, list.size()); }
            @Override String doneText() { return app.getString(R.string.saved_in, folder.substring(0, folder.length() - 1)); }
        }.startAway(app.getString(R.string.saving), title);
    }

    /** Unpacks several zips into one folder, with any cut files put back together. */
    void join(final List<Uri> files) {
        if (busy || files.isEmpty()) return;
        job = Job.JOIN;
        joinedFolder = null;
        new Task() {
            Merge m;
            String to;
            int whole;
            @Override void work() throws IOException {
                List<Files.Picked> all = new ArrayList<>();
                List<String> names = new ArrayList<>(), bases = new ArrayList<>();
                List<Uri> made = new ArrayList<>();
                boolean ok = false;
                try {
                    for (Uri u : files) { all.add(Files.open(app, u, this)); names.add(Files.name(app, u)); bases.add(Files.base(Files.name(app, u))); }
                    m = Merge.of(all, names, this);
                    if (m.set != null || m.half != null || m.items.isEmpty()) return;
                    if (Files.free() < m.size + 20000000) throw new NoRoom(app.getString(R.string.files_need, mb(m.size), mb(Math.max(0, Files.free()))));
                    String folder = Files.folder(app, "Opened/" + Merge.title(bases));
                    final Task task = this;
                    final String count = Ui.count(m.items.size());
                    long done = 0;
                    for (int i = 0; i < m.items.size(); i++) {
                        final Merge.Item it = m.items.get(i);
                        final long before = done;
                        final String at = Ui.count(i + 1);
                        main.post(new Runnable() { @Override public void run() { busyText = app.getString(R.string.opening_at, at, count); } });
                        task.at((double) done / Math.max(1, m.size));
                        Uri saved = null;
                        for (Merge.Item from = it; from != null && saved == null; from = from.spare) { // the same file can be whole in another zip
                            final Merge.Item one = from;
                            try {
                                saved = Files.save(app, folder + it.folder, it.name, null, new Files.Writer() {
                                    @Override public void write(java.io.OutputStream out) throws IOException {
                                        Zip.unpack(one.from, one.entry, out, new Zip.Progress() {
                                            @Override public void at(double s) throws IOException { task.at((before + s * it.entry.usize) / Math.max(1, m.size)); }
                                        });
                                    }
                                }, null);
                            } catch (Zip.Problem p) {
                                if (p.why != Zip.Why.DAMAGED_AT) throw p;
                            }
                        }
                        if (saved != null) made.add(saved); else m.lost.add(it.folder + it.name);
                        done += it.entry.usize;
                    }
                    if (made.isEmpty()) throw new Zip.Problem(Zip.Why.ZIP_BAD, names.get(0));
                    whole = made.size();
                    to = folder;
                    ok = true;
                } finally {
                    for (Files.Picked s : all) s.close();
                    if (!ok) for (Uri u : made) app.getContentResolver().delete(u, null, null); // no half a folder
                }
            }
            @Override void after(boolean ok) {
                if (!ok) return;
                if (m.set != null) {
                    say(app.getString(R.string.parts_missing, m.set, some(m.parts, 12)), true);
                    return;
                }
                if (m.half != null) {
                    StringBuilder s = new StringBuilder();
                    int n = m.missing.size();
                    for (int i = 0; i < Math.min(12, n); i++) s.append(i == 0 ? "" : ", ").append(m.missing.get(i));
                    String which = n > 12 ? app.getString(R.string.and_more, s, Ui.count(n - 12)) : s.toString();
                    say(app.getResources().getQuantityString(R.plurals.pieces_missing, n, m.half, Ui.count(m.pieces), which), true);
                    return;
                }
                if (to == null) { say(app.getString(R.string.none_inside), true); return; }
                joinedFolder = to;
                String text = app.getResources().getQuantityString(R.plurals.opened_text, whole, Ui.count(whole), to.substring(0, to.length() - 1));
                if (!m.damaged.isEmpty()) text += "\n\n" + app.getString(R.string.opened_damaged, some(m.damaged, 3));
                text += left(m.lost, m.stops);
                if (m.cuts > 0) text += "\n\n" + Ui.many(app, R.plurals.opened_cut, m.cuts);
                if (m.twins > 0) text += "\n\n" + Ui.many(app, R.plurals.opened_twins, m.twins);
                if (!m.locked.isEmpty()) text += "\n\n" + app.getResources().getQuantityString(R.plurals.opened_locked, m.locked.size(), Ui.count(m.locked.size()), Gmail.names(m.locked, 3));
                say(text, false);
            }
            @Override String doneTitle() { return app.getString(R.string.opened); }
            @Override String doneText() { return joined; }
        }.startAway(app.getString(R.string.opening), Ui.many(app, R.plurals.zips, files.size()));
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

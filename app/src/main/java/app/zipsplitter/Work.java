package app.zipsplitter;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.OsConstants;
import android.util.Log;
import android.widget.Toast;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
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
    enum Job { READ, PHOTOS, SAVE, JOIN, MAKE }

    private static Work me;
    static Work get(Context c) {
        if (me == null) me = new Work(c.getApplicationContext());
        return me;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile Files.Picked source; // only the worker changes it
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

    // The zip that was split or unzipped, once all of it is saved elsewhere and this app may delete it
    private Uri from;            // the zip that is open
    List<Uri> old = new ArrayList<>(), joinedOld = new ArrayList<>(); // empty when there is nothing to offer
    long oldSize, joinedOldSize;
    boolean oldGone;             // the open zip was deleted, so it can't be split again

    // What the chosen zips hold, while the person picks what comes out
    Merge found;                 // null when there are none
    BitSet off = new BitSet();   // the files that stay in, by their place in found.items
    String[] keys;               // their passwords, by the same place
    String zipName;              // of the first of them
    boolean bySaved;             // a saved password opened some
    boolean wrong;               // the password that was just tried opens nothing
    private List<Uri> joinedFrom;
    private List<String> bases;  // of their names, for the folder
    private String unsaved;      // a password to keep once a file has come out with it
    private final List<Files.Picked> held = new ArrayList<>(); // the chosen zips, and only the worker touches them

    /** Something that goes into a new zip: a file, or a folder with all that is in it. */
    static final class Pick {
        String name;
        boolean folder;
        long size;
        int files;
        final List<Src> all = new ArrayList<>();
    }
    static final class Src {
        final String path; // under the pick's name: "" for the file itself, such as "/Day 1/a.jpg" in a folder
        final Uri uri;     // null for a folder
        final long size, time;
        Src(String path, Uri uri, long size, long time) { this.path = path; this.uri = uri; this.size = size; this.time = time; }
    }
    /** A zip that was just made. */
    static final class Made {
        Uri uri;
        String name;
        long was, now;
    }
    final List<Pick> picks = new ArrayList<>();
    Made made;
    String madeFolder;           // where it is
    boolean apart;               // the new zip is being split now, so the split's screen goes on from here
    private boolean saveNext;    // the split saves as soon as it is worked out
    final List<Uri> lent = new ArrayList<>(); // what other apps shared, so that this app can read it with that screen closed
    String madeSaid;             // what there is to say about making one
    boolean madeBad;
    // What the person has typed and chosen for it
    String newName = "", password = "";
    boolean weak, faster, remember;

    private Work(Context app) {
        this.app = app;
        forgetPhotos();
        worker.execute(new Runnable() { @Override public void run() { Files.clearCache(Work.this.app); } });
    }

    private void changed() { if (watcher != null) watcher.run(); Saver.moved(app, this); }

    /** Keeps what there is to say with the screen that it is about. */
    private void say(String text, boolean problem) {
        if (job == Job.JOIN) { joined = text; joinedBad = problem; }
        else if (job == Job.MAKE) { madeSaid = text; madeBad = problem; }
        else { message = text; bad = problem; }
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
                    String said = job == Job.JOIN ? joined : job == Job.MAKE ? madeSaid : message;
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
    /** Whether the job in hand is the split's. */
    boolean splitting() { return busy && job != Job.JOIN && job != Job.MAKE; }
    void stop() { stop = true; }
    void timeUp() { late = true; stop = true; }

    /** Forgets the zip that was open, for a new one. */
    private void fresh() {
        zip = null; title = null; damage = null; tree = null; out = new BitSet();
        small = false; noPlace = Prefs.noPlace(app);
        oldGone = false; saveNext = false;
        forgetPhotos();
        forget();
        Share.last(app, null, false, null); // the widget is about this zip from now on
    }

    void open(final Uri uri) {
        if (busy) return;
        job = Job.READ;
        from = uri;
        fresh();
        new Task() {
            String name;
            Zip.Archive read;
            List<String> lost;
            @Override void work() throws IOException {
                close();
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
                Zip.room(400L * read.entries.size()); // a list that only just fits leaves none to work with it: better to say so now than halfway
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

    /** Closes the zip that was open. Only for the worker. */
    private void close() throws IOException {
        if (source != null) { source.close(); source = null; }
        if (store != null) { store.close(); store = null; }
    }

    /** The bytes of the zip that is open, for a look into it. */
    Zip.Source source() { return source; }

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

    private void forget() { old = new ArrayList<>(); parts = new ArrayList<>(); saved = new ArrayList<>(); folder = null; planned++; }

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
        if (any && oldGone) { // neither the zip nor all of its parts are there any more
            zip = null; title = null; message = null; damage = null;
            forget();
            changed();
            return;
        }
        if (any) { old = new ArrayList<>(); if (Collections.frequency(saved, null) == saved.size()) folder = null; changed(); }
    }

    /** Works out the parts again, after the size or a choice changed. */
    void plan() {
        if (zip == null || busy || oldGone) return;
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
                        boolean go = saveNext && text == null && !busy && Screen.open > 0; // with the app closed the phone may not allow such a start
                        saveNext = false;
                        if (go) save(); else changed();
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

    /** Whether the zips hold all that the open one holds, just as it is there. */
    private boolean whole() {
        return out.isEmpty() && damage == null && (way() == 0 || lighter.get(way()).isEmpty()) && (refused.isEmpty() || Prefs.refused(app) != Gmail.OUT);
    }

    /** Throws when there is too little room for new files in a folder. */
    private void room(int words, long bytes, String folder) throws NoRoom {
        long free = Place.free(folder);
        if (free < bytes + 20000000) throw new NoRoom(app.getString(words, mb(bytes), mb(Math.max(0, free))));
    }

    /** Deletes the zip that was split, or those that were unzipped. */
    void dropOld(final boolean split) {
        final List<Uri> all = split ? old : joinedOld;
        final long size = split ? oldSize : joinedOldSize;
        if (busy || all.isEmpty()) return;
        if (split) { old = new ArrayList<>(); oldGone = true; } else joinedOld = new ArrayList<>();
        changed();
        final Zip.Archive was = zip;
        worker.execute(new Runnable() {
            @Override public void run() {
                int stay = 0;
                for (Uri u : all) if (!Files.remove(app, u)) stay++;
                try {
                    if (split && stay == 0) close(); // only then is the space free
                } catch (IOException ignored) { /* it is as good as closed */ }
                final int left = stay;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (split && left > 0 && zip == was) oldGone = false;
                        Toast.makeText(app, left == 0 ? app.getString(R.string.deleted, mb(size)) : Ui.many(app, R.plurals.not_deleted, left), Toast.LENGTH_LONG).show();
                        changed();
                    }
                });
            }
        });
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
        final Uri it = whole() ? from : null;
        new Task() {
            long gives = -1; // how much space the old zip takes up, when it can go
            @Override void work() throws IOException {
                Place.look(app);
                final String to = was != null ? was : Files.folder(app, name);
                room(R.string.zips_need, all, to);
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
                    }, new Files.Check() {
                        @Override public void check(Files.Picked back) throws IOException { Zip.check(back, p); }
                    });
                    done += p.size;
                    main.post(new Runnable() { @Override public void run() { if (parts == list) saved.set(k, uri); } });
                }
                if (it != null && Files.mayRemove(app, it)) gives = source.size();
            }
            @Override void after(boolean ok) {
                if (!ok) { SizeWidget.refresh(app); return; }
                Share.last(app, name, cut(), mail());
                if (gives >= 0) { old.add(it); oldSize = gives; }
            }
            @Override String doneTitle() { return Ui.many(app, R.plurals.done_saved, list.size()); }
            @Override String doneText() { return app.getString(R.string.saved_in, Place.words(app, folder)); }
        }.startAway(app.getString(R.string.saving), title);
    }

    /** Reads the chosen zips, with any cut files put back together, and tries the saved passwords on them. */
    void join(final List<Uri> files) {
        if (busy || files.isEmpty()) return;
        job = Job.JOIN;
        joinedFolder = null;
        joinedOld = new ArrayList<>();
        joinedFrom = files;
        drop();
        final List<String> saved = Vault.toTry(app);
        new Task() {
            Merge m;
            String[] k;
            String first;
            final List<String> names = new ArrayList<>(), stems = new ArrayList<>();
            boolean used;
            @Override void work() throws IOException {
                boolean ok = false;
                try {
                    for (Uri u : files) {
                        held.add(Files.open(app, u, this));
                        names.add(Files.name(app, u));
                        stems.add(Files.base(Files.name(app, u)));
                    }
                    first = names.get(0);
                    m = Merge.of(held, names, this);
                    if (m.set != null || m.half != null || m.items.isEmpty()) return;
                    k = new String[m.items.size()];
                    for (String password : saved) used |= m.unlock(k, password, true, this) > 0;
                    ok = true;
                } finally {
                    if (!ok) release();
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
                if (m.items.isEmpty()) { say(app.getString(R.string.none_inside), true); return; }
                found = m; keys = k; bySaved = used; bases = stems; zipName = first;
            }
        }.start(app.getString(R.string.opening));
    }

    /** Closes the chosen zips. Only for the worker. */
    private void release() {
        for (Files.Picked p : held) p.close();
        held.clear();
    }

    /** Forgets the chosen zips. */
    void drop() {
        found = null; keys = null; off = new BitSet(); bySaved = false; wrong = false; unsaved = null;
        worker.execute(new Runnable() { @Override public void run() { release(); } });
    }

    /** How many of the chosen files still need a password. */
    int need() {
        int n = 0;
        if (found != null) for (int i = 0; i < keys.length; i++) if (!off.get(i) && keys[i] == null && found.items.get(i).entry.locked) n++;
        return n;
    }

    /** How many files would come out now. */
    int ready() {
        int n = 0;
        if (found != null) for (int i = 0; i < keys.length; i++) if (!off.get(i) && (keys[i] != null || !found.items.get(i).entry.locked)) n++;
        return n;
    }

    /** Tries a password that the person typed. wrong tells whether it opened nothing. */
    void unlock(final String typed, final boolean keep) {
        if (busy || found == null || typed.isEmpty()) return;
        job = Job.JOIN;
        wrong = false;
        final Merge m = found;
        final String[] k = keys.clone();
        final String name = zipName;
        new Task() {
            int got;
            @Override void work() throws IOException { got = m.unlock(k, typed, false, this); }
            @Override void after(boolean ok) {
                if (!ok || found != m) return;
                if (got == 0) { wrong = true; return; }
                keys = k;
                if (!keep) return;
                if (m.proven) Vault.add(app, name, typed); else unsaved = typed; // kept only once it has opened a file
            }
        }.start(app.getString(R.string.checking_password));
    }

    /** Takes the chosen files out of the zips into one new folder. */
    void unzip() {
        if (busy || found == null || ready() == 0) return;
        job = Job.JOIN;
        joinedFolder = null;
        final Merge m = found;
        final String[] k = keys.clone();
        final BitSet skip = (BitSet) off.clone();
        final List<String> stems = bases;
        final int left = need();
        final List<Uri> from = joinedFrom;
        joinedOld = new ArrayList<>();
        new Task() {
            long gives = -1; // how much space the zips take up, when they can go
            String to;
            int whole;
            long total;
            final Set<String> worked = new HashSet<>(); // the passwords that opened a file
            final List<Integer> other = new ArrayList<>(); // the files that turned out to have another one
            final List<String> lost = new ArrayList<>(m.lost);
            @Override void work() throws IOException {
                List<Integer> chosen = new ArrayList<>();
                for (int i = 0; i < m.items.size(); i++) {
                    if (skip.get(i) || k[i] == null && m.items.get(i).entry.locked) continue;
                    chosen.add(i);
                    total += m.items.get(i).entry.usize;
                }
                Place.look(app);
                room(R.string.files_need, total, Place.home(app));
                String folder = Files.folder(app, "Opened/" + Merge.title(stems));
                List<Uri> out = new ArrayList<>();
                boolean ok = false;
                try {
                    final Task task = this;
                    final String count = Ui.count(chosen.size());
                    long done = 0;
                    for (int n = 0; n < chosen.size(); n++) {
                        final int i = chosen.get(n);
                        final Merge.Item it = m.items.get(i);
                        final long before = done;
                        final String at = Ui.count(n + 1);
                        main.post(new Runnable() { @Override public void run() { busyText = app.getString(R.string.opening_at, at, count); } });
                        task.at((double) done / Math.max(1, total));
                        Uri saved = null;
                        boolean shut = false;
                        for (Merge.Item from = it; from != null && saved == null; from = from.spare) { // the same file can be whole in another zip
                            final Merge.Item one = from;
                            try {
                                saved = Files.save(app, folder + it.folder, it.name, null, new Files.Writer() {
                                    @Override public void write(java.io.OutputStream out) throws IOException {
                                        Zip.unpack(one.from, one.entry, out, new Zip.Progress() {
                                            @Override public void at(double s) throws IOException { task.at((before + s * it.entry.usize) / Math.max(1, total)); }
                                        }, k[i]);
                                    }
                                }, null);
                            } catch (Zip.Problem p) {
                                if (p.why != Zip.Why.DAMAGED_AT && p.why != Zip.Why.WRONG_PASSWORD) throw p;
                                shut |= p.why == Zip.Why.WRONG_PASSWORD;
                            }
                        }
                        if (saved != null) out.add(saved); else if (shut) other.add(i); else lost.add(it.folder + it.name);
                        if (saved != null && k[i] != null) worked.add(k[i]);
                        done += it.entry.usize;
                    }
                    if (out.isEmpty() && other.isEmpty()) throw new Zip.Problem(Zip.Why.ZIP_BAD, zipName);
                    whole = out.size();
                    to = folder;
                    ok = true;
                } finally {
                    if (!ok) for (Uri u : out) Files.remove(app, u); // no half a folder
                }
                if (skip.isEmpty() && left == 0 && other.isEmpty() && lost.isEmpty() && m.damaged.isEmpty() && m.locked.isEmpty() && !m.stops) { // all of it came out
                    long size = 0;
                    boolean may = true;
                    for (Files.Picked p : held) size += p.size();
                    for (Uri u : from) may &= Files.mayRemove(app, u);
                    if (may) gives = size;
                }
                if (other.isEmpty()) release();
            }
            @Override void after(boolean ok) {
                if (!ok) return; // the list stays, for another try
                if (unsaved != null && worked.contains(unsaved)) Vault.add(app, zipName, unsaved);
                unsaved = null;
                if (!other.isEmpty()) { // what is left to take out is ticked, and asks for its password
                    for (int i : other) keys[i] = null;
                    off.set(0, m.items.size());
                    for (int i : other) off.clear(i);
                    String some = whole == 0 ? "" : app.getResources().getQuantityString(R.plurals.opened_text, whole, Ui.count(whole), Place.words(app, to)) + "\n\n";
                    say(some + Ui.many(app, R.plurals.password_more, other.size()), true);
                    return;
                }
                found = null; keys = null;
                joinedFolder = to;
                if (gives >= 0) { joinedOld = new ArrayList<>(from); joinedOldSize = gives; }
                String text = app.getResources().getQuantityString(R.plurals.opened_text, whole, Ui.count(whole), Place.words(app, to));
                if (!m.damaged.isEmpty()) text += "\n\n" + app.getString(R.string.opened_damaged, some(m.damaged, 3));
                text += left(lost, m.stops);
                if (m.cuts > 0) text += "\n\n" + Ui.many(app, R.plurals.opened_cut, m.cuts);
                if (m.twins > 0) text += "\n\n" + Ui.many(app, R.plurals.opened_twins, m.twins);
                if (left > 0) text += "\n\n" + Ui.many(app, R.plurals.still_locked, left);
                if (!m.locked.isEmpty()) text += "\n\n" + app.getResources().getQuantityString(R.plurals.opened_locked, m.locked.size(), Ui.count(m.locked.size()), Gmail.names(m.locked, 3));
                say(text, false);
            }
            @Override String doneTitle() { return app.getString(R.string.opened); }
            @Override String doneText() { return joined; }
        }.startAway(app.getString(R.string.opening), Ui.many(app, R.plurals.files, ready()));
    }

    // ---- Making a zip

    /** Starts a new zip with files that another app shared. */
    void shared(List<Uri> files) {
        if (busy) return;
        clearPicks();
        newName = ""; password = ""; remember = false;
        for (Uri u : files) {
            try {
                app.grantUriPermission(app.getPackageName(), u, Intent.FLAG_GRANT_READ_URI_PERMISSION); // else it would end with the screen that got it
                lent.add(u);
            } catch (RuntimeException e) { // then the screen has to stay
                Log.i("ZipSplitter", "Can't keep " + u.getAuthority());
            }
        }
        add(files);
    }

    private void clearPicks() {
        picks.clear();
        for (Uri u : lent) {
            try { app.revokeUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION); } catch (RuntimeException e) { Log.i("ZipSplitter", "Can't give back " + u.getAuthority()); }
        }
        lent.clear();
    }

    /** Adds files that the person chose. */
    void add(final List<Uri> files) { gather(files, null); }
    /** Adds a folder that the person chose, with all that is in it. */
    void addFolder(Uri tree) { gather(null, tree); }

    private void gather(final List<Uri> files, final Uri tree) {
        if (busy) return;
        job = Job.MAKE;
        made = null;
        new Task() {
            final List<Pick> got = new ArrayList<>();
            @Override void work() throws IOException {
                if (tree != null) got.add(Files.tree(app, tree, this));
                else for (Uri u : files) {
                    got.add(Files.pick(app, u));
                    at(0);
                }
            }
            @Override void after(boolean ok) { if (ok) picks.addAll(got); }
        }.start(app.getString(R.string.reading_files));
    }

    void remove(int i) {
        if (busy || i < 0 || i >= picks.size()) return;
        picks.remove(i);
        made = null;
        changed();
    }

    /** The name of a new zip when the person types none: that of the first thing in it. */
    String usualName() { return picks.isEmpty() ? "" : picks.get(0).name.replaceAll("(?<=.)\\.[^.]{1,8}$", ""); }

    /**
     * Puts what was chosen into one new zip, and opens it again to check every file before it shows in its folder.
     * When it is to be several, it is first made in the app's cache. One that is over the size is then split from there.
     */
    void make(String typed) {
        if (busy || picks.isEmpty()) return;
        job = Job.MAKE;
        made = null;
        final List<Pick> list = new ArrayList<>(picks);
        String stem = Files.base(typed.trim().isEmpty() ? usualName() : typed.trim());
        final String name = stem + ".zip", pw = password;
        final int lock = weak ? Pack.WEAK : Pack.STRONG, level = faster ? 0 : 6;
        final boolean keep = remember, several = Prefs.several(app), always = Prefs.into(app) > 0, gmail = Prefs.gmail(app);
        final long limit = Prefs.limit(Prefs.size(app));
        new Task() {
            final Made m = new Made();
            Zip.Archive read; // of the zip that is to be split
            String to;
            @Override void work() throws IOException {
                List<Pack.Item> items = new ArrayList<>();
                Set<String> taken = new HashSet<>();
                long all = 0;
                for (Pick p : list) {
                    String top = Pack.unique(taken, p.name);
                    for (final Src s : p.all) {
                        String path = top + s.path;
                        if (!s.path.isEmpty() && s.uri != null) path = Pack.unique(taken, path);
                        all += Math.max(0, s.size);
                        items.add(new Pack.Item(s.uri == null ? path + "/" : path, s.size, s.time, s.uri == null ? null : new Pack.Input() {
                            @Override public InputStream open() throws IOException { return Files.stream(app, s.uri); }
                        }));
                    }
                }
                final long total = all;
                Place.look(app);
                to = Files.newZips(app);
                room(R.string.files_need, total, several ? Files.HOME : to); // the cache is on the phone, as Downloads is
                final Task task = this;
                final List<Pack.Item> in = items;
                Files.Writer write = new Files.Writer() {
                    @Override public void write(OutputStream out) throws IOException {
                        Pack.write(in, out, pw, lock, level, total, new Zip.Progress() {
                            @Override public void at(double s) throws IOException { task.at(s * 0.7); }
                        });
                    }
                };
                final Files.Check check = new Files.Check() { @Override public void check(Files.Picked back) throws IOException { read = right(back, in.size()); } };
                if (several) {
                    File f = File.createTempFile("picked", ".zip", app.getCacheDir());
                    boolean ok = false;
                    try {
                        try (OutputStream out = new BufferedOutputStream(new FileOutputStream(f), 1 << 17)) { write.write(out); }
                        final Files.Picked own = Files.own(f);
                        try {
                            check.check(own);
                            boolean refuses = false;
                            if (gmail) for (Zip.Entry e : read.entries) refuses |= Gmail.refuses(e);
                            if (always || refuses || own.size() > limit) {
                                close();
                                source = own;
                                ok = true;
                                return;
                            }
                            room(R.string.zips_need, own.size(), to);
                            m.uri = Files.save(app, to, name, "application/zip", new Files.Writer() {
                                @Override public void write(OutputStream out) throws IOException {
                                    byte[] b = new byte[1 << 17];
                                    long at = 0;
                                    for (int n; (n = own.read(at, b, 0, b.length)) > 0; at += n) { out.write(b, 0, n); task.at(1); }
                                    if (at != own.size()) throw new Zip.Problem(Zip.Why.CHECK_FAILED);
                                }
                            }, new Files.Check() { @Override public void check(Files.Picked back) throws IOException { if (back.size() != own.size()) throw new Zip.Problem(Zip.Why.CHECK_FAILED); } });
                            m.now = own.size();
                        } finally {
                            if (!ok) own.close();
                        }
                    } finally {
                        if (!ok && f.exists() && !f.delete()) Log.w("ZipSplitter", "The new zip is still in the cache");
                    }
                } else m.uri = Files.save(app, to, name, "application/zip", write, check);
                m.name = Files.name(app, m.uri); // the phone adds a number when the name is taken
                m.was = total;
            }

            /** Reads the new zip, and unpacks each file in it to see that it is right. */
            private Zip.Archive right(Files.Picked back, int count) throws IOException {
                main.post(new Runnable() { @Override public void run() { busyText = app.getString(R.string.checking_zip); } });
                Zip.Archive z = Zip.read(back, null);
                if (z.entries.size() != count) throw new Zip.Problem(Zip.Why.CHECK_FAILED);
                final Task task = this;
                for (int i = 0; i < z.entries.size(); i++) {
                    final double at = (double) i / count;
                    task.at(0.7 + 0.3 * at);
                    if (!z.entries.get(i).folder) Zip.unpack(back, z.entries.get(i), Files.NOWHERE, new Zip.Progress() {
                        @Override public void at(double s) throws IOException { task.at(0.7 + 0.3 * at); }
                    }, pw);
                }
                m.now = back.size();
                return z;
            }

            @Override void after(boolean ok) {
                if (!ok) return;
                if (keep && !pw.isEmpty()) Vault.add(app, m.uri == null ? name : m.name, pw);
                password = ""; newName = ""; remember = false;
                clearPicks();
                if (m.uri != null) { made = m; madeFolder = to; return; }
                from = null;
                fresh();
                title = name; base = Files.base(name); zip = read;
                apart = true;
                saveNext = Screen.open > 0;
                main.post(new Runnable() { @Override public void run() { plan(); } }); // once this job is all over
            }
            @Override String doneTitle() { return m.uri == null ? app.getString(R.string.parts_ready) : app.getString(R.string.zip_is_saved, m.name); }
            @Override String doneText() { return m.uri == null ? app.getString(R.string.parts_ready_text) : app.getString(R.string.saved_in, Place.words(app, to)); }
        }.startAway(app.getString(R.string.packing), name);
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

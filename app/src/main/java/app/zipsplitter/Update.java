package app.zipsplitter;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Looks at the newest GitHub release and installs its app file. Android itself refuses a file that
 * isn't signed with the key of the installed app, and asks the person before it installs.
 * Everything here is read and changed on the main thread; only the inside of a task runs on the worker.
 */
final class Update {
    enum State { IDLE, CHECKING, NEWEST, READY, LOADING, INSTALLING, FAILED }
    private static final long DAY = 24 * 3600 * 1000L, MOST = 100_000_000;

    private static Update me;
    static Update get(Context c) {
        if (me == null) me = new Update(c.getApplicationContext());
        return me;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    Runnable watcher; // told of each change
    State state = State.IDLE;
    String version, problem; // of the release that is newer than this app; what went wrong
    String news = "";        // what is new in it, a line for each change
    int share; // 0 to 1000
    private String link, sha;

    private Update(Context app) { this.app = app; }

    String installed() {
        try {
            return app.getPackageManager().getPackageInfo(app.getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "0";
        }
    }

    /** Whether version a, such as "1.10" or "v1.10", is newer than b, such as "1.9". */
    static boolean newer(String a, String b) {
        String[] x = a.replaceAll("^[vV]", "").split("\\."), y = b.replaceAll("^[vV]", "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = number(x, i), q = number(y, i);
            if (p != q) return p > q;
        }
        return false;
    }

    private static long number(String[] s, int i) {
        if (i >= s.length || !s[i].matches("\\d{1,9}.*")) return 0;
        return Long.parseLong(s[i].replaceAll("^(\\d{1,9}).*", "$1"));
    }

    private void set(State s, String why) {
        state = s;
        problem = why;
        if (watcher != null) watcher.run();
    }

    private void post(final State s, final String why) {
        main.post(new Runnable() { @Override public void run() { set(s, why); } });
    }

    private boolean active() { return state == State.CHECKING || state == State.LOADING || state == State.INSTALLING; }

    /** Once a day when the app opens. With no internet it says nothing and tries again next time. */
    void checkQuietly() {
        long ago = System.currentTimeMillis() - Prefs.checked(app);
        if (state == State.IDLE && (ago < 0 || ago > DAY)) check(true);
    }

    void check(final boolean quiet) {
        if (active()) return;
        if (!quiet) set(State.CHECKING, null);
        worker.execute(new Runnable() {
            @Override public void run() {
                try {
                    HttpURLConnection c = open(app.getString(R.string.update_url));
                    try {
                        int code = c.getResponseCode();
                        if (code == 404) { post(State.NEWEST, null); return; } // no release yet
                        if (code != 200) throw new IOException("GitHub answered " + code);
                        ByteArrayOutputStream text = new ByteArrayOutputStream();
                        copy(c.getInputStream(), text, 2_000_000, 0, null);
                        read(new JSONObject(new String(text.toByteArray(), StandardCharsets.UTF_8)));
                    } finally {
                        c.disconnect();
                    }
                } catch (IOException | JSONException | RuntimeException e) {
                    Log.w("ZipSplitter", e);
                    if (!quiet) post(State.FAILED, app.getString(R.string.update_no_check));
                }
            }
        });
    }

    /** The release notes as plain lines: what the release says itself, or else GitHub's own list of changes. No links and no names. */
    static String news(String body) {
        String[] halves = body.split("(?mi)^#+\\s*What's Changed\\s*$", 2);
        String own = lines(halves[0]);
        return own.isEmpty() && halves.length > 1 ? lines(halves[1].split("(?mi)^#+\\s*New Contributors", 2)[0]) : own;
    }

    private static String lines(String text) {
        StringBuilder s = new StringBuilder();
        int n = 0;
        for (String l : text.split("\\R")) {
            l = l.replaceAll("<!--.*?-->|</?[a-zA-Z][^>]*>", "").replaceAll("!?\\[([^\\]]*)\\]\\([^)]*\\)", "$1").replaceAll("\\s+by @\\S+ in https?://\\S+", "")
                    .replaceAll("https?://\\S+", "").replaceAll("[*_`]{2,3}|`", "").replaceAll("^\\s*(#+|[-*+]|\\d+[.)])\\s+", "").replaceAll("^Version [\\d.]+:\\s*", "").trim();
            if (l.isEmpty() || l.matches("(?i)Full Changelog.*|[-=*_ ]{3,}")) continue;
            if (n++ == 15) break;
            if (s.length() > 0) s.append('\n');
            s.append(l.length() > 300 ? l.substring(0, 299) + "…" : l);
        }
        return s.toString();
    }

    private void read(JSONObject release) throws JSONException {
        final String tag = release.getString("tag_name");
        String at = null, digest = null;
        JSONArray files = release.getJSONArray("assets");
        for (int i = 0; i < files.length() && at == null; i++) {
            JSONObject f = files.getJSONObject(i);
            if (!f.getString("name").endsWith(".apk")) continue;
            at = f.getString("browser_download_url");
            digest = f.optString("digest", "");
        }
        final String url = at, hash = digest, notes = news(release.isNull("body") ? "" : release.optString("body", ""));
        main.post(new Runnable() {
            @Override public void run() {
                Prefs.checked(app, System.currentTimeMillis());
                if (state == State.LOADING || state == State.INSTALLING) return;
                boolean ready = url != null && newer(tag, installed());
                version = ready ? tag.replaceAll("^[vV]", "") : null;
                news = notes;
                link = url;
                sha = hash;
                set(ready ? State.READY : State.NEWEST, null);
            }
        });
    }

    /** Downloads the new version and hands it to Android, which asks the person. */
    void install() {
        if (active() || link == null) return;
        share = 0;
        set(State.LOADING, null);
        final String from = link, hash = sha;
        worker.execute(new Runnable() {
            @Override public void run() {
                final File f = new File(app.getCacheDir(), "update.apk");
                try {
                    HttpURLConnection c = open(from);
                    try {
                        if (c.getResponseCode() != 200) throw new IOException("GitHub answered " + c.getResponseCode());
                        MessageDigest d = MessageDigest.getInstance("SHA-256");
                        try (OutputStream out = new FileOutputStream(f)) { copy(c.getInputStream(), out, MOST, c.getContentLengthLong(), d); }
                        if (hash.startsWith("sha256:") && !hash.equalsIgnoreCase("sha256:" + hex(d.digest()))) throw new IOException("The file differs from the release");
                    } finally {
                        c.disconnect();
                    }
                    main.post(new Runnable() { @Override public void run() { hand(f); } });
                } catch (IOException | NoSuchAlgorithmException | RuntimeException e) {
                    Log.w("ZipSplitter", e);
                    drop(f);
                    post(State.FAILED, app.getString(R.string.update_no_load));
                }
            }
        });
    }

    private void hand(final File f) {
        final boolean wait = Work.get(app).busy; // an install closes the app, so a split that began meanwhile goes first
        set(wait ? State.READY : State.INSTALLING, null);
        worker.execute(new Runnable() {
            @Override public void run() {
                try {
                    if (!wait) commit(f);
                } catch (IOException | RuntimeException e) {
                    Log.w("ZipSplitter", e);
                    post(State.FAILED, app.getString(R.string.update_no_take));
                } finally {
                    drop(f);
                }
            }
        });
    }

    private static void drop(File f) { if (f.exists() && !f.delete()) Log.w("ZipSplitter", "update.apk is still there"); }

    /** Back on the screen: Android's question is gone, so the button may ask again. */
    void back() { if (state == State.INSTALLING) set(State.READY, null); }

    private void commit(File f) throws IOException {
        PackageInstaller all = app.getPackageManager().getPackageInstaller();
        for (PackageInstaller.SessionInfo old : all.getMySessions()) all.abandonSession(old.getSessionId()); // questions left unanswered
        PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        p.setAppPackageName(app.getPackageName());
        p.setSize(f.length());
        int id = all.createSession(p);
        try (PackageInstaller.Session s = all.openSession(id)) {
            try (InputStream in = new FileInputStream(f); OutputStream out = s.openWrite("app", 0, f.length())) {
                copy(in, out, MOST, 0, null);
                s.fsync(out);
            }
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0); // Android adds the result to it
            s.commit(PendingIntent.getBroadcast(app, 0, new Intent(app, Result.class), flags).getIntentSender());
        }
    }

    /** What became of an install. Only this app and Android can call it. */
    public static final class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent i) {
            int status = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            Update u = get(c);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent ask = i.getParcelableExtra(Intent.EXTRA_INTENT);
                if (ask != null) c.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else if (status == PackageInstaller.STATUS_FAILURE_ABORTED) {
                u.set(u.link == null ? State.IDLE : State.READY, null);
            } else if (status != PackageInstaller.STATUS_SUCCESS) {
                Log.w("ZipSplitter", "Install: " + status + " " + i.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE));
                u.set(State.FAILED, c.getString(status == PackageInstaller.STATUS_FAILURE_STORAGE ? R.string.no_space
                        : status == PackageInstaller.STATUS_FAILURE_CONFLICT || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE
                        ? R.string.update_no_replace : R.string.update_no_install));
            }
        }
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15_000);
        c.setReadTimeout(20_000);
        c.setRequestProperty("User-Agent", "ZipSplitter");
        return c;
    }

    private void copy(InputStream in, OutputStream out, long most, long total, MessageDigest d) throws IOException {
        byte[] b = new byte[1 << 16];
        long done = 0;
        for (int n; (n = in.read(b)) >= 0; ) {
            done += n;
            if (done > most) throw new IOException("Too long");
            out.write(b, 0, n);
            if (d != null) d.update(b, 0, n);
            if (total <= 0) continue;
            final int s = (int) (done * 1000 / total);
            if (s / 20 != share / 20) main.post(new Runnable() { @Override public void run() { share = s; if (watcher != null) watcher.run(); } });
        }
        if (total > 0 && done != total) throw new IOException("Cut short");
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }
}

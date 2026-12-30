package app.zipsplitter;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import org.json.JSONArray;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Shares saved zips, and marks each one as shared once the person has picked an app for it. */
public final class Share extends BroadcastReceiver {
    static Runnable watcher; // the open screen, told of a new mark

    @Override public void onReceive(Context c, Intent i) {
        String[] ids = i.getStringArrayExtra("ids");
        if (ids == null) return;
        Set<String> all = Prefs.shared(c);
        for (String id : ids) all.add(id);
        Prefs.shared(c, all);
        moved(c);
    }

    /** A mark changed, so everything that names the next zip is out of date. */
    private static void moved(Context c) {
        if (watcher != null) watcher.run();
        SizeWidget.refresh(c);
        Saver.next(c);
    }

    // ---- The last split, for the widget and the notification

    /** Keeps what was saved last, so that it can be shared with the app closed. uris: null for nothing. */
    static void last(Context c, String title, boolean cut, List<Uri> uris) {
        JSONArray a = new JSONArray();
        if (uris != null && uris.size() <= 1000) {
            a.put(title).put(cut).put(System.currentTimeMillis());
            for (Uri u : uris) a.put(u.toString());
        }
        Prefs.last(c, a);
        SizeWidget.refresh(c);
    }

    /** The zips saved last, or null when all of them are shared or when that was more than a day ago. */
    static List<Uri> waiting(Context c) {
        JSONArray a = Prefs.last(c);
        long age = System.currentTimeMillis() - a.optLong(2);
        if (a.length() < 4 || age < 0 || age > 24 * 3600 * 1000L) return null;
        List<Uri> l = new ArrayList<>();
        for (int i = 3; i < a.length(); i++) l.add(Uri.parse(a.optString(i)));
        return next(l, Prefs.shared(c)) < 0 ? null : l;
    }

    /** Shares the next of them, or gives false when there is none. */
    static boolean waitingOne(Activity a) {
        List<Uri> l = waiting(a);
        if (l == null) return false;
        JSONArray last = Prefs.last(a);
        one(a, last.optString(0), l, last.optBoolean(1));
        return true;
    }

    static String id(Uri u) { return u.getLastPathSegment(); }

    /** The first zip that isn't marked, or -1. */
    static int next(List<Uri> uris, Set<String> marked) {
        for (int i = 0; i < uris.size(); i++) if (!marked.contains(id(uris.get(i)))) return i;
        return -1;
    }

    /** What the button for sharing one by one says. */
    static String label(Context c, List<Uri> uris, Set<String> marked) {
        int next = next(uris, marked), n = uris.size();
        return n == 1 ? c.getString(R.string.share_the_zip) : next < 0 ? c.getString(R.string.share_again, Ui.count(n)) : c.getString(R.string.share_zip, Ui.count(next + 1), Ui.count(n));
    }

    /** Shares the next zip. After the last one it takes the marks off, so they can be shared again. */
    static void one(Activity a, String title, List<Uri> uris, boolean cut) {
        Set<String> marked = Prefs.shared(a);
        int next = uris.size() == 1 ? 0 : next(uris, marked);
        if (next >= 0) { send(a, title, uris, next, cut); return; }
        forget(a, uris);
        moved(a);
    }

    static void forget(Context c, List<Uri> uris) {
        Set<String> marked = new HashSet<>(Prefs.shared(c));
        for (Uri u : uris) marked.remove(id(u));
        Prefs.shared(c, marked);
        String last = Prefs.last(c).toString().replace("\\/", "/");
        for (Uri u : uris) if (last.contains('"' + u.toString() + '"')) { last(c, null, false, null); break; }
    }

    /** Shares all zips of a split when i is -1, or else the one at place i. title: what was split. cut: a zip holds a piece of a cut file. */
    static void send(Activity a, String title, List<Uri> uris, int i, boolean cut) {
        send(a, new ArrayList<>(i < 0 ? uris : uris.subList(i, i + 1)), uris.size() > 1 && Prefs.note(a) ? note(a, title, i, uris.size(), cut, i >= 0 && Prefs.inside(a) ? inside(a, uris.get(i)) : null) : null);
    }

    /** The subject and the text that go along with a zip. */
    static String[] note(Context c, String title, int i, int n, boolean cut, String inside) {
        String which = i < 0 ? c.getResources().getQuantityString(R.plurals.note_all, n, title, Ui.count(n)) : c.getString(R.string.note_one, title, Ui.count(i + 1), Ui.count(n));
        return new String[] {which, c.getString(R.string.note_text, which, Ui.count(n)) + (cut ? " " + c.getString(R.string.note_cut) : "") + (inside == null ? "" : "\n\n" + c.getString(R.string.note_inside, inside))};
    }

    /** The main folders and files in a saved zip, in one line, or null when it can't be read. */
    private static String inside(Context c, Uri zip) {
        try (Files.Picked f = Files.open(c, zip, null)) {
            List<String> names = new ArrayList<>();
            for (Map.Entry<String, List<Zip.Entry>> g : Plan.folders(Zip.read(f, null).entries).entrySet()) {
                int n = 0;
                for (Zip.Entry e : g.getValue()) if (!e.folder) { n++; if (g.getKey().isEmpty()) names.add(Zip.plainName(e.text)); }
                if (n > 0 && !g.getKey().isEmpty()) names.add(g.getKey() + " (" + Ui.many(c, R.plurals.files, n) + ")");
            }
            StringBuilder s = new StringBuilder();
            for (int i = 0; i < Math.min(8, names.size()); i++) s.append(i == 0 ? "" : ", ").append(names.get(i));
            return names.isEmpty() ? null : names.size() > 8 ? c.getString(R.string.and_more, s, Ui.count(names.size() - 8)) : s.toString();
        } catch (IOException | RuntimeException | OutOfMemoryError e) { // it goes along without this line
            return null;
        }
    }

    private static void send(Activity a, ArrayList<Uri> all, String[] note) {
        if (all.isEmpty() || all.contains(null)) return;
        Intent i = new Intent(all.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE).setType("application/zip").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (all.size() == 1) i.putExtra(Intent.EXTRA_STREAM, all.get(0)); else i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, all);
        if (note != null) i.putExtra(Intent.EXTRA_SUBJECT, note[0]).putExtra(Intent.EXTRA_TEXT, note[1]);
        ClipData c = ClipData.newRawUri(null, all.get(0));
        for (int k = 1; k < all.size(); k++) c.addItem(new ClipData.Item(all.get(k)));
        i.setClipData(c);
        String[] ids = new String[all.size()];
        for (int k = 0; k < ids.length; k++) ids[k] = id(all.get(k));
        PendingIntent picked = PendingIntent.getBroadcast(a, 0, new Intent(a, Share.class).putExtra("ids", ids), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
        try {
            a.startActivity(Intent.createChooser(i, null, picked.getIntentSender())
                    .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[] {new ComponentName(a, AskActivity.class), new ComponentName(a, OpenActivity.class), new ComponentName(a, MakeActivity.class)})); // no use to share with itself
        } catch (RuntimeException e) { // too many files for one message between apps
            Toast.makeText(a, R.string.share_too_many, Toast.LENGTH_LONG).show();
        }
    }
}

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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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
        if (watcher != null) watcher.run();
    }

    static String id(Uri u) { return u.getLastPathSegment(); }

    /** The first zip that isn't marked, or -1. */
    static int next(List<Uri> uris, Set<String> marked) {
        for (int i = 0; i < uris.size(); i++) if (!marked.contains(id(uris.get(i)))) return i;
        return -1;
    }

    /** What the button for sharing one by one says. */
    static String label(List<Uri> uris, Set<String> marked) {
        int next = next(uris, marked), n = uris.size();
        return n == 1 ? "Share the zip" : next < 0 ? "All " + n + " are shared. Start again" : "Share zip " + (next + 1) + " of " + n;
    }

    /** Shares the next zip. After the last one it takes the marks off, so they can be shared again. */
    static void one(Activity a, List<Uri> uris) {
        Set<String> marked = Prefs.shared(a);
        int next = uris.size() == 1 ? 0 : next(uris, marked);
        if (next >= 0) { send(a, new ArrayList<>(uris.subList(next, next + 1))); return; }
        forget(a, uris);
        if (watcher != null) watcher.run();
    }

    static void forget(Context c, List<Uri> uris) {
        Set<String> marked = new HashSet<>(Prefs.shared(c));
        for (Uri u : uris) marked.remove(id(u));
        Prefs.shared(c, marked);
    }

    static void send(Activity a, List<Uri> uris) {
        ArrayList<Uri> all = new ArrayList<>(uris);
        if (all.isEmpty() || all.contains(null)) return;
        Intent i = new Intent(all.size() == 1 ? Intent.ACTION_SEND : Intent.ACTION_SEND_MULTIPLE).setType("application/zip").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        if (all.size() == 1) i.putExtra(Intent.EXTRA_STREAM, all.get(0)); else i.putParcelableArrayListExtra(Intent.EXTRA_STREAM, all);
        ClipData c = ClipData.newRawUri(null, all.get(0));
        for (int k = 1; k < all.size(); k++) c.addItem(new ClipData.Item(all.get(k)));
        i.setClipData(c);
        String[] ids = new String[all.size()];
        for (int k = 0; k < ids.length; k++) ids[k] = id(all.get(k));
        PendingIntent picked = PendingIntent.getBroadcast(a, 0, new Intent(a, Share.class).putExtra("ids", ids), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
        try {
            a.startActivity(Intent.createChooser(i, null, picked.getIntentSender())
                    .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[] {new ComponentName(a, MainActivity.class)})); // no use to share with itself
        } catch (RuntimeException e) { // too many files for one message between apps
            Toast.makeText(a, "That is too many to share at once. Share them one by one.", Toast.LENGTH_LONG).show();
        }
    }
}

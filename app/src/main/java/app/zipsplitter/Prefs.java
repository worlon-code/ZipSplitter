package app.zipsplitter;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** The size and the choices that the app and the widget share. */
final class Prefs {
    static final int[] SIZES = {10, 25, 30, 50, 100};
    /**
     * What a free account can send in one go, from each app's own help pages (December 2026), in MB. Gmail and Outlook
     * take 25 MB, but a file grows by about 37% on its way into an email, so a zip that surely fits is 18 MB.
     */
    static final String[] APPS = {"Gmail", "Outlook", "Discord", "WhatsApp"};
    static final int[] APP_SIZES = {18, 18, 20, 2000};
    static final int MOST = 12;
    private Prefs() {}

    private static SharedPreferences of(Context c) { return c.getSharedPreferences("zip", Context.MODE_PRIVATE); }

    /** The size in MB as the person typed it, such as "30" or "24.5". */
    static String size(Context c) {
        int i = app(c);
        return i < 0 ? of(c).getString("size", "30") : i < APPS.length ? String.valueOf(APP_SIZES[i]) : own(c).get(i - APPS.length)[1];
    }
    static void size(Context c, String s) { of(c).edit().putString("size", s).remove("app").remove("into").apply(); }
    /** How many zips to make, or 0 when it goes by size. */
    static int into(Context c) { return of(c).getInt("into", 0); }
    static void into(Context c, int n) { of(c).edit().putInt("into", Math.max(2, Math.min(Plan.MOST, n))).remove("app").apply(); }
    /** The named size that was chosen, or -1. The person's own ones are counted on from those in APPS. */
    static int app(Context c) { int i = of(c).getInt("app", -1); return i < names(c) ? i : -1; }
    static void app(Context c, int i) { if (i >= 0 && i < names(c)) of(c).edit().putInt("app", i).remove("into").apply(); }
    static int names(Context c) { return APPS.length + own(c).size(); }
    /** A named size, as {name, size in MB}. */
    static String[] named(Context c, int i) { return i < APPS.length ? new String[] {APPS[i], String.valueOf(APP_SIZES[i])} : own(c).get(i - APPS.length); }
    static String appName(Context c, int i) { String[] o = named(c, i); return o[0] + " " + inWords(o[1]); }
    static String inWords(String mb) {
        long n = limit(mb);
        if (n < 1000000000) return mb + "\u00a0MB"; // the number stays with its unit when the name takes two lines
        return String.valueOf(n / 1e9).replaceAll("\\.0$", "") + "\u00a0GB";
    }

    /** The sizes that the person named, each as {name, size in MB}. */
    static List<String[]> own(Context c) {
        List<String[]> l = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(of(c).getString("own", "[]"));
            for (int i = 0; i + 1 < a.length(); i += 2) l.add(new String[] {a.getString(i), a.getString(i + 1)});
        } catch (JSONException e) { /* there are none */ }
        return l;
    }
    /** Adds a size, or changes the one at place i, and chooses it. */
    static void own(Context c, int i, String name, String mb) {
        List<String[]> l = own(c);
        String[] o = {name, mb};
        if (i >= 0 && i < l.size()) l.set(i, o); else { i = l.size(); l.add(o); }
        keep(c, l, APPS.length + i);
    }
    /** Takes one away. The size it had stays on the screen. */
    static void drop(Context c, int i) {
        List<String[]> l = own(c);
        if (i < 0 || i >= l.size()) return;
        String now = size(c);
        int app = app(c), it = APPS.length + i;
        l.remove(i);
        keep(c, l, app == it ? -1 : app > it ? app - 1 : app);
        if (app == it) size(c, now);
    }
    private static void keep(Context c, List<String[]> l, int app) {
        JSONArray a = new JSONArray();
        for (String[] o : l) a.put(o[0]).put(o[1]);
        of(c).edit().putString("own", a.toString()).putInt("app", app).apply();
        if (app >= 0) of(c).edit().remove("into").apply();
    }

    /** The saved zips that were shared, by their number in the phone's list of files. */
    static Set<String> shared(Context c) { return new HashSet<>(of(c).getStringSet("shared", new HashSet<String>())); }
    static void shared(Context c, Set<String> ids) { of(c).edit().putStringSet("shared", ids).apply(); }

    /** How the zips are filled, one of those in Plan. */
    static int fill(Context c) { return of(c).getInt("fill", of(c).getBoolean("few", false) ? Plan.FEW : Plan.ORDER); } // "few" is from before version 1.5
    static void fill(Context c, int how) { of(c).edit().putInt("fill", how).apply(); }
    static boolean whole(Context c) { return of(c).getBoolean("whole", false); }
    static void whole(Context c, boolean on) { of(c).edit().putBoolean("whole", on).apply(); }

    /** What happens with files that Gmail refuses, one of those in Gmail. */
    static int refused(Context c) { return of(c).getInt("refused", Gmail.APART); }
    static void refused(Context c, int how) { of(c).edit().putInt("refused", how).apply(); }
    /** Whether Gmail is what the zips are for. */
    static boolean gmail(Context c) { return app(c) == 0; }

    /** Whether photos lose the place where they were taken. */
    static boolean noPlace(Context c) { return of(c).getBoolean("noPlace", false); }
    static void noPlace(Context c, boolean on) { of(c).edit().putBoolean("noPlace", on).apply(); }

    /** The size, or the number of zips, that a split is worked out for. A change in it needs a new one. */
    static String goal(Context c) { return into(c) > 0 ? into(c) + " zips" : (gmail(c) ? "Gmail " : "") + size(c); }

    /** The folder that the person chose for new files, or null for Downloads. */
    static String place(Context c) { return of(c).getString("place", null); }
    static void place(Context c, String tree) { of(c).edit().putString("place", tree).apply(); }

    /** Whether a new zip of the person's own files becomes several when it is over the size. */
    static boolean several(Context c) { return of(c).getBoolean("several", false); }
    static void several(Context c, boolean on) { of(c).edit().putBoolean("several", on).apply(); }

    /** Whether a note goes along with a shared zip. */
    static boolean note(Context c) { return of(c).getBoolean("note", true); }
    static void note(Context c, boolean on) { of(c).edit().putBoolean("note", on).apply(); }

    /** Whether the note also names what is in the zip. */
    static boolean inside(Context c) { return of(c).getBoolean("inside", false); }
    static void inside(Context c, boolean on) { of(c).edit().putBoolean("inside", on).apply(); }

    /** The last split, for the widget and the notification: {title, is a file cut, when, then each zip}. */
    static JSONArray last(Context c) {
        try { return new JSONArray(of(c).getString("last", "[]")); } catch (JSONException e) { return new JSONArray(); }
    }
    static void last(Context c, JSONArray a) { of(c).edit().putString("last", a.toString()).apply(); }

    /** Whether the app has asked to show notifications. */
    static boolean asked(Context c) { return of(c).getBoolean("asked", false); }
    static void asked(Context c, boolean on) { of(c).edit().putBoolean("asked", on).apply(); }

    /** The version that last asked for a star, or null. */
    static String starred(Context c) { return of(c).getString("starred", null); }
    static void starred(Context c, String version) { of(c).edit().putString("starred", version).apply(); }

    /** When the app last heard from GitHub about updates. */
    static long checked(Context c) { return of(c).getLong("checked", 0); }
    static void checked(Context c, long at) { of(c).edit().putLong("checked", at).apply(); }

    /** The limit in bytes, 1 MB being 1,000,000, or 0 when the text is no usable size. */
    static long limit(String s) {
        try {
            double mb = Double.parseDouble(s.trim().replace(',', '.'));
            return mb >= 0.1 && mb <= 1e7 ? Math.round(mb * 1e6) : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}

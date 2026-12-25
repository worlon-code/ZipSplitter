package app.zipsplitter;

import android.content.Context;
import android.content.SharedPreferences;

/** The size and the choices that the app and the widget share. */
final class Prefs {
    static final int[] SIZES = {10, 25, 30, 50, 100};
    /** What a free account can send in one go, from each app's own help pages (December 2026), with the size in MB. */
    static final String[] APPS = {"Gmail", "Outlook", "Discord", "WhatsApp"};
    static final int[] APP_SIZES = {25, 25, 20, 2000};
    private Prefs() {}

    private static SharedPreferences of(Context c) { return c.getSharedPreferences("zip", Context.MODE_PRIVATE); }

    /** The size in MB as the person typed it, such as "30" or "24.5". */
    static String size(Context c) { return of(c).getString("size", "30"); }
    static void size(Context c, String s) { of(c).edit().putString("size", s).remove("app").apply(); }
    /** The app whose limit was chosen, by its place in APPS, or -1. */
    static int app(Context c) { return of(c).getInt("app", -1); }
    static void app(Context c, int i) { of(c).edit().putString("size", String.valueOf(APP_SIZES[i])).putInt("app", i).apply(); }
    static String appName(int i) { return APPS[i] + " " + (APP_SIZES[i] < 1000 ? APP_SIZES[i] + " MB" : APP_SIZES[i] / 1000 + " GB"); }
    static boolean few(Context c) { return of(c).getBoolean("few", false); }
    static void few(Context c, boolean on) { of(c).edit().putBoolean("few", on).apply(); }
    static boolean whole(Context c) { return of(c).getBoolean("whole", false); }
    static void whole(Context c, boolean on) { of(c).edit().putBoolean("whole", on).apply(); }

    /** Whether the app has asked to show notifications. */
    static boolean asked(Context c) { return of(c).getBoolean("asked", false); }
    static void asked(Context c, boolean on) { of(c).edit().putBoolean("asked", on).apply(); }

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

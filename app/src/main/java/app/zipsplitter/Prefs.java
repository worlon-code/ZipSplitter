package app.zipsplitter;

import android.content.Context;
import android.content.SharedPreferences;

/** The size and the choices that the app and the widget share. */
final class Prefs {
    static final int[] SIZES = {10, 25, 30, 50, 100};
    private Prefs() {}

    private static SharedPreferences of(Context c) { return c.getSharedPreferences("zip", Context.MODE_PRIVATE); }

    /** The size in MB as the person typed it, such as "30" or "24.5". */
    static String size(Context c) { return of(c).getString("size", "30"); }
    static void size(Context c, String s) { of(c).edit().putString("size", s).apply(); }
    static boolean few(Context c) { return of(c).getBoolean("few", false); }
    static void few(Context c, boolean on) { of(c).edit().putBoolean("few", on).apply(); }
    static boolean whole(Context c) { return of(c).getBoolean("whole", false); }
    static void whole(Context c, boolean on) { of(c).edit().putBoolean("whole", on).apply(); }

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

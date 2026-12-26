package app.zipsplitter;

import android.app.Activity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The row of common sizes. */
final class Keys {
    private Keys() {}

    /** Draws a key for each size, with its number of MB as the tag. now: the size as typed that shows as chosen, or null. */
    static void draw(Activity a, String now, boolean enabled, View.OnClickListener tap) {
        LinearLayout keys = a.findViewById(R.id.keys);
        long limit = now == null ? 0 : Prefs.limit(now);
        keys.removeAllViews();
        for (int mb : Prefs.SIZES) {
            boolean on = limit == mb * 1000000L;
            TextView k = (TextView) a.getLayoutInflater().inflate(on ? R.layout.key_on : R.layout.key_off, keys, false);
            k.setText(String.valueOf(mb));
            k.setContentDescription(a.getString(R.string.size_mb, String.valueOf(mb)));
            k.setSelected(on);
            k.setEnabled(enabled);
            k.setTag(mb);
            k.setOnClickListener(tap);
            keys.addView(k);
        }
    }
}

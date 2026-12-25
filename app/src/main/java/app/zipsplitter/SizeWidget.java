package app.zipsplitter;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.widget.RemoteViews;

import java.util.HashMap;
import java.util.Map;

/** The Home screen widget: a key for each common size, and a button that opens the file picker. */
public final class SizeWidget extends AppWidgetProvider {
    private static final String SET = "app.zipsplitter.SET";

    @Override public void onReceive(Context c, Intent i) {
        if (!SET.equals(i.getAction())) { super.onReceive(c, i); return; }
        int mb = i.getIntExtra("mb", 0), app = i.getIntExtra("app", -1);
        if (app >= 0 && app < Prefs.APPS.length) Prefs.app(c, app); else if (mb > 0) Prefs.size(c, String.valueOf(mb));
        refresh(c);
    }

    @Override public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        for (int id : ids) m.updateAppWidget(id, views(c, m.getAppWidgetOptions(id)));
    }

    @Override public void onAppWidgetOptionsChanged(Context c, AppWidgetManager m, int id, Bundle o) {
        m.updateAppWidget(id, views(c, o));
    }

    /** Draws every placed widget again, after the size changed. */
    static void refresh(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        if (m == null) return;
        for (int id : m.getAppWidgetIds(new ComponentName(c, SizeWidget.class))) m.updateAppWidget(id, views(c, m.getAppWidgetOptions(id)));
    }

    private static RemoteViews views(Context c, Bundle o) {
        if (Build.VERSION.SDK_INT >= 31) { // the launcher picks the one that fits
            Map<SizeF, RemoteViews> all = new HashMap<>();
            all.put(new SizeF(150, 40), one(c, R.layout.widget_row));
            all.put(new SizeF(110, 130), one(c, R.layout.widget_small));
            all.put(new SizeF(240, 130), one(c, R.layout.widget_wide));
            all.put(new SizeF(240, 230), one(c, R.layout.widget_tall));
            return new RemoteViews(all);
        }
        int w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250), h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 150);
        return one(c, h < 130 ? R.layout.widget_row : w < 240 ? R.layout.widget_small : h < 230 ? R.layout.widget_wide : R.layout.widget_tall);
    }

    private static RemoteViews one(Context c, int layout) {
        RemoteViews v = new RemoteViews(c.getPackageName(), layout);
        String size = Prefs.size(c);
        boolean ok = Prefs.limit(size) > 0;
        String shown = (ok ? size : "?") + " MB";
        if (layout == R.layout.widget_wide || layout == R.layout.widget_tall) {
            v.setTextViewText(R.id.w_size, c.getString(R.string.widget_under) + " " + shown);
            v.removeAllViews(R.id.w_keys);
            for (int mb : Prefs.SIZES) {
                boolean on = ok && Prefs.limit(size) == mb * 1000000L;
                RemoteViews k = new RemoteViews(c.getPackageName(), on ? R.layout.key_on : R.layout.key_off);
                k.setTextViewText(R.id.key, String.valueOf(mb));
                k.setContentDescription(R.id.key, mb + " MB" + (on ? ", chosen" : ""));
                k.setOnClickPendingIntent(R.id.key, set(c, mb));
                v.addView(R.id.w_keys, k);
            }
            if (layout == R.layout.widget_tall) for (int i = 0; i < Prefs.APPS.length; i++) {
                int row = i < 2 ? R.id.w_names1 : R.id.w_names2;
                if (i % 2 == 0) v.removeAllViews(row);
                boolean on = Prefs.app(c) == i;
                RemoteViews k = new RemoteViews(c.getPackageName(), on ? R.layout.name_on : R.layout.name_off);
                k.setTextViewText(R.id.key, Prefs.appName(i));
                k.setContentDescription(R.id.key, Prefs.appName(i) + (on ? ", chosen" : ""));
                k.setOnClickPendingIntent(R.id.key, tap(c, 100000 + i, new Intent().putExtra("app", i)));
                v.addView(row, k);
            }
        } else { // one key that goes on to the next size
            int next = Prefs.SIZES[0];
            for (int i = Prefs.SIZES.length - 1; i >= 0; i--) if (Prefs.SIZES[i] * 1000000L > Prefs.limit(size)) next = Prefs.SIZES[i];
            v.setTextViewText(R.id.w_cycle, shown);
            v.setContentDescription(R.id.w_cycle, "Zips under " + shown + ", change to " + next + " MB");
            v.setOnClickPendingIntent(R.id.w_cycle, set(c, next));
        }
        Intent pick = new Intent(c, MainActivity.class).setAction(MainActivity.PICK).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        v.setOnClickPendingIntent(R.id.w_choose, PendingIntent.getActivity(c, 0, pick, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        return v;
    }

    private static PendingIntent set(Context c, int mb) { return tap(c, mb, new Intent().putExtra("mb", mb)); }

    private static PendingIntent tap(Context c, int id, Intent what) {
        return PendingIntent.getBroadcast(c, id, what.setClass(c, SizeWidget.class).setAction(SET), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}

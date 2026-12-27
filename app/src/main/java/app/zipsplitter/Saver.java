package app.zipsplitter;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.List;

/** Keeps the phone working on a save while the person is in another app, and shows how far it is in a notification. */
public final class Saver extends Service {
    private static final String STOP = "app.zipsplitter.STOP", RUNNING = "running", DONE = "done";
    private static final int NOW = 1, RESULT = 2;
    private static final long HOURS = 6 * 3600 * 1000L; // Android 15 ends such a job after 6 hours too
    private static Saver me;
    private static long shown;

    private PowerManager.WakeLock awake;

    /** Called when a job starts, with the app on the screen. False when the phone doesn't allow it, and then the app has to stay open. */
    static boolean start(Context c) {
        manager(c).cancel(RESULT);
        try {
            c.startForegroundService(new Intent(c, Saver.class));
            return true;
        } catch (IllegalStateException e) {
            Log.w("ZipSplitter", e);
            return false;
        }
    }

    /** Called on each step of the job. */
    static void moved(Context c, Work w) {
        long now = SystemClock.uptimeMillis();
        if (me == null || !w.busy || now - shown < 1000) return; // Android drops updates that come faster
        shown = now;
        manager(c).notify(NOW, me.running(w));
        if (w.job == Work.Job.SAVE) SizeWidget.refresh(c);
    }

    /** Called when the job is over. The result is a notification only for a person who isn't looking at the app. */
    static void end(Context c, String title, String text) {
        if (me != null) me.leave();
        SizeWidget.refresh(c);
        if (title != null) result(c, title, text, Work.get(c).job == Work.Job.SAVE && Work.get(c).allSaved());
    }

    private static void result(Context c, CharSequence title, CharSequence text, boolean saved) {
        Notification.Builder b = new Notification.Builder(c, DONE).setSmallIcon(R.drawable.ic_note).setColor(c.getColor(R.color.note)).setOnlyAlertOnce(true)
                .setContentTitle(title).setContentText(text).setStyle(new Notification.BigTextStyle().bigText(text)).setContentIntent(app(c)).setAutoCancel(true);
        List<Uri> next = saved ? Share.waiting(c) : null;
        if (next != null) b.addAction(new Notification.Action.Builder(Icon.createWithResource(c, R.drawable.ic_note), Share.label(c, next, Prefs.shared(c)), next(c, 0)).build());
        manager(c).notify(RESULT, b.build());
    }

    /** A zip was shared, so the button of the notification that is still there goes on to the next one. */
    static void next(Context c) {
        for (StatusBarNotification n : manager(c).getActiveNotifications()) {
            if (n.getId() != RESULT || n.getNotification().actions == null) continue;
            if (Share.waiting(c) == null) manager(c).cancel(RESULT);
            else result(c, n.getNotification().extras.getCharSequence(Notification.EXTRA_TITLE), n.getNotification().extras.getCharSequence(Notification.EXTRA_TEXT), true);
        }
    }

    /** Opens the share sheet for the next zip. */
    static PendingIntent next(Context c, int code) {
        return PendingIntent.getActivity(c, code, new Intent(c, NextActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    /** The person is back in the app, which shows the result itself. */
    static void seen(Context c) { manager(c).cancel(RESULT); }

    static boolean mayShow(Context c) {
        return Build.VERSION.SDK_INT < 33 || c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    @Override public void onCreate() {
        super.onCreate();
        awake = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ZipSplitter:save");
        awake.setReferenceCounted(false);
    }

    @Override public int onStartCommand(Intent i, int flags, int id) {
        Work w = Work.get(this);
        if (i != null && STOP.equals(i.getAction())) {
            w.stop();
            if (me == null) stopSelf(id);
            return START_NOT_STICKY;
        }
        me = this;
        startForeground(NOW, running(w), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC); // due after every start, even when the job is already over
        if (w.busy) awake.acquire(HOURS); else leave();
        return START_NOT_STICKY;
    }

    @Override public void onTimeout(int id, int type) {
        Work.get(this).timeUp();
        leave();
    }

    private void leave() {
        me = null;
        if (awake.isHeld()) awake.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    @Override public void onDestroy() {
        super.onDestroy();
        if (me == this) me = null;
        if (awake.isHeld()) awake.release();
    }

    @Override public IBinder onBind(Intent i) { return null; }

    private Notification running(Work w) {
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, Saver.class).setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = new Notification.Builder(this, RUNNING).setSmallIcon(R.drawable.ic_note).setColor(getColor(R.color.note))
                .setContentTitle(w.busyText).setContentText(w.busyName).setProgress(1000, w.share, w.share == 0)
                .setContentIntent(app(this)).setOngoing(true).setOnlyAlertOnce(true).setCategory(Notification.CATEGORY_PROGRESS)
                .addAction(new Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_note), getString(R.string.stop), stop).build());
        if (Build.VERSION.SDK_INT >= 31) b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        return b.build();
    }

    private static PendingIntent app(Context c) {
        return MainActivity.with(c, new Intent(c, Work.get(c).job == Work.Job.JOIN ? OpenActivity.class : Work.get(c).job == Work.Job.MAKE ? MakeActivity.class : SplitActivity.class), 1);
    }

    private static NotificationManager manager(Context c) {
        NotificationManager m = c.getSystemService(NotificationManager.class);
        m.createNotificationChannel(new NotificationChannel(RUNNING, c.getString(R.string.note_running), NotificationManager.IMPORTANCE_LOW));
        m.createNotificationChannel(new NotificationChannel(DONE, c.getString(R.string.note_done), NotificationManager.IMPORTANCE_DEFAULT));
        return m;
    }
}

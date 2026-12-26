package app.zipsplitter;

import android.Manifest;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** One zip: what it becomes, the choices for it, and saving and sharing the smaller zips. */
public final class SplitActivity extends Screen {
    static final String PICK = "app.zipsplitter.PICK";
    private static final int ROWS = 100;

    private boolean picking;        // the file picker is open for a tap on the widget
    private boolean changing;       // the choices show again after saving
    private LinearLayout list;
    private List<Zip.Part> shown;   // the parts that the list shows
    private String drawn;           // what the screen shows of the running job, besides its progress

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.split, R.string.split_head);
        list = findViewById(R.id.list);
        taps(R.id.main, R.id.share_all, R.id.show, R.id.change, R.id.go_size, R.id.go_files, R.id.go_gmail, R.id.go_photos, R.id.go_place, R.id.go_big, R.id.go_order);
        if (old == null) take(getIntent()); else { picking = old.getBoolean("picking"); changing = old.getBoolean("changing"); }
    }

    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); b.putBoolean("picking", picking); b.putBoolean("changing", changing); }
    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); take(i); }

    /** What the widget, or an app that shares a zip, asks for. */
    private void take(Intent i) {
        if (i == null || i.getAction() == null || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(i.getAction())) uri = i.getData();
        if (Intent.ACTION_SEND.equals(i.getAction()) && i.getClipData() != null && i.getClipData().getItemCount() > 0) uri = i.getClipData().getItemAt(0).getUri();
        if (uri == null && !PICK.equals(i.getAction())) return;
        if (work.busy) { toast(R.string.still_busy); return; }
        if (uri == null) picking = pick(ZIP); else if ("content".equals(uri.getScheme())) open(uri);
    }

    private void open(Uri uri) {
        changing = false;
        shown = null;
        work.open(uri);
    }

    @Override protected void onStart() {
        shown = null;
        drawn = null;
        super.onStart();
        if (!picking && nothing()) { leave(); return; }
        replan();
    }

    private boolean nothing() { return work.zip == null && work.message == null && !(work.busy && work.job != Work.Job.JOIN); }

    /** The size may have been changed on another screen or on the widget. */
    private void replan() { if (work.zip != null && !work.busy && !Prefs.goal(this).equals(work.goal) && (changing || !work.allSaved())) work.plan(); }

    /** Back to the first screen, also when another app opened this one. */
    private void leave() {
        if (isTaskRoot()) startActivity(new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER));
        finish();
    }
    @Override public void onBackPressed() { leave(); }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        picking = false;
        if (what == ZIP && result == RESULT_OK && data != null && data.getData() != null && !work.busy) open(data.getData());
    }

    @Override public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.main) main();
        else if (id == R.id.share_all) Share.send(this, work.base, work.mail(), -1, work.cut());
        else if (id == R.id.p_share) share((Integer) v.getTag());
        else if (id == R.id.p_row) InsideActivity.part(this, (Integer) v.getTag());
        else if (id == R.id.show) showFolder(work.folder);
        else if (id == R.id.change) { changing = true; replan(); draw(); }
        else if (id == R.id.go_size) go(SizeActivity.class);
        else if (id == R.id.go_files) go(FilesActivity.class);
        else if (id == R.id.go_photos) choose(getText(R.string.opt_photos), new int[] {R.string.photos_keep, R.string.photos_make}, work.small ? 1 : 0, new Choice() {
            @Override public void take(int answer) { work.small(answer == 1); askToShow(); }
        });
        else if (id == R.id.go_place) choose(getText(R.string.opt_place), new int[] {R.string.place_keep, R.string.place_remove}, work.noPlace ? 1 : 0, new Choice() {
            @Override public void take(int answer) { Prefs.noPlace(SplitActivity.this, answer == 1); work.noPlace(answer == 1); askToShow(); }
        });
        else if (id == R.id.go_gmail) choose(getText(R.string.refused_head), new int[] {R.string.refused_apart, R.string.refused_out, R.string.refused_in}, Prefs.refused(this), new Choice() {
            @Override public void take(int answer) { if (answer != Prefs.refused(SplitActivity.this)) { Prefs.refused(SplitActivity.this, answer); work.plan(); } }
        });
        else if (id == R.id.go_big) choose(getText(R.string.big_head), new int[] {R.string.big_cut, R.string.big_whole}, Prefs.whole(this) ? 1 : 0, new Choice() {
            @Override public void take(int answer) { if (answer == 1 != Prefs.whole(SplitActivity.this)) { Prefs.whole(SplitActivity.this, answer == 1); work.plan(); } }
        });
        else if (id == R.id.go_order) choose(getText(R.string.how_fill), fills(), fill(), new Choice() {
            @Override public void take(int answer) { if (answer != fill()) { Prefs.fill(SplitActivity.this, answer); work.plan(); } }
        });
    }

    /** The ways to fill the zips that make sense for this zip. */
    private int[] fills() {
        if (work.folders < 2) return new int[] {R.string.mode_order, R.string.mode_few};
        if (Prefs.into(this) > 0) return new int[] {R.string.mode_order, R.string.mode_few, R.string.mode_together};
        return new int[] {R.string.mode_order, R.string.mode_few, R.string.mode_together, R.string.mode_each};
    }
    private int fill() {
        int how = Prefs.fill(this);
        return how >= Plan.TOGETHER && work.folders < 2 ? Plan.ORDER : how == Plan.EACH && Prefs.into(this) > 0 ? Plan.TOGETHER : how;
    }

    /** Shares one zip. Those with what Gmail refuses aren't counted with the others. */
    private void share(int i) {
        List<Uri> mail = work.mail();
        int place = mail.indexOf(work.saved.get(i));
        if (place < 0) Share.send(this, work.base, Collections.singletonList(work.saved.get(i)), 0, false);
        else Share.send(this, work.base, mail, place, work.cut());
    }

    /** The one big button: it stops, saves, shares or starts again, whichever comes next. */
    private void main() {
        if (work.busy) { if (work.job != Work.Job.JOIN) work.stop(); }
        else if (work.zip == null) pick(ZIP);
        else if (work.allSaved()) Share.one(this, work.base, work.mail(), work.cut());
        else { work.save(); askToShow(); }
    }

    /** Asks once to show notifications. The job goes on meanwhile, and goes on in the background whatever the answer is. */
    private void askToShow() {
        if (Build.VERSION.SDK_INT < 33 || !work.busy || Prefs.asked(this) || Saver.mayShow(this)) return;
        Prefs.asked(this, true);
        requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 0);
    }

    // ---- What the screen shows

    @Override void draw() {
        boolean busy = work.busy, mine = busy && work.job != Work.Job.JOIN, ready = work.zip != null && !work.parts.isEmpty();
        int kept = work.saved.size() - Collections.frequency(work.saved, null);
        String now = mine ? work.job + work.busyText + kept + ready : null;
        ((ProgressBar) findViewById(R.id.busy_bar)).setProgress(work.share);
        if (mine && now.equals(drawn)) return; // only the progress moved
        if (work.planning && shown != null) return; // the last result stays until the next one is there, moments later
        drawn = now;
        awake(mine && !work.away);

        boolean done = ready && !busy && work.allSaved();
        text(R.id.bar_title, work.title == null ? getText(R.string.split_head) : work.title);
        String head, sub = null;
        if (mine) { head = work.busyText; sub = work.job == Work.Job.READ ? null : getString(work.away ? R.string.may_leave : R.string.keep_open); }
        else if (done) { head = Ui.many(this, R.plurals.zips_saved, work.parts.size()); sub = getString(R.string.saved_in, folder()); }
        else if (ready) { head = fits() ? getString(R.string.fits) : Ui.many(this, R.plurals.becomes, work.parts.size()); sub = about(); }
        else head = getString(work.planning || picking || nothing() ? R.string.planning : R.string.cant);
        text(R.id.head, head);
        show(R.id.sub, sub != null);
        if (sub != null) text(R.id.sub, sub);
        String said = work.zip == null || work.damage == null ? work.message : work.message == null ? work.damage : work.message + "\n\n" + work.damage;
        show(R.id.message, !mine && said != null);
        if (said != null) text(R.id.message, said);
        ((TextView) findViewById(R.id.message)).setTextColor(getColor(work.bad ? R.color.bad : R.color.on_field));
        show(R.id.busy_bar, mine);
        show(R.id.after, done);
        boolean mixed = work.mixed();
        show(R.id.share_all, work.parts.size() > 1);
        text(R.id.share_all, getText(mixed ? R.string.share_all_gmail : R.string.share_all));

        boolean options = work.zip != null && !busy && !work.planning && (!done || changing);
        show(R.id.options, options);
        if (options) options();
        show(R.id.change, done && !changing);
        show(R.id.main, !(work.planning && !ready) && !(busy && !mine) && !picking);
        findViewById(R.id.main).setEnabled(!(ready || work.zip == null) ? mine : true);
        Set<String> marked = Prefs.shared(this);
        int left = Collections.frequency(work.saved, null);
        text(R.id.main, mine ? getText(R.string.stop) : work.zip == null ? getText(R.string.choose_other) : done ? Share.label(this, work.mail(), marked)
                : Ui.many(this, kept == 0 ? R.plurals.save_all : R.plurals.save_rest, left));
        if (!mine && !ready && work.zip != null) show(R.id.main, false); // a size that can't be used: the choices are the way on

        show(R.id.result, ready);
        if (!ready) { shown = null; return; }
        text(R.id.where, getString(R.string.tap_inside) + " " + (!done ? getString(R.string.where, work.folder != null ? folder() : Files.HOME.substring(0, Files.HOME.length() - 1)) : work.parts.size() > 1 ? getString(R.string.one_by_one) : ""));
        if (shown != work.parts) {
            list.removeAllViews();
            for (int i = 0; i < Math.min(ROWS, work.parts.size()); i++) list.addView(row(work.parts.get(i), i));
            shown = work.parts;
        }
        for (int i = 0; i < list.getChildCount(); i++) {
            Uri u = work.saved.get(i);
            list.getChildAt(i).findViewById(R.id.p_share).setVisibility(u == null ? View.GONE : View.VISIBLE);
            list.getChildAt(i).findViewById(R.id.p_open).setVisibility(u == null ? View.VISIBLE : View.GONE);
            list.getChildAt(i).findViewById(R.id.p_shared).setVisibility(u == null || !marked.contains(Share.id(u)) ? View.GONE : View.VISIBLE);
        }
        show(R.id.more, work.parts.size() > ROWS);
        if (work.parts.size() > ROWS) text(R.id.more, Ui.many(this, R.plurals.more_zips, work.parts.size() - ROWS));
    }

    private int bigs() {
        Set<Integer> big = new HashSet<>();
        for (Zip.Part p : work.parts) if (p.kind != Zip.Kind.ZIP) big.add(p.list.get(0).i);
        return big.size();
    }

    private boolean fits() { return work.parts.size() == 1 && work.parts.get(0).kind == Zip.Kind.ZIP; }

    private int[] files() { // all, and the ones that go in
        int all = 0, in = 0;
        for (Zip.Entry e : work.zip.entries) if (!e.folder) { all++; if (!work.out.get(e.i)) in++; }
        return new int[] {all, in};
    }

    private String about() {
        long size = 0;
        for (Zip.Part p : work.parts) size += p.size;
        String what = getString(R.string.listed, Ui.many(this, R.plurals.files, files()[1] - (Prefs.refused(this) == Gmail.OUT ? work.refused.size() : 0)), Work.mb(size));
        return fits() && Prefs.into(this) == 0 ? getString(R.string.fits_text, what, work.plannedFor) : what;
    }

    private void options() {
        int app = Prefs.app(this), into = Prefs.into(this), big = into > 0 ? 0 : bigs();
        int[] files = files();
        String size = Prefs.size(this);
        row(R.id.go_size, getText(R.string.opt_size), into > 0 ? Ui.many(this, R.plurals.zips, into) : app < 0 ? getString(R.string.opt_size_mb, size) : getString(R.string.opt_size_app, Prefs.named(this, app)[0], size));
        show(R.id.go_files, files[0] > 1);
        row(R.id.go_files, getText(R.string.opt_files), files[0] == files[1] ? getText(R.string.opt_files_all) : getString(R.string.opt_files_some, Ui.count(files[1]), Ui.count(files[0])));
        int no = work.refused.size(), with = Prefs.refused(this);
        show(R.id.go_gmail, no > 0);
        if (no > 0) {
            String names = Gmail.names(work.refused, 3);
            row(R.id.go_gmail, Ui.many(this, R.plurals.refused, no), getString(with == Gmail.APART ? R.string.refused_apart_short : with == Gmail.OUT ? R.string.refused_out_short : R.string.refused_in_short,
                    no > 3 ? getString(R.string.and_more, names, Ui.count(no - 3)) : names));
        }
        show(R.id.go_photos, work.photos > 0);
        row(R.id.go_photos, Ui.many(this, R.plurals.photos, work.photos), !work.small ? getText(R.string.photos_as_is)
                : work.now > work.was * 0.97 ? getText(R.string.photos_same) : getString(R.string.photos_smaller, Work.mb(work.was), Work.mb(work.now)));
        show(R.id.go_place, work.jpegs > 0);
        row(R.id.go_place, getText(R.string.opt_place), !work.noPlace ? getText(R.string.place_kept) : work.places == 0 ? getText(R.string.place_none) : Ui.many(this, R.plurals.place_removed, work.places));
        show(R.id.go_big, big > 0);
        row(R.id.go_big, Ui.many(this, R.plurals.opt_big, big), getText(Prefs.whole(this) ? R.string.big_whole_short : R.string.big_cut_short));
        show(R.id.go_order, files[1] > 1);
        row(R.id.go_order, getText(R.string.how_fill), getText(new int[] {R.string.order_short, R.string.few_short, R.string.together_short, R.string.each_short}[fill()]));
    }

    private View row(Zip.Part p, int i) {
        View v = getLayoutInflater().inflate(R.layout.row_part, list, false);
        String size = Work.mb(p.size), info;
        if (p.kind == Zip.Kind.PIECE) info = getString(R.string.part_piece, size, Ui.count(p.i + 1), Ui.count(p.n), p.name);
        else if (p.kind == Zip.Kind.WHOLE) info = getString(R.string.part_whole, size, Zip.plainName(p.list.get(0).text));
        else info = getString(R.string.listed, size, Ui.many(this, R.plurals.files, p.files()));
        if (p.apart && work.mixed()) info += "\n" + getString(R.string.part_apart);
        ((TextView) v.findViewById(R.id.p_name)).setText(work.partName(i));
        ((TextView) v.findViewById(R.id.p_info)).setText(info);
        ((ProgressBar) v.findViewById(R.id.p_bar)).setProgress((int) Math.min(1000, p.size * 1000 / Math.max(1, Prefs.into(this) > 0 ? largest() : Prefs.limit(work.plannedFor))));
        Button b = v.findViewById(R.id.p_share);
        b.setContentDescription(getString(R.string.share_what, work.partName(i)));
        b.setTag(i);
        b.setOnClickListener(this);
        v.setId(R.id.p_row);
        v.setTag(i);
        v.setOnClickListener(this);
        return v;
    }

    private long largest() {
        long most = 0;
        for (Zip.Part p : work.parts) most = Math.max(most, p.size);
        return most;
    }

    private String folder() { return work.folder.substring(0, work.folder.length() - 1); }
}

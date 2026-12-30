package app.zipsplitter;

import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Takes files out of one zip or several: what is in them, a tick for each, and into one folder in Downloads. */
public final class OpenActivity extends Screen implements AdapterView.OnItemClickListener {
    private ListView list;
    private View head, foot;
    private Merge shown;
    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return shown == null ? 0 : shown.items.size(); }
        @Override public Object getItem(int i) { return shown.items.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View old, ViewGroup p) { return row(i, old, p); }
    };

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.open, R.string.open_head);
        list = findViewById(R.id.list);
        head = getLayoutInflater().inflate(R.layout.files_head, list, false);
        foot = getLayoutInflater().inflate(R.layout.pick_foot, list, false);
        list.addHeaderView(head, null, false);
        list.addFooterView(foot, null, false);
        list.setAdapter(adapter);
        list.setOnItemClickListener(this);
        for (int id : new int[] {R.id.tick_all, R.id.tick_none}) head.findViewById(id).setOnClickListener(this);
        foot.findViewById(R.id.other).setOnClickListener(this);
        taps(R.id.main, R.id.show, R.id.old);
        if (old == null) take(getIntent());
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); setIntent(i); take(i); }

    /** Another app shares some zips with this screen, or AskActivity passes one on. */
    private void take(Intent i) {
        if (i != null && AskActivity.PICK.equals(i.getAction()) && (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) { // from the app's icon
            if (work.busy) toast(R.string.still_busy); else pick(ZIPS);
            return;
        }
        if (i == null || !Intent.ACTION_SEND_MULTIPLE.equals(i.getAction()) && !Intent.ACTION_VIEW.equals(i.getAction()) || (i.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return;
        if (work.busy) toast(R.string.still_busy); else open(i);
    }

    private void open(Intent i) {
        List<Uri> all = new ArrayList<>();
        ClipData c = i.getClipData();
        if (c != null) for (int k = 0; k < c.getItemCount(); k++) all.add(c.getItemAt(k).getUri());
        else if (i.getData() != null) all.add(i.getData());
        for (int k = all.size() - 1; k >= 0; k--) if (all.get(k) == null || !"content".equals(all.get(k).getScheme())) all.remove(k);
        work.join(all);
    }

    @Override void draw() {
        boolean mine = work.busy && work.job == Work.Job.JOIN, picking = !mine && work.found != null;
        awake(mine && !work.away);
        show(R.id.scroll, !picking);
        show(R.id.list, picking);
        Button main = findViewById(R.id.main);
        if (picking) {
            shown = work.found;
            drawList(main);
            return;
        }
        shown = null;
        adapter.notifyDataSetChanged();
        if (mine && work.away) askToShow(); // here, where the screen stays, and not on the one that asked for the password
        text(R.id.head, mine ? getString(R.string.listed, work.busyText, work.busyName == null ? "" : work.busyName) + ". " + getString(work.away ? R.string.may_leave : R.string.keep_open) : getText(R.string.open_text));
        if (mine && !work.away) text(R.id.head, work.busyText);
        show(R.id.busy_bar, mine);
        ((ProgressBar) findViewById(R.id.busy_bar)).setProgress(work.share);
        show(R.id.message, !mine && work.joined != null);
        if (work.joined != null) text(R.id.message, work.joined);
        ((TextView) findViewById(R.id.message)).setTextColor(getColor(work.joinedBad ? R.color.bad : R.color.ink));
        show(R.id.show, !mine && work.joinedFolder != null);
        show(R.id.old, !mine && !work.joinedOld.isEmpty());
        if (!work.joinedOld.isEmpty()) text(R.id.old, getString(R.string.old_delete, Work.mb(work.joinedOldSize)));
        text(R.id.main, getText(mine ? R.string.stop : R.string.open_pick));
        can(R.id.main, mine || !work.busy);
    }

    private void drawList(Button main) {
        long size = 0;
        for (Merge.Item it : shown.items) size += it.entry.usize;
        String sub = getString(R.string.pick_text, getString(R.string.listed, Ui.many(this, R.plurals.files, shown.items.size()), Work.mb(size)));
        int locked = work.need();
        if (locked > 0) sub += "\n" + Ui.many(this, R.plurals.pick_need, locked);
        else if (work.bySaved) sub = getString(R.string.pick_saved) + "\n" + sub;
        if (work.joined != null && work.joinedBad) sub += "\n\n" + work.joined; // why the last try stopped
        ((TextView) head.findViewById(R.id.sub)).setText(sub);
        ((TextView) foot.findViewById(R.id.to)).setText(getString(R.string.saves_to, Place.words(this, Place.home(this) + "Opened/")));
        foot.findViewById(R.id.other).setEnabled(!work.busy);
        adapter.notifyDataSetChanged();
        int chosen = work.ready() + locked;
        main.setText(chosen == 0 ? getString(R.string.tick_one) : Ui.many(this, R.plurals.unzip_files, chosen));
        can(R.id.main, chosen > 0 && !work.busy);
    }

    private View row(int i, View v, ViewGroup p) {
        if (v == null) {
            v = getLayoutInflater().inflate(R.layout.row_file, p, false);
            v.findViewById(R.id.f_open).setVisibility(View.GONE);
            CheckBox box = v.findViewById(R.id.f_box);
            box.setClickable(false); // the whole row is the tick
            box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }
        final Merge.Item it = shown.items.get(i);
        View see = v.findViewById(R.id.f_see);
        see.setVisibility(SeeActivity.can(it.entry, work.keys[i]) ? View.VISIBLE : View.INVISIBLE);
        see.setContentDescription(getString(R.string.open_what, it.name));
        see.setTag(i);
        see.setOnClickListener(this);
        String info = Work.mb(it.entry.usize);
        if (!it.folder.isEmpty()) info = getString(R.string.listed, it.folder.substring(0, it.folder.length() - 1), info);
        if (it.entry.locked) info = getString(R.string.listed, info, getString(work.keys[i] == null ? R.string.needs_password : R.string.unlocked));
        boolean on = !work.off.get(i);
        ((TextView) v.findViewById(R.id.f_name)).setText(it.name);
        ((TextView) v.findViewById(R.id.f_info)).setText(info);
        CheckBox box = v.findViewById(R.id.f_box);
        box.setChecked(on);
        box.jumpDrawablesToCurrentState();
        v.setContentDescription(getString(on ? R.string.ticked : R.string.unticked, it.name + ", " + info));
        return v;
    }

    @Override public void onItemClick(AdapterView<?> l, View v, int place, long id) {
        if (work.busy || work.found == null || id < 0) return;
        work.off.flip((int) id);
        draw();
    }

    @Override public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.f_see) {
            int i = (Integer) v.getTag();
            if (shown == null || work.found != shown || i >= shown.items.size()) return;
            Merge.Item it = shown.items.get(i);
            SeeActivity.open(this, it.from, null, it.entry, work.keys[i], it.name);
        }
        else if (id == R.id.old) askOld(false);
        else if (id == R.id.show) showFolder(work.joinedFolder);
        else if (id == R.id.tick_all || id == R.id.tick_none) {
            if (work.found == null) return;
            work.off.clear();
            if (id == R.id.tick_none) work.off.set(0, work.found.items.size());
            draw();
        }
        else if (id == R.id.other) pick(ZIPS);
        else if (work.busy) { if (work.job == Work.Job.JOIN) work.stop(); }
        else if (work.found == null) pick(ZIPS);
        else if (work.need() > 0) go(PasswordActivity.class);
        else work.unzip();
    }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        if (what == ZIPS && result == RESULT_OK && data != null && !work.busy) open(data);
    }

    /** Back to the first screen, also when another app opened this one. */
    @Override public void onBackPressed() {
        if (work.found != null && !work.busy) { work.drop(); work.joined = null; draw(); return; }
        if (isTaskRoot()) startActivity(new Intent(this, MainActivity.class).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER));
        finish();
    }
}

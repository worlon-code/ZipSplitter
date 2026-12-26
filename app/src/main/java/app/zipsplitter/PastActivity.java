package app.zipsplitter;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.DateUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/** The zips that are still in Downloads from earlier splits, to share again or to delete. */
public final class PastActivity extends Activity implements View.OnClickListener, AdapterView.OnItemClickListener {
    private List<Files.Split> all;  // null until they are read
    private Files.Split open;       // the one whose zips show, or null for the list of splits
    private String openKey;
    private Set<String> marked;
    private boolean deleting;
    private ListView list;
    private View head, foot;
    private AlertDialog question;
    private final Runnable watcher = new Runnable() { @Override public void run() { draw(); } };
    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return open != null ? open.uris.size() : all == null ? 0 : all.size(); }
        @Override public Object getItem(int i) { return i; }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return open == null ? 0 : 1; }
        @Override public View getView(int i, View old, ViewGroup p) { return open == null ? splitRow(all.get(i), old, p) : zipRow(i, old, p); }
    };

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        setContentView(R.layout.list_screen);
        findViewById(R.id.done).setVisibility(View.GONE);
        list = findViewById(R.id.list);
        head = getLayoutInflater().inflate(R.layout.past_head, list, false);
        list.addHeaderView(head, null, false);
        foot = getLayoutInflater().inflate(R.layout.past_foot, list, false);
        list.addFooterView(foot, null, false);
        list.setAdapter(adapter);
        list.setOnItemClickListener(this);
        for (int id : new int[] {R.id.share_next, R.id.share_all, R.id.delete}) head.findViewById(id).setOnClickListener(this);
        Ui.pad(findViewById(R.id.screen), head.findViewById(R.id.field));
        if (old != null) openKey = old.getString("open");
    }

    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); b.putString("open", openKey); }
    @Override protected void onStart() { super.onStart(); Share.watcher = watcher; draw(); read(); }
    @Override protected void onStop() { super.onStop(); if (Share.watcher == watcher) Share.watcher = null; }
    @Override protected void onDestroy() { super.onDestroy(); if (question != null) question.dismiss(); }

    private void read() {
        new Thread() {
            @Override public void run() {
                final List<Files.Split> now = Files.past(getApplicationContext());
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        all = now;
                        open = null;
                        for (Files.Split s : now) if (s.key.equals(openKey)) open = s;
                        if (open == null) openKey = null;
                        draw();
                    }
                });
            }
        }.start();
    }

    private void go(Files.Split s) {
        open = s;
        openKey = s == null ? null : s.key;
        draw();
        list.setSelection(0);
    }

    private void text(int id, String s) { TextView v = head.findViewById(id); v.setText(s); v.setVisibility(s == null ? View.GONE : View.VISIBLE); }

    private String info(Files.Split s) {
        return Ui.many(s.uris.size(), "zip") + ", " + Work.mb(s.size) + ", " + DateUtils.formatDateTime(this, s.at, DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_SHOW_YEAR | DateUtils.FORMAT_ABBREV_MONTH);
    }

    private int shared(Files.Split s) {
        int n = 0;
        for (Uri u : s.uris) if (marked.contains(Share.id(u))) n++;
        return n;
    }

    private void draw() {
        marked = Prefs.shared(this);
        long size = 0;
        if (all != null) for (Files.Split s : all) size += s.size;
        text(R.id.title, open != null ? open.title : getString(R.string.past_head));
        text(R.id.sub, open != null ? info(open) : all == null ? "Looking for your zips" : all.isEmpty() ? "Zips that you save will show here." : "They take up " + Work.mb(size) + ".");
        text(R.id.past_note, open != null && open.uris.size() > 1 ? getString(R.string.one_by_one) : null);
        foot.findViewById(R.id.past_old).setVisibility(open == null && all != null ? View.VISIBLE : View.GONE);
        head.findViewById(R.id.past_do).setVisibility(open == null ? View.GONE : View.VISIBLE);
        if (open != null) {
            text(R.id.share_next, Share.label(open.uris, marked));
            head.findViewById(R.id.share_all).setVisibility(open.uris.size() > 1 ? View.VISIBLE : View.GONE);
            text(R.id.delete, deleting ? "Deleting" : "Delete");
            for (int id : new int[] {R.id.share_next, R.id.share_all, R.id.delete}) head.findViewById(id).setEnabled(!deleting);
        }
        adapter.notifyDataSetChanged();
    }

    private View splitRow(Files.Split s, View v, ViewGroup p) {
        if (v == null) {
            v = getLayoutInflater().inflate(R.layout.row_file, p, false);
            v.setPaddingRelative(getResources().getDimensionPixelSize(R.dimen.past_in), v.getPaddingTop(), 0, v.getPaddingBottom());
        }
        int n = shared(s);
        String info = info(s) + (n == 0 ? "" : n == s.uris.size() ? ". Shared" : ". " + n + " shared");
        ((TextView) v.findViewById(R.id.f_name)).setText(s.title);
        ((TextView) v.findViewById(R.id.f_info)).setText(info);
        v.findViewById(R.id.f_box).setVisibility(View.GONE);
        v.findViewById(R.id.f_open).setVisibility(View.VISIBLE);
        v.setContentDescription("Open " + s.title + ", " + info);
        return v;
    }

    private View zipRow(int i, View v, ViewGroup p) {
        if (v == null) { // the same row as in the list of a new split
            v = getLayoutInflater().inflate(R.layout.row_part, p, false);
            int side = getResources().getDimensionPixelSize(R.dimen.side);
            v.setPadding(side, v.getPaddingTop(), side, v.getPaddingBottom());
            v.findViewById(R.id.p_bar).setVisibility(View.GONE);
        }
        ((TextView) v.findViewById(R.id.p_name)).setText(open.names.get(i));
        ((TextView) v.findViewById(R.id.p_info)).setText(Work.mb(open.sizes.get(i)));
        v.findViewById(R.id.p_shared).setVisibility(marked.contains(Share.id(open.uris.get(i))) ? View.VISIBLE : View.GONE);
        Button b = v.findViewById(R.id.p_share);
        b.setVisibility(View.VISIBLE);
        b.setEnabled(!deleting);
        b.setContentDescription("Share " + open.names.get(i));
        b.setTag(i);
        b.setOnClickListener(this);
        return v;
    }

    @Override public void onItemClick(AdapterView<?> l, View v, int place, long id) { if (open == null && id >= 0 && all != null && id < all.size()) go(all.get((int) id)); }

    @Override public void onClick(View v) {
        if (open == null || deleting) return;
        int id = v.getId();
        if (id == R.id.p_share) Share.send(this, Collections.singletonList(open.uris.get((Integer) v.getTag())));
        else if (id == R.id.share_next) Share.one(this, open.uris);
        else if (id == R.id.share_all) Share.send(this, open.uris);
        else if (id == R.id.delete) ask(open);
    }

    private void ask(final Files.Split s) {
        Work w = Work.get(this);
        if (w.busy && s.path.equals(w.folder)) { Toast.makeText(this, "These zips are still being saved", Toast.LENGTH_LONG).show(); return; }
        int n = s.uris.size();
        question = new AlertDialog.Builder(this).setTitle(n == 1 ? "Delete this zip?" : "Delete these " + n + " zips?")
                .setMessage("This frees " + Work.mb(s.size) + " and can’t be undone. The zip you split isn’t touched.")
                .setNegativeButton(n == 1 ? "Keep it" : "Keep them", null)
                .setPositiveButton("Delete", new DialogInterface.OnClickListener() { @Override public void onClick(DialogInterface d, int which) { delete(s); } }).show();
    }

    private void delete(final Files.Split s) {
        deleting = true;
        draw();
        new Thread() {
            @Override public void run() {
                final List<Uri> gone = Files.delete(getApplicationContext(), s);
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        deleting = false;
                        Share.forget(PastActivity.this, gone);
                        Work.get(PastActivity.this).gone(gone);
                        boolean ok = gone.size() == s.uris.size();
                        Toast.makeText(getApplicationContext(), ok ? "Deleted. " + Work.mb(s.size) + " is free again." : Ui.many(s.uris.size() - gone.size(), "zip") + " couldn’t be deleted. Try your Files app.", Toast.LENGTH_LONG).show();
                        if (ok) openKey = null;
                        read();
                    }
                });
            }
        }.start();
    }

    @Override public void onBackPressed() { if (open != null && !deleting) go(null); else super.onBackPressed(); }
}

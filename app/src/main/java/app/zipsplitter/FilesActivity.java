package app.zipsplitter;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

/** What is inside the zip, folder by folder, with a tick for each file that goes into the smaller zips. */
public final class FilesActivity extends Activity implements View.OnClickListener, AdapterView.OnItemClickListener {
    private Work work;
    private Tree tree;
    private Tree.Node at;
    private List<Tree.Node> rows;
    private ListView list;
    private View head;
    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return rows == null ? 0 : rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View old, ViewGroup p) { return row(rows.get(i), old, p); }
    };

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        work = Work.get(this);
        if (work.zip == null || work.busy) { finish(); return; } // the phone cleared the app away meanwhile
        setContentView(R.layout.list_screen);
        if (old == null || work.tree == null) { work.tree = new Tree(work.zip.entries, work.out); work.at = work.tree.start; }
        tree = work.tree;
        list = findViewById(R.id.list);
        head = getLayoutInflater().inflate(R.layout.files_head, list, false);
        list.addHeaderView(head, null, false);
        list.setAdapter(adapter);
        list.setOnItemClickListener(this);
        for (int id : new int[] {R.id.tick_all, R.id.tick_none}) head.findViewById(id).setOnClickListener(this);
        findViewById(R.id.done).setOnClickListener(this);
        Ui.pad(findViewById(R.id.screen), head.findViewById(R.id.field));
        go(work.at);
    }

    private void go(Tree.Node n) {
        at = work.at = n;
        rows = n.rows();
        adapter.notifyDataSetChanged();
        list.setSelection(0);
        draw();
    }

    private void draw() {
        ((TextView) head.findViewById(R.id.title)).setText(at == tree.start ? getString(R.string.files_head) : at.name);
        ((TextView) head.findViewById(R.id.sub)).setText(at == tree.start ? work.title + ": " + info(at) : info(at));
        Button done = findViewById(R.id.done);
        int on = tree.root.on, all = tree.root.files;
        done.setEnabled(!tree.none());
        done.setAlpha(tree.none() ? 0.45f : 1);
        done.setText(tree.none() ? "Tick a file" : on == all ? "Use all " + Ui.many(all, "file") : "Use " + String.format("%,d", on) + " of " + Ui.many(all, "file"));
        adapter.notifyDataSetChanged();
    }

    /** How much of a folder is ticked. The sizes are as they are in the zip. */
    private static String info(Tree.Node n) {
        if (n.file != null) return Work.mb(n.file.csize);
        if (n.files == 0) return "Empty folder";
        return n.on == n.files ? Ui.many(n.files, "file") + ", " + Work.mb(n.size) : String.format("%,d", n.on) + " of " + Ui.many(n.files, "file") + ", " + Work.mb(n.onSize);
    }

    private View row(Tree.Node n, View v, ViewGroup p) {
        if (v == null) v = getLayoutInflater().inflate(R.layout.row_file, p, false);
        boolean folder = n.file == null, opens = folder && n.files + n.folders.size() > 0;
        String info = info(n);
        ((TextView) v.findViewById(R.id.f_name)).setText(n.name);
        ((TextView) v.findViewById(R.id.f_info)).setText(info);
        v.findViewById(R.id.f_open).setVisibility(opens ? View.VISIBLE : View.GONE);
        CheckBox box = v.findViewById(R.id.f_box);
        box.setChecked(folder ? n.all() : n.ticked);
        box.jumpDrawablesToCurrentState(); // a row that is used again starts with the right tick
        box.setTag(n);
        box.setContentDescription(opens ? "All of " + n.name : null);
        box.setOnClickListener(opens ? this : null); // elsewhere the whole row is the tick
        box.setClickable(opens);
        box.setImportantForAccessibility(opens ? View.IMPORTANT_FOR_ACCESSIBILITY_YES : View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        v.setContentDescription(opens ? "Open " + n.name + ", " + info : n.name + ", " + info + (box.isChecked() ? ", ticked" : ", not ticked"));
        return v;
    }

    @Override public void onItemClick(AdapterView<?> l, View v, int place, long id) {
        Tree.Node n = (Tree.Node) l.getItemAtPosition(place);
        if (n == null) return;
        if (n.file == null && n.files + n.folders.size() > 0) { go(n); return; }
        tree.tick(n, !n.ticked);
        draw();
    }

    @Override public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.done) { finish(); return; }
        if (id == R.id.tick_all || id == R.id.tick_none) tree.tick(at, id == R.id.tick_all);
        else if (id == R.id.f_box) { Tree.Node n = (Tree.Node) v.getTag(); tree.tick(n, !n.all()); }
        draw();
    }

    @Override public void onBackPressed() {
        if (tree != null && at != tree.start) go(at.up); else finish();
    }

    /** Leaving by either way keeps the ticks. */
    @Override public void finish() {
        if (tree != null && work.tree == tree) {
            if (tree.none()) Toast.makeText(this, "Nothing was ticked, so your files stay as they were", Toast.LENGTH_LONG).show(); else work.leaveOut(tree.out());
            work.tree = null;
        }
        super.finish();
    }
}

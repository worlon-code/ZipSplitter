package app.zipsplitter;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The files in one of the smaller zips, with a search. */
public final class InsideActivity extends Screen {
    private List<Zip.Entry> all;                          // null until they are read
    private final List<Zip.Entry> shown = new ArrayList<>();
    private String problem, piece;                        // why there are none, or which piece of which file it is
    private EditText find;
    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public boolean isEnabled(int i) { return SeeActivity.can(shown.get(i), null); }
        @Override public View getView(int i, View old, ViewGroup p) { return row(shown.get(i), old, p); }
    };

    /** For a zip of the split that is on the screen, saved or not. */
    static void part(Activity a, int i) { a.startActivity(new Intent(a, InsideActivity.class).putExtra("part", i)); }
    /** For a zip from an earlier split. */
    static void zip(Activity a, String name, Uri uri) { a.startActivity(new Intent(a, InsideActivity.class).putExtra("name", name).setData(uri)); }

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.inside, 0);
        find = findViewById(R.id.find);
        find.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable e) { draw(); }
        });
        ListView list = findViewById(R.id.list);
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> l, View v, int i, long id) {
                Zip.Entry e = shown.get(i);
                SeeActivity.open(InsideActivity.this, getIntent().getData() == null ? work.source() : null, getIntent().getData(), e, null, Zip.plainName(e.text));
            }
        });
        int i = getIntent().getIntExtra("part", -1);
        if (i < 0) { text(R.id.bar_title, String.valueOf(getIntent().getStringExtra("name"))); read(getIntent().getData()); return; }
        if (i >= work.parts.size()) { finish(); return; } // the phone cleared the app away meanwhile
        text(R.id.bar_title, work.partName(i));
        Zip.Part p = work.parts.get(i);
        if (p.kind == Zip.Kind.PIECE) piece(p.i + 1, p.n, p.name); else files(p.list);
    }

    private void files(List<Zip.Entry> in) {
        all = new ArrayList<>();
        for (Zip.Entry e : in) if (!e.folder) all.add(e);
    }

    private void piece(long i, long n, String name) { piece = getString(R.string.inside_piece, Ui.count(i), Ui.count(n), name); }

    private void read(final Uri uri) {
        new Thread() {
            @Override public void run() {
                Zip.Archive z = null;
                String why = null;
                try (Files.Picked f = Files.open(getApplicationContext(), uri, null)) {
                    z = Zip.read(f, null);
                } catch (Zip.Problem p) {
                    why = Ui.why(InsideActivity.this, p);
                } catch (IOException | RuntimeException e) {
                    why = getString(R.string.why_cant_open);
                } catch (OutOfMemoryError e) {
                    why = getString(R.string.no_memory);
                }
                final Zip.Archive got = z;
                final String said = why;
                runOnUiThread(new Runnable() {
                    @Override public void run() {
                        problem = said;
                        long[] cut = got == null ? null : Zip.piece(got);
                        if (cut != null) piece(cut[0], cut[1], Zip.plainName(got.entries.get(0).text).replaceAll("\\.\\d+$", "").replaceAll("\\.zip$", ""));
                        else if (got != null) files(got.entries);
                        draw();
                    }
                });
            }
        }.start();
    }

    @Override void draw() {
        String key = find.getText().toString().trim().toLowerCase(Locale.getDefault());
        shown.clear();
        long size = 0;
        if (all != null) for (Zip.Entry e : all) if (key.isEmpty() || e.text.toLowerCase(Locale.getDefault()).contains(key)) { shown.add(e); size += e.csize; }
        show(R.id.find, all != null && all.size() > 1);
        text(R.id.sub, piece != null ? piece : problem != null ? problem : all == null ? getText(R.string.reading)
                : key.isEmpty() ? getString(R.string.listed, Ui.many(this, R.plurals.files, all.size()), Work.mb(size))
                : getResources().getQuantityString(R.plurals.some_files, all.size(), Ui.count(shown.size()), Ui.count(all.size())));
        adapter.notifyDataSetChanged();
    }

    @Override public void onClick(View v) {} // the rows have a listener of their own

    private View row(Zip.Entry e, View v, ViewGroup p) {
        if (v == null) {
            v = getLayoutInflater().inflate(R.layout.row_file, p, false);
            v.setPaddingRelative(getResources().getDimensionPixelSize(R.dimen.past_in), v.getPaddingTop(), 0, v.getPaddingBottom());
            v.findViewById(R.id.f_box).setVisibility(View.GONE);
        }
        v.findViewById(R.id.f_open).setVisibility(SeeActivity.can(e, null) ? View.VISIBLE : View.GONE);
        String name = Zip.plainName(e.text), folder = e.text.substring(0, Math.max(0, e.text.length() - name.length())).replaceAll("[/\\\\]+$", "");
        ((TextView) v.findViewById(R.id.f_name)).setText(name);
        ((TextView) v.findViewById(R.id.f_info)).setText(folder.isEmpty() ? Work.mb(e.csize) : getString(R.string.listed, folder, Work.mb(e.csize)));
        return v;
    }
}

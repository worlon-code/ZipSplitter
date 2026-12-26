package app.zipsplitter;

import android.app.Activity;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;

/** The form for a size with a name of the person's own. */
public final class OwnActivity extends Screen {
    private int which; // its place among the own sizes, or -1 for a new one
    private EditText name, mb;

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        which = getIntent().getIntExtra("which", -1);
        if (which >= Prefs.own(this).size()) { finish(); return; }
        put(R.layout.own, R.string.own_head);
        name = findViewById(R.id.own_name);
        mb = findViewById(R.id.own_mb);
        if (old == null) {
            String now = getIntent().getStringExtra("mb");
            String[] o = which >= 0 ? Prefs.own(this).get(which) : new String[] {"", now != null && Prefs.limit(now) > 0 ? now : ""};
            name.setText(o[0]);
            mb.setText(o[1]);
        }
        show(R.id.own_remove, which >= 0);
        mb.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int id, KeyEvent e) {
                if (e == null || e.getAction() == KeyEvent.ACTION_DOWN) keep();
                return true;
            }
        });
        taps(R.id.own_save, R.id.own_remove);
    }

    @Override void draw() {
        can(R.id.own_save, !work.busy);
        can(R.id.own_remove, !work.busy);
    }

    @Override public void onClick(View v) {
        if (v.getId() == R.id.own_save) { keep(); return; }
        Prefs.drop(this, which);
        SizeWidget.refresh(this);
        finish();
    }

    private void keep() {
        String n = name.getText().toString().trim().replaceAll("\\s+", " "), s = mb.getText().toString().trim();
        if (work.busy) return;
        if (n.isEmpty()) { name.setError(getString(R.string.own_no_name)); name.requestFocus(); return; }
        if (Prefs.limit(s) == 0) { mb.setError(getString(R.string.size_bad)); mb.requestFocus(); return; }
        Prefs.own(this, which, n, s);
        setResult(Activity.RESULT_OK);
        finish();
    }
}

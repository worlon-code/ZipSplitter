package app.zipsplitter;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.RadioButton;
import android.widget.TextView;

/** Every way to set the size: typed, a common one, one for an app, or the person's own. A tap on one chooses it and goes back. */
public final class SizeActivity extends Screen {
    private EditText size;

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.size, R.string.size_head);
        size = findViewById(R.id.size);
        if (old == null) size.setText(Prefs.size(this));
        size.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int id, KeyEvent e) {
                if (e == null || e.getAction() == KeyEvent.ACTION_DOWN) use();
                return true;
            }
        });
        taps(R.id.use, R.id.own_add, R.id.go_into);
    }

    @Override void draw() {
        boolean free = !work.busy;
        int chosen = Prefs.app(this), into = Prefs.into(this);
        Keys.draw(this, chosen < 0 && into == 0 ? Prefs.size(this) : null, free, this);
        LinearLayout apps = findViewById(R.id.apps);
        apps.removeAllViews();
        for (int i = 0; i < Prefs.names(this); i++) {
            String[] o = Prefs.named(this, i);
            String mb = Prefs.inWords(o[1]), all = o[0] + ", " + mb;
            View v = getLayoutInflater().inflate(R.layout.row_size, apps, false);
            ((RadioButton) v.findViewById(R.id.s_on)).setChecked(i == chosen);
            ((TextView) v.findViewById(R.id.s_name)).setText(o[0]);
            ((TextView) v.findViewById(R.id.s_size)).setText(mb);
            v.setContentDescription(i == chosen ? getString(R.string.chosen, all) : all);
            v.setId(R.id.s_row);
            v.setTag(i);
            v.setEnabled(free);
            v.setOnClickListener(this);
            View change = v.findViewById(R.id.s_change);
            change.setVisibility(i < Prefs.APPS.length ? View.GONE : View.VISIBLE);
            change.setContentDescription(getString(R.string.own_change, o[0]));
            change.setTag(i);
            change.setEnabled(free);
            change.setOnClickListener(this);
            apps.addView(v);
        }
        show(R.id.own_add, Prefs.own(this).size() < Prefs.MOST);
        can(R.id.own_add, free);
        row(R.id.go_into, getText(R.string.into_head), into > 0 ? getString(R.string.chosen, Ui.many(this, R.plurals.zips, into)) : getText(R.string.into_text));
        can(R.id.go_into, free);
        can(R.id.use, free);
    }

    @Override public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.use) use();
        else if (id == R.id.key) { Prefs.size(this, String.valueOf(v.getTag())); done(); }
        else if (id == R.id.s_row) { Prefs.app(this, (Integer) v.getTag()); done(); }
        else if (id == R.id.own_add) startActivityForResult(new Intent(this, OwnActivity.class).putExtra("mb", size.getText().toString()), 1);
        else if (id == R.id.go_into) into();
        else if (id == R.id.s_change) startActivityForResult(new Intent(this, OwnActivity.class).putExtra("which", (Integer) v.getTag() - Prefs.APPS.length), 1);
    }

    private void use() {
        String s = size.getText().toString().trim();
        if (work.busy) return;
        if (Prefs.limit(s) == 0) { size.setError(getString(R.string.size_bad)); size.requestFocus(); return; }
        if (!s.equals(Prefs.size(this)) || Prefs.into(this) > 0) Prefs.size(this, s); // the same number keeps the name that was chosen for it
        done();
    }

    private void into() {
        View v = getLayoutInflater().inflate(R.layout.into, (ViewGroup) null);
        final NumberPicker n = v.findViewById(R.id.into);
        n.setMinValue(2);
        n.setMaxValue(Plan.MOST);
        n.setWrapSelectorWheel(false);
        n.setValue(Prefs.into(this) > 0 ? Prefs.into(this) : 5);
        ask(new AlertDialog.Builder(this).setTitle(R.string.into_head).setView(v).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.into_use, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        n.clearFocus(); // takes a number that was typed
                        Prefs.into(SizeActivity.this, n.getValue());
                        done();
                    }
                }));
    }

    private void done() {
        SizeWidget.refresh(this);
        finish();
    }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        if (result == Activity.RESULT_OK) done(); // a new size of one's own is chosen at once
    }
}

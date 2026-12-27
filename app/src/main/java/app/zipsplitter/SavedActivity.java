package app.zipsplitter;

import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;

import java.util.List;

/** The zip passwords that the person asked to keep. */
public final class SavedActivity extends Screen {
    private static final int PROVE = 5;
    private int asked = -1, open = -1; // the one that waits for the screen lock, and the one that shows

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.saved, R.string.saved_head);
        taps(R.id.auto, R.id.main, R.id.all);
        if (old != null) asked = old.getInt("asked", -1);
    }

    @Override protected void onSaveInstanceState(Bundle b) { super.onSaveInstanceState(b); b.putInt("asked", asked); }

    /** Nothing stays readable for the next person who picks up the phone. */
    @Override protected void onStop() { super.onStop(); open = -1; }

    private KeyguardManager lock() { return getSystemService(KeyguardManager.class); }

    @Override void draw() {
        List<Vault.Saved> all = Vault.all(this);
        ((Switch) findViewById(R.id.auto)).setChecked(Vault.auto(this));
        text(R.id.note, getString(R.string.vault_note) + " " + getString(lock().isDeviceSecure() ? R.string.vault_lock : R.string.vault_no_lock));
        show(R.id.nothing, all.isEmpty());
        show(R.id.all, !all.isEmpty());
        LinearLayout list = findViewById(R.id.list);
        list.removeAllViews();
        for (int i = 0; i < all.size(); i++) {
            Vault.Saved s = all.get(i);
            View v = getLayoutInflater().inflate(R.layout.row_saved, list, false);
            ((TextView) v.findViewById(R.id.f_name)).setText(s.name);
            ((TextView) v.findViewById(R.id.f_info)).setText(open == i ? s.password : "••••••••");
            TextView reveal = v.findViewById(R.id.reveal);
            reveal.setText(open == i ? R.string.hide : R.string.show);
            reveal.setContentDescription(open == i ? null : getString(R.string.show_what, s.name));
            View remove = v.findViewById(R.id.remove);
            remove.setContentDescription(getString(R.string.delete_what, s.name));
            for (View b : new View[] {reveal, remove}) { b.setTag(i); b.setOnClickListener(this); }
            list.addView(v);
        }
    }

    @SuppressWarnings("deprecation") // the newer way needs a permission of its own
    @Override public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.auto) Vault.auto(this, ((Switch) v).isChecked());
        else if (id == R.id.main) add();
        else if (id == R.id.all) sure(getString(R.string.delete_all_ask), new Runnable() { @Override public void run() { Vault.clear(SavedActivity.this); open = -1; draw(); } });
        else if (id == R.id.remove) {
            final int i = (Integer) v.getTag();
            sure(getString(R.string.delete_one_ask, Vault.all(this).get(i).name), new Runnable() { @Override public void run() { Vault.remove(SavedActivity.this, i); open = -1; draw(); } });
        }
        else if (id == R.id.reveal) {
            int i = (Integer) v.getTag();
            if (open == i) { open = -1; draw(); return; }
            Intent prove = lock().isDeviceSecure() ? lock().createConfirmDeviceCredentialIntent(getString(R.string.saved_head), null) : null;
            if (prove == null) { open = i; draw(); }
            else { asked = i; startActivityForResult(prove, PROVE); }
        }
    }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        if (what == PROVE && result == RESULT_OK) open = asked;
        asked = -1;
        draw(); // the screen was drawn before this answer came
    }

    private void sure(String question, final Runnable then) {
        ask(new AlertDialog.Builder(this).setMessage(question).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.delete, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { then.run(); }
                }));
    }

    private void add() {
        final View v = getLayoutInflater().inflate(R.layout.add_password, (ViewGroup) null);
        ask(new AlertDialog.Builder(this).setTitle(R.string.add_password).setView(v).setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.keep_password, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        String name = ((EditText) v.findViewById(R.id.what)).getText().toString().trim();
                        String password = ((EditText) v.findViewById(R.id.password)).getText().toString();
                        if (password.isEmpty()) return;
                        if (!Vault.add(SavedActivity.this, name.isEmpty() ? getString(R.string.password) : name, password)) toast(R.string.vault_failed);
                        open = -1;
                        draw();
                    }
                }));
    }
}

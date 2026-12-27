package app.zipsplitter;

import android.os.Bundle;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;

/** Asks for the password of the locked files that are about to come out. */
public final class PasswordActivity extends Screen {
    private EditText password;
    private boolean done;

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        work = Work.get(this);
        if (work.found == null) { finish(); return; } // the phone cleared the app away meanwhile
        put(R.layout.password, R.string.password);
        password = findViewById(R.id.password);
        password.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override public boolean onEditorAction(TextView v, int action, KeyEvent e) {
                if (action != EditorInfo.IME_ACTION_DONE) return false;
                tryIt();
                return true;
            }
        });
        if (old == null) work.wrong = false;
        taps(R.id.main, R.id.skip, R.id.eye);
    }

    @Override void draw() {
        if (done || isFinishing()) return;
        boolean busy = work.busy && work.job == Work.Job.JOIN;
        int need = work.need();
        if (!busy && (work.found == null || need == 0)) { // the password was right
            done = true;
            if (work.found != null) work.unzip();
            finish();
            return;
        }
        int locked = 0;
        for (int i = 0; i < work.found.items.size(); i++) if (!work.off.get(i) && work.found.items.get(i).entry.locked) locked++;
        text(R.id.head, need < locked ? Ui.many(this, R.plurals.password_more, need) : getString(R.string.password_head));
        text(R.id.wrong, getText(busy ? R.string.checking_password : R.string.wrong_password));
        show(R.id.wrong, busy || work.wrong);
        ((TextView) findViewById(R.id.wrong)).setTextColor(getColor(busy ? R.color.on_field : R.color.bad));
        show(R.id.busy_bar, false);
        ((ProgressBar) findViewById(R.id.busy_bar)).setProgress(work.share);
        text(R.id.skip, getResources().getQuantityString(R.plurals.skip_locked, need, Ui.count(need)));
        can(R.id.main, !work.busy);
        can(R.id.skip, !work.busy && work.ready() > 0);
    }

    private void tryIt() { work.unlock(password.getText().toString(), ((CheckBox) findViewById(R.id.remember)).isChecked()); }

    @Override public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.main) tryIt();
        else if (id == R.id.eye) reveal(password, (TextView) v);
        else if (id == R.id.skip) {
            done = true;
            work.unzip();
            finish();
        }
    }

    /** Shows or hides what is typed. */
    static void reveal(EditText field, TextView button) {
        boolean hidden = (field.getInputType() & InputType.TYPE_MASK_VARIATION) == InputType.TYPE_TEXT_VARIATION_PASSWORD;
        int at = field.getSelectionEnd();
        field.setInputType(InputType.TYPE_CLASS_TEXT | (hidden ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD : InputType.TYPE_TEXT_VARIATION_PASSWORD));
        field.setSelection(Math.max(0, at));
        button.setText(hidden ? R.string.hide : R.string.show);
    }
}

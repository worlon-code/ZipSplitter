package app.zipsplitter;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.text.Editable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Puts the person's files and folders into a new zip, with a password if they want one. */
public final class MakeActivity extends Screen {
    private static final int FILES = 3, TREE = 4;
    private EditText name, password;

    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        put(R.layout.make, R.string.make_head);
        name = findViewById(R.id.new_name);
        password = findViewById(R.id.password);
        name.setText(work.newName);
        password.setText(work.password);
        name.addTextChangedListener(new Typed() { @Override void now(String s) { work.newName = s; } });
        password.addTextChangedListener(new Typed() { @Override void now(String s) { work.password = s; show(R.id.lock, !s.isEmpty()); show(R.id.odd, odd(s)); } });
        choice(R.id.strong, R.string.lock_strong, R.string.lock_strong_text);
        choice(R.id.weak, R.string.lock_weak, R.string.lock_weak_text);
        choice(R.id.smaller, R.string.pack_small, R.string.pack_small_text);
        choice(R.id.faster, R.string.pack_fast, R.string.pack_fast_text);
        taps(R.id.main, R.id.add_files, R.id.add_folder, R.id.eye, R.id.remember, R.id.strong, R.id.weak, R.id.smaller, R.id.faster, R.id.split, R.id.show, R.id.another);
    }

    private abstract static class Typed implements TextWatcher {
        abstract void now(String s);
        @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
        @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
        @Override public void afterTextChanged(Editable e) { now(e.toString()); }
    }

    /** Whether a password has letters that other apps may read another way. */
    private static boolean odd(String password) {
        for (int i = 0; i < password.length(); i++) if (password.charAt(i) < ' ' || password.charAt(i) > '~') return true;
        return false;
    }

    /** A choice with its name, and under it what it means. */
    private void choice(int id, int title, int text) {
        String a = getString(title), all = a + "\n" + getString(text);
        SpannableString s = new SpannableString(all);
        s.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), 0, a.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new RelativeSizeSpan(0.875f), a.length(), all.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ((TextView) findViewById(id)).setText(s);
    }

    @Override void draw() {
        boolean busy = work.busy && work.job == Work.Job.MAKE;
        Work.Made made = busy ? null : work.made;
        awake(busy && !work.away);
        show(R.id.name_field, !busy && made == null);
        show(R.id.form, !busy && made == null);
        show(R.id.top, busy || made != null);
        show(R.id.after, made != null);
        show(R.id.busy_bar, busy);
        ((ProgressBar) findViewById(R.id.busy_bar)).setProgress(work.share);
        show(R.id.message, !busy && work.madeSaid != null);
        if (work.madeSaid != null) text(R.id.message, work.madeSaid);
        ((TextView) findViewById(R.id.message)).setTextColor(getColor(work.madeBad ? R.color.bad : R.color.ink));
        if (busy) {
            text(R.id.head, work.busyText);
            text(R.id.sub, getString(work.away ? R.string.may_leave : R.string.keep_open));
            text(R.id.main, getText(R.string.stop));
            can(R.id.main, true);
            show(R.id.main, true);
            return;
        }
        if (made != null) {
            text(R.id.head, getString(R.string.zip_is_saved, made.name));
            text(R.id.sub, getString(R.string.made_sizes, Work.mb(made.was), Work.mb(made.now)) + "\n" + getString(R.string.saved_in, Files.NEW_ZIPS.substring(0, Files.NEW_ZIPS.length() - 1)));
            long limit = Prefs.limit(Prefs.size(this));
            show(R.id.split, limit > 0 && made.now > limit);
            text(R.id.split, getString(R.string.split_it, Prefs.size(this)));
            text(R.id.main, getText(R.string.share));
            can(R.id.main, true);
            show(R.id.main, true);
            return;
        }
        list();
        show(R.id.nothing, work.picks.isEmpty());
        name.setHint(work.usualName());
        show(R.id.lock, !work.password.isEmpty());
        show(R.id.odd, odd(work.password));
        ((android.widget.CheckBox) findViewById(R.id.remember)).setChecked(work.remember);
        ((RadioButton) findViewById(work.weak ? R.id.weak : R.id.strong)).setChecked(true);
        ((RadioButton) findViewById(work.faster ? R.id.faster : R.id.smaller)).setChecked(true);
        text(R.id.main, getText(R.string.make_now));
        can(R.id.main, !work.picks.isEmpty() && !work.busy);
        can(R.id.add_files, !work.busy);
        can(R.id.add_folder, !work.busy);
    }

    private void list() {
        LinearLayout list = findViewById(R.id.list);
        list.removeAllViews();
        for (int i = 0; i < work.picks.size(); i++) {
            Work.Pick p = work.picks.get(i);
            View v = getLayoutInflater().inflate(R.layout.row_pick, list, false);
            ((TextView) v.findViewById(R.id.f_name)).setText(p.name);
            ((TextView) v.findViewById(R.id.f_info)).setText(p.folder ? getString(R.string.folder_info, Ui.many(this, R.plurals.files, p.files), Work.mb(p.size)) : Work.mb(p.size));
            View x = v.findViewById(R.id.remove);
            x.setContentDescription(getString(R.string.remove_what, p.name));
            x.setTag(i);
            x.setOnClickListener(this);
            list.addView(v);
        }
    }

    @Override public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.remove) work.remove((Integer) v.getTag());
        else if (id == R.id.add_files) ask(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), FILES);
        else if (id == R.id.add_folder) // In the phone's storage, because Android 10 has no button to take a folder under its Downloads shortcut
            ask(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                    DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download")), TREE);
        else if (id == R.id.eye) PasswordActivity.reveal(password, (TextView) v);
        else if (id == R.id.remember) work.remember = ((android.widget.CheckBox) v).isChecked();
        else if (id == R.id.strong || id == R.id.weak) work.weak = id == R.id.weak;
        else if (id == R.id.smaller || id == R.id.faster) work.faster = id == R.id.faster;
        else if (id == R.id.show) showFolder(Files.NEW_ZIPS);
        else if (id == R.id.another) { work.made = null; work.madeSaid = null; name.setText(""); password.setText(""); draw(); }
        else if (id == R.id.split) {
            if (work.busy || work.made == null) return;
            work.open(work.made.uri);
            go(SplitActivity.class);
        }
        else if (work.busy) { if (work.job == Work.Job.MAKE) work.stop(); }
        else if (work.made != null) send(work.made);
        else { work.make(name.getText().toString()); password.setText(work.password); askToShow(); }
    }

    private void ask(Intent i, int what) {
        try {
            startActivityForResult(i, what);
        } catch (ActivityNotFoundException e) {
            toast(R.string.no_picker);
        }
    }

    private void send(Work.Made m) {
        Intent i = new Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, m.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        i.setClipData(ClipData.newRawUri(m.name, m.uri));
        startActivity(Intent.createChooser(i, null));
    }

    @Override protected void onActivityResult(int what, int result, Intent data) {
        super.onActivityResult(what, result, data);
        if (result != RESULT_OK || data == null || work.busy) return;
        work.madeSaid = null;
        if (what == TREE && data.getData() != null) work.addFolder(data.getData());
        if (what != FILES) return;
        List<Uri> all = new ArrayList<>();
        ClipData c = data.getClipData();
        if (c != null) for (int k = 0; k < c.getItemCount(); k++) all.add(c.getItemAt(k).getUri());
        else if (data.getData() != null) all.add(data.getData());
        if (!all.isEmpty()) work.add(all);
    }
}

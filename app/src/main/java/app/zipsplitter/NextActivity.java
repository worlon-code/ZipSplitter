package app.zipsplitter;

import android.app.Activity;
import android.os.Bundle;

/** Shares the next zip of the last split, from the widget or a notification. It has no screen of its own: the phone's share sheet is all that shows. */
public final class NextActivity extends Activity {
    @Override protected void onCreate(Bundle old) {
        super.onCreate(old);
        if (old == null && !Share.waitingOne(this)) {
            SizeWidget.refresh(this);
            startActivity(new android.content.Intent(this, PastActivity.class));
        }
        finish();
    }
}

package app.zipsplitter;

import android.graphics.Insets;
import android.os.Build;
import android.view.View;
import android.view.WindowInsets;

/** What the screens have in common. */
final class Ui {
    private Ui() {}

    static String many(long n, String word) { return String.format("%,d ", n) + word + (n == 1 ? "" : "s"); }

    /** Keeps a screen clear of the phone's bars and keyboard. The colored field at the top goes on under the status bar. */
    static void pad(View screen, final View field) {
        final int pad = field.getPaddingTop();
        screen.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override public WindowInsets onApplyWindowInsets(View v, WindowInsets in) {
                int l, t, r, b;
                if (Build.VERSION.SDK_INT >= 30) {
                    Insets s = in.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime());
                    l = s.left; t = s.top; r = s.right; b = s.bottom;
                } else {
                    l = in.getSystemWindowInsetLeft(); t = in.getSystemWindowInsetTop(); r = in.getSystemWindowInsetRight(); b = in.getSystemWindowInsetBottom();
                }
                field.setPadding(pad, pad + t, pad, pad);
                v.setPadding(l, 0, r, b);
                return in;
            }
        });
    }
}

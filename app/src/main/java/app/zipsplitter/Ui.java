package app.zipsplitter;

import android.content.Context;

/** Numbers and problems in words, in the person's language. */
final class Ui {
    private Ui() {}

    static String count(long n) { return String.format("%,d", n); }

    /** Such as "1 file" or "1,200 files". */
    static String many(Context c, int plural, long n) { return c.getResources().getQuantityString(plural, (int) Math.min(n, Integer.MAX_VALUE), count(n)); }

    static String why(Context c, Zip.Problem p) {
        int s;
        switch (p.why) {
            case DAMAGED: return c.getString(R.string.why_damaged);
            case DAMAGED_AT: s = R.string.why_damaged_at; break;
            case CUT_SHORT: s = R.string.why_cut_short; break;
            case LIST_LONG: return c.getString(R.string.why_list_long);
            case LIST_BAD: return c.getString(R.string.why_list_bad);
            case INCOMPLETE: return c.getString(R.string.why_incomplete);
            case MULTI: return c.getString(R.string.why_multi);
            case STRONG: return c.getString(R.string.why_strong);
            case TOO_SMALL: return c.getString(R.string.why_too_small);
            case TOO_MANY: return c.getString(R.string.why_too_many);
            case WENT_AWAY: return c.getString(R.string.why_went_away);
            case CHECK_FAILED: return c.getString(R.string.why_check_failed);
            case ZIP_BAD: s = R.string.why_zip_bad; break;
            case ALL_LOCKED: return c.getString(R.string.why_all_locked);
            case NO_SUM: return c.getString(R.string.why_no_sum);
            case CANT_OPEN: return c.getString(R.string.why_cant_open);
            case NO_DOWNLOADS: return c.getString(R.string.why_no_downloads);
            case NO_PLACE: return c.getString(R.string.why_no_place);
            case WRONG_PASSWORD: return c.getString(R.string.wrong_password);
            default: return c.getString(R.string.went_wrong);
        }
        return c.getString(s, p.what);
    }
}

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
            case DAMAGED: s = R.string.why_damaged; break;
            case DAMAGED_AT: s = R.string.why_damaged_at; break;
            case CUT_SHORT: s = R.string.why_cut_short; break;
            case LIST_LONG: s = R.string.why_list_long; break;
            case LIST_BAD: s = R.string.why_list_bad; break;
            case INCOMPLETE: s = R.string.why_incomplete; break;
            case MULTI: s = R.string.why_multi; break;
            case STRONG: s = R.string.why_strong; break;
            case TOO_SMALL: s = R.string.why_too_small; break;
            case TOO_MANY: s = R.string.why_too_many; break;
            case WENT_AWAY: s = R.string.why_went_away; break;
            case CHECK_FAILED: s = R.string.why_check_failed; break;
            case NO_PIECE: s = R.string.why_no_piece; break;
            case MIXED: s = R.string.why_mixed; break;
            case PIECE_BAD: s = R.string.why_piece_bad; break;
            case NO_SUM: s = R.string.why_no_sum; break;
            case PIECE_WENT: s = R.string.why_piece_went; break;
            case CANT_OPEN: s = R.string.why_cant_open; break;
            case NO_DOWNLOADS: s = R.string.why_no_downloads; break;
            default: return c.getString(R.string.went_wrong);
        }
        return c.getString(s, p.what);
    }
}

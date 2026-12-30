package app.zipsplitter;

/** Who made this app, their other apps, and when to ask for a star. All of it is built in: nothing here is looked up. */
final class About {
    static final String NAME = "worlon-code", SHORT = "github.com/worlon-code", HOME = "https://" + SHORT, STAR = HOME + "/ZipSplitter";
    static final String VIDEO = HOME + "/splitandmerge", HTML = HOME + "/HtmlViewer", PDF = HOME + "/passwordpdf-releases";
    private About() {}

    /**
     * Whether to ask for a star: on the first opening, and once after each update, but never while a job runs.
     * asked: the version that last asked, or null.
     */
    static boolean ask(String asked, String installed, boolean busy) { return !busy && !installed.equals(asked); }
}

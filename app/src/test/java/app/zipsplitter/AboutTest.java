package app.zipsplitter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class AboutTest {
    @Test public void linksOnlyThePublicPages() {
        assertEquals("https://github.com/worlon-code", About.HOME);
        assertEquals("https://github.com/worlon-code/ZipSplitter", About.STAR);
        assertEquals("https://github.com/worlon-code/splitandmerge", About.VIDEO);
        assertEquals("https://github.com/worlon-code/HtmlViewer", About.HTML);
        assertEquals("https://github.com/worlon-code/passwordpdf-releases", About.PDF);
    }

    @Test public void asksForAStarOnTheFirstOpening() {
        assertTrue(About.ask(null, "1.8", false));
        assertFalse("only once", About.ask("1.8", "1.8", false));
    }

    @Test public void asksOnceAfterEachUpdate() {
        assertTrue(About.ask("1.8", "1.9", false));
        assertFalse(About.ask("1.9", "1.9", false));
    }

    @Test public void waitsWhileAJobRuns() {
        assertFalse(About.ask(null, "1.8", true));
        assertFalse(About.ask("1.8", "1.9", true));
    }
}

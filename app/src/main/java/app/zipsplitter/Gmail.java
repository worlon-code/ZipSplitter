package app.zipsplitter;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The files that Gmail refuses, also inside a zip. The list is from its help page (December 2026),
 * https://support.google.com/mail/answer/6590. This class uses no Android code, so it can be tested on a computer.
 */
final class Gmail {
    /** What happens with them: they go in zips of their own, stay behind, or stay where they are. */
    static final int APART = 0, OUT = 1, IN = 2;
    private static final Set<String> KINDS = new HashSet<>(Arrays.asList((
            "ade adp apk appx appxbundle bat cab chm cmd com cpl diagcab diagcfg diagpkg dll dmg ex ex_ exe hta img ins iso isp jar jnlp js jse lib lnk "
            + "mde mjs msc msi msix msixbundle msp mst nsh pif ps1 scr sct shb sys vb vbe vbs vhd vxd wsc wsf wsh xll").split(" ")));
    private Gmail() {}

    /** Gmail can't look into a file with a password either, so it refuses that too. */
    static boolean refuses(Zip.Entry e) {
        if (e.folder) return false;
        String name = Zip.plainName(e.text).toLowerCase(Locale.ROOT);
        return e.locked || KINDS.contains(name.substring(name.lastIndexOf('.') + 1)) && name.indexOf('.') >= 0;
    }

    /** A few of their names, for a sentence. */
    static String names(List<Zip.Entry> files, int most) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(most, files.size()); i++) s.append(i == 0 ? "" : ", ").append(Zip.plainName(files.get(i).text));
        return s.toString();
    }
}

package dev.neevc5g.taximeter;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;

/** Fail closed until the root migration service verifies or initializes the install. */
final class MigrationGate {
    static final String LEGACY_PACKAGE = "dev.ev6.taximeter.prototype";
    static final String MARKER = ".legacy-migration-v1";
    static final String CONFLICT = ".legacy-migration-conflict";
    private static final byte[] OK = new byte[]{'o','k','\n'};

    static boolean ready(Context context) {
        if (context == null) return false;
        try {
            return !conflict(context) && hasMarker(context);
        } catch (RuntimeException | LinkageError failure) {
            return false;
        }
    }
    static boolean allowAction(boolean ready, boolean running, boolean stop) {
        return ready || (running && stop);
    }
    static boolean conflict(Context context) {
        return context != null && new File(context.getFilesDir(), CONFLICT).exists();
    }
    private static boolean hasMarker(Context context) {
        File marker = new File(context.getFilesDir(), MARKER);
        if (!marker.isFile() || marker.length() != OK.length) return false;
        try (FileInputStream in = new FileInputStream(marker)) {
            for (byte value : OK) if (in.read() != (value & 255)) return false;
            return in.read() == -1;
        } catch (IOException failure) { return false; }
    }
    private MigrationGate() {}
}

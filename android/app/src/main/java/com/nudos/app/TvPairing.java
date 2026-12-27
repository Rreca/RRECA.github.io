package com.nudos.app;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** App-private, excluded from Android backups. Credentials never cross the Capacitor bridge. */
final class TvPairing {
    private static AtomicFile file(Context context) {
        return new AtomicFile(new File(context.getNoBackupFilesDir(), "tv-pairing"));
    }

    static synchronized String read(Context context) {
        try {
            String value = new String(file(context).readFully(), StandardCharsets.UTF_8);
            String[] fields = value.split("\\|", -1);
            if (fields.length != 5 || !"NUDOS2".equals(fields[0]) ||
                !fields[3].matches("[a-f0-9]{64}") || !fields[4].matches("[a-f0-9]{48}")) return null;
            LanChannel.address(fields[1]);
            int port = Integer.parseInt(fields[2]);
            return port > 0 && port <= 65535 ? value : null;
        } catch (IOException | NumberFormatException e) { return null; }
    }

    static synchronized void save(Context context, String value) throws IOException {
        AtomicFile target = file(context);
        FileOutputStream out = target.startWrite();
        try {
            out.write(value.getBytes(StandardCharsets.UTF_8));
            target.finishWrite(out);
        } catch (IOException e) {
            target.failWrite(out);
            throw e;
        }
    }

    static synchronized void forget(Context context) {
        file(context).delete();
        pause(context, false);
    }

    static boolean paused(Context context) {
        return context.getSharedPreferences("tv_preferences", 0).getBoolean("paused", false);
    }

    static void pause(Context context, boolean paused) {
        context.getSharedPreferences("tv_preferences", 0).edit().putBoolean("paused", paused).apply();
    }
}

package app.pact.hotspot;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.File;
import java.io.FileWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Settings (set once over adb, see README) and the event log: files/relay.log, ISO
 * timestamps so the Mac can merge it with its own log (MacMenuToolkit --netguard-log).
 */
public final class Relay {
    private Relay() {}

    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("relay", Context.MODE_PRIVATE);
    }

    /** ntfy.sh topic the Mac and the VPS publish to. */
    public static String topic(Context c) { return prefs(c).getString("topic", ""); }

    /** Secret path of the home-network trigger: http://<phone>:8080/<path>. */
    public static String path(Context c) { return prefs(c).getString("path", ""); }

    /** The Bluetooth service UUID the Mac advertises with no network. Same derivation as the Mac. */
    static java.util.UUID beaconUuid(String topic) {
        try {
            byte[] h = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(("netguard-ble:" + topic).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(h, 0, 16);
            return new java.util.UUID(b.getLong(), b.getLong());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static File logFile(Context c) { return new File(c.getFilesDir(), "relay.log"); }

    public static synchronized void log(Context c, String text) {
        String line = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).format(new Date()) + " " + text + "\n";
        File f = logFile(c);
        try {
            if (f.length() > 400_000) {
                // Keep the newer half.
                String all = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                String rest = all.substring(all.length() / 2);
                rest = rest.substring(rest.indexOf('\n') + 1);
                Files.write(f.toPath(), rest.getBytes(StandardCharsets.UTF_8));
            }
            try (FileWriter w = new FileWriter(f, StandardCharsets.UTF_8, true)) { w.write(line); }
        } catch (Exception ignored) {
            // Logging must never break the relay.
        }
    }

    /** The last `n` lines, oldest first. */
    public static synchronized String tail(Context c, int n) {
        try {
            String[] lines = new String(Files.readAllBytes(logFile(c).toPath()), StandardCharsets.UTF_8).split("\n");
            StringBuilder out = new StringBuilder();
            for (int i = Math.max(0, lines.length - n); i < lines.length; i++) out.append(lines[i]).append('\n');
            return out.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** Newest first, for the screen. */
    public static String log(Context c) {
        String[] lines = tail(c, 60).split("\n");
        StringBuilder out = new StringBuilder();
        for (int i = lines.length - 1; i >= 0; i--) out.append(lines[i]).append('\n');
        return out.toString();
    }
}

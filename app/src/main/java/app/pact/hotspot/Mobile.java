package app.pact.hotspot;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.telephony.CellSignalStrength;
import android.telephony.CellSignalStrengthLte;
import android.telephony.CellSignalStrengthNr;
import android.telephony.SignalStrength;
import android.telephony.TelephonyManager;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** The phone's mobile network as the Mac would get it through the hotspot. */
final class Mobile {
    private Mobile() {}

    private static final String TEST_URL = "https://speed.cloudflare.com/__down?bytes=5000000";
    private static long testedAt;
    private static double lastMbps = -1;

    /** {"type":"5G","level":3,"dbm":-95,"mbps":84.2}. Level is Android's 0–4 bars. */
    static JSONObject check(Context context) {
        JSONObject out = new JSONObject();
        try {
            TelephonyManager tm = context.getSystemService(TelephonyManager.class);
            SignalStrength signal = tm.getSignalStrength();
            if (signal != null) {
                out.put("level", signal.getLevel());
                String type = "";
                int dbm = Integer.MIN_VALUE;
                for (CellSignalStrength cell : signal.getCellSignalStrengths()) {
                    if (cell instanceof CellSignalStrengthNr) { type = "5G"; dbm = cell.getDbm(); break; }
                    if (cell instanceof CellSignalStrengthLte) { type = "4G"; dbm = cell.getDbm(); }
                }
                out.put("type", type);
                if (dbm != Integer.MIN_VALUE && dbm != CellSignalStrength.SIGNAL_STRENGTH_NONE_OR_UNKNOWN) out.put("dbm", dbm);
            }
            out.put("mbps", speed(context));
        } catch (Exception e) {
            try { out.put("error", e.toString()); } catch (Exception ignored) {}
        }
        return out;
    }

    /** Download speed over mobile data, even while Wi-Fi is up. Cached for 10 minutes. */
    static synchronized double speed(Context context) {
        if (lastMbps >= 0 && System.currentTimeMillis() - testedAt < 10 * 60_000) return lastMbps;
        ConnectivityManager cm = context.getSystemService(ConnectivityManager.class);
        NetworkRequest request = new NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build();
        final Network[] found = {null};
        final CountDownLatch ready = new CountDownLatch(1);
        ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) { found[0] = network; ready.countDown(); }
        };
        cm.requestNetwork(request, callback);
        double mbps = 0;
        try {
            if (!ready.await(8, TimeUnit.SECONDS) || found[0] == null) return 0;
            HttpURLConnection c = (HttpURLConnection) found[0].openConnection(new URL(TEST_URL));
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            long start = System.nanoTime();
            long bytes = 0;
            byte[] buf = new byte[64 * 1024];
            try (InputStream in = c.getInputStream()) {
                int n;
                // Stop after 8 s; a slow line shows as a low number, not a long wait.
                while ((n = in.read(buf)) > 0) {
                    bytes += n;
                    if (System.nanoTime() - start > 8_000_000_000L) break;
                }
            } finally {
                c.disconnect();
            }
            double seconds = (System.nanoTime() - start) / 1e9;
            mbps = seconds > 0 ? Math.round(bytes * 8 / seconds / 1e5) / 10.0 : 0;
        } catch (Exception e) {
            mbps = 0;
        } finally {
            cm.unregisterNetworkCallback(callback);
        }
        lastMbps = mbps;
        testedAt = System.currentTimeMillis();
        return mbps;
    }
}

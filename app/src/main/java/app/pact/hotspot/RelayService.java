package app.pact.hotspot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Handler;
import android.os.IBinder;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.PowerManager;
import java.util.Collections;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * Waits for "hotspot on" / "hotspot off": from the Mac over home Wi-Fi (port 8080,
 * secret path), from the Mac or the toolkit VPS through an ntfy.sh topic, and from the
 * Mac's Bluetooth signal when it has no network at all (out of Wi-Fi range).
 */
/** Moved here from the separate Hotspot relay app (mac-menu-toolkit/phone); Shizuku is replaced by Pact's helper. */
public class RelayService extends Service {
    private static final int PORT = 8080;
    /** Restart the scan now and then, in case Android quietly downgrades a long one. */
    private static final long RESCAN_MS = 20 * 60_000;
    /** One hotspot request per Bluetooth sighting burst; the Mac stops the signal once online. */
    private static final long BLE_QUIET_MS = 2 * 60_000;
    private volatile boolean running;
    private ServerSocket server;
    private HttpURLConnection stream;
    private final Handler main = new Handler(Looper.getMainLooper());
    private BluetoothLeScanner scanner;
    private String scannedTopic = "";
    private long lastBeacon;
    private long lastIgnoredNote;
    private volatile String ntfyState = "";
    private String phoneNet = "";
    private final ScanCallback beacon = new ScanCallback() {
        @Override
        public void onScanResult(int type, ScanResult result) {
            long now = System.currentTimeMillis();
            if (now - lastBeacon < BLE_QUIET_MS) {
                if (now - lastIgnoredNote > 60_000) {
                    lastIgnoredNote = now;
                    Relay.log(RelayService.this, "Mac's Bluetooth signal still seen (" + result.getRssi()
                            + " dBm); already asked " + (now - lastBeacon) / 1000 + " s ago");
                }
                return;
            }
            lastBeacon = now;
            new Thread(() -> act("hotspot on", "Mac over Bluetooth (" + result.getRssi() + " dBm)")).start();
        }

        @Override
        public void onScanFailed(int code) {
            scanner = null;
            Relay.log(RelayService.this, "bluetooth scan failed: " + code);
        }
    };
    private final BroadcastReceiver bluetoothState = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
            if (state == BluetoothAdapter.STATE_ON) {
                Relay.log(context, "bluetooth turned on");
                startScan();
            }
            if (state == BluetoothAdapter.STATE_OFF) {
                scanner = null;
                Relay.log(context, "bluetooth turned off: the Mac can't reach the phone without a network now");
            }
        }
    };
    /** Last hotspot state seen (13 on, 11 off), -1 until a change since Pact started. */
    public static volatile int lastApState = -1;
    /** Any hotspot change, whoever made it (the relay, Quick Settings, Android's idle timeout). */
    private final BroadcastReceiver apState = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int state = intent.getIntExtra("wifi_state", -1);
            lastApState = state;
            String text = state == 13 ? "on" : state == 11 ? "off" : state == 14 ? "FAILED" : null;
            if (text != null) Relay.log(context, "hotspot is " + text);
        }
    };
    private final ConnectivityManager.NetworkCallback network = new ConnectivityManager.NetworkCallback() {
        @Override
        public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
            String now = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ? "wi-fi"
                    : caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ? "mobile data" : "other";
            noteNet(now);
        }

        @Override
        public void onLost(Network n) { noteNet("no network"); }
    };

    private synchronized void noteNet(String now) {
        if (now.equals(phoneNet)) return;
        phoneNet = now;
        Relay.log(this, "phone on " + now);
    }

    private void ntfy(String state) {
        if (state.equals(ntfyState)) return;
        ntfyState = state;
        Relay.log(this, "ntfy " + state);
    }
    private final Runnable rescan = new Runnable() {
        @Override
        public void run() {
            stopScan();
            startScan();
            main.postDelayed(this, RESCAN_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationManager nm = getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("relay", "Hotspot", NotificationManager.IMPORTANCE_MIN));
        Notification n = new Notification.Builder(this, "relay")
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentTitle("Pact hotspot")
                .setContentText("Turns the hotspot on when the Mac loses internet")
                .setOngoing(true)
                .build();
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        running = true;
        new Thread(this::serve, "lan").start();
        new Thread(this::listen, "ntfy").start();
        registerReceiver(bluetoothState, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
        registerReceiver(apState, new IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED"), RECEIVER_EXPORTED);
        getSystemService(ConnectivityManager.class).registerDefaultNetworkCallback(network);
        main.postDelayed(rescan, RESCAN_MS);
        // The helper check is a socket call, so not on the main thread.
        new Thread(() -> {
        BluetoothAdapter adapter = getSystemService(BluetoothManager.class).getAdapter();
        Relay.log(RelayService.this, "started: helper " + Hotspot.helperState(RelayService.this)
                + ", adb port " + app.pact.helper.Helper.LOCAL_PORT + (app.pact.helper.Helper.INSTANCE.localPortOpen() ? " open" : " CLOSED (helper needs Wi-Fi or USB to start)")
                + ", bluetooth " + (adapter != null && adapter.isEnabled() ? "on" : "OFF")
                + ", nearby devices " + (RelayService.this.checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED ? "allowed" : "NOT allowed")
                + ", battery " + (getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(RelayService.this.getPackageName()) ? "unrestricted" : "OPTIMISED (may be killed)")
                + ", topic " + (Relay.topic(RelayService.this).isEmpty() ? "MISSING" : "set"));
        }, "relay-start").start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // Also runs after the activity saves settings or gets the Bluetooth permission.
        String topic = Relay.topic(this);
        if (!topic.equals(scannedTopic)) stopScan();
        startScan();
        return START_STICKY;
    }

    /** Low-power scan filtered to the Mac's beacon UUID; the radio does the matching. */
    private void startScan() {
        if (scanner != null) return;
        String topic = Relay.topic(this);
        if (topic.isEmpty()) return;
        if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
            Relay.log(this, "bluetooth: Nearby devices permission needed");
            return;
        }
        BluetoothAdapter adapter = getSystemService(BluetoothManager.class).getAdapter();
        if (adapter == null || !adapter.isEnabled() || adapter.getBluetoothLeScanner() == null) {
            Relay.log(this, "bluetooth is off; the Mac can't reach the phone without a network");
            return;
        }
        ScanFilter filter = new ScanFilter.Builder()
                .setServiceUuid(new ParcelUuid(Relay.beaconUuid(topic)))
                .build();
        ScanSettings settings = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                .build();
        try {
            BluetoothLeScanner s = adapter.getBluetoothLeScanner();
            s.startScan(Collections.singletonList(filter), settings, beacon);
            if (scanner == null && !topic.equals(scannedTopic)) Relay.log(this, "watching for the Mac over Bluetooth");
            scanner = s;
            scannedTopic = topic;
        } catch (RuntimeException e) {
            Relay.log(this, "bluetooth scan: " + e.getMessage());
        }
    }

    private void stopScan() {
        BluetoothLeScanner s = scanner;
        scanner = null;
        if (s == null) return;
        try { s.stopScan(beacon); } catch (RuntimeException ignored) {}
    }

    @Override
    public void onDestroy() {
        running = false;
        main.removeCallbacks(rescan);
        stopScan();
        try { unregisterReceiver(bluetoothState); } catch (RuntimeException ignored) {}
        try { unregisterReceiver(apState); } catch (RuntimeException ignored) {}
        try { getSystemService(ConnectivityManager.class).unregisterNetworkCallback(network); } catch (RuntimeException ignored) {}
        Relay.log(this, "stopped");
        try { if (server != null) server.close(); } catch (Exception ignored) {}
        if (stream != null) stream.disconnect();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    private void act(String message, String from) {
        String m = message.trim().toLowerCase();
        if (!m.equals("hotspot on") && !m.equals("hotspot off")) return;
        String result = Hotspot.set(this, m.endsWith("on"));
        Relay.log(this, m + " from " + from + ": " + result);
    }

    /** Home-network trigger. Answers "netguard ok" so the Mac knows it found the phone. */
    private void serve() {
        while (running) {
            try (ServerSocket s = new ServerSocket(PORT)) {
                server = s;
                while (running) {
                    try (Socket client = s.accept()) {
                        client.setSoTimeout(20000);
                        BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
                        String first = in.readLine();
                        String path = Relay.path(this);
                        String[] parts = first == null ? new String[0] : first.split(" ");
                        String target = parts.length > 1 ? parts[1] : "";
                        boolean on = !path.isEmpty() && target.equals("/" + path);
                        boolean off = !path.isEmpty() && target.equals("/" + path + "-off");
                        boolean check = !path.isEmpty() && target.equals("/" + path + "-check");
                        boolean ping = !path.isEmpty() && target.equals("/" + path + "-ping");
                        boolean logs = !path.isEmpty() && target.equals("/" + path + "-log");
                        String who = client.getInetAddress().getHostAddress();
                        String body;
                        String type = "text/plain";
                        if (logs) {
                            body = Relay.tail(this, 400);
                        } else if (check) {
                            // Mobile signal and a short speed test, before the Mac offers to switch.
                            body = Mobile.check(this).toString() + "\n";
                            type = "application/json";
                            Relay.log(this, "check: " + body.trim());
                        } else {
                            body = on || off || ping ? "netguard ok\n" : "not found\n";
                            if (ping) Relay.log(this, "ping from Mac " + who);
                        }
                        String status = on || off || check || ping || logs ? "200 OK" : "404 Not Found";
                        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                        OutputStream out = client.getOutputStream();
                        out.write(("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: "
                                + bytes.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                        out.write(bytes);
                        out.flush();
                        if (on || off) {
                            String from = "Mac " + who;
                            new Thread(() -> act(on ? "hotspot on" : "hotspot off", from)).start();
                        }
                    } catch (Exception ignored) {
                        // One bad client must not stop the server.
                    }
                }
            } catch (Exception e) {
                if (running) Relay.log(this, "server: " + e.getMessage());
                pause(10_000);
            }
        }
    }

    /** ntfy.sh JSON stream. Reconnects with backoff; skips messages older than 3 minutes. */
    private void listen() {
        String since = "";
        long backoff = 5_000;
        while (running) {
            String topic = Relay.topic(this);
            if (topic.isEmpty()) {
                pause(30_000);
                continue;
            }
            try {
                String url = "https://ntfy.sh/" + topic + "/json" + (since.isEmpty() ? "" : "?since=" + since);
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                stream = c;
                c.setConnectTimeout(15_000);
                c.setReadTimeout(120_000); // ntfy sends a keepalive every 45 s
                try (BufferedReader in = new BufferedReader(new InputStreamReader(c.getInputStream(), StandardCharsets.UTF_8))) {
                    backoff = 5_000;
                    ntfy("connected");
                    String line;
                    while (running && (line = in.readLine()) != null) {
                        JSONObject event = new JSONObject(line);
                        if (!"message".equals(event.optString("event"))) continue;
                        since = event.optString("id", since);
                        long age = System.currentTimeMillis() / 1000 - event.optLong("time", 0);
                        if (age > 180) {
                            Relay.log(this, "ntfy: skipped \"" + event.optString("message") + "\" (" + age + " s old)");
                            continue;
                        }
                        // On its own thread, so a slow helper start doesn't stall the stream.
                        String message = event.optString("message");
                        new Thread(() -> act(message, "ntfy")).start();
                    }
                } finally {
                    c.disconnect();
                }
            } catch (Exception e) {
                if (!running) return;
                ntfy("disconnected (" + e.getClass().getSimpleName() + "); retrying");
            }
            pause(backoff);
            backoff = Math.min(backoff * 2, 60_000);
        }
    }

    private static void pause(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }
}

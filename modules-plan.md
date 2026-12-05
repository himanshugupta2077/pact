# Pact as one modular phone app

Status 2026-12-05: built. BHIM and GPay pass with Shizuku gone (critic's step 0). Changes from this plan: the helper listens on a localhost TCP port with a token (SELinux blocks app→shell unix sockets); the Mac can also start it over USB; Pact never turns Developer options off after a helper start.

Goal: one app on the Nothing Phone 2 (Android 16) that does everything, with no Shizuku and no separate hotspot app, so payment apps (BHIM, GPay, Paytm, iMobile, YONO) work and the Mac's hotspot failover keeps working.

## Problem (found 2026-12-05)

- BHIM: "Rooting Apps Detection" = Shizuku installed (moe.shizuku.privileged.api). "Active USB connection" = USB debugging on.
- Payment mode must turn USB debugging off. That kills every shell-uid process, Shizuku's server included (tested).
- Android 16 lets only privileged or shell callers start Wi-Fi tethering. WRITE_SETTINGS gives error 14 (tested). So the hotspot needs a shell-uid helper.
- Three apps (Pact, Shizuku, Hotspot relay) act on the same settings without knowing about each other.

## Modules

| Module | Default | Job |
|---|---|---|
| Screen time | on | Usage counting, notification count, upload to VPS every 5 min |
| Limits | off | App/group limits and windows, block overlay, muting, time-left pill |
| Websites | on | Close blocked sites in browsers |
| Black and white | on | Grey screen with color exceptions |
| Payment mode | on | Accessibility, Developer options, USB and wireless debugging off while a payment app is open; exact restore |
| Protection | on | USB-only settings lock, device admin, Settings guard, keep a11y and auto time on, wireless debugging off |
| Helper | on | Pact's own shell-uid helper (replaces Shizuku) |
| Hotspot | on | Relay from hotspot app: LAN :8080 secret path, ntfy topic, Mac BLE beacon -> hotspot on/off via Helper |

`modules/Modules.kt`: one registry, state in prefs `pact_modules`. Switch from the Mac: `pact-unlock module <id> on|off` (USB-only, like today). On the phone the switches follow the existing USB edit lock. The `app_limits` flag from c3ee478 becomes the Limits module.

## Helper (own Shizuku-lite)

1. Pairing, once: `pact-unlock pair` opens Wireless debugging on the phone; Himanshu taps "Pair device with pairing code"; the Mac reads the code and port with uiautomator and sends them to Pact (USB broadcast). Pact pairs with 127.0.0.1:port. Key: RSA 2048 in app-private storage, wrapped with an AndroidKeyStore AES key.
2. Start: Pact sets `adb_wifi_enabled=1` (WRITE_SECURE_SETTINGS), finds the port via NsdManager `_adb-tls-connect._tcp`, connects over TLS, runs
   `CLASSPATH=<apk> setsid app_process /system/bin app.pact.helper.HelperMain <pactUid> <version> &`, waits for the helper's ping, sets `adb_wifi_enabled` back to 0.
3. The helper listens on an abstract local socket and only answers Pact's uid (peer credentials). Commands: `ping`, `tether on`, `tether off`, `exit`. No general shell. It exits if Pact's APK path disappears (reinstall) or on version mismatch.
4. Triggers for start: Pact start, Wi-Fi connected, payment mode ended, watchdog every 5 min, a hotspot request while it's down.
5. Library: libadb-android 3.1.1 (Apache-2.0 option; Conscrypt for TLS 1.3 and SPAKE2 pairing). Fallback if it doesn't work: port the protocol from Shizuku's Apache-2.0 adb client.

Limits that stay: start needs Wi-Fi (Android rule), Developer options on, and the network trusted once ("Always allow on this network"). After a payment away from Wi-Fi the helper is down until the next Wi-Fi join.

## Hotspot module

Move RelayService, Relay, Mobile, Tether from mac-menu-toolkit/phone into `app.pact.hotspot` (Java kept). Tether runs inside the helper. Foreground service in Pact (also keeps Pact alive for uploads). New permissions: BLUETOOTH_SCAN, FOREGROUND_SERVICE_SPECIAL_USE, POST_NOTIFICATIONS, battery unrestricted. Config (topic, path) copied from the old app over USB. Mac side: NetGuard reads the phone log with `run-as app.pact` instead of `local.himanshu.hotspot`.

## UI

Home becomes a module list: one card per module with its state and one key number (e.g. "Screen time 3h 50m today", "Helper running", "Hotspot watching"). Each opens its own page: today's screens move under Screen time / Limits; new pages for Websites, Black and white, Payment mode, Protection, Helper, Hotspot (recent log).

## Steps

1. Spike: libadb pair + connect + start helper on the phone; check the helper survives wireless debugging going off.
2. Modules registry + `pact-unlock module`.
3. Helper module + payment-mode integration.
4. Hotspot module; copy config; verify LAN, ntfy and BLE triggers turn the hotspot on and off.
5. UI.
6. Uninstall Shizuku and the hotspot app; BHIM through payment mode; Mac NetGuard log path; README; commit.

## Risks

- libadb on Android 16 (JitPack, Conscrypt size, mDNS of localhost).
- Turning wireless debugging off might kill the helper too (step 1 checks).
- Stored adb key = shell access while wireless debugging is on; it's on for seconds, on a trusted network only.
- Pact's foreground service and port 8080 might be visible to payment apps (they were already, from the hotspot app).

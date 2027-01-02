# Pact

Android app for the Nothing Phone 2. It opens on a dashboard of two cubes (important dates and finance, below); everything else is built from modules, behind the gear. Each module is switched on or off from the Mac (`pact-unlock module <id> on|off`) and has its own page in the app.

The gear opens Settings: the kill switch on top, then **Modules** (every module with its state), then **Permissions**. The gear is red when a permission is really missing and blue while the kill switch has accessibility off on purpose.

### Important dates and reminders

The first cube of the home screen (`ui/home/HomeScreen.kt`, `life/`), half the page or more. Birthdays, deadlines, renewals, and things to do at a time, in one list with the nearest first. A row is a name and how long is left ("3 days", "2 months", a time for a reminder today); the rest is on the page a tap opens. The list scrolls inside the cube, with a filter (All / Personal / Job) once there is something in both, and what has passed folded at the end. **+** adds a date or a reminder. A date has a day, a part of life, whether it comes back (never, every 2 weeks, every month, every year, every 2 years), a note on what to do for it, and reminders. Everything saves as it is typed.

**Reminders** are in the same list, with a ring for a dot: things to do at a time (a call, a bill), on a day, once or every day, week, 2 weeks, month or year. A reminder is a date with a time: it rings once, at that time, and has no days-before. One that rang today and doesn't come back stays for the day, last and greyed.

- **A date's reminders** are notifications at 9:00 am, as many days ahead as it asks for (on the day, 1 day, 3 days, 1 week, 2 weeks, 1 month), plus any it sets for another time (**At another time**: 1 day before at 11:30 pm). Only the next one is set as an alarm; it is set again when Pact starts (so after a reboot or an update) and when the clock or time zone changes. One missed while the phone was off shows the next time Pact runs, once per date, as long as the day hasn't passed; a reminder with a time shows up to twelve hours late. They need the Notifications permission, which the date's page and the Permissions page both ask for.
- **Stored** in `files/life/dates.json` in Pact's private storage. A file that can't be read is set aside, never written over.
- **Copied to the server** Pact already uploads to, with the same token: `POST /life/dates` after each change, `GET /life/dates` once after an install to take the dates back. Nothing is sent before that first read has worked, so a fresh install can't replace a good copy with an empty one. The server keeps what each upload replaced under `life/history/dates/`: the newest 20, then one a day for 90 days. A line at the end of the list says so when changes have been on the phone alone for a day.
- **From the Mac:** put a list in the same format at `life/dates-inbox.json` on the server. Pact merges it at its next look (when it opens, and every 15 minutes) and empties the inbox. An entry with the same `source` as an earlier one updates that date's title, day and repeat and leaves the note and reminders written on the phone alone; a reminder at a set time that it brings (`remindAt`) is added to them. An entry with a `time` is a reminder.

### Finance

The second cube (`life/Finance.kt`, `ui/finance/`), as tall as it needs, up to half the page. One verdict (Good, Normal or Bad), the emergency fund against its goal with a mark where the plan puts it by now, then cash after bills, investments, what a month leaves to save, and the next big expense. A tap opens the page with everything: the cash sum, a month's money as one bar (instalment, fixed bills, everyday, big buys, left to save), and the big expenses.

- **The verdict** is Bad when the bills owed are more than the banks hold or the emergency fund is under three quarters of where it should be by now, Good when the fund is on its line or full, Normal in between.
- **Read-only.** Nothing is typed on the phone and Pact reads no bank, card or message. The numbers are one JSON snapshot that the Mac puts at `/life/finance` on the server; the phone fetches it when it opens and every 15 minutes, and keeps the last copy in `files/life/finance.json`. A part the snapshot leaves out is not shown, and numbers older than 45 days are marked old.
- **From the Mac:** `financeFile` in `pact.local.json` names the file with the numbers: a JSON file, or a Markdown note with a fenced `json` block under the heading "Dashboard numbers" (`financeHeading` changes it). `collector/life_push.py` sends it when it changed; `aw_ship.py` runs that every 5 minutes, and `python3 collector/life_push.py --force` sends it now. The log names the parts and the date, never an amount.
- **The snapshot:** whole rupees. `as_of` (a day), `emergency_fund` (`balance`, `goal`, `should_be_by_now`, `balance_a_month_ago`), `savings` (`in_banks`, `card_bills_owed`, `emi_left_this_month`), `investments` (`put_in`, `worth_now`), `budget` (`take_home`, `emi`, `emi_ends` as `YYYY-MM`, `fixed`, `everyday`, `fund`), `big_expenses` (a list of `name`, `amount`, `month`, `state`: `paid` or `planned`). No real numbers belong in this repo: tests and examples use made-up ones.

| Module | Id | What it does |
|---|---|---|
| Screen time | `screen-time` | Counts time per app, uploads the day to the VPS every 5 minutes, and shows today on every device (page and home-screen widget) |
| Daily timers | `daily-timers` | Three daily limits (work, own company, everything else), counted across every device and shown in the status bar and the notifications (below) |
| Limits | `limits` | Daily limits and blocked hours for apps and groups, and each group's websites (items 1–5 and 8 below) |
| Websites | `websites` | Item 6 below |
| Black and white | `black-and-white` | Item 7 below |
| Payment mode | `payment` | While BHIM, GPay, Paytm, iMobile or YONO is open: accessibility, Developer options, USB and wireless debugging off; exact restore after |
| Protection | `protection` | Items 9 and 10 below |
| Helper | `helper` | Pact's own shell-level helper (replaces Shizuku, which BHIM flags as a rooting app) |
| Hotspot | `hotspot` | The Mac's hotspot relay (LAN :8080, ntfy, Bluetooth), moved in from mac-menu-toolkit |
| Calls | `calls` | Records every call by itself, both sides: phone calls and any app that uses call mode (Teams, Slack, WhatsApp). Off by default |
| Instagram to Mac | `mac-alerts` | Sends each Instagram notification to the Mac over Tailscale and clears it on the phone. The Mac (mac-menu-toolkit, Instagram alerts) decides who to alert for. Needs `macAlertUrl` in `pact.local.json` and the Mac's token in `files/macalert/token` (below) |
| Codes to Mac | `code-to-mac` | Copies the one-time code in a new text message to the Mac's clipboard. Same Mac address and token as Instagram to Mac, plus one permission (below) |
| Outbox | `outbox` | Messages an AI drafted on the Mac (Slack, email, Teams): review, edit, redo and send them from the phone. Needs `hubUrl` in `pact.local.json` and the Mac's token in `files/hub/token` (below) |

### Daily timers

The Mac menu bar's three daily timers, on the phone (`timers/`). One runs at a time, following the app in front: Screen time's Work class, its Business bucket, and everything else. Calls and chats with people have no timer.

- **One notification, always there.** It is an Android 16 live update: closed, the running timer is a chip in the status bar with its badge and its seconds counting down; open, it is the card on top, with what's left on all three. The last one never shows seconds. When nothing counts, the timer that ran last shows as paused, with an outlined badge. Past its limit a timer counts up, `+0:12`. Android hides the chip while Pact itself is open. It can't be swiped away once Pact has the exemption below; without it, the card comes back at once. The module's switch takes it off.
- **What counts.** Android's usage events say both what is in front and for how long, the same clock as the uploads, so it goes on in payment mode, when accessibility is off. Other devices come from `/summary`. The Mac also gives its own live seconds at `/remote?only=timers`, asked at unlock and every 5 minutes, and the newer of its two readings counts.
- **From the Mac.** The names, badges and limits are set there. The phone keeps the last answer. No alert on the phone at a limit: the Mac sends one.
- With the screen off or locked it stands still and nothing wakes the phone.

Since Android 14 a swipe dismisses even ongoing notifications. Exempt Pact once, and again after an uninstall. It covers all of Pact's ongoing notifications:

```bash
adb shell appops set app.pact SYSTEM_EXEMPT_FROM_DISMISSIBLE_NOTIFICATIONS allow
```

### Kill switch

The first thing in Settings (the gear), for when a payment app still complains with payment mode on. **Off 5 min**, **Off 20 min** or **Off 1 hour** switches off every accessibility service (Pact's too), Developer options, USB and wireless debugging and the Tailscale VPN, then puts it all back by itself. There is no "off until I turn it on".

- It asks first: the limits in force ("Social · allowed only 11:00 AM – 8:00 PM, 30 min a day"), that it is for payments and things that can't wait, and how often it was used this week.
- With accessibility off nothing is blocked, so it ends at once when an app Pact would block comes to the front, or when Settings opens while the lock is on. A blocked site in a browser is not caught during those minutes.
- The time runs on the boot clock: changing the phone's time doesn't stretch it and a reboot ends it. A foreground service keeps the countdown notification (with **Turn back on now**) and an exact alarm ends it if Pact's process was killed.
- Every use is logged in `files/kill-log.csv`: when, on or off, minutes, and why it ended.

### Helper

Android 16 lets only the system or the adb shell start Wi-Fi tethering. Pact pairs once with the phone's own wireless debugging (`pact-unlock pair`), then starts `app.pact.helper.HelperMain` with `app_process` over that connection: wireless debugging is on for a few seconds and off again. The helper listens on 127.0.0.1:47231, answers only requests with Pact's token, and knows `ping`, `tether on|off`, `rec start|stop|status|discard|mic|trace|caller`, `recorder` and `exit`.

It stops at reboot, when payment mode or the kill switch turns USB debugging off, and on reinstall (the APK path changes, so the old helper exits). Pact starts it again after payment mode, every 5 minutes, and on a hotspot request.

Starts do not need Wi-Fi. The first start over wireless debugging (or `pact-unlock helper` over USB) also opens adbd's plain TCP port 47235, as `adb tcpip 47235` does (not the standard 5555, which mass scanners probe). That port stays open through payment mode and the kill switch until the phone restarts, and Pact starts the helper through 127.0.0.1:47235 with its own adb key, so the hotspot comes on with Wi-Fi off and the phone locked. adbd still asks for key approval on that port, but it listens on every interface, so someone on the same network could raise an "Allow USB debugging?" prompt. With no USB cable in, Pact's accessibility service taps Cancel on that prompt and logs it to `helper.log`; with a cable in it leaves it for you. After a reboot the port is closed until the phone is on Wi-Fi once or `pact-unlock helper` runs over USB.

When the helper can't start or answer (mainly after a reboot, before the port is open), Pact taps the Hotspot tile in Quick Settings with its accessibility service instead: it wakes the screen, allows Quick Settings on the lock screen for those few seconds, taps the tile with a touch gesture, then turns that setting back off. The screen goes off about 10 s later through a briefly shortened screen timeout, which is then restored (Nothing OS breaks the lock-screen action). No unlock needed. A request for the state the hotspot is already in does nothing, so repeat asks don't wake the screen. It does not work during payment mode or the kill switch, which switch accessibility off.

### Calls

An app can't hear the other side of a call, so a small second app records (`recorder/`, with the recording itself in `recording/`) and `calls/CallWatch.kt` starts it when the phone enters call mode. App calls are copied before they reach the earpiece, speaker or Bluetooth, so the output doesn't matter. Android caps that copy at 16 kHz. You are on the left channel and the other side on the right; without headphones the mic also picks up some of the other side.

A notification shows the app and time, with **Stop** and **Discard**. A silent alert says so when a call isn't being recorded or the other side came through silent. Files are `Android/data/app.pact/files/calls/<date>-<App>.m4a`. Uninstalling Pact deletes them. Results are logged in `files/calls.log`, with any stretch when your mic gave nothing: `blocked` is Android silencing the recorder, `silent` is a mic that sent nothing.

**Through payment mode.** The helper is one of adb's processes, so it dies when USB debugging goes off. The recorder app doesn't: Pact's helper starts it once after a reboot with `am instrument`, which makes Android start the process, and it borrows three audio permissions from the shell user for as long as it runs. It has no screen and no internet, and takes orders only from an app signed with the same key. While it isn't ready the helper records instead, and then payment mode and the kill switch save the recording before they end the helper. If either app dies during a call, what was recorded is kept and the rest goes in a second file. It is separate because starting it this way stops the app it belongs to.

**Logs.** `files/calls/logs/<start>.txt` has what happened in each call: who recorded, routes, mutes, who else has the mic, levels every 10 seconds, payment mode, why it ended, and the copy to the Mac. No names or numbers. The Mac gets these too, with a daily copy of `calls.log` and `helper.log`, which also covers calls that weren't recorded.

**Who isn't recorded.** `calls/NotRecorded.kt` keeps a list of names and numbers, added on the module's page from contacts or by typing. A call counts when the whole name or the number matches, or when the call's notification lists that person among several, and only from when they were added. Known at the start, the call isn't recorded at all; found out during it or from the call log afterwards, the recording is deleted before anything is copied. Android isn't told who is in a WhatsApp group, so a group goes on the list by its own name, and a WhatsApp call that is a group or has no name stays on the phone until you sort it.

**Listening.** The Recordings page (`ui/modules/RecordingsScreen.kt`, `calls/CallShelf.kt`, `calls/CallPlayer.kt`) filters by category, groups or a search, plays both sides in both ears, and keeps a comment for each call, which goes to the Mac too. Delete takes a call off the phone for good; the Mac puts its copy in the Trash as soon as it can be reached.

**On the Mac.** `calls/CallSender.kt` copies each recording to mac-menu-toolkit over Tailscale (same address and token as Instagram to Mac), in 48 KB pieces so a dropped connection carries on, checked with SHA-256. The Mac files it under Work, Family, Friends, Other or Unsorted and transcribes it. The phone keeps its copy. Work apps go to Work, and so do contacts with `workNameWord` (in `pact.local.json`) in their name, unless it says "EX" too, and group calls with someone from Work in them. A work call the Mac hasn't taken yet is tried again every 10 minutes, also while the phone sleeps. For anyone else Pact asks once, after the call: **Family**, **Friends** or **Work**; the module's page lists whoever is still unsorted. The caller comes from the call app's notification, or for phone calls from the call log, read by the helper. Names stay in Pact's private files and never go in the log.

Used on real phone calls, WhatsApp, Slack and Teams. Tell the people you call that you record; the law on this differs by place.

Plan and critic notes: [modules-plan.md](modules-plan.md).

### Instagram to Mac

Set `macAlertUrl` to the Mac's Tailscale name, `http://<mac>.<tailnet>.ts.net:47290/instagram` (the name, not the 100.x address: with Tailscale off, a carrier can hand out that range too). Then give the phone the Mac's token, once:

```bash
"$HOME/Applications/Mac menu toolkit.app/Contents/MacOS/MacMenuToolkit" --instagram-token \
  | adb shell "run-as app.pact sh -c 'mkdir -p files/macalert && cat > files/macalert/token && chmod 600 files/macalert/token'"
```

Instagram needs its notification permission. Set its channels to Silent in Settings so nothing buzzes before Pact clears them.

### Codes to Mac

Pact gets each text as it arrives (`CodeReceiver`, so the messages app's notifications can be off), picks out the code (`CodeFinder`) and sends only the code and the sender to `/code` on the Mac. If the Mac can't be reached within about a minute, the code is dropped. Allow it once:

```bash
adb shell pm grant app.pact android.permission.RECEIVE_SMS
```

### Outbox

The phone side of the Mac's Outbox app: the same queue, with the same features. Tabs To review, Sent and Dropped; one row per person with tags to filter by; a page per person with the latest Slack messages and each draft as a card. Edits save a second after typing stops. Tell the AI what to change, Still needed?, Undo, Drop and Back to review all run on the Mac. Slack drafts to one known person go out with Send; the rest are copied, sent by hand, then marked sent.

Set `hubUrl` to the Mac's Tailscale name and port, `http://<mac>.<tailnet>.ts.net:<port>`, no trailing slash. Then put the Mac's token in `files/hub/token` over adb, the same way as for Instagram to Mac. Every request carries it as a bearer token, and goes out only while Tailscale is on: Pact refuses when the phone's active network isn't a VPN, and binds the request to that network.

Privacy and safety:

- Message text, names and the token never touch the phone's storage or the log. The screen keeps them in memory; only the number of drafts waiting is saved, for the home row. The log says "loaded", "send ok" or an http status, nothing more.
- The Outbox screens set `FLAG_SECURE`: no screenshots, and a blank card in recents.
- Copy marks the clip as sensitive, so keyboards don't show it in clipboard history.
- Send asks for the fingerprint or the phone's PIN first (Android 11 or newer, with a screen lock). It then saves the text, checks the Mac kept exactly that, and sends with the SHA-256 of the saved text. The Mac refuses if it differs, and warns first if the conversation moved on or the text looks like it holds a secret.

### Limits and the rest

1. List launcher apps and today’s foreground time
2. Set a per-app daily limit (minutes) and time window
3. Block the app after the limit (AccessibilityService + full-screen cover)
4. App groups with a shared daily limit and time window. A group also has a **Websites** list (youtube.com, netflix.com): those sites close in the browser whenever the group's apps are blocked, by its hours or its limit, with the Websites module on or off.
5. **No way to ask for more time.** A hit limit stays hit until the next day or the window opens.
6. **Blocked websites** — sites on the Websites module's list stay closed all day in Chrome, Brave, Firefox and other common browsers, so a banned app can't be opened in the browser instead. Pact reads the address bar, goes back, and goes home if the site is still there. A browser it doesn't know (not in `SiteBlocker.URL_BAR_IDS`) is not covered.
7. **Black and white** — the screen stays grey, with color during calls using the camera or showing WhatsApp remote video, and in apps switched to "Keep in color" on their page. Instead of switching it off, take **colour for 5 minutes** (the Colour quick-settings tile or the module page). It goes back to grey by itself; its notification counts down and offers +5, +10 and Grey now. Every peek is logged in `files/colour-log.csv` with the app in front.
8. **Time-left pill** — a small "8m left · 12m of 20m" chip at the top of a limited app when it opens and at 10, 5 and 1 minutes left. It fades after 3 seconds; a tap or swipe dismisses it.
9. **Locked settings** — what decides blocking is read-only on the phone: limits, hours, groups and their websites, the blocked-sites list, the payment-app list, and the Limits, Websites and Protection switches. It unlocks only from a computer over USB (below). Black and white, the apps kept in color and the other modules can be changed on the phone at any time.
10. **Can't be uninstalled** — Pact is a device admin, so uninstalling and Force stop fail. Pact closes the Settings pages that would switch it off (its App info, device admin, usage access, notification access and accessibility pages), turns its accessibility service back on as soon as it goes off, keeps automatic date and time on, and turns Wireless debugging off while the lock is on.

Time spent staring at Pact’s lock overlay is not counted as app screen time, and blocked apps are muted while the overlay is up.

## Build

```bash
cd /path/to/pact
./gradlew :recorder:installDebug :app:installDebug
```

Phone must be authorized over ADB. Then grant one permission, once:

```bash
adb shell pm grant app.pact android.permission.WRITE_SECURE_SETTINGS
```

Pact uses it to turn the screen black and white and to switch its accessibility service back on after a reinstall, a force stop or a reboot.

## First run

1. Open **Pact**
2. Grant **Usage access**
3. Enable the **Pact** accessibility service
4. Set limits, windows, and groups (unlock first, below)
5. Switch on the device admin from the Mac: `adb shell dpm set-active-admin app.pact/.enforce.PactAdmin`

## Changing settings

Plug the phone into the Mac with USB debugging on, then:

```bash
tools/pact-unlock        # unlock for 15 minutes (or: tools/pact-unlock 30, max 60)
tools/pact-unlock lock   # lock again now
tools/pact-unlock reset-today          # start today's counted time over at zero
tools/pact-unlock allow-site youtube.com instagram.com   # stop blocking sites in browsers
tools/pact-unlock status               # lock, admin, helper, every module
tools/pact-unlock module limits on      # switch a module
tools/pact-unlock pair                  # pair the helper with wireless debugging (once)
tools/pact-unlock helper                # start the helper over USB, open port 47235
tools/pact-unlock hotspot on            # test the hotspot through the helper
tools/pact-unlock release  # drop the device admin so `adb uninstall app.pact` works
```

To change a limit, the hours, a group or its websites: `tools/pact-unlock`, edit on the phone within those minutes, then `tools/pact-unlock lock` (or let it run out). The unlock is refused unless the phone is plugged in with USB debugging on, and it ends on reboot. A new app or game is blocked only once it is added to a group. `reset-today` and `allow-site` need the same cable and USB debugging but not an unlock. `reset-today` hides today's earlier time from limits and the app screens; the upload to the VPS still reports what really happened.

Pact itself, the default launcher, Settings, phone/dialer, and the permission controller are never blocked so you can recover.

A new agent should read [collector/AGENT.md](collector/AGENT.md) before changing the collectors.

## Mac screen time

Other devices get screen time from [ActivityWatch](https://activitywatch.net/), which is already recording this Mac: frontmost app, idle, and Firefox or Zen tab URLs.

`collector/aw_ship.py` reads that local data, drops the lock screen, and counts a video (YouTube, JioHotstar, Netflix, and the same kind of app) even when you are not typing. Other apps count only while the keyboard or mouse is in use. Each run replaces today's file for this Mac on the toolkit VPS and refreshes the cross-device total.

```bash
cd /path/to/pact
python3 collector/aw_ship.py --dry-run
python3 collector/aw_ship.py
python3 collector/aw_ship.py --install   # every 5 minutes, from ~/Library/Application Support/pact-aw
```

On the VPS:

- `<activityRoot>/<device-id>/<day>.json` — this Mac, including app, window title, and URL
- `<activityRoot>/summary/<day>.json` — sum across every device that has shipped that day

`activityRoot` defaults to `/var/lib/pact/activity`. This machine's real path is `activityRoot` in `pact.local.json`.

YouTube in a browser and the YouTube or JioHotstar apps use the same category name, so a later phone or laptop collector adds to the same total. Chrome and Safari need no browser extension: the window watcher reads the front tab's address. Addresses are uploaded without their query, and paths of local files are not uploaded.

## Mac widget

The **Pact Mac** home-screen widget shows the Mac's battery (level, charging or time left, health and cycles), internet (network and whether it is online), memory (coloured by macOS memory pressure), CPU and temperature, and free disk. The Mac menu bar app sends it to the VPS when something changes and every 5 minutes otherwise; the receiver serves it at `GET /mac` with the phone's token. The phone fetches it every 5 minutes, at unlock and on a tap. A reading over 12 minutes old, or sent as the Mac went to sleep, is drawn grey with "last heard" and the time, so an old battery level never reads as now. Battery colours apply only on battery; plugged in and held is calm.

## Pact widget

The **Pact** home-screen widget shows the Mac and controls it: its network and battery; four gauges in the colours of the menu bar's System tile (CPU load, memory, CPU and GPU temperature: blue, then orange and red as they climb); what the Mac is playing, with its cover, previous, play/pause and next; and the Mac's volume with mute and minus/plus (steps of the Mac's own volume keys). It grows with its size: at 4x2 it is just the remote and the header, a little taller it adds a line of stats, and from 4x3 the gauges replace that line. It needs four columns.

While the home screen is in front, the widget asks the Mac for its numbers every 5 seconds (`/remote?only=mac`) and redraws when one changes, so they keep up with the menu bar. This needs Pact's accessibility service, which knows what is in front. A miss waits a minute before the next try.

Volume and media go straight to the Mac menu bar app over Tailscale, at `/remote` on the same listener and token as the Instagram alerts (`files/macalert/token`). Each answer also carries the Mac's status, so the Mac lines stay fresh. A tap draws its result at once; quick taps build on what was drawn, and an answer to an older tap never moves the volume back. When the Mac does not answer within 1.5 s the controls grey with "Mac not reachable" for a minute. Media is asked for on a tap, at unlock, every 5 minutes, and every 90 seconds while the home screen shows, so media older than 2 minutes is greyed with "as of" and the time. A tap on the track or header asks the Mac again, and so does a tap on the gauges.

The moon at the top right puts the Mac to sleep. Its sheet asks when to wake it: at a time picked on a clock (the next time the clock shows it, so today or tomorrow; it opens on the time last picked), after a while (10 minutes to 2 hours, or a typed length from 1 minute to 7 days), or not at all. The phone sets its own alarm first, then sends the wake time to the Mac, which schedules the wake with macOS. 45 seconds before that time the phone turns its hotspot on (up to three tries) so the Mac finds internet, unless the Mac already answers. The Mac says on Telegram that it is back. If it has not answered 9 minutes after it was due, the phone shows a notification. The hotspot goes through the helper when it is paired, else through the Quick Settings tile, which lights the screen for a moment and needs Pact's accessibility service. Code: `ship/MacSleep.kt` and `widget/MacSleepActivity.kt`; steps are logged in `files/relay.log`.

## Every device on the phone

The screen-time page opens with **All devices**: today's total across the Mac, phone and tablet, split into Work, Personal and Time-pass the way the Mac menu bar sorts them, with the biggest sub-buckets under each (Business, People, Games…) and each device's time. The **Pact screen time** home-screen widget shows the same day: the total on top, then each device, then Work, Personal and Time-pass. Tap a class to open its sub-buckets with today's time; tap it again to close. The rows under the total scroll when they do not all fit. A tap on the total opens the screen-time page. It is black and white on purpose, because the home screen is.

How it gets there:

- The menu bar (mac-menu-toolkit) writes `screen-rules.json` beside `activityRoot` whenever its sorting changes: category -> bucket -> class, names, the time-pass limit. No titles, URLs or durations. The Mac stays the only place that decides.
- The phone receiver answers `GET /summary?day=YYYY-MM-DD` with the same bearer token as uploads: totals per device and class, a week, and the category -> class map.
- Time is sorted by what was open, not by the app (`collector/context.py`, on the Mac): a terminal by its project folder, an Obsidian note by its folder in the vault, a page or file by a telling word in its title or address. So office and personal work in the same terminal, browser or notes app land in different buckets.
- Pact fetches it after each upload and at unlock, and counts its own line from live usage, so the phone part never waits for an upload. Other devices show as of the last fetch.

## Nothing Phone

Pact on the phone uploads today's foreground time every 5 minutes over Tailscale. The cable is not required. Tailscale on the phone has to be connected.

The file is the second device under `activityRoot`, and `summary/<day>.json` adds it to the Mac. WhatsApp, Netflix, Instagram, YouTube, and YouTube Music use the same category names as the Mac. The upload URL and device id come from `pact.local.json` when you build the app.

If Tailscale is down, plug the phone in and run `python3 collector/aw_android.py` once. That reads ActivityWatch over USB. The automatic USB job is not loaded, so it does not replace the phone's own upload.

## Menu bar

`menubar/` shows today's screen time for every device that has shipped a file. The menu bar is the total. Open it for the split by device, by work / entertainment / gaming / communication, and for an hour, app, or device graph. Categories can be changed there. Marks stay on this Mac. The app only reads the VPS.

```bash
cd /path/to/pact/menubar
./build.sh --install
```

That builds `PactScreen.app`, copies it to `~/Applications`, and opens it. `build.sh` also writes `~/Library/Application Support/PactScreen/site.json` from `pact.local.json` when that file exists. The day follows `timezone` there, or the Mac's zone. A work laptop shows up in the same menu once its collector ships a day file.

## Managed Android tablet

The optional tablet build uses Pact as Android 13’s device owner. It turns Wi-Fi and Bluetooth off after five minutes with the screen off. At wake it turns back on only the ones it switched off; a radio that was already off stays off.

NetGuard keeps the always-on VPN slot permanently, and Pact puts it back if anything else takes it. Reports do not use the Tailscale app. Pact runs its own userspace Tailscale node (`tablet/tsship`, built on `tsnet`), so it needs a NetGuard allow rule on Wi-Fi. About once an hour while Wi-Fi is up, it reads ActivityWatch’s local foreground-app bucket and posts to the private receiver through that node only. Unfinished earlier days are sent first. A failed attempt retries after 15 minutes.

| Path | What |
|---|---|
| `app/src/tablet/` | Tablet build type: radio control, NetGuard enforcement, uploads |
| `tablet/tsship/` | Go bridge to `tsnet`, built into `tablet/tsship/build/tsship.aar` |

Build:

```sh
tablet/tsship/build.sh   # needs Go, gomobile and the Android NDK
./gradlew -PpactTabletConfig=/path/to/private.json :app:assembleTablet
```

The private config supplies `uploadUrl` (the receiver’s numeric tailnet IPv4 address) and `phoneHostname`. The node joins the tailnet as `<phoneHostname>-pact`. On first run Pact shows a notification and logs a login link. Approve it, or put a pre-auth key in `files/ship/ts-authkey` before first run. Install over the existing tablet Pact app with the same signing key. The tablet uses its own `files/ship/device-id`, VPS bearer `files/ship/token` and ActivityWatch bearer `files/ship/aw-token`.

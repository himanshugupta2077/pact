# Screen-time collectors — handoff

The Mac collector reads ActivityWatch and replaces that Mac's day on the screen-time host. The phone uploads its own day from Pact. Screen time adds up across devices.

The host does not decide "too much" yet. It only stores the files.

Personal hosts, device ids, SSH, timezone, and paths for this checkout live in `pact.local.json` and `pact.local.md` at the repo root. Both are gitignored. Read them before operating this machine. Do not copy those values into committed files. If the files are missing, the code uses the generic defaults below.

## What ships

| Device | How | ActivityWatch |
|---|---|---|
| This Mac | `collector/aw_ship.py` every 5 min | Local server `http://127.0.0.1:5600`, no API key. Device id comes from ActivityWatch. |
| The phone | Pact on the phone, every 5 min, cable or not | Foreground time from Android usage events. Device id, hostname, and upload URL come from `pact.local.json` at Android build time. An empty device id makes the app generate and store one. |

Day boundary is `timezone` in `pact.local.json`, or the machine's zone when that is empty. Each run **replaces** that device's file for the day.

The phone does not wait for a cable. Pact reads the same usage events it already uses for limits and POSTs today's file every 5 minutes to the upload URL. The receiver listens on the Tailscale address, port 8765, and writes `<activityRoot>/<device-id>/<day>.json`. The bearer token is `~/.config/pact-aw/phone-upload-token` on the Mac that installed it and `files/ship/token` inside the Pact app. Neither file is committed.

`collector/aw_android.py` is the USB fallback. It reads ActivityWatch on the phone, which only serves `127.0.0.1:5600` while its own foreground service is up. The 5-minute USB agent is not loaded; a plugged-in run would replace the phone's file. Use it when the private network is down:

```bash
python3 collector/aw_android.py
```

## Where the files are

SSH target is `ssh` in `pact.local.json` (default `pact@pact-host`). Do not restart the host's main app service. Shipping is an SSH write. The generic activity root is `/var/lib/pact/activity`. `remoteDir` defaults to `/var/lib/pact`.

```
<activityRoot>/<device-id>/<YYYY-MM-DD>.json   # one device, full segments
<activityRoot>/summary/<YYYY-MM-DD>.json       # sum of every device file for that day
```

`summary` is rebuilt by the remote Python in `SUMMARY_SCRIPT` inside `aw_ship.py` after each upload. Category seconds are what a later limit should read. `screen_seconds` is the headline. `engaged_seconds` is the subset with keyboard or mouse activity (Mac only; on Android they are equal).

Schema is `1`. Mac files use `source` `activitywatch`. Phone files uploaded by Pact use `source` `pact`. Segments have `app`, `title`, `url`, `domain`, `category`. Do not commit `~/.config/pact-aw/android-token` or `~/.config/pact-aw/phone-upload-token` (mode `0600`). The Android token is ActivityWatch's local key, used only by the USB fallback. The phone-upload token is what Pact sends to port 8765.

The phone receiver allowlist is `allowedDeviceIds` in `pact.local.json`. `install_phone_ship.py` writes that list to `<remoteDir>/allowed-devices`. With no list, any well-formed device id is accepted.

## What was open (`context.py`, Mac only)

An app name says nothing about the work done in it, so before upload each segment takes the category of what was open. First match wins:

1. An item the user moved by hand (`moved.json`): the side `work`, `business` or `other`.
2. A project folder: `project:<id>`. Terminals as below; an Obsidian note by its folder in the vault (vaults come from Obsidian's own config; two notes with one name: the one changed last); a page opened from a file by the file's folder.
3. A word from `sideWords` in the title or address, on anything else that shows a title: a side. Whole words, any case. Words of 3 letters or fewer count in titles only.
4. The app or site, as before.

A side goes on the end of the category: `site:claude.ai@work`, `app:finder@business`. The Mac menu bar maps it (`splitSide` in mac-menu-toolkit). Video, social and chat apps (`BY_NAME`) take a side only by hand. A video with a side still counts while hands are off.

`~/Library/Application Support/pact-aw/context/moved.json` is `{"<item_key>": "<side>"}`, written by the menu bar app. A key is a hash of the title and the address without its query. `folderProjects` in `pact.local.json` gives a project to folders the projects file doesn't list. Notes, titles, keys and file paths never go in a category.

Terminals: A terminal is used for every kind of work, so `aw_ship.py` re-labels terminal segments (Rex, Ghostty, Terminal, iTerm…) as `project:<id>` before upload. Each run snapshots every Rex tab's working folder (`rex block call -s <session> -b <block> process`) into `~/Library/Application Support/pact-aw/context/rex-tabs.json` (kept 14 days), and indexes Claude Code transcripts (`{"type":"ai-title"}` next to the session's `cwd`) into `claude-titles.json`. Folder -> project uses `projectsFile` (longest path; a folder several projects share takes the folder's name). Then: Codex/Grok "… | folder" titles, a path in the title, `rexSessionProjects` session prefixes, a tab label's leading words, and last, a generic title takes the nearest resolved minute within 10 minutes. Only the id leaves the Mac. Settings are in `pact.local.json` (`projectsFile`, `claudeDirs`, `projectRoots`, `rexSessionProjects`). Editor and password-manager titles (`PRIVATE_TITLE_APPS` in `aw_usage.py`) are blanked before upload.

## Reading it back

`GET /summary?day=YYYY-MM-DD` on the receiver (same bearer token) returns that day across devices, split by class using `<remoteDir>/screen-rules.json`, which the Mac menu bar writes. A category missing from that map counts as Personal and is reported in `unsorted_seconds`. Pact on the phone and its widget read it.

## Small documents (`/life/<name>`)

The receiver also keeps small JSON documents for the phone, with the same token: `POST /life/<name>` replaces one and `GET /life/<name>` reads it back (404 before the first). They live in `<remoteDir>/life/<name>.json`, mode 0600, and what each upload replaced goes to `life/history/<name>/` (the newest 20, then one a day for 90 days). Pact uses `dates` for the important dates and reads `dates-inbox` for dates the Mac wants added. `finance` is the finance cube's snapshot: `life_push.py` (run by `aw_ship.py`) writes it from the file named by `financeFile` in `pact.local.json`, and the phone only reads it. `PACT_LIFE_ROOT` moves the folder.

## Counting rules (`aw_usage.py`)

- One timeline. Overlapping events do not add. The event that started later wins.
- Mac: foreground window ∩ not-afk, except **media** categories count the whole time they are on screen (video with no typing). Media set: `youtube`, `hotstar`, `netflix`, `primevideo`, `disney`, `twitch`, `tiktok`, `spotify`, `video`.
- Android: UsageStats sessions are already foreground time. There is no AFK bucket. Lock UI is dropped (`loginwindow`, `ScreenSaverEngine`, `com.android.systemui`).
- Same category names on purpose: `com.google.android.youtube` and YouTube Music → `youtube`; Netflix, WhatsApp, Instagram, Hotstar, Spotify, GitHub, ChatGPT likewise. Zen on the Mac is a Firefox build; its tabs are in `aw-watcher-web-firefox_*`.
- Browser URLs beat the app name. A terminal title that mentions YouTube stays the terminal.
- A window that knows its own address (Chrome, Safari) uses that; the browser extension fills in for the rest (Zen, Firefox).

## Run

```bash
cd /path/to/pact
python3 -m unittest collector.test_aw_usage collector.test_aw_android collector.test_phone_activity_server collector.test_context
python3 collector/aw_ship.py --dry-run
python3 collector/aw_android.py --dry-run
```

`--install` copies the scripts to `~/Library/Application Support/pact-aw/` and loads a LaunchAgent. It also copies `pact_local.py` and `pact.local.json` there, because LaunchAgents cannot read `~/Documents` (macOS privacy), and their `PATH` does not include `adb`. The phone script looks for `~/Library/Android/sdk/platform-tools/adb`. After editing collectors, run `--install` again or the agents keep the old copy.

| Agent | Log |
|---|---|
| `app.pact.aw-ship` | `~/Library/Logs/pact-aw-ship.log` |
| `app.pact.aw-ship-android` | `~/Library/Logs/pact-aw-ship-android.log` |

The USB phone agent is not loaded. Pact on the phone uploads by itself. `aw_android.py` still opens ActivityWatch if port 5600 is closed, for a manual run while the phone is plugged in.

## Menu bar

`menubar/` is the Mac status-item app (`app.pact.screen`). It SSHs to the host from preferences, or `pact@pact-host` when unset, and runs `menubar/fetch_day.py` on the host. `menubar/build.sh` writes `~/Library/Application Support/PactScreen/site.json` from `pact.local.json` (SSH, activity root, timezone). That script only reads the day files and prints totals, apps, and hour buckets. It does not write, and it does not print window titles or URLs. Do not restart the host's main app service for this.

Bucket marks (work, entertainment, gaming, communication) stay on this Mac in `~/Library/Application Support/PactScreen/rules.json`. The host files are unchanged. A later laptop shows up on its own once a collector ships a device file for the same day.

## Not done

- No "you have used YouTube too much" rule on the host. The menu bar reads the day files and groups them. It does not write a limit back.
- Extra laptops are not collectors until one ships a day file.
- ActivityWatch on the phone still does not push. Pact does, every 5 minutes, when an upload URL was set at build time.
- Brave on the phone has no URLs. The Android web watcher only extracts Chrome, Firefox, Samsung Internet, Opera, and Edge (`WebWatcher.KNOWN_BROWSER_PACKAGES`). Brave time is `app:brave`.
- Pact still enforces limits from local usage. That same usage is what it uploads.

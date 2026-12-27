#!/usr/bin/env python3
"""Receive one phone's screen-time day over Tailscale and store it.

Pact on the phone POSTs today's report here every few minutes. The process
binds the Tailscale address only, so the public droplet IP does not see it.
Tailscale already encrypts the path. A bearer token is the extra check.

GET /summary?day=YYYY-MM-DD returns that day across every device, split into
the classes the Mac menu bar decided (screen-rules.json beside the activity
root, written by the Mac). Pact shows it on the phone and in its widget.

GET /claude returns the Claude Code usage of both accounts (claude-usage.json
beside the rules, written by the Mac's Claude tile) for Pact's Claude widget.

GET /mac returns the Mac's battery, network, memory and the like (mac-status.json
beside the rules, written by the Mac menu bar app) for Pact's Mac widget.

  python3 collector/phone_activity_server.py
"""

from __future__ import annotations

import hmac
import json
import os
import re
import subprocess
import sys
from datetime import date, datetime, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

ROOT = Path(os.environ.get("PACT_ACTIVITY_ROOT", "/var/lib/pact/activity"))
TOKEN_PATH = Path(
    os.environ.get("PACT_PHONE_TOKEN", "/var/lib/pact/phone-upload-token")
)
PORT = int(os.environ.get("PACT_PHONE_PORT", "8765"))
RULES_PATH = Path(
    os.environ.get("PACT_SCREEN_RULES", str(ROOT.parent / "screen-rules.json"))
)
CLAUDE_PATH = Path(
    os.environ.get("PACT_CLAUDE_USAGE", str(ROOT.parent / "claude-usage.json"))
)
MAC_PATH = Path(
    os.environ.get("PACT_MAC_STATUS", str(ROOT.parent / "mac-status.json"))
)
LIFE_ROOT = Path(os.environ.get("PACT_LIFE_ROOT", str(ROOT.parent / "life")))
LIFE_RE = re.compile(r"^/life/([a-z][a-z-]{0,30})$")
LIFE_KEEP_NEWEST = 20
LIFE_KEEP_DAYS = 90
MAX_BYTES = 2_000_000
DEVICE_RE = re.compile(r"^[A-Za-z0-9._:-]{8,80}$")
DAY_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
_UNSET = object()


def allowed_device_ids() -> frozenset[str] | None:
    """None means any well-formed device id. A file or env list restricts it.

    The installer writes allowed-devices from pact.local.json. This module does
    not read that json, so a copy on the host stays free of the repo layout.
    """
    raw = os.environ.get("PACT_ALLOWED_DEVICES", "").strip()
    if raw == "*":
        return None
    if raw:
        return frozenset(part.strip() for part in raw.split(",") if part.strip())
    path = Path(os.environ.get("PACT_ALLOWED_DEVICES_FILE", str(ROOT.parent / "allowed-devices")))
    if not path.is_file():
        return None
    found = [
        line.strip()
        for line in path.read_text(encoding="utf-8").splitlines()
        if line.strip() and not line.startswith("#")
    ]
    return frozenset(found) if found else None


class Rejected(Exception):
    def __init__(self, status: int, message: str) -> None:
        super().__init__(message)
        self.status = status


def load_token(path: Path = TOKEN_PATH) -> str:
    token = path.read_text(encoding="utf-8").strip()
    if len(token) < 16:
        raise SystemExit(f"token in {path} is missing or too short")
    return token


def tailscale_ipv4() -> str:
    done = subprocess.run(
        ["tailscale", "ip", "-4"],
        capture_output=True,
        text=True,
        check=False,
    )
    ip = (done.stdout or "").strip().split()
    if done.returncode != 0 or not ip or not ip[0].startswith("100."):
        raise SystemExit("tailscale ip -4 did not return a Tailscale address")
    return ip[0]


def accept_payload(token: str, authorization: str, raw: bytes, allowed=_UNSET) -> dict:
    expected = "Bearer " + token
    if not hmac.compare_digest(authorization or "", expected):
        raise Rejected(401, "unauthorized")
    if not raw or len(raw) > MAX_BYTES:
        raise Rejected(413, "body is empty or too large")
    try:
        data = json.loads(raw.decode("utf-8"))
    except (UnicodeError, json.JSONDecodeError) as exc:
        raise Rejected(400, "body is not json") from exc
    if not isinstance(data, dict):
        raise Rejected(400, "body is not an object")
    device = str(data.get("device_id") or "")
    day = str(data.get("day") or "")
    allowlist = allowed_device_ids() if allowed is _UNSET else allowed
    if not DEVICE_RE.match(device) or (allowlist is not None and device not in allowlist):
        raise Rejected(403, "unknown device")
    if not DAY_RE.match(day):
        raise Rejected(400, "bad day")
    if data.get("schema") != 1:
        raise Rejected(400, "bad schema")
    try:
        screen = float(data.get("screen_seconds") or 0)
    except (TypeError, ValueError) as exc:
        raise Rejected(400, "bad screen_seconds") from exc
    if screen < 0 or screen > 86400:
        raise Rejected(400, "screen_seconds out of range")
    segments = data.get("segments") or []
    if not isinstance(segments, list) or len(segments) > 8000:
        raise Rejected(400, "too many segments")
    return data


def _add(bucket: dict, key: str, seconds: object) -> None:
    bucket[key] = bucket.get(key, 0.0) + float(seconds or 0)


def _rows(totals: dict, field: str, engaged: dict | None = None) -> list:
    out = []
    for key, seconds in sorted(totals.items(), key=lambda item: (-item[1], item[0])):
        seconds = round(seconds, 1)
        if seconds <= 0:
            continue
        row = {field: key, "seconds": seconds}
        if engaged is not None:
            row["engaged_seconds"] = round(engaged.get(key, 0.0), 1)
        out.append(row)
    return out


def rebuild_summary(root: Path, day: str) -> dict:
    categories: dict[str, float] = {}
    cat_engaged: dict[str, float] = {}
    apps: dict[str, float] = {}
    app_engaged: dict[str, float] = {}
    domains: dict[str, float] = {}
    devices = []
    for path in sorted(root.glob("*/*")):
        if path.parent.name == "summary" or path.suffix != ".json":
            continue
        if path.name != day + ".json":
            continue
        try:
            data = json.loads(path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            continue
        devices.append(
            {
                "device_id": data.get("device_id"),
                "hostname": data.get("hostname"),
                "device_name": data.get("device_name") or data.get("hostname"),
                "platform": data.get("platform"),
                "screen_seconds": round(float(data.get("screen_seconds") or 0), 1),
                "engaged_seconds": round(float(data.get("engaged_seconds") or 0), 1),
                "gathered_at": data.get("gathered_at"),
            }
        )
        for row in data.get("by_category") or []:
            key = str(row.get("category") or "unknown")
            _add(categories, key, row.get("seconds"))
            _add(cat_engaged, key, row.get("engaged_seconds"))
        for row in data.get("by_app") or []:
            key = str(row.get("app") or "unknown")
            _add(apps, key, row.get("seconds"))
            _add(app_engaged, key, row.get("engaged_seconds"))
        for row in data.get("by_domain") or []:
            key = str(row.get("domain") or "")
            if key:
                _add(domains, key, row.get("seconds"))
    by_category = _rows(categories, "category", cat_engaged)
    summary = {
        "day": day,
        "screen_seconds": round(sum(row["seconds"] for row in by_category), 1),
        "engaged_seconds": round(sum(row.get("engaged_seconds", 0) for row in by_category), 1),
        "devices": devices,
        "by_category": by_category,
        "by_app": _rows(apps, "app", app_engaged),
        "by_domain": _rows(domains, "domain"),
    }
    summary_dir = root / "summary"
    summary_dir.mkdir(parents=True, exist_ok=True)
    final = summary_dir / (day + ".json")
    tmp = summary_dir / (day + ".json.tmp")
    tmp.write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    tmp.replace(final)
    return summary


def store_report(data: dict, root: Path = ROOT) -> dict:
    device = str(data["device_id"])
    day = str(data["day"])
    dest = root / device
    dest.mkdir(parents=True, exist_ok=True)
    final = dest / f"{day}.json"
    tmp = dest / f"{day}.json.tmp"
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    tmp.replace(final)
    return rebuild_summary(root, day)


# ---- /life/<name>: small documents the phone keeps a copy of here ----


def _write_private(path: Path, raw: bytes) -> None:
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "wb") as out:
        out.write(raw)


def read_life(name: str, root: Path | None = None) -> bytes | None:
    try:
        return ((root or LIFE_ROOT) / f"{name}.json").read_bytes()
    except OSError:
        return None


def thin_history(folder: Path, now: datetime) -> None:
    """Keeps the newest copies, and before those the last copy of each day for a while."""
    files = sorted(folder.glob("*.json"), reverse=True)
    oldest_day = (now - timedelta(days=LIFE_KEEP_DAYS)).strftime("%Y%m%d")
    days_seen: set[str] = set()
    for index, path in enumerate(files):
        day = path.name[:8]
        if index < LIFE_KEEP_NEWEST:
            days_seen.add(day)
            continue
        if day in days_seen or day < oldest_day:
            path.unlink(missing_ok=True)
        days_seen.add(day)


def store_life(name: str, raw: bytes, root: Path | None = None, now: datetime | None = None) -> bool:
    """Replaces the document and keeps what it replaced. False when nothing changed."""
    try:
        json.loads(raw.decode("utf-8"))
    except (UnicodeError, json.JSONDecodeError) as exc:
        raise Rejected(400, "the body is not JSON") from exc
    folder = root or LIFE_ROOT
    folder.mkdir(parents=True, exist_ok=True, mode=0o700)
    old = read_life(name, folder)
    if old == raw:
        return False
    when = now or datetime.now()
    if old is not None:
        history = folder / "history" / name
        history.mkdir(parents=True, exist_ok=True, mode=0o700)
        _write_private(history / (when.strftime("%Y%m%dT%H%M%S%f") + ".json"), old)
        thin_history(history, when)
    tmp = folder / f"{name}.json.tmp"
    _write_private(tmp, raw)
    tmp.replace(folder / f"{name}.json")
    return True


# ---- GET /summary: one day across devices, split by class ----

DEFAULT_CLASSES = [
    {"id": "work", "name": "Work"},
    {"id": "personal", "name": "Personal"},
    {"id": "time-pass", "name": "Time-pass"},
]
FALLBACK_CLASS = "personal"
WEEK_DAYS = 7
TOP_ROWS = 8
_day_cache: dict[str, tuple[float, dict]] = {}


def authorized(token: str, authorization: str) -> bool:
    return hmac.compare_digest(authorization or "", "Bearer " + token)


def load_rules(path: Path = RULES_PATH) -> dict:
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError):
        return {}
    return data if isinstance(data, dict) else {}


def claude_usage(path: Path | None = None) -> dict:
    """What the Mac last published, or no accounts before its first send."""
    data = load_rules(path or CLAUDE_PATH)
    if not isinstance(data.get("accounts"), list):
        return {"schema": 1, "accounts": []}
    return data


def mac_status(path: Path | None = None) -> dict:
    """What the Mac last published, or an empty status before its first send."""
    data = load_rules(path or MAC_PATH)
    if not isinstance(data.get("published_at"), str):
        return {"schema": 1}
    return data


def _seconds(value: object) -> float:
    try:
        number = float(value or 0)
    except (TypeError, ValueError):
        return 0.0
    return number if number > 0 else 0.0


def read_day(path: Path) -> dict | None:
    """The parts of one device day the summary needs, cached until the file changes."""
    try:
        mtime = path.stat().st_mtime
    except OSError:
        return None
    hit = _day_cache.get(str(path))
    if hit and hit[0] == mtime:
        return hit[1]
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, UnicodeError, json.JSONDecodeError):
        return None
    if not isinstance(data, dict):
        return None
    slim = {
        key: data.get(key)
        for key in ("device_id", "hostname", "device_name", "platform", "gathered_at")
    }
    slim["screen_seconds"] = _seconds(data.get("screen_seconds"))
    slim["by_category"] = [
        (str(row.get("category") or "unknown"), _seconds(row.get("seconds")))
        for row in data.get("by_category") or []
        if isinstance(row, dict)
    ]
    _day_cache[str(path)] = (mtime, slim)
    return slim


def device_days(root: Path, day: str) -> list[dict]:
    out = []
    for folder in sorted(root.iterdir()) if root.is_dir() else []:
        if not folder.is_dir() or folder.name == "summary":
            continue
        data = read_day(folder / f"{day}.json")
        if data is not None:
            out.append(data)
    return out


class Classifier:
    """Looks a category up in the map the Mac published. Unknown counts as Personal."""

    def __init__(self, rules: dict) -> None:
        classes = [
            {"id": str(c.get("id")), "name": str(c.get("name") or c.get("id"))}
            for c in rules.get("classes") or []
            if isinstance(c, dict) and c.get("id")
        ]
        self.classes = classes or [dict(c) for c in DEFAULT_CLASSES]
        self.class_ids = {c["id"] for c in self.classes}
        self.fallback = FALLBACK_CLASS if FALLBACK_CLASS in self.class_ids else self.classes[0]["id"]
        self.bucket_class = {
            str(b.get("id")): str(b.get("class"))
            for b in rules.get("buckets") or []
            if isinstance(b, dict) and b.get("id") and b.get("class") in self.class_ids
        }
        self.bucket_name = {
            str(b.get("id")): str(b.get("name") or b.get("id"))
            for b in rules.get("buckets") or []
            if isinstance(b, dict) and str(b.get("id")) in self.bucket_class
        }
        categories = rules.get("categories")
        self.categories = categories if isinstance(categories, dict) else {}
        names = rules.get("names")
        self.names = names if isinstance(names, dict) else {}

    def class_of(self, category: str) -> tuple[str, bool]:
        """(class id, whether the Mac had sorted it)."""
        target = self.categories.get(category)
        if not isinstance(target, str):
            return self.fallback, False
        if target in self.class_ids:
            return target, True
        found = self.bucket_class.get(target)
        return (found, True) if found else (self.fallback, False)

    def bucket_of(self, category: str) -> str:
        """The bucket id, or the class id when the category sits on a class directly."""
        target = self.categories.get(category)
        if isinstance(target, str) and (target in self.bucket_class or target in self.class_ids):
            return target
        return self.fallback

    def bucket_meta(self) -> list[dict]:
        names = {c["id"]: c["name"] for c in self.classes}
        rows = [{"id": b, "name": n, "class": self.bucket_class[b]} for b, n in self.bucket_name.items()]
        # Time sorted onto a class itself shows as that class's general line.
        rows += [{"id": c["id"], "name": names[c["id"]], "class": c["id"]} for c in self.classes]
        return rows

    def name_of(self, category: str) -> str:
        name = self.names.get(category)
        if isinstance(name, str) and name.strip():
            return name.strip()
        bare = category.split(":", 1)[1] if ":" in category else category
        if category.startswith("site:"):
            return bare
        words = bare.replace("-", " ").strip()
        return words[:1].upper() + words[1:] if words else category


def device_label(data: dict, labels: dict) -> str:
    device = str(data.get("device_id") or "")
    custom = labels.get(device) if isinstance(labels, dict) else None
    if isinstance(custom, str) and custom.strip():
        return custom.strip()[:24]
    platform = str(data.get("platform") or "").lower()
    host = str(data.get("hostname") or "").lower()
    if platform == "macos":
        return "Mac"
    if "tab" in host or "pad" in host:
        return "Tablet"
    if platform == "android":
        return "Phone"
    return str(data.get("device_name") or data.get("hostname") or "Device")[:24]


def _shift(day: str, delta: int) -> str:
    return (date.fromisoformat(day) + timedelta(days=delta)).isoformat()


def build_view(root: Path, day: str, rules: dict) -> dict:
    sorter = Classifier(rules)
    labels = rules.get("device_labels") or {}
    devices = []
    class_totals = {c["id"]: 0.0 for c in sorter.classes}
    unsorted = 0.0
    categories: dict[str, float] = {}
    bucket_totals: dict[str, float] = {}
    for data in device_days(root, day):
        per_class = {c["id"]: 0.0 for c in sorter.classes}
        per_bucket: dict[str, float] = {}
        for category, seconds in data["by_category"]:
            klass, known = sorter.class_of(category)
            per_class[klass] += seconds
            bucket = sorter.bucket_of(category)
            per_bucket[bucket] = per_bucket.get(bucket, 0.0) + seconds
            bucket_totals[bucket] = bucket_totals.get(bucket, 0.0) + seconds
            class_totals[klass] += seconds
            categories[category] = categories.get(category, 0.0) + seconds
            if not known:
                unsorted += seconds
        devices.append(
            {
                "id": data.get("device_id"),
                "label": device_label(data, labels),
                "name": data.get("device_name") or data.get("hostname"),
                "platform": data.get("platform"),
                "seconds": round(data["screen_seconds"], 1),
                "updated_at": data.get("gathered_at"),
                "classes": {key: round(value, 1) for key, value in per_class.items()},
                "buckets": {key: round(value, 1) for key, value in per_bucket.items()},
            }
        )
    devices.sort(key=lambda d: (-d["seconds"], d["label"]))
    top = sorted(categories.items(), key=lambda item: (-item[1], item[0]))[:TOP_ROWS]

    week = []
    for offset in range(WEEK_DAYS - 1, -1, -1):
        one = _shift(day, -offset)
        totals = {c["id"]: 0.0 for c in sorter.classes}
        for data in device_days(root, one):
            for category, seconds in data["by_category"]:
                totals[sorter.class_of(category)[0]] += seconds
        week.append(
            {
                "day": one,
                "seconds": round(sum(totals.values()), 1),
                "classes": {key: round(value, 1) for key, value in totals.items()},
            }
        )

    def minutes(key: str, default: int) -> int:
        try:
            value = int(rules.get(key) or default)
        except (TypeError, ValueError):
            value = default
        return max(1, value)

    return {
        "schema": 1,
        "day": day,
        "generated_at": datetime.now().astimezone().isoformat(timespec="seconds"),
        "rules_published_at": rules.get("published_at"),
        "screen_seconds": round(sum(class_totals.values()), 1),
        "unsorted_seconds": round(unsorted, 1),
        "time_pass_class": "time-pass" if "time-pass" in sorter.class_ids else None,
        "time_pass_limit_seconds": minutes("time_pass_limit_minutes", 60) * 60,
        "screen_cap_seconds": minutes("screen_cap_minutes", 480) * 60,
        "classes": [
            {"id": c["id"], "name": c["name"], "seconds": round(class_totals[c["id"]], 1)}
            for c in sorter.classes
        ],
        "devices": devices,
        "top": [
            {
                "category": category,
                "name": sorter.name_of(category),
                "class": sorter.class_of(category)[0],
                "seconds": round(seconds, 1),
            }
            for category, seconds in top
        ],
        "week": week,
        "buckets": [
            dict(meta, seconds=round(bucket_totals.get(meta["id"], 0.0), 1))
            for meta in sorter.bucket_meta()
        ],
        "category_buckets": {
            category: sorter.bucket_of(category)
            for category in sorted(sorter.categories)
            if sorter.class_of(category)[1]
        },
        # So the phone can sort its own live time without waiting for an upload.
        "category_classes": {
            category: sorter.class_of(category)[0]
            for category in sorted(sorter.categories)
            if sorter.class_of(category)[1]
        },
    }


def make_handler(token: str):
    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def do_GET(self) -> None:  # noqa: N802
            parts = urlsplit(self.path)
            if parts.path == "/health":
                self._send(200, b"ok\n")
                return
            life = LIFE_RE.match(parts.path)
            if parts.path not in ("/summary", "/claude", "/mac") and not life:
                self._send(404, b"not found\n")
                return
            if not authorized(token, self.headers.get("Authorization") or ""):
                self._send(401, b"unauthorized\n")
                return
            if life:
                kept = read_life(life.group(1))
                if kept is None:
                    self._send(404, b"nothing kept\n")
                else:
                    self._send(200, kept, "application/json")
                return
            if parts.path in ("/claude", "/mac"):
                data = claude_usage() if parts.path == "/claude" else mac_status()
                body = json.dumps(data, ensure_ascii=False).encode("utf-8")
                self._send(200, body, "application/json")
                return
            day = (parse_qs(parts.query).get("day") or [""])[0]
            if not DAY_RE.match(day):
                self._send(400, b"bad day\n")
                return
            try:
                view = build_view(ROOT, day, load_rules())
            except (OSError, ValueError):
                self._send(500, b"summary failed\n")
                return
            body = json.dumps(view, ensure_ascii=False).encode("utf-8")
            self._send(200, body, "application/json")

        def do_POST(self) -> None:  # noqa: N802
            path = self.path.split("?", 1)[0]
            life = LIFE_RE.match(path)
            if path != "/activity" and not life:
                self._send(404, b"not found\n")
                return
            try:
                length = int(self.headers.get("Content-Length") or "0")
            except ValueError:
                self._send(400, b"bad length\n")
                return
            if length <= 0 or length > MAX_BYTES:
                self._send(413, b"body is empty or too large\n")
                return
            raw = self.rfile.read(length)
            if life:
                if not authorized(token, self.headers.get("Authorization") or ""):
                    self._send(401, b"unauthorized\n")
                    return
                try:
                    changed = store_life(life.group(1), raw)
                except Rejected as exc:
                    self._send(exc.status, (str(exc) + "\n").encode("utf-8"))
                    return
                except OSError:
                    self._send(500, b"store failed\n")
                    return
                self._send(200, json.dumps({"ok": True, "changed": changed}).encode("utf-8"), "application/json")
                return
            try:
                data = accept_payload(token, self.headers.get("Authorization") or "", raw)
                summary = store_report(data)
            except Rejected as exc:
                self._send(exc.status, (str(exc) + "\n").encode("utf-8"))
                return
            except OSError:
                self._send(500, b"store failed\n")
                return
            body = json.dumps(
                {
                    "ok": True,
                    "day": data["day"],
                    "screen_seconds": data.get("screen_seconds"),
                    "devices": len(summary.get("devices") or []),
                }
            ).encode("utf-8")
            self._send(200, body, "application/json")

        def _send(self, status: int, body: bytes, content_type: str = "text/plain") -> None:
            self.send_response(status)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def log_message(self, fmt: str, *args) -> None:
            sys.stderr.write("%s %s\n" % (self.address_string(), fmt % args))

    return Handler


def serve(host: str, port: int, token: str) -> None:
    pid_path = ROOT.parent / "phone-activity-server.pid"
    pid_path.write_text(str(os.getpid()) + "\n", encoding="utf-8")
    httpd = ThreadingHTTPServer((host, port), make_handler(token))
    sys.stderr.write(f"phone activity listening on {host}:{port}\n")
    httpd.serve_forever()


def main() -> int:
    token = load_token()
    host = os.environ.get("PACT_PHONE_BIND") or tailscale_ipv4()
    serve(host, PORT, token)
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except KeyboardInterrupt:
        raise SystemExit(130)

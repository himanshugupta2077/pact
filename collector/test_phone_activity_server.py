"""Checks for the phone upload receiver. No network, no VPS."""

from __future__ import annotations

import json
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import phone_activity_server as server

TOKEN = "a" * 24
DEVICE = "device-phone-1111"
ALLOWED = frozenset({DEVICE})


def payload(**extra) -> bytes:
    body = {
        "schema": 1,
        "device_id": DEVICE,
        "day": "2026-09-26",
        "screen_seconds": 90,
        "segments": [],
    }
    body.update(extra)
    return json.dumps(body).encode("utf-8")


class AcceptTests(unittest.TestCase):
    def test_accepts_this_phone(self):
        data = server.accept_payload(TOKEN, "Bearer " + TOKEN, payload(), ALLOWED)
        self.assertEqual(data["device_id"], DEVICE)

    def test_rejects_a_bad_token(self):
        with self.assertRaises(server.Rejected) as caught:
            server.accept_payload(TOKEN, "Bearer no", payload(), ALLOWED)
        self.assertEqual(caught.exception.status, 401)

    def test_rejects_a_device_off_the_allowlist(self):
        raw = payload(device_id="device-other-2222")
        with self.assertRaises(server.Rejected) as caught:
            server.accept_payload(TOKEN, "Bearer " + TOKEN, raw, ALLOWED)
        self.assertEqual(caught.exception.status, 403)

    def test_allows_any_well_formed_device_when_unrestricted(self):
        raw = payload(device_id="device-other-2222")
        data = server.accept_payload(TOKEN, "Bearer " + TOKEN, raw, None)
        self.assertEqual(data["device_id"], "device-other-2222")

    def test_rejects_more_than_a_day(self):
        with self.assertRaises(server.Rejected):
            server.accept_payload(TOKEN, "Bearer " + TOKEN, payload(screen_seconds=90000))


class StoreTests(unittest.TestCase):
    def test_writes_the_day_and_summary(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            data = json.loads(payload())
            data["by_category"] = [{"category": "whatsapp", "seconds": 90, "engaged_seconds": 90}]
            summary = server.store_report(data, root)
            stored = json.loads((root / DEVICE / "2026-09-26.json").read_text())
            self.assertEqual(stored["screen_seconds"], 90)
            self.assertEqual(summary["screen_seconds"], 90)
            self.assertTrue((root / "summary" / "2026-09-26.json").is_file())


def write_day(root: Path, device: str, day: str, platform: str, host: str, rows: dict) -> None:
    folder = root / device
    folder.mkdir(parents=True, exist_ok=True)
    body = {
        "schema": 1,
        "device_id": device,
        "hostname": host,
        "device_name": host,
        "platform": platform,
        "day": day,
        "gathered_at": day + "T12:00:00+05:30",
        "screen_seconds": sum(rows.values()),
        "by_category": [{"category": key, "seconds": value} for key, value in rows.items()],
    }
    (folder / f"{day}.json").write_text(json.dumps(body))


RULES = {
    "published_at": "2026-12-06T10:00:00+05:30",
    "classes": [
        {"id": "work", "name": "Work"},
        {"id": "personal", "name": "Personal"},
        {"id": "time-pass", "name": "Time-pass"},
    ],
    "buckets": [
        {"id": "gaming", "name": "Gaming", "class": "time-pass"},
        {"id": "communication", "name": "People", "class": "personal"},
    ],
    "categories": {"app:rex": "work", "app:brawl-stars": "gaming", "whatsapp": "communication"},
    "names": {"app:rex": "Rex"},
    "time_pass_limit_minutes": 45,
}


class SummaryTests(unittest.TestCase):
    def test_splits_every_device_by_class(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_day(root, "mac-device-0001", "2026-12-06", "macos", "air.local", {"app:rex": 3600, "whatsapp": 600})
            write_day(root, "phone-device-01", "2026-12-06", "android", "nothing_phone_2", {"app:brawl-stars": 1200, "app:pckt": 300})
            write_day(root, "tab-device-0001", "2026-12-05", "android", "moto-tab-g62", {"app:readest": 900})
            view = server.build_view(root, "2026-12-06", RULES)
        classes = {c["id"]: c["seconds"] for c in view["classes"]}
        self.assertEqual(classes, {"work": 3600, "personal": 900, "time-pass": 1200})
        self.assertEqual(view["screen_seconds"], 5700)
        self.assertEqual(view["unsorted_seconds"], 300)
        self.assertEqual([d["label"] for d in view["devices"]], ["Mac", "Phone"])
        self.assertEqual(view["devices"][1]["classes"]["time-pass"], 1200)
        self.assertEqual(view["time_pass_limit_seconds"], 45 * 60)
        self.assertEqual(view["top"][0], {"category": "app:rex", "name": "Rex", "class": "work", "seconds": 3600})
        self.assertEqual(view["top"][-1]["name"], "Pckt")
        self.assertEqual([w["day"] for w in view["week"]][-2:], ["2026-12-05", "2026-12-06"])
        self.assertEqual(view["week"][-2]["classes"]["personal"], 900)
        buckets = {b["id"]: b["seconds"] for b in view["buckets"]}
        self.assertEqual((buckets["gaming"], buckets["communication"], buckets["work"], buckets["personal"]), (1200, 600, 3600, 300))
        self.assertEqual(view["devices"][1]["buckets"], {"gaming": 1200, "personal": 300})
        self.assertEqual(view["category_buckets"]["app:brawl-stars"], "gaming")
        self.assertEqual(
            view["category_classes"],
            {"app:brawl-stars": "time-pass", "app:rex": "work", "whatsapp": "personal"},
        )

    def test_works_before_the_mac_publishes_rules(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_day(root, "phone-device-01", "2026-12-06", "android", "nothing_phone_2", {"whatsapp": 60})
            view = server.build_view(root, "2026-12-06", {})
        self.assertEqual([c["id"] for c in view["classes"]], ["work", "personal", "time-pass"])
        self.assertEqual(view["classes"][1]["seconds"], 60)
        self.assertEqual(view["unsorted_seconds"], 60)

    def test_rereads_a_changed_day_file(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_day(root, "phone-device-01", "2026-12-06", "android", "p", {"whatsapp": 60})
            first = server.build_view(root, "2026-12-06", RULES)["screen_seconds"]
            path = root / "phone-device-01" / "2026-12-06.json"
            write_day(root, "phone-device-01", "2026-12-06", "android", "p", {"whatsapp": 120})
            import os
            os.utime(path, (path.stat().st_atime, path.stat().st_mtime + 5))
            second = server.build_view(root, "2026-12-06", RULES)["screen_seconds"]
        self.assertEqual((first, second), (60, 120))

    def test_summary_needs_the_token(self):
        self.assertTrue(server.authorized(TOKEN, "Bearer " + TOKEN))
        self.assertFalse(server.authorized(TOKEN, ""))
        self.assertFalse(server.authorized(TOKEN, "Bearer " + "b" * 24))

    def test_claude_usage_is_what_the_mac_published(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "claude-usage.json"
            self.assertEqual(server.claude_usage(path), {"schema": 1, "accounts": []})
            path.write_text("not json", encoding="utf-8")
            self.assertEqual(server.claude_usage(path)["accounts"], [])
            sent = {"schema": 1, "accounts": [{"name": "clw", "session": {"percent": 40}}]}
            path.write_text(json.dumps(sent), encoding="utf-8")
            self.assertEqual(server.claude_usage(path), sent)

    def test_mac_status_is_what_the_mac_published(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / "mac-status.json"
            self.assertEqual(server.mac_status(path), {"schema": 1})
            path.write_text("not json", encoding="utf-8")
            self.assertEqual(server.mac_status(path), {"schema": 1})
            sent = {"schema": 1, "published_at": "2026-12-20T10:00:00Z", "battery": {"percent": 44}}
            path.write_text(json.dumps(sent), encoding="utf-8")
            self.assertEqual(server.mac_status(path), sent)


class LifeTests(unittest.TestCase):
    """The phone's copy of small documents (important dates)."""

    def test_keeps_the_document_and_what_it_replaced(self):
        from datetime import datetime

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            self.assertIsNone(server.read_life("dates", root))
            first, second = b'[{"id": "a"}]', b'[{"id": "a"}, {"id": "b"}]'
            self.assertTrue(server.store_life("dates", first, root, datetime(2026, 1, 5, 9, 0)))
            self.assertFalse(server.store_life("dates", first, root, datetime(2026, 1, 5, 9, 1)), "the same again changes nothing")
            self.assertTrue(server.store_life("dates", second, root, datetime(2026, 1, 5, 9, 2)))
            self.assertEqual(server.read_life("dates", root), second)
            history = sorted((root / "history" / "dates").iterdir())
            self.assertEqual([p.read_bytes() for p in history], [first])
            self.assertEqual((root / "dates.json").stat().st_mode & 0o777, 0o600)

    def test_history_thins_to_one_a_day_and_ends(self):
        from datetime import datetime, timedelta

        with tempfile.TemporaryDirectory() as tmp:
            folder = Path(tmp)
            start = datetime(2026, 1, 1, 8, 0)
            # 40 days, three copies a day.
            for day in range(40):
                for hour in range(3):
                    stamp = (start + timedelta(days=day, hours=hour)).strftime("%Y%m%dT%H%M%S%f")
                    (folder / f"{stamp}.json").write_text("[]")
            now = start + timedelta(days=40)
            server.thin_history(folder, now)
            names = sorted(p.name for p in folder.iterdir())
            newest = names[-server.LIFE_KEEP_NEWEST:]
            self.assertEqual(len({n[:8] for n in newest}), 7, "the newest 20 cover the last 7 days")
            older = names[:-server.LIFE_KEEP_NEWEST]
            self.assertEqual(len(older), len({n[:8] for n in older}), "before that, one a day")
            self.assertTrue(all(n[9:11] == "10" for n in older), "and it is that day's last copy")
            server.thin_history(folder, now + timedelta(days=server.LIFE_KEEP_DAYS + 40))
            self.assertEqual(len(list(folder.iterdir())), server.LIFE_KEEP_NEWEST, "old days go, the newest stay")

    def test_only_json_under_a_plain_name(self):
        with tempfile.TemporaryDirectory() as tmp:
            with self.assertRaises(server.Rejected) as caught:
                server.store_life("dates", b"not json", Path(tmp))
            self.assertEqual(caught.exception.status, 400)
        self.assertTrue(server.LIFE_RE.match("/life/dates-inbox"))
        for bad in ("/life/", "/life/../token", "/life/Dates", "/life/a/b", "/lifedates"):
            self.assertIsNone(server.LIFE_RE.match(bad), bad)


if __name__ == "__main__":
    unittest.main()

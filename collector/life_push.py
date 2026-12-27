#!/usr/bin/env python3
"""Put the finance snapshot on the server, where the phone's finance cube reads it.

The numbers live in one private file on this Mac, named by financeFile in
pact.local.json. It is either a JSON file, or a Markdown note with a fenced
json block under the heading named by financeHeading (default "Dashboard
numbers"). This sends that block to /life/finance, and only when it changed.

aw_ship.py runs it every 5 minutes. By hand:

  python3 collector/life_push.py            # send if it changed
  python3 collector/life_push.py --force    # send anyway
  python3 collector/life_push.py --dry-run  # say what would be sent

Nothing here prints an amount: the log names the parts and the date only.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import urllib.error
import urllib.request
from pathlib import Path

import pact_local

NAME = "finance"
DEFAULT_HEADING = "Dashboard numbers"
STATE_DIR = Path.home() / ".config" / "pact-aw"
TOKEN_PATH = STATE_DIR / "phone-upload-token"
SENT_PATH = STATE_DIR / f"life-{NAME}.sha256"
FENCE = re.compile(r"^```json\s*\n(.*?)^```", re.DOTALL | re.MULTILINE)


def snapshot(text: str, heading: str = DEFAULT_HEADING) -> dict | None:
    """The numbers in [text]: the file itself when it is JSON, else the first
    json block under [heading], up to the next heading of the same or a higher
    level. None when there is none or it does not read as an object."""
    try:
        whole = json.loads(text)
    except json.JSONDecodeError:
        whole = None
    if isinstance(whole, dict):
        return whole
    start = re.search(rf"^(#+)\s+{re.escape(heading)}\s*$", text, re.MULTILINE)
    if not start:
        return None
    rest = text[start.end():]
    level = len(start.group(1))
    after = re.search(rf"^#{{1,{level}}}\s", rest, re.MULTILINE)
    block = FENCE.search(rest[: after.start()] if after else rest)
    if not block:
        return None
    try:
        found = json.loads(block.group(1))
    except json.JSONDecodeError:
        return None
    return found if isinstance(found, dict) else None


def life_url(name: str = NAME) -> str:
    upload = pact_local.text("uploadUrl")
    if not upload.rstrip("/").endswith("/activity"):
        return ""
    return upload.rstrip("/")[: -len("/activity")] + f"/life/{name}"


def describe(numbers: dict) -> str:
    parts = sorted(k for k in numbers if k != "as_of")
    return f"{len(parts)} parts ({', '.join(parts)}), as of {numbers.get('as_of', 'no date')}"


def push(force: bool = False, dry_run: bool = False) -> str:
    """One line on what happened; empty when there is nothing set up to send."""
    source = pact_local.text("financeFile")
    if not source:
        return ""
    path = Path(source).expanduser()
    if not path.is_file():
        return f"finance: {path.name} is not there"
    numbers = snapshot(path.read_text(encoding="utf-8"), pact_local.text("financeHeading", DEFAULT_HEADING))
    if numbers is None:
        return f"finance: no numbers found in {path.name}"
    body = json.dumps(numbers, ensure_ascii=False, sort_keys=True).encode("utf-8")
    digest = hashlib.sha256(body).hexdigest()
    if not force and SENT_PATH.is_file() and SENT_PATH.read_text(encoding="utf-8").strip() == digest:
        return ""
    if dry_run:
        return f"finance: would send {describe(numbers)}"
    url = life_url()
    if not url or not TOKEN_PATH.is_file():
        return "finance: no server or token set"
    request = urllib.request.Request(
        url,
        data=body,
        method="POST",
        headers={"Authorization": "Bearer " + TOKEN_PATH.read_text(encoding="utf-8").strip(), "Content-Type": "application/json"},
    )
    try:
        with urllib.request.urlopen(request, timeout=20) as response:
            status = response.status
    except urllib.error.HTTPError as error:
        return f"finance: server said {error.code}"
    except OSError as error:
        return f"finance: server not reached ({error.__class__.__name__})"
    if not 200 <= status < 300:
        return f"finance: server said {status}"
    STATE_DIR.mkdir(parents=True, exist_ok=True)
    SENT_PATH.write_text(digest + "\n", encoding="utf-8")
    return f"finance: sent {describe(numbers)}"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Send the finance snapshot to the server the phone reads")
    parser.add_argument("--force", action="store_true", help="Send even when nothing changed")
    parser.add_argument("--dry-run", action="store_true", help="Say what would be sent and send nothing")
    args = parser.parse_args(argv)
    print(push(force=args.force, dry_run=args.dry_run) or "finance: nothing new to send")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

"""What a minute on the Mac was about, worked out on the Mac at collection time.

A terminal, a browser or a notes app is used for every kind of work, so its name says
nothing. What is open in it does.

Terminals take the project whose folder the program runs in. Signals, strongest first:

1. Rex: each run snapshots every tab's label and the working folder of its program
   (`rex block call ... process`) and keeps them, so a tab closed earlier still resolves.
   ActivityWatch titles Rex windows "<tab> - <session>".
2. Claude Code titles the window with the session's ai-title, or the name the chat was
   given (custom-title); its transcript stores both next to the folder it ran in.
3. Codex and Grok titles end in "| <folder>"; a shell title shows its path.
4. A Rex session named like a configured prefix (say "pl-...") belongs to that project.
5. A generic title ("Claude Code", blank) takes the nearest resolved terminal minute
   within 10 minutes.

A note in Obsidian and a page opened from a file take the project whose folder they are in.

Everything else that shows a title (pages, documents, terminals in no project) takes a
side, work or business, from a telling word in the title or address: a company's name, a
colleague's, a tool only used there. Without one it counts by its app or site.

What the user moved by hand beats all of this. The menu bar app keeps those in moved.json
beside this module's other state; here they are only read. A side goes on the end of the
category, `site:claude.ai@work`.

Only the category leaves the Mac. Transcripts, folders, notes and tab names stay here.
Private paths come from pact.local.json:

  "projectsFile":  a JSON list of {"id", "path"} (or {"projects": [...]})
  "claudeDirs":    Claude config folders that hold projects/*.jsonl
  "projectRoots":  folders whose direct children are projects when no entry matches
  "rexSessionProjects": {"<session prefix>": "<project id>"}
  "folderProjects": {"<folder>": "<project id>"}, for folders the projects file doesn't list
  "sideWords": {"business": ["<word>", ...], "work": [...]}, the first side with a match wins
"""

from __future__ import annotations

import hashlib
import json
import os
import re
import shutil
import subprocess
import time
from pathlib import Path
from typing import Iterable
from urllib.parse import unquote, urlparse

TERMINAL_APPS = frozenset({
    "rex", "ghostty", "terminal", "iterm2", "iterm", "warp", "alacritty", "kitty", "wezterm",
})
# Claude Code prefixes its title with a status glyph.
_GLYPH = re.compile(r"^[✳✻✽✶✢◐-◓⠀-⣿·*]+\s*")
GENERIC_TITLES = frozenset({"", "claude code", "claude", "codex", "grok", "zsh", "bash", "fish", "shell", "-zsh"})
INHERIT_SECONDS = 600.0
KEEP_TABS_DAYS = 14
REX_APP = "/Applications/Rex.app/Contents/Helpers/Rex Server.rex/Contents/MacOS/rex"
# Raised when the title index reads more from a transcript, so unchanged ones are read again.
TITLES_VERSION = 2
SIDES = ("work", "business", "other")
# These are what they are, whatever is open in them: video, music, social, games, and the
# apps for talking to people.
BY_NAME = frozenset({
    "youtube", "hotstar", "netflix", "primevideo", "disney", "twitch", "tiktok", "spotify", "video",
    "instagram", "facebook", "reddit", "twitter", "whatsapp", "discord",
    "app:slack", "app:microsoft-teams", "app:microsoft-outlook", "app:zoom-us", "app:facetime",
    "app:messages", "app:phone", "app:telegram", "app:signal", "app:steam", "app:spotify", "app:music",
    "app:system-settings", "app:usernotificationcenter", "app:bitwarden", "app:unknown",
})
OBSIDIAN_CONFIG = Path.home() / "Library" / "Application Support" / "obsidian" / "obsidian.json"
_OBSIDIAN = re.compile(r"^(?P<note>.+) - (?P<vault>.+?) - Obsidian(?: v?[\d.]+)?$")
# Browsers put these around a page's own title, and they come and go while it is open.
_NOISE = re.compile(r"^(?:\(\d+\+?\)|[●•*])\s*|\s+- (?:Audio playing|High memory usage.*|\d+ new items?)$")
STATE_DIR = Path.home() / "Library" / "Application Support" / "pact-aw" / "context"


def slug(app: str) -> str:
    return re.sub(r"[^a-z0-9]+", "-", (app or "").casefold()).strip("-")


def core_title(title: str) -> str:
    return _GLYPH.sub("", (title or "").strip()).strip()


def split_rex(title: str) -> tuple[str, str]:
    """'pact-screen-time - personal-misc' -> ('pact-screen-time', 'personal-misc')."""
    if " - " in title:
        tab, session = title.rsplit(" - ", 1)
        return tab.strip(), session.strip()
    return title.strip(), ""


def item_name(app: str, title: str) -> str:
    """The note, page, file or chat on screen, or "" when the title doesn't name one."""
    name = slug(app)
    text = (title or "").strip()
    if name == "obsidian":
        match = _OBSIDIAN.match(text)
        note = match.group("note") if match else ""
        return "" if note in {"New tab", "No file"} else note
    if name in TERMINAL_APPS:
        text = core_title(split_rex(text)[0] if name == "rex" else text)
        # Not names: "Claude Code", "zsh ~/project-scripts", "Window 8003c5b9", Rex's own settings.
        if text.casefold() in GENERIC_TITLES or re.search(r"[~/…]|^Window [0-9a-f]{8}$|^Settings\b", text):
            return ""
        return text
    before = None
    while before != text:
        before, text = text, _NOISE.sub("", text).strip()
    return "" if text.casefold() in {"new tab", "untitled", app.casefold()} else text


def item_address(url: str) -> str:
    """Host and path, without the query, which changes while a page stays the same."""
    parts = urlparse(url or "")
    return unquote(f"{parts.netloc}{parts.path}").rstrip("/")[:160]


def item_key(app: str, title: str, url: str = "") -> str:
    """Names an item in moved.json without holding its title."""
    name = item_name(app, title)
    if not name:
        return ""
    return hashlib.sha256(f"{name}\n{item_address(url)}".encode("utf-8")).hexdigest()[:20]


class Notes:
    """Note name -> its folder, in every Obsidian vault on this Mac."""

    def __init__(self, vaults: Iterable[str]) -> None:
        self.vaults = {os.path.basename(os.path.normpath(v)): os.path.normpath(v) for v in vaults}
        self.folders: dict[str, dict[str, str]] = {}

    @classmethod
    def load(cls, config: Path = OBSIDIAN_CONFIG) -> "Notes":
        vaults = _read_json(config).get("vaults")
        rows = vaults.values() if isinstance(vaults, dict) else []
        return cls(str(row["path"]) for row in rows if isinstance(row, dict) and row.get("path"))

    def folder(self, title: str) -> str:
        """The folder of the note in an Obsidian window title, or "" when it can't be told."""
        match = _OBSIDIAN.match((title or "").strip())
        root = self.vaults.get(match.group("vault")) if match else None
        if not match or not root:
            return ""
        if root not in self.folders:
            self.folders[root] = self._index(root)
        return self.folders[root].get(match.group("note"), "")

    @staticmethod
    def _index(root: str) -> dict[str, str]:
        found: dict[str, tuple[float, str]] = {}
        for folder, inside, files in os.walk(root):
            inside[:] = [name for name in inside if not name.startswith(".")]
            for file in files:
                # Obsidian shows a note without ".md" and other files by their whole name.
                name = file[:-3] if file.endswith(".md") else file
                try:
                    changed = os.stat(os.path.join(folder, file)).st_mtime
                except OSError:
                    continue
                # Two notes with one name: the one changed last is likelier to be open.
                if name not in found or changed > found[name][0]:
                    found[name] = (changed, folder)
        return {name: folder for name, (_, folder) in found.items()}


class Projects:
    """Folder -> project id: the longest configured path that contains it."""

    def __init__(self, entries: Iterable[tuple[str, str]], roots: Iterable[str] = (), home: str | None = None) -> None:
        self.home = os.path.normpath(home or str(Path.home()))
        cleaned = []
        owners: dict[str, set[str]] = {}
        for project_id, path in entries:
            full = self._expand(path)
            if project_id and full != self.home:
                cleaned.append((full, project_id))
                owners.setdefault(full, set()).add(project_id)
        # A folder several projects share is named after the folder, not after one of them.
        cleaned = [
            (full, project_id if len(owners[full]) == 1 else slug(os.path.basename(full)) or project_id)
            for full, project_id in cleaned
        ]
        # Longest path first; the first entry wins among equal paths.
        self.entries = sorted(cleaned, key=lambda item: -len(item[0]))
        self.by_name = {}
        for full, project_id in reversed(self.entries):
            self.by_name[os.path.basename(full)] = project_id
        self.roots = [self._expand(r) for r in roots]

    def _expand(self, path: str) -> str:
        path = path or ""
        if path == "~" or path.startswith("~/"):
            path = self.home + path[1:]
        return os.path.normpath(path)

    @classmethod
    def load(cls, path: str, roots: Iterable[str] = (), folders: dict | None = None) -> "Projects":
        entries = [(str(project_id), str(folder)) for folder, project_id in (folders or {}).items()]
        if path:
            try:
                raw = json.loads(Path(os.path.expanduser(path)).read_text(encoding="utf-8"))
            except (OSError, ValueError):
                raw = []
            items = raw.get("projects", raw) if isinstance(raw, dict) else raw
            if isinstance(items, dict):
                items = [dict(value, id=key) for key, value in items.items() if isinstance(value, dict)]
            for item in items if isinstance(items, list) else []:
                if isinstance(item, dict) and item.get("id") and item.get("path"):
                    entries.append((str(item["id"]), str(item["path"])))
        return cls(entries, roots)

    def for_folder(self, folder: str) -> str:
        full = self._expand(folder or "")
        if not folder or full in (self.home, "/", "."):
            return "home"
        for path, project_id in self.entries:
            if full == path or full.startswith(path + os.sep):
                return project_id
        for root in [*self.roots, self.home]:
            if full == root:
                return "home"
            if full.startswith(root + os.sep):
                first = full[len(root) + 1:].split(os.sep, 1)[0]
                return slug(first) or "home"
        return slug(os.path.basename(full)) or "home"

    def listed(self, folder: str) -> str | None:
        """As for_folder, but None for a folder that is in no project."""
        full = self._expand(folder)
        inside = [path for path, _ in self.entries] + [root + os.sep for root in self.roots]
        return self.for_folder(full) if any(full == p or full.startswith(p.rstrip(os.sep) + os.sep) for p in inside) else None

    def for_name(self, name: str) -> str | None:
        return self.by_name.get(name.strip())

    def for_tab(self, label: str) -> str | None:
        """'keepwall-site-design' -> keepwall-site, 'pact-screen-time' -> pact: the longest
        leading run of words that is a project id or folder name."""
        ids = {project_id for _, project_id in self.entries}
        words = label.strip().casefold().split("-")
        for size in range(len(words), 0, -1):
            head = "-".join(words[:size])
            if head in ids:
                return head
            if head in self.by_name:
                return self.by_name[head]
        return None


def _read_json(path: Path) -> dict:
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {}
    return data if isinstance(data, dict) else {}


def _write_json(path: Path, data: dict) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8")
    tmp.replace(path)


def rex_binary() -> str | None:
    if os.path.exists(REX_APP):
        return REX_APP
    return shutil.which("rex")


def rex_snapshot(rex: str | None = None, timeout: float = 8.0) -> dict[str, str]:
    """'<tab> - <session>' -> working folder of the tab's program, for every open tab."""
    rex = rex or rex_binary()
    if not rex:
        return {}

    def call(*args: str):
        try:
            done = subprocess.run([rex, *args], capture_output=True, text=True, timeout=timeout)
        except (OSError, subprocess.TimeoutExpired):
            return None
        if done.returncode != 0 or not done.stdout.strip():
            return None
        try:
            return json.loads(done.stdout)
        except ValueError:
            return None

    found: dict[str, str] = {}
    for session in (call("ls", "--json") or {}).get("sessions") or []:
        sid, label = session.get("session_id"), session.get("label") or ""
        if not sid:
            continue
        for window in (call("window", "ls", "-s", sid, "--json") or {}).get("windows") or []:
            block, tab = window.get("focused_block_id"), window.get("label") or ""
            if not block or not tab:
                continue
            info = call("block", "call", "-s", sid, "-b", block, "process") or {}
            fg = info.get("foreground") or {}
            folder = fg.get("cwd") or next(
                (a.get("cwd") for a in info.get("ancestors") or [] if a.get("cwd")), ""
            )
            if folder:
                found[f"{tab} - {label}" if label else tab] = folder
    return found


def claude_titles(dirs: Iterable[str], cache_path: Path) -> dict[str, str]:
    """Chat title or name -> folder, from Claude Code transcripts. Only changed files are re-read."""
    saved = _read_json(cache_path)
    cache = (saved.get("files") or {}) if saved.get("version") == TITLES_VERSION else {}
    seen_real: set[str] = set()
    fresh: dict[str, list] = {}
    for base in dirs:
        root = Path(os.path.expanduser(base)) / "projects"
        if not root.is_dir():
            continue
        for path in root.glob("*/*.jsonl"):
            real = os.path.realpath(path)
            if real in seen_real:
                continue
            seen_real.add(real)
            try:
                mtime = path.stat().st_mtime
            except OSError:
                continue
            hit = cache.get(real)
            if hit and hit[0] == mtime:
                fresh[real] = hit
                continue
            titles: set[str] = set()
            folder = ""
            try:
                with open(path, encoding="utf-8", errors="replace") as handle:
                    for line in handle:
                        if '"ai-title"' not in line and '"custom-title"' not in line and (folder or '"cwd"' not in line):
                            continue
                        try:
                            row = json.loads(line)
                        except ValueError:
                            continue
                        if row.get("type") == "ai-title" and row.get("aiTitle"):
                            titles.add(str(row["aiTitle"]).strip())
                        if row.get("type") == "custom-title" and row.get("customTitle"):
                            titles.add(str(row["customTitle"]).strip())
                        if not folder and row.get("cwd"):
                            folder = str(row["cwd"])
            except OSError:
                continue
            fresh[real] = [mtime, folder, sorted(titles)]
    _write_json(cache_path, {"version": TITLES_VERSION, "files": fresh})
    votes: dict[str, dict[str, int]] = {}
    for _, folder, titles in fresh.values():
        for title in titles:
            if folder:
                votes.setdefault(title, {})
                votes[title][folder] = votes[title].get(folder, 0) + 1
    out = {}
    for title, folders in votes.items():
        ranked = sorted(folders.items(), key=lambda item: -item[1])
        if len(ranked) == 1 or ranked[0][1] > ranked[1][1]:
            out[title] = ranked[0][0]
    return out


def undecided(category: str) -> bool:
    """Whether the category alone doesn't say what the time was about."""
    if category.startswith("project:"):
        return category == "project:home"
    return category not in BY_NAME and "@" not in category


class Resolver:
    def __init__(
        self,
        projects: Projects,
        rex_tabs: dict[str, str],
        titles: dict[str, str],
        session_projects: dict[str, str] | None = None,
        notes: Notes | None = None,
        moved: dict[str, str] | None = None,
        words: dict[str, list[str]] | None = None,
    ) -> None:
        self.projects = projects
        self.rex_tabs = rex_tabs
        self.titles = titles
        self.session_projects = session_projects or {}
        self.notes = notes or Notes([])
        self.moved = moved or {}
        self.words = {
            side: [(len(str(word)), re.compile(rf"(?<![a-z0-9]){re.escape(str(word).casefold())}(?![a-z0-9])")) for word in found]
            for side, found in (words or {}).items()
            if side in SIDES and isinstance(found, list)
        }

    def project(self, app: str, title: str) -> str | None:
        name = slug(app)
        if name not in TERMINAL_APPS:
            return None
        raw = (title or "").strip()
        tab, session = split_rex(raw) if name == "rex" else (raw, "")
        if name == "rex" and raw in self.rex_tabs:
            return self.projects.for_folder(self.rex_tabs[raw])
        text = core_title(tab)
        folder = self.titles.get(text)
        if folder:
            return self.projects.for_folder(folder)
        if " | " in text:
            hit = self.projects.for_name(text.rsplit(" | ", 1)[1])
            if hit:
                return hit
        path = re.search(r"(~|/Users/[^/\s]+|…)(/[^\s'\"]*)?", text)
        if path:
            # "…/pl/x" is a shortened path; the first project root is the best guess for "…".
            root = self.projects.roots[0] if self.projects.roots else self.projects.home
            return self.projects.for_folder(path.group(0).replace("…", root, 1))
        for prefix, project_id in self.session_projects.items():
            if session == prefix or session.startswith(prefix + "-"):
                return project_id
        if name == "rex" and re.fullmatch(r"[a-z][a-z0-9]*(-[a-z0-9]+)+", text):
            return self.projects.for_tab(text)
        return None

    def opened(self, app: str, title: str, url: str) -> str | None:
        """The project of a note, or of a page opened from a file."""
        if slug(app) == "obsidian":
            folder = self.notes.folder(title)
            return self.projects.for_folder(folder) if folder else None
        if url.startswith("file://"):
            return self.projects.listed(os.path.dirname(unquote(urlparse(url).path)))
        return None

    def by_word(self, app: str, title: str, url: str) -> str | None:
        """The first side with a word in the title or address."""
        name = item_name(app, title).casefold()
        # A short word such as a company's initials means something else in an address ("/pl/").
        text = f"{name}\n{item_address(url).casefold()}"
        for side, words in self.words.items():
            if any(word.search(text if size > 3 else name) for size, word in words):
                return side
        return None

    def refine(self, spans: list) -> None:
        """Gives spans the category of what was open in them. Spans are in time order."""
        self._terminals(spans)
        for span in spans:
            project_id = self.opened(span.app, span.title, span.url)
            if project_id:
                span.category = f"project:{project_id}"
            side = self.moved.get(item_key(span.app, span.title, span.url))
            if side not in SIDES:
                side = self.by_word(span.app, span.title, span.url) if undecided(span.category) else None
            if side:
                span.category += "@" + side

    def _terminals(self, spans: list) -> None:
        resolved: list[tuple[float, float, str]] = []
        pending = []
        for span in spans:
            if slug(span.app) not in TERMINAL_APPS:
                continue
            project_id = self.project(span.app, span.title)
            if project_id:
                span.category = f"project:{project_id}"
                resolved.append((span.start, span.end, span.category))
            elif core_title(split_rex(span.title)[0] if slug(span.app) == "rex" else span.title).casefold() in GENERIC_TITLES:
                pending.append(span)
        for span in pending:
            best, gap = None, INHERIT_SECONDS
            for start, end, category in resolved:
                distance = max(0.0, start - span.end, span.start - end)
                if distance <= gap:
                    best, gap = category, distance
            if best:
                span.category = best


def load_resolver(config: dict, state_dir: Path = STATE_DIR, now: float | None = None) -> Resolver:
    """Snapshots Rex, refreshes the title index, and returns a resolver. Never raises."""
    now = now or time.time()
    folders = config.get("folderProjects")
    projects = Projects.load(
        str(config.get("projectsFile") or ""), config.get("projectRoots") or [], folders if isinstance(folders, dict) else {}
    )
    tabs_path = state_dir / "rex-tabs.json"
    kept = _read_json(tabs_path).get("tabs") or {}
    try:
        for key, folder in rex_snapshot().items():
            kept[key] = {"cwd": folder, "seen": now}
    except Exception:  # a Rex hiccup must not stop the upload
        pass
    cutoff = now - KEEP_TABS_DAYS * 86400
    kept = {k: v for k, v in kept.items() if isinstance(v, dict) and float(v.get("seen") or 0) >= cutoff}
    try:
        _write_json(tabs_path, {"tabs": kept})
    except OSError:
        pass
    dirs = config.get("claudeDirs") or [os.environ.get("CLAUDE_CONFIG_DIR") or "~/.claude"]
    try:
        titles = claude_titles(dirs, state_dir / "claude-titles.json")
    except OSError:
        titles = {}
    sessions = config.get("rexSessionProjects")
    words = config.get("sideWords")
    return Resolver(
        projects,
        {k: v["cwd"] for k, v in kept.items()},
        titles,
        sessions if isinstance(sessions, dict) else {},
        Notes.load(),
        _read_json(state_dir / "moved.json"),
        words if isinstance(words, dict) else {},
    )

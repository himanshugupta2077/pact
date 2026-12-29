"""Which project a terminal minute belonged to, worked out on the Mac at collection time.

A terminal is used for every kind of work, so its app name says nothing. The folder
its program runs in does. Signals, strongest first:

1. Rex: each run snapshots every tab's label and the working folder of its program
   (`rex block call ... process`) and keeps them, so a tab closed earlier still resolves.
   ActivityWatch titles Rex windows "<tab> - <session>".
2. Claude Code titles the window with the session's ai-title, or the name the chat was
   given (custom-title); its transcript stores both next to the folder it ran in.
3. Codex and Grok titles end in "| <folder>"; a shell title shows its path.
4. A Rex session named like a configured prefix (say "pl-...") belongs to that project.
5. A generic title ("Claude Code", blank) takes the nearest resolved terminal minute
   within 10 minutes.

Only the project id leaves the Mac, as the category `project:<id>`. Transcripts, folders
and tab names stay here. Private paths come from pact.local.json:

  "projectsFile":  a JSON list of {"id", "path"} (or {"projects": [...]})
  "claudeDirs":    Claude config folders that hold projects/*.jsonl
  "projectRoots":  folders whose direct children are projects when no entry matches
  "rexSessionProjects": {"<session prefix>": "<project id>"}
"""

from __future__ import annotations

import json
import os
import re
import shutil
import subprocess
import time
from pathlib import Path
from typing import Iterable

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
    def load(cls, path: str, roots: Iterable[str] = ()) -> "Projects":
        entries: list[tuple[str, str]] = []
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


class Resolver:
    def __init__(
        self,
        projects: Projects,
        rex_tabs: dict[str, str],
        titles: dict[str, str],
        session_projects: dict[str, str] | None = None,
    ) -> None:
        self.projects = projects
        self.rex_tabs = rex_tabs
        self.titles = titles
        self.session_projects = session_projects or {}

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

    def refine(self, spans: list) -> None:
        """Gives terminal spans the category project:<id>. Spans are in time order."""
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
    projects = Projects.load(str(config.get("projectsFile") or ""), config.get("projectRoots") or [])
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
    return Resolver(
        projects,
        {k: v["cwd"] for k, v in kept.items()},
        titles,
        sessions if isinstance(sessions, dict) else {},
    )

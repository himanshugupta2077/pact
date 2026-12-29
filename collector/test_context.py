"""Checks for the Mac project lookup. No Rex, no transcripts on disk except a temp copy."""

from __future__ import annotations

import json
import os
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))

import aw_usage
import context

HOME = "/Users/someone"
PROJECTS = context.Projects(
    [("work", "~/code/work"), ("work-audit", "~/code/work/audit"), ("company", "~/code/company"), ("notes", "~/notes")],
    roots=[f"{HOME}/code"],
    home=HOME,
)


def span(start, end, app, title):
    return aw_usage.Span(start=start, end=end, app=app, title=title, category="app:" + context.slug(app))


class ProjectTests(unittest.TestCase):
    def test_longest_path_wins(self):
        self.assertEqual(PROJECTS.for_folder(f"{HOME}/code/work/audit/x"), "work-audit")
        self.assertEqual(PROJECTS.for_folder(f"{HOME}/code/work/other"), "work")

    def test_a_shared_folder_takes_its_own_name(self):
        shared = context.Projects([("a", "~/code/etc"), ("b", "~/code/etc"), ("c", "~/code/c")], home=HOME)
        self.assertEqual(shared.for_folder(f"{HOME}/code/etc/x"), "etc")
        self.assertEqual(shared.for_folder(f"{HOME}/code/c"), "c")

    def test_unlisted_folders_use_their_root_child(self):
        self.assertEqual(PROJECTS.for_folder(f"{HOME}/code/side-thing/src"), "side-thing")
        self.assertEqual(PROJECTS.for_folder(f"{HOME}/back-pain"), "back-pain")
        self.assertEqual(PROJECTS.for_folder(HOME), "home")
        self.assertEqual(PROJECTS.for_folder(f"{HOME}/code"), "home")


class ResolverTests(unittest.TestCase):
    def setUp(self):
        self.resolver = context.Resolver(
            PROJECTS,
            rex_tabs={"company-naming - personal-misc": f"{HOME}/code/company"},
            titles={"Fix the audit evidence": f"{HOME}/code/work/audit"},
            session_projects={"pl": "work"},
        )

    def test_signals(self):
        project = self.resolver.project
        self.assertEqual(project("Rex", "company-naming - personal-misc"), "company")
        self.assertEqual(project("Ghostty", "✳ Fix the audit evidence"), "work-audit")
        self.assertEqual(project("Rex", "Fix the audit evidence - personal-misc"), "work-audit")
        self.assertEqual(project("Ghostty", "Plan the week | company"), "company")
        self.assertEqual(project("Ghostty", "~/code/side-thing"), "side-thing")
        self.assertEqual(project("Rex", "cf-sweep - pl-cloudflare"), "work")
        self.assertEqual(project("Rex", "company-site-redesign - personal-misc"), "company")
        self.assertEqual(project("Rex", "notes-cleanup - personal-misc"), "notes")
        self.assertIsNone(project("Rex", "something new - personal-misc"))
        self.assertIsNone(project("Rex", "jobs-search - personal-misc"))
        self.assertIsNone(project("Zen", "Fix the audit evidence"))

    def test_generic_titles_take_the_nearest_project(self):
        spans = [
            span(0, 60, "Ghostty", "Claude Code"),
            span(60, 600, "Ghostty", "✳ Fix the audit evidence"),
            span(5000, 5100, "Ghostty", "Claude Code"),
            span(100, 200, "Zen", "news"),
        ]
        self.resolver.refine(spans)
        self.assertEqual([s.category for s in spans], ["project:work-audit", "project:work-audit", "app:ghostty", "app:zen"])


class TranscriptTests(unittest.TestCase):
    def test_reads_titles_and_folders(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp) / "claude"
            folder = base / "projects" / "-code-company"
            folder.mkdir(parents=True)
            lines = [
                {"type": "user", "cwd": f"{HOME}/code/company"},
                {"type": "ai-title", "aiTitle": "Name the company"},
            ]
            (folder / "a.jsonl").write_text("\n".join(json.dumps(x) for x in lines) + "\n")
            cache = Path(tmp) / "cache.json"
            self.assertEqual(context.claude_titles([str(base)], cache), {"Name the company": f"{HOME}/code/company"})
            self.assertTrue(cache.is_file())
            self.assertEqual(context.claude_titles([str(base)], cache), {"Name the company": f"{HOME}/code/company"})

    def test_reads_the_name_a_chat_was_given(self):
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp) / "claude"
            folder = base / "projects" / "-code-company"
            folder.mkdir(parents=True)
            path = folder / "a.jsonl"
            path.write_text("\n".join(json.dumps(x) for x in [
                {"type": "user", "cwd": f"{HOME}/code/company"},
                {"type": "custom-title", "customTitle": "Pricing page"},
            ]) + "\n")
            cache = Path(tmp) / "cache.json"
            # An index saved before names were read has no version: the transcript is read again.
            cache.write_text(json.dumps({"files": {os.path.realpath(path): [path.stat().st_mtime, f"{HOME}/code/company", []]}}))
            self.assertEqual(context.claude_titles([str(base)], cache), {"Pricing page": f"{HOME}/code/company"})


if __name__ == "__main__":
    unittest.main()

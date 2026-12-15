#!/usr/bin/env python3
"""Structural checks for the Markdown in this repository.

Every check here exists because a specific mistake shipped or nearly shipped. They are in a script rather
than in a reviewer's attention because the mistakes were made by someone reading a diff and believing it:

- a blockquote inserted into the middle of a table, which silently breaks the table for every reader
- two changelog sections with the same heading, produced when two feature PRs each prepend their own
- a link to a file that was renamed, which renders as a 404 only for the reader

The script exits non-zero and names the file and line, so a mistake fails the build instead of reaching a tag.
"""

import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
DOCS = [ROOT / "README.md", *sorted((ROOT / "docs").glob("*.md")), ROOT / "CONTRIBUTING.md", ROOT / "CHANGELOG.md"]
problems = []


def problem(path, line, message):
    problems.append(f"{path.relative_to(ROOT)}:{line}: {message}")


def check_tables(path):
    """A table row must be followed by a table row or a blank line — never by prose."""
    lines = path.read_text(encoding="utf-8").splitlines()
    in_table = False
    for number, line in enumerate(lines, start=1):
        stripped = line.strip()
        is_row = stripped.startswith("|")
        if is_row:
            in_table = True
            continue
        if in_table:
            if stripped == "":
                in_table = False
                continue
            problem(path, number, f"table interrupted by a non-table line: {stripped[:60]!r}")
            in_table = False


def check_headings_unique(path):
    """A heading may appear once per document; duplicates mean two edits both 'prepended' a section."""
    seen = {}
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), start=1):
        match = re.match(r"^(#{1,6})\s+(.*)$", line)
        if not match:
            continue
        key = (len(match.group(1)), match.group(2).strip())
        if key in seen:
            problem(path, number, f"duplicate heading {match.group(2).strip()!r}, first at line {seen[key]}")
        else:
            seen[key] = number


def check_links(path):
    """Every relative link must resolve to a file that exists."""
    text = path.read_text(encoding="utf-8")
    for number, line in enumerate(text.splitlines(), start=1):
        for target in re.findall(r"\]\(([^)#\s]+)(?:#[^)]*)?\)", line):
            if target.startswith(("http://", "https://", "mailto:")):
                continue
            resolved = (path.parent / target).resolve()
            if not resolved.exists():
                problem(path, number, f"link target does not exist: {target}")


def check_changelog_version():
    """The top changelog heading must be [Unreleased] or the version in gradle.properties."""
    changelog = ROOT / "CHANGELOG.md"
    if not changelog.exists():
        return
    version = None
    for line in (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines():
        if line.startswith("version="):
            version = line.split("=", 1)[1].strip()
    first = next(
        (line for line in changelog.read_text(encoding="utf-8").splitlines() if line.startswith("### [")),
        None,
    )
    if first is None:
        problem(changelog, 1, "no version heading found")
    elif "[Unreleased]" not in first and version and f"[{version}]" not in first:
        problem(changelog, 1, f"top heading is {first!r} but gradle.properties is {version}")


def main():
    for path in DOCS:
        if not path.exists():
            continue
        check_tables(path)
        check_headings_unique(path)
        check_links(path)
    check_changelog_version()

    if problems:
        print("Markdown checks failed:\n")
        for entry in problems:
            print(f"  {entry}")
        print(f"\n{len(problems)} problem(s).")
        return 1
    print(f"Markdown checks passed for {len([p for p in DOCS if p.exists()])} files.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

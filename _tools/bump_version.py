#!/usr/bin/env python3
"""Compute and apply the next SemVer bump from Conventional Commits since the latest v* tag.

Standard-library only. Writes `bump` and `next_version` to GITHUB_OUTPUT when set.
"""

from __future__ import annotations

import os
import re
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
GRADLE_PROPS = ROOT / "gradle.properties"
OPENAPI_YAML = ROOT / "src" / "main" / "resources" / "openapi" / "aurelia-openapi.yaml"

CONVENTIONAL_HEADER_RE = re.compile(r"^(?P<type>[a-zA-Z]+)(?:\([^)]+\))?(?P<bang>!)?:\s")
SEMVER_RE = re.compile(r"^(\d+)\.(\d+)\.(\d+)$")


def run_git(*args: str) -> str:
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True, encoding="utf-8").strip()


def read_current_version() -> str:
    text = GRADLE_PROPS.read_text(encoding="utf-8")
    for line in text.splitlines():
        if line.startswith("mod_version="):
            return line.split("=", 1)[1].strip()
    raise RuntimeError("mod_version not found in gradle.properties")


def compute_bump(messages: list[str]) -> str | None:
    bump: str | None = None
    for raw in messages:
        msg = raw.strip()
        if not msg:
            continue
        header = msg.splitlines()[0].strip()
        if header.startswith("chore(release):"):
            continue
        if "BREAKING CHANGE:" in msg or "BREAKING-CHANGE:" in msg:
            return "major"
        match = CONVENTIONAL_HEADER_RE.match(header)
        if not match:
            continue
        if match.group("bang"):
            return "major"
        ctype = match.group("type").lower()
        if ctype == "feat":
            bump = "minor"
        elif ctype in ("fix", "perf") and bump is None:
            bump = "patch"
    return bump


def apply_bump(version: str, bump: str) -> str:
    match = SEMVER_RE.match(version)
    if not match:
        raise RuntimeError(f"Non-SemVer mod_version: {version!r}")
    major, minor, patch = (int(match.group(1)), int(match.group(2)), int(match.group(3)))
    if bump == "major":
        return f"{major + 1}.0.0"
    if bump == "minor":
        return f"{major}.{minor + 1}.0"
    if bump == "patch":
        return f"{major}.{minor}.{patch + 1}"
    raise ValueError(f"Unknown bump: {bump!r}")


def update_files(old_version: str, new_version: str) -> None:
    props = GRADLE_PROPS.read_text(encoding="utf-8")
    updated_props, count_props = re.subn(
        r"^mod_version=.*$",
        f"mod_version={new_version}",
        props,
        count=1,
        flags=re.MULTILINE,
    )
    if count_props != 1:
        raise RuntimeError("Failed to update mod_version in gradle.properties")
    GRADLE_PROPS.write_text(updated_props, encoding="utf-8")

    openapi = OPENAPI_YAML.read_text(encoding="utf-8")
    updated_openapi, count_openapi = re.subn(
        r"^(  version:\s*).*$",
        rf"\g<1>{new_version}",
        openapi,
        count=1,
        flags=re.MULTILINE,
    )
    if count_openapi != 1:
        raise RuntimeError("Failed to update info.version in aurelia-openapi.yaml")
    OPENAPI_YAML.write_text(updated_openapi, encoding="utf-8")
    print(f"Updated version {old_version} -> {new_version}")


def write_github_output(bump: str, next_version: str) -> None:
    out_path = os.environ.get("GITHUB_OUTPUT")
    if not out_path:
        return
    with open(out_path, "a", encoding="utf-8") as fh:
        fh.write(f"bump={bump}\n")
        fh.write(f"next_version={next_version}\n")


def main() -> int:
    dry_run = "--dry-run" in sys.argv[1:]
    current = read_current_version()
    try:
        last_tag = run_git("describe", "--tags", "--abbrev=0", "--match", "v*")
        log_range = f"{last_tag}..HEAD"
    except subprocess.CalledProcessError:
        last_tag = ""
        log_range = "HEAD"

    raw_log = run_git("log", log_range, "--format=%B%x1e")
    messages = [m for m in raw_log.split("\x1e") if m.strip()]
    bump = compute_bump(messages)
    if bump is None:
        print(f"No releasable Conventional Commits since {last_tag or 'initial commit'} (current={current})")
        write_github_output("none", "")
        return 0

    next_version = apply_bump(current, bump)
    print(f"Detected bump={bump} since {last_tag or 'initial commit'}: {current} -> {next_version}")
    if not dry_run:
        update_files(current, next_version)
    write_github_output(bump, next_version)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

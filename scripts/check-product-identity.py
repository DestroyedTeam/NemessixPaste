#!/usr/bin/env python3
"""Fail on accidental upstream product identity or public-repo privacy leaks."""

import json
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[1]
ALLOW = json.loads((ROOT / "scripts/identity-compatibility-allowlist.json").read_text(encoding="utf-8"))
errors = []
sources = ("app/src/", "core/src/", "shared/src/", "shared-ui/src/", "cli/src/", "e2e/src/", "web/src/")
files = subprocess.check_output(
    ["git", "ls-files", "--cached", "--others", "--exclude-standard", "-z"], cwd=ROOT
).decode().split("\0")
tracked_files = sorted(set(files))

matched_allow: dict[str, set[str]] = {name: set() for name in ALLOW}

for name in tracked_files:
    path = ROOT / name
    if not path.is_file() or not name.startswith(sources):
        continue
    if re.search(r"cross[-_]?paste", name, re.I):
        errors.append(f"upstream source/resource path: {name}")
    if path.suffix not in (".kt", ".swift", ".ts", ".tsx", ".properties"):
        continue
    for number, line in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        if re.match(r"\s*(package|import)\s+com\.crosspaste\b", line):
            errors.append(f"upstream namespace: {name}:{number}")
        if re.search("crosspaste", line, re.I):
            stripped = line.strip()
            if stripped in ALLOW.get(name, []):
                matched_allow[name].add(stripped)
            else:
                errors.append(f"unreviewed legacy identifier: {name}:{number}: {stripped}")

# Ensure the allowlist never retains dead files or unused lines.
for name, allowed_lines in ALLOW.items():
    if not (ROOT / name).is_file():
        errors.append(f"dead allowlist file: {name}")
        continue
    for allowed_line in allowed_lines:
        if allowed_line not in matched_allow.get(name, set()):
            errors.append(f"unused allowlist entry: {name}: {allowed_line}")

# Public-repo privacy & upstream-leak hygiene across tracked text files.
PRIVACY_SKIP_EXACT = {
    "doc/UPSTREAM_CHANGELOG.md",
    "UPSTREAM_NOTICES.md",
    "app/src/desktopMain/resources/legal/UPSTREAM_NOTICES.md",
    "web/public/legal/UPSTREAM_NOTICES.md",
    "scripts/check-product-identity.py",
    "scripts/build-oss-test-update.sh",
    ".github/scripts/check-fork-release-isolation.sh",
}
PRIVACY_PATTERNS = (
    ("local developer path", re.compile(r"/Volumes/ChatGPT|/Users/vincent[A-Za-z0-9._-]*", re.I)),
    ("private VM LAN IP", re.compile(r"\b(?:10\.211\.55\.\d+|10\.37\.129\.\d+)\b")),
    (
        "upstream author or domain leak",
        re.compile(
            r"guiyanakuang|crosspaste\.com|wsrv\.nl|jnfnbekgppkndpkhndgkphk"
            r"|aajpcfbdbnaidaaljamjpmmjcfebhmlh|nhgceglolckclkadihbcjgnbdlfbkkal"
            r"|CrossPaste/openssl-builds",
            re.I,
        ),
    ),
)
for name in tracked_files:
    if name in PRIVACY_SKIP_EXACT or name.startswith("app/third-party/"):
        continue
    path = ROOT / name
    if not path.is_file():
        continue
    try:
        text = path.read_text(encoding="utf-8")
    except UnicodeDecodeError:
        continue
    for label, pattern in PRIVACY_PATTERNS:
        for number, line in enumerate(text.splitlines(), 1):
            if pattern.search(line):
                errors.append(f"{label}: {name}:{number}: {line.strip()}")

checks = {
    "settings.gradle.kts": 'rootProject.name = "NemessixPaste"',
    "app/build.gradle.kts": 'mainClass = "com.destroyedteam.nemessixpaste.NemessixPaste"',
    "web/package.json": '"@nemessixpaste/core"',
    "UPSTREAM_NOTICES.md": "Copyright © 2024 Compile Future",
}
for name, required in checks.items():
    if required not in (ROOT / name).read_text(encoding="utf-8"):
        errors.append(f"missing identity/license invariant: {name}: {required}")
for directory in ("app/src/desktopMain/resources/legal", "web/public/legal"):
    if (ROOT / directory / "LICENSE.txt").read_bytes() != (ROOT / "LICENSE").read_bytes():
        errors.append(f"bundled license differs: {directory}")
    if (ROOT / directory / "UPSTREAM_NOTICES.md").read_bytes() != (ROOT / "UPSTREAM_NOTICES.md").read_bytes():
        errors.append(f"bundled notices differ: {directory}")
if errors:
    raise SystemExit("\n".join(errors))
print("NemessixPaste product identity, privacy hygiene, and bundled license checks passed")

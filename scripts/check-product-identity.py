#!/usr/bin/env python3
"""Fail on accidental upstream product identity; retain reviewed compatibility contracts."""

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
for name in sorted(set(files)):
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
        if re.search("crosspaste", line, re.I) and line.strip() not in ALLOW.get(name, []):
            errors.append(f"unreviewed legacy identifier: {name}:{number}: {line.strip()}")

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
print("NemessixPaste product identity and bundled license checks passed")

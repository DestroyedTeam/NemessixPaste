#!/usr/bin/env python3
"""Compile verbatim native snapshot functions with a fixed named-pasteboard contract."""
from pathlib import Path
import json, shutil, subprocess, sys, tempfile

if len(sys.argv) != 4:
    raise SystemExit("Usage: checkMacNativeClipboardSnapshot.py PROJECT_ROOT HARNESS_SWIFT FIXTURE_JSON")
root, harness, fixture = map(lambda p: Path(p).resolve(), sys.argv[1:])
source = root / "app/src/desktopMain/swift/MacosApi.swift"
text = source.read_text()
def function(name):
    marker = "func " + name + "("
    start = text.find(marker)
    if start < 0:
        return ""  # The unchanged harness then produces a concrete compiler error on old APIs.
    start = text.rfind("\n", 0, start) + 1
    brace = text.index("{", start)
    depth = 0
    for index in range(brace, len(text)):
        if text[index] == "{":
            depth += 1
        elif text[index] == "}":
            depth -= 1
            if depth == 0:
                return text[start:index + 1]
    raise RuntimeError("Unterminated source function: " + name)
prefix = ["rtk", "proxy"] if shutil.which("rtk") else []
with tempfile.TemporaryDirectory(prefix="np-native-snapshot-") as directory:
    directory = Path(directory)
    main = directory / "main.swift"
    main.write_text("import AppKit\nimport Foundation\n" +
                    function("copyNativePasteboardBinary") + "\n" +
                    function("copyNativePasteboardFileUrls") + "\n" + harness.read_text())
    binary = directory / "snapshot-contract"
    argv = prefix + ["xcrun", "swiftc", str(main), "-o", str(binary)]
    built = subprocess.run(argv, capture_output=True, text=True)
    if built.stdout:
        sys.stdout.write(built.stdout)
    if built.stderr:
        sys.stderr.write(built.stderr)
    if built.returncode:
        raise SystemExit(built.returncode)
    result = subprocess.run(prefix + [str(binary), str(fixture)], capture_output=True, text=True)
    sys.stdout.write(result.stdout)
    sys.stderr.write(result.stderr)
    raise SystemExit(result.returncode)


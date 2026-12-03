#!/usr/bin/env python3
"""Unified Linux X11 / Wayland clipboard forensic probe for NemessixPaste.

Safely enumerates available clipboard MIME targets and captures bounded previews
and optional raw binary dumps with strict per-target timeouts (preventing Qt
Wayland clients such as WeChat 4.0 from wedging on custom QWaylandDataOffer pipes).
"""

from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys

TEXT_HINTS = (
    "text/",
    "utf8_string",
    "string",
    "html",
    "rtf",
    "xml",
    "json",
    "uri-list",
    "gnome-copied-files",
    "kde-cutselection",
    "wechat",
    "qq",
    "td-field",
    "chromium",
    "vscode",
)


def sanitize_filename(name: str) -> str:
    return re.sub(r"[^A-Za-z0-9._-]+", "_", name)


def detect_backend(requested: str) -> str:
    if requested != "auto":
        return requested
    if os.environ.get("WAYLAND_DISPLAY") and shutil.which("wl-paste"):
        return "wayland"
    if os.environ.get("DISPLAY") and shutil.which("xclip"):
        return "x11"
    if shutil.which("wl-paste"):
        return "wayland"
    if shutil.which("xclip"):
        return "x11"
    raise SystemExit("Neither wl-paste (Wayland) nor xclip (X11) is installed.")


def list_targets(backend: str, timeout_s: float) -> list[str]:
    cmd = (
        ["wl-paste", "--list-types"]
        if backend == "wayland"
        else ["xclip", "-selection", "clipboard", "-t", "TARGETS", "-o"]
    )
    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout_s, check=False)
    if proc.returncode != 0:
        return []
    return [line.strip() for line in proc.stdout.splitlines() if line.strip()]


def read_target(backend: str, target: str, timeout_s: float) -> tuple[bytes | None, str | None]:
    cmd = (
        ["wl-paste", "--no-newline", "--type", target]
        if backend == "wayland"
        else ["xclip", "-selection", "clipboard", "-t", target, "-o"]
    )
    try:
        proc = subprocess.run(cmd, capture_output=True, timeout=timeout_s, check=False)
    except subprocess.TimeoutExpired:
        return None, f"timeout>{timeout_s}s"
    if proc.returncode != 0:
        err = proc.stderr.decode("utf-8", errors="replace").strip()
        return None, f"exit={proc.returncode}:{err[:120]}"
    return proc.stdout, None


def is_likely_text(target: str) -> bool:
    low = target.lower()
    return any(h in low for h in TEXT_HINTS)


def main() -> int:
    parser = argparse.ArgumentParser(description="NemessixPaste Linux clipboard forensic probe")
    parser.add_argument("--label", default="capture")
    parser.add_argument("--backend", choices=["auto", "wayland", "x11"], default="auto")
    parser.add_argument("--out", default="")
    parser.add_argument("--dump-dir", default="")
    parser.add_argument("--timeout", type=float, default=2.0)
    parser.add_argument("--preview-limit", type=int, default=4096)
    parser.add_argument(
        "--skip-unknown-custom",
        action="store_true",
        help="List custom vendor targets without reading them (safe mode for Wayland Qt apps).",
    )
    args = parser.parse_args()

    backend = detect_backend(args.backend)
    dump_dir = Path(args.dump_dir) if args.dump_dir else None
    if dump_dir:
        dump_dir.mkdir(parents=True, exist_ok=True)

    targets = list_targets(backend, args.timeout)
    formats = []
    skip_meta = {"TARGETS", "TIMESTAMP", "MULTIPLE", "SAVE_TARGETS"}

    for target in targets:
        if target in skip_meta:
            continue
        is_known = (
            target.startswith(("text/", "image/", "application/rtf", "x-special/"))
            or target in {"UTF8_STRING", "STRING", "COMPOUND_TEXT"}
        )
        if args.skip_unknown_custom and not is_known:
            formats.append(
                {
                    "type": target,
                    "byteLength": 0,
                    "sha256Prefix": "",
                    "magicHex": "",
                    "utf8Preview": None,
                    "rawFile": None,
                    "note": "skipped-unknown-custom",
                }
            )
            continue

        data, error = read_target(backend, target, args.timeout)
        if error is not None or data is None:
            formats.append(
                {
                    "type": target,
                    "byteLength": 0,
                    "sha256Prefix": "",
                    "magicHex": "",
                    "utf8Preview": None,
                    "rawFile": None,
                    "error": error,
                }
            )
            continue

        preview = None
        if is_likely_text(target) or (0 < len(data) <= args.preview_limit):
            try:
                preview = data[: args.preview_limit].decode("utf-8", errors="replace")
            except Exception:
                preview = None

        raw_file = None
        if dump_dir and data:
            fname = f"item0_{sanitize_filename(target)}.bin"
            (dump_dir / fname).write_bytes(data)
            raw_file = fname

        formats.append(
            {
                "type": target,
                "byteLength": len(data),
                "sha256Prefix": hashlib.sha256(data).hexdigest()[:16],
                "magicHex": data[:16].hex(),
                "utf8Preview": preview,
                "rawFile": raw_file,
            }
        )

    report = {
        "schema": "nemessixpaste.clipboard-probe.v1",
        "os": f"linux-{backend}",
        "label": args.label,
        "capturedAtUtc": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "changeCount": 0,
        "frontmostApp": None,
        "topLevelTypes": targets,
        "itemCount": 1,
        "items": [
            {
                "index": 0,
                "types": targets,
                "formats": formats,
            }
        ],
    }

    payload = json.dumps(report, ensure_ascii=False, indent=2) + "\n"
    if args.out:
        Path(args.out).write_text(payload, encoding="utf-8")
    else:
        sys.stdout.write(payload)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

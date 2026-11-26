#!/usr/bin/env python3
"""Stdlib-only package identity and installed-process readiness guards."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import time


def verify_identity(config):
    section = None
    identities = []
    raw = Path(config).read_bytes().decode("utf-8")
    # Universal-newline reads would hide a second CR introduced by an installer
    # writing already-CRLF text with Windows newline translation enabled.
    if "\r\r\n" in raw:
        raise ValueError("Malformed CRCRLF launcher configuration; preserve original newline bytes when installing")
    for line in raw.splitlines():
        line = line.strip()
        if line.startswith("[") and line.endswith("]"):
            section = line
        elif section == "[JavaOptions]":
            key, separator, value = line.partition("=")
            if separator and key.strip() == "java-options":
                value = value.strip()
                if value.startswith("-DappEnv"):
                    identities.append(value)
    if identities != ["-DappEnv=PRODUCTION"]:
        raise ValueError("Packaged runtime must use exactly one PRODUCTION identity; prerelease versioning must not change the existing data/Keychain namespace")
    return "PRODUCTION"


def endpoint_pid(data):
    # Never print or return the endpoint's authentication token.
    descriptor = json.loads((Path(data) / "cli-endpoint.json").read_text(encoding="utf-8"))
    return descriptor.get("pid") if isinstance(descriptor, dict) else None


def ready_for_pid(cli, data, pid):
    try:
        if endpoint_pid(data) != pid:
            return False
        env = dict(os.environ)
        env["NEMESSIXPASTE_USER_DATA_DIR"] = str(data)
        result = subprocess.run([str(cli), "--json", "--no-start", "status"], env=env, capture_output=True, timeout=3)
        if result.returncode != 0:
            return False
        status = json.loads(result.stdout)
        if not isinstance(status, dict) or status.get("running") is not True:
            return False
        return endpoint_pid(data) == pid
    except (OSError, ValueError, subprocess.TimeoutExpired):
        return False


def wait_ready(cli, data, pid, timeout):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        os.kill(pid, 0)
        if ready_for_pid(cli, data, pid):
            return
        time.sleep(0.5)
    raise RuntimeError("Installed application never published a ready control plane for its own PID; a live startup-error dialog is not readiness")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    identity = commands.add_parser("identity")
    identity.add_argument("--config", type=Path, required=True)
    ready = commands.add_parser("ready")
    ready.add_argument("--cli", type=Path, required=True)
    ready.add_argument("--data", type=Path, required=True)
    ready.add_argument("--pid", type=int, required=True)
    ready.add_argument("--timeout", type=float, default=60)
    args = parser.parse_args()
    if args.command == "identity":
        print("Verified runtime identity:", verify_identity(args.config))
    else:
        if args.pid <= 0 or args.timeout <= 0:
            parser.error("PID and timeout must be positive")
        wait_ready(args.cli, args.data, args.pid, args.timeout)
        print("Verified installed application readiness for PID", args.pid)

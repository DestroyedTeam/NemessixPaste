#!/usr/bin/env python3
"""Finalize a Mac app's product/build versions before certificate-free signing."""
import argparse
from pathlib import Path
import plistlib
import re
import subprocess
import xml.etree.ElementTree as ET


def finalize(image, version, build):
    if not re.fullmatch(r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)", version):
        raise ValueError("Expected a three-part numeric product version")
    if not re.fullmatch(r"[1-9][0-9]*", build):
        raise ValueError("Expected a positive macOS build number")
    image = Path(image)
    plist_path = image / "Contents/Info.plist"
    plist = plistlib.loads(plist_path.read_bytes())
    if plist.get("CFBundleIdentifier") != "com.destroyedteam.nemessixpaste":
        raise ValueError("Refusing to modify a different application's bundle")
    # Product version is user-facing; CFBundleVersion is an independent build counter.
    plist["CFBundleShortVersionString"] = version
    plist["CFBundleVersion"] = build
    plist_path.write_bytes(plistlib.dumps(plist, sort_keys=False))
    state_path = image / "Contents/app/.jpackage.xml"
    if state_path.exists():
        state = ET.parse(state_path)
        app_version = state.find("app-version")
        if app_version is None:
            raise ValueError("Unknown jpackage metadata: missing app-version")
        app_version.text = version
        state.write(state_path, encoding="utf-8", xml_declaration=True)


def sign_and_verify(image):
    # Explicit '-' never queries, creates, imports or unlocks a signing keychain.
    subprocess.run([
        "/usr/bin/codesign", "--force", "--deep", "--options", "runtime",
        "--timestamp=none", "--generate-entitlement-der",
        "--preserve-metadata=entitlements,flags", "--sign", "-", str(image),
    ], check=True)
    subprocess.run(["/usr/bin/codesign", "--verify", "--deep", "--strict", str(image)], check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", required=True, type=Path)
    parser.add_argument("--version", required=True)
    parser.add_argument("--build", required=True)
    args = parser.parse_args()
    finalize(args.image, args.version, args.build)
    sign_and_verify(args.image)
    print(f"Verified NemessixPaste product version {args.version}, macOS build {args.build}; ad-hoc signature only.")

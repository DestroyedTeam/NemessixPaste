#!/usr/bin/env python3
"""Finalize a Mac app's product/build versions before certificate-free signing."""
import argparse
import hashlib
from pathlib import Path
import plistlib
import re
import shutil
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


def restore_pinned_crypto(image, source, expected_sha256):
    if not re.fullmatch(r"[a-f0-9]{64}", expected_sha256):
        raise ValueError("Expected the pinned OpenSSL SHA-256")
    source = Path(source)
    if hashlib.sha256(source.read_bytes()).hexdigest() != expected_sha256:
        raise ValueError("OpenSSL input differs from its pinned SHA-256")
    destination = Path(image) / "Contents/runtime/Contents/Home/lib/libcrypto.3.dylib"
    if not destination.is_file() or destination.is_symlink():
        raise ValueError("Expected the packaged OpenSSL regular file")
    # jpackage recursively re-signs this already linker-signed input. Restore
    # the verified original, then seal the outer bundle without rewriting it.
    shutil.copy2(source, destination)


def sign_and_verify(image, signing_identity="-"):
    # Explicit '-' never queries, creates, imports or unlocks a signing keychain.
    # A named local identity (e.g. "NemessixPaste Local Development") gives a
    # stable Designated Requirement across local rebuilds so macOS Keychain and
    # Accessibility permissions survive version updates.
    # Nested components are already signed by jpackage/the pinned linker input.
    # Do not recursively rewrite their bytes; verify every nested seal below.
    identity = signing_identity.strip() if signing_identity else "-"
    subprocess.run([
        "/usr/bin/codesign", "--force", "--options", "runtime",
        "--timestamp=none", "--generate-entitlement-der",
        "--preserve-metadata=entitlements,flags", "--sign", identity, str(image),
    ], check=True)
    subprocess.run(["/usr/bin/codesign", "--verify", "--deep", "--strict", str(image)], check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--image", required=True, type=Path)
    parser.add_argument("--version", required=True)
    parser.add_argument("--build", required=True)
    parser.add_argument("--crypto-input", required=True, type=Path)
    parser.add_argument("--crypto-sha256", required=True)
    parser.add_argument("--signing-identity", default="-")
    args = parser.parse_args()
    finalize(args.image, args.version, args.build)
    restore_pinned_crypto(args.image, args.crypto_input, args.crypto_sha256)
    sign_and_verify(args.image, args.signing_identity)
    mode = "ad-hoc signature only" if args.signing_identity == "-" else f"signed with '{args.signing_identity}'"
    print(f"Verified NemessixPaste product version {args.version}, macOS build {args.build}; {mode}.")

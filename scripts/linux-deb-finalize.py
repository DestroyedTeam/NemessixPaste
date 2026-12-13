#!/usr/bin/env python3
"""Finalize and verify the Linux Debian (.deb) package produced by jpackage.

Fixes jpackage packaging gaps so the .deb meets Debian/Ubuntu desktop standards:
- Restores 0755 permissions on bundled CLI (`nemessixpaste-cli`) and `start.sh`.
- Wires `/usr/bin/nemessixpaste` symlink to the bundled CLI.
- Installs a clean `/usr/share/applications/com.destroyedteam.nemessixpaste.desktop`
  with `StartupWMClass=NemessixPaste`, `Categories=Utility;`, and `Icon=nemessixpaste`,
  removing jpackage's `Categories=Unknown` desktop file and `xdg-desktop-menu` hacks.
- Installs the application PNG icon under `/usr/share/icons/hicolor/512x512/apps/`
  and `/usr/share/pixmaps/`.
- Normalizes `DEBIAN/control` (`Version`, `Section`, `Maintainer`, `Homepage`,
  `Description`, and dynamically loaded Debian 12/13 & Ubuntu 22.04/24.04 runtime
  `Depends`).
- Verifies pinned OpenSSL `libcrypto.so.3` SHA-256 when provided.
"""

import argparse
import hashlib
import importlib.util
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import tempfile

DESKTOP_ID = "com.destroyedteam.nemessixpaste"
MAINTAINER = "DestroyedTeam <opensource@destroyedteam.com>"
HOMEPAGE = "https://github.com/DestroyedTeam/NemessixPaste"
SHORT_DESCRIPTION = "Local-first cross-device clipboard manager"
LONG_DESCRIPTION = (
    " NemessixPaste synchronizes clipboard history across your local devices\n"
    " over LAN with end-to-end encryption and zero cloud dependency."
)

# Dynamically loaded via JNA / AWT / system tray on Debian 12/13 and Ubuntu 22.04/24.04+.
RUNTIME_DEPENDS = (
    "libgtk-3-0t64 | libgtk-3-0",
    "libayatana-appindicator3-1 | libappindicator3-1",
    "libxkbcommon-x11-0",
    "libxtst6",
    "libxi6",
    "libgl1",
    "libegl1",
)

CLI_REL_PATH = Path("opt/nemessixpaste/lib/app/resources/bin/nemessixpaste-cli")
START_HELPER_REL_PATH = Path("opt/nemessixpaste/lib/app/resources/bin/start.sh")
CRYPTO_REL_PATH = Path("opt/nemessixpaste/lib/runtime/lib/libcrypto.so.3")
LAUNCHER_ABS_PATH = "/opt/nemessixpaste/bin/NemessixPaste"
CLI_ABS_PATH = "/" + CLI_REL_PATH.as_posix()


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def to_debian_version(release_version: str) -> str:
    """Convert SemVer prerelease (0.0.1-preview.3) to Debian sorting (0.0.1~preview.3)."""
    version = release_version.strip().removeprefix("v")
    if not re.fullmatch(r"[0-9]+(\.[0-9]+)*(-[A-Za-z0-9.+~]+)?", version):
        raise ValueError(f"Unsupported version string for Debian package: {release_version!r}")
    if "-" in version:
        base, pre = version.split("-", 1)
        return f"{base}~{pre}"
    return version


def merge_depends(existing_line: str) -> str:
    """Merge existing dpkg-shlibdeps dependencies with dynamically loaded runtime libs."""
    existing = [item.strip() for item in existing_line.split(",") if item.strip()]
    seen_keys = {item.split()[0].split("|")[0].strip() for item in existing}
    merged = list(existing)
    for dep in RUNTIME_DEPENDS:
        primary = dep.split("|")[0].split()[0].strip()
        alternatives = {part.strip().split()[0] for part in dep.split("|")}
        if primary in seen_keys or (alternatives & seen_keys):
            continue
        merged.append(dep)
        seen_keys.update(alternatives)
    return ", ".join(merged)


def patch_control_text(control_text: str, release_version: str | None = None) -> str:
    """Normalize Debian control fields while preserving Package, Architecture, Installed-Size, etc."""
    lines = control_text.splitlines()
    result: list[str] = []
    i = 0
    seen_fields: set[str] = set()
    deb_version = to_debian_version(release_version) if release_version else None

    while i < len(lines):
        line = lines[i]
        if ":" in line and not line[0].isspace():
            key, _, value = line.partition(":")
            key_lower = key.lower()
            i += 1
            # Consume continuation lines belonging to this field.
            continuations: list[str] = []
            while i < len(lines) and (lines[i].startswith(" ") or lines[i].startswith("\t")):
                continuations.append(lines[i])
                i += 1

            seen_fields.add(key_lower)
            if key_lower == "version" and deb_version is not None:
                result.append(f"Version: {deb_version}")
            elif key_lower == "section":
                result.append("Section: utils")
            elif key_lower == "maintainer":
                result.append(f"Maintainer: {MAINTAINER}")
            elif key_lower == "homepage":
                result.append(f"Homepage: {HOMEPAGE}")
            elif key_lower == "depends":
                full_value = value.strip()
                if continuations:
                    full_value = " ".join([full_value] + [c.strip() for c in continuations]).strip()
                result.append(f"Depends: {merge_depends(full_value)}")
            elif key_lower == "description":
                result.append(f"Description: {SHORT_DESCRIPTION}")
                result.extend(LONG_DESCRIPTION.splitlines())
            else:
                result.append(f"{key}:{value}")
                result.extend(continuations)
        else:
            if line.strip():
                result.append(line)
            i += 1

    # Ensure required metadata fields exist even if jpackage omitted them.
    insert_at = len(result)
    for idx, line in enumerate(result):
        if line.lower().startswith("description:"):
            insert_at = idx
            break

    missing: list[str] = []
    if "section" not in seen_fields:
        missing.append("Section: utils")
    if "maintainer" not in seen_fields:
        missing.append(f"Maintainer: {MAINTAINER}")
    if "homepage" not in seen_fields:
        missing.append(f"Homepage: {HOMEPAGE}")
    if "depends" not in seen_fields:
        missing.append(f"Depends: {merge_depends('')}")
    result[insert_at:insert_at] = missing

    if "description" not in seen_fields:
        result.append(f"Description: {SHORT_DESCRIPTION}")
        result.extend(LONG_DESCRIPTION.splitlines())

    return "\n".join(result) + "\n"


def render_desktop_entry() -> str:
    return (
        "[Desktop Entry]\n"
        "Type=Application\n"
        "Name=NemessixPaste\n"
        f"Comment={SHORT_DESCRIPTION}\n"
        f"Exec={LAUNCHER_ABS_PATH}\n"
        "Icon=nemessixpaste\n"
        "Terminal=false\n"
        "NoDisplay=false\n"
        "Categories=Utility;\n"
        "StartupWMClass=NemessixPaste\n"
    )


def render_postinst() -> str:
    return (
        "#!/bin/sh\n"
        "set -e\n"
        "if [ \"$1\" = \"configure\" ]; then\n"
        "    if command -v update-desktop-database >/dev/null 2>&1; then\n"
        "        update-desktop-database -q /usr/share/applications || true\n"
        "    fi\n"
        "    if command -v gtk-update-icon-cache >/dev/null 2>&1; then\n"
        "        gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true\n"
        "    fi\n"
        "fi\n"
    )


def render_postrm() -> str:
    return (
        "#!/bin/sh\n"
        "set -e\n"
        "if command -v update-desktop-database >/dev/null 2>&1; then\n"
        "    update-desktop-database -q /usr/share/applications || true\n"
        "fi\n"
        "if command -v gtk-update-icon-cache >/dev/null 2>&1; then\n"
        "    gtk-update-icon-cache -q -t -f /usr/share/icons/hicolor || true\n"
        "fi\n"
    )


def _verify_rust_core_in_tree(root: Path, rust_core_target: str) -> None:
    guard_path = Path(__file__).resolve().with_name("packaged-runtime-guard.py")
    spec = importlib.util.spec_from_file_location("packaged_runtime_guard", guard_path)
    if spec is None or spec.loader is None:
        raise RuntimeError(f"Unable to load packaged-runtime-guard.py from {guard_path}")
    guard = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(guard)
    guard.verify_rust_core_package(root, rust_core_target)


def finalize_extracted_tree(
    root: Path,
    icon_source: Path,
    release_version: str | None = None,
    crypto_sha256: str | None = None,
    rust_core_target: str | None = None,
) -> None:
    """Apply all Debian packaging fixes to an extracted .deb staging tree."""
    debian_dir = root / "DEBIAN"
    control_file = debian_dir / "control"
    if not control_file.is_file():
        raise ValueError(f"Missing DEBIAN/control in {root}")

    # 1. Verify and chmod bundled CLI and restart helper.
    for rel in (CLI_REL_PATH, START_HELPER_REL_PATH):
        target = root / rel
        if not target.is_file() or target.stat().st_size == 0:
            raise ValueError(f"Missing or empty packaged binary/script: {rel}")
        target.chmod(0o755)

    # 2. Verify pinned OpenSSL libcrypto if requested.
    if crypto_sha256 is not None:
        crypto_file = root / CRYPTO_REL_PATH
        if not crypto_file.is_file():
            raise ValueError(f"Missing packaged OpenSSL library: {CRYPTO_REL_PATH}")
        actual = sha256_file(crypto_file)
        if actual != crypto_sha256:
            raise ValueError(
                f"Packaged OpenSSL SHA-256 mismatch: expected {crypto_sha256}, got {actual}"
            )

    # 2b. Verify matching-architecture native Rust core library if requested.
    if rust_core_target is not None:
        _verify_rust_core_in_tree(root, rust_core_target)

    # 3. Wire /usr/bin/nemessixpaste symlink to bundled CLI.
    usr_bin = root / "usr/bin"
    usr_bin.mkdir(parents=True, exist_ok=True)
    cli_symlink = usr_bin / "nemessixpaste"
    if cli_symlink.is_symlink() or cli_symlink.exists():
        cli_symlink.unlink()
    cli_symlink.symlink_to(CLI_ABS_PATH)

    # 4. Remove jpackage's broken desktop file (Categories=Unknown) and install proper desktop entry.
    for stale in (root / "opt/nemessixpaste/lib").glob("*.desktop"):
        stale.unlink()
    apps_dir = root / "usr/share/applications"
    apps_dir.mkdir(parents=True, exist_ok=True)
    desktop_file = apps_dir / f"{DESKTOP_ID}.desktop"
    desktop_file.write_text(render_desktop_entry(), encoding="utf-8")
    desktop_file.chmod(0o644)

    # 5. Install application icon into freedesktop icon paths.
    if not icon_source.is_file() or icon_source.stat().st_size == 0:
        raise ValueError(f"Missing application icon: {icon_source}")
    for rel_icon in (
        Path("usr/share/icons/hicolor/512x512/apps/nemessixpaste.png"),
        Path("usr/share/pixmaps/nemessixpaste.png"),
    ):
        dest = root / rel_icon
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(icon_source, dest)
        dest.chmod(0o644)

    # 6. Patch DEBIAN/control and maintainer scripts.
    control_file.write_text(
        patch_control_text(control_file.read_text(encoding="utf-8"), release_version),
        encoding="utf-8",
    )
    control_file.chmod(0o644)

    # Remove jpackage's prerm (which invoked xdg-desktop-menu uninstall on deleted .desktop).
    prerm = debian_dir / "prerm"
    if prerm.exists():
        prerm.unlink()

    postinst = debian_dir / "postinst"
    postinst.write_text(render_postinst(), encoding="utf-8")
    postinst.chmod(0o755)

    postrm = debian_dir / "postrm"
    postrm.write_text(render_postrm(), encoding="utf-8")
    postrm.chmod(0o755)

    # Normalize all directory and file permissions regardless of the builder's umask:
    # - Directories: 0755 (never 0770/0775 on /usr/bin, /opt/nemessixpaste, etc.).
    # - Executable payload files: 0755; non-executable payload files: 0644.
    # Stripping group/world write bits is also required by GNOME Companion's strict
    # root-owned executable ancestor verification ((mode & 0o022) == 0).
    for path in root.rglob("*"):
        if path.is_symlink():
            continue
        if path.is_dir():
            path.chmod(0o755)
        elif path.is_file():
            rel = path.relative_to(root)
            if rel.parts and rel.parts[0] == "DEBIAN":
                continue
            mode = stat.S_IMODE(path.stat().st_mode)
            path.chmod(0o755 if (mode & stat.S_IXUSR) else 0o644)
    debian_dir.chmod(0o755)

    # Recompute DEBIAN/md5sums if present so dpkg --verify stays clean.
    md5sums = debian_dir / "md5sums"
    if md5sums.exists():
        entries: list[str] = []
        for path in sorted(root.rglob("*")):
            if path.is_symlink() or not path.is_file():
                continue
            rel = path.relative_to(root)
            if rel.parts and rel.parts[0] == "DEBIAN":
                continue
            digest = hashlib.md5(path.read_bytes()).hexdigest()
            entries.append(f"{digest}  {rel.as_posix()}")
        md5sums.write_text("\n".join(entries) + "\n", encoding="utf-8")
        md5sums.chmod(0o644)


def verify_deb(deb_path: Path) -> None:
    """Verify the repacked .deb metadata, file permissions, symlink, and desktop entry."""
    info = subprocess.check_output(["dpkg-deb", "-f", str(deb_path)], text=True)
    for required in (
        "Package: nemessixpaste",
        "Section: utils",
        f"Maintainer: {MAINTAINER}",
        "libgtk-3-0t64 | libgtk-3-0",
        "libayatana-appindicator3-1 | libappindicator3-1",
        "libxkbcommon-x11-0",
    ):
        if required not in info:
            raise ValueError(f".deb control missing {required!r}:\n{info}")

    listing = subprocess.check_output(["dpkg-deb", "-c", str(deb_path)], text=True)
    checks = [
        (r"^-rwxr-xr-x .*\./opt/nemessixpaste/lib/app/resources/bin/nemessixpaste-cli$", "CLI 0755 permission"),
        (r"^-rwxr-xr-x .*\./opt/nemessixpaste/lib/app/resources/bin/start\.sh$", "start.sh 0755 permission"),
        (r"^l.* \./usr/bin/nemessixpaste -> /opt/nemessixpaste/lib/app/resources/bin/nemessixpaste-cli$", "/usr/bin/nemessixpaste symlink"),
        (rf"^-rw-r--r-- .*\./usr/share/applications/{re.escape(DESKTOP_ID)}\.desktop$", "freedesktop desktop entry"),
        (r"^-rw-r--r-- .*\./usr/share/icons/hicolor/512x512/apps/nemessixpaste\.png$", "hicolor icon"),
        (r"^-rw-r--r-- .*\./usr/share/pixmaps/nemessixpaste\.png$", "pixmap icon"),
    ]
    for pattern, label in checks:
        if not re.search(pattern, listing, re.M):
            raise ValueError(f".deb archive missing expected {label}")
    for line in listing.splitlines():
        if line.startswith("d") and not line.startswith("drwxr-xr-x "):
            raise ValueError(f".deb archive has non-0755 directory permission: {line}")
        if line.startswith("-") and not (line.startswith("-rw-r--r-- ") or line.startswith("-rwxr-xr-x ")):
            raise ValueError(f".deb archive has non-standard file permission: {line}")
    if "nemessixpaste-NemessixPaste.desktop" in listing:
        raise ValueError(".deb archive still contains stale jpackage desktop file")


def finalize_deb(
    deb_path: Path,
    icon_source: Path,
    release_version: str | None = None,
    crypto_sha256: str | None = None,
    rust_core_target: str | None = None,
) -> None:
    deb_path = deb_path.resolve()
    if not deb_path.is_file():
        raise ValueError(f"Missing .deb package: {deb_path}")

    with tempfile.TemporaryDirectory(prefix="nemessixpaste-deb-") as tmp:
        stage = Path(tmp) / "pkg"
        subprocess.run(["dpkg-deb", "-R", str(deb_path), str(stage)], check=True)
        finalize_extracted_tree(
            stage,
            icon_source=icon_source.resolve(),
            release_version=release_version,
            crypto_sha256=crypto_sha256,
            rust_core_target=rust_core_target,
        )
        rebuilt = Path(tmp) / deb_path.name
        subprocess.run(
            ["dpkg-deb", "--root-owner-group", "-Zxz", "-b", str(stage), str(rebuilt)],
            check=True,
        )
        verify_deb(rebuilt)
        shutil.move(str(rebuilt), str(deb_path))
    print(f"Finalized and verified Debian package: {deb_path}")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--deb", type=Path, required=True, help="Path to jpackage-generated .deb file")
    parser.add_argument("--icon", type=Path, required=True, help="Path to application PNG icon")
    parser.add_argument("--version", default=None, help="Release version (e.g. 0.0.1-preview.3)")
    parser.add_argument("--crypto-sha256", default=None, help="Expected pinned OpenSSL libcrypto.so.3 SHA-256")
    parser.add_argument(
        "--rust-core-target",
        default=None,
        help="Expected JNA/Rust core target inside the .deb (e.g. linux-aarch64 or linux-x86-64)",
    )
    args = parser.parse_args()
    finalize_deb(
        deb_path=args.deb,
        icon_source=args.icon,
        release_version=args.version,
        crypto_sha256=args.crypto_sha256,
        rust_core_target=args.rust_core_target,
    )


if __name__ == "__main__":
    main()

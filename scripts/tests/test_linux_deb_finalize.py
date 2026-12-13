import importlib.util
import os
from pathlib import Path
import stat
import struct
import tempfile
import unittest
import zipfile

SPEC = importlib.util.spec_from_file_location(
    "linux_deb_finalize",
    Path(__file__).resolve().parents[1] / "linux-deb-finalize.py",
)
deb_finalize = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(deb_finalize)


class LinuxDebFinalizeTest(unittest.TestCase):
    def test_semver_prerelease_converts_to_debian_tilde_version(self):
        self.assertEqual("0.0.1~preview.3", deb_finalize.to_debian_version("0.0.1-preview.3"))
        self.assertEqual("0.0.1~preview.3", deb_finalize.to_debian_version("v0.0.1-preview.3"))
        self.assertEqual("1.2.3", deb_finalize.to_debian_version("1.2.3"))
        for bad in ("", "0.0.1 preview", "not-a-version", "0.0.1\nInject: x"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                deb_finalize.to_debian_version(bad)

    def test_patch_control_normalizes_metadata_and_merges_depends_without_duplicates(self):
        raw_control = (
            "Package: nemessixpaste\n"
            "Version: 0.0.1\n"
            "Section: misc\n"
            "Maintainer: Unknown <Unknown>\n"
            "Priority: optional\n"
            "Architecture: arm64\n"
            "Provides: nemessixpaste\n"
            "Description: NemessixPaste\n"
            "Depends: libc6 (>= 2.38), libxtst6, libgtk-3-0t64 (>= 3.24)\n"
        )
        patched = deb_finalize.patch_control_text(raw_control, "0.0.1-preview.3")
        self.assertIn("Version: 0.0.1~preview.3\n", patched)
        self.assertIn("Section: utils\n", patched)
        self.assertIn(f"Maintainer: {deb_finalize.MAINTAINER}\n", patched)
        self.assertIn(f"Homepage: {deb_finalize.HOMEPAGE}\n", patched)
        self.assertIn("libayatana-appindicator3-1 | libappindicator3-1", patched)
        self.assertIn("libxkbcommon-x11-0", patched)
        self.assertIn("libxi6", patched)
        self.assertIn("libgl1", patched)
        self.assertIn("libegl1", patched)
        # Already satisfied in existing Depends — must not be duplicated.
        self.assertEqual(1, patched.count("libxtst6"))
        self.assertEqual(1, patched.count("libgtk-3-0t64"))
        self.assertIn(f"Description: {deb_finalize.SHORT_DESCRIPTION}\n", patched)

    def test_finalize_extracted_tree_fixes_permissions_symlink_desktop_entry_icons_and_scripts(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "pkg"
            (root / "DEBIAN").mkdir(parents=True)
            (root / "DEBIAN/control").write_text(
                "Package: nemessixpaste\n"
                "Version: 0.0.1\n"
                "Section: misc\n"
                "Maintainer: Unknown <Unknown>\n"
                "Architecture: amd64\n"
                "Depends: libc6\n"
                "Description: NemessixPaste\n",
                encoding="utf-8",
            )
            (root / "DEBIAN/prerm").write_text("#!/bin/sh\nxdg-desktop-menu uninstall stale\n", encoding="utf-8")
            (root / "DEBIAN/md5sums").write_text("deadbeef  old\n", encoding="utf-8")

            cli = root / deb_finalize.CLI_REL_PATH
            cli.parent.mkdir(parents=True)
            cli.write_bytes(b"#!/bin/sh\necho cli\n")
            cli.chmod(0o644)

            helper = root / deb_finalize.START_HELPER_REL_PATH
            helper.write_bytes(b"#!/bin/sh\necho start\n")
            helper.chmod(0o644)

            crypto = root / deb_finalize.CRYPTO_REL_PATH
            crypto.parent.mkdir(parents=True)
            crypto.write_bytes(b"synthetic-openssl-bytes")

            stale_desktop = root / "opt/nemessixpaste/lib/nemessixpaste-NemessixPaste.desktop"
            stale_desktop.parent.mkdir(parents=True, exist_ok=True)
            stale_desktop.write_text("[Desktop Entry]\nCategories=Unknown\n", encoding="utf-8")

            icon_src = Path(directory) / "application_icon.png"
            icon_src.write_bytes(b"\x89PNG\r\n\x1a\nfake-icon")

            old_umask = os.umask(0o077)
            try:
                deb_finalize.finalize_extracted_tree(
                    root,
                    icon_source=icon_src,
                    release_version="0.0.1-preview.3",
                    crypto_sha256=deb_finalize.sha256_file(crypto),
                )
            finally:
                os.umask(old_umask)

            if os.name != "nt":
                for dir_rel in (
                    "DEBIAN",
                    "usr",
                    "usr/bin",
                    "usr/share",
                    "usr/share/applications",
                    "usr/share/icons/hicolor/512x512/apps",
                    "usr/share/pixmaps",
                ):
                    self.assertEqual(0o755, stat.S_IMODE((root / dir_rel).stat().st_mode), dir_rel)

                self.assertEqual(0o755, stat.S_IMODE(cli.stat().st_mode))
                self.assertEqual(0o755, stat.S_IMODE(helper.stat().st_mode))
            symlink = root / "usr/bin/nemessixpaste"
            self.assertTrue(symlink.is_symlink())
            self.assertEqual(deb_finalize.CLI_ABS_PATH, os.readlink(symlink).replace("\\", "/"))
            self.assertFalse(stale_desktop.exists())

            desktop = root / f"usr/share/applications/{deb_finalize.DESKTOP_ID}.desktop"
            self.assertTrue(desktop.is_file())
            desktop_text = desktop.read_text(encoding="utf-8")
            self.assertIn("StartupWMClass=NemessixPaste\n", desktop_text)
            self.assertIn("Categories=Utility;\n", desktop_text)
            self.assertIn("Icon=nemessixpaste\n", desktop_text)
            self.assertIn("Exec=/opt/nemessixpaste/bin/NemessixPaste\n", desktop_text)

            for icon_rel in (
                "usr/share/icons/hicolor/512x512/apps/nemessixpaste.png",
                "usr/share/pixmaps/nemessixpaste.png",
            ):
                self.assertEqual(icon_src.read_bytes(), (root / icon_rel).read_bytes())

            self.assertFalse((root / "DEBIAN/prerm").exists())
            self.assertTrue((root / "DEBIAN/postinst").is_file())
            self.assertTrue((root / "DEBIAN/postrm").is_file())
            if os.name != "nt":
                self.assertEqual(0o755, stat.S_IMODE((root / "DEBIAN/postinst").stat().st_mode))
                self.assertEqual(0o755, stat.S_IMODE((root / "DEBIAN/postrm").stat().st_mode))

            md5sums = (root / "DEBIAN/md5sums").read_text(encoding="utf-8")
            self.assertIn(f"usr/share/applications/{deb_finalize.DESKTOP_ID}.desktop", md5sums)
            self.assertNotIn("DEBIAN/", md5sums)

    def test_crypto_sha256_mismatch_fails_closed(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "pkg"
            (root / "DEBIAN").mkdir(parents=True)
            (root / "DEBIAN/control").write_text("Package: nemessixpaste\n", encoding="utf-8")
            for rel in (deb_finalize.CLI_REL_PATH, deb_finalize.START_HELPER_REL_PATH, deb_finalize.CRYPTO_REL_PATH):
                p = root / rel
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_bytes(b"payload")
            icon_src = Path(directory) / "icon.png"
            icon_src.write_bytes(b"icon")
            with self.assertRaisesRegex(ValueError, "OpenSSL SHA-256 mismatch"):
                deb_finalize.finalize_extracted_tree(
                    root,
                    icon_source=icon_src,
                    crypto_sha256="0" * 64,
                )

    def test_rust_core_target_verification_accepts_matching_arm64_and_rejects_x64_only(self):
        def make_elf64(e_machine: int) -> bytes:
            header = bytearray(64)
            header[0:4] = b"\x7fELF"
            header[4] = 2
            header[5] = 1
            header[6] = 1
            struct.pack_into("<H", header, 18, e_machine)
            return bytes(header)

        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "pkg"
            (root / "DEBIAN").mkdir(parents=True)
            (root / "DEBIAN/control").write_text(
                "Package: nemessixpaste\nVersion: 0.3.4\nArchitecture: arm64\nDepends: libc6\nDescription: NemessixPaste\n",
                encoding="utf-8",
            )
            for rel in (deb_finalize.CLI_REL_PATH, deb_finalize.START_HELPER_REL_PATH, deb_finalize.CRYPTO_REL_PATH):
                p = root / rel
                p.parent.mkdir(parents=True, exist_ok=True)
                p.write_bytes(b"payload")
            icon_src = Path(directory) / "icon.png"
            icon_src.write_bytes(b"\x89PNG\r\n\x1a\nfake-icon")

            jar_path = root / "opt/nemessixpaste/lib/app/app-desktop-0.3.4.jar"
            jar_path.parent.mkdir(parents=True, exist_ok=True)

            # Missing linux-aarch64 (only linux-x86-64 present) must fail closed
            with zipfile.ZipFile(jar_path, "w") as zf:
                zf.writestr("linux-x86-64/libnemessix_core.so", make_elf64(0x003E))
            with self.assertRaisesRegex(ValueError, "No Rust core library"):
                deb_finalize.finalize_extracted_tree(
                    root,
                    icon_source=icon_src,
                    rust_core_target="linux-aarch64",
                )

            # Matching linux-aarch64 ELF succeeds
            with zipfile.ZipFile(jar_path, "w") as zf:
                zf.writestr("linux-aarch64/libnemessix_core.so", make_elf64(0x00B7))
            deb_finalize.finalize_extracted_tree(
                root,
                icon_source=icon_src,
                rust_core_target="linux-aarch64",
            )


if __name__ == "__main__":
    unittest.main()

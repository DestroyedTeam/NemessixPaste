import importlib.util
import io
import json
from pathlib import Path
import struct
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import zipfile

SPEC = importlib.util.spec_from_file_location("preview_package", Path(__file__).resolve().parents[1] / "preview-package.py")
preview = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(preview)


class PreviewPackageTest(unittest.TestCase):
    def test_windows_accessibility_module_and_native_bridges_are_required(self):
        with tempfile.TemporaryDirectory() as directory:
            runtime = Path(directory) / "runtime"
            runtime.mkdir()
            for modules in (None, "java.base java.desktop", "java.base jdk.accessibility.extra"):
                if modules is not None:
                    (runtime / "release").write_text(f'MODULES="{modules}"\n')
                with self.subTest(modules=modules), self.assertRaisesRegex(ValueError, "missing jdk.accessibility"):
                    preview.verify_windows_accessibility(directory)
            (runtime / "release").write_text('JAVA_VERSION="21.0.9"\nMODULES="java.base java.desktop jdk.accessibility"\n')
            (runtime / "bin").mkdir()
            for name in ("javaaccessbridge.dll", "windowsaccessbridge-64.dll"):
                with self.subTest(missing=name), self.assertRaisesRegex(ValueError, "missing Java Access Bridge"):
                    preview.verify_windows_accessibility(directory)
                (runtime / "bin" / name).write_bytes(b"")
                with self.subTest(empty=name), self.assertRaisesRegex(ValueError, "missing Java Access Bridge"):
                    preview.verify_windows_accessibility(directory)
                (runtime / "bin" / name).write_bytes(b"synthetic container test, not a real native binary")
            preview.verify_windows_accessibility(directory)

    def test_smoke_keeps_macos_keychain_home_but_isolates_application_data(self):
        with patch.dict(preview.os.environ, {"HOME": "/runner-home"}, clear=True):
            for target in preview.TARGETS:
                env = preview.smoke_environment(target, Path("isolated home"), Path("isolated data"))
                self.assertEqual('-Duser.home="isolated home"', env["JAVA_TOOL_OPTIONS"])
                self.assertEqual("isolated data", env["NEMESSIXPASTE_USER_DATA_DIR"])
                self.assertEqual("/runner-home" if target.startswith("macos-") else "isolated home", env["HOME"])
            self.assertEqual({"HOME": "/runner-home"}, dict(preview.os.environ))

    def test_macos_smoke_refuses_personal_and_self_hosted_keychains(self):
        for env in ({}, {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "self-hosted"}):
            with patch.dict(preview.os.environ, env, clear=True), patch.object(preview.subprocess, "run") as run:
                with self.assertRaisesRegex(RuntimeError, "personal Keychain"):
                    preview.require_disposable_macos_runner()
                run.assert_not_called()

    def test_disposable_macos_keychain_preflight_is_read_only(self):
        with patch.dict(preview.os.environ, {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted"}, clear=True), patch.object(preview.subprocess, "run") as run:
            preview.require_disposable_macos_runner()
        run.assert_called_once_with(["/usr/bin/security", "default-keychain", "-d", "user"], check=True, capture_output=True, timeout=10)

    def test_versioned_preview_tag_only(self):
        tag = preview.default_tag()
        base_version = preview.version_properties()["version"]
        self.assertEqual(base_version, preview.validate_tag(tag))
        self.assertEqual(base_version, preview.validate_tag(f"v{base_version}"))
        self.assertEqual(base_version, preview.validate_tag(f"v{base_version}-preview.1"))
        self.assertEqual(tag, "v" + preview.release_version())
        for invalid in ("v2.2.0-preview.1", "v2.2.0", "main", "beta", "v0.0.2-preview.1", f"v{base_version}-preview.0", tag + "\n", tag + ";echo x"):
            with self.subTest(tag=invalid), self.assertRaises(ValueError):
                preview.validate_tag(invalid)

    def test_windows_resources_and_runtime_have_different_roots(self):
        paths = preview.layout(Path("image"), "windows-x64")
        self.assertEqual(Path("image/runtime/bin/libcrypto-3-x64.dll").resolve(), paths["crypto"])
        self.assertEqual(Path("image/app/resources/bin/nemessixpaste-cli.exe").resolve(), paths["cli"])
        self.assertEqual(Path("image/runtime/bin/server/jvm.dll").resolve(), paths["jvm"])
        self.assertEqual(Path("image/app/resources/bin/start.bat").resolve(), paths["restartHelper"])
        self.assertEqual(Path("image/app/NemessixPaste.cfg").resolve(), paths["launcherConfig"])

    def test_linux_resources_and_runtime_have_different_roots(self):
        paths = preview.layout(Path("image"), "linux-x64")
        self.assertEqual(Path("image/lib/runtime/lib/libcrypto.so.3").resolve(), paths["crypto"])
        self.assertEqual(Path("image/lib/app/resources/bin/nemessixpaste-cli").resolve(), paths["cli"])
        self.assertEqual(Path("image/lib/runtime/lib/server/libjvm.so").resolve(), paths["jvm"])
        self.assertEqual(Path("image/lib/app/resources/bin/start.sh").resolve(), paths["restartHelper"])
        self.assertEqual(Path("image/lib/app/NemessixPaste.cfg").resolve(), paths["launcherConfig"])

    def test_linux_arm64_uses_pinned_native_runtime_and_linux_layout(self):
        self.assertEqual(("linux-aarch64", "lib", ""), preview.TARGETS["linux-arm64"])
        self.assertEqual(preview.layout(Path("image"), "linux-x64"), preview.layout(Path("image"), "linux-arm64"))
        pins = preview.yaml.safe_load((preview.ROOT / "app/openssl.yaml").read_text())["openssl"]["targets"]
        self.assertNotEqual(pins["linux-x64"]["sha256"], pins["linux-arm64"]["sha256"])

    def test_native_host_architecture_aliases_and_mismatches(self):
        for machine, arch in (("arm64", "arm64"), ("aarch64", "arm64"), ("AMD64", "x64"), ("x86_64", "x64"), ("x64", "x64")):
            for target in preview.TARGETS:
                with self.subTest(machine=machine, target=target), patch.object(preview.platform, "machine", return_value=machine):
                    if target.endswith("-" + arch):
                        preview.validate_host_architecture(target)
                    else:
                        with self.assertRaisesRegex(ValueError, "does not match"):
                            preview.validate_host_architecture(target)
        for machine in ("i686", "riscv64", ""):
            with patch.object(preview.platform, "machine", return_value=machine):
                with self.assertRaisesRegex(ValueError, "Unsupported host architecture"):
                    preview.validate_host_architecture("linux-x64")

    def test_macos_bundle_paths_and_native_architecture(self):
        paths = preview.layout(Path("NemessixPaste.app"), "macos-arm64")
        self.assertEqual(Path("NemessixPaste.app/Contents/MacOS/NemessixPaste").resolve(), paths["launcher"])
        self.assertEqual(Path("NemessixPaste.app/Contents/runtime/Contents/Home/lib/libcrypto.3.dylib").resolve(), paths["crypto"])
        self.assertNotIn("restartHelper", paths)
        self.assertEqual(Path("NemessixPaste.app/Contents/app/NemessixPaste.cfg").resolve(), paths["launcherConfig"])

    def test_missing_payload_fails_closed(self):
        with tempfile.TemporaryDirectory() as directory:
            with self.assertRaisesRegex(ValueError, "Missing packaged launcher"):
                preview.verify(directory, "linux-x64")

    def test_mismatched_crypto_fails_closed(self):
        with tempfile.TemporaryDirectory() as directory:
            for file in preview.layout(directory, "linux-x64").values():
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_bytes(b"not a valid pinned binary")
            with self.assertRaisesRegex(ValueError, "OpenSSL differs"):
                preview.verify(directory, "linux-x64")

    def test_macos_never_accepts_unpinned_crypto(self):
        with tempfile.TemporaryDirectory() as directory:
            for file in preview.layout(directory, "macos-arm64").values():
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_bytes(b"arbitrary replacement code")
            with self.assertRaisesRegex(ValueError, "Packaged OpenSSL"):
                preview.verify(directory, "macos-arm64")

    def test_archive_carries_source_and_full_runtime(self):
        for target in preview.TARGETS:
            with self.subTest(target=target), tempfile.TemporaryDirectory() as directory:
                image = Path(directory) / "NemessixPaste"
                paths = preview.layout(image, target)
                for file in paths.values():
                    file.parent.mkdir(parents=True, exist_ok=True)
                    file.write_bytes(b"synthetic test payload")
                    file.chmod(0o755)
                output = Path(directory) / "output"
                # The archive unit test must also run in a verified source
                # export without Git installed; real provenance is checked by
                # the native build/acceptance pipeline, not this fake image.
                revision = "a" * 40
                with patch.object(preview, "verify", return_value=paths) as check, patch.object(preview.subprocess, "check_output", return_value=revision) as git:
                    preview.package(image, target, preview.default_tag(), output)
                    self.assertEqual(2, check.call_count)
                    git.assert_called_once_with(["git", "rev-parse", "HEAD"], cwd=preview.ROOT, text=True)
                manifest = json.loads(next(output.glob("NemessixPaste-*.json")).read_text())
                self.assertEqual(preview.release_version(), manifest["version"])
                self.assertEqual("PRODUCTION", manifest["appEnvironment"])
                if target.startswith("macos-"):
                    self.assertFalse((image / "BUILD-INFO.json").exists(), "Do not mutate a signed .app")
                self.assertEqual("ad-hoc" if target.startswith("macos-") else "unsigned", manifest["signing"])
                self.assertEqual(revision, manifest["sourceCommit"])
                self.assertEqual(set(paths), set(manifest["files"]))
                self.assertEqual(1, len(list(output.glob("*.sha256"))))
                self.assertTrue((output / f"SHA256SUMS-{preview.default_tag()}-{target}.txt").is_file())
                self.assertFalse((output / "verify-extracted").exists())

    def test_package_with_installer_emits_checksums_and_manifest_entry(self):
        with tempfile.TemporaryDirectory() as directory:
            image = Path(directory) / "NemessixPaste"
            paths = preview.layout(image, "windows-x64")
            for file in paths.values():
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_bytes(b"synthetic test payload")
            installer = Path(directory) / "NemessixPaste-0.0.1.msi"
            installer.write_bytes(b"synthetic-msi-payload")
            output = Path(directory) / "output"
            revision = "b" * 40
            with patch.object(preview, "verify", return_value=paths), patch.object(preview.subprocess, "check_output", return_value=revision):
                preview.package(image, "windows-x64", preview.default_tag(), output, installer=installer)
            packaged_msi = output / f"NemessixPaste-{preview.default_tag()}-windows-x64.msi"
            self.assertTrue(packaged_msi.is_file())
            self.assertTrue((output / f"{packaged_msi.name}.sha256").is_file())
            manifest = json.loads((output / f"NemessixPaste-{preview.default_tag()}-windows-x64.json").read_text())
            self.assertEqual(packaged_msi.name, manifest["installer"]["filename"])
            self.assertEqual(preview.digest(installer), manifest["installer"]["sha256"])
            sums = (output / f"SHA256SUMS-{preview.default_tag()}-windows-x64.txt").read_text()
            self.assertIn(f"NemessixPaste-{preview.default_tag()}-windows-x64.zip", sums)
            self.assertIn(packaged_msi.name, sums)

    def test_package_with_linux_deb_installer_emits_checksums_and_manifest_entry(self):
        def make_elf64(e_machine: int) -> bytes:
            header = bytearray(64)
            header[0:4] = b"\x7fELF"
            header[4] = 2
            header[5] = 1
            header[6] = 1
            struct.pack_into("<H", header, 18, e_machine)
            return bytes(header)

        def write_deb(dest: Path, entry: str, elf_bytes: bytes) -> Path:
            jar_buf = io.BytesIO()
            with zipfile.ZipFile(jar_buf, "w") as zf:
                zf.writestr(entry, elf_bytes)
            tar_buf = io.BytesIO()
            with tarfile.open(fileobj=tar_buf, mode="w:gz") as tf:
                info = tarfile.TarInfo("opt/nemessixpaste/lib/app/app-desktop-0.3.4.jar")
                info.size = len(jar_buf.getvalue())
                tf.addfile(info, io.BytesIO(jar_buf.getvalue()))
            data_tar = tar_buf.getvalue()

            def ar_member(name: str, payload: bytes) -> bytes:
                hdr = f"{name:<16}{'0':<12}{'0':<6}{'0':<6}{'100644':<8}{len(payload):<10}`\n".encode("ascii")
                return hdr + payload + (b"\n" if len(payload) % 2 else b"")

            control_buf = io.BytesIO()
            control_bytes = b"Package: nemessixpaste\nVersion: 0.3.4\nArchitecture: all\nMaintainer: test\nDescription: test\n"
            with tarfile.open(fileobj=control_buf, mode="w:gz") as ctf:
                cinfo = tarfile.TarInfo("./control")
                cinfo.size = len(control_bytes)
                ctf.addfile(cinfo, io.BytesIO(control_bytes))

            dest.write_bytes(
                b"!<arch>\n"
                + ar_member("debian-binary", b"2.0\n")
                + ar_member("control.tar.gz", control_buf.getvalue())
                + ar_member("data.tar.gz", data_tar)
            )
            return dest

        for target, deb_name, jna_entry, machine in (
            ("linux-x64", "nemessixpaste_0.3.4_amd64.deb", "linux-x86-64/libnemessix_core.so", 0x003E),
            ("linux-arm64", "nemessixpaste_0.3.4_arm64.deb", "linux-aarch64/libnemessix_core.so", 0x00B7),
        ):
            with self.subTest(target=target), tempfile.TemporaryDirectory() as directory:
                image = Path(directory) / "NemessixPaste"
                paths = preview.layout(image, target)
                for file in paths.values():
                    file.parent.mkdir(parents=True, exist_ok=True)
                    file.write_bytes(b"synthetic test payload")
                    file.chmod(0o755)
                installer = write_deb(Path(directory) / deb_name, jna_entry, make_elf64(machine))
                output = Path(directory) / "output"
                revision = "c" * 40
                with patch.object(preview, "verify", return_value=paths), patch.object(preview.subprocess, "check_output", return_value=revision):
                    preview.package(image, target, preview.default_tag(), output, installer=installer)
                packaged_deb = output / f"NemessixPaste-{preview.default_tag()}-{target}.deb"
                self.assertTrue(packaged_deb.is_file())
                self.assertTrue((output / f"{packaged_deb.name}.sha256").is_file())
                manifest = json.loads((output / f"NemessixPaste-{preview.default_tag()}-{target}.json").read_text())
                self.assertEqual(packaged_deb.name, manifest["installer"]["filename"])
                self.assertEqual(preview.digest(installer), manifest["installer"]["sha256"])
                sums = (output / f"SHA256SUMS-{preview.default_tag()}-{target}.txt").read_text()
                self.assertIn(f"NemessixPaste-{preview.default_tag()}-{target}.tar.gz", sums)
                self.assertIn(packaged_deb.name, sums)

        # Wrong-arch .deb (x86_64 binary for linux-arm64 target) must fail closed during package()
        with tempfile.TemporaryDirectory() as directory:
            image = Path(directory) / "NemessixPaste"
            paths = preview.layout(image, "linux-arm64")
            for file in paths.values():
                file.parent.mkdir(parents=True, exist_ok=True)
                file.write_bytes(b"synthetic test payload")
                file.chmod(0o755)
            bad_deb = write_deb(Path(directory) / "bad_arm64.deb", "linux-x86-64/libnemessix_core.so", make_elf64(0x003E))
            output = Path(directory) / "output"
            with patch.object(preview, "verify", return_value=paths), patch.object(preview.subprocess, "check_output", return_value="d" * 40):
                with self.assertRaises(preview.subprocess.CalledProcessError):
                    preview.package(image, "linux-arm64", preview.default_tag(), output, installer=bad_deb)


if __name__ == "__main__":
    unittest.main()

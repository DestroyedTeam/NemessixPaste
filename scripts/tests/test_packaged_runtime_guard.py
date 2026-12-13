import importlib.util
import io
import json
from pathlib import Path
import struct
import subprocess
import sys
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import zipfile

SCRIPT_PATH = Path(__file__).resolve().parents[1] / "packaged-runtime-guard.py"
SPEC = importlib.util.spec_from_file_location("runtime_guard", SCRIPT_PATH)
guard = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(guard)


def make_macho64(cputype, little_endian=True):
    endian = "<" if little_endian else ">"
    return struct.pack(f"{endian}8I", 0xFEEDFACF, cputype, 0, 6, 0, 0, 0, 0)


def make_fat_macho(cputypes, big_endian=True, include_slices=True):
    endian = ">" if big_endian else "<"
    magic = 0xCAFEBABE
    header = struct.pack(f"{endian}II", magic, len(cputypes))
    table_size = 8 + len(cputypes) * 20
    entries = bytearray()
    payloads = bytearray()
    offset = table_size
    for cputype in cputypes:
        slice_bytes = make_macho64(cputype, little_endian=True) if include_slices else b""
        entries.extend(struct.pack(f"{endian}5I", cputype, 0, offset if include_slices else 0, len(slice_bytes), 12))
        payloads.extend(slice_bytes)
        offset += len(slice_bytes)
    return bytes(header + entries + payloads)


def make_pe(machine, pe_offset=0x80):
    buf = bytearray(pe_offset + 24)
    buf[0:2] = b"MZ"
    struct.pack_into("<I", buf, 0x3C, pe_offset)
    buf[pe_offset : pe_offset + 4] = b"PE\x00\x00"
    struct.pack_into("<H", buf, pe_offset + 4, machine)
    return bytes(buf)


def make_elf64(e_machine, little_endian=True):
    ei_data = 1 if little_endian else 2
    endian = "<" if little_endian else ">"
    e_ident = b"\x7fELF" + bytes([2, ei_data, 1]) + b"\x00" * 9
    return e_ident + struct.pack(f"{endian}HHI", 3, e_machine, 1) + b"\x00" * 40


VALID_RELEASE_BINARIES = {
    "darwin-aarch64": make_macho64(0x0100000C),
    "darwin-x86-64": make_macho64(0x01000007),
    "win32-x86-64": make_pe(0x8664),
    "linux-x86-64": make_elf64(0x003E),
    "linux-aarch64": make_elf64(0x00B7),
}


class PackagedRuntimeGuardTest(unittest.TestCase):
    def test_preview_version_keeps_production_identity(self):
        for newline in ("\n", "\r\n"):
            with tempfile.TemporaryDirectory() as directory:
                config = Path(directory) / "NemessixPaste.cfg"
                config.write_bytes(newline.join(["[JavaOptions]", "java-options=-Djpackage.app-version=0.0.1", "java-options=-DappEnv=PRODUCTION"]).encode())
                self.assertEqual("PRODUCTION", guard.verify_identity(config))

    def test_missing_beta_dev_and_conflicting_identities_fail_closed(self):
        for options in ([], ["-DappEnv=BETA"], ["-DappEnv=DEV"], ["-DappEnv=PRODUCTION", "-DappEnv=BETA"], ["-DappEnv=PRODUCTION"] * 2, ["-DappEnv=PRODUCTION-extra"]):
            with self.subTest(options=options), tempfile.TemporaryDirectory() as directory:
                config = Path(directory) / "NemessixPaste.cfg"
                config.write_text("[JavaOptions]\n" + "\n".join("java-options=" + value for value in options))
                with self.assertRaisesRegex(ValueError, "PRODUCTION identity"):
                    guard.verify_identity(config)

    def test_identity_in_wrong_section_does_not_count(self):
        with tempfile.TemporaryDirectory() as directory:
            config = Path(directory) / "NemessixPaste.cfg"
            config.write_text("[Application]\njava-options=-DappEnv=PRODUCTION\n[JavaOptions]\n")
            with self.assertRaises(ValueError):
                guard.verify_identity(config)

    def test_double_translated_windows_newlines_fail_before_identity_check(self):
        with tempfile.TemporaryDirectory() as directory:
            config = Path(directory) / "NemessixPaste.cfg"
            config.write_bytes(b"[JavaOptions]\r\r\njava-options=-DappEnv=PRODUCTION\r\r\n")
            with self.assertRaisesRegex(ValueError, "CRCRLF"):
                guard.verify_identity(config)

    def test_separate_and_combined_module_options_with_valid_newlines_are_allowed(self):
        for newline in ("\n", "\r\n"):
            with self.subTest(newline=repr(newline)), tempfile.TemporaryDirectory() as directory:
                config = Path(directory) / "NemessixPaste.cfg"
                config.write_bytes(newline.join([
                    "[JavaOptions]", "java-options=-DappEnv=PRODUCTION",
                    "java-options=--add-opens", "java-options=java.desktop/sun.awt=ALL-UNNAMED",
                    "java-options=--add-opens=java.desktop/java.awt.peer=ALL-UNNAMED",
                ]).encode())
                self.assertEqual("PRODUCTION", guard.verify_identity(config))

    def test_stale_pid_never_invokes_the_cli(self):
        with patch.object(guard, "endpoint_pid", return_value=99), patch.object(guard.subprocess, "run") as run:
            self.assertFalse(guard.ready_for_pid("cli", "data", 42))
            run.assert_not_called()

    def test_healthy_response_must_still_belong_to_installed_pid(self):
        result = subprocess.CompletedProcess([], 0, json.dumps({"running": True}).encode(), b"")
        for pids, expected in (([42, 42], True), ([42, 99], False)):
            with patch.object(guard, "endpoint_pid", side_effect=pids), patch.object(guard.subprocess, "run", return_value=result) as run:
                self.assertEqual(expected, guard.ready_for_pid("cli", "data", 42))
                args, kwargs = run.call_args
                self.assertEqual(["cli", "--json", "--no-start", "status"], args[0])
                self.assertEqual("data", kwargs["env"]["NEMESSIXPASTE_USER_DATA_DIR"])

    def test_startup_dialog_nonready_and_invalid_responses_fail_closed(self):
        for code, payload in ((0, b'{"running":false}'), (0, b'not json'), (0, b'[]'), (1, b'{"running":true}')):
            with patch.object(guard, "endpoint_pid", return_value=42), patch.object(guard.subprocess, "run", return_value=subprocess.CompletedProcess([], code, payload, b"")):
                self.assertFalse(guard.ready_for_pid("cli", "data", 42))

    def test_missing_endpoint_and_cli_timeout_are_not_readiness(self):
        with patch.object(guard, "endpoint_pid", side_effect=FileNotFoundError):
            self.assertFalse(guard.ready_for_pid("cli", "data", 42))
        with patch.object(guard, "endpoint_pid", return_value=42), patch.object(guard.subprocess, "run", side_effect=subprocess.TimeoutExpired("cli", 3)):
            self.assertFalse(guard.ready_for_pid("cli", "data", 42))

    def test_wait_is_bounded_and_does_not_accept_a_live_error_dialog(self):
        with patch.object(guard.time, "monotonic", side_effect=[0, 0, 61]), patch.object(guard.time, "sleep"), patch.object(guard.os, "kill") as kill, patch.object(guard, "ready_for_pid", return_value=False):
            with self.assertRaisesRegex(RuntimeError, "startup-error dialog"):
                guard.wait_ready("cli", "data", 42, 60)
            kill.assert_called_once_with(42, 0)


class RustCoreBinaryGuardTest(unittest.TestCase):
    def _write_all_release_staging(self, root):
        for target, payload in VALID_RELEASE_BINARIES.items():
            lib_name = guard.RUST_CORE_LIB_NAMES[target]
            lib_path = Path(root) / target / lib_name
            lib_path.parent.mkdir(parents=True, exist_ok=True)
            lib_path.write_bytes(payload)

    def test_inspect_native_binary_arch_supports_all_valid_formats_and_endianness(self):
        cases = [
            ("macho-arm64-le", make_macho64(0x0100000C, little_endian=True), frozenset({"darwin-aarch64"})),
            ("macho-arm64-be", make_macho64(0x0100000C, little_endian=False), frozenset({"darwin-aarch64"})),
            ("macho-x86_64-le", make_macho64(0x01000007, little_endian=True), frozenset({"darwin-x86-64"})),
            ("macho-x86_64-be", make_macho64(0x01000007, little_endian=False), frozenset({"darwin-x86-64"})),
            ("macho-fat-be-with-slices", make_fat_macho([0x0100000C, 0x01000007], big_endian=True, include_slices=True), frozenset({"darwin-aarch64", "darwin-x86-64"})),
            ("macho-fat-le-header-only", make_fat_macho([0x0100000C, 0x01000007], big_endian=False, include_slices=False), frozenset({"darwin-aarch64", "darwin-x86-64"})),
            ("pe-x64", make_pe(0x8664), frozenset({"win32-x86-64"})),
            ("pe-arm64", make_pe(0xAA64), frozenset({"win32-aarch64"})),
            ("elf-x86_64-le", make_elf64(0x003E, little_endian=True), frozenset({"linux-x86-64"})),
            ("elf-x86_64-be", make_elf64(0x003E, little_endian=False), frozenset({"linux-x86-64"})),
            ("elf-aarch64-le", make_elf64(0x00B7, little_endian=True), frozenset({"linux-aarch64"})),
            ("elf-aarch64-be", make_elf64(0x00B7, little_endian=False), frozenset({"linux-aarch64"})),
        ]
        for label, raw_bytes, expected in cases:
            with self.subTest(label=label):
                self.assertEqual(expected, guard.inspect_native_binary_arch(raw_bytes))

    def test_inspect_native_binary_arch_rejects_corrupt_truncated_and_unsupported_headers(self):
        java_class_bytes = b"\xca\xfe\xba\xbe\x00\x00\x00\x41" + b"\x00" * 64
        bad_pe_sig = bytearray(make_pe(0x8664))
        bad_pe_sig[0x80:0x84] = b"PX\x00\x00"
        mismatched_fat = bytearray(make_fat_macho([0x0100000C], big_endian=True, include_slices=True))
        mismatched_fat[28:60] = make_macho64(0x01000007)

        cases = [
            ("empty", b""),
            ("unknown-magic", b"NOTABINARY123456"),
            ("macho-truncated", b"\xcf\xfa\xed\xfe\x0c\x00"),
            ("macho-unsupported-cpu", make_macho64(0x00000012)),
            ("fat-truncated-header", b"\xca\xfe\xba\xbe\x00\x00"),
            ("fat-zero-slices", struct.pack(">II", 0xCAFEBABE, 0)),
            ("fat-truncated-table", struct.pack(">II", 0xCAFEBABE, 2) + b"\x00" * 20),
            ("java-class-not-fat-macho", java_class_bytes),
            ("fat-mismatched-slice-header", bytes(mismatched_fat)),
            ("pe-truncated-dos", b"MZ" + b"\x00" * 20),
            ("pe-out-of-bounds-lfanew", b"MZ" + b"\x00" * 58 + struct.pack("<I", 0x400)),
            ("pe-bad-signature", bytes(bad_pe_sig)),
            ("pe-unsupported-x86", make_pe(0x014C)),
            ("elf-truncated", b"\x7fELF\x02\x01\x01\x00"),
            ("elf-32bit", b"\x7fELF" + bytes([1, 1, 1]) + b"\x00" * 16),
            ("elf-invalid-endian", b"\x7fELF" + bytes([2, 3, 1]) + b"\x00" * 16),
            ("elf-unsupported-machine", make_elf64(0x0003)),
        ]
        for label, raw_bytes in cases:
            with self.subTest(label=label):
                with self.assertRaises(ValueError):
                    guard.inspect_native_binary_arch(raw_bytes)

    def test_verify_rust_core_staging_passes_all_five_release_targets(self):
        with tempfile.TemporaryDirectory() as directory:
            self._write_all_release_staging(directory)
            results = guard.verify_rust_core_staging(directory, guard.RELEASE_RUST_CORE_TARGETS)
            self.assertEqual(set(guard.RELEASE_RUST_CORE_TARGETS), set(results.keys()))
            for target in guard.RELEASE_RUST_CORE_TARGETS:
                self.assertIn(target, results[target]["architectures"])

    def test_verify_rust_core_staging_accepts_universal_fat_macho(self):
        with tempfile.TemporaryDirectory() as directory:
            fat = make_fat_macho([0x0100000C, 0x01000007])
            for target in ("darwin-aarch64", "darwin-x86-64"):
                lib_path = Path(directory) / target / "libnemessix_core.dylib"
                lib_path.parent.mkdir(parents=True, exist_ok=True)
                lib_path.write_bytes(fat)
            results = guard.verify_rust_core_staging(directory, ("darwin-aarch64", "darwin-x86-64"))
            self.assertEqual(["darwin-aarch64", "darwin-x86-64"], results["darwin-aarch64"]["architectures"])

    def test_verify_rust_core_staging_rejects_missing_empty_and_wrong_arch(self):
        with tempfile.TemporaryDirectory() as directory:
            self._write_all_release_staging(directory)
            (Path(directory) / "linux-aarch64/libnemessix_core.so").unlink()
            with self.assertRaisesRegex(ValueError, "Missing staged Rust core library"):
                guard.verify_rust_core_staging(directory, guard.RELEASE_RUST_CORE_TARGETS)

        with tempfile.TemporaryDirectory() as directory:
            self._write_all_release_staging(directory)
            (Path(directory) / "win32-x86-64/nemessix_core.dll").write_bytes(b"")
            with self.assertRaisesRegex(ValueError, "Empty Rust core library"):
                guard.verify_rust_core_staging(directory, guard.RELEASE_RUST_CORE_TARGETS)

        with tempfile.TemporaryDirectory() as directory:
            self._write_all_release_staging(directory)
            # Wrong architecture: x86_64 ELF placed in linux-aarch64
            (Path(directory) / "linux-aarch64/libnemessix_core.so").write_bytes(make_elf64(0x003E))
            with self.assertRaisesRegex(ValueError, "architecture mismatch"):
                guard.verify_rust_core_staging(directory, guard.RELEASE_RUST_CORE_TARGETS)

        with tempfile.TemporaryDirectory() as directory:
            self._write_all_release_staging(directory)
            # Wrong OS/arch: x86_64 Mach-O placed in darwin-aarch64
            (Path(directory) / "darwin-aarch64/libnemessix_core.dylib").write_bytes(make_macho64(0x01000007))
            with self.assertRaisesRegex(ValueError, "architecture mismatch"):
                guard.verify_rust_core_staging(directory, ("darwin-aarch64",))

    def test_verify_rust_core_package_inspects_jar_and_app_images_with_aliases(self):
        with tempfile.TemporaryDirectory() as directory:
            jar_path = Path(directory) / "app-desktop-1.0.0.jar"
            with zipfile.ZipFile(jar_path, "w") as zf:
                for target, payload in VALID_RELEASE_BINARIES.items():
                    zf.writestr(f"{target}/{guard.RUST_CORE_LIB_NAMES[target]}", payload)

            for alias, canonical in (
                ("macos-arm64", "darwin-aarch64"),
                ("macos-x64", "darwin-x86-64"),
                ("windows-x64", "win32-x86-64"),
                ("linux-x64", "linux-x86-64"),
                ("linux-arm64", "linux-aarch64"),
            ):
                with self.subTest(alias=alias):
                    result = guard.verify_rust_core_package(jar_path, alias)
                    self.assertEqual(canonical, result["target"])

            # Packaged macOS .app image layout containing app JAR
            app_bundle = Path(directory) / "NemessixPaste.app"
            bundle_jar = app_bundle / "Contents/app/app-desktop-1.0.0.jar"
            bundle_jar.parent.mkdir(parents=True, exist_ok=True)
            bundle_jar.write_bytes(jar_path.read_bytes())
            self.assertEqual("darwin-aarch64", guard.verify_rust_core_package(app_bundle, "macos-arm64")["target"])

            # Packaged Windows and Linux app layouts
            win_image = Path(directory) / "NemessixPaste-win"
            win_jar = win_image / "app/app-desktop-1.0.0.jar"
            win_jar.parent.mkdir(parents=True, exist_ok=True)
            win_jar.write_bytes(jar_path.read_bytes())
            self.assertEqual("win32-x86-64", guard.verify_rust_core_package(win_image, "windows-x64")["target"])

            linux_image = Path(directory) / "NemessixPaste-linux"
            linux_jar = linux_image / "lib/app/app-desktop-1.0.0.jar"
            linux_jar.parent.mkdir(parents=True, exist_ok=True)
            linux_jar.write_bytes(jar_path.read_bytes())
            self.assertEqual("linux-x86-64", guard.verify_rust_core_package(linux_image, "linux-x64")["target"])
            self.assertEqual("linux-aarch64", guard.verify_rust_core_package(linux_image, "linux-arm64")["target"])

    def test_verify_rust_core_package_rejects_wrong_arch_in_jar_and_misplaced_jna_dir(self):
        with tempfile.TemporaryDirectory() as directory:
            bad_jar = Path(directory) / "bad-app.jar"
            with zipfile.ZipFile(bad_jar, "w") as zf:
                zf.writestr("win32-x86-64/nemessix_core.dll", make_pe(0xAA64))
            with self.assertRaisesRegex(ValueError, "architecture mismatch"):
                guard.verify_rust_core_package(bad_jar, "windows-x64")

            missing_jar = Path(directory) / "missing-app.jar"
            with zipfile.ZipFile(missing_jar, "w") as zf:
                zf.writestr("linux-x86-64/libnemessix_core.so", make_elf64(0x003E))
            with self.assertRaisesRegex(ValueError, "missing Rust core entry"):
                guard.verify_rust_core_package(missing_jar, "darwin-aarch64")

            # arm64 binary placed under darwin-x86-64/ must not satisfy darwin-aarch64
            misplaced_dir = Path(directory) / "misplaced"
            wrong_dir_lib = misplaced_dir / "darwin-x86-64/libnemessix_core.dylib"
            wrong_dir_lib.parent.mkdir(parents=True, exist_ok=True)
            wrong_dir_lib.write_bytes(make_macho64(0x0100000C))
            with self.assertRaisesRegex(ValueError, "No Rust core library"):
                guard.verify_rust_core_package(misplaced_dir, "darwin-aarch64")

            # Flat extracted native library (outside JNA arch subdirectories) is verified by header
            extracted_dir = Path(directory) / "extracted"
            extracted_lib = extracted_dir / "Contents/app/libnemessix_core.dylib"
            extracted_lib.parent.mkdir(parents=True, exist_ok=True)
            extracted_lib.write_bytes(make_macho64(0x0100000C))
            self.assertEqual("darwin-aarch64", guard.verify_rust_core_package(extracted_dir, "macos-arm64")["target"])

    def test_verify_rust_core_package_directory_inspects_both_jar_and_flat_unpacked_libraries(self):
        with tempfile.TemporaryDirectory() as directory:
            # Valid darwin-aarch64 JAR entry alongside wrong-arch (darwin-x86-64) flat unpacked library
            mixed_bad_dir = Path(directory) / "mixed-bad.app"
            jar_path = mixed_bad_dir / "Contents/app/app-desktop-1.0.0.jar"
            jar_path.parent.mkdir(parents=True, exist_ok=True)
            with zipfile.ZipFile(jar_path, "w") as zf:
                zf.writestr("darwin-aarch64/libnemessix_core.dylib", make_macho64(0x0100000C))
            wrong_flat_lib = mixed_bad_dir / "Contents/app/libnemessix_core.dylib"
            wrong_flat_lib.write_bytes(make_macho64(0x01000007))
            with self.assertRaisesRegex(ValueError, "architecture mismatch"):
                guard.verify_rust_core_package(mixed_bad_dir, "darwin-aarch64")

            # Valid darwin-aarch64 JAR entry alongside matching darwin-aarch64 flat unpacked library
            mixed_ok_dir = Path(directory) / "mixed-ok.app"
            ok_jar_path = mixed_ok_dir / "Contents/app/app-desktop-1.0.0.jar"
            ok_jar_path.parent.mkdir(parents=True, exist_ok=True)
            with zipfile.ZipFile(ok_jar_path, "w") as zf:
                zf.writestr("darwin-aarch64/libnemessix_core.dylib", make_macho64(0x0100000C))
            ok_flat_lib = mixed_ok_dir / "Contents/app/libnemessix_core.dylib"
            ok_flat_lib.write_bytes(make_macho64(0x0100000C))
            result = guard.verify_rust_core_package(mixed_ok_dir, "darwin-aarch64")
            self.assertEqual("darwin-aarch64", result["target"])

    def test_cli_rust_core_subcommand_staging_and_package(self):
        with tempfile.TemporaryDirectory() as directory:
            staging = Path(directory) / "staging"
            self._write_all_release_staging(staging)

            ok_staging = subprocess.run(
                [sys.executable, str(SCRIPT_PATH), "rust-core", "--staging", str(staging), "--all-release-targets"],
                capture_output=True,
                text=True,
            )
            self.assertEqual(0, ok_staging.returncode, ok_staging.stderr)
            self.assertIn("darwin-aarch64", ok_staging.stdout)
            self.assertIn("linux-aarch64", ok_staging.stdout)

            jar_path = Path(directory) / "app-desktop-1.0.0.jar"
            with zipfile.ZipFile(jar_path, "w") as zf:
                for target, payload in VALID_RELEASE_BINARIES.items():
                    zf.writestr(f"{target}/{guard.RUST_CORE_LIB_NAMES[target]}", payload)

            ok_pkg_all = subprocess.run(
                [sys.executable, str(SCRIPT_PATH), "rust-core", "--package", str(jar_path), "--all-release-targets"],
                capture_output=True,
                text=True,
            )
            self.assertEqual(0, ok_pkg_all.returncode, ok_pkg_all.stderr)

            ok_pkg_alias = subprocess.run(
                [sys.executable, str(SCRIPT_PATH), "rust-core", "--package", str(jar_path), "--target", "macos-arm64"],
                capture_output=True,
                text=True,
            )
            self.assertEqual(0, ok_pkg_alias.returncode, ok_pkg_alias.stderr)
            self.assertIn("darwin-aarch64", ok_pkg_alias.stdout)

            # Corrupt one target and confirm CLI fails closed
            (staging / "darwin-x86-64/libnemessix_core.dylib").write_bytes(make_macho64(0x0100000C))
            bad_staging = subprocess.run(
                [sys.executable, str(SCRIPT_PATH), "rust-core", "--staging", str(staging), "--all-release-targets"],
                capture_output=True,
                text=True,
            )
            self.assertNotEqual(0, bad_staging.returncode)
            self.assertIn("architecture mismatch", bad_staging.stderr)

    def _make_ar_deb(self, data_tar_bytes, data_member_name="data.tar.gz"):
        def _ar_entry(name, payload):
            header = (
                f"{name:<16}{'0':<12}{'0':<6}{'0':<6}{'100644':<8}{len(payload):<10}`\n"
            ).encode("ascii")
            pad = b"\n" if len(payload) % 2 else b""
            return header + payload + pad

        control_buf = io.BytesIO()
        control_bytes = b"Package: nemessixpaste\nVersion: 0.3.4\nArchitecture: all\nMaintainer: test\nDescription: test\n"
        with tarfile.open(fileobj=control_buf, mode="w:gz") as ctf:
            cinfo = tarfile.TarInfo("./control")
            cinfo.size = len(control_bytes)
            ctf.addfile(cinfo, io.BytesIO(control_bytes))

        return (
            b"!<arch>\n"
            + _ar_entry("debian-binary", b"2.0\n")
            + _ar_entry("control.tar.gz", control_buf.getvalue())
            + _ar_entry(data_member_name, data_tar_bytes)
        )

    def _make_tar_gz_with_jar(self, jar_bytes, jar_member="opt/nemessixpaste/lib/app/app-desktop-0.3.4.jar"):
        buf = io.BytesIO()
        with tarfile.open(fileobj=buf, mode="w:gz") as tf:
            info = tarfile.TarInfo(name=jar_member)
            info.size = len(jar_bytes)
            tf.addfile(info, io.BytesIO(jar_bytes))
        return buf.getvalue()

    def test_verify_rust_core_package_inspects_deb_and_tar_gz_archives(self):
        with tempfile.TemporaryDirectory() as directory:
            arm64_jar_buf = io.BytesIO()
            with zipfile.ZipFile(arm64_jar_buf, "w") as zf:
                zf.writestr("linux-aarch64/libnemessix_core.so", make_elf64(0x00B7))
                zf.writestr("linux-x86-64/libnemessix_core.so", make_elf64(0x003E))
            arm64_tar_bytes = self._make_tar_gz_with_jar(arm64_jar_buf.getvalue())

            tar_path = Path(directory) / "NemessixPaste-linux-arm64.tar.gz"
            tar_path.write_bytes(arm64_tar_bytes)
            self.assertEqual("linux-aarch64", guard.verify_rust_core_package(tar_path, "linux-arm64")["target"])
            self.assertEqual("linux-x86-64", guard.verify_rust_core_package(tar_path, "linux-x64")["target"])

            deb_path = Path(directory) / "nemessixpaste_0.3.4_arm64.deb"
            deb_path.write_bytes(self._make_ar_deb(arm64_tar_bytes))
            self.assertEqual("linux-aarch64", guard.verify_rust_core_package(deb_path, "linux-arm64")["target"])

            # x86-64-only .deb must fail closed when verifying linux-aarch64
            x64_only_jar_buf = io.BytesIO()
            with zipfile.ZipFile(x64_only_jar_buf, "w") as zf:
                zf.writestr("linux-x86-64/libnemessix_core.so", make_elf64(0x003E))
            bad_deb = Path(directory) / "nemessixpaste_0.3.4_x64_only.deb"
            bad_deb.write_bytes(self._make_ar_deb(self._make_tar_gz_with_jar(x64_only_jar_buf.getvalue())))
            self.assertEqual("linux-x86-64", guard.verify_rust_core_package(bad_deb, "linux-x64")["target"])
            with self.assertRaisesRegex(ValueError, r"linux-aarch64/libnemessix_core\.so"):
                guard.verify_rust_core_package(bad_deb, "linux-arm64")

    def test_linux_workflows_enforce_arm64_rust_core_build_and_verification(self):
        workflows_dir = Path(__file__).resolve().parents[2] / ".github" / "workflows"
        beta_linux = (workflows_dir / "build-beta-linux.yml").read_text(encoding="utf-8")
        self.assertIn("gcc-aarch64-linux-gnu", beta_linux)
        self.assertIn("aarch64-unknown-linux-gnu", beta_linux)
        self.assertIn("CARGO_TARGET_AARCH64_UNKNOWN_LINUX_GNU_LINKER", beta_linux)
        self.assertIn("-PrequiredRustCoreTargets=linux-x86-64,linux-aarch64", beta_linux)
        self.assertIn("packaged-runtime-guard.py rust-core", beta_linux)

        release_yml = (workflows_dir / "build-release.yml").read_text(encoding="utf-8")
        self.assertIn("packaged-runtime-guard.py rust-core --package", release_yml)
        self.assertIn("linux-aarch64", release_yml)

        preview_yml = (workflows_dir / "build-preview.yml").read_text(encoding="utf-8")
        self.assertIn("build-linux-arm64-cli", preview_yml)
        self.assertIn("package-linux-arm64", preview_yml)
        self.assertIn("ubuntu-24.04-arm", preview_yml)
        self.assertIn("-PrequiredRustCoreTargets=linux-aarch64", preview_yml)


if __name__ == "__main__":
    unittest.main()

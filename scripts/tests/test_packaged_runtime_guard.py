import importlib.util
import json
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

SPEC = importlib.util.spec_from_file_location("runtime_guard", Path(__file__).resolve().parents[1] / "packaged-runtime-guard.py")
guard = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(guard)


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


if __name__ == "__main__":
    unittest.main()

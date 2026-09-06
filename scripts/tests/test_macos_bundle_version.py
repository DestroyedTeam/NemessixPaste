import importlib.util
import hashlib
from pathlib import Path
import plistlib
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET

SPEC = importlib.util.spec_from_file_location("macos_version", Path(__file__).resolve().parents[1] / "macos-bundle-version.py")
module = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(module)


class MacosBundleVersionTest(unittest.TestCase):
    def test_signs_only_the_outer_bundle_but_verifies_every_nested_signature(self):
        with patch.object(module.subprocess, "run") as run:
            module.sign_and_verify(Path("NemessixPaste.app"))
        signing, verification = [call.args[0] for call in run.call_args_list]
        self.assertNotIn("--deep", signing)
        self.assertEqual("-", signing[signing.index("--sign") + 1])
        self.assertTrue({"--verify", "--deep", "--strict"}.issubset(verification))

    def test_restores_only_a_byte_verified_crypto_input(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / "pinned.dylib"
            source.write_bytes(b"pinned-library-fixture")
            destination = root / "app/Contents/runtime/Contents/Home/lib/libcrypto.3.dylib"
            destination.parent.mkdir(parents=True)
            destination.write_bytes(b"re-signed-library-fixture")
            with self.assertRaises(ValueError):
                module.restore_pinned_crypto(root / "app", source, "0" * 64)
            self.assertEqual(b"re-signed-library-fixture", destination.read_bytes())
            module.restore_pinned_crypto(root / "app", source, hashlib.sha256(source.read_bytes()).hexdigest())
            self.assertEqual(source.read_bytes(), destination.read_bytes())

    def test_replaces_only_version_metadata_and_keeps_entitlement_related_keys(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory) / "NemessixPaste.app"
            (root / "Contents/app").mkdir(parents=True)
            plist_path = root / "Contents/Info.plist"
            original = {
                "CFBundleIdentifier": "com.destroyedteam.nemessixpaste",
                "CFBundleShortVersionString": "1.0.0", "CFBundleVersion": "1.0.0",
                "LSUIElement": True, "LSMinimumSystemVersion": "10.15.0",
                "NSAccessibilityUsageDescription": "Synthetic usage description",
            }
            plist_path.write_bytes(plistlib.dumps(original))
            state = root / "Contents/app/.jpackage.xml"
            state.write_text('<jpackage-state><app-version>1.0.0</app-version><main-launcher>NemessixPaste</main-launcher></jpackage-state>')
            module.finalize(root, "0.0.1", "1")
            actual = plistlib.loads(plist_path.read_bytes())
            self.assertEqual({**original, "CFBundleShortVersionString": "0.0.1", "CFBundleVersion": "1"}, actual)
            self.assertEqual("0.0.1", ET.parse(state).find("app-version").text)
            self.assertEqual("NemessixPaste", ET.parse(state).find("main-launcher").text)

    def test_rejects_invalid_versions_before_touching_a_bundle(self):
        for version, build in [("0.0.1-preview.1", "1"), ("0.0.1", "0"), ("0.0.1\n", "1"), ("1.2.3;cmd", "1")]:
            with self.subTest(version=version, build=build), self.assertRaises(ValueError):
                module.finalize("does-not-exist.app", version, build)

    def test_refuses_an_unrelated_bundle(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / "Contents").mkdir()
            plist_path = root / "Contents/Info.plist"
            original = plistlib.dumps({"CFBundleIdentifier": "org.example.other"})
            plist_path.write_bytes(original)
            with self.assertRaises(ValueError):
                module.finalize(root, "0.0.1", "1")
            self.assertEqual(original, plist_path.read_bytes())


if __name__ == "__main__":
    unittest.main()

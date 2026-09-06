import importlib.util
from pathlib import Path
import plistlib
import tempfile
import unittest
import xml.etree.ElementTree as ET

SPEC = importlib.util.spec_from_file_location("macos_version", Path(__file__).resolve().parents[1] / "macos-bundle-version.py")
module = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(module)


class MacosBundleVersionTest(unittest.TestCase):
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

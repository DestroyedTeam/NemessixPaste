import hashlib
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location(
    "preview_release",
    Path(__file__).resolve().parents[1] / "preview-release.py",
)
rel = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(rel)


def _sha(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _seed_platform_artifacts(root: Path, tag: str, commit: str) -> None:
    specs = [
        ("windows-x64", f"NemessixPaste-{tag}-windows-x64.zip", f"NemessixPaste-{tag}-windows-x64.msi"),
        ("macos-arm64", f"NemessixPaste-{tag}-macos-arm64.tar.gz", None),
        ("linux-x64", f"NemessixPaste-{tag}-linux-x64.tar.gz", f"NemessixPaste-{tag}-linux-x64.deb"),
        ("linux-arm64", f"NemessixPaste-{tag}-linux-arm64.tar.gz", f"NemessixPaste-{tag}-linux-arm64.deb"),
    ]
    for target, archive_name, installer_name in specs:
        art_dir = root / f"preview-{target}-{commit}"
        art_dir.mkdir(parents=True, exist_ok=True)
        stem = f"NemessixPaste-{tag}-{target}"

        archive_bytes = f"archive-{target}-{tag}".encode("utf-8")
        (art_dir / archive_name).write_bytes(archive_bytes)
        archive_sha = _sha(archive_bytes)
        (art_dir / f"{stem}.sha256").write_text(f"{archive_sha}  {archive_name}\n", encoding="utf-8")
        sums = [f"{archive_sha}  {archive_name}"]

        manifest = {
            "product": "NemessixPaste",
            "tag": tag,
            "sourceCommit": commit,
            "target": target,
            "appEnvironment": "PRODUCTION",
        }
        if installer_name:
            inst_bytes = f"installer-{target}-{tag}".encode("utf-8")
            (art_dir / installer_name).write_bytes(inst_bytes)
            inst_sha = _sha(inst_bytes)
            (art_dir / f"{installer_name}.sha256").write_text(f"{inst_sha}  {installer_name}\n", encoding="utf-8")
            sums.append(f"{inst_sha}  {installer_name}")
            manifest["installer"] = {"filename": installer_name, "sha256": inst_sha}

        (art_dir / f"SHA256SUMS-{tag}-{target}.txt").write_text("\n".join(sums) + "\n", encoding="utf-8")
        (art_dir / f"{stem}.json").write_text(json.dumps(manifest), encoding="utf-8")
        # Each platform artifact bundle also carries per-target smoke JSONs with identical names.
        (art_dir / "gui-smoke.json").write_text(json.dumps({"target": target, "mode": "gui", "passed": True}), encoding="utf-8")
        (art_dir / "headless-smoke.json").write_text(
            json.dumps({"target": target, "mode": "headless", "passed": True}),
            encoding="utf-8",
        )


class PreviewReleaseTest(unittest.TestCase):
    def test_resolve_tag_uses_configured_tag_when_unused(self):
        self.assertEqual(
            "v0.0.1-preview.3",
            rel.resolve_tag("0.0.1", "preview.3", ["v0.0.1-preview.1"]),
        )
        self.assertEqual(
            "v0.1.0",
            rel.resolve_tag("0.1.0", "", ["v0.0.1-preview.3"]),
        )
        self.assertFalse(rel.is_prerelease_tag("v0.1.0"))
        self.assertTrue(rel.is_prerelease_tag("v0.1.0-preview.1"))

    def test_resolve_tag_auto_increments_when_configured_tag_already_exists(self):
        self.assertEqual(
            "v0.0.1-preview.4",
            rel.resolve_tag("0.0.1", "preview.3", ["v0.0.1-preview.1", "v0.0.1-preview.3"]),
        )
        self.assertEqual(
            "v0.1.0-preview.1",
            rel.resolve_tag("0.1.0", "", ["v0.1.0"]),
        )
        self.assertEqual(
            "v0.1.0-preview.3",
            rel.resolve_tag("0.1.0", "", ["v0.1.0", "v0.1.0-preview.2"]),
        )
        self.assertEqual(
            "v0.0.1-preview.8",
            rel.resolve_tag(
                "0.0.1",
                "preview.3",
                ["v0.0.1-preview.1", "v0.0.1-preview.3", "v0.0.1-preview.7"],
            ),
        )

    def test_resolve_tag_validates_explicit_override(self):
        self.assertEqual(
            "v0.1.0",
            rel.resolve_tag("0.1.0", "", [], requested_tag="v0.1.0"),
        )
        self.assertEqual(
            "v0.0.1-preview.12",
            rel.resolve_tag("0.0.1", "preview.3", ["v0.0.1-preview.3"], requested_tag="v0.0.1-preview.12"),
        )
        for bad in ("v0.0.2-preview.1", "v0.0.2", "v0.0.1-preview.0", "beta", "v0.0.1-preview.3;id"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                rel.resolve_tag("0.0.1", "preview.3", [], requested_tag=bad)

    def test_prepare_assets_assembles_all_three_platforms_and_consolidated_checksums(self):
        tag = "v0.0.1-preview.3"
        commit = "a" * 40
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            artifacts = base / "artifacts"
            out = base / "release"
            notes = base / "notes.md"
            _seed_platform_artifacts(artifacts, tag, commit)

            summary = rel.prepare_assets(
                tag=tag,
                artifacts_dir=artifacts,
                output_dir=out,
                notes_file=notes,
                expected_commit=commit,
                run_url="https://github.com/DestroyedTeam/NemessixPaste/actions/runs/12345",
            )
            self.assertEqual(tag, summary["tag"])
            self.assertEqual(commit, summary["sourceCommit"])
            expected_files = {
                f"NemessixPaste-{tag}-windows-x64.zip",
                f"NemessixPaste-{tag}-windows-x64.sha256",
                f"NemessixPaste-{tag}-windows-x64.msi",
                f"NemessixPaste-{tag}-windows-x64.msi.sha256",
                f"NemessixPaste-{tag}-windows-x64.json",
                f"NemessixPaste-{tag}-macos-arm64.tar.gz",
                f"NemessixPaste-{tag}-macos-arm64.sha256",
                f"NemessixPaste-{tag}-macos-arm64.json",
                f"NemessixPaste-{tag}-linux-x64.tar.gz",
                f"NemessixPaste-{tag}-linux-x64.sha256",
                f"NemessixPaste-{tag}-linux-x64.deb",
                f"NemessixPaste-{tag}-linux-x64.deb.sha256",
                f"NemessixPaste-{tag}-linux-x64.json",
                f"NemessixPaste-{tag}-linux-arm64.tar.gz",
                f"NemessixPaste-{tag}-linux-arm64.sha256",
                f"NemessixPaste-{tag}-linux-arm64.deb",
                f"NemessixPaste-{tag}-linux-arm64.deb.sha256",
                f"NemessixPaste-{tag}-linux-arm64.json",
                f"SHA256SUMS-{tag}.txt",
            }
            self.assertEqual(expected_files, {p.name for p in out.iterdir()})
            sums_text = (out / f"SHA256SUMS-{tag}.txt").read_text(encoding="utf-8")
            for deliverable in (
                f"NemessixPaste-{tag}-windows-x64.msi",
                f"NemessixPaste-{tag}-windows-x64.zip",
                f"NemessixPaste-{tag}-macos-arm64.tar.gz",
                f"NemessixPaste-{tag}-linux-x64.deb",
                f"NemessixPaste-{tag}-linux-x64.tar.gz",
                f"NemessixPaste-{tag}-linux-arm64.deb",
                f"NemessixPaste-{tag}-linux-arm64.tar.gz",
            ):
                self.assertIn(deliverable, sums_text)
            notes_text = notes.read_text(encoding="utf-8")
            self.assertIn(f"# NemessixPaste `{tag}`", notes_text)
            self.assertIn("Debian `.deb` package", notes_text)
            self.assertIn(commit, notes_text)

    def test_prepare_assets_fails_closed_on_missing_deb_or_bad_sha_or_commit_mismatch(self):
        tag = "v0.0.1-preview.3"
        commit = "b" * 40
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            artifacts = base / "artifacts"
            out = base / "release"
            _seed_platform_artifacts(artifacts, tag, commit)

            # Commit mismatch fails closed
            with self.assertRaisesRegex(ValueError, "commit mismatch"):
                rel.prepare_assets(tag, artifacts, out, expected_commit="c" * 40)

            # Tampered Linux .deb fails closed
            deb_path = artifacts / f"preview-linux-x64-{commit}" / f"NemessixPaste-{tag}-linux-x64.deb"
            deb_path.write_bytes(b"corrupted-deb")
            with self.assertRaisesRegex(ValueError, "SHA-256 mismatch"):
                rel.prepare_assets(tag, artifacts, out, expected_commit=commit)

            # Missing Linux .deb fails closed
            deb_path.unlink()
            with self.assertRaisesRegex(ValueError, "Missing or empty release artifact"):
                rel.prepare_assets(tag, artifacts, out, expected_commit=commit)

    def test_prepare_assets_rejects_legacy_branded_files(self):
        tag = "v0.0.1-preview.3"
        commit = "d" * 40
        with tempfile.TemporaryDirectory() as directory:
            base = Path(directory)
            artifacts = base / "artifacts"
            out = base / "release"
            _seed_platform_artifacts(artifacts, tag, commit)
            (artifacts / "crosspaste-legacy.deb").write_bytes(b"legacy")
            with self.assertRaisesRegex(ValueError, "legacy-branded"):
                rel.prepare_assets(tag, artifacts, out, expected_commit=commit)


if __name__ == "__main__":
    unittest.main()

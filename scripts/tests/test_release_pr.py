import importlib.util
import json
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest

SCRIPTS_DIR = Path(__file__).resolve().parents[1]

RELEASE_PR_SPEC = importlib.util.spec_from_file_location("release_pr", SCRIPTS_DIR / "release-pr.py")
rpr = importlib.util.module_from_spec(RELEASE_PR_SPEC)
sys.modules[RELEASE_PR_SPEC.name] = rpr
RELEASE_PR_SPEC.loader.exec_module(rpr)

PREVIEW_REL_SPEC = importlib.util.spec_from_file_location("preview_release", SCRIPTS_DIR / "preview-release.py")
prel = importlib.util.module_from_spec(PREVIEW_REL_SPEC)
sys.modules[PREVIEW_REL_SPEC.name] = prel
PREVIEW_REL_SPEC.loader.exec_module(prel)


def _git(repo: Path, *args: str) -> str:
    return subprocess.check_output(["git", *args], cwd=repo, text=True).strip()


def _init_sample_repo(
    repo: Path,
    version: str = "0.2.0",
    prerelease: str = "",
    macos_build: int = 5,
    create_tag: bool = True,
) -> None:
    _git(repo, "init", "-b", "main")
    _git(repo, "config", "user.name", "Test Bot")
    _git(repo, "config", "user.email", "test@example.com")

    (repo / "app/src/desktopMain/resources/whats-new").mkdir(parents=True)
    (repo / "web/src/shared/app").mkdir(parents=True)

    (repo / rpr.VERSION_PROPERTIES_REL).write_text(
        f"version={version}\nprerelease={prerelease}\nmacosBuild={macos_build}\n",
        encoding="utf-8",
    )
    (repo / rpr.WHATS_NEW_EN_REL).write_text(
        f"# [{version}] - 2026-12-03\n\n## Previous release\n\n- Initial highlights.\n",
        encoding="utf-8",
    )
    (repo / rpr.WHATS_NEW_ZH_REL).write_text(
        f"# [{version}] - 2026-12-03\n\n## 上一版本更新\n\n- 初始版本更新。\n",
        encoding="utf-8",
    )
    (repo / rpr.CHANGELOG_REL).write_text(
        "# Changelog\n\nAll notable changes to **NemessixPaste** are documented here.\n\n"
        f"## [{version}] - 2026-12-03\n\n### Highlights\n- Initial release.\n",
        encoding="utf-8",
    )
    (repo / rpr.WEB_MANIFEST_REL).write_text(
        json.dumps({"manifest_version": 3, "name": "NemessixPaste", "version": version}, indent=2) + "\n",
        encoding="utf-8",
    )
    (repo / rpr.WEB_PACKAGE_JSON_REL).write_text(
        json.dumps({"name": "nemessixpaste-extension", "version": version, "private": True}, indent=2) + "\n",
        encoding="utf-8",
    )
    (repo / rpr.WEB_PACKAGE_LOCK_REL).write_text(
        json.dumps(
            {
                "name": "nemessixpaste-extension",
                "version": version,
                "lockfileVersion": 3,
                "packages": {
                    "": {"name": "nemessixpaste-extension", "version": version},
                    "../core/build/dist/js/productionLibrary": {
                        "name": "NemessixPaste-core",
                        "version": version,
                    },
                    "node_modules/example": {"version": "1.2.3"},
                },
            },
            indent=2,
        )
        + "\n",
        encoding="utf-8",
    )
    (repo / rpr.WEB_VERSION_TS_REL).write_text(
        "// Auto-generated from app/src/desktopMain/resources/nemessixpaste-version.properties\n"
        "// Do not edit manually — run ./gradlew :web:generateVersion to regenerate\n\n"
        f'export const APP_VERSION = "{version}";\n',
        encoding="utf-8",
    )

    _git(repo, "add", ".")
    _git(repo, "commit", "-m", f"chore(release): prepare v{version}")
    if create_tag:
        _git(repo, "tag", f"v{version}")


def _commit_change(repo: Path, filename: str, content: str, message: str) -> str:
    path = repo / filename
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(content, encoding="utf-8")
    _git(repo, "add", filename)
    _git(repo, "commit", "-m", message)
    return _git(repo, "rev-parse", "HEAD")


class ReleasePrTest(unittest.TestCase):
    def test_zero_major_feature_and_fix_bump_patch_and_prepare_all_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            _init_sample_repo(repo, version="0.2.0", macos_build=5)
            # Simulate an older pre-fork tag that must NEVER confuse version resolution.
            _git(repo, "tag", "v1.0.1")
            _commit_change(
                repo,
                "src/macos.txt",
                "hud",
                "feat(macos): add macOS 27.3+ guided permission HUD (#27)",
            )
            _git(repo, "tag", "v0.2.0-preview.1")
            _commit_change(
                repo,
                "src/deps.txt",
                "deps",
                "build(deps): bump gradle wrapper (#28)",
            )
            _git(repo, "tag", "v0.2.0-preview.2")

            plan = rpr.build_release_plan(root=repo, release_date="2026-12-04")
            self.assertTrue(plan.should_open)
            self.assertEqual("ready", plan.reason)
            self.assertEqual("v0.2.0", plan.base_tag)
            self.assertEqual("0.2.1", plan.next_version)
            self.assertEqual("v0.2.1", plan.next_tag)
            self.assertEqual(6, plan.next_macos_build)
            self.assertEqual(("v0.2.0-preview.1", "v0.2.0-preview.2"), plan.preview_tags)
            self.assertEqual("patch", plan.bump_used)

            changed = rpr.apply_release_plan(plan, root=repo)
            self.assertEqual(8, len(changed))

            # Verify preview-release.py extracts the ENTIRE generated whats-new section!
            en_extracted = prel._extract_latest_whats_new(repo / rpr.WHATS_NEW_EN_REL)
            zh_extracted = prel._extract_latest_whats_new(repo / rpr.WHATS_NEW_ZH_REL)
            self.assertIn("NemessixPaste 0.2.1 Release Notes", en_extracted)
            self.assertIn("#27", en_extracted)
            self.assertIn("#28", en_extracted)
            self.assertIn("NemessixPaste 0.2.1 更新内容", zh_extracted)
            self.assertIn("#27", zh_extracted)
            self.assertIn("#28", zh_extracted)

            # Verify preview-release.py resolves v0.2.1 as stable official Latest release!
            props = prel.read_version_properties(repo / rpr.VERSION_PROPERTIES_REL)
            existing = prel.list_git_tags(props["version"], cwd=repo)
            resolved_tag = prel.resolve_tag(props["version"], props.get("prerelease", ""), existing)
            self.assertEqual("v0.2.1", resolved_tag)
            self.assertFalse(prel.is_prerelease_tag(resolved_tag))

            # Verify package-lock.json only bumped workspace versions and left third-party untouched.
            lock_data = json.loads((repo / rpr.WEB_PACKAGE_LOCK_REL).read_text(encoding="utf-8"))
            self.assertEqual("0.2.1", lock_data["version"])
            self.assertEqual("0.2.1", lock_data["packages"][""]["version"])
            self.assertEqual("0.2.1", lock_data["packages"]["../core/build/dist/js/productionLibrary"]["version"])
            self.assertEqual("1.2.3", lock_data["packages"]["node_modules/example"]["version"])

            # Verify PR body includes preview tags and merge instructions.
            body = rpr.render_pr_body(plan)
            self.assertIn("`v0.2.0-preview.1`, `v0.2.0-preview.2`", body)
            self.assertIn("`5` → `6`", body)
            self.assertIn("`v0.2.1`", body)

            # Idempotent re-apply produces identical files without duplicating sections.
            en_before = (repo / rpr.WHATS_NEW_EN_REL).read_text(encoding="utf-8")
            zh_before = (repo / rpr.WHATS_NEW_ZH_REL).read_text(encoding="utf-8")
            cl_before = (repo / rpr.CHANGELOG_REL).read_text(encoding="utf-8")
            rpr.apply_release_plan(plan, root=repo)
            self.assertEqual(en_before, (repo / rpr.WHATS_NEW_EN_REL).read_text(encoding="utf-8"))
            self.assertEqual(zh_before, (repo / rpr.WHATS_NEW_ZH_REL).read_text(encoding="utf-8"))
            self.assertEqual(cl_before, (repo / rpr.CHANGELOG_REL).read_text(encoding="utf-8"))

    def test_pending_release_skips_when_configured_version_tag_not_yet_published(self):
        """Crucial race guard: right after merging the Release v0.2.1 PR into main,
        `nemessixpaste-version.properties` has `0.2.1` while `v0.2.1` is still being built.
        `release-pr.py` MUST NOT open a premature `v0.2.2` PR!
        """
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            _init_sample_repo(repo, version="0.2.1", macos_build=6, create_tag=False)
            plan = rpr.build_release_plan(root=repo, release_date="2026-12-04")
            self.assertFalse(plan.should_open)
            self.assertEqual("pending_release", plan.reason)
            self.assertEqual("", plan.next_version)

    def test_skips_when_no_commits_since_current_stable_tag(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            _init_sample_repo(repo, version="0.2.0", macos_build=5, create_tag=True)
            plan = rpr.build_release_plan(root=repo, release_date="2026-12-04")
            self.assertFalse(plan.should_open)
            self.assertEqual("no_commits", plan.reason)

    def test_macos_build_always_exceeds_highest_preview_number(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            _init_sample_repo(repo, version="0.2.0", macos_build=5)
            _commit_change(repo, "a.txt", "1", "fix(ui): polish tray icon (#31)")
            _git(repo, "tag", "v0.2.0-preview.9")
            plan = rpr.build_release_plan(root=repo, release_date="2026-12-04")
            self.assertTrue(plan.should_open)
            self.assertEqual(10, plan.next_macos_build)

    def test_breaking_change_in_zero_major_bumps_minor_and_post_one_bumps_major(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            _init_sample_repo(repo, version="0.2.0", macos_build=5)
            _commit_change(repo, "a.txt", "1", "feat(protocol)!: upgrade sync wire format (#40)")
            plan = rpr.build_release_plan(root=repo, release_date="2026-12-04")
            self.assertEqual("0.3.0", plan.next_version)
            self.assertEqual("minor", plan.bump_used)

        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            _init_sample_repo(repo, version="1.2.3", macos_build=12)
            _commit_change(repo, "a.txt", "1", "feat(ui): add widget (#41)")
            plan_minor = rpr.build_release_plan(root=repo, release_date="2026-12-04")
            self.assertEqual("1.3.0", plan_minor.next_version)

            _commit_change(
                repo,
                "b.txt",
                "2",
                "refactor(core): drop legacy API\n\nBREAKING CHANGE: removed v1 sync endpoint",
            )
            plan_major = rpr.build_release_plan(root=repo, release_date="2026-12-04")
            self.assertEqual("2.0.0", plan_major.next_version)
            self.assertEqual("major", plan_major.bump_used)

    def test_explicit_bump_target_version_and_release_as_footer(self):
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            _init_sample_repo(repo, version="0.2.0", macos_build=5)
            _commit_change(repo, "a.txt", "1", "fix(sync): retry socket\n\nRelease-As: 0.3.0")

            plan_ra = rpr.build_release_plan(root=repo, release_date="2026-12-04")
            self.assertEqual("0.3.0", plan_ra.next_version)
            self.assertEqual("release-as", plan_ra.bump_used)

            plan_explicit = rpr.build_release_plan(root=repo, target_version="1.0.0", release_date="2026-12-04")
            self.assertEqual("1.0.0", plan_explicit.next_version)
            self.assertEqual("explicit", plan_explicit.bump_used)

            plan_minor = rpr.build_release_plan(root=repo, bump="minor", release_date="2026-12-04")
            self.assertEqual("0.3.0", plan_minor.next_version)

            # Reject downgrade or colliding tag.
            with self.assertRaises(ValueError):
                rpr.build_release_plan(root=repo, target_version="0.2.0")
            _git(repo, "tag", "v0.2.1")
            with self.assertRaises(ValueError):
                rpr.build_release_plan(root=repo, bump="patch")


if __name__ == "__main__":
    unittest.main()

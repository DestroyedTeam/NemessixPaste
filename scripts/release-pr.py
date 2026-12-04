#!/usr/bin/env python3
"""Plan and prepare rolling Release PRs for NemessixPaste stable releases.

Day-to-day merges to `main` keep publishing immutable `vX.Y.Z-preview.N`
GitHub Pre-releases through `.github/workflows/build-preview.yml`.
This script maintains a single rolling Release PR (`release/next`) that
aggregates all commits since the current stable tag, bumps version metadata
and bilingual changelogs, and prepares `main` so that merging the Release PR
automatically triggers an official `Latest` GitHub Release `vX.Y.Z`.
"""
import argparse
from dataclasses import dataclass
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import subprocess
from typing import Iterable

ROOT = Path(__file__).resolve().parents[1]

VERSION_PROPERTIES_REL = Path("app/src/desktopMain/resources/nemessixpaste-version.properties")
WHATS_NEW_EN_REL = Path("app/src/desktopMain/resources/whats-new/en.md")
WHATS_NEW_ZH_REL = Path("app/src/desktopMain/resources/whats-new/zh.md")
CHANGELOG_REL = Path("CHANGELOG.md")
WEB_MANIFEST_REL = Path("web/manifest.json")
WEB_PACKAGE_JSON_REL = Path("web/package.json")
WEB_PACKAGE_LOCK_REL = Path("web/package-lock.json")
WEB_VERSION_TS_REL = Path("web/src/shared/app/version.generated.ts")

SEMVER_RE = re.compile(r"^(\d+)\.(\d+)\.(\d+)$")
CONVENTIONAL_RE = re.compile(
    r"^(?:(?::[a-z0-9_+-]+:|[^\w\s]+)\s+)?"
    r"(?P<type>[a-zA-Z][a-zA-Z0-9_-]*)"
    r"(?:\((?P<scope>[^)]+)\))?"
    r"(?P<breaking>!)?"
    r":\s*(?P<desc>.+?)$"
)
TRAILING_PR_RE = re.compile(r"\s*\(#(?P<pr>\d+)\)\s*$")
RELEASE_AS_RE = re.compile(r"(?im)^Release-As:\s*v?(\d+\.\d+\.\d+)\s*$")
BREAKING_FOOTER_RE = re.compile(r"(?m)^BREAKING[ -]CHANGE:\s*")
RELEASE_COMMIT_RE = re.compile(r"^(?:chore\(release\):|:bookmark:\s*Release\b|🔖\s*Release\b)", re.IGNORECASE)
WHATS_NEW_HEADER_RE = re.compile(r"^#\s*\[([^]]+)]\s*-\s*(\d{4}-\d{2}-\d{2})\s*$")
CHANGELOG_HEADER_RE = re.compile(r"^##\s*\[([^]]+)]\s*-\s*(\d{4}-\d{2}-\d{2})\s*$")

CATEGORY_ORDER = ("breaking", "feat", "fix", "perf", "deps", "other")
CATEGORY_LABELS = {
    "breaking": ("Breaking Changes", "Breaking", "破坏性变更"),
    "feat": ("Features", "Feature", "新功能"),
    "fix": ("Bug Fixes", "Fix", "问题修复"),
    "perf": ("Improvements", "Improvement", "优化与重构"),
    "deps": ("Dependencies", "Dependency", "依赖更新"),
    "other": ("Maintenance & Tooling", "Maintenance", "维护与构建"),
}


@dataclass(frozen=True)
class CommitEntry:
    sha: str
    short_sha: str
    subject: str
    body: str
    commit_type: str
    scope: str | None
    description: str
    pr_number: int | None
    breaking: bool
    category: str


@dataclass(frozen=True)
class ReleasePlan:
    should_open: bool
    reason: str
    current_version: str
    current_prerelease: str
    current_macos_build: int
    base_tag: str
    next_version: str
    next_tag: str
    next_macos_build: int
    release_date: str
    commits: tuple[CommitEntry, ...]
    preview_tags: tuple[str, ...]
    bump_used: str

    def to_dict(self) -> dict:
        return {
            "shouldOpen": self.should_open,
            "reason": self.reason,
            "currentVersion": self.current_version,
            "currentPrerelease": self.current_prerelease,
            "currentMacosBuild": self.current_macos_build,
            "baseTag": self.base_tag,
            "nextVersion": self.next_version,
            "nextTag": self.next_tag,
            "nextMacosBuild": self.next_macos_build,
            "releaseDate": self.release_date,
            "bumpUsed": self.bump_used,
            "commitCount": len(self.commits),
            "previewTags": list(self.preview_tags),
            "prTitle": f"chore(release): release {self.next_tag}" if self.next_tag else "",
            "commitMessage": f"chore(release): release {self.next_tag}" if self.next_tag else "",
        }


def parse_semver(version: str) -> tuple[int, int, int]:
    match = SEMVER_RE.fullmatch(version.strip())
    if not match:
        raise ValueError(f"Expected X.Y.Z semantic version, got {version!r}")
    return int(match.group(1)), int(match.group(2)), int(match.group(3))


def format_semver(parts: tuple[int, int, int]) -> str:
    return f"{parts[0]}.{parts[1]}.{parts[2]}"


def read_version_properties(root: Path = ROOT) -> dict[str, str]:
    path = root / VERSION_PROPERTIES_REL
    return dict(
        line.split("=", 1)
        for line in path.read_text(encoding="utf-8").splitlines()
        if "=" in line and not line.strip().startswith("#")
    )


def list_all_git_tags(root: Path = ROOT) -> set[str]:
    out = subprocess.check_output(["git", "tag", "-l"], cwd=root, text=True)
    return {line.strip() for line in out.splitlines() if line.strip()}


def list_preview_tags_for_version(version: str, existing_tags: Iterable[str]) -> list[str]:
    pattern = re.compile(rf"^v{re.escape(version)}-preview\.([1-9][0-9]*)$")
    matched: list[tuple[int, str]] = []
    for tag in existing_tags:
        m = pattern.fullmatch(tag.strip())
        if m:
            matched.append((int(m.group(1)), tag.strip()))
    matched.sort(key=lambda item: item[0])
    return [tag for _, tag in matched]


def max_preview_number(version: str, existing_tags: Iterable[str]) -> int:
    pattern = re.compile(rf"^v{re.escape(version)}-preview\.([1-9][0-9]*)$")
    max_n = 0
    for tag in existing_tags:
        m = pattern.fullmatch(tag.strip())
        if m:
            max_n = max(max_n, int(m.group(1)))
    return max_n


def find_nearest_stable_tag(root: Path = ROOT) -> str | None:
    try:
        out = subprocess.check_output(
            ["git", "tag", "--merged", "HEAD", "--sort=-creatordate", "--list", "v[0-9]*.[0-9]*.[0-9]*"],
            cwd=root,
            text=True,
        )
    except subprocess.CalledProcessError:
        return None
    for line in out.splitlines():
        tag = line.strip()
        if tag and SEMVER_RE.fullmatch(tag.removeprefix("v")):
            return tag
    return None


def parse_commit_entry(sha: str, subject: str, body: str) -> CommitEntry | None:
    clean_subject = subject.strip()
    if not clean_subject:
        return None
    if RELEASE_COMMIT_RE.match(clean_subject):
        return None

    pr_number: int | None = None
    subject_no_pr = clean_subject
    pr_match = TRAILING_PR_RE.search(clean_subject)
    if pr_match:
        pr_number = int(pr_match.group("pr"))
        subject_no_pr = clean_subject[: pr_match.start()].strip()

    commit_type = "other"
    scope: str | None = None
    description = subject_no_pr
    breaking = bool(BREAKING_FOOTER_RE.search(body))

    conv_match = CONVENTIONAL_RE.match(subject_no_pr)
    if conv_match:
        commit_type = conv_match.group("type").lower()
        scope = conv_match.group("scope").strip() if conv_match.group("scope") else None
        description = conv_match.group("desc").strip()
        if conv_match.group("breaking"):
            breaking = True
    else:
        # Strip leading shortcode or symbol emoji (e.g. `:bug: fix ...`).
        description = re.sub(r"^(?::[a-z0-9_+-]+:|[^\w\s]+)\s+", "", subject_no_pr).strip() or subject_no_pr

    if breaking:
        category = "breaking"
    elif commit_type == "feat":
        category = "feat"
    elif commit_type == "fix":
        category = "fix"
    elif commit_type in {"perf", "refactor"}:
        category = "perf"
    elif commit_type == "deps" or (commit_type in {"build", "chore"} and scope and scope.lower().startswith("deps")):
        category = "deps"
    else:
        category = "other"

    return CommitEntry(
        sha=sha.strip(),
        short_sha=sha.strip()[:8],
        subject=clean_subject,
        body=body.strip(),
        commit_type=commit_type,
        scope=scope,
        description=description,
        pr_number=pr_number,
        breaking=breaking,
        category=category,
    )


def collect_commits(base_ref: str, head_ref: str = "HEAD", root: Path = ROOT) -> list[CommitEntry]:
    raw = subprocess.check_output(
        ["git", "log", "--no-merges", "--format=%H%x1f%s%x1f%b%x1e", f"{base_ref}..{head_ref}"],
        cwd=root,
        text=True,
    )
    entries: list[CommitEntry] = []
    for record in raw.split("\x1e"):
        record = record.strip("\n")
        if not record.strip():
            continue
        parts = record.split("\x1f")
        if len(parts) < 2:
            continue
        sha = parts[0].strip()
        subject = parts[1].strip()
        body = parts[2] if len(parts) > 2 else ""
        parsed = parse_commit_entry(sha, subject, body)
        if parsed is not None:
            entries.append(parsed)
    return entries


def extract_release_as_override(commits: Iterable[CommitEntry]) -> str | None:
    for commit in commits:
        match = RELEASE_AS_RE.search(commit.body)
        if match:
            return match.group(1)
    return None


def compute_next_version(
    current_version: str,
    current_prerelease: str,
    commits: Iterable[CommitEntry],
    existing_tags: set[str],
    bump: str = "auto",
    target_version: str | None = None,
) -> tuple[str, str]:
    """Return `(next_version, bump_used)` enforcing monotonic semver and non-colliding tags."""
    cur_tuple = parse_semver(current_version)
    commit_list = list(commits)

    if target_version and target_version.strip():
        chosen = target_version.strip().removeprefix("v")
        chosen_tuple = parse_semver(chosen)
        if current_prerelease.strip():
            if chosen_tuple < cur_tuple:
                raise ValueError(f"Target version {chosen} must be >= {current_version}")
        elif chosen_tuple <= cur_tuple:
            raise ValueError(f"Target version {chosen} must be greater than current version {current_version}")
        if f"v{chosen}" in existing_tags:
            raise ValueError(f"Release tag v{chosen} already exists")
        return chosen, "explicit"

    bump_norm = bump.strip().lower()
    if bump_norm not in {"auto", "patch", "minor", "major"}:
        raise ValueError(f"Unsupported bump mode: {bump!r}")

    if current_prerelease.strip() and bump_norm == "auto":
        # Graduate an in-progress prerelease (e.g. 0.3.0-preview.1 -> 0.3.0) unless already tagged.
        if f"v{current_version}" not in existing_tags:
            return current_version, "graduate"

    if bump_norm == "auto":
        release_as = extract_release_as_override(commit_list)
        if release_as:
            chosen_tuple = parse_semver(release_as)
            if chosen_tuple <= cur_tuple:
                raise ValueError(f"Release-As version {release_as} must be greater than {current_version}")
            if f"v{release_as}" in existing_tags:
                raise ValueError(f"Release-As tag v{release_as} already exists")
            return release_as, "release-as"

        has_breaking = any(c.breaking for c in commit_list)
        has_feat = any(c.commit_type == "feat" for c in commit_list)
        major, minor, patch = cur_tuple
        if has_breaking:
            if major == 0:
                next_tuple, used = (0, minor + 1, 0), "minor"
            else:
                next_tuple, used = (major + 1, 0, 0), "major"
        elif major == 0:
            # In 0.x.y, routine features/fixes advance patch (e.g. 0.2.0 -> 0.2.1);
            # minor milestones are selected via breaking changes, Release-As, or workflow_dispatch.
            next_tuple, used = (0, minor, patch + 1), "patch"
        elif has_feat:
            next_tuple, used = (major, minor + 1, 0), "minor"
        else:
            next_tuple, used = (major, minor, patch + 1), "patch"
    elif bump_norm == "patch":
        next_tuple, used = (cur_tuple[0], cur_tuple[1], cur_tuple[2] + 1), "patch"
    elif bump_norm == "minor":
        next_tuple, used = (cur_tuple[0], cur_tuple[1] + 1, 0), "minor"
    else:
        next_tuple, used = (cur_tuple[0] + 1, 0, 0), "major"

    next_ver = format_semver(next_tuple)
    if f"v{next_ver}" in existing_tags:
        raise ValueError(f"Computed release tag v{next_ver} already exists")
    return next_ver, used


def build_release_plan(
    root: Path = ROOT,
    bump: str = "auto",
    target_version: str | None = None,
    release_date: str | None = None,
    head_ref: str = "HEAD",
) -> ReleasePlan:
    props = read_version_properties(root)
    current_version = props["version"].strip()
    parse_semver(current_version)
    current_prerelease = props.get("prerelease", "").strip()
    current_macos_build = int(props.get("macosBuild", "1").strip())
    today = release_date or datetime.now(timezone.utc).strftime("%Y-%m-%d")

    existing_tags = list_all_git_tags(root)
    current_stable_tag = f"v{current_version}"

    # Critical guard: if `prerelease` is empty and `v{current_version}` has not been tagged yet,
    # an official release for `current_version` is already pending on `main` (e.g., right after
    # merging a Release PR while `build-preview.yml` is still building & tagging it).
    if not current_prerelease and current_stable_tag not in existing_tags:
        return ReleasePlan(
            should_open=False,
            reason="pending_release",
            current_version=current_version,
            current_prerelease=current_prerelease,
            current_macos_build=current_macos_build,
            base_tag="",
            next_version="",
            next_tag="",
            next_macos_build=current_macos_build,
            release_date=today,
            commits=(),
            preview_tags=(),
            bump_used="none",
        )

    if current_stable_tag in existing_tags:
        base_tag = current_stable_tag
    else:
        nearest = find_nearest_stable_tag(root)
        if not nearest:
            return ReleasePlan(
                should_open=False,
                reason="no_base_tag",
                current_version=current_version,
                current_prerelease=current_prerelease,
                current_macos_build=current_macos_build,
                base_tag="",
                next_version="",
                next_tag="",
                next_macos_build=current_macos_build,
                release_date=today,
                commits=(),
                preview_tags=(),
                bump_used="none",
            )
        base_tag = nearest

    commits = collect_commits(base_tag, head_ref=head_ref, root=root)
    if not commits:
        return ReleasePlan(
            should_open=False,
            reason="no_commits",
            current_version=current_version,
            current_prerelease=current_prerelease,
            current_macos_build=current_macos_build,
            base_tag=base_tag,
            next_version="",
            next_tag="",
            next_macos_build=current_macos_build,
            release_date=today,
            commits=(),
            preview_tags=tuple(list_preview_tags_for_version(current_version, existing_tags)),
            bump_used="none",
        )

    next_version, bump_used = compute_next_version(
        current_version=current_version,
        current_prerelease=current_prerelease,
        commits=commits,
        existing_tags=existing_tags,
        bump=bump,
        target_version=target_version,
    )
    preview_tags = tuple(list_preview_tags_for_version(current_version, existing_tags))
    highest_preview = max_preview_number(current_version, existing_tags)
    next_macos_build = max(current_macos_build, highest_preview) + 1

    return ReleasePlan(
        should_open=True,
        reason="ready",
        current_version=current_version,
        current_prerelease=current_prerelease,
        current_macos_build=current_macos_build,
        base_tag=base_tag,
        next_version=next_version,
        next_tag=f"v{next_version}",
        next_macos_build=next_macos_build,
        release_date=today,
        commits=tuple(commits),
        preview_tags=preview_tags,
        bump_used=bump_used,
    )


def _capitalize_first(text: str) -> str:
    if not text:
        return text
    return text[0].upper() + text[1:]


def _format_ref(entry: CommitEntry) -> str:
    if entry.pr_number is not None:
        return f" (#{entry.pr_number})"
    return f" (`{entry.short_sha}`)"


def _ordered_commits(commits: Iterable[CommitEntry]) -> list[CommitEntry]:
    by_cat: dict[str, list[CommitEntry]] = {cat: [] for cat in CATEGORY_ORDER}
    for commit in commits:
        by_cat.setdefault(commit.category, []).append(commit)
    ordered: list[CommitEntry] = []
    for cat in CATEGORY_ORDER:
        ordered.extend(by_cat[cat])
    return ordered


def render_whats_new_en(plan: ReleasePlan) -> str:
    """Render top section for `whats-new/en.md` using a single `## ` heading so
    `scripts/preview-release.py:_extract_latest_whats_new()` captures the full release notes.
    """
    lines = [
        f"# [{plan.next_version}] - {plan.release_date}",
        "",
        f"## NemessixPaste {plan.next_version} Release Notes",
        "",
        f"Summary of verified changes included in NemessixPaste `{plan.next_version}` since `{plan.base_tag}`:",
        "",
    ]
    for entry in _ordered_commits(plan.commits):
        _, short_en, _ = CATEGORY_LABELS[entry.category]
        scope_part = f" ({entry.scope})" if entry.scope else ""
        lines.append(
            f"- **{short_en}{scope_part}:** {_capitalize_first(entry.description)}{_format_ref(entry)}"
        )
    return "\n".join(lines).rstrip() + "\n"


def render_whats_new_zh(plan: ReleasePlan) -> str:
    """Render top section for `whats-new/zh.md` with Chinese headings/labels so both
    `ChangelogServiceTest` and GitHub Release notes remain valid and readable.
    """
    lines = [
        f"# [{plan.next_version}] - {plan.release_date}",
        "",
        f"## NemessixPaste {plan.next_version} 更新内容",
        "",
        f"自 `{plan.base_tag}` 以来合入正式版 `{plan.next_version}` 的变更汇总：",
        "",
    ]
    for entry in _ordered_commits(plan.commits):
        _, _, label_zh = CATEGORY_LABELS[entry.category]
        scope_part = f"（{entry.scope}）" if entry.scope else ""
        lines.append(
            f"- **{label_zh}{scope_part}：** {entry.description}{_format_ref(entry)}"
        )
    return "\n".join(lines).rstrip() + "\n"


def render_changelog_section(plan: ReleasePlan) -> str:
    lines = [f"## [{plan.next_version}] - {plan.release_date}", ""]
    by_cat: dict[str, list[CommitEntry]] = {cat: [] for cat in CATEGORY_ORDER}
    for commit in plan.commits:
        by_cat.setdefault(commit.category, []).append(commit)

    for cat in CATEGORY_ORDER:
        entries = by_cat[cat]
        if not entries:
            continue
        heading_en, _, _ = CATEGORY_LABELS[cat]
        lines.append(f"### {heading_en}")
        for entry in entries:
            scope_prefix = f"**{entry.scope}**: " if entry.scope else ""
            lines.append(f"- {scope_prefix}{entry.description}{_format_ref(entry)}")
        lines.append("")
    return "\n".join(lines).rstrip() + "\n"


def render_pr_body(plan: ReleasePlan) -> str:
    lines = [
        f"## Release `{plan.next_tag}`",
        "",
        f"Automated release preparation PR tracking all changes merged to `main` since `{plan.base_tag}`.",
        f"自动维护的正式版发布 PR，汇总自 `{plan.base_tag}` 以来合入 `main` 的全部变更。",
        "",
        "### Release Summary / 发布摘要",
        "",
        "| Field | Value |",
        "| :--- | :--- |",
        f"| Previous stable tag | `{plan.base_tag}` |",
        f"| Next official release | **`{plan.next_tag}`** (`Latest`) |",
        f"| Version bump mode | `{plan.bump_used}` |",
        f"| macOS `CFBundleVersion` (`macosBuild`) | `{plan.current_macos_build}` → `{plan.next_macos_build}` |",
        f"| Included commits | `{len(plan.commits)}` |",
    ]
    if plan.preview_tags:
        preview_list = ", ".join(f"`{t}`" for t in plan.preview_tags)
        lines.append(f"| Pre-releases since `{plan.base_tag}` | {preview_list} |")

    lines.extend(["", "### Changelog / 更新日志", ""])
    by_cat: dict[str, list[CommitEntry]] = {cat: [] for cat in CATEGORY_ORDER}
    for commit in plan.commits:
        by_cat.setdefault(commit.category, []).append(commit)

    for cat in CATEGORY_ORDER:
        entries = by_cat[cat]
        if not entries:
            continue
        heading_en, _, label_zh = CATEGORY_LABELS[cat]
        lines.append(f"#### {heading_en} / {label_zh}")
        for entry in entries:
            scope_prefix = f"**{entry.scope}**: " if entry.scope else ""
            ref = f" (#{entry.pr_number}, `{entry.short_sha}`)" if entry.pr_number else f" (`{entry.short_sha}`)"
            lines.append(f"- {scope_prefix}{entry.description}{ref}")
        lines.append("")

    lines.extend(
        [
            "### What happens when you merge this PR / 合并后自动执行",
            "",
            "1. Merging this PR into `main` triggers **Native Release Build & Smoke** (`build-preview.yml`).",
            "2. CI builds, tests, and smoke-verifies **Windows x64** (`.msi` + `.zip`), **macOS arm64** (`.tar.gz`), and **Linux Debian/Ubuntu x64** (`.deb` + `.tar.gz`).",
            f"3. Once all 3 platforms pass, CI automatically creates tag **`{plan.next_tag}`** and publishes the official **`Latest`** GitHub Release with SHA-256 checksums, SLSA attestations, and bilingual notes from `whats-new/{{en,zh}}.md`.",
            "",
            "> **Note / 提示：**",
            "> - New merges to `main` keep publishing `vX.Y.Z-preview.N` pre-releases and automatically refresh this PR.",
            "> - To switch the target version (for example, to `minor` or `major`), trigger **Actions → Release PR → Run workflow** with `bump` or `target_version`.",
            "> - You may polish `app/src/desktopMain/resources/whats-new/{en,zh}.md` and `CHANGELOG.md` directly on this branch right before merging.",
        ]
    )
    return "\n".join(lines).rstrip() + "\n"


def _prepend_or_replace_section(existing_text: str, section_text: str, version: str, header_re: re.Pattern[str], anchor_prefix: str) -> str:
    """Idempotently prepend or replace the section for `version` before the first existing release entry."""
    lines = existing_text.splitlines()
    # Find the first existing release header.
    first_idx: int | None = None
    for idx, line in enumerate(lines):
        if line.startswith(anchor_prefix) and header_re.match(line.strip()):
            first_idx = idx
            break

    if first_idx is None:
        prefix = existing_text.rstrip("\n")
        if prefix:
            return prefix + "\n\n" + section_text
        return section_text

    # Check if the first existing entry already belongs to `version` (idempotent overwrite).
    first_match = header_re.match(lines[first_idx].strip())
    replace_end = first_idx
    if first_match and first_match.group(1).strip() == version:
        replace_end = len(lines)
        for idx in range(first_idx + 1, len(lines)):
            if lines[idx].startswith(anchor_prefix) and header_re.match(lines[idx].strip()):
                replace_end = idx
                break

    before = "\n".join(lines[:first_idx]).rstrip("\n")
    after = "\n".join(lines[replace_end:]).lstrip("\n")

    parts: list[str] = []
    if before:
        parts.append(before)
    parts.append(section_text.rstrip("\n"))
    if after:
        parts.append(after.rstrip("\n"))
    return "\n\n".join(parts) + "\n"


def _update_version_properties(root: Path, next_version: str, next_macos_build: int) -> None:
    path = root / VERSION_PROPERTIES_REL
    content = f"version={next_version}\nprerelease=\nmacosBuild={next_macos_build}\n"
    path.write_text(content, encoding="utf-8")


def _update_json_top_level_version(path: Path, next_version: str) -> None:
    text = path.read_text(encoding="utf-8")
    updated, count = re.subn(
        r'("version"\s*:\s*)"[^"]*"',
        rf'\g<1>"{next_version}"',
        text,
        count=1,
    )
    if count != 1:
        raise ValueError(f"Failed to update top-level version in {path}")
    json.loads(updated)
    path.write_text(updated, encoding="utf-8")


def _update_web_package_lock(path: Path, next_version: str) -> None:
    """Surgically update the 3 workspace/root version entries in web/package-lock.json
    without reformatting the rest of the lockfile.
    """
    lines = path.read_text(encoding="utf-8").splitlines(keepends=True)
    target_keys = {'""', '"../core/build/dist/js/productionLibrary"'}
    updated_root = False
    updated_keys: set[str] = set()
    active_pkg_key: str | None = None
    in_packages = False

    new_lines: list[str] = []
    for line in lines:
        stripped = line.strip()
        if not in_packages:
            if not updated_root and re.match(r'^  "version":\s*"[^"]*",?$', line):
                line = re.sub(r'("version":\s*)"[^"]*"', rf'\g<1>"{next_version}"', line, count=1)
                updated_root = True
            elif stripped == '"packages": {':
                in_packages = True
            new_lines.append(line)
            continue

        pkg_header = re.match(r'^    ("[^"]*"):\s*\{$', line)
        if pkg_header:
            key = pkg_header.group(1)
            active_pkg_key = key if key in target_keys else None
            new_lines.append(line)
            continue

        if active_pkg_key is not None:
            if line.startswith("    }"):
                active_pkg_key = None
            elif active_pkg_key not in updated_keys and re.match(r'^      "version":\s*"[^"]*",?$', line):
                line = re.sub(r'("version":\s*)"[^"]*"', rf'\g<1>"{next_version}"', line, count=1)
                updated_keys.add(active_pkg_key)
                active_pkg_key = None
        new_lines.append(line)

    updated = "".join(new_lines)
    parsed = json.loads(updated)
    if not updated_root or parsed.get("version") != next_version:
        raise ValueError(f"Failed to update root version in {path}")
    pkgs = parsed.get("packages", {})
    if pkgs.get("", {}).get("version") != next_version:
        raise ValueError(f"Failed to update packages[''] version in {path}")
    core_key = "../core/build/dist/js/productionLibrary"
    if core_key in pkgs and pkgs[core_key].get("version") != next_version:
        raise ValueError(f"Failed to update packages[{core_key!r}] version in {path}")

    path.write_text(updated, encoding="utf-8")


def _update_web_version_ts(path: Path, next_version: str) -> None:
    content = (
        "// Auto-generated from app/src/desktopMain/resources/nemessixpaste-version.properties\n"
        "// Do not edit manually — run ./gradlew :web:generateVersion to regenerate\n"
        "\n"
        f'export const APP_VERSION = "{next_version}";\n'
    )
    path.write_text(content, encoding="utf-8")


def apply_release_plan(plan: ReleasePlan, root: Path = ROOT) -> list[str]:
    if not plan.should_open:
        return []

    changed: list[str] = []

    _update_version_properties(root, plan.next_version, plan.next_macos_build)
    changed.append(VERSION_PROPERTIES_REL.as_posix())

    en_path = root / WHATS_NEW_EN_REL
    en_updated = _prepend_or_replace_section(
        en_path.read_text(encoding="utf-8"),
        render_whats_new_en(plan),
        plan.next_version,
        WHATS_NEW_HEADER_RE,
        "# [",
    )
    en_path.write_text(en_updated, encoding="utf-8")
    changed.append(WHATS_NEW_EN_REL.as_posix())

    zh_path = root / WHATS_NEW_ZH_REL
    zh_updated = _prepend_or_replace_section(
        zh_path.read_text(encoding="utf-8"),
        render_whats_new_zh(plan),
        plan.next_version,
        WHATS_NEW_HEADER_RE,
        "# [",
    )
    zh_path.write_text(zh_updated, encoding="utf-8")
    changed.append(WHATS_NEW_ZH_REL.as_posix())

    changelog_path = root / CHANGELOG_REL
    changelog_updated = _prepend_or_replace_section(
        changelog_path.read_text(encoding="utf-8"),
        render_changelog_section(plan),
        plan.next_version,
        CHANGELOG_HEADER_RE,
        "## [",
    )
    changelog_path.write_text(changelog_updated, encoding="utf-8")
    changed.append(CHANGELOG_REL.as_posix())

    for rel_path in (WEB_MANIFEST_REL, WEB_PACKAGE_JSON_REL):
        target = root / rel_path
        if target.is_file():
            _update_json_top_level_version(target, plan.next_version)
            changed.append(rel_path.as_posix())

    lock_path = root / WEB_PACKAGE_LOCK_REL
    if lock_path.is_file():
        _update_web_package_lock(lock_path, plan.next_version)
        changed.append(WEB_PACKAGE_LOCK_REL.as_posix())

    ts_path = root / WEB_VERSION_TS_REL
    if ts_path.is_file():
        _update_web_version_ts(ts_path, plan.next_version)
        changed.append(WEB_VERSION_TS_REL.as_posix())

    verify_prepared_files(plan, root=root)
    return changed


def verify_prepared_files(plan: ReleasePlan, root: Path = ROOT) -> None:
    """Verify all version-locked contracts (Gradle verifyChangelogVersion, ChangelogServiceTest,
    preview-release.py `_extract_latest_whats_new`, and web extension version parity).
    """
    props = read_version_properties(root)
    if props.get("version") != plan.next_version:
        raise ValueError(f"version.properties mismatch: {props.get('version')!r} != {plan.next_version!r}")
    if props.get("prerelease", "").strip() != "":
        raise ValueError("Release PR must clear prerelease in nemessixpaste-version.properties")
    if props.get("macosBuild") != str(plan.next_macos_build):
        raise ValueError(f"macosBuild mismatch: {props.get('macosBuild')!r} != {plan.next_macos_build!r}")

    for rel_path, require_cjk in ((WHATS_NEW_EN_REL, False), (WHATS_NEW_ZH_REL, True)):
        lines = (root / rel_path).read_text(encoding="utf-8").splitlines()
        first_header_idx = next((i for i, ln in enumerate(lines) if WHATS_NEW_HEADER_RE.match(ln.strip())), None)
        if first_header_idx is None:
            raise ValueError(f"{rel_path} missing '# [version] - YYYY-MM-DD' header")
        match = WHATS_NEW_HEADER_RE.match(lines[first_header_idx].strip())
        assert match is not None
        if match.group(1).strip() != plan.next_version:
            raise ValueError(f"{rel_path} newest entry is [{match.group(1)}], expected [{plan.next_version}]")

        next_header_idx = next(
            (i for i in range(first_header_idx + 1, len(lines)) if WHATS_NEW_HEADER_RE.match(lines[i].strip())),
            len(lines),
        )
        section_lines = lines[first_header_idx + 1 : next_header_idx]
        subheadings = [ln for ln in section_lines if ln.startswith("## ")]
        if len(subheadings) != 1:
            raise ValueError(
                f"{rel_path} newest section must contain exactly one '## ' subheading so preview-release.py extracts all notes; found {len(subheadings)}"
            )
        if require_cjk and not any(0x4E00 <= ord(ch) <= 0x9FFF for ln in section_lines for ch in ln):
            raise ValueError(f"{rel_path} newest section must contain Chinese characters")

    changelog_lines = (root / CHANGELOG_REL).read_text(encoding="utf-8").splitlines()
    first_cl = next((CHANGELOG_HEADER_RE.match(ln.strip()) for ln in changelog_lines if CHANGELOG_HEADER_RE.match(ln.strip())), None)
    if first_cl is None or first_cl.group(1).strip() != plan.next_version:
        raise ValueError(f"{CHANGELOG_REL} newest entry does not match {plan.next_version}")

    for rel_path in (WEB_MANIFEST_REL, WEB_PACKAGE_JSON_REL):
        target = root / rel_path
        if target.is_file():
            data = json.loads(target.read_text(encoding="utf-8"))
            if data.get("version") != plan.next_version:
                raise ValueError(f"{rel_path} version mismatch: {data.get('version')!r} != {plan.next_version!r}")

    ts_path = root / WEB_VERSION_TS_REL
    if ts_path.is_file():
        expected_line = f'export const APP_VERSION = "{plan.next_version}";'
        if expected_line not in ts_path.read_text(encoding="utf-8"):
            raise ValueError(f"{WEB_VERSION_TS_REL} missing {expected_line}")


def _write_github_output(plan: ReleasePlan, output_path: Path | None) -> None:
    gh_out = output_path or (Path(os.environ["GITHUB_OUTPUT"]) if os.environ.get("GITHUB_OUTPUT") else None)
    if gh_out is None:
        return
    summary = plan.to_dict()
    with gh_out.open("a", encoding="utf-8") as stream:
        stream.write(f"should_open={'true' if plan.should_open else 'false'}\n")
        stream.write(f"reason={plan.reason}\n")
        stream.write(f"current_version={plan.current_version}\n")
        stream.write(f"base_tag={plan.base_tag}\n")
        stream.write(f"next_version={plan.next_version}\n")
        stream.write(f"next_tag={plan.next_tag}\n")
        stream.write(f"next_macos_build={plan.next_macos_build}\n")
        stream.write(f"bump_used={plan.bump_used}\n")
        stream.write(f"pr_title={summary['prTitle']}\n")
        stream.write(f"commit_message={summary['commitMessage']}\n")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    for cmd_name, help_text in (
        ("plan", "Compute the Release PR plan without modifying files"),
        ("prepare", "Apply Release PR version/changelog updates and write PR body"),
    ):
        p = sub.add_parser(cmd_name, help=help_text)
        p.add_argument("--root", type=Path, default=ROOT, help="Repository root path")
        p.add_argument("--bump", default="auto", choices=("auto", "patch", "minor", "major"))
        p.add_argument("--target-version", default="", help="Optional explicit X.Y.Z target version")
        p.add_argument("--date", default="", help="Optional YYYY-MM-DD release date override")
        p.add_argument("--head-ref", default="HEAD", help="Git ref to compare against the base tag")
        p.add_argument("--github-output", type=Path, default=None, help="Optional GITHUB_OUTPUT file")
        p.add_argument("--pr-body-file", type=Path, default=None, help="Optional file to write PR markdown body")

    args = parser.parse_args()
    plan = build_release_plan(
        root=args.root.resolve(),
        bump=args.bump,
        target_version=args.target_version or None,
        release_date=args.date or None,
        head_ref=args.head_ref,
    )
    _write_github_output(plan, args.github_output)

    result = plan.to_dict()
    if args.command == "prepare" and plan.should_open:
        result["changedFiles"] = apply_release_plan(plan, root=args.root.resolve())
        if args.pr_body_file is not None:
            args.pr_body_file.parent.mkdir(parents=True, exist_ok=True)
            args.pr_body_file.write_text(render_pr_body(plan), encoding="utf-8")
            result["prBodyFile"] = str(args.pr_body_file)
    elif args.pr_body_file is not None and plan.should_open:
        args.pr_body_file.parent.mkdir(parents=True, exist_ok=True)
        args.pr_body_file.write_text(render_pr_body(plan), encoding="utf-8")
        result["prBodyFile"] = str(args.pr_body_file)

    print(json.dumps(result, indent=2, ensure_ascii=False))


if __name__ == "__main__":
    main()

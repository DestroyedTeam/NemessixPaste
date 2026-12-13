#!/usr/bin/env python3
"""Resolve immutable preview release tags and assemble verified multi-platform Release assets."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

ROOT = Path(__file__).resolve().parents[1]
VERSION_PROPERTIES_PATH = ROOT / "app/src/desktopMain/resources/nemessixpaste-version.properties"
WHATS_NEW_EN_PATH = ROOT / "app/src/desktopMain/resources/whats-new/en.md"
WHATS_NEW_ZH_PATH = ROOT / "app/src/desktopMain/resources/whats-new/zh.md"

# Expected release platforms and their primary deliverables (archive + optional native installer).
RELEASE_PLATFORMS = (
    ("windows-x64", "Windows (x64)", ".zip", ".msi"),
    ("macos-arm64", "macOS (Apple Silicon arm64)", ".tar.gz", None),
    ("linux-x64", "Linux — Debian / Ubuntu (x64)", ".tar.gz", ".deb"),
    ("linux-arm64", "Linux — Debian / Ubuntu (arm64)", ".tar.gz", ".deb"),
)


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def read_version_properties(path: Path = VERSION_PROPERTIES_PATH) -> dict[str, str]:
    return dict(
        line.split("=", 1)
        for line in path.read_text(encoding="utf-8").splitlines()
        if "=" in line and not line.strip().startswith("#")
    )


def validate_preview_tag(tag: str, base_version: str) -> int:
    clean = tag.strip()
    if clean == f"v{base_version}":
        return 0
    match = re.fullmatch(rf"v{re.escape(base_version)}-preview\.([1-9][0-9]*)", clean)
    if not match:
        raise ValueError(f"Expected v{base_version} or v{base_version}-preview.N, got {tag!r}")
    return int(match.group(1))


def is_prerelease_tag(tag: str) -> bool:
    return "-" in tag.strip()


def list_git_tags(version: str, cwd: Path = ROOT) -> list[str]:
    out = subprocess.check_output(
        ["git", "tag", "-l", f"v{version}", f"v{version}-preview.*"],
        cwd=cwd,
        text=True,
    )
    return [line.strip() for line in out.splitlines() if line.strip()]


def resolve_tag(
    base_version: str,
    configured_prerelease: str,
    existing_tags: list[str],
    requested_tag: str | None = None,
) -> str:
    """Select the release or preview tag to build/publish without ever moving an existing tag."""
    if requested_tag and requested_tag.strip():
        tag = requested_tag.strip()
        validate_preview_tag(tag, base_version)
        return tag

    existing_set = set(existing_tags)
    prerelease = configured_prerelease.strip()
    pattern = re.compile(rf"^v{re.escape(base_version)}-preview\.([1-9][0-9]*)$")

    if not prerelease:
        stable_tag = f"v{base_version}"
        if stable_tag not in existing_set:
            return stable_tag
        max_n = 0
        for tag in existing_set:
            m = pattern.fullmatch(tag)
            if m:
                max_n = max(max_n, int(m.group(1)))
        return f"v{base_version}-preview.{max_n + 1}"

    m_cfg = re.fullmatch(r"preview\.([1-9][0-9]*)", prerelease)
    configured_n = int(m_cfg.group(1)) if m_cfg else 1
    default_tag = f"v{base_version}-preview.{configured_n}"
    if default_tag not in existing_set:
        return default_tag

    max_n = configured_n
    for tag in existing_set:
        m = pattern.fullmatch(tag)
        if m:
            max_n = max(max_n, int(m.group(1)))
    return f"v{base_version}-preview.{max_n + 1}"


def _format_size(num_bytes: int) -> str:
    if num_bytes >= 1024 * 1024:
        return f"{num_bytes / (1024 * 1024):.1f} MiB"
    if num_bytes >= 1024:
        return f"{num_bytes / 1024:.1f} KiB"
    return f"{num_bytes} B"


def _parse_checksum_file(path: Path) -> dict[str, str]:
    entries: dict[str, str] = {}
    for raw_line in path.read_text(encoding="utf-8").splitlines():
        line = raw_line.strip()
        if not line:
            continue
        parts = line.split(None, 1)
        if len(parts) != 2 or not re.fullmatch(r"[0-9a-f]{64}", parts[0].lower()):
            raise ValueError(f"Malformed SHA-256 entry in {path.name}: {raw_line!r}")
        entries[parts[1].strip()] = parts[0].lower()
    return entries


def _extract_latest_whats_new(path: Path | None) -> str:
    if path is None or not path.is_file():
        return ""
    lines = path.read_text(encoding="utf-8").splitlines()
    # Grab the first `## ...` subsection under the top `# [...]` release header.
    start = None
    for idx, line in enumerate(lines):
        if line.startswith("## "):
            start = idx
            break
    if start is None:
        return ""
    end = len(lines)
    for idx in range(start + 1, len(lines)):
        if lines[idx].startswith("# ") or lines[idx].startswith("## "):
            end = idx
            break
    return "\n".join(lines[start:end]).strip()


def _index_artifacts(artifacts_dir: Path) -> dict[str, Path]:
    indexed: dict[str, Path] = {}
    for path in sorted(artifacts_dir.rglob("*")):
        if not path.is_file():
            continue
        if "crosspaste" in path.name.lower():
            raise ValueError(f"Unexpected legacy-branded release artifact: {path.name}")
        # Per-platform Actions artifacts also carry identically named smoke diagnostics
        # (`gui-smoke.json`, `headless-smoke.json`); only index target-scoped release files.
        if not (path.name.startswith("NemessixPaste-") or path.name.startswith("SHA256SUMS-")):
            continue
        existing = indexed.get(path.name)
        if existing is not None:
            if sha256_file(existing) != sha256_file(path):
                raise ValueError(f"Conflicting duplicate artifact file: {path.name}")
            continue
        indexed[path.name] = path
    return indexed


def prepare_assets(
    tag: str,
    artifacts_dir: Path,
    output_dir: Path,
    notes_file: Path | None = None,
    expected_commit: str | None = None,
    run_url: str | None = None,
    whats_new_en: Path | None = WHATS_NEW_EN_PATH,
    whats_new_zh: Path | None = WHATS_NEW_ZH_PATH,
) -> dict:
    """Verify all 3 platform artifacts, copy them cleanly, build consolidated SHA256SUMS, and render notes."""
    artifacts_dir = Path(artifacts_dir).resolve()
    output_dir = Path(output_dir).resolve()
    if output_dir.exists():
        shutil.rmtree(output_dir)
    output_dir.mkdir(parents=True, exist_ok=True)

    indexed = _index_artifacts(artifacts_dir)
    consolidated_sums: list[str] = []
    table_rows: list[str] = []
    verified_commit: str | None = expected_commit
    copied_files: list[str] = []

    for target, label, archive_ext, installer_ext in RELEASE_PLATFORMS:
        stem = f"NemessixPaste-{tag}-{target}"
        archive_name = f"{stem}{archive_ext}"
        archive_sha_name = f"{stem}.sha256"
        manifest_name = f"{stem}.json"
        sums_name = f"SHA256SUMS-{tag}-{target}.txt"

        required_names = [archive_name, archive_sha_name, manifest_name, sums_name]
        installer_name = f"{stem}{installer_ext}" if installer_ext else None
        installer_sha_name = f"{installer_name}.sha256" if installer_name else None
        if installer_name and installer_sha_name:
            required_names.extend([installer_name, installer_sha_name])

        for name in required_names:
            src = indexed.get(name)
            if src is None or src.stat().st_size == 0:
                raise ValueError(f"Missing or empty release artifact for {target}: {name}")

        # Verify manifest metadata and commit identity.
        manifest = json.loads(indexed[manifest_name].read_text(encoding="utf-8"))
        if manifest.get("tag") != tag:
            raise ValueError(f"Manifest {manifest_name} tag mismatch: {manifest.get('tag')!r} != {tag!r}")
        if manifest.get("target") != target:
            raise ValueError(f"Manifest {manifest_name} target mismatch: {manifest.get('target')!r} != {target!r}")
        if manifest.get("appEnvironment") != "PRODUCTION":
            raise ValueError(f"Manifest {manifest_name} must be PRODUCTION, got {manifest.get('appEnvironment')!r}")
        source_commit = manifest.get("sourceCommit")
        if expected_commit and source_commit != expected_commit:
            raise ValueError(
                f"Manifest {manifest_name} commit mismatch: {source_commit!r} != {expected_commit!r}"
            )
        if verified_commit is None:
            verified_commit = source_commit
        elif source_commit != verified_commit:
            raise ValueError(
                f"Cross-platform commit mismatch in {manifest_name}: {source_commit!r} != {verified_commit!r}"
            )

        # Verify SHA-256 of archive (and installer if present) against both .sha256 and SHA256SUMS.
        target_sums = _parse_checksum_file(indexed[sums_name])

        def verify_deliverable(filename: str, sha_filename: str, kind_label: str) -> None:
            file_path = indexed[filename]
            actual = sha256_file(file_path)
            per_file = _parse_checksum_file(indexed[sha_filename])
            if per_file.get(filename) != actual:
                raise ValueError(f"SHA-256 mismatch for {filename} against {sha_filename}")
            if target_sums.get(filename) != actual:
                raise ValueError(f"SHA-256 mismatch for {filename} against {sums_name}")
            consolidated_sums.append(f"{actual}  {filename}")
            table_rows.append(
                f"| {label} | `{filename}` | {kind_label} | {_format_size(file_path.stat().st_size)} | `{actual[:16]}...` |"
            )

        if installer_name and installer_sha_name:
            installer_kind = "MSI installer" if installer_ext == ".msi" else "Debian `.deb` package"
            verify_deliverable(installer_name, installer_sha_name, installer_kind)
        archive_kind = "Portable ZIP" if archive_ext == ".zip" else "Portable `.tar.gz`"
        verify_deliverable(archive_name, archive_sha_name, archive_kind)

        # Copy all release deliverables for this target (except per-target SHA256SUMS, replaced by consolidated).
        for name in required_names:
            if name == sums_name:
                continue
            shutil.copy2(indexed[name], output_dir / name)
            copied_files.append(name)

    consolidated_name = f"SHA256SUMS-{tag}.txt"
    (output_dir / consolidated_name).write_text("\n".join(consolidated_sums) + "\n", encoding="utf-8")
    copied_files.append(consolidated_name)

    release_kind = "pre-release" if is_prerelease_tag(tag) else "release"
    notes_parts = [
        f"# NemessixPaste `{tag}`",
        "",
        f"Automated multi-platform {release_kind} built and smoke-verified on GitHub Actions (`Windows x64`, `macOS arm64`, `Linux Debian/Ubuntu x64`, `Linux Debian/Ubuntu arm64`).",
        "",
        f"- **Source commit**: `{verified_commit or 'unknown'}`",
    ]
    if run_url:
        notes_parts.append(f"- **Workflow run**: {run_url}")
    notes_parts.extend(
        [
            "",
            "## Downloads",
            "",
            "| Platform | File | Type | Size | SHA-256 (prefix) |",
            "| :--- | :--- | :--- | ---: | :--- |",
            *table_rows,
            "",
            f"Full SHA-256 checksums for every package are published in `{consolidated_name}` and per-file `.sha256` files.",
            "Packages follow the unsigned / ad-hoc open-source verification policy in `doc/en/OpenSourceSigningPolicy.md`.",
        ]
    )

    en_notes = _extract_latest_whats_new(whats_new_en)
    zh_notes = _extract_latest_whats_new(whats_new_zh)
    if en_notes:
        notes_parts.extend(["", "---", "", en_notes])
    if zh_notes:
        notes_parts.extend(["", "---", "", zh_notes])

    notes_text = "\n".join(notes_parts).strip() + "\n"
    if notes_file is not None:
        notes_file = Path(notes_file)
        notes_file.parent.mkdir(parents=True, exist_ok=True)
        notes_file.write_text(notes_text, encoding="utf-8")

    return {
        "tag": tag,
        "sourceCommit": verified_commit,
        "assetCount": len(copied_files),
        "assets": sorted(copied_files),
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    p_resolve = sub.add_parser("resolve-tag", help="Resolve the next immutable preview release tag")
    p_resolve.add_argument("--requested-tag", default="", help="Optional explicit preview tag override")
    p_resolve.add_argument("--github-output", type=Path, default=None, help="Optional GITHUB_OUTPUT file")

    p_prep = sub.add_parser("prepare-assets", help="Verify and collect all 3 platform artifacts for a Release")
    p_prep.add_argument("--tag", required=True)
    p_prep.add_argument("--artifacts-dir", type=Path, required=True)
    p_prep.add_argument("--output-dir", type=Path, required=True)
    p_prep.add_argument("--notes-file", type=Path, default=None)
    p_prep.add_argument("--expected-commit", default=None)
    p_prep.add_argument("--run-url", default=None)

    args = parser.parse_args()
    if args.command == "resolve-tag":
        props = read_version_properties()
        base_version = props["version"].strip()
        configured_pre = props.get("prerelease", "").strip()
        existing = list_git_tags(base_version)
        tag = resolve_tag(base_version, configured_pre, existing, requested_tag=args.requested_tag)
        pre_flag = "true" if is_prerelease_tag(tag) else "false"
        gh_out = args.github_output or (Path(os.environ["GITHUB_OUTPUT"]) if os.environ.get("GITHUB_OUTPUT") else None)
        if gh_out is not None:
            with gh_out.open("a", encoding="utf-8") as stream:
                stream.write(f"tag={tag}\nis_prerelease={pre_flag}\n")
        print(json.dumps({"tag": tag, "isPrerelease": is_prerelease_tag(tag), "existingCount": len(existing)}))
    else:
        props = read_version_properties()
        validate_preview_tag(args.tag, props["version"].strip())
        summary = prepare_assets(
            tag=args.tag,
            artifacts_dir=args.artifacts_dir,
            output_dir=args.output_dir,
            notes_file=args.notes_file,
            expected_commit=args.expected_commit,
            run_url=args.run_url,
        )
        print(json.dumps(summary, indent=2))


if __name__ == "__main__":
    main()

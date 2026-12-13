#!/usr/bin/env python3
"""Stdlib-only package identity, native Rust core, and installed-process readiness guards."""
import argparse
import io
import json
import os
from pathlib import Path
import shutil
import struct
import subprocess
import tarfile
import tempfile
import time
import zipfile

RELEASE_RUST_CORE_TARGETS = (
    "darwin-aarch64",
    "darwin-x86-64",
    "win32-x86-64",
    "linux-x86-64",
    "linux-aarch64",
)

RUST_CORE_LIB_NAMES = {
    "darwin-aarch64": "libnemessix_core.dylib",
    "darwin-x86-64": "libnemessix_core.dylib",
    "win32-x86-64": "nemessix_core.dll",
    "win32-aarch64": "nemessix_core.dll",
    "linux-x86-64": "libnemessix_core.so",
    "linux-aarch64": "libnemessix_core.so",
}

RUST_CORE_TARGET_ALIASES = {
    "darwin-aarch64": "darwin-aarch64",
    "macos-arm64": "darwin-aarch64",
    "darwin-x86-64": "darwin-x86-64",
    "macos-x64": "darwin-x86-64",
    "win32-x86-64": "win32-x86-64",
    "windows-x64": "win32-x86-64",
    "win32-aarch64": "win32-aarch64",
    "windows-arm64": "win32-aarch64",
    "linux-x86-64": "linux-x86-64",
    "linux-x64": "linux-x86-64",
    "linux-aarch64": "linux-aarch64",
    "linux-arm64": "linux-aarch64",
}

_MACHO_CPUTYPE_TO_ARCH = {
    0x0100000C: "darwin-aarch64",
    0x01000007: "darwin-x86-64",
}

_PE_MACHINE_TO_ARCH = {
    0x8664: "win32-x86-64",
    0xAA64: "win32-aarch64",
}

_ELF_MACHINE_TO_ARCH = {
    0x003E: "linux-x86-64",
    0x00B7: "linux-aarch64",
}


def verify_identity(config):
    section = None
    identities = []
    raw = Path(config).read_bytes().decode("utf-8")
    # Universal-newline reads would hide a second CR introduced by an installer
    # writing already-CRLF text with Windows newline translation enabled.
    if "\r\r\n" in raw:
        raise ValueError("Malformed CRCRLF launcher configuration; preserve original newline bytes when installing")
    for line in raw.splitlines():
        line = line.strip()
        if line.startswith("[") and line.endswith("]"):
            section = line
        elif section == "[JavaOptions]":
            key, separator, value = line.partition("=")
            if separator and key.strip() == "java-options":
                value = value.strip()
                if value.startswith("-DappEnv"):
                    identities.append(value)
    if identities != ["-DappEnv=PRODUCTION"]:
        raise ValueError("Packaged runtime must use exactly one PRODUCTION identity; prerelease versioning must not change the existing data/Keychain namespace")
    return "PRODUCTION"


def endpoint_pid(data):
    # Never print or return the endpoint's authentication token.
    descriptor = json.loads((Path(data) / "cli-endpoint.json").read_text(encoding="utf-8"))
    return descriptor.get("pid") if isinstance(descriptor, dict) else None


def ready_for_pid(cli, data, pid):
    try:
        if endpoint_pid(data) != pid:
            return False
        env = dict(os.environ)
        env["NEMESSIXPASTE_USER_DATA_DIR"] = str(data)
        result = subprocess.run([str(cli), "--json", "--no-start", "status"], env=env, capture_output=True, timeout=3)
        if result.returncode != 0:
            return False
        status = json.loads(result.stdout)
        if not isinstance(status, dict) or status.get("running") is not True:
            return False
        return endpoint_pid(data) == pid
    except (OSError, ValueError, subprocess.TimeoutExpired):
        return False


def wait_ready(cli, data, pid, timeout):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        os.kill(pid, 0)
        if ready_for_pid(cli, data, pid):
            return
        time.sleep(0.5)
    raise RuntimeError("Installed application never published a ready control plane for its own PID; a live startup-error dialog is not readiness")


def normalize_rust_core_target(target):
    if not isinstance(target, str):
        raise ValueError(f"Unsupported Rust core target: {target!r}")
    normalized = RUST_CORE_TARGET_ALIASES.get(target.strip().lower())
    if normalized is None:
        raise ValueError(f"Unsupported Rust core target: {target!r}")
    return normalized


def inspect_native_binary_arch(raw_bytes):
    raw = bytes(raw_bytes)
    if not raw:
        raise ValueError("Empty native binary")

    magic4 = raw[:4]

    # Mach-O 64-bit (little-endian MH_MAGIC_64 on disk: CF FA ED FE; big-endian: FE ED FA CF)
    if magic4 in (b"\xcf\xfa\xed\xfe", b"\xfe\xed\xfa\xcf"):
        if len(raw) < 8:
            raise ValueError("Truncated Mach-O 64-bit header")
        endian = "<" if magic4 == b"\xcf\xfa\xed\xfe" else ">"
        cputype = struct.unpack_from(f"{endian}I", raw, 4)[0]
        arch = _MACHO_CPUTYPE_TO_ARCH.get(cputype)
        if arch is None:
            raise ValueError(f"Unsupported Mach-O 64-bit cputype: 0x{cputype:08X}")
        return frozenset((arch,))

    # Universal/Fat Mach-O (32-bit or 64-bit fat_arch table)
    if magic4 in (b"\xca\xfe\xba\xbe", b"\xbe\xba\xfe\xca", b"\xca\xfe\xba\xbf", b"\xbf\xba\xfe\xca"):
        if len(raw) < 8:
            raise ValueError("Truncated Universal/Fat Mach-O header")
        endian = ">" if magic4 in (b"\xca\xfe\xba\xbe", b"\xca\xfe\xba\xbf") else "<"
        is_fat64 = magic4 in (b"\xca\xfe\xba\xbf", b"\xbf\xba\xfe\xca")
        entry_size = 32 if is_fat64 else 20
        nfat_arch = struct.unpack_from(f"{endian}I", raw, 4)[0]
        if nfat_arch == 0 or nfat_arch > 32:
            raise ValueError(f"Invalid Universal/Fat Mach-O slice count: {nfat_arch}")
        table_end = 8 + nfat_arch * entry_size
        if len(raw) < table_end:
            raise ValueError("Truncated Universal/Fat Mach-O arch table")
        arches = set()
        for index in range(nfat_arch):
            entry_offset = 8 + index * entry_size
            cputype = struct.unpack_from(f"{endian}I", raw, entry_offset)[0]
            arch = _MACHO_CPUTYPE_TO_ARCH.get(cputype)
            if arch is None:
                continue
            if is_fat64:
                slice_offset, slice_size = struct.unpack_from(f"{endian}QQ", raw, entry_offset + 8)
            else:
                slice_offset, slice_size = struct.unpack_from(f"{endian}II", raw, entry_offset + 8)
            if slice_offset >= table_end and slice_size >= 8 and slice_offset + slice_size <= len(raw):
                slice_arches = inspect_native_binary_arch(raw[slice_offset : slice_offset + slice_size])
                if arch not in slice_arches:
                    raise ValueError(f"Universal/Fat Mach-O slice {index} header mismatch: table={arch}, slice={sorted(slice_arches)}")
            arches.add(arch)
        if not arches:
            raise ValueError("Universal/Fat Mach-O contains no supported 64-bit macOS architectures")
        return frozenset(arches)

    # PE/COFF (Windows DLL/EXE)
    if raw[:2] == b"MZ":
        if len(raw) < 64:
            raise ValueError("Truncated PE/DOS header")
        e_lfanew = struct.unpack_from("<I", raw, 0x3C)[0]
        if e_lfanew + 6 > len(raw):
            raise ValueError(f"Truncated PE header at e_lfanew=0x{e_lfanew:X}")
        if raw[e_lfanew : e_lfanew + 4] != b"PE\x00\x00":
            raise ValueError("Invalid PE signature")
        machine = struct.unpack_from("<H", raw, e_lfanew + 4)[0]
        arch = _PE_MACHINE_TO_ARCH.get(machine)
        if arch is None:
            raise ValueError(f"Unsupported PE machine type: 0x{machine:04X}")
        return frozenset((arch,))

    # ELF (Linux shared object)
    if magic4 == b"\x7fELF":
        if len(raw) < 20:
            raise ValueError("Truncated ELF header")
        ei_class = raw[4]
        if ei_class != 2:
            raise ValueError(f"Unsupported ELF class: {ei_class} (expected 64-bit ELFCLASS64=2)")
        ei_data = raw[5]
        if ei_data == 1:
            endian = "<"
        elif ei_data == 2:
            endian = ">"
        else:
            raise ValueError(f"Unsupported ELF data encoding: {ei_data}")
        e_machine = struct.unpack_from(f"{endian}H", raw, 18)[0]
        arch = _ELF_MACHINE_TO_ARCH.get(e_machine)
        if arch is None:
            raise ValueError(f"Unsupported ELF e_machine: 0x{e_machine:04X}")
        return frozenset((arch,))

    raise ValueError(f"Unrecognized native binary header magic: {magic4.hex()}")


def _verify_native_binary_bytes(raw_bytes, target, source_label):
    if not raw_bytes:
        raise ValueError(f"Empty Rust core library for {target}: {source_label}")
    arches = inspect_native_binary_arch(raw_bytes)
    if target not in arches:
        raise ValueError(f"Rust core architecture mismatch for {source_label}: expected {target}, got {sorted(arches)}")
    return {
        "target": target,
        "source": str(source_label),
        "size": len(raw_bytes),
        "architectures": sorted(arches),
    }


def verify_rust_core_staging(staging_dir, targets):
    staging_path = Path(staging_dir)
    if not staging_path.is_dir():
        raise ValueError(f"Rust core staging directory does not exist: {staging_path}")
    target_list = [targets] if isinstance(targets, str) else list(targets)
    if not target_list:
        raise ValueError("At least one Rust core target must be specified")
    results = {}
    for raw_target in target_list:
        target = normalize_rust_core_target(raw_target)
        lib_name = RUST_CORE_LIB_NAMES[target]
        lib_path = staging_path / target / lib_name
        if not lib_path.is_file():
            raise ValueError(f"Missing staged Rust core library for {target}: {lib_path}")
        results[target] = _verify_native_binary_bytes(lib_path.read_bytes(), target, lib_path)
    return results


def _find_zip_entry(zf, expected_entry):
    for name in zf.namelist():
        normalized = name.replace("\\", "/")
        while normalized.startswith("./"):
            normalized = normalized[2:]
        normalized = normalized.lstrip("/")
        if normalized == expected_entry:
            return name
    return None


def _extract_deb_data_tar_bytes(deb_path: Path) -> bytes:
    raw = deb_path.read_bytes()
    if not raw.startswith(b"!<arch>\n"):
        raise ValueError(f"Invalid Debian .deb archive (missing ar magic): {deb_path}")
    offset = 8
    while offset + 60 <= len(raw):
        header = raw[offset : offset + 60]
        if header[58:60] != b"`\n":
            raise ValueError(f"Malformed ar member header in {deb_path} at offset {offset}")
        member_name = header[0:16].decode("ascii", errors="replace").strip().rstrip("/")
        size_text = header[48:58].decode("ascii", errors="replace").strip()
        try:
            member_size = int(size_text)
        except ValueError as exc:
            raise ValueError(f"Malformed ar member size {size_text!r} in {deb_path}") from exc
        data_start = offset + 60
        data_end = data_start + member_size
        if data_end > len(raw):
            raise ValueError(f"Truncated ar member {member_name!r} in {deb_path}")
        if member_name.startswith("data.tar"):
            return raw[data_start:data_end]
        offset = data_end + (member_size % 2)
    raise ValueError(f"Debian .deb archive is missing data.tar.* member: {deb_path}")


def _extract_relevant_tar_members(tf: tarfile.TarFile, dest: Path, lib_name: str) -> None:
    for member in tf.getmembers():
        if not member.isfile():
            continue
        norm_name = member.name.replace("\\", "/").lstrip("/")
        while norm_name.startswith("./"):
            norm_name = norm_name[2:]
        if not norm_name or ".." in Path(norm_name).parts:
            continue
        base = Path(norm_name).name
        if not (base.endswith(".jar") or base == lib_name):
            continue
        target_path = dest / norm_name
        target_path.parent.mkdir(parents=True, exist_ok=True)
        src = tf.extractfile(member)
        if src is not None:
            with src:
                target_path.write_bytes(src.read())


def _is_tar_archive_path(path: Path) -> bool:
    name = path.name.lower()
    return name.endswith((".tar.gz", ".tgz", ".tar.xz", ".txz", ".tar.bz2", ".tar"))


def verify_rust_core_package(path, target):
    norm_target = normalize_rust_core_target(target)
    lib_name = RUST_CORE_LIB_NAMES[norm_target]
    expected_entry = f"{norm_target}/{lib_name}"
    package_path = Path(path)
    if not package_path.exists():
        raise ValueError(f"Rust core package path does not exist: {package_path}")

    if package_path.is_file():
        suffix_lower = package_path.suffix.lower()
        if suffix_lower == ".deb":
            with tempfile.TemporaryDirectory(prefix="nemessix-rust-core-deb-") as tmp:
                extracted = Path(tmp)
                dpkg_deb = shutil.which("dpkg-deb")
                if dpkg_deb:
                    try:
                        subprocess.run(
                            [dpkg_deb, "-x", str(package_path), str(extracted)],
                            check=True,
                            capture_output=True,
                            text=True,
                        )
                    except subprocess.CalledProcessError as exc:
                        detail = (exc.stderr or exc.stdout or str(exc)).strip()
                        raise ValueError(f"Failed to extract .deb {package_path}: {detail}") from exc
                else:
                    data_tar = _extract_deb_data_tar_bytes(package_path)
                    try:
                        with tarfile.open(fileobj=io.BytesIO(data_tar), mode="r:*") as tf:
                            _extract_relevant_tar_members(tf, extracted, lib_name)
                    except tarfile.TarError as exc:
                        raise ValueError(f"Invalid .deb data.tar in {package_path}: {exc}") from exc
                result = verify_rust_core_package(extracted, norm_target)
                result["source"] = f"{package_path}!/{Path(result['source']).name}"
                return result

        if _is_tar_archive_path(package_path):
            with tempfile.TemporaryDirectory(prefix="nemessix-rust-core-tar-") as tmp:
                extracted = Path(tmp)
                try:
                    with tarfile.open(package_path, mode="r:*") as tf:
                        _extract_relevant_tar_members(tf, extracted, lib_name)
                except (tarfile.TarError, OSError) as exc:
                    raise ValueError(f"Invalid tar archive {package_path}: {exc}") from exc
                result = verify_rust_core_package(extracted, norm_target)
                result["source"] = f"{package_path}!/{Path(result['source']).name}"
                return result

        if suffix_lower in (".jar", ".zip") or zipfile.is_zipfile(package_path):
            try:
                with zipfile.ZipFile(package_path, "r") as zf:
                    matched_entry = _find_zip_entry(zf, expected_entry)
                    if matched_entry is None:
                        raise ValueError(f"Archive {package_path} is missing Rust core entry {expected_entry}")
                    raw_bytes = zf.read(matched_entry)
            except zipfile.BadZipFile as exc:
                raise ValueError(f"Invalid archive {package_path}: {exc}") from exc
            return _verify_native_binary_bytes(raw_bytes, norm_target, f"{package_path}!/{matched_entry}")

        if package_path.name != lib_name:
            raise ValueError(f"Unexpected Rust core library filename {package_path.name!r} for {norm_target} (expected {lib_name!r})")
        return _verify_native_binary_bytes(package_path.read_bytes(), norm_target, package_path)

    # Directory inspection: verify ALL matching locations without short-circuiting so a
    # valid JAR entry or JNA-layout file can never mask a wrong-arch or corrupt sibling
    # unpacked library (or vice versa).
    verified = []

    # 1. Exact JNA-layout `<target>/<lib_name>` files on disk (including nested app layouts).
    direct_matches = sorted(
        candidate
        for candidate in package_path.rglob(lib_name)
        if candidate.is_file() and candidate.parent.name == norm_target
    )
    for candidate in direct_matches:
        verified.append(_verify_native_binary_bytes(candidate.read_bytes(), norm_target, candidate))

    # 2. JAR files inside the directory (e.g., .app/Contents/app/*.jar, app/*.jar, lib/app/*.jar).
    for jar_path in sorted(package_path.rglob("*.jar")):
        if not jar_path.is_file():
            continue
        try:
            with zipfile.ZipFile(jar_path, "r") as zf:
                matched_entry = _find_zip_entry(zf, expected_entry)
                if matched_entry is not None:
                    verified.append(
                        _verify_native_binary_bytes(
                            zf.read(matched_entry),
                            norm_target,
                            f"{jar_path}!/{matched_entry}",
                        )
                    )
        except zipfile.BadZipFile:
            continue

    # 3. Extracted flat native libraries whose parent directory is not another JNA arch directory.
    extracted_matches = sorted(
        candidate
        for candidate in package_path.rglob(lib_name)
        if candidate.is_file() and candidate.parent.name not in RUST_CORE_LIB_NAMES
    )
    for candidate in extracted_matches:
        verified.append(_verify_native_binary_bytes(candidate.read_bytes(), norm_target, candidate))

    if verified:
        return verified[0]

    raise ValueError(f"No Rust core library for {norm_target} ({expected_entry}) found in {package_path}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    identity = commands.add_parser("identity")
    identity.add_argument("--config", type=Path, required=True)
    ready = commands.add_parser("ready")
    ready.add_argument("--cli", type=Path, required=True)
    ready.add_argument("--data", type=Path, required=True)
    ready.add_argument("--pid", type=int, required=True)
    ready.add_argument("--timeout", type=float, default=60)
    rust_core = commands.add_parser("rust-core")
    source_group = rust_core.add_mutually_exclusive_group(required=True)
    source_group.add_argument("--staging", type=Path)
    source_group.add_argument("--package", type=Path)
    target_group = rust_core.add_mutually_exclusive_group(required=True)
    target_group.add_argument("--target", type=str)
    target_group.add_argument("--all-release-targets", action="store_true")
    args = parser.parse_args()
    if args.command == "identity":
        print("Verified runtime identity:", verify_identity(args.config))
    elif args.command == "ready":
        if args.pid <= 0 or args.timeout <= 0:
            parser.error("PID and timeout must be positive")
        wait_ready(args.cli, args.data, args.pid, args.timeout)
        print("Verified installed application readiness for PID", args.pid)
    else:
        targets = RELEASE_RUST_CORE_TARGETS if args.all_release_targets else (normalize_rust_core_target(args.target),)
        if args.staging is not None:
            results = verify_rust_core_staging(args.staging, targets)
            print("Verified Rust core staging:", ", ".join(sorted(results)))
        else:
            verified = [verify_rust_core_package(args.package, target) for target in targets]
            print("Verified Rust core package:", ", ".join(item["target"] for item in verified))

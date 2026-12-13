#!/usr/bin/env python3
"""Pinned native preview tooling; no signing, updating or publication side effects."""
import argparse
import hashlib
import json
import os
import platform
import plistlib
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tarfile
import time
import urllib.request
import zipfile

import yaml

ROOT = Path(__file__).resolve().parents[1]
TARGETS = {"windows-x64": ("windows-x64", "bin", ".exe"), "linux-x64": ("linux-x64", "lib", ""), "linux-arm64": ("linux-aarch64", "lib", ""), "macos-arm64": ("osx-aarch64", "lib", "")}


def digest(path, algorithm="sha256"):
    with Path(path).open("rb") as stream:
        return hashlib.file_digest(stream, algorithm).hexdigest()


def default_tag():
    return "v" + release_version()


def version_properties():
    return dict(line.split("=", 1) for line in (ROOT / "app/src/desktopMain/resources/nemessixpaste-version.properties").read_text().splitlines() if "=" in line and not line.startswith("#"))


def release_version():
    props = version_properties()
    return props["version"] + ("-" + props["prerelease"] if props.get("prerelease") else "")


def validate_tag(tag):
    version = re.search(r"^version=(.+)$", (ROOT / "app/src/desktopMain/resources/nemessixpaste-version.properties").read_text(encoding="utf-8"), re.M)[1]
    if not re.fullmatch(rf"v{re.escape(version)}(?:-preview\.[1-9][0-9]*)?", tag):
        raise ValueError(f"Expected v{version} or v{version}-preview.N, got {tag!r}")
    return version


def validate_host_architecture(target):
    expected_arch = target.rsplit("-", 1)[1]
    machine = platform.machine().lower()
    actual_arch = {"arm64": "arm64", "aarch64": "arm64", "amd64": "x64", "x86_64": "x64", "x64": "x64"}.get(machine)
    if actual_arch is None:
        raise ValueError(f"Unsupported host architecture {machine!r}")
    if expected_arch != actual_arch:
        raise ValueError(f"Host architecture {actual_arch} does not match {target}")


def prepare(target, tag):
    version = validate_tag(tag)
    validate_host_architecture(target)
    entry = yaml.safe_load((ROOT / "app/jbr.yaml").read_text(encoding="utf-8"))["jbr"][TARGETS[target][0]]
    cache = ROOT / "app/jbr"
    cache.mkdir(parents=True, exist_ok=True)
    archive = cache / entry["url"].rsplit("/", 1)[1]
    if not archive.is_file() or digest(archive, "sha512") != entry["sha512"]:
        temporary = archive.with_suffix(".download")
        urllib.request.urlretrieve(entry["url"], temporary)
        if digest(temporary, "sha512") != entry["sha512"]:
            temporary.unlink()
            raise ValueError("JBR SHA-512 mismatch")
        temporary.replace(archive)
    destination = cache / "preview-runtime"
    if destination.exists():
        shutil.rmtree(destination)
    with tarfile.open(archive) as tar:
        tar.extractall(destination, filter="data")
    java = list(destination.glob("*/Contents/Home/bin/java" if target.startswith("macos-") else "*/bin/java" + TARGETS[target][2]))
    if len(java) != 1:
        raise ValueError(f"Expected one JBR SDK, found {java}")
    java_home = java[0].parent.parent.resolve()
    properties = ROOT / "app/src/desktopMain/resources/nemessixpaste-version.properties"
    revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    props = version_properties()
    current_build = int(props.get("macosBuild", "1"))
    if "-" in tag:
        prerelease = tag.split("-", 1)[1]
        preview_num = int(prerelease.rsplit(".", 1)[1])
        macos_build = str(max(current_build, preview_num))
    else:
        prerelease = ""
        macos_build = str(current_build)
    props.update(
        version=version,
        revision=revision,
        prerelease=prerelease,
        macosBuild=macos_build,
    )
    properties.write_text("".join(f"{key}={value}\n" for key, value in props.items()))
    if "GITHUB_ENV" in os.environ:
        with open(os.environ["GITHUB_ENV"], "a") as stream:
            stream.write(f"JAVA_HOME={java_home}\nPREVIEW_TAG={tag}\n")
        with open(os.environ["GITHUB_PATH"], "a") as stream:
            stream.write(f"{java_home / 'bin'}\n")
    print(f"Verified JBR: {java_home}; source: {revision}")


def layout(image, target):
    image = Path(image).resolve()
    if target.startswith("macos-"):
        resources = image / "Contents/app/resources"
        runtime = image / "Contents/runtime/Contents/Home"
        return {
            "launcher": image / "Contents/MacOS/NemessixPaste",
            "cli": resources / "bin/nemessixpaste-cli",
            "jvm": runtime / "lib/server/libjvm.dylib",
            "crypto": runtime / "lib/libcrypto.3.dylib",
            "license": runtime / "legal/openssl/LICENSE.txt",
            "launcherConfig": image / "Contents/app/NemessixPaste.cfg",
        }
    windows = target.startswith("windows-")
    resources = image / ("app/resources" if windows else "lib/app/resources")
    runtime = image / ("runtime" if windows else "lib/runtime")
    entry = yaml.safe_load((ROOT / "app/openssl.yaml").read_text(encoding="utf-8"))["openssl"]["targets"][target]
    return {
        "launcher": image / ("NemessixPaste.exe" if windows else "bin/NemessixPaste"),
        "cli": resources / "bin" / ("nemessixpaste-cli.exe" if windows else "nemessixpaste-cli"),
        "jvm": runtime / ("bin/server/jvm.dll" if windows else "lib/server/libjvm.so"),
        "restartHelper": resources / "bin" / ("start.bat" if windows else "start.sh"),
        "crypto": runtime / TARGETS[target][1] / entry["libName"],
        "license": runtime / "legal/openssl/LICENSE.txt",
        "launcherConfig": image / ("app/NemessixPaste.cfg" if windows else "lib/app/NemessixPaste.cfg"),
    }


def verify_windows_accessibility(image):
    """JAB is loaded dynamically and is not discovered by jdeps.

    This checks packaging only. The user's assistive-technology preference and
    a live Java Access Bridge/screen-reader observation are separate checks.
    """
    runtime = Path(image) / "runtime"
    release = runtime / "release"
    match = re.search(r'^MODULES="([^"]*)"$', release.read_text(encoding="utf-8"), re.M) if release.is_file() else None
    if not match or "jdk.accessibility" not in match[1].split():
        raise ValueError("Packaged Windows runtime is missing jdk.accessibility")
    for name in ("javaaccessbridge.dll", "windowsaccessbridge-64.dll"):
        path = runtime / "bin" / name
        if not path.is_file() or not path.stat().st_size:
            raise ValueError(f"Packaged Windows runtime is missing Java Access Bridge: {name}")


def verify(image, target):
    paths = layout(image, target)
    for name, path in paths.items():
        if not path.is_file() or not path.stat().st_size:
            raise ValueError(f"Missing packaged {name}: {path}")
    pin = yaml.safe_load((ROOT / "app/openssl.yaml").read_text(encoding="utf-8"))["openssl"]["targets"][target]
    if digest(paths["crypto"]) != pin["sha256"]:
        raise ValueError("Packaged OpenSSL differs from pinned SHA-256")
    if paths["license"].read_bytes() != (ROOT / "app/third-party/licenses/openssl/LICENSE.txt").read_bytes():
        raise ValueError("Packaged OpenSSL license differs")
    subprocess.run([sys.executable, str(ROOT / "scripts/packaged-runtime-guard.py"), "identity", "--config", str(paths["launcherConfig"])], check=True, capture_output=True)
    subprocess.run([sys.executable, str(ROOT / "scripts/packaged-runtime-guard.py"), "rust-core", "--package", str(image), "--target", target], check=True, capture_output=True)
    if target.startswith("windows-"):
        verify_windows_accessibility(image)
    if not target.startswith("windows-"):
        executable_keys = ("launcher", "cli", "restartHelper") if target.startswith("linux-") else ("launcher", "cli")
        for name in executable_keys:
            if not os.access(paths[name], os.X_OK):
                raise ValueError(f"Packaged {name} is not executable")
    if target.startswith("macos-"):
        plist = plistlib.loads((Path(image) / "Contents/Info.plist").read_bytes())
        if plist.get("CFBundleIdentifier") != "com.destroyedteam.nemessixpaste" or plist.get("CFBundleShortVersionString") != release_version().split("-", 1)[0]:
            raise ValueError("macOS bundle identity/version does not match release metadata")
        if plist.get("CFBundleVersion") != version_properties().get("macosBuild", "1"):
            raise ValueError("macOS build counter does not match release metadata")
        subprocess.run(["codesign", "--verify", "--deep", "--strict", str(image)], check=True, capture_output=True)
        signature = subprocess.run(["codesign", "-d", "--verbose=2", str(image)], check=True, capture_output=True, text=True)
        if "Signature=adhoc" not in signature.stderr:
            raise ValueError("Expected certificate-free ad-hoc macOS preview signature")
    return paths


def smoke_environment(target, home, data):
    env = dict(os.environ)
    env["JAVA_TOOL_OPTIONS"] = f'-Duser.home="{home}"'
    env["NEMESSIXPASTE_USER_DATA_DIR"] = str(data)
    # macOS Security resolves its default Keychain through the OS HOME. A fake
    # HOME has no default Keychain and SecItemAdd can wait for an invisible UI.
    # Keep only the runner's OS HOME; Java and CLI data roots stay isolated.
    if not target.startswith("macos-"):
        env["HOME"] = str(home)
    env["NO_COLOR"] = "1"
    return env


def require_disposable_macos_runner():
    if os.environ.get("GITHUB_ACTIONS") != "true" or os.environ.get("RUNNER_ENVIRONMENT") != "github-hosted":
        raise RuntimeError("macOS smoke requires a disposable GitHub-hosted runner; it must not create test credentials in a personal Keychain")
    # Read-only preflight. Do not create/unlock a Keychain or alter its search
    # list, ACL, default or certificates to make this gate pass.
    subprocess.run(["/usr/bin/security", "default-keychain", "-d", "user"], check=True, capture_output=True, timeout=10)


def smoke(image, target, output, gui=False):
    """Run only with a fresh test home. GUI smoke != interactive UX acceptance."""
    if target.startswith("macos-"):
        require_disposable_macos_runner()
    paths = verify(image, target)
    output = Path(output).resolve()
    output.mkdir(parents=True, exist_ok=True)
    home = output / ("gui-home" if gui else "headless-home")
    home.mkdir(exist_ok=False)
    data = home / ("Library/Application Support/NemessixPaste" if target.startswith("macos-") else ".nemessixpaste" if target.startswith("windows-") else ".local/share/.nemessixpaste")
    # Both app path providers use user.home. CLI gets an explicit matching root;
    # it must never auto-start or accidentally hit another installed instance.
    env = smoke_environment(target, home, data)
    expected_version = release_version()
    cli_result = subprocess.run([str(paths["cli"]), "--json", "version"], env=env, capture_output=True, check=True, timeout=15)
    cli_version = json.loads(cli_result.stdout)["cliVersion"]
    if cli_version != expected_version:
        raise ValueError(f"Packaged CLI version {cli_version!r} != {expected_version!r}")
    mode = "gui" if gui else "headless"
    report = {"target": target, "mode": mode, "interactiveAcceptance": False, "passed": False, "appEnvironment": "PRODUCTION", "cliVersion": cli_version, "expectedVersion": expected_version}
    log_path = output / f"{mode}-process.log"
    command = [str(paths["launcher"])] + ([] if gui else ["--headless"])
    with log_path.open("wb") as log:
        process = subprocess.Popen(command, cwd=image, env=env, stdout=log, stderr=subprocess.STDOUT)
        try:
            started = time.monotonic()
            while time.monotonic() - started < 120:
                if process.poll() is not None:
                    raise RuntimeError(f"Packaged app exited: {process.returncode}")
                result = subprocess.run([str(paths["cli"]), "--json", "--no-start", "status"], env=env, capture_output=True, timeout=15)
                if result.returncode == 0:
                    status = json.loads(result.stdout)
                    if status.get("running") is True:
                        report["readySeconds"] = round(time.monotonic() - started, 3)
                        report["appVersion"] = status["appVersion"]
                        if report["appVersion"] != expected_version:
                            raise ValueError(f"Packaged app version {report['appVersion']!r} != {expected_version!r}")
                        break
                time.sleep(1)
            else:
                report["lastStatusExitCode"] = result.returncode
                report["lastStatusStderr"] = result.stderr.decode("utf-8", errors="replace")[-2000:]
                raise RuntimeError("Packaged app did not become ready within 120 seconds")
            fixture = '  preview whitespace\n\talpha = 1  \n\n中文 🧪\nhttps://example.invalid/preview\n'
            fixtures = {
                "lf": fixture.encode("utf-8"),
                "crlf": fixture.replace("\n", "\r\n").encode("utf-8"),
                "mixed": b"  first\r\n\tsecond  \n\rthird\x1aend\n",
            }
            report["rawTextCases"] = []
            for label, payload in fixtures.items():
                copied = subprocess.run([str(paths["cli"]), "--json", "--no-start", "copy"], input=payload, env=env, capture_output=True, timeout=25)
                if copied.returncode != 0:
                    raise RuntimeError(
                        f"CLI copy failed ({label}, exit={copied.returncode}): "
                        f"stderr={copied.stderr.decode('utf-8', errors='replace')[-2000:]!r} "
                        f"stdout={copied.stdout.decode('utf-8', errors='replace')[-500:]!r}"
                    )
                paste_id = json.loads(copied.stdout)["id"]
                pasted = subprocess.run([str(paths["cli"]), "--no-start", "paste", str(paste_id), "--raw", "--no-newline"], env=env, capture_output=True, timeout=25)
                if pasted.returncode != 0:
                    raise RuntimeError(
                        f"CLI paste failed ({label}, id={paste_id}, exit={pasted.returncode}): "
                        f"stderr={pasted.stderr.decode('utf-8', errors='replace')[-2000:]!r}"
                    )
                if pasted.stdout != payload:
                    raise ValueError(f"Raw CLI byte round-trip failed ({label}): {pasted.stdout!r}")
                report["rawTextCases"].append(label)
            report["rawTextRoundTrip"] = True
            time.sleep(15 if gui else 2)
            if process.poll() is not None:
                raise RuntimeError("Packaged app exited after startup")
            app_logs = list(data.glob("logs/*.log"))
            for path in app_logs:
                content = path.read_text(encoding="utf-8", errors="replace")
                if re.search(r"UnsatisfiedLinkError|NoClassDefFoundError|Could not initialize class|OpenSSL libcrypto unavailable|Failed to create.*OpenSSL", content):
                    raise RuntimeError(f"Native/runtime dependency failure in {path.name}")
            report["passed"] = True
        finally:
            # Own only this launched process, never process-name-wide cleanup.
            if process.poll() is None:
                process.terminate()
                try:
                    process.wait(timeout=15)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait(timeout=10)
            (output / f"{mode}-smoke.json").write_text(json.dumps(report, indent=2) + "\n")
    print(json.dumps(report))


def package(image, target, tag, output, installer=None):
    validate_tag(tag)
    paths = verify(image, target)
    output = Path(output)
    output.mkdir(parents=True, exist_ok=True)
    image = Path(image).resolve()
    stem = f"NemessixPaste-{tag}-{target}"
    source = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    manifest = {"product": "NemessixPaste", "tag": tag, "sourceCommit": source, "target": target, "signing": "ad-hoc" if target.startswith("macos-") else "unsigned", "files": {key: {"path": str(path.relative_to(image)), "sha256": digest(path)} for key, path in paths.items()}}
    manifest["version"] = tag.removeprefix("v")
    manifest["packageVersion"] = validate_tag(tag)
    manifest["appEnvironment"] = "PRODUCTION"
    if target.startswith("macos-"):
        manifest["macosBuild"] = version_properties().get("macosBuild", "1")
    if target.startswith("macos-"):
        bundle_container = output / "macos-image" / "NemessixPaste"
        bundle_container.mkdir(parents=True, exist_ok=False)
        shutil.copytree(image, bundle_container / image.name, symlinks=True)
        archive_root = bundle_container
    else:
        archive_root = image
    (archive_root / "BUILD-INFO.json").write_text(json.dumps(manifest, indent=2) + "\n")
    # Portable archives include the full app runtime, not just a launcher.
    archive = Path(shutil.make_archive(str(output / stem), "zip" if target.startswith("windows-") else "gztar", archive_root.parent, archive_root.name))
    archive_sha = digest(archive)
    (output / f"{stem}.sha256").write_text(f"{archive_sha}  {archive.name}\n")
    checksum_lines = [f"{archive_sha}  {archive.name}"]
    if installer is not None:
        installer_src = Path(installer).resolve()
        if not installer_src.is_file() or not installer_src.stat().st_size:
            raise ValueError(f"Missing or empty installer package: {installer_src}")
        if installer_src.suffix.lower() == ".deb":
            subprocess.run(
                [sys.executable, str(ROOT / "scripts/packaged-runtime-guard.py"), "rust-core", "--package", str(installer_src), "--target", target],
                check=True,
                capture_output=True,
            )
        installer_dst = output / f"{stem}{installer_src.suffix}"
        shutil.copy2(installer_src, installer_dst)
        installer_sha = digest(installer_dst)
        (output / f"{installer_dst.name}.sha256").write_text(f"{installer_sha}  {installer_dst.name}\n")
        manifest["installer"] = {"filename": installer_dst.name, "size": installer_dst.stat().st_size, "sha256": installer_sha}
        checksum_lines.append(f"{installer_sha}  {installer_dst.name}")
    (output / f"SHA256SUMS-{tag}-{target}.txt").write_text("\n".join(checksum_lines) + "\n")
    (output / f"{stem}.json").write_text(json.dumps(manifest, indent=2) + "\n")
    # Verify extraction too: tar must preserve CLI execution permissions.
    extracted = output / "verify-extracted"
    if archive.suffix == ".zip":
        with zipfile.ZipFile(archive) as z:
            z.extractall(extracted)
    else:
        with tarfile.open(archive) as t:
            t.extractall(extracted, filter="data")
    verify(extracted / archive_root.name / image.name if target.startswith("macos-") else extracted / image.name, target)
    shutil.rmtree(extracted)
    if target.startswith("macos-"):
        shutil.rmtree(archive_root)
    print(f"Packaged and verified: {archive}")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("prepare", "verify", "smoke", "package"))
    parser.add_argument("--target", required=True, choices=TARGETS)
    parser.add_argument("--tag", default=default_tag())
    parser.add_argument("--image", type=Path, default=None)
    parser.add_argument("--installer", type=Path, default=None)
    parser.add_argument("--output", type=Path, default=ROOT / "build/preview")
    parser.add_argument("--gui", action="store_true")
    args = parser.parse_args()
    if args.image is None:
        args.image = ROOT / ("app/build/compose/binaries/main/app/NemessixPaste.app" if args.target.startswith("macos-") else "app/build/compose/binaries/main/app/NemessixPaste")
    if args.command == "prepare":
        prepare(args.target, args.tag)
    elif args.command == "verify":
        verify(args.image, args.target)
    elif args.command == "smoke":
        smoke(args.image, args.target, args.output, args.gui)
    else:
        package(args.image, args.target, args.tag, args.output, args.installer)

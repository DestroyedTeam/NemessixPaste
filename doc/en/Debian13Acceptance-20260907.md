# Debian 13 ARM64 local acceptance — 2026-09-07

## Identity and scope

- Product: NemessixPaste `0.0.1-preview.2`, production application environment.
- Installed application source: `e573e493a80f4a80a1e434dd42ab5d4ce445d240`.
- Guest: Debian GNU/Linux 13.6 ARM64, kernel `6.12.107+deb13-arm64`,
  GNOME 48, Parallels Tools `20.4.2-55999` on Apple Silicon.
- VM: 6 virtual CPUs, 8 GiB RAM, 64 GiB disk, shared/NAT networking.
- Installation: `/opt/NemessixPaste`; the launcher, JVM, CLI and OpenSSL were
  verified as ARM64 binaries. The desktop entry was validated separately.
- Parallels shared clipboard, shared folders/profile and application sharing
  were disabled. The user confirmed the VM was on the built-in display.

The user had already accepted the Mac and Windows installations. This pass
does not repeat all their UI tests and does not modify either installed app.
It covers one Debian ARM64 guest, not all Linux distributions or architectures.

## Build and archive

The JVM application was built **natively on Debian ARM64**, using the pinned
JBR SDK `21.0.9-linux-aarch64-b1163.94`. Its Linux ARM64 CLI was cross-compiled
on macOS from the same application source, then executed successfully on Debian.
The cross-compiled CLI was already present when the native JVM build excluded
`:cli:assembleDistLinuxArm64`; the CLI was not omitted from the package.

After `./gradlew ktlintFormat`:

```sh
./gradlew :app:createDistributable -PappEnv=PRODUCTION \
  -PcliVersion=0.0.1-preview.2 -x :cli:assembleDistLinuxArm64 --console=plain
```

Artifact: `NemessixPaste-v0.0.1-preview.2-linux-arm64.tar.gz`

- Size: `233140974` bytes.
- SHA-256: `bf974cc6179fb2f666b4b0edd7a5901518f9ff4c9c012c1393d80ddd761bc0c5`.
- Unsigned portable image; pinned OpenSSL, its license, the native CLI and JVM
  are included. Manifest identity, extraction and executable permissions passed.
- The manual packaging support added in this change is separate from the
  installed application baseline above. No application runtime code changed.
- The existing GitHub workflow still targets Windows x64 and Linux x64;
  this native ARM64 build was performed locally, not on an ARM64 Actions runner.

## Interactive result: X11 accepted, Wayland not accepted

Pairing was completed by the user through the application UI. The pairing-v3
session completed, an authenticated WebSocket connected, and the device reached
the In Sync state. Subsequent payload checks used the real application transport.

On the initial GNOME **Wayland** session, the user reported that recall worked
only while NemessixPaste had focus. Application logs and the current native-hook
implementation confirm an X11 backend, not a Wayland GlobalShortcuts integration.
This is an open compatibility defect, not an application permission grant that
was silently repaired. See [issue #12](https://github.com/DestroyedTeam/NemessixPaste/issues/12).

With the user's explicit permission to end the session, the guest was switched
to **GNOME on Xorg**. GDM and the account session settings were backed up before
the change. `loginctl` then reported an active X11 session and application logs
confirmed the X11 backend. The same installed binary and the user's shortcut
were retained. The user confirmed that recall and paste outside the application
worked normally under X11.

This is user-assisted local acceptance. CUA observations establish the displayed
application/session, not an independently automated end-to-end keyboard test.
Wayland support remains open; switching the test environment is not its fix.

## Real Mac–Debian synchronization checks

Both peers had encrypted sync enabled. Only synthetic fixtures were used, and
the original Mac clipboard was backed up locally and restored after the checks.
No credentials, clipboard backup, real clipboard contents or raw private logs
are included in this report.

| Check | Direction | Result and exact boundary |
| --- | --- | --- |
| Text: LF, CRLF and mixed newlines/whitespace, including tabs and Unicode | Both, 6 cases | Raw stored content byte-identical to the fixtures on each peer |
| HTML through the actual system clipboard | Both, 2 cases | Raw markup byte-identical to the fixtures on each peer |
| PNG through the actual system clipboard | Both, 2 cases | Decoded pixels identical; captured payload bytes identical across peers |
| Binary file, approximately 32 KiB | Both, 2 cases | File bytes and SHA-256 identical to the fixtures on each peer |
| Link with `&`, `%20` and a fragment | Debian to Mac, 1 case | Exact URL preserved in both histories |

The 13 cases above passed. PNG capture re-encodes the container: this is **not**
a claim that the original PNG file bytes or metadata are preserved. HTML and
media payload checks also do not prove rendering/paste compatibility with every
destination application. The timers in local harness output are not performance
benchmarks.

### Separate Mac URL capture defect found

A Mac-origin URL containing a query ampersand was captured with `&amp;` instead
of `&`. Both peers then stored the same altered URL, locating the change before
transport. A minimal Java probe using the exact bundled Mac JBR independently
reproduced it: the plain-string clipboard flavor retained `&`, while the URL
flavor returned `&amp;` for the same native clipboard item.

This remains unfixed in the installed baseline. It is tracked in
[issue #13](https://github.com/DestroyedTeam/NemessixPaste/issues/13). Do not label
all Mac-origin Link capture lossless based on the passing Debian-origin case.
Do not blindly HTML-unescape URLs: literal entity-like sequences can be valid
URL content. This validation pass does not change the accepted Mac/Win apps.

## Regression tests

After `./gradlew ktlintFormat`, the native Debian run was:

```sh
./gradlew :app:desktopTest :core:desktopTest :shared:desktopTest \
  -PintegrationTests -x :cli:assembleDistLinuxArm64 --console=plain
```

| Suite | Reported tests | Failures/errors | Skipped |
| --- | ---: | ---: | ---: |
| app desktop | 2080 | 0 | 39 |
| core desktop | 187 | 0 | 0 |
| shared desktop | 35 | 0 | 0 |
| **Total** | **2302** | **0** | **39** |

- Python packaging suite: **26 passed** on both macOS ARM64 and Debian ARM64.
- Focused Mac `CliReopenClientTest` integration regression: **2 passed**.
- Headless native CLI smoke: production identity and version matched; LF,
  CRLF and mixed-whitespace round-trips passed. This is not interactive evidence.
- Formatting completed successfully; no production permission check was relaxed.

The first Debian JVM run exposed a **test-fixture** error: `umask 0002` created a
group-writable PID file, which the production reopen owner guard correctly
rejected. The fixture now explicitly uses owner-only permissions, matching the
real application lock. An explicit group-writable rejection assertion was added.
The real-socket/wall-clock suite is tagged as integration, per repository policy.
The final Debian command includes that tier; the test was not merely skipped to
obtain a green result. Temporary diagnostic production logging was removed before
the final run; no such logging is in this change or the installed package.

## Evidence and delivery boundaries

Local-only evidence is under `build/verification/debian-acceptance/`:

- `acceptance.json`, archive manifest and checksum.
- `debian-final-tests.log` and `debian-final-test-summary.json`.
- `headless-smoke.json`, `sync-fidelity.json`,
  `image-file-sync-fidelity.json` and `linux-link-sync.json`.

This tracked report intentionally contains only sanitized scope and results.
Credentials and clipboard backups stay outside the repository.

Not covered: native Linux x64 interactive behavior, other distributions,
Windows–Debian direct pairing/sync, a broad Wayland desktop matrix, exhaustive
rich-text formats/large files, long-idle soak, public-network pairing/relay, or
authoritative UIOS release/parity approval. X11 acceptance does not close these
items or either known defect above.

This update belongs to private draft PR #11. It does not merge `main`, create
or move a tag, replace existing release assets, or publish a stable release.

# Native previews & release packaging

The tested macOS installation is the behavioral baseline. A successful compilation
of shared Kotlin code is **not** proof of equivalent platform behavior.

## Build and publication boundaries

- `.github/workflows/build-preview.yml` builds on Windows Server 2022 x64 (`.zip` + `.msi`),
  macOS 15 arm64 (`.tar.gz`), and Ubuntu 24.04 x64 (`.tar.gz` + finalized Debian `.deb`),
  using the SHA-512-pinned JBR SDK from `app/jbr.yaml`.
- The native CLI and SHA-256-pinned OpenSSL are included in each complete app
  image. Archive extraction, executable permissions and licenses are checked.
- Every host runs the desktop/CLI tests (including the desktop integration tier),
  isolated headless startup and raw CLI text round-trip. Graphical startup smoke
  is additional evidence, not interactive UX or cross-device sync acceptance.
- On `pull_request`, build jobs use read-only repository permissions (`contents: read`)
  and upload Actions artifacts only. On `push` to `main` (and `workflow_dispatch`
  with `publish_release=true`), once all three platform builds, test gates, and
  smoke checks pass, the isolated `publish-release` job verifies cross-platform
  manifests/checksums via `scripts/preview-release.py`, creates an immutable
  versioned tag (`vX.Y.Z-preview.N`, auto-incrementing `N` if the configured
  preview tag already exists), and publishes a GitHub **Pre-release** containing
  Windows (`.msi`/`.zip`), macOS (`.tar.gz`), Linux Debian (`.deb`/`.tar.gz`),
  per-file `.sha256`, manifests, and a consolidated `SHA256SUMS-<tag>.txt`.
- Never move or overwrite an existing preview tag (`publish-release` fails closed
  if the tag already exists on `origin`), and no external update channel, store
  submission, or paid signing secret is used. `BUILD-INFO.json` records the source
  SHA and the packaged launcher, runtime, CLI and OpenSSL digests. See
  [Open-Source Signing & Supply-Chain Verification Policy](OpenSourceSigningPolicy.md)
  for the zero-cost SHA-256, ad-hoc macOS signing, and GitHub SLSA attestation
  verification standards.

## Portable packages

Windows: extract the entire ZIP to a normal user-writable directory, then open
`NemessixPaste/NemessixPaste.exe`. Do not run the executable inside the ZIP.
The bundled CLI is `NemessixPaste/app/resources/bin/nemessixpaste-cli.exe`.
Unsigned previews have no publisher trust signature; no paid certificate is
required to create or use the portable archive. Keep OS security protections on.

Linux: extract the tar.gz preserving permissions, then run
`NemessixPaste/bin/NemessixPaste`. The bundled CLI is
`NemessixPaste/lib/app/resources/bin/nemessixpaste-cli`. This is a portable image,
not a DEB installer: system PATH entries and desktop/menu integration are not
installed automatically.

Ubuntu 24.04 runtime dependencies include GTK 3, Ayatana AppIndicator,
libxkbcommon-x11, libXtst, libXi and OpenGL. Other distributions may use different
package names or desktop/tray implementations. They are not automatically
covered by the Ubuntu smoke test.

### Debian ARM64 local validation

The packaging tool also supports `linux-arm64` with the pinned Linux AArch64 JBR
and OpenSSL. This is a manual native-host target; it does not add an ARM64 runner
to the existing x64 Actions matrix. The CLI may be cross-compiled separately and
must still be included and verified on the target.

Debian 13.6 ARM64 was tested in an ARM64 Linux VM with GNOME (Wayland + XWayland
and X11). User-assisted recall and paste, cross-OS pairing, and scoped
bidirectional E2EE sync checks passed. See the
[Linux release acceptance report](ReleaseAcceptance-20261201-Linux.md) for the
exact installed artifacts, checksums, tests, and environment boundaries. Do not
generalize that result to all Linux sessions or architectures.

## Interactive acceptance matrix

1. Windows 11 guest VM: opening/settings, shortcut show/hide, arrow-first
   selection, double-click non-first Link paste, return focus, rich text/code
   whitespace, images/files, tray, restart, and idle wake.
2. When running on an Apple Silicon host with a Windows ARM64 guest, `x64`
   binaries run through Windows emulation. Record that separately from native
   `x64` execution and performance.
3. Ubuntu 24.04: initially X11. Wayland/compositor permissions, global shortcuts,
   and tray extensions require a separate actual-desktop acceptance pass.
4. Cross-OS LAN sync: disable host/guest shared clipboard integration before
   testing so it cannot produce a false positive. Use synthetic fixtures and
   verify both directions, byte preservation, and reconnect behavior.
5. Do not call public-network sync complete until a separately designed and
   deployed self-hosted pairing/relay service has passed its own acceptance.

# Changelog

All notable changes to **NemessixPaste** (maintained independently by DestroyedTeam) are documented in this file.

For archived pre-fork history from upstream CrossPaste (`2.2.0` and earlier), see [`doc/UPSTREAM_CHANGELOG.md`](doc/UPSTREAM_CHANGELOG.md) and [`UPSTREAM_NOTICES.md`](UPSTREAM_NOTICES.md).

## [0.3.4] - 2026-12-13

### Bug Fixes
- **syncv4**: reuse originSeq/eventId per pasteDataId on fanout/retry and dedup catch-up (#54)
- **windows**: do not swallow WM_KEYUP in WH_KEYBOARD_LL to prevent stuck VK_SPACE (V034-LIVE-01) (#53)
- **windows**: close v0.3.3 4-endpoint Windows audit findings (P0/P1/P2) (#51)
- **mac,ui,i18n**: fix bubble focus bounce, CLI hot-reload, 10-locale parity, and macOS UX (#48)
- **linux**: bundle ARM64 nemessix-core and harden GNOME Wayland window clamp & shortcuts (#49)
- **syncv4**: v0.3.4 SyncGroup v4 reliability (catch-up, relay, WS pull, revoke/rejoin, rename) (#50)

## [0.3.3] - 2026-12-13

### Bug Fixes
- **macos,bubble**: fix paste suppression bitmask, stuck modifier defense, and Bubble 0-selection paste (#46)

## [0.3.2] - 2026-12-10

### Bug Fixes
- **mac**: hide dock icon when main window closes (#43)

### Maintenance & Tooling
- retry transient macOS release runner failures (#42)

## [0.3.1] - 2026-12-09

### Features
- Nexus Droid clipboard interop v1 (#40)

### Maintenance & Tooling
- remove obsolete Chrome extension (#38)

## [0.3.0] - 2026-12-09

### Features
- **syncv4**: M1B SyncGroup v4 encrypted sync, 3-in-1 Sync & Devices UX, and minimal Add Device pairing (#37)
- **sync-core**: M1A pure-Rust SyncGroup v4 crypto/DAG/routing core and multi-arch Rust CI packaging (#35)

## [0.2.3] - 2026-12-08

### Bug Fixes
- **ui**: keep auto-bubble stationary at bottom-center without jitter (#33)

## [0.2.2] - 2026-12-04

### Improvements
- **core**: offload streaming RTF/HTML/hash/media preprocessing and fused inspector analysis to nemessix-core (#31)

## [0.2.1] - 2026-12-04

### Features
- **macos**: add macOS 27.3+ System & App Protection Override and Input Monitoring guided permission flow (#27)

### Bug Fixes
- **sync,inspector**: eliminate cross-OS clipboard echo loop and move long-text inspector to shared background cache (#30)

### Maintenance & Tooling
- **release**: add automated rolling Release PR workflow for stable releases (#28)

## [0.2.0] - 2026-12-03

### vNext Shared Rust Core, Granular Extraction, Big Bang UI & Composite Merge
- **Shared Rust Core (`crates/nemessix-core`)**: Added cross-platform native Rust library (`0.2.0`) bundled via JNA across macOS ARM64, Windows x64, and Linux x64/ARM64 for tokenization, entity recognition, RTF/RTFD/HTML asset extraction, WeChat/QQ rich-edit XML projection, and target-aware P1–P6 paste profile planning.
- **Big Bang Split Words & Granular Sub-Item Inspector**: Added 17 structured entity extractors, 4 rejoin modes, multi-item extraction across 14 clipboard morphologies, native Apple Vision (macOS) and Windows WinRT offline OCR, and strict Windows UNC/SMB URI security hardening (`file://`, `file:////`, backslash, and percent-encoded variants).
- **Composite Merge & Collector Mode**: Added multi-item merge into canonical composite clips with target-aware paste profiles, sequential step playback, and crisp cross-platform long PNG card rendering (`PingFang SC` / `Microsoft YaHei UI` / `Noto Sans CJK SC` with crisp `LINK`/`FILE`/`IMG` badges).
- **Anchor Option A Floating BubbleWindow & Multi-Monitor Polish**: Redesigned floating inspector shell with card-tracking horizontal glide, minimal-delta offscreen scroll tracking, per-monitor density resolution for mixed-DPI setups, 10-locale header zero-clipping (`576dp`), OS-native shortcut hints (`⌘ 1–9` / `Ctrl 1–9`), and updated dependencies (`compose-plugin 1.12.2`, `clikt 5.2.1`).

## [0.1.0] - 2026-12-03

### First Public Open-Source Release & Full Independence
- Graduated from `0.0.1-preview.*` to NemessixPaste's first public GNU AGPL-3.0 release (`v0.1.0`) with multi-platform GitHub Releases (`.msi`/`.zip`, macOS `.tar.gz`, Debian/Ubuntu `.deb`/`.tar.gz`), SHA-256 manifests, and SLSA build provenance attestations.
- Completed full standalone protocol, storage, build-dependency, and extension independence from upstream CrossPaste:
  - Independent mDNS/DNS-SD discovery (`_nemessixpasteService._tcp.local.`, `nemessixpaste@`), HTTP sync headers (`nemessixpaste-sync-info`, `nemessixpaste-host`, `nemessixpaste-exchange-timestamp`), and WebSocket / SPAKE2 v3 / PeerAuth cryptographic domains (`nemessixpaste-*` / `NemessixPaste-*`).
  - Independent SQLite database (`nemessixpaste.db`) with automatic one-time migration from `crosspaste.db` (+ `-wal`/`-shm`) strictly inside NemessixPaste's own data directory for existing `0.0.1-preview.1`–`preview.3` users.
  - Independent Chrome extension public key / ID (`khcifolmhblmhkcpmdpgpcmneloadanh`) and browser IndexedDB namespaces (`nemessixpaste`, `nemessixpaste-blobs`).
  - Self-hosted reproducible OpenSSL `3.6.3` `libcrypto` builds from official OpenSSL sources under `DestroyedTeam/openssl-builds` with SHA-256 pinning and SLSA attestations.
- Prepared public GNU AGPL-3.0 open-source release documentation, synced `UPSTREAM_NOTICES.md` across desktop and web legal resources, sanitized acceptance reports, and cleaned legacy GitHub workflows.

## [0.0.1-preview.3] - 2026-12-01

### Highlights
- **Automated multi-platform GitHub Pre-releases**: `build-preview.yml` builds, tests, smoke-checks, and publishes immutable `vX.Y.Z-preview.N` pre-releases for Windows `x64` (`.msi` & `.zip`), macOS `arm64` (`.tar.gz`), and Linux Debian/Ubuntu `x64` (`.deb` & `.tar.gz`) with per-artifact `.sha256`, consolidated `SHA256SUMS`, `BUILD-INFO.json`, and GitHub SLSA attestations (`doc/en/OpenSourceSigningPolicy.md`).
- **Linux (Debian/Ubuntu) desktop parity & `.deb` packaging**:
  - Finalized standards-compliant Debian/Ubuntu `.deb` installer (`scripts/linux-deb-finalize.py`) with `/usr/bin/nemessixpaste` CLI symlink, `.desktop` entry, and runtime dependency declarations.
  - Added bounded ICCCM X11 `INCR` large-payload (`> 4 MiB`, up to `64 MiB`) lossless PNG capture and replay, recovering fullscreen 1080p/4K screenshots past OpenJDK's 4 MB XSelection limit.
  - Added live GNOME/XDG Portal dark-mode synchronization, AWT `WM_CLASS = "NemessixPaste"`, `application/rtf` capture/replay parity, RFC 3986 percent-encoded `text/uri-list` + `x-special/gnome-copied-files` for files and stacked multi-images, unobstructed `BubbleWindow` placement, `umask 0002` single-instance reopen fix, and SQLite FTS5 special-character query quoting.
- **Windows 11 desktop parity & `.msi` installer**:
  - Added Windows 11 DWM native rounded window chrome (`DWMWCP_ROUND`) with opaque themed surfaces across `MainWindow`, `SearchWindow`, and `BubbleWindow`.
  - Verified live `200%`/`250%` High-DPI scaling and Windows High Contrast themes with unified Tile N brand chrome.
  - Added native lossless `"PNG"` clipboard capture/replay (skipping file drops so phantom PNG snapshots are never emitted), direct JNA registry startup management for spaced install paths, live `enableAutoStartUp` reactivity, CLI-vs-desktop pairing dialog isolation, and standalone `.msi` installer packaging.
- **macOS clipboard reliability & cross-platform polish**:
  - Preserved exact copied bytes without whitespace/newline stripping, hardened reliable double-click paste and non-first link selection, fixed full-payload deduplication, bounded memory / G1GC tuning (`-Xmx512m`), and fixed Windows backslash storage-prefix cleanup in `DefaultPasteItemReader`.
  - Verified real-device cross-OS SPAKE2 v3 pairing and bidirectional E2EE sync across `Linux <-> macOS` and `Linux <-> Windows 11`.

## [0.0.1-preview.2] - 2026-09-08

### Highlights
- Added **Paste Plain Text** support for link and HTML history entries.
- Fixed desktop pairing PIN acceptance window handling during remote reveal.
- Added Wayland GlobalShortcuts portal registration, Wayland RemoteDesktop keyboard portal automatic paste, and an opt-in GNOME Shell companion paste backend.
- Adopted unified Tile N native tray and application artwork; added Debian ARM64 native packaging validation.

## [0.0.1-preview.1] - 2026-09-06

### Highlights
- Started NemessixPaste's independent `0.0.1` version series under the `com.destroyedteam.nemessixpaste` package, resource, CLI (`nemessixpaste` / `nemessixpaste-cli`), and JavaScript (`@nemessixpaste/core`) namespaces.
- Shipped keyboard-first bottom recall shelf, localized device and pairing panes, native macOS tray/focus handling, zero-major macOS bundle versioning, and isolated native preview build/smoke verification.

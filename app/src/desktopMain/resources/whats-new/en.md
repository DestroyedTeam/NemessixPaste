# [0.3.4] - 2026-12-13

## NemessixPaste 0.3.4 Release Notes

Summary of verified changes included in NemessixPaste `0.3.4` since `v0.3.3`:

- **Fix (syncv4):** Reuse originSeq/eventId per pasteDataId on fanout/retry and dedup catch-up (#54)
- **Fix (windows):** Do not swallow WM_KEYUP in WH_KEYBOARD_LL to prevent stuck VK_SPACE (V034-LIVE-01) (#53)
- **Fix (windows):** Close v0.3.3 4-endpoint Windows audit findings (P0/P1/P2) (#51)
- **Fix (mac,ui,i18n):** Fix bubble focus bounce, CLI hot-reload, 10-locale parity, and macOS UX (#48)
- **Fix (linux):** Bundle ARM64 nemessix-core and harden GNOME Wayland window clamp & shortcuts (#49)
- **Fix (syncv4):** V0.3.4 SyncGroup v4 reliability (catch-up, relay, WS pull, revoke/rejoin, rename) (#50)

# [0.3.3] - 2026-12-13

## NemessixPaste 0.3.3 Release Notes

Summary of verified changes included in NemessixPaste `0.3.3` since `v0.3.2`:

- **Fix (macos,bubble):** Fix paste suppression bitmask, stuck modifier defense, and Bubble 0-selection paste (#46)

# [0.3.2] - 2026-12-10

## NemessixPaste 0.3.2 Release Notes

Summary of verified changes included in NemessixPaste `0.3.2` since `v0.3.1`:

- **Fix (mac):** Hide dock icon when main window closes (#43)
- **Maintenance:** Retry transient macOS release runner failures (#42)

# [0.3.1] - 2026-12-09

## NemessixPaste 0.3.1 Release Notes

Summary of verified changes included in NemessixPaste `0.3.1` since `v0.3.0`:

- **Feature:** Nexus Droid clipboard interop v1 (#40)
- **Maintenance:** Remove obsolete Chrome extension (#38)

# [0.3.0] - 2026-12-09

## NemessixPaste 0.3.0 Release Notes

Summary of verified changes included in NemessixPaste `0.3.0` since `v0.2.3`:

- **Feature (syncv4):** M1B SyncGroup v4 encrypted sync, 3-in-1 Sync & Devices UX, and minimal Add Device pairing (#37)
- **Feature (sync-core):** M1A pure-Rust SyncGroup v4 crypto/DAG/routing core and multi-arch Rust CI packaging (#35)

# [0.2.3] - 2026-12-08

## NemessixPaste 0.2.3 Release Notes

Summary of verified changes included in NemessixPaste `0.2.3` since `v0.2.2`:

- **Fix (ui):** Keep auto-bubble stationary at bottom-center without jitter (#33)

# [0.2.2] - 2026-12-04

## NemessixPaste 0.2.2 Release Notes

Summary of verified changes included in NemessixPaste `0.2.2` since `v0.2.1`:

- **Improvement (core):** Offload streaming RTF/HTML/hash/media preprocessing and fused inspector analysis to nemessix-core (#31)

# [0.2.1] - 2026-12-04

## NemessixPaste 0.2.1 Release Notes

Summary of verified changes included in NemessixPaste `0.2.1` since `v0.2.0`:

- **Feature (macos):** Add macOS 27.3+ System & App Protection Override and Input Monitoring guided permission flow (#27)
- **Fix (sync,inspector):** Eliminate cross-OS clipboard echo loop and move long-text inspector to shared background cache (#30)
- **Maintenance (release):** Add automated rolling Release PR workflow for stable releases (#28)

# [0.2.0] - 2026-12-03

## vNext: Shared Rust Core, Big Bang Split Words, Granular Extraction & Composite Paste

NemessixPaste `0.2.0` introduces the cross-platform shared Rust core (`nemessix-core`), delivering intelligent Big Bang tokenization, granular sub-item extraction, composite rich-media merge, and a redesigned card-tracking floating inspector across macOS, Windows 11, and Linux:

- **Shared Rust core & Big Bang Split Words.** Native C FFI core (`darwin-aarch64`, `win32-x86-64`, `linux-x86-64` / `linux-aarch64`) powering CJK/Latin segmentation, 17 structured entity recognizers (OTP codes, tracking numbers, URLs, emails, amounts, IPs, paths, code identifiers), 4 rejoin modes, and drag/Shift range selection.
- **Granular sub-item extraction & native OCR.** Extracts stacked files, stacked images, flat RTFD/RTF embedded pictures, and HTML assets (with strict Windows UNC/SMB URI blocking), supporting category filters, per-item copy, batch Save-As, and offline Apple Vision (macOS) / WinRT (Windows) OCR.
- **Composite merge & target-aware P1–P6 routing.** Adds Collector Mode and composite rich-media merging (text + images + links + files) with app-aware delivery profiles (including WeChat/QQ rich-edit XML, native rich documents, sequential steps, and high-res long PNG rendering).
- **Card-tracking floating BubbleWindow & mixed-DPI anchoring.** Redesigned Anchor Option A floating inspector tracks the selected card smoothly during horizontal shelf scrolling (including minimal-delta offscreen scroll for card #7+ and per-monitor density tracking on mixed-DPI setups), verified clip-free across all 10 locales.

# [0.1.0] - 2026-12-03

## First public open-source release (macOS, Windows & Linux)

NemessixPaste `0.1.0` marks our first public GNU AGPL-3.0 open-source release with full standalone protocol/storage independence and cross-platform desktop parity across macOS, Windows 11, and Linux (Debian/Ubuntu):

- **Full standalone independence.** Independent mDNS discovery (`_nemessixpasteService._tcp.local.`), HTTP sync headers (`nemessixpaste-*`), WebSocket / SPAKE2 v3 / PeerAuth cryptographic domains, Chrome extension key & IndexedDB namespaces, and self-hosted reproducible OpenSSL `3.6.3` builds (`DestroyedTeam/openssl-builds`).
- **Lossless database migration.** Switches desktop SQLite storage to `nemessixpaste.db` with automatic one-time migration from `crosspaste.db` (+ `-wal` / `-shm`) inside NemessixPaste's own data directory for existing `0.0.1-preview.*` users, while running safely side-by-side with other clipboard apps.
- **Cross-platform desktop parity & lossless PNG round-trip.** Exact byte-preserving capture and replay across macOS, Windows 11 (DWM rounded chrome, 200%/250% DPI & High Contrast, native `"PNG"` clipboard, standalone `.msi`), and Debian/Ubuntu Linux (bounded X11 `INCR` > 4 MiB screenshots, live GNOME/XDG dark mode, `WM_CLASS`, RFC 3986 file/image URI replay, FTS5 search escaping, finalized `.deb`).
- **Upgrade note.** Paired devices upgrading from `0.0.1-preview.*` need a one-time 6-digit PIN re-pair to use the independent NemessixPaste protocol.

# [0.0.1] - 2026-09-06

## preview.3 — Windows & Linux (Debian) acceptance closure

Windows and Linux (Debian/Ubuntu) now match the macOS reliability bar rather than trailing it. Every historical macOS clipboard bug class, plus cross-OS E2EE sync (`Linux <-> macOS` and `Linux <-> Windows 11`), was verified on real desktop machines:

- **Lossless image round-trip.** Windows and Linux both capture and replay the original PNG bytes (including `> 4 MiB` X11 `INCR` fullscreen 1080p screenshots on Linux) instead of re-encoded bitmaps, preserving alpha channels and byte-exact payloads. A file drop on Windows no longer produces a phantom PNG snapshot entry.
- **Linux desktop & GNOME parity.** Sets AWT `WM_CLASS = "NemessixPaste"`, follows live GNOME/XDG Portal dark mode, positions the inline editor cleanly above `SearchWindow`, registers `application/rtf`, replays RFC 3986 `text/uri-list` + `x-special/gnome-copied-files` for files and stacked multi-images, fixes `umask 0002` single-instance reopen, and quotes SQLite FTS5 special-character queries (`O'Brien`, colons, boolean keywords).
- **Live DPI and theme correctness.** 200% and 250% scaling, light/dark, and Windows High Contrast all keep the shelf, cards and dialog copy intact with no clipped labels.
- **Native window chrome.** The recall shelf, main window and editor use Windows 11 DWM rounded corners with an opaque themed surface, so no black or white corner artefacts appear at any scale.
- **Reliable delivery & cross-OS sync.** Verified real-device SPAKE2 v3 pairing and bidirectional E2EE sync across plain text, URLs, HTML (`CF_HTML` <-> `text/html`), RTF, lossless `~8 MiB` 1080p PNGs, stacked images/files, and nested folders across Linux, macOS, and Windows 11, plus Windows backslash path-prefix cleanup in `DefaultPasteItemReader`.
- **Honest packaging.** Standalone Windows `.msi` & `.zip`, macOS ARM64 `.tar.gz`, and standards-compliant Debian/Ubuntu `.deb` & `.tar.gz` packages with consolidated SHA-256 manifests. Releases follow the zero-cost open-source signing policy in `doc/en/OpenSourceSigningPolicy.md`.

## First NemessixPaste preview

NemessixPaste starts its own independent version sequence at 0.0.1. Device and pairing pages use the selected application language, including connection states, pairing instructions, countdowns, and accessible labels. App, CLI, and packages share the same release identifier.

## Pre-fork upstream history

NemessixPaste is independently maintained by DestroyedTeam and derived from CrossPaste (Copyright © 2024 Compile Future) under GNU AGPL-3.0. For archived pre-fork upstream release history and full copyright notices, see `doc/UPSTREAM_CHANGELOG.md` and `UPSTREAM_NOTICES.md` in the repository.

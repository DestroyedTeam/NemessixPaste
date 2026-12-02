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

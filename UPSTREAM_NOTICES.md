# NemessixPaste — source and license notices

NemessixPaste is a modified, independently maintained version of CrossPaste,
developed by DestroyedTeam. It is not an official CrossPaste release and is not
affiliated with or endorsed by its upstream authors. Renaming does not transfer
ownership of upstream code.

## Upstream attribution

CrossPaste — Copyright © 2024 Compile Future.
Original source: https://github.com/CrossPaste/crosspaste-desktop
The original authors retain their copyrights. Git history and existing notices
are retained. Archived pre-fork documentation and release notes (see
`doc/UPSTREAM_CHANGELOG.md`) describe upstream work; they are not claims that
DestroyedTeam authored it.

## License and source

This work remains under the GNU Affero General Public License version 3
(AGPL-3.0); see the complete, unmodified `LICENSE` in this repository and the
bundled `legal/LICENSE.txt`. It is provided WITHOUT ANY WARRANTY, including
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. Recipients may copy,
modify, and convey it under that license.

Corresponding NemessixPaste source, build scripts, and modifications are
publicly available at:
https://github.com/DestroyedTeam/NemessixPaste

Anyone conveying binaries or operating qualifying remote network interaction
with a modified version must keep the corresponding source available to
entitled recipients and users in accordance with GNU AGPL-3.0.

## Modification notice — 2026-09-05 to 2026-12-03

DestroyedTeam modifications include:

- **Product, protocol, storage, and extension independence**: independent
  NemessixPaste identity (`com.destroyedteam.nemessixpaste`), independent mDNS
  discovery (`_nemessixpasteService._tcp.local.`), HTTP/WebSocket/SPAKE2 v3/
  PeerAuth protocol domains, SQLite (`nemessixpaste.db`) and browser IndexedDB
  (`nemessixpaste` / `nemessixpaste-blobs`) storage namespaces, native host
  and Chrome extension identity, independent `0.0.1` version series, and
  project-controlled release packaging.
- **macOS reliability and UI**: native menu bar tray and focus handling,
  keyboard-first edge recall shelf, exact byte-preserving clipboard capture
  without whitespace stripping, reliable double-click paste, full-payload
  deduplication, and bounded memory / G1GC tuning.
- **Windows desktop parity**: Windows 11 DWM rounded window chrome, live
  200%/250% DPI and Windows High Contrast support, native lossless PNG
  clipboard capture and replay, direct Win32 registry startup management, and
  standalone `.msi` installer packaging.
- **Linux desktop parity**: bounded ICCCM X11 `INCR` large-payload (`> 4 MiB`)
  lossless PNG capture and replay, Wayland GlobalShortcuts / RemoteDesktop
  keyboard portal and opt-in GNOME companion backend, live GNOME/XDG Portal
  dark-mode synchronization, `WM_CLASS` and `umask 0002` single-instance fixes,
  SQLite FTS5 special-character search escaping, and finalized Debian/Ubuntu
  `.deb` packaging.
- **Zero-cost open-source releases**: automated multi-platform GitHub
  Pre-releases with per-artifact `.sha256` digests, consolidated `SHA256SUMS`
  manifests, ad-hoc macOS signing, and GitHub SLSA build provenance
  attestations.

These changes are independently maintained by DestroyedTeam and are not
upstream CrossPaste releases.

## Third-party components

Third-party code and artifacts remain subject to their own licenses; see
`app/third-party/licenses`, the dependency manifests, and Gradle dependency
reports. The pinned OpenSSL `libcrypto` binaries in `app/openssl.yaml` are
Apache-2.0 OpenSSL binaries built directly from official OpenSSL release source
tarballs via DestroyedTeam's public CI repository
(`https://github.com/DestroyedTeam/openssl-builds`) with SHA-256 and GitHub
SLSA build provenance verification. No original third-party notices have been
removed.

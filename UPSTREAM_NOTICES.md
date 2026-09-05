# NemessixPaste — source and license notices

NemessixPaste is a modified version of CrossPaste, maintained independently by
DestroyedTeam. It is not an official CrossPaste release and is not endorsed by
its upstream authors. Renaming does not transfer ownership of upstream code.

## Upstream attribution

CrossPaste — Copyright © 2024 Compile Future.
Original source: https://github.com/CrossPaste/crosspaste-desktop
The original authors retain their copyrights. Git history and existing notices
are retained. Historical documentation and release notes describe upstream work;
they are not claims that DestroyedTeam authored it.

## License and source

This work remains under the GNU Affero General Public License version 3
(AGPL-3.0); see the complete, unmodified LICENSE in this repository and the
bundled legal/LICENSE.txt. It is provided WITHOUT ANY WARRANTY, including
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. Recipients may copy,
modify and convey it under that license.

Corresponding NemessixPaste source, build scripts and modifications:
https://github.com/DestroyedTeam/NemessixPaste
This repository is private. Access control does not replace source-availability
obligations when conveying the program or providing qualifying remote network
interaction. Supply the corresponding source to entitled recipients/users;
do not publish a binary with an inaccessible source offer.

## Modification notice — 2026-09-05

DestroyedTeam modifications include the NemessixPaste product and native host
identity, independent update/release configuration, macOS native tray and focus
handling, keyboard-first edge shelf, settings design, bounded recall/paste
coordination, performance work, and the source namespace/resource/CLI/JS rename
to com.destroyedteam.nemessixpaste. These changes are not upstream releases.
Clipboard content is not trimmed or normalized by the branding migration.

## Third-party components

Third-party code and artifacts remain subject to their own licenses; see
app/third-party/licenses, the dependency manifests and Gradle dependency reports.
The pinned OpenSSL binaries in app/openssl.yaml remain third-party artifacts
from their recorded source URLs with SHA-256 verification, not a fictitious
NemessixPaste build service. A separately verified build pipeline is needed to
replace that dependency. No original third-party notices have been removed.

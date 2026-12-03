<div align="center">
   <h1>NemessixPaste: Universal Pasteboard Across Devices</h1>
   <p>
      <b>Copy anything with byte-exact fidelity and paste it across macOS, Windows, and Linux seamlessly</b>
      <br />
      <br />
      <a href="https://github.com/DestroyedTeam/NemessixPaste/blob/main/README.zh-CN.md">简体中文</a>
       ·
      <a href="https://github.com/DestroyedTeam/NemessixPaste/releases">Releases</a>
       ·
      <a href="CHANGELOG.md">Changelog</a>
       ·
      <a href="UPSTREAM_NOTICES.md">License &amp; Source Notices</a>
      <br />
   </p>

   [![Main CI](https://github.com/DestroyedTeam/NemessixPaste/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/DestroyedTeam/NemessixPaste/actions/workflows/ci.yml)
   [![Native Previews](https://github.com/DestroyedTeam/NemessixPaste/actions/workflows/build-preview.yml/badge.svg?branch=main)](https://github.com/DestroyedTeam/NemessixPaste/actions/workflows/build-preview.yml)
   [![GitHub Release](https://img.shields.io/github/v/release/DestroyedTeam/NemessixPaste?include_prereleases&label=Release&color=2cbe4e)](https://github.com/DestroyedTeam/NemessixPaste/releases)
   [![Compose Multiplatform](https://img.shields.io/badge/UI-Compose%20Multiplatform-3a7af2?logo=jetpackcompose&logoColor=white)](https://github.com/JetBrains/compose-multiplatform)
   [![SQLite](https://img.shields.io/badge/Database-SQLite-39477F?logo=sqlite&logoColor=white)](https://www.sqlite.org/)
   ![Kotlin](https://img.shields.io/badge/Lang-Kotlin-0095D5.svg?logo=kotlin&logoColor=white)
   ![OS](https://img.shields.io/badge/OS-macOS%20%7C%20Windows%20%7C%20Linux-2cbe4e)
   [![AGPL-3.0](https://img.shields.io/badge/License-AGPL%20v3-2cbe4e.svg)](https://github.com/DestroyedTeam/NemessixPaste/blob/main/LICENSE)

</div>

**NemessixPaste** is a standalone, open-source, LAN-first universal clipboard manager and synchronizer maintained by **DestroyedTeam** under the **GNU AGPL-3.0** license. It is built for cross-platform reliability across macOS, Windows, and Linux with independent discovery, end-to-end encrypted sync, local storage, a native CLI, and a Chrome extension.

## ✨ Features

- **🎯 Byte-Exact Clipboard Fidelity**: Preserves exact copied bytes without whitespace or newline stripping across Plain Text, URL, Color, HTML, RTF, Image, File, and nested Folder entries — plus full-payload deduplication and one-click plain-text paste.
- **🖼️ Lossless PNG Round-Trip Across All Desktop OSes**: Captures and replays original PNG bytes with alpha transparency intact on macOS, Windows, and Linux — including `> 4 MiB` fullscreen 1080p/4K screenshots over bounded ICCCM X11 `INCR` on Linux.
- **🖥️ Native macOS, Windows & Linux Parity**:
  - **macOS**: Native menu bar tray, focus-restoring keyboard-first bottom recall shelf, and reliable double-click / multi-select paste.
  - **Windows**: Windows 11 DWM rounded window chrome, live 200%/250% High-DPI and Windows High Contrast support, native lossless `"PNG"` clipboard capture, and standalone `.msi` installer.
  - **Linux**: Standards-compliant Debian/Ubuntu `.deb` packaging, live GNOME/XDG Portal dark-mode synchronization, `WM_CLASS` grouping, Wayland GlobalShortcuts / keyboard portal + opt-in GNOME companion, and RFC 3986 multi-file/image URI replay.
- **🔒 Serverless E2EE LAN Sync (SPAKE2 v3)**: Local-only, peer-to-peer architecture using mDNS discovery (`_nemessixpasteService._tcp.local.`), rotating 6-digit PIN verification over SPAKE2 (RFC 9382) backed by pinned constant-time OpenSSL, and authenticated encrypted WebSocket sync.
- **🧠 Bounded Memory & Smart Cleanup**: G1GC tuning (`-Xmx512m`), configurable non-file paste and file-backup size limits, and automatic history cleanup keep resource usage predictable.
- **🔍 Built-in Offline OCR**: Extracts text from images locally with zero network calls — screenshots never leave your devices.
- **🤖 MCP Server**: Exposes clipboard history to AI assistants via the Model Context Protocol.
- **🌍 Independent Chrome Extension**: Built-in browser extension (`web/`) with independent storage and automatic desktop handoff on the same machine.
- **⌨️ Native Command-Line Interface & Headless Daemon**: Pipe, paste, search, fuzzy-pick, edit in `$EDITOR`, stream live pastes with `watch`, pair devices, or run headless on Linux servers. See the [CLI Guide](doc/en/CLI.md).

## 📦 Download & Install

Prebuilt multi-platform preview releases are published on [**GitHub Releases**](https://github.com/DestroyedTeam/NemessixPaste/releases):

| Platform | Package | Install & First-Run Notes |
| :--- | :--- | :--- |
| **macOS** (Apple Silicon `arm64`) | `NemessixPaste-*-macos-arm64.tar.gz` | Extract `NemessixPaste.app` into `/Applications`. Builds are ad-hoc signed without paid Apple notarization; after verifying SHA-256, clear quarantine with `xattr -cr /Applications/NemessixPaste.app`. |
| **Windows** (`x64`) | `NemessixPaste-*-windows-x64.msi` / `.zip` | Run the standalone `.msi` installer (per-user, Start Menu & Desktop shortcuts), or extract the portable `.zip` to a writable folder and launch `NemessixPaste.exe`. Unsigned builds may trigger SmartScreen — click **More info → Run anyway** after verifying SHA-256. |
| **Linux** (Debian / Ubuntu `x64`) | `NemessixPaste-*-linux-x64.deb` / `.tar.gz` | Install the finalized `.deb` via `sudo apt install ./NemessixPaste-*-linux-x64.deb` (includes `/usr/bin/nemessixpaste` CLI and desktop entry), or extract the portable `.tar.gz`. |

### Verifying Downloads (SHA-256 & Provenance)

Every release ships with per-artifact `.sha256` files, a consolidated `SHA256SUMS-<tag>.txt`, build manifests, and zero-secret GitHub Artifact Build Provenance attestations. See the [Open-Source Signing & Supply-Chain Verification Policy](doc/en/OpenSourceSigningPolicy.md) for full details:

```bash
# macOS / Linux
shasum -a 256 -c SHA256SUMS-<tag>.txt

# Windows (PowerShell)
Get-FileHash .\NemessixPaste-<tag>-windows-x64.msi -Algorithm SHA256

# GitHub SLSA Build Provenance Attestation (optional, requires GitHub CLI)
gh attestation verify NemessixPaste-<tag>-<target>.<ext> --repo DestroyedTeam/NemessixPaste
```

## 🏗 Getting Started with Development

1. Clone the repository:

   ```bash
   git clone https://github.com/DestroyedTeam/NemessixPaste.git
   ```

2. Build and run the desktop application:

   ```bash
   cd NemessixPaste
   ./gradlew app:run
   ```

First startup downloads [JetBrains Runtime (JBR)](https://github.com/JetBrains/JetBrainsRuntime) and Gradle dependencies automatically.

If you encounter network resets (`java.net.SocketException: Connection reset`), configure a proxy in [`gradle.properties`](./gradle.properties):

```properties
systemProp.https.proxyHost=localhost
systemProp.https.proxyPort=8080
systemProp.https.proxyUser=userid
systemProp.https.proxyPassword=password
systemProp.http.nonProxyHosts=*.nonproxyrepos.com|localhost
```

### 🌍 Building the Chrome Extension

The Chrome extension lives in [`web/`](./web) and is built via Gradle (requires Node.js >= 18):

1. Build the unpacked extension:

   ```bash
   ./gradlew :web:build
   ```

   Output is emitted to `web/dist/`.

2. Load it in Chrome:

   - Open `chrome://extensions/`
   - Enable **Developer mode**
   - Click **Load unpacked** and select `web/dist/`

To iterate rapidly on extension UI code, run `npm run dev` inside `web/` and reload the extension in Chrome. Re-run `./gradlew :core:jsBrowserProductionLibraryDistribution` whenever you change shared `core/` Kotlin/JS sources.

## 🗺️ Roadmap

**Shipped (`v0.1.0`):**
- [x] **Cross-platform desktop parity** — macOS, Windows 11 (`.msi`/`.zip`), and Linux Debian/Ubuntu (`.deb`/`.tar.gz`) with byte-exact clipboard fidelity & lossless PNG round-trip
- [x] **Native CLI & headless daemon** — terminal workflow (`nemessixpaste` / `nemessixpaste-cli`) and Linux server mode
- [x] **Independent Chrome extension** — browser clipboard sync with same-machine desktop handoff
- [x] **Offline OCR, MCP Server & SPAKE2 v3 E2EE LAN sync**

**Next Desktop Milestones (`v0.2` – `v0.3`):**
- [ ] **Shared Rust core (`crates/nemessix-core`) & desktop slimming** — zero-GC core for tokenization, rich-text codecs, and composite projection + native OS OCR (Apple Vision / WinRT)
- [ ] **Granular sub-item extraction & Save-As** — selectively inspect, copy, and save individual files/images from stacked clips, macOS `flat-rtfd`, RTF `\pict`, HTML, and composite clips
- [ ] **Big Bang smart text tokenization** — offline entity-preserving CJK+EN POS word burst selection inside the quick inspector
- [ ] **Unified composite clips, Collector mode & `P1–P6` target-aware paste** — lossless mixed text/image/link/file workflows across IMs, browsers, rich web editors, and desktop documents

**Long-Term Future (Deferred — Not Active Yet):**
- [ ] **Native mobile clients with zero-app-switch OS extensions (iOS & Android)** — thin native SwiftUI/Compose shells & extensions (iOS Keyboard/Share/Control Center; Android Clipboard IME/Quick Tile/Overlay) backed by `crates/nemessix-core` via UniFFI
- [ ] **Plugin system, additional Linux packaging (RPM/Flatpak) & optional self-hosted relay**

See the [full roadmap](doc/en/Roadmap.md) and [vNext architecture specification](doc/en/ArchitectureVNext.md) for complete details.

## 🙋 FAQ

Check the [FAQ](doc/en/FQA.md) and [Linux Desktop Integration](doc/en/LinuxDesktopIntegration.md) guides. If you run into an issue, please open a [GitHub issue](https://github.com/DestroyedTeam/NemessixPaste/issues/new/choose).

## 🤝 Support & Contribute

- **🌟 Star this repository** to help others discover NemessixPaste.
- **🪲 Report bugs** on the [issue tracker](https://github.com/DestroyedTeam/NemessixPaste/issues/new/choose).
- **📖 Translate** UI strings under [`app/src/desktopMain/resources/i18n`](https://github.com/DestroyedTeam/NemessixPaste/tree/main/app/src/desktopMain/resources/i18n).
- **📝 Contribute** code, tests, or documentation — see the [Contributing Guidelines](doc/en/Contributing.md).

## ⚖️ License & Acknowledgments

NemessixPaste is free and open-source software licensed under the **GNU Affero General Public License v3.0 (AGPL-3.0)** — see [`LICENSE`](LICENSE) for the full license text.

NemessixPaste is derived from [**CrossPaste**](https://github.com/CrossPaste/crosspaste-desktop) (**Copyright © 2024 Compile Future** and its upstream contributors). We gratefully acknowledge their foundational work and preserve all upstream copyright notices and provenance in [`UPSTREAM_NOTICES.md`](UPSTREAM_NOTICES.md) and [`doc/UPSTREAM_CHANGELOG.md`](doc/UPSTREAM_CHANGELOG.md). NemessixPaste is independently developed and maintained by DestroyedTeam and is not affiliated with or endorsed by upstream CrossPaste.

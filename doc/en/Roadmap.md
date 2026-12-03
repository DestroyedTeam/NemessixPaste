# Project Roadmap

Below is the current roadmap for **NemessixPaste**. Features are grouped into what is shipped (`v0.1.0`), what is actively planned for desktop (`v0.2+`), and long-term future plans (including native mobile extensions). For the full technical design, see [vNext Architecture & Multi-Platform Plan](ArchitectureVNext.md).

```mermaid
graph LR
    B["Shipped<br/>v0.1.0"] --> N["Next Desktop<br/>v0.2 - v0.3"] --> F["Long-Term<br/>v0.4+ / v1.0"]

    B -.- B1["Cross-platform parity<br/>macOS · Windows · Linux"]
    B -.- B2["Native CLI &<br/>headless daemon"]
    B -.- B3["Independent Chrome<br/>extension"]
    B -.- B4["Offline OCR, MCP server<br/>& SPAKE2 v3 E2EE"]

    N -.- N1["Shared Rust core<br/>& bundle slimming"]
    N -.- N2["Sub-item extraction<br/>& Save As (RTFD/RTF/HTML/Files)"]
    N -.- N3["Big Bang smart<br/>CJK+EN tokenization"]
    N -.- N4["Composite clips, Collector<br/>& P1-P6 smart paste"]

    F -.- F1["Native iOS & Android<br/>OS extensions (deferred)"]
    F -.- F2["Optional self-hosted relay<br/>& plugin system"]
    F -.- F3["Pure-Rust SPAKE2 &<br/>native desktop shells"]

    classDef current fill:#f9d5e5,stroke:#333,stroke-width:2px
    classDef next fill:#fde4b8,stroke:#333,stroke-width:2px
    classDef future fill:#d8e8ff,stroke:#333,stroke-width:2px
    class B current
    class N next
    class F future
```

## Available now (`v0.1.0`)

- **Cross-platform desktop parity** — macOS (`.tar.gz`), Windows 11 (`.msi` / `.zip`, DWM rounded chrome, High Contrast & 200%/250% DPI), and Linux Debian/Ubuntu (`.deb` / `.tar.gz`, live GNOME/XDG Portal dark mode, X11 `INCR` >4 MiB lossless PNGs), with byte-exact clipboard fidelity.
- **Native CLI & headless daemon** — terminal workflow (`nemessixpaste` / `nemessixpaste-cli`) for copy, paste, search, interactive picker, `$EDITOR` editing, live `watch` stream, pairing, and Linux server daemon mode. See the [CLI Guide](CLI.md).
- **Independent Chrome extension** — syncs clipboard content between Chrome and paired NemessixPaste devices with automatic same-machine desktop handoff.
- **Offline OCR** — extracts text from images locally with zero network calls.
- **MCP server** — exposes pasteboard history to AI assistants via the Model Context Protocol.
- **Serverless SPAKE2 v3 E2EE LAN sync** — independent mDNS discovery (`_nemessixpasteService._tcp.local.`), rotating 6-digit PIN verification over SPAKE2 (RFC 9382) backed by self-hosted OpenSSL 3.6.3, and authenticated encrypted WebSockets.

## Active Next Desktop Milestones (`v0.2` – `v0.3`)

- **Shared Rust Core (`crates/nemessix-core`) & Desktop Slimming** — introduce a lean, zero-GC Rust core for tokenization, rich-text/binary parsing, and composite planning; replace bloated cross-OS `tesseract-platform` / `icu4j` packaging with native OS OCR (Apple Vision / WinRT) and Rust core engines.
- **Granular Sub-Item Extraction & Save-As** — inspect, copy selectively, and save individual files/images from stacked file/image clips, macOS `com.apple.flat-rtfd`, standard RTF `\pict`, HTML (`data:` / `<svg>` / safe `file://` / explicit remote download), and composite entries.
- **Big Bang Smart Tokenization (拆词)** — offline two-stage entity pre-pass (URLs, paths, OTP codes, tracking numbers, identifiers) + CJK/EN POS-aware chip selection, drag-swipe range select, POS filters, and smart re-join inside the quick inspector popover.
- **Unified Composite Clips, Collector Mode & Target-Aware Paste (`P1–P6`)** — capture or combine mixed text + images + links + files into a single synced clip, hydrate volatile local images, translate `flat-rtfd ↔ RTF \pict ↔ HTML data:image` across OSes, and project conflict-free clipboard formats tailored for IMs (WeChat, QQ, Feishu, WeCom, DingTalk, Discord, Telegram, Slack), web editors (ProseMirror, Lexical, Slate, Draft.js, Quill, CKEditor, TinyMCE, Bilibili, WeChat OA), and desktop docs (Word, WPS, Apple Notes, Typora, Obsidian, VS Code).

## Long-Term Roadmap (Deferred — Not Active Yet)

- **Native Mobile Clients with Zero-App-Switch UX (iOS & Android)** — deferred until desktop `v0.2–v0.3` stabilizes; planned on top of `crates/nemessix-core` via UniFFI with thin native OS extensions (iOS Keyboard Extension `<20 MB` RSS, Share Extension, Control Center `ControlWidget`/`AppIntent`; Android Clipboard Switcher IME with `commitContent`, Quick Settings Tile, `ACTION_PROCESS_TEXT`, opt-in Floating Edge Shelf). See [ArchitectureVNext.md](ArchitectureVNext.md#5-future-roadmap-mobile-clients-deferred--not-active-yet).
- **Additional Linux Packaging & Wayland Polish** — expand beyond Debian/Ubuntu `.deb` (RPM / Flatpak) and broaden Wayland compositor support.
- **Plugin System & Optional Self-Hosted Relay** — community paste-type plugins and opt-in cross-network relay without centralized cloud lock-in.

**Note**: This roadmap reflects current development plans and may evolve based on community feedback and priorities. Check out our [Contributing Guidelines](Contributing.md) to get involved.

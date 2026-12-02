# Project Roadmap

Below is the current roadmap for **NemessixPaste**. Features are grouped into what is already shipped and what is planned next:

```mermaid
graph LR
    B["Available now<br/>0.0.1 preview series"] --> U["Upcoming"]

    B -.- B1["Cross-platform parity<br/>macOS · Windows · Linux"]
    B -.- B2["Native CLI &<br/>headless daemon"]
    B -.- B3["Independent Chrome<br/>extension"]
    B -.- B4["Offline OCR, MCP server<br/>& SPAKE2 v3 E2EE"]

    U -.- U1["Plugin system"]
    U -.- U2["Additional Linux packaging<br/>& Wayland polish"]
    U -.- U3["Optional self-hosted relay<br/>& mobile clients"]

    classDef current fill:#f9d5e5,stroke:#333,stroke-width:2px
    classDef upcoming fill:#eeac99,stroke:#333,stroke-width:2px
    class B current
    class U upcoming
```

## Available now

- **Cross-platform desktop parity** — macOS (`.tar.gz`), Windows 11 (`.msi` / `.zip`, DWM rounded chrome, High Contrast & 200%/250% DPI), and Linux Debian/Ubuntu (`.deb` / `.tar.gz`, live GNOME/XDG Portal dark mode, X11 `INCR` >4 MiB lossless PNGs), with byte-exact clipboard fidelity.
- **Native CLI & headless daemon** — terminal workflow (`nemessixpaste` / `nemessixpaste-cli`) for copy, paste, search, interactive picker, `$EDITOR` editing, live `watch` stream, pairing, and Linux server daemon mode. See the [CLI Guide](CLI.md).
- **Independent Chrome extension** — syncs clipboard content between Chrome and paired NemessixPaste devices with automatic same-machine desktop handoff.
- **Offline OCR** — extracts text from images locally with zero network calls.
- **MCP server** — exposes pasteboard history to AI assistants via the Model Context Protocol.
- **Serverless SPAKE2 v3 E2EE LAN sync** — independent mDNS discovery (`_nemessixpasteService._tcp.local.`), rotating 6-digit PIN pairing backed by pinned constant-time OpenSSL, and authenticated encrypted WebSockets.

## Upcoming

- **Plugin system** — let the community extend NemessixPaste with custom paste types and integrations.
- **Additional Linux packaging & Wayland polish** — expand beyond Debian/Ubuntu `.deb` (e.g., RPM / Flatpak) and broaden Wayland compositor support.
- **Optional self-hosted relay & mobile clients** — opt-in cross-network sync and companion mobile apps without centralized cloud lock-in.

**Note**: This roadmap reflects current development plans and may evolve based on community feedback and priorities. Check out our [Contributing Guidelines](Contributing.md) to get involved.

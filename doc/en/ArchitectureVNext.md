# NemessixPaste vNext Architecture & Multi-Platform Roadmap

This document records the architectural decisions for **NemessixPaste** beyond `v0.1.0` (`v0.2+` desktop evolution and the deferred long-term mobile architecture). It serves as the single source of truth across macOS, Windows, and Linux engineering streams so shared logic is implemented once and never duplicated across platforms.

---

## 1. Strategic Architecture Decision: Shared Rust Core (Strangler-Fig)

After auditing the `v0.1.0` codebase (~204k LOC across Kotlin Multiplatform, Compose Multiplatform, Swift, Win32/X11 bridges, Kotlin/Native CLI, and TypeScript Chrome extension; ~332 MB unpacked macOS bundle / ~164–350 MB RSS), NemessixPaste adopts an incremental **Shared Rust Core (`crates/nemessix-core`)** strategy rather than either a JVM-only dead end or a disruptive big-bang UI rewrite:

- **Why NOT Pure Rust UI (GPUI / Slint / Iced / Dioxus / egui) or Flutter?**
  - Rewriting ~100k LOC of production desktop UI and native window/focus/tray behavior into pre-1.0 GUI frameworks risks regressions on CJK IME, accessibility, and OS chrome — and **still fails the hard iOS Custom Keyboard Extension ~48–60 MB Jetsam memory ceiling**, where Flutter, Compose Multiplatform UI, and Tauri WebViews are terminated by iOS.
- **Why Shared Rust Core (`crates/nemessix-core`)?**
  - **Single zero-GC, high-performance native core** for macOS (`arm64`/`x64`), Windows (`x64`/`arm64`), Linux (`x64`/`arm64`), and future iOS (`UniFFI` Swift), Android (`UniFFI` Kotlin), CLI, and Chrome extension (`WASM`).
  - **Immediate `v0.2+` wins**:
    - Powers offline CJK + English tokenization & POS tagging (`jieba-rs` MIT + `icu_segmenter` Unicode-3.0) with ~1 µs/sentence latency, allowing Desktop to remove the 14.45 MB `icu4j` dependency.
    - Powers cross-platform binary/rich-text codecs (`com.apple.flat-rtfd` v3 parser/writer, streaming RTF `\pict` extractor/writer, HTML asset extractor & bounded `data:image` rewriter, `WeChat_RichEdit_Format` & `QQ_Unicode_RichEdit_Format` XML codecs, `CompositePasteItem` IR, and `P1–P6` Paste Profile planner).
    - Future phase replaces bundled OpenSSL `libcrypto` packaging with pure-Rust constant-time SPAKE2 v3 (`p256` + `aes-gcm`), consolidates the Kotlin/Native CLI, and enables native SwiftUI (macOS/iOS) and Jetpack Compose (Android) shells on top of the exact same 3–8 MB core.
- **Immediate Desktop Bundle Slimming (Phase 0)**:
  - Replace cross-OS `tesseract-platform` (~45 MB) with native OS OCR (**Apple Vision `VNRecognizeTextRequest`** on macOS, **WinRT `Windows.Media.Ocr`** on Windows, platform-scoped Tesseract on Linux).
  - Replace 14.45 MB `icu4j` with `nemessix-core`.
  - Exclude build-only `ct.sym` (~10 MB) from packaged JBR runtimes and trim unused icon packs.

---

## 2. Unified Composite Clipboard & Cross-App Matrix

### 2.1 Internal Composite Document Model (`CompositePasteItem`)

Instead of binding mixed content to a single OS-specific rich format (e.g., macOS-only `com.apple.flat-rtfd` or fragile `file://` HTML), mixed clips are represented canonically as an ordered block sequence:

```text
CompositePasteItem
  ├── TextBlock(text, optional htmlFragment / rtfFragment / markdown)
  ├── ImageBlock(assetRef, width, height, mimeType, alt)
  ├── LinkBlock(url, title)
  └── FileBlock(assetRef, fileName, mimeType, sizeBytes)
```

All binary media (`ImageBlock` / `FileBlock`) are stored as local content-addressed assets and synchronized across devices via NemessixPaste's existing file/image blob sync channel — never stuffed as multi-megabyte inline Base64 inside SQLite rows or WebSocket control frames.

Two capture entry points feed this model:
1. **Smart Capture & Asset Hydration**: Copying mixed text + images from browsers, Word/WPS, Apple Notes, Feishu, WeChat, or QQ snapshots volatile local `file://` cache images and embedded binary streams into durable local assets immediately at capture time.
2. **Active Composition Workflows**:
   - **Multi-Select Merge**: Select multiple history cards (text, images, links, files) and merge them into one reorderable, previewable, syncable `CompositePasteItem`.
   - **Collector / Append Mode**: Trigger collection via shortcut; subsequent copies across any app append sequentially into one composite basket until pasted as a unit.

### 2.2 Cross-App & Cross-Browser Paste Matrix — 6 Orthogonal Paste Profiles (`P1–P6`)

Empirical clipboard behavior across desktop IMs, web editors, and document suites falls into 6 conflict-free projection profiles (selected automatically from foreground app capabilities or explicitly by user shortcut):

| Profile | Published OS Clipboard Formats (Strictly Mutually Exclusive) | Target Applications | Guarantees |
|---|---|---|---|
| **`P1: PLAIN_TEXT`** | Plain text only (`CF_UNICODETEXT` / `public.utf8-plain-text` / `UTF8_STRING`) | Terminals, IDEs/VS Code (code), search/URL bars, plain inputs | Zero style leaks, zero stray file uploads |
| **`P2: SINGLE_IMAGE_BITMAP`** | Lossless bitmap only (Win `"PNG"` + `CF_DIB`; Mac `public.png` + `public.tiff`; Linux `image/png`) — **NO `CF_HDROP` / `public.file-url` / `text/plain`** | Discord, Slack, Telegram, WeChat/QQ single image, X/Bilibili/WeChat OA image upload, Figma/Photoshop | Eliminates Electron/Chromium double-upload bug and preserves PNG alpha |
| **`P3: FILE_BATCH`** | Disk-materialized file paths only (`CF_HDROP` + `DROPEFFECT_COPY` / multi-item `public.file-url` / `text/uri-list` + `gnome-copied-files`) — **NO bitmap / HTML** | Finder/Explorer/Nautilus, batch media/files (images, video, audio, PDF) in WeChat/QQ/Feishu/Discord/Telegram/Slack, browser `DataTransfer.files` paste zones | Materializes synced blobs to local disk first; zero text/bitmap collision |
| **`P4: WEB_RICH_INLINE`** | `CF_HTML` / `public.html` / `text/html` (rewriting local/synced images into bounded `data:image/...;base64`, stripping dead `file://` & `blob:`) + plain text fallback — **NO `com.apple.webarchive`, NO `CF_HDROP`** | Chrome/Edge/Safari/Firefox rich editors: ProseMirror/TipTap (Notion, Feishu Web/Desktop), Lexical (Facebook/Meta), CKEditor 5, TinyMCE, DingTalk Docs, Typora | Single-paste mixed text + inline images without browser `file://` sandbox failures |
| **`P5: NATIVE_DOC_RICH`** | macOS Apple apps: `com.apple.flat-rtfd` + `public.rtf` (`\pict`) + `public.html` (`data:image`) + plain text; Win/Linux/Word/WPS: `RTF` (`\pngblip`/`\jpegblip`) + `HTML` (`data:image`) + plain text | Microsoft Word, WPS Office, Apple Notes, Apple Pages, LibreOffice | Bidirectional cross-OS rich document fidelity (breaks macOS `flat-rtfd` lock-in; prevents Mac WPS attachment drop) |
| **`P6: SPLIT_OR_NATIVE_IM`** | (a) Optional native IM XML emitter on Windows (`WeChat_RichEdit_Format` / `QQ_Unicode_RichEdit_Format` with materialized local image paths); (b) Automatic sequential ordered paste (`Text -> Media/Files -> Text`) without accidental send; (c) Optional "Render as Long Image" fallback | WeChat, QQ/NTQQ, WeCom chat, Discord, Telegram, Slack, X/Twitter (Draft.js), Bilibili Dynamic/Column, and any **Text + Video/Audio/PDF** mix | Zero silent half-payload loss on inputs that structurally cannot parse inline HTML images or embedded media |

**Hard OS / Browser Boundaries (Explicitly Handled)**:
- Browsers forbid `https://` pages from reading `file://` image URLs in pasted HTML and forbid `navigator.clipboard.write()` from emitting `video/*`, `audio/*`, `application/pdf`, or OS file lists (Chrome extension routes file/media batches through the desktop Native Messaging host).
- No universal cross-OS clipboard format atomically embeds playable video/audio/PDF inline with text across IMs/browsers; mixed text + non-image media always routes through **`P6`** explicit/sequential paste.
- On Linux Wayland, NemessixPaste never eagerly probes unknown foreign custom MIME targets (such as Qt WeChat 4.0 private targets) to avoid `QWaylandDataOffer` pipe timeouts.

---

## 3. Granular Sub-Item Extraction & Save-As

A unified `SubItemExtractorRegistry` exposes every nested asset inside any clip (`PasteFiles`, `PasteImages`, `DirFileInfoTree`, `PasteRtf` / `com.apple.flat-rtfd`, `PasteHtml`, multi-representation `PasteCollection`, and `CompositePasteItem`) for individual **Copy**, **Save As…** (via `FileKit.openFileSaver`), **Save Selected / All to Folder…**, **Open/Reveal**, and **OCR → Split Words**:

- **`com.apple.flat-rtfd` (Pure Cross-Platform v3 Binary Parser & Writer)**:
  - Parses `"rtfd"` magic + reserved header + recursive `DirectoryBlock` (auto-detecting endianness for `version = 3`), `"."` directory stat table (`kind`: `0=file`, `1=dir`, `4=symlink`), and **both** inline leaf payloads (`w1 != 0x80000000`) and page-aligned large payloads (`w1 == 0x80000000`, `actualLen`, `paddingLen` — triggered for all embedded files `>= vm_page_size`, i.e., `>= 16 KiB` on Apple Silicon / `>= 4 KiB` on x86_64).
  - Orders attachments via `TXT.rtf` `{\NeXTGraphic <name>}` markers; rejects symlinks on extraction, enforces depth/entry/64 MiB bounds, and sanitizes filenames against path traversal.
- **Standard RTF (`{\pict ...}`)**:
  - Streaming brace state machine with `\shppict` vs `\nonshppict` duplicate suppression, hex + `\binN` binary decoding, `\pngblip`/`.png`, `\jpegblip`/`.jpg`, and `\dibitmapN` automatic 14-byte `BITMAPFILEHEADER` synthesis for `.bmp`.
- **HTML (`PasteHtml`)**:
  - Decodes RFC 2397 `data:` URIs (base64 & percent-encoded, magic-byte sniffing, 32 MiB cap), inline `<svg>` (`xmlns` normalized), safe local `file://` references (rejecting Windows UNC `\\host\share` to prevent SMB NTLM leaks), and lists remote `https://` images/links **without automatic background network fetching** (explicit user download only).

---

## 4. Smart Text Tokenization ("Big Bang" / 拆词)

Two-stage offline pipeline running in `crates/nemessix-core` (lazy-loaded, 0 ms app startup impact):

1. **Stage 1 — Span-Preserving Deterministic Entity Pre-Pass**:
   - Priority non-overlapping matchers lock URLs, POSIX/Windows paths, IPv4/IPv6 + ports/CIDR, UUIDs, MACs, hex colors, Git SHAs, emails, phone numbers, ISO dates/times, **OTP / verification codes** (near trigger cues such as `验证码|校验码|取件码|OTP|PIN|code`), tracking/order numbers, SemVer, currency amounts, `@mentions`, `#hashtags`, and code identifiers (`camelCase` / `snake_case` / `kebab-case`, with a non-destructive sub-split toggle).
2. **Stage 2 — POS-Aware CJK + English Segmentation**:
   - Prose gaps are segmented via `jieba-rs` (ICTCLAS POS) + `icu_segmenter` (JA/KO/TH/multi-script fallback) and mapped to **7 filterable UI chip groups**: Links/Paths, Numbers/OTP, English/Code, Nouns/Proper Nouns, Verbs, Modifiers, and Function Words/Punctuation (hideable).
3. **Interaction UX**:
   - Hosted inside the existing anchored `BubbleWindow` (`[Edit / Preview]` · `[Split Words]` · `[Attachments & Links (N)]`) so the fast recall shelf stays uncluttered.
   - Supports click toggle, drag-swipe range selection, Shift+Click range extend, Word/Char granularity toggle, POS/entity filter pills with 1-click "Select Matching", Smart Rejoin (verbatim original slice for contiguous selections; CJK/EN-aware spacing for discontinuous selections), and instant Paste / Copy / Save as Clip / Open URL actions.

---

## 5. Future Roadmap: Mobile Clients (Deferred — Not Active in v0.2)

Mobile clients (**iOS** and **Android**) are **deferred to future milestones** (`v0.4+` / `v1.0`) while desktop `v0.2`–`v0.3` ships first. However, the shared Rust core (`crates/nemessix-core`) is designed from Day 1 to satisfy mobile's hardest technical constraints so NemessixPaste avoids the poor "standalone app switching" UX of traditional mobile clipboard utilities:

- **iOS (100% Native SwiftUI/UIKit + `nemessix-core` via UniFFI over App Group WAL SQLite)**:
  - **Clipboard Shelf Keyboard Extension (`UIInputViewController`)**: 1-tap `insertText()` inside WeChat/Safari/Notes with zero paste-permission nag banner, staying well under iOS's **~48–60 MB Jetsam memory ceiling** (<20 MB RSS).
  - **Share Extension**: Stream text/images/videos/files from any app straight into the LAN mesh.
  - **Control Center `ControlWidget` + Action Button `AppIntent`**: Push/pull clipboard without leaving the active app.
  - **`UIPasteControl` + Universal Clipboard coexistence**.
- **Android (100% Native Jetpack Compose + `nemessix-core` via UniFFI)**:
  - **Clipboard Switcher IME (`InputMethodService`)**: Legally exempt from Android 10–16 background clipboard restrictions, supporting direct image insertion via `InputConnectionCompat.commitContent()`.
  - **Quick Settings `TileService` translucent sheet**, **`ACTION_PROCESS_TEXT` / `ACTION_SEND_MULTIPLE`** targets, and an optional opt-in **Floating Edge Shelf** respecting `EXTRA_IS_SENSITIVE`.

---

## 6. Cross-OS Collaboration & Verification Standard

To prevent duplicated implementations across macOS, Windows, and Linux engineering sessions:

- **Single Canonical Feature Branch** per milestone (`feat/v0.2-vnext-core-composite`).
- **Shared Core (`crates/nemessix-core/`, `:core`, `:shared`, shared Compose UI)** has one owner; OS-specific sessions own only their isolated platform layers (`platform/windows/**`, `WindowsPasteboardService.kt`; `platform/linux/**`, `LinuxPasteboardService.kt`, `X11ClipboardReader.kt`) plus native builds and real-app acceptance tests.
- **Empirical Clipboard Fixtures**: Real copy/paste captures collected via `scripts/clipboard-probe/` across macOS, Windows 11, and Debian 13 (WeChat, QQ, Feishu/Lark, DingTalk, Discord, Telegram, Chrome/Firefox/Safari, complex web editor testbeds, Word/WPS/LibreOffice, Apple Notes, Typora/Obsidian, VS Code) are checked in as sanitized golden fixtures driving unit, integration, and live UI acceptance suites.

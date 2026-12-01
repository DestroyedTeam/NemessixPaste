# Windows Release Acceptance — 2026-11-27

## 1. Executive Summary & Scope

This report records the end-to-end engineering closure, real-device GUI calibration, bug fixes, installer packaging, and live **RealWorldInteraction (`rwi-mcp` `0.4.0-m3a.7`)** acceptance verification for **NemessixPaste Windows** (`windows-x64` `PRODUCTION` distribution and standalone `.msi` installer).

- **Branch**: `codex/windows-acceptance` (branched from `origin/codex/mac-clipboard-reliability` @ `e7ae06c3bed3fa32a4d58c389cf4542ef93cbb91`, building on `22dc6b4c`)
- **Target Guest OS**: Windows 11 Pro Insider / ARM64 (`win11-vm`, `10.211.55.3`), Session 1 interactive desktop (`4096 × 2228` @ `192 DPI` / `200%` native display scale)
- **Live GUI Channel**: `rwi-mcp` `0.4.0-m3a.7` (`computer.targets`, `computer.discover`, `computer.bind_window`, `computer.bring_to_front`, `computer.snapshot`, `computer.click` single & native `click_count=2`, `computer.key_press`)
- **Daily Host Isolation**: Host macOS `/Volumes/ChatGPT/NemessixPaste` (`main`), running `/Applications/NemessixPaste.app` (Data Protection Keychain), `/Users/vincentadamnemessis/PycharmProjects/RWI-Windows-renewal-transaction`, and guest proxy services (`Mihomo Party`) remained completely untouched throughout testing.

---

## 2. Verified Build & Installer Artifacts

All Windows artifacts were compiled from the synced `codex/windows-acceptance` source tree using the pinned JetBrains Runtime (`jbrsdk-21.0.9-windows-x64-b1163.94`) and WiX Toolset (`3.14`), with `-PappEnv=PRODUCTION`.

| Artifact | Size (Bytes) | SHA-256 Digest |
| :--- | ---: | :--- |
| `NemessixPaste.exe` | `443,392` | `66879fee42357e675840a6d7a9ca245a0113bc60ba8ba893d950fa25fa1a03ff` |
| `app-desktop-0.0.1-ce34b51593ffc9885fdc847cf95a9e2.jar` | `9,784,924` | `314014ea0d5a3971f6e6a590bfcdf7dc40f1c821f8e9435551467100fa077766` |
| `NemessixPaste-0.0.1.msi` | `230,041,834` | `752b8b74132b960e1feaed8e160b39bd0288d9d7ef86945559832c254033eb9e` |

---

## 3. Code Changes & Real-Device Bug Fixes

1. **Unified Tile N Brand Chrome on Windows/Linux Management Titlebar (`MainWindow.kt`)**:
   - Added `RecallBrandMark(Modifier.size(20.dp))` to the start of the custom `46.dp` non-macOS `ManagementWindowTitlebar`, rendering the approved raster Tile N mark in Light/Dark modes and switching automatically to the negative-space vector Tile N cutout (`Canvas` with `PathOperation.Difference`) when Windows High Contrast is active.
   - Covered by `MainWindowTitlebarTest` (Light, Dark, High Contrast, and macOS `52.dp` layout preservation).
2. **Standalone Windows `.msi` Installer Configuration (`app/build.gradle.kts`)**:
   - Configured `nativeDistributions.windows` with `menu = true`, `menuGroup = "NemessixPaste"`, `shortcut = true`, `dirChooser = true`, `perUserInstall = true`, and stable `upgradeUuid = "8d3e4f9a-6b2c-51e7-9a40-3c8f1d7e2b65"`.
3. **Real-Device Bug Fix #1 — Spaced Install Paths in `WindowsAppStartUpService` (`DesktopAppStartUpService.kt`)**:
   - *Symptom*: Cold-starting from any directory containing spaces (such as `C:\Program Files\NemessixPaste` or `%LOCALAPPDATA%\NemessixPaste Acceptance\...`) failed to register `HKCU\Software\Microsoft\Windows\CurrentVersion\Run\NemessixPaste` (`reg.exe` exited with code `1`) because OpenJDK's Windows `ProcessImpl` re-wrapped the already-quoted `registryValue` (`"\"C:\...\NemessixPaste.exe\" --minimize"`) without escaping embedded quotes.
   - *Fix*: Replaced external `reg.exe` process spawning with direct JNA `Advapi32Util` (`registrySetStringValue`, `registryValueExists`, `registryDeleteValue`) against `WinReg.HKEY_CURRENT_USER` via injectable `WindowsRunRegistryStore`, while preserving legacy Run-value retirement and `MICROSOFT_STORE` disablement.
   - Covered by `WindowsAppStartUpServiceTest` (4 unit tests).
4. **Real-Device Bug Fix #2 — Live Runtime Reactivity for `enableAutoStartUp` (`NemessixPaste.kt`)**:
   - *Symptom*: Toggling `Launch at Startup` in `ManagementGeneralPane` or via `nemessixpaste-cli config set enableAutoStartUp true|false` updated `config.json` but did not invoke `AppStartUpService.followConfig()` until the next application restart.
   - *Fix*: Added a non-headless `configManager.config.map { it.enableAutoStartUp }.distinctUntilChanged().drop(1)` collector in `NemessixPaste.kt` so runtime Settings UI and CLI changes immediately synchronize OS login-item registration.
5. **Real-Device Bug Fix #3 — CLI Pairing vs. Modal Desktop `TrustDeviceDialog` Race (`CliPairingService.kt`)**:
   - *Symptom*: Initiating SPAKE2 v3 pairing via CLI (`/cli/pair/initiate`) while `MainWindow` was visible on screen caused `syncManager.updateSyncInfo(nearby)` to emit an `UNVERIFIED` runtime record into `NemessixPasteMainWindowContent`, which automatically mounted `PairingV3TrustDeviceDialog` and sent a second `PairingIntentV3` ~480 ms later—cancelling the CLI's in-flight v3 session on the acceptor (`PAIRING_CANCELLED`).
   - *Fix*: Called `syncManager.ignoreVerify(appInstanceId)` inside `CliPairingService.initiateLocked` before persisting/refreshing the peer and again immediately before resolving `PairingCredentialType.V3_PIN`, keeping CLI-initiated verification isolated from the desktop modal dialog while preserving explicit GUI verification (`syncManager.toVerify`).
   - Covered by `CliPairingServiceTest` (`initiate suppresses desktop TrustDeviceDialog before resolving v3 pairing`).
6. **Real-Device Bug Fix #4 — Windows Native Lossless `"PNG"` Clipboard Capture & Replay + Reverse-Order Paste Key Release (`WindowClipboard.kt`, `WindowsClipboardPayloads.kt`, `WindowsPasteboardService.kt`, `WindowsFocusUtils.kt`)**:
   - *Symptom (caught during macOS-to-Windows parity audit)*: Unlike macOS (`MacosNativeTransferable`), Windows previously captured and wrote images solely through AWT `CF_DIB`, discarding alpha transparency and altering original PNG bytes; `WindowsFocusUtils.paste` also released paste chord keys in press order rather than reverse order (primary key before modifier).
   - *Fix*: Added native registered `"PNG"` clipboard capture in `WindowClipboard.withFidelitySnapshot` (skipped when `CF_HDROP` is present so file icons are never misclassified as standalone images; capped at 64 MiB), repeatable `image/png` stream exposure in `WindowsFidelityTransferable` (suppressing lossy AWT `CF_DIB` alternates when native PNG is present), nonce-guarded native `"PNG"` overlay in `WindowClipboard.supplementFidelityFormats` / `WindowsPasteboardService`, and reverse-order key release in `WindowsFocusUtils.paste`.
   - Covered by `WindowsClipboardPayloadsTest` (including PNG signature validation and repeatable lossless `image/png` transfer reads).
7. **Zero-Cost Open-Source Digital Signing & Build Provenance Standard (`doc/en/OpenSourceSigningPolicy.md`, `scripts/preview-package.py`, `.github/workflows/build-preview.yml`)**:
   - Benchmarked against open-source desktop peers (`mihomo-party-org/clash-party` ships unsigned Windows/Linux installers with per-artifact `.sha256` checksums) and modern GitHub Sigstore/SLSA standards.
   - Documented NemessixPaste's zero-cost OSS signing policy across macOS (certificate-free ad-hoc deep signing + `xattr -cr` guidance + optional `-PmacSigningIdentity`), Windows (unsigned `.msi` / `.zip` with optional future SignPath Foundation OSS HSM signing once public), and Linux (`.tar.gz` / `.deb`).
   - Extended `scripts/preview-package.py` (`--installer <path>`) and `.github/workflows/build-preview.yml` to build Windows `.msi`, emit per-artifact `.sha256` + consolidated `SHA256SUMS-<tag>-<target>.txt` + `BUILD-INFO.json` manifest, and generate GitHub Artifact Build Provenance Attestations (`actions/attest-build-provenance@v2`).

---

## 4. Genuine RWI (`rwi-mcp`) Acceptance Matrix

### 4.1 Window Chrome, Rounded Corners, Themes, Brand Surfaces & High-DPI

| Area | Verification Method & Live Observations | Result |
| :--- | :--- | :---: |
| **DWM Native Rounded Corners (`DWMWCP_ROUND`)** | Inspected `SearchWindow` (`NemessixPaste Search`), `MainWindow` (`NemessixPaste`), and `BubbleWindow` (`NemessixPaste Editor`) via RWI `computer.snapshot` + corner crops at `200%` (`192 DPI`). All three windows exhibit smooth `8.dp` DWM rounded corners, opaque themed surfaces, and zero rectangular corner bleed or Skia blanking. | **PASS** |
| **Light, Dark & Windows High Contrast Themes** | Verified `MainWindow` and `SearchWindow` across Light, Dark, and live Windows High Contrast (`SPI_SETHIGHCONTRAST` `HCF_HIGHCONTRASTON` `Desert` scheme), then restored normal Light theme cleanly. High Contrast rendered crisp negative-space vector Tile N marks in both `MainWindow` (`20.dp`) and `SearchWindow` (`28.dp` in `32.dp` slot). | **PASS** |
| **Unified Tile N Brand Surfaces** | Verified unified blue Tile N icon across: (1) Windows 11 Taskbar button, (2) System Tray overflow icon (`NemessixPaste`), (3) `MainWindow` custom `46.dp` titlebar, (4) `About NemessixPaste` hero card, (5) `SearchWindow` WIDE header, and (6) MSI-installed Desktop & Start Menu `.lnk` shortcuts. | **PASS** |
| **High-DPI Scaling (`200%` Native + `250%` / `2.5x`)** | Verified native `192 DPI` (`200%`) plus `250%` (`2.5x`) UI density (`MainWindow` `2900 × 1900`, `SearchWindow` `4095 × 830`) via RWI snapshots: crisp typography and icons, zero text truncation, and intact sidebar/card geometry. | **PASS** |
| **Bounded Memory & G1GC Configuration** | Audited packaged `NemessixPaste.cfg` (`-Xmx512m`, `-XX:+UseG1GC`, `-XX:G1PeriodicGCInterval=60000`, `-XX:+G1PeriodicGCInvokesConcurrent`, `-XX:MaxGCPauseMillis=50`) and live process working set (`WorkingSetSize = 382,599,168` bytes / `364.9 MiB` after full theme/DPI/paste workloads). | **PASS** |

### 4.2 Recall, Multi-Select, Context Menu & Target-Window Paste Readback

| Scenario | Target Application & Readback Evidence | Result |
| :--- | :--- | :---: |
| **Global Recall (`Win+Shift+Space`) & `Esc` Focus Restore** | Recalled `SearchWindow` over `Notepad.exe`, pressed `Esc`, and verified immediate shelf dismissal with foreground `HWND` restored to `Notepad.exe` (`escRestored=True`). | **PASS** |
| **`Shift+Click` Multi-Select + Multi-Item Paste** | Selected Card 1 and `Shift+Click`ed Card 2; RWI snapshot confirmed dual blue borders, dual checkmarks, and header badge `2 / 9 · Text`. Pressed `Enter` with `WaitShelfHidden` completion barrier; Notepad file readback matched `'SHIFT_MULTI_FIRST_8801\r\nSHIFT_MULTI_SECOND_8802\r\n'` byte-for-byte with zero stuck `VK_SHIFT` state (`shiftStuck=False`, `shiftStuckAfter=False`). | **PASS** |
| **RWI Native Double-Click (`click_count=2`)** | Bound `SearchWindow` in RWI and executed `computer.click` (`click_count=2`) directly on Card 3; shelf dismissed and pasted `'RWI_DBLCLICK_CARD3_7703\r\n'` into `Notepad.exe`. | **PASS** |
| **`Ctrl+1..9` Quick Paste & Plain-Text Fidelity** | Triggered `Ctrl+4` inside `SearchWindow` and verified exact byte preservation of leading spaces, tabs, `CRLF`, CJK characters, Emoji, and trailing spaces (`'  INDENT_TAB\tLINE1\r\n中文段落 Emoji 🚀✨  \r\n'`). | **PASS** |
| **HTML (`CF_HTML`) Rich Paste + `Paste Plain Text` + URL Dedup** | In Microsoft Edge (`contenteditable` target), `→` + `Enter` preserved `<b>HTML_BOLD_91</b>`, `<i>HTML_ITALIC_92</i>`, and `<code>HTML_CODE_93</code>` (`B=true|I=true|C=true`); context menu `Paste Plain Text` stripped all HTML tags inside the same rich editor; URL `https://nemessix.example.invalid/docs?a=1&b=two%20words#sec` pasted intact with `URL_HISTORY_COUNT=1` (zero async metadata duplicate). | **PASS** |
| **RTF Formatting & Pixel-Exact RGBA Image** | Pasted RTF (`\b RTF_BOLD_TOKEN\b0  and \i RTF_ITALIC_TOKEN\i0`) and a `64 × 48` RGBA PNG pattern into a WinForms `RichTextBox`: readback verified `rtfBold=True`, `rtfItalic=True`, embedded `\pict` image (`rtbHasPict=True`), and `imgPixelExact=True`. | **PASS** |
| **File Explorer `CF_HDROP` Multi-File Recall & Paste** | Copied two files (`测试文档 Alpha 01.txt` and `Binary Payload 02.bin`, including spaces and Chinese characters) from `C:\Temp\np-files-src`, navigated Explorer to `C:\Temp\np-files-dst`, recalled and pasted via `SearchWindow`: both files arrived with exact SHA-256 digests (`7ecc116eca...`, `5b8d1e559b...`) and zero Desktop file leakage (`leakedDesktop=False`). | **PASS** |
| **`BubbleWindow` (`Edit`)** | Opened `Edit` from `SearchWindow` right-click context menu on `BUBBLE_EDIT_SOURCE_4401`; verified `NemessixPaste Editor` (`960 × 720` @ `200%`) via RWI with opaque `DWMWCP_ROUND` chrome and populated editor buffer. | **PASS** |
| **`enableAutoStartUp` Registry Lifecycle** | Verified cold-start registration (`"C:\Users\...\NemessixPaste Acceptance\...\NemessixPaste.exe" --minimize` in `HKCU\...\Run`), live runtime disable (`off=[]`), live runtime re-enable (`on=[...]`), and clean removal (`cleanup=[]`). | **PASS** |

### 4.3 Isolated Mac ↔ Windows SPAKE2 v3 Pairing & Bidirectional E2EE Sync

- Started an isolated headless macOS QA instance (`appInstanceId = 2822F25B-2778-46E6-AEF3-A6556FCDDA6A`, custom `NEMESSIXPASTE_USER_DATA_DIR`, bound to `bridge100` `10.211.55.2` with `enableEncryptSync = true`).
- Windows mDNS discovered the isolated Mac peer on `attempt=0` (`/cli/pair/nearby?refresh=true` -> `credentialType: "V3_PIN"`).
- Executed full SPAKE2 v3 handshake (`POST /cli/pair/initiate` -> 6-digit PIN from Mac `token --wait` -> `POST /cli/pair/submit` -> `200 OK`, `paired: true`, `peerFingerprint: "4eacde93"`).
- Both peers converged to `SyncState.CONNECTED` (`connectState: 0`); RWI captured Windows `MainWindow -> Devices` showing `VincentAdamNemessis's MacBook Pro` as `Macos · In Sync`.
- Verified E2EE clipboard sync in both directions (`Mac -> Windows` delivered `MAC_TO_WIN_E2EE_同步_🔐_2026\r\nSecondLine_OK` with `remote = true`; `Windows -> Mac` delivered remote clip with `remote = true`), then tore down the isolated Mac QA home and temporary `np-mac-qa-sync` keychain item cleanly.

### 4.4 Standalone `.msi` Setup Wizard RWI Lifecycle

- Launched `NemessixPaste-0.0.1.msi` at Medium Integrity Level via `explorer.exe` (matching standard user double-click behavior without elevation/UIPI blocking).
- Bound `NemessixPaste Setup` (`MsiDialogCloseClass`) in RWI, captured each wizard step (`Welcome`, `Destination Folder` with `Change...` defaulting to `%LOCALAPPDATA%\NemessixPaste\`, and `Ready to install`), and clicked `Next` -> `Next` -> `Install` via RWI `computer.click`.
- Verified post-install state:
  - Desktop shortcut `%USERPROFILE%\Desktop\NemessixPaste.lnk` -> `%LOCALAPPDATA%\NemessixPaste\NemessixPaste.exe` (visible on Desktop with Tile N icon in RWI capture).
  - Start Menu shortcut `%APPDATA%\Microsoft\Windows\Start Menu\Programs\NemessixPaste\NemessixPaste.lnk`.
  - Registry `Uninstall\{F9801216-F152-33FA-850A-1ABBF3A9CCE6}` (`DisplayName = NemessixPaste`, `DisplayVersion = 0.0.1`).
  - Launched installed `NemessixPaste.exe` under an isolated QA home and verified `nemessixpaste-cli.exe --json --no-start status` (`running: true`, `pasteboardListening: true`).
- Executed clean uninstallation (`msiexec /x ... /qn` -> `ExitCode = 0`): verified Desktop shortcut, Start Menu folder, and `%LOCALAPPDATA%\NemessixPaste` were completely removed while the pre-existing `NemessixPaste (Preview).lnk` remained byte-for-byte intact (`SHA-256 = 3adc7f3a6bd4c29643c9ef4ef7978a70099df1c1709ec8da7100acd4bf145f69`).

### 4.5 Mac-Issues-on-Windows Real-Device Parity Matrix (All Historical macOS Bug Classes)

Every historical macOS clipboard/UI/sync regression tracked in `doc/zh/ClipboardReliability-20261019.md` and `codex/mac-clipboard-reliability` was audited and explicitly verified live on `win11-vm` via RWI (`0.4.0-m3a.7`) against the updated `app-desktop-0.0.1-ce34b51593ffc9885fdc847cf95a9e2.jar` build:

| Historical macOS Bug Class | Live Windows 11 Verification & Evidence | Result |
| :--- | :--- | :---: |
| **1. Transparent RGBA PNG Fidelity & Double-Read at HiDPI** | Seeded a `128 × 128` RGBA PNG (`a0=0`, `a1=128`, `a2=255`, `10,111` bytes, `SHA-256 = 388a000ac58d4365670b34612c11bf47f901e51a069aebe4bfa71bd7e846fb96`) at `200%` DPI, overwrote the clipboard, and replayed it twice consecutively via `/cli/paste/{id}/copy`. Both rounds returned exact `bytes=10111`, identical SHA-256, `128 × 128`, and exact alpha channels (`a0=0`, `a1=128`, `a2=255`). | **PASS** |
| **2. Full-Payload Dedup (`> 6.5s`) + Non-Merge on Different Alternates + URL Dedup** | After sleeping `6.5s` (`> 5s` image dedup window), re-copying identical UTF-8 text (`WIN_DEDUP_TEXT_6S_中文_🔍`), PNG, and URL reused existing IDs (`text_dedup_count=1`, `text_id_preserved=True`, `text_time_moved_forward=True`, `png_id_preserved=True`, `png_readable_after_dedup=True`, `url_dedup_count=1`). Copying the same PNG paired with distinct text alternates (`ALT_TEXT_ALPHA`, `ALT_TEXT_BETA`) created separate entries (`same_png_diff_html_not_merged_count=3`). | **PASS** |
| **3. UTF-8 Chinese/Emoji `CF_HTML` (Zero NUL) & Plain-Text Fallback** | Seeded native UTF-8 `CF_HTML` (`<b>中文加粗_99</b> <i>🚀斜体_88</i> <code>\tval = 1  </code>`), replayed richly and read raw Win32 `"HTML Format"` (`cf_html_has_null=False`, UTF-8 tags intact), then RWI double-clicked Card 2 into plain-text-only `Notepad.exe` (`中文加粗_99 🚀斜体_88 \tval = 1  `). | **PASS** |
| **4. Non-First Link Item RWI Native Double-Click** | Seeded `https://nemessix.example.invalid/dblclick?k=a%20b+c#anchor` at Card 2 behind a sentinel and executed RWI `computer.click` (`click_count=2`): pasted intact into `Notepad.exe` with query string, `%20`, `+`, and `#anchor` preserved. | **PASS** |
| **5. Double-Read RTF Stream Exhaustion** | Copied RTF (`\b PARITY_RTF_BOLD_1`, `\i PARITY_RTF_ITALIC_2`), overwrote clipboard with a plain sentinel before each round, and pasted twice into WinForms `RichTextBox`: `RTF_DOUBLE pass1=True pass2=True`. | **PASS** |
| **6. Special-Character `CF_HDROP` Multi-File Recall & Paste** | Copied `测试 #1 + literal%20file 🚀.txt` and `Sub Space & Copy (2).bin` via `CF_HDROP` and recalled/pasted into File Explorer: `f1Match=True f2Match=True leakedDesktop=False`. | **PASS** |
| **7. `Shift`-Released-Outside Selection Reset & Zero Stuck Keys** | Held `VK_LSHIFT`, clicked Card 1 & Card 2, dismissed shelf with `Esc` while Shift remained held, released Shift outside, reopened shelf, and plain-clicked Card 3. RWI snapshot visually confirmed single selection on Card 3 (`3 / 26 · Rich Text`, single blue border/check) and `GetAsyncKeyState` confirmed `shift=False ctrl=False win=False v=False`. | **PASS** |
| **8. Real Windows GUI Clipboard UTF-8/Emoji ↔ Mac E2EE Sync, `> 6.5s` Re-Copy Re-Sync & Restart Persistence** | Verified exact byte-for-byte UTF-8 + `CRLF` + tab + trailing spaces in both directions (`WIN_TO_MAC_GUI_E2EE_中文回传_🚀_2026\r\n第二行\tTab  ` via real Win32 GUI clipboard -> Mac; `MAC_TO_WIN_E2EE_双向验证_🔐_2026\r\nSecondLine\tOK  ` Mac -> Windows), verified `> 6.5s` re-copy on Windows re-synced to the top of Mac history (`RECOPY_6S_RESYNC_TO_MAC=True`), and verified history count (`8 -> 8`), paired device count (`1 -> 1`), UTF-8 entry, and exact SHA-256 PNG asset replay survived process termination and restart (`persisted_ok=True`). | **PASS** |

---

## 5. Automated Verification Gates

> **CI runner font coverage (2026-11-28).** The Linux `app-build` gate first failed on
> `MacShelfPasteChoiceTest` at 200% text scale with `hasVisualOverflow`. The cause was the
> runner, not the UI: a bare `ubuntu-latest` image carries no CJK face, so every Han
> character laid out as `.notdef` and the zh/zh_hant confirm label became one unbreakable
> run instead of a wrapping string. Both CI workflows now install `fonts-noto-cjk`,
> matching the CJK coverage that Windows 11, macOS and mainstream Linux desktops already
> ship, so the assertion measures layout rather than font availability.

- **macOS Host Gates (`codex/windows-acceptance`)**:
  - `./gradlew ktlintFormat ktlintCheck` — **PASS**
  - `./gradlew :core:desktopTest :shared:desktopTest :app:desktopTest :app:createDistributable -PappEnv=PRODUCTION --no-daemon` — **PASS**
  - `python3 scripts/check-product-identity.py` — **PASS**
  - `bash .github/scripts/check-fork-release-isolation.sh` — **PASS**
  - `python3 -m unittest discover -s scripts/tests` (`30/30` tests) — **PASS**
- **Windows 11 VM Gates (`win11-vm`)**:
  - `.\gradlew.bat ktlintCheck :app:desktopTest --tests "com.destroyedteam.nemessixpaste.app.Windows*" --tests "com.destroyedteam.nemessixpaste.platform.windows.*" --tests "com.destroyedteam.nemessixpaste.ui.MainWindowTitlebarTest" --tests "com.destroyedteam.nemessixpaste.ui.base.RecallBrandMarkTest" --tests "com.destroyedteam.nemessixpaste.cli.CliPairingServiceTest" :app:createDistributable :app:packageMsi -PappEnv=PRODUCTION --no-daemon` — **PASS**
  - `python.exe -m unittest discover -s scripts\tests` (`30/30` tests) — **PASS**
  - `python.exe scripts\preview-package.py verify --target windows-x64` — **PASS**
  - `python.exe scripts\preview-package.py smoke --target windows-x64` (`readySeconds: 6.547`, `rawTextCases: ["lf", "crlf", "mixed"]`, `rawTextRoundTrip: true`, `passed: true`) — **PASS**

---

## 6. Environment Boundaries & Known Constraints

1. **Architecture Emulation Scope (`windows-x64` vs. `windows-arm64`)**: `windows-x64` binaries (`NemessixPaste.exe`, bundled x64 JBR 21, JNA/OpenSSL natives, and `nemessixpaste-cli.exe`) were built and accepted on Windows 11 ARM64 (`win11-vm`) under Microsoft's x64 emulation layer. Native `windows-arm64` packaging is currently blocked by upstream toolchain/dependency gaps (`cli/build.gradle.kts` relies on Kotlin/Native `mingwX64()` as Kotlin/Native does not provide a `mingwArm64` target, `app/openssl.yaml` does not ship `windows-arm64` `libcrypto`, and `gradle/libs.versions.toml` / `conveyor.conf` define `windows-x64` desktop natives only). Bare-metal physical `x64` hardware and Windows 10 (`DWMWCP_ROUND` graceful fallback on pre-22000 builds) remain outside this VM's hardware/OS boundary.
2. **Parallels Display Scaling Boundary**: On this Parallels Desktop guest (`Win8DpiScaling = 1`), live OS-wide DPI changes require a Windows sign-out/sign-in cycle (which would terminate Session-1 `rwi-agent.exe`); `200%` (`192 DPI`) was verified natively at the OS level and `250%` (`2.5x`) was verified in Session 1 via JVM/Skiko UI scale (`-Dsun.java2d.uiScale=2.5`).
3. **Open-Source Digital Signing Policy**: Following the zero-cost open-source desktop standard documented in [OpenSourceSigningPolicy.md](OpenSourceSigningPolicy.md) (benchmarked against `mihomo-party-org/clash-party`), Windows `.msi` and `.zip` releases are intentionally unsigned (`Publisher = Unknown`) and verified via per-artifact `.sha256` files, consolidated `SHA256SUMS-<tag>-<target>.txt`, `BUILD-INFO.json`, and GitHub Artifact Build Provenance Attestations (`actions/attest-build-provenance`). Free OSS Authenticode signing via SignPath Foundation can be layered in once the repository is public.

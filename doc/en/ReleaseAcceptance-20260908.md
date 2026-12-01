# Release acceptance work log — 2026-09-08

## Status and scope

**In progress; not a release approval.** This supplements, rather than rewrites,
[the GNOME companion trial](GnomeCompanionTrial-20260908.md). The user authorized
reboot, lock and test-session changes on the Debian and Windows VMs, with no work
to save. The VMs remain on the previously confirmed built-in display. The daily
macOS installation has not been stopped or replaced in this acceptance pass.

Runtime source under test: `ff43fffc92eb5b15737fc665a8376d240fc8527b`, branch
`codex/fix-platform-input`. Private draft PR #14 still targets `main`; it is not
merged. No tag, release or claim of multi-platform version parity is made here.

The user's confirmed [release packaging requirements](../zh/ReleasePackagingPolicy.md)
apply **after the current product acceptance is complete**: separate-architecture
macOS DMGs, standard Windows `setup.exe` installers (no user-facing CMD launcher
or portable ZIP), and Linux distro/desktop-appropriate packages, including
distinct Debian + GNOME and generic Debian-family DEBs. This records future
requirements only, not a build/release trigger or installer acceptance. Final
installers must still receive their own installation/upgrade/permission checks
before publication.

## Build identity is not interchangeable

| Target | Observed artifact | Meaning |
| --- | --- | --- |
| Debian 13 arm64, GNOME 48.7 / Mutter 16, Wayland | JAR SHA-256 `f596e3ed5f11ad588f026303ce5fcdcd8cac1fd01780ded2a2152056e9a38be9` | Current companion trial; base `1334d761` plus the recorded delta committed as `ff43fffc`. Rebooted application PID 1480. |
| Windows 11 VM | Candidate `eca1ee06`, JAR SHA-256 `d7c8c47cb996f714bfa4e7c6e94c0d6ec4938e61596b75e5a33404affbc0b4ab` | Previous Tile N trial, not a fresh `ff43fffc` Windows package. Restart smoke cannot establish current-source release parity. |
| macOS daily installation | JAR SHA-256 `5675121006d3ce31ac9186ef2ba75c6a63d633ff7b3489678c611cad265a2957`; CDHash `f3e8df77465fd567418b78f246b6b577e245a4bc` | Previously accepted build; not the new Tile N candidate. |
| macOS current build, not installed | JAR SHA-256 `fb8b1213f1085b356d43ad3ca374ae0c6f83b231418c17f19ea643d6fe15ca20`; CDHash `fbe98e8380eeb8bb3e53d30cf68cba4c6e0fe028` | Current production package and isolated installer verification only. |

Both inspected Mac bundles retain the intended `0.0.1` / build `2` identity and
`com.destroyedteam.nemessixpaste` bundle ID. Equal display versions do **not** mean
equal runtime code. The locally ad-hoc-signed candidate is not notarized or a
publicly signed release.

## Completed in this pass

| Check | Result | Evidence boundary |
| --- | --- | --- |
| Full JVM desktop regression and integration-enabled test run, plus ktlint | 2,158 tests across 248 suites; 0 failures, 0 errors, **22 skips** | macOS-host tests, not native Windows/Linux UI acceptance |
| Native Mac URL snapshot tests freshly compiled with current `MacosApi.swift` | **50 assertions passed**, unique private pasteboard | General clipboard untouched; no visual/permission verdict |
| GNOME extension policy regression | **16 tests passed**, no skips/failures | Deterministic policy tests, not compositor-wide malicious-peer stress |
| Product identity and fork-release isolation checks | Passed | Static/package boundary only |
| Mac production packaging, package verifier, installer `--verify-only` | Passed | Includes isolated signature, launch-agent lifecycle, relocation/replacement and rollback checks; no daily app replacement |
| Debian actual system reboot | Passed boot transition and app/extension recovery | Boot ID changed from `1cd9a967-07bb-4a07-a83a-2d3e8a6db8b1` to `00afe087-04e7-4058-b6b7-b120b4e448fc`; session 2; companion ACTIVE, opt-in marker retained |
| Debian reboot → external Firefox → hotkey → immediate right/left selection → Enter | Passed first paste | Actual virtual keyboard input, browser paste event, field value and application delivery log correlated |
| Debian lock-screen disclosure check | Locked session remained on greeter; history not exposed by the hotkey | Actual `LockedHint=yes` plus observed screen; not an exhaustive security proof |
| Debian unlock → external Firefox → hotkey → Enter | Passed first post-unlock paste | Existing process and companion, no new RemoteDesktop consent or sharing indicator |
| Debian Esc exit restores external focus | Passed focused case | After Esc, a single synthetic character went into the original Firefox target without a mouse click; undone afterwards |

The 22 skipped tests remain skipped: WindowsNativePasteboard 7,
MacosWindowFocusApi 3, GioPortalIntegration 2, JvmLazyClipboard 8,
WindowsCliEndpointTrust 1 and WindowDapiHelper 1. Compilation emitted existing
Swift deprecation warnings; those are not hidden as a warning-free build.

### Byte-for-byte paste evidence

A loopback-only Firefox fixture exercised real Ctrl+C, Tab, the configured
Shift+Alt+V global hotkey, history selection and Enter. It did not invoke the
extension's paste RPC directly, synthesize browser paste events or assign the
target value. The fixture records only result metadata and SHA-256 values, not
clipboard payloads. Native logs identify `gnome-companion` as the delivery backend.

The 151-byte synthetic payload includes leading spaces, a tab, an empty line,
trailing spaces, Chinese text, an emoji and literal/encoded URL delimiters.
Expected, paste-event and final target hashes are all:

`2cfc63f1be0bb73cdc48692abc0f2338572f099c64bed6551619d23c0635a839`

| Phase | Local time (+08:00) | Browser paste count | Field match | Focus |
| --- | --- | --- | --- | --- |
| Post-reboot | 11:54:58.456849 | 1 | Exact | `target` |
| Post-lock/unlock, cleared target | 12:02:56.521593 | 2, cumulative; first in this phase | Exact | `target` |

The browser had no RemoteDesktop prompt and no orange sharing indicator in the
observed states. This proves these two GNOME/Firefox plain-text cases, not image,
file, HTML, terminal, every Linux desktop or all URL target types.

During the unlock operation, the visible target changed before the credential
sequence was fully accounted for. The disposable input was cleared without
copying it. **Do not count the automated unlock mechanism as a validated case**
or store its text. The independently observed locked/unlocked states and later
paste outcome remain recorded separately.

## Automation transport issue — not a product failure

The user reports: “我用触控板或者鼠标都可以正常点击的”. Native Parallels menu
actions worked, while two CUA-generated guest clicks during a bounded 25-second
probe produced zero press/release or movement events on both guest virtual mouse
devices. The probe recorded no keyboard input or coordinates and did not grab or
inject input. This narrows the failure to the automation-to-VM path; it does not
establish an internal Parallels root cause or a NemessixPaste mouse defect.

The Debian Dock Helper's bundle ID had also changed; the old app mention no
longer resolved. Rebinding the current helper timed out. Binding the actual
Parallels application still allowed screenshots and native menus, but did not
restore guest pointer delivery. These attempts are not counted as product tests.

The usable alternative is Parallels' native `prlctl send-key-event` virtual
keyboard interface. The installed CLI advertises it, and its key codes were
checked against [Parallels' maintained Packer implementation](https://github.com/Parallels/packer-plugin-parallels/blob/main/builder/parallels/common/scancode_to_keycode.go).
[Parallels documents this supported automation interface](https://kb.parallels.com/en/130091).
The agent used it for the actual guest keyboard path and inspected the resulting
UI with CUA. This is not macOS event injection, a RemoteDesktop session, a bypass
of the clipboard application, or a repair of CUA mouse delivery.

## Windows reboot observations

### Later transport-only retest after the PD 27 upgrade

At the user's request, the input path was retested around 14:35–14:42 +08:00.
The host CLI reported **Parallels 27.0.0 (58597)**, and both Debian and Windows
reported **Parallels Tools 27.0.0.58597**. This replaces the earlier PD 20.4.2
environment only for the following observations; it does not retrospectively
change the earlier product acceptance evidence.

The CUA session was reset and the actual Parallels application rebound. The new
Debian Dock Helper still timed out, while the main application exposed the
current VM windows, native menus and screenshots. Intervening state-change
guard errors were refreshed before subsequent actions, not counted as guest
input attempts.

| Operation | CUA host-to-guest path | PD native virtual keyboard control |
| --- | --- | --- |
| Debian Activities click | Two completed coordinate clicks did not open Activities; the bounded mouse-only probe counted zero events on both virtual mouse devices | Not a mouse-control test |
| Debian history hotkey | No visible history window | Shift+Alt+V visibly opened history at 14:37:00 |
| Debian Right | Selection remained at item 1 | Selection visibly moved to item 2 at 14:37:35 |
| Debian Esc | History remained visible | History visibly closed at 14:38:28 |
| Windows Start-button click | CUA returned `windowNotFoundAtPosition((616.0, 1998.0))` | Not a mouse-control test |
| Windows Ctrl+Esc / Esc | Start menu did not open / then did not close | Menu visibly opened at 14:40:16 and closed at 14:41:05 |

The Debian probe was read-only, lasted 30 seconds and observed only mouse
devices, not keyboard input or payloads. Results are saved as
`mouse-counter-pd27.json`; version evidence is in `pd27-environment.json` and
native keyboard action timestamps are appended to `vm-input-actions.jsonl`.
Screenshots were inspected through CUA, not promoted to authoritative release
captures or attached with private clipboard previews.

**Result:** upgrading the host and guest tools did not restore the tested CUA
guest input path. Native PD keyboard input plus screenshot verification remains
usable in both VMs. The Windows coordinate-location error and Debian zero-event
probe are automation evidence, not proof of a NemessixPaste input defect or of a
specific internal PD root cause. No product build, RemoteDesktop consent,
shared-clipboard/network setting, daily Mac installation or signing identity was
changed for this retest. Pointer-dependent release cases remain pending.

### Earlier reboot and paste-test observations

Windows boot time changed from 2026-09-07T19:35:26.143274+08:00 to
2026-09-08T11:15:20.424351+08:00. The interactive desktop was logged in, but the
application was not running. A stale CLI endpoint file still pointed to the old
PID; the file's existence was correctly **not** treated as readiness.

The existing QA wrapper was explicitly restarted in user session 1. Native
process evidence then showed launcher PID 12284 → child PID 10172, with the CLI
endpoint pointing to 10172. The two processes form a parent/child chain, not
evidence of two independent application instances. This is an explicit restart,
**not an autostart pass**; startup preference/registration still needs checking.

An Edge fixture was staged with matching guest/host file SHA-256
`b2fad8d5dee4d532ca941e439fbefaf440679e39ab4bf326ff3b21412aa95f3b`.
The first Ctrl+C → Tab → configured Shift+Win+Space sequence visibly opened
history with the synthetic item selected. However, a subsequent **observer**
PowerShell clipboard probe changed focus at 12:27:59.982 before the Enter step.
That sequence is invalid as a product paste test and is not recorded as a
product regression. The read-only probe did show the source clipboard already
contained seven CRLFs (160 UTF-8 bytes, hash
`4694c6a6e0864b2940f3206faa789f6b6e22015e165c9aad48c472338dbe2337`).
Do not mistake native Windows clipboard line endings for stripping by the app.

A repeat at 12:30:04 logged a gained/foreground search window, while CUA did not
show the shelf. This mismatch between runtime events and visual observation is
unresolved; human observation was requested before classifying it. **Windows
post-reboot actual paste remains unaccepted in this pass.** Keep guest process
probes outside foreground-sensitive input sequences.

Two oversized native guest-command payloads stalled before creating the fixture;
the owned pending requests were terminated. A bounded, chunked transfer succeeded
and verified the file hash before launching Edge. These are fixture transport
failures, not application installation or clipboard failures.

## Remaining product acceptance work

- Rebuild/install the exact current candidate on Windows and run its native
  clipboard/CLI tests, lock/unlock, keyboard and pointer cases, tray states, and
  actual paste destinations. Keep previous-build observations separate.
- Resolve the new Mac candidate's normal install/Keychain interaction and then
  test its actual new tray artwork, menu states, permissions and lifecycle.
  Do not reset TCC or invent a signing identity to get a green result.
- Debian: repeat double-click/context-menu cases after restoring pointer
  automation or with explicit human outcomes, exercise terminal Ctrl+Shift+V,
  formatted/image/file payloads, and multi-device reconnect after reboot.
- Bind typography, contrast, scaling, theme, keyboard-accessibility semantics,
  focus and performance evidence to each exact native package and required
  surface/state. The preliminary read-only AT-SPI inventory did not expose the
  NemessixPaste application; it is not an accessibility pass.
- Complete the fresh candidate/asset matrix, independent review and final
  human acceptance. Neither one passing paste nor historic feedback covers it.

## UIOS toolchain block — separate from the above tests

Installed UIOS: `0.8.0+codex.20260905143819`. Current source inspection confirms
that a release-authoritative target-OS capture broker is **not shipped**:
`scripts/fidelity.py` sets release authority false and emits an unsupported-broker
error. Merely adding a trust-root file or more screenshots cannot implement that
missing authority. No fake trust root, signed receipt, threshold change, contract
rewrite or manually green verdict has been created.

Recomputed `ui_os.py release-check` still reports four blockers:

1. Evidence revision `d30a0735` is stale against runtime source `ff43fffc`.
2. Recomputed release-authoritative fidelity capture is required.
3. Computed fidelity readiness is not release eligible.
4. The frozen `implementation_only` capability stage cannot authorize release.

`ui_os.py report` reports contract/direction/package/handoff/implementation
authorization ready, but implementation binding, parity, release-authoritative
capture, independent fidelity verification and formal human receipt absent.
Its nine target accessibility/native/performance obligations remain unresolved.
The formal machine/AI/human/release states remain
**pending / pending / pending / blocked**. This does not erase the user's earlier
scoped GNOME functional acceptance, nor does that acceptance waive these gates.

## Evidence handling

Local machine evidence is under
`build/verification/release-acceptance-20260908/`: build/test logs and counts,
bundle identities, sanitized runtime events, boot/session records, input actions,
mouse counters and browser-result hashes. A file hash manifest accompanies it.
The synthetic fixtures use only reserved example URLs. Private clipboard
screenshots, credentials, auth tokens and user-data backups are not attached to
the repository, PR or release. Test fixtures are temporary and loopback-only.

This document and local evidence are a work log, not a UIOS authority receipt,
release claim, or a silent expansion from Debian/GNOME 48 to all Linux desktops.

## Native input positive control and alternative-backend research

On 2026-09-08, a fresh native Computer Use coordinate click opened Calculator's
mode menu on macOS, and Escape closed it without altering its existing contents.
The same native control session still could not open Debian Activities through
the PD guest surface (two clicks, including after activation); Windows Start
returned `windowNotFoundAtPosition((616.0, 1998.0))`. Direct selection of the
user-mentioned helper applications separately returned a Debian timeout and
Windows `noWindowsAvailable`. The PD host menu remained usable.

This supports replacing the input backend for this specific PD acceptance
environment, not a blanket claim that native Computer Use or every PD setup is
unsupported. The exact internal failure mechanism remains unproven.

The initial source-based [alternative-backend research](../zh/DesktopAutomationAlternatives-20260908.md)
considered guest-side Windows-MCP and computer-use-linux, rather than another
host driver. It records telemetry/clipboard-test contamination,
ARM64 dependency checks, Wayland input prerequisites, and a consent-boundary
concern in a separate GNOME-only candidate. Those per-OS candidates were not
installed or run, and their source claims do not count as runtime acceptance.

### Unified MCP follow-up (test infrastructure only)

The user requested a single Mac-controlled cross-platform workflow. A temporary
CrossMacro 1.4.0 trial used verified ARM64 release binaries and the same MCP
client for both guests. Windows and Debian returned the same 61-tool interface
over a PD/PowerShell stdio bridge and the existing SSH channel respectively.

Windows screenshot acquisition and an observable Start-click / Escape-close
sequence passed in one MCP process. A per-child-process DPI compatibility setting
was necessary at 200% scaling. The bridge itself still introduces a foreground
console at launch; it is not a finished, focus-neutral automation integration.
Debian protocol connectivity passed, but its Wayland input backend is unavailable
without additional permissions. No uinput ACL, input group, system service or
RemoteDesktop permission was changed. Linux actual screenshot/input acceptance,
lock/session recovery and product end-to-end tests remain outstanding.

This is a bounded automation-backend PoC, not NemessixPaste acceptance or a UIOS
release-authoritative capture. No formal gate was cleared by these results, and
no permanent MCP plugin, listener or startup registration was installed.


## 2026-09-08 evening — installed MCP and actual product acceptance

This section supersedes the temporary MCP PoC limitations above; it does not
retroactively turn those attempts into product passes. After the user restarted
Codex, all three permanent CrossMacro endpoints were discovered and called in the
actual task (9 exposed tools each, 27 total). Windows now uses the hidden,
limited-token desktop worker; Debian input and GNOME screenshots work without a
RemoteDesktop session. See `doc/zh/CrossMacroMcpSetup-20260908.md` for installation
and rollback details. No old cua-driver was reinstalled.

New private evidence root: `build/verification/mcp-acceptance-20260908/`.
`input-actions.json` records real MCP requests and capture metadata; PNG files
are the original returned bytes, not redraws. These are local QA observations,
not UIOS release-authoritative captures. The PD VM windows were not moved to an
external display. Foreground-sensitive tests did not launch observer terminals.

### Debian / GNOME Wayland — before the image fix

Runtime: native Linux ARM64 installation, PID 32122, application JAR SHA-256
`f596e3ed5f11ad588f026303ce5fcdcd8cac1fd01780ded2a2152056e9a38be9`,
source baseline `ff43fffc`. Browser and file-manager interaction was driven by
CrossMacro inside the guest, not by injecting a paste result or writing the
clipboard through a helper API. Browser fixtures were loopback-only and recorded
real trusted paste events, text/HTML hashes, file bytes/pixels and target focus.

| Case | Observed result |
| --- | --- |
| Plain text, spaces, tabs, blank lines, Unicode and literal URL escapes | Enter and double-click preserved the native source's 142-byte UTF-8 payload exactly |
| Non-first Link double-click | First paste succeeded; all 73 bytes and literal `&amp;` / `%26amp%3B` preserved |
| Link right-click Paste Plain Text | Exact 73-byte text; no HTML payload |
| Rich HTML Enter | Both native baseline hashes matched: 88-byte plain text and 198-byte HTML |
| HTML right-click Paste Plain Text | Exact plain-text baseline; no HTML payload |
| Arrow navigation | Selected index visibly changed without first clicking the search field |
| Esc / original focus | After Esc, an `x` typed into the original Firefox target; then undone. An earlier 61 ms transition attempt was inconclusive and is not the pass |
| GNOME tray | Tile N icon and native menu visible. Clicking Shortcut Keys left the main window behind Firefox with a “ready” notification; explicit MCP focus used afterwards was preparation, not an app foreground pass |
| File paste into Nautilus | Empty destination became one matching 63-byte synthetic file; source retained, target focused; SHA-256 `9874450b9bae9ab782806d1acb53b5f0468faf873a9099e4f3c3052dff7a09be` |
| Default GNOME Terminal paste | Not accepted: auto-paste delivered Ctrl+V (`0x16`) whereas the terminal requires Ctrl+Shift+V. The initial terminal clipboard baseline was contaminated by an incoming sync item and is not a fidelity comparison |
| Browser image history paste | Failed, then fixed and retested below |

Text SHA-256: `84b8c074646623846a0025fb800f8a1f8fb44823ae24d03dcfa513312d227900`.
Link SHA-256: `3c1fcbea9b27ae965615e6508dd3d207d0a70605ffd82c1355cf13c6bdeee2f6`.
HTML SHA-256: `f6f9a77c4b90f2f013d3cc3d582acd97d4d8c952761f74af07e80bc7433d6141`.
The user continued copying on Mac, so remote items sometimes changed the history
order. Wrong-selection or interrupted preparations were not counted as passes;
expected synthetic cards were checked visually before product actions.

### Image data-loss regression — confirmed cause, local fix and actual retest

Firefox's direct Copy Image → Ctrl+V positive control received a PNG and inserted
one image. The same image through history received no image, and the card showed
only a placeholder. Database records 123 and 126 were LOADED and referenced an
`image.png` that did not exist. Logs showed missing-file errors during sync.
The GNOME companion had delivered the paste chord; this was not a RemoteDesktop
permission or input-delivery failure.

A read-only native AWT flavor inventory confirmed Firefox offers both `image/png`
and `image/jpeg`, plus several other formats, with the same HTML image name.
`DesktopImageTypePlugin` reused that filename for each representation. The later
write overwrote the earlier file; `MultiImagesPlugin` then removed the losing
representation's file, which was also the retained representation's file.

The fix uses the existing collision-free filename resolver within the same paste
record. Each representation owns a separate file, and its relative path and sync
file-tree key use the resolved name. The original name stays unchanged for a
single representation. No clipboard text normalization or permission guard was
changed. The production change is limited to `DesktopImageTypePlugin.kt`.

New real-file regressions exercise the actual consumer, image codec, collector,
dedup and paste-back path. Against the original production source, the corrected
fixture had 3 tests / 2 expected failures (shared path and retained file deleted).
After the fix, 24 image/dedup/HTML-related tests passed with no failures or skips;
`:app:ktlintCheck` also passed. Earlier incomplete test-fixture runs are retained
with an `incomplete-fixture` suffix and are not the reproduction evidence.

At 20:10 +08:00 the Debian QA app was restarted with a local production-mode JVM
patch, keeping the installed Linux launcher, ARM64 native runtime, configuration,
data and GNOME extension unchanged. Old JAR backup and install receipt are saved.
The patched JAR was built on macOS for this local experiment, not claimed to be a
native Linux release package. Entry comparison showed only the image plugin's
four class files changed, plus the unused macOS native-resource entries; there
were no development properties in the installed patch.

- New PID: 64563.
- Patched JAR SHA-256: `ca377210ca576b7f6f689a84508f7020ce6603d12b9f4a57a2d812371f143d61`.
- 20:11:15: freshly copied checkerboard displayed correctly in history (96×64).
- 20:11:29: Enter inserted one PNG, original Firefox target focused.
- 20:12:09: double-click inserted the same PNG, original target focused.
- Both were trusted paste events, 491 bytes, with exact source/baseline decoded
  RGBA pixel SHA-256 `1e48cb599ed4f641c31ae001860a8369e9d58723f7393f39195e2accf3f5bdbc`.
- PNG file SHA-256: `8a69baa0202ea91caf2b6c987a56d274117adc5526a927f13f75eb54ee9aa455`.
  PNG encoding differs from Firefox's 430-byte baseline, but dimensions and every
  decoded pixel match. Do not claim byte-identical original compressed PNG data.
- Record 129's file still existed after repeat paste. No RemoteDesktop prompt or
  sharing indicator appeared during these sequences.

Already-deleted image assets in older records are not recoverable from metadata;
those items require a fresh copy. This fix is currently local/uncommitted and
installed only on the Debian test VM. It has not yet been delivered to the daily
Mac app or Windows QA app and needs native candidate rebuild/regression there.

### Windows build and test outcome — separate from GUI acceptance

GitHub Actions runs 34181652719 and 34181652724 did not start jobs because of the
account billing/spending restriction. Billing settings were not changed. A short,
isolated guest source directory `C:\Temp\NpBuildFF43` was prepared instead;
1,608 tracked source files were hash-verified against `ff43fffc` before building.
Existing installed QA binaries and their data were left unchanged.

Windows 11 ARM64 hosted an x64 JBR and built the **windows-x64** target under
emulation; this is not a native Windows ARM64 package result.

1. Original full run: 2,345 tests, 4 failures, 43 skips.
2. After fixing only the data-directory ACL fixture: 2,345 tests, 2 failures,
   43 skips. The remaining reopen fixture also inherited broad SYSTEM TEMP ACLs
   on its socket directory. Both raw failed runs were preserved.
3. Final full run: **2,345 tests, 0 failures, 0 errors, 43 skips**. Formatting,
   createDistributable and `preview-package.py verify --target windows-x64`
   passed. Source hashes were rechecked after each phase.

Only three cross-platform test fixtures were changed for this run:
`CliReopenClientTest`, `DesktopMigrationTest`, `GnomeCompanionBackendTest`.
Both successful reopen directories now satisfy the production ACL checks; native
Windows account lookup is used instead of an unsuitable Java user-name property;
Windows HOME is correctly asserted not to be a Unix GNOME opt-in. No production
ACL guard was weakened and no test was disabled to obtain the passing result.
The skipped platform-specific test classes are enumerated in local receipts;
WindowsNativePasteboardTest did run, but SYSTEM-session tests do not replace an
interactive user-session paste test.

Native candidate launcher SHA-256:
`269896dcde03e921c2904d80425f904185642bb40a9410124cc2aa414dcda0f0`.
Candidate JAR SHA-256 equals the pre-image-fix Debian baseline above. The unchanged
cached CLI was reused, not rebuilt. This is an app-image build, not the user's
final setup.exe deliverable. The candidate was not installed into the Windows QA
user session during this pass and does not include the subsequently discovered
image fix.

Actual Windows MCP pointer checks launched Edge via a desktop double-click and
clicked Dismiss on its recommended-defaults dialog; no browser/search defaults
were accepted. A loopback paste fixture was opened. This does not count as the
new candidate's GUI/clipboard acceptance. Local receipts preserve all build/test
logs, source identities, package hashes and action timestamps.

### Remaining scope and formal release gate (updated)

- Native rebuild and GUI acceptance of the image fix on Windows and Mac; the Mac
  daily installation was deliberately not replaced while its normal installation
  consent/Keychain interaction remains pending.
- Default terminal paste-chord compatibility and GNOME tray-to-main foreground
  behavior, followed by their real destination/focus regressions.
- Exact-candidate lock/unlock, restart/autostart, reconnect/sync and the complete
  native UI/theme/scaling/accessibility/performance matrix. Earlier scoped human
  GNOME acceptance is retained, not generalized to every desktop/version.
- Fresh UIOS release-capable plan/implementation binding, authoritative target-OS
  capture/parity support, independent verification and final human receipt.
  The current toolchain does not supply the authoritative capture broker; real
  local screenshots alone cannot satisfy that contract.

Recomputed release-check now has **five** blockers: stale evidence revision,
dirty-state mismatch, missing authoritative capture, ineligible fidelity readiness
and an `implementation_only` capability stage. Formal states remain
**pending / pending / pending / blocked**. No gate or trust root was forged, and
no commit, push, PR merge, tag or release was performed in this pass. Final DMG,
setup.exe and per-distribution/per-architecture Linux installer delivery remains
after acceptance, as requested.

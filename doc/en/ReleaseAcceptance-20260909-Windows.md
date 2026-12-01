# Windows-first serial acceptance — 2026-09-09

Status: in progress, local-only; not release-authoritative.

Latest checkpoint: **R4 continuation checkpoint** at the end of this document.

## Resource constraint

The owner requested Windows → Debian → Mac, one active test platform at a time.
Debian is suspended and no Mac/Debian build or active acceptance runs in this pass.
Windows VM remains on the built-in display. Native builds use one Gradle worker,
2 active JVM processors and a 2 GiB Gradle heap. This changes test scheduling, not
which platforms must eventually pass release acceptance.

Evidence: `build/verification/windows-serial-20260909/` (private, not uploaded).
Base revision: `ff43fffc92eb5b15737fc665a8376d240fc8527b`, plus manifest-listed
uncommitted image and fixture fixes, plus QA staging guards. Windows 11 ARM64 runs the
windows-x64 app/JBR under emulation; no native ARM64 result is claimed.

## Invalid installation attempt and corrected root cause

The first Windows image passed ktlint, 33 targeted JVM/integration tests
(0 failures, errors or skips) and the static package verifier. The initial
isolated installation did not start. An observed normal-user launch returned
main-class/module errors. A preliminary hypothesis blamed separated JVM
`--add-opens` arguments; **that hypothesis was disproved by the control below**.

The QA staging script decoded a CRLF configuration, appended a user.home line,
then used Windows `write_text` newline translation. This converted 247 CRLF
sequences to CRCRLF. The malformed line endings made the native launcher parse
module and main-class names incorrectly. This was an agent-authored test-install
error, not an established product launcher defect.

A diagnostic rebuild using combined module arguments also failed while its QA
configuration still had CRCRLF (245 occurrences). Restoring the **original**
packaged configuration byte-for-byte, plus one correctly encoded QA user.home
line, started the original image successfully (launcher PID 12500, child 5368,
normal interactive session 1). Thus no module-argument product change is retained.
The additional diagnostic build is archived, not the chosen runtime candidate.

The staging script now preserves original newline bytes. The package identity
guard rejects CRCRLF before universal-newline reading could hide it, while both
valid LF/CRLF and separate/combined JVM arguments remain accepted. Regression
checks cover these cases. Earlier module-option rejection tests/builds are kept
as disproved-hypothesis records, not presented as the final regression result.

An initial Windows Python archive unit test also failed because it invoked Git
inside an exported source tree without Git. The synthetic archive fixture now
mocks and asserts only that revision-query call. Real candidate provenance is
still separately verified against source hashes and is never mocked.

## Installation isolation

The old QA process exited via its native tray Quit action. Its profile and
existing shortcut were backed up locally. Staged images preserve this same QA
profile (and existing device identity), using one documented `-Duser.home` cfg
entry. The desktop shortcut targets the native `.exe`, not a CMD wrapper.
The native-launch observer used an Interactive/Limited temporary task, no password
or security-desktop bypass; its task is removed after diagnosis.
No daily Mac app, signing identity, Keychain or TCC data was changed.

The malformed initial staging is invalid evidence. The byte-corrected image was the first running candidate. The subsequent
focus/preview correction below is now the active candidate; earlier results remain
bound to their own JAR hashes.

## Native browser positive controls

Only loopback fixtures and synthetic content are used. MCP input clicks/types
into Edge; no clipboard writer API or script-assigned paste result substitutes
for the product. Trusted browser paste-event receipts retain hashes, not payloads.

- Plain-text direct Ctrl+C/Ctrl+V baseline: 149-byte event text (Windows CRLF),
  142-byte textarea value (browser LF). Target SHA-256:
  `84b8c074646623846a0025fb800f8a1f8fb44823ae24d03dcfa513312d227900`.
- Native Copy Image baseline: 96×64 PNG, 385 bytes; decoded RGBA SHA-256:
  `1e48cb599ed4f641c31ae001860a8369e9d58723f7393f39195e2accf3f5bdbc`.
  Exactly one target image, trusted paste and retained target focus.

These are positive controls; the separately recorded product outcomes below establish their scoped passes.

## Observed new-candidate product result so far

Windows Edge native Copy Image → history → Enter delivered one image with
retained input focus and a trusted browser paste event at 10:11:19 +08:00.
The retained PNG is 261 bytes (SHA-256
`d27ab5b94531c4569ea28df2ee3689c747029dde7e3e016a3b3015e943ee312e`).
Dimensions and decoded pixel hash exactly match the 96×64 source/native baseline.
Compressed PNG bytes differ; only pixel fidelity is claimed. An early screenshot
preceded the asynchronous paste completion; the subsequent actual receipt is the
result. Initial cold window rendering also took longer than the first capture
wait, so no performance pass is inferred.

The Tile N tray icon is present in Windows' overflow area and opens its menu.
New-path Windows Firewall consent was allowed through the normal visible dialog.
The active Codex Windows MCP stdio connection closed during a validation-only
command. A fresh actual-MCP client using the same installed launcher successfully
reconnected; input operations were not replayed after uncertain transport loss.
No extra driver was installed and no disabled MCP capability was enabled.


## Controlled GUI outcomes on the image-fix candidate

The next startup used the native EXE directly from Explorer's Run dialog:
launcher PID 6640 → JVM child 356, interactive user session 1, without a console
wrapper. JAR SHA-256:
`6636a120cbb970cea4b0b226793e4772d2452f10d9b1ab1edac6f261b6c2c47c`.
Source and original packaged-file hashes are bound by the receipts in
`guest-results/`; only the documented QA user.home cfg line differs on disk.

For deterministic clipboard fixtures, this Windows QA profile's **Allow Send**
and **Allow Receive** toggles for the already paired MacBookPro were temporarily
disabled at about 10:33. Mac settings and its daily app were not changed. These
QA toggles must be restored before finishing this platform pass.

| Case | Result | Scope / local time +08:00 |
| --- | --- | --- |
| Plain text, non-first card, first Right → Enter | Pass | 10:38:07: native and product event/target hashes identical; leading spaces, tabs, empty lines, trailing spaces, Chinese, emoji and literal/encoded delimiters retained |
| Link, non-first card, double-click | Pass | 11:02:02: 73 bytes, SHA-256 `3c1fcbea9b27ae965615e6508dd3d207d0a70605ffd82c1355cf13c6bdeee2f6`; trusted paste and target focus |
| Link, context-menu Paste Plain Text | Pass | 11:04:53: same 73-byte hash, no HTML flavor, correct target focus |
| Image, double-click after native app restart | Pass | 10:35:10: one image, identical 96×64 decoded pixels; encoded PNG is not byte-identical to the browser's baseline |
| HTML, Right → Enter into textarea | Pass for payload | 11:07:02: plain-text event and textarea hashes match the native baseline |
| HTML, actual contenteditable target | Pass for rendered payload, not keyboard-first focus | 11:31:43: final text, innerHTML, bold, italic, preformatted text and link URL hashes match baseline; mouse focus recovery was required before navigation |
| Esc → immediately type into original Edge target | Pass in the observed case | `NPQA_ESC_FOCUS_OK` appeared without a mouse click; synthetic content only |
| History hotkey alone | No unintended paste observed | The plain-text fixture paste count stayed unchanged until the selected-item Enter action |

For the contenteditable case, final innerHTML is 321 bytes, SHA-256
`a76663875c6ebabca6178170842178c4aca2f17fa70ef4306f0356deda8551a4`;
final text is 84 bytes, SHA-256
`c82f008cc4c7e473452b6b2b9b4e5edbfa6909a16d99b2d31d4101d9e0885505`.
Raw clipboard HTML is 1597 bytes in the browser baseline and 1600 in the product
result. Neither starts with a BOM. Thus rendered DOM/text semantics are exact,
**not** raw clipboard HTML serialization. The differing raw bytes remain explicit.

Two earlier trials were invalid controls, not product regressions: a sync-driven
card reorder selected the wrong item at 10:26, and a browser navigation had not
completed before copying at 10:39. Their receipts remain retained but excluded.

## Newly reproduced blockers and focused corrections

### Windows recall content focus

At 11:19 and again at 11:57, history was visibly open and native window query
reported the owned SunAwtFrame HWND 328814 / PID 356 as focused, but Right did not
move the first selection. Clicking a card restored keyboard navigation. Esc
worked in the 11:57 case. The user confirmed they were not operating Windows.
An AWT thread dump was idle rather than deadlocked. This established a
keyboard-first regression; the later correction below is retested independently,
not passed on the strength of the mouse workaround.

The Windows focus path previously waited 500 ms then returned success regardless
of Win32/AWT acknowledgement. The paused window content also listened to a
non-replaying focus event, which can be missed during reopen. A bounded,
presentation-owned Windows focus acknowledgement and current-state content-focus
catchup are now under test. Other platform activation paths are unchanged;
preview, explicit search/command/editor focus and retired presentations must not
be stolen. No performance or focus-fix pass is claimed before real retesting.

A temporary read-only Java focus-probe attachment was attempted but the packaged
runtime rejected the diagnostic JAR. It produced no focus observation and is not
used as evidence. No global input listener was installed by that failed attempt.

### HTML shelf excerpt

The BasicText preview visibly exposed literal `&nbsp;`. Its search reader returns
sanitized HTML rather than decoded text. The preview-only cache now derives
actual text nodes on its existing IO workers, retaining a 4096-character excerpt
limit and the original stored payload. Regression cases cover whitespace,
once-only entity decoding, literal entity text, hidden/script content and bounds.
This correction is shared code and still needs later Debian/Mac runtime checks.

### MCP transport is a separate tool defect

The host relay aborted during Python shutdown if the guest transport closed
while a daemon thread held buffered stdin. The old relay deterministically fails
the new live-stdin disconnect regression; the revised relay passes all 5 tests.
It uses an interruptible raw input pump and does not retry/replay desktop actions.
The underlying unexpected guest/PD disconnect is not thereby declared fixed.
A fresh actual MCP connection can read and operate the guest; no old cua-driver,
extra privilege, clipboard writer or disabled capability was enabled.

Windows full acceptance remains in progress: exact corrected runtime, repeated
keyboard-first reopen, lifecycle/lock recovery and remaining target/state cases
are still required. Debian remains suspended; Mac testing/building is deferred.
No final installer, release, tag or Git push was performed in this pass.


## Focus/preview corrected candidate — 12:39 onward

The corrected image was built on Windows from the 15-file source manifest:
ktlintCheck passed; **97 targeted JVM tests, 0 failures/errors/skips** passed;
createDistributable and the package verifier passed. Two preceding attempts
failed formatting and were corrected. No fresh full-suite result is claimed.
The source export and all 484 installed files other than the documented QA cfg
are hash-bound. JAR SHA-256:
`e998ca1948fbc62e687f510504ea9d8187b9b113aac745a916ea931e8459d170`.
Native Explorer launch PID 7652 → JVM 16444, normal user session 1.

Actual MCP GUI evidence (not release-authoritative):
- First reopen: 12:40, Right selected card 2 without any click into history;
  Esc restored the original Edge window.
- Four consecutive labelled reopens at 13:02–13:04: initial card 1 → Right card 2
  → Esc restored Edge HWND 1376714 every time. Captures in transcript
  `windows-1788930120980829000`, IDs 5/7, 11/13, 17/19, 23/25.
- Non-first HTML, keyboard Right → Enter at 13:05:59: actual trusted paste,
  target focus retained; final text and DOM hashes exactly match the native
  baseline above. The old raw HTML serialization difference remains explicit.
  No card click or search-focus workaround was used. IDs 40/42/45.
- HTML context-menu Paste Plain Text at 13:06:52: the 93-byte plain-text flavor
  hash matches the native baseline, HTML flavor is empty; no bold, italic or
  link semantics remain in the actual contenteditable target. IDs 53/57.
- HTML shelf excerpt shows decoded text/line breaks rather than literal nbsp
  entities. This proves the tested Windows preview, not later Mac/Linux runtime.
- One screenshot 500 ms after copying a new sentinel and opening history was
  taken before the visible frame. The follow-up showed correct content/focus;
  no key was reissued. This is not used to claim a cold-open performance pass.

The initial long repeat batch was not executed: host canonical TTY buffering
prevented the JSON line reaching the helper (checkpoint remained at request 44).
It is excluded from product results. The owned helper now uses noncanonical
stdin and bounded batch waits; uncertain actions are never replayed.

### Installed Windows MCP bridge lifecycle repair

Read-only process inspection found **60 orphan native bridge clients plus 3 old
PowerShell clients**, all owned by the installed Windows test transport. They
were stopped after backups; NemessixPaste and its data were untouched. The guest
bridge could remain blocked on stdin after prlctl disconnected, and did not exit
when its upstream output closed. Native pipe exhaustion is a plausible related
failure mode, not proven as the cause of every earlier disconnect.

The repaired transport consumes private heartbeat/close control records locally
(they are never forwarded to CrossMacro), bounds a lost-client lifetime to 90 s,
stops on upstream EOF, and caps simultaneous accepted pipe instances. The host
relay frames full JSON lines so a heartbeat cannot split a request. No desktop
operation replay, permission expansion, network listener or clipboard API was
added. Guest bridge binary SHA-256:
`accc4acd371474d0974527c274275078cdf7bed4515aae6377b519722ae3adbd`.
Backups are retained in the local CrossMacro directory and Windows QA directory.

Six host relay regressions pass, including idle heartbeat, fragmented JSON,
explicit close, guest EOF with client stdin held open, and non-replayed actions.
Four fresh real MCP initialize/read/close cycles passed; guest inspection then
found zero CrossMacro/native bridge child processes. A new persistent connection
subsequently completed the GUI checks above. Abrupt loss timeout still requires
its own live test; short checks are not a general long-term reliability guarantee.


### Native app restart, restoration and lock boundary

At 13:09 the fresh native tray Quit action exited both app processes and released
its database/application lock. Explorer's Run dialog relaunched the same native
EXE: PID 7356 → JVM 15100, user session 1; JAR identity remains `e998ca19…`.
No CMD wrapper or credential prompt was involved. The desktop Preview shortcut
now targets this corrected candidate; the former shortcut is backed up.

The first post-restart Right action selected card 2 without a card click, and
Left → Enter delivered trusted HTML to Edge. That first field was not actually
cleared (the page had auto-scrolled and the old Clear-button coordinate missed),
so its cumulative final DOM is excluded from exact-target comparisons. After
visually confirming the cleared field, the 13:14:56 repeat passed: target text
84 bytes / `c82f008c…`, innerHTML 321 bytes / `a7666387…`, equal to the native
baseline. Both the invalid control and the corrected trial remain retained.

**Restored at 13:16:** the Windows QA MacBookPro Allow Send and Allow Receive
switches are both ON, verified in screenshot 43 of transcript
`windows-1788930729026818000`. Devices then showed In Sync (screenshot 46).
This confirms restoration/connection state, not a new full bidirectional payload
sync matrix. No daily Mac settings or running build were modified.

A synthetic Win+L action did not lock this guest; WTS session flags were still 1.
It was not counted as a lock test. Normal Start → Power → Lock then produced
WTSSessionInfoEx level 1/session 1/flags 0 (actual locked state at 13:25:29).
A subsequent history-hotkey injection left Windows Default Lock Screen foreground
(HWND 1115080, PID 9796), with no history visible in the actual screenshot 66.
The app did log a background open attempt with AttachThreadInput error 5 and
focus-confirmed=false while locked. That is a follow-up lifecycle finding: do
not call locked-input behavior fully accepted until post-unlock state is checked.
It is not evidence that clipboard content was visible on the lock screen.

The owner was asked to unlock normally. No PIN/password was entered by automation.
Post-unlock first-paste checks, OS reboot/autostart, full target/theme/scaling/
accessibility/performance and release evidence remain pending. Do not switch to
Debian or mark Windows/full release accepted solely from these scoped passes.


Final checkpoint for this interaction: owned GUI helper closed cleanly; native
bridge clients and CrossMacro worker children both 0, while app PIDs 7356/15100
remain alive. Debian remains suspended. UIOS release-check was recomputed and
still has five blockers (stale revision/dirty evidence, missing authoritative
capture, fidelity not eligible, implementation-only stage). The report is saved
in the private evidence directory; no gate was bypassed and nothing was released.


### Post-unlock finding (same focus candidate, before new inputs)

After the owner confirmed unlock, fresh MCP session `1788933839864581000`
observed Edge HWND 1376714 / PID 10372 foreground while the recall shelf was
visibly open with card 1 selected. The app remained PID 7356 / JVM 15100. There
was no new open action after the locked 13:26 attempt. This confirms a deferred
background presentation after unlock, not lock-screen disclosure.

A narrow Windows lifecycle repair is now being tested: reject actions before
dispatch and recheck on execution using the process's actual WTS session; gate
window presentation and paste; retire only the affected pending focus generation
if the desktop locks during activation. macOS/Linux retain the existing default
interaction policy. The current installed `e998ca19…` candidate does not yet have
this repair. No lock-recovery acceptance or release pass is claimed.


### Windows lock guard candidate — 2026-09-09 14:38 local trial

The narrow repair was built on Windows, offline / one worker / 2 GiB Gradle heap.
Source check covers the original export plus 22 modified/new source and test
files. `ktlintCheck`, **116 targeted tests (0 failed, 0 errored, 0 skipped)**,
`createDistributable`, and the packaged-runtime verifier all pass. An earlier
format-only failure is retained separately; no failed package was installed.
This is not a fresh full-suite or native ARM64 Windows run.

Installed native EXE from `candidate-ff43-lock-20260909/NemessixPaste`:
Explorer PID 6460 → launcher 13044 → JVM 16164, normal user session 1.
JAR SHA-256 `408b4f80196de82727d5096c2b7ff71fdabb14cf8bccd6443e6c587b96080420`.
484 package files match the generated image; the only deliberate configuration
change isolates `user.home` to the established Windows QA profile. Profile root
files and the closed SQLite DB were backed up, and the prior desktop shortcut
was retained before updating its native EXE target. Firewall permission was
allowed through the visible Windows Security dialog, not bypassed.

The production JNA session reader was also invoked against native WTS session 1:
INTERACTIVE before locking and LOCKED after locking. Its layout follows
[Microsoft WTSINFOEXW](https://learn.microsoft.com/en-us/windows/win32/api/wtsapi32/ns-wtsapi32-wtsinfoexw)
and [WTSINFOEX_LEVEL1_W](https://learn.microsoft.com/en-us/windows/win32/api/wtsapi32/ns-wtsapi32-wtsinfoex_level1_w).
This is a query of desktop session state, not Remote Desktop control or a new
permission request. The probe's average includes cold JNA initialization and is
not a warm interaction/performance percentile.

Actual MCP transcript `windows-1788935217416389000`:
- First invocation: screenshot 28 card 1; one Right selects card 2 (30), without
  clicking history; Esc restores Edge HWND 1376714 (32).
- History Settings opens the existing General page (38). Devices remains English.
- Sync Allow Send / Allow Receive temporarily OFF (52) to isolate fixtures;
  **both restored ON (118)** before the lock test. Mac app/settings were untouched.
- A duplicate pre-existing HTML copy did not produce the expected second item;
  that setup was excluded before any paste, not misreported as a product paste.
  A fresh local fixture was given a unique prefix by actual keyboard editing.
- Native Ctrl+V baseline at 14:42:31 and product non-first HTML Right → Enter at
  14:43:33 both generated trusted browser paste events. Empty target was visually
  checked (94), second card confirmed (99), first Enter delivered (102).
  Event text: 111 bytes / `76f618e5…`; final text: 102 bytes / `72402a00…`;
  final innerHTML: 339 bytes / `a5379d94…`. Text, DOM and bold/italic/pre/link
  hashes all match the native baseline. Raw clipboard HTML is 1615 vs 1618 bytes,
  not byte-identical; no broader all-format fidelity claim is made.

The first lock attempt became INTERACTIVE before its shortcut was evaluated;
that trial is excluded from locked-action acceptance, with no attribution of why
it unlocked. The next trial continuously sampled native session state for 90s:
1312 samples, INTERACTIVE → LOCKED at 14:48:51.746, then stayed LOCKED through
14:49:48.553. At 14:48:55.713 the app itself read LOCKED, and at 14:48:55.774 it
logged `Ignored shortcut show_search: desktop is not interactive`. No new open
or activation was dispatched. Actual lock screen remained foreground before
and after (143/145); screenshot 146 shows no shelf. This verifies the locked
rejection half of the fix. **Normal owner unlock and the first subsequent
invocation/paste are still pending**; do not call lock recovery complete yet.

The owned persistent MCP client closed cleanly. Six separate host-managed Codex
Windows MCP connections and matching guest workers remain; those have live
launcher parents and were not blindly terminated or mislabeled as orphans.
No other platform's automation was exercised. Debian remains suspended.

Further acceptance findings retained, not silently waived:
- One cold/new-item focus confirmation took 879 ms; UI screenshots sometimes
  lagged input. End-to-end warm/cold/idle performance still needs measurement.
- The native Windows security/start shortcut surfaces show a Kotlin launcher
  icon. This needs packaging/branding correction before the requested Setup EXE.
- A post-paste clipboard ownership-nonce overlay warning and an early placeholder
  preview were observed. Exact HTML target comparison passed, but these do not
  establish full preview/all-native-format fidelity; keep the wider matrix open.

UIOS was recomputed: implementation authorized, implementation bound=no,
authoritative capture=no, parity/fidelity/human/release=pending or blocked.
The same five release blockers remain. No source was committed, pushed, tagged,
merged, or released during this pass.

### Owner unlock and gate-status checkpoint — 14:58

After the owner confirmed normal unlock, a new actual MCP connection performed
only `window.query active` and screenshot acquisition, before any input.
Edge HWND 1376714 / PID 10372 was foreground, and screenshot
`mcp-reconnected/windows-1788937049133367000-3-1.png` shows the prior synthetic
fixture with no recall shelf visible. The deferred presentation did not recur
in this observed unlock. The first fresh hotkey / Right / Enter / Esc sequence
has **not** yet been run after this unlock and remains pending.

The owner then requested an explicit Windows UIOS readiness status. Fresh
`release-check` and `report` still return exit 1 and the same five blockers;
outputs are saved as `uios-release-check-post-unlock.txt` and
`uios-report-post-unlock.txt`. Windows' own runtime matrix is still incomplete,
not merely waiting on Debian/Mac. Local functional observations do not satisfy
the missing exact-candidate binding, authoritative capture, computed parity,
independent review, and bound human-acceptance chain. The owned MCP helper was
closed cleanly after the read-only observation. No desktop input or other
platform test was performed at this checkpoint.

### Post-unlock recovery and Unicode/brand follow-up — 15:03 onward

The subsequent owned MCP transcript `windows-1788937224251602000` completes
the previously pending post-unlock check on the **lock candidate**, not a newer
build: first invocation at 15:01:44, one Right selects card 2 without a shelf
click, and Esc restores Edge. After visually clearing the local fixture,
15:03:15.742 produced a trusted paste of `NPQA_LOCK_SENTINEL_2_20260909` on the
first Enter. Event text, target text and target HTML are each 29 bytes, SHA-256
`837c11271ff5e29466e15d3d9fd77307a396812ba4b339c91badccf51a9b1755`.
The earlier read-only unlock observations showed no deferred shelf. A later
attempt around 15:06 had no paste receipt and changed foreground to Shell;
it is retained as incomplete, not silently counted as a pass.

The native-format warning now has a reproduced ABI cause. Running the shipped
production JNA binding against Windows registered `HTML Format` as `H`, and
`NemessixPaste Clipboard Owner Nonce v1` as `N`. The binding combined
`RegisterClipboardFormatA(String)` with Unicode `W32APIOptions.DEFAULT_OPTIONS`.
Consequently the native nonce lookup did not address AWT's full-name format;
the matching clipboard sequence alone correctly did not authorize an overlay.
A separate read-only observer in the actual user session found the full nonce
format (32 bytes, owned by the app). A Session 0 observation was explicitly
excluded rather than treated as the user's clipboard.

The repair pins **both** the wide entry point and argument representation:
`RegisterClipboardFormatW(WString(...))` at every production call site. New
Windows-native tests cover full Unicode format names, distinct identifiers,
exact text/HTML overlay, and continued rejection of wrong nonce/stale sequence.
The ownership check is not weakened. The new native build/test run remains
separate from the installed lock candidate until its report and hashes pass.

The owner also explicitly approved Tile N on every surface. Existing tray SVG
geometry and colors are unchanged; deterministic PNG/ICO/ICNS exports replace
the default launcher/window/About artwork and bind both Gradle and Conveyor.
Asset/container tests are not Mac/Linux runtime proof, and approval does not
replace the scoped UIOS extension/review and exact-build release evidence.

The existing **UI OS** task was asked to implement its missing protected
enrollment/capture/capability closure. It acknowledged the infrastructure gap
and is working only inside the plugin project without GUI/VM control. Windows
product verification continues independently; no trust root, frozen pin,
reference capture or release verdict has been fabricated or weakened.

### Content-focus regression and Explorer destination failure — 18:06–18:51

`content-focus-r2` built natively on Windows and actually ran 132 targeted tests
(0 failures/errors/skips), ktlint, 29 Python tests and package guard. Installed
application JAR: `1268346626b75feae5d8e9957c44eb30513f5f67f735caa6084b603494cd7efb`;
normal-user native EXE PID 15160. Mac was untouched and Debian stayed suspended.
The prior application's native Quit was verified before profile/DB/shortcut
backup and an isolated, hash-verified new installation.

First/three-reopen Edge keyboard selection worked with a real renderer focus
owner. Native JAB read card 2 as focused/selected before the first HTML Enter.
Four tagged HTML/Link/plain-text campaigns produced distinct trusted browser
receipts with native-baseline-equivalent payload and target hashes. Both Link
double-click and context plain-text routes passed; HTML plain-text matched Edge
Ctrl+Shift+V. A new image baseline/history pair preserved dimensions and RGBA
pixels (PNG compressed bytes differed, as separately recorded). Detailed data:
`content-focus-r2-results/live-comparisons.json` and `image-comparison.json`.

**This candidate was not accepted overall.** From Explorer, native activation
failed at 18:39:52–54 and the subsequent mouse-selected file paste targeted
Desktop/Progman, not Explorer. The target directory remained empty. The two
synthetic files retained exact names and SHA-256; they were then quarantined
under the fixture, with the failed result retained. No private user content was
used. The missing immutable invocation target and incorrect caller input-queue
attachment are being corrected in the next `focus-routing` candidate, with new
negative tests preventing paste after rejected/lost focus or an invalid target.
Do not roll forward the predecessor's task passes as acceptance of that build.


### R3 current task-level results and remaining gaps — 20:17 onward

The current installed `candidate-ff43-focus-routing-r3-20260909` uses native EXE
launch, isolated QA profile and verified backup. Application JAR SHA-256:
`5911accc6df9587eb581a044c793b2cd8411a5b7d0989a157f9e42e6f4c4fc86`.
It actually reran 141 targeted native/JVM tests (zero failures/errors/skips),
29 Python package tests, ktlint and package validation. No full-suite claim.

R2's remaining notification-overflow target error was reproduced and repaired
without broad class filtering. On R3, tray-primary/first-Right/first-Enter and
global hotkey paste both produce distinct trusted Edge events matching the
native baseline exactly, including literal/encoded URL entities. Tray-origin
Esc returns Edge. Explorer keyboard-first file paste reaches the intended empty
folder with exact two file names and SHA-256, not Desktop. These are current
R3 task passes; prior R2 failures and predecessor HTML/image campaigns remain
candidate-specific and are not overwritten.

Native/About/shortcut branding uses Tile N. App Dark was tested separately from
OS theme: its history selection/Esc and About N work, but Settings/Close glyphs
incorrectly stay black. A focused foreground-token fix is building as R4; no R4
runtime pass is claimed yet. Native Night sky high contrast exposed missing main
Compose-UI adaptation, while the native menu follows system colors. OS contrast
is restored to None and app theme to System. Windows activation prevents normal
system-dark selection; app Dark does not close that native tray cell.

See `UIOS-Windows-Closure-20260909.md` for the 0.10.1 native probe mismatch,
leading-space accessible-name observation, collector IOException and exact gate
outputs. UIOS remains implementation-only/release-ineligible. Full final-build
session/AT/performance/theme coverage and the other platforms remain outstanding.
## R4 continuation checkpoint — 2026-09-09 21:55

Current local QA package: `candidate-ff43-theme-icons-r4-20260909`, version
`0.0.1-preview.2`, application JAR SHA-256
`2a8cbe11d949081f8a9ef15f122c0fa432de1d712e57c32f6532c738a6cd7832`.
This section is the latest checkpoint; the historical candidate results above
remain scoped to their own builds.

- Native Windows x64 build on Windows 11 ARM64: 152 targeted tests passed with
  zero failures/errors/skips, 29 Python package tests, ktlint and package guard
  passed. Not a full-suite or native ARM64 claim.
- Dark history Settings/Close glyphs repaired using existing theme tokens;
  native click outcomes, first Right/Enter HTML paste and Light first Right/Esc
  passed. Text, HTML, resulting DOM, formatting and whitespace match the
  separate native baseline exactly.
- Native Quit, removal of the temporary QA JAB opt-in, and native shortcut
  relaunch passed. PID 16304 has no AccessBridge modules; its first non-first
  HTML paste and later Right/Esc also passed. Tile N is observed in About/tray.
- UIOS 0.10.2 actual native tray acquisition, complete manifest/diagnostics and
  controlled wrong-name error reporting passed their scoped tool checks. Native
  acquisition is not formal release parity. Unchanged visual comparison fails
  on 16x16 glyph versus 100x100 hit rectangle; all three formal checks return 1.
- System theme/JAB absence restored; three owned observer tasks and fixture
  servers cleaned up. Windows QA-to-Mac sync remains deliberately paused while
  synthetic history is retained. Mac untouched, Debian suspended.

Full details, hash-bound reports, exact screenshots, retained failures and open
obligations are in `UIOS-Windows-Closure-20260909.md` and the ignored private
`build/verification/windows-serial-20260909/` tree. Main high contrast, OS dark,
final session/autostart/AT/performance campaigns and formal UIOS approvals are
still open. No commit/push/tag/merge/release in this continuation.

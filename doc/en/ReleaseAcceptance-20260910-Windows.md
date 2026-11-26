# Windows release acceptance — 2026-09-10 continuation

## Status and scope

**Not a release acceptance pass.** Windows-only serial verification continues.
Debian remains suspended; the daily Mac application is not replaced or operated.
Windows x64 executables are running on Windows 11 ARM64 under x64 emulation;
this is not native ARM64, physical x64 or Windows 10 runtime coverage.
No commit, push, merge, tag or GitHub release has been made in this continuation.
Release packaging remains deferred until acceptance; native EXE QA images are
not the requested final Setup EXE.

The owner's x64 .NET Desktop Runtime 8.0.31 installation was actually detected.
UIOS 0.11 raw tray-producer qualification now runs: exact current image positive,
wrong accessible-name rejection, stale-image rejection and passive idle capture
all produced the expected scoped results. Idle callbacks are not interactions.
The installed workflow remains 0.10.4; neither raw qualification nor the queued
0.12 candidate is a protected all-lane release broker.

## Immutable candidates

Base Git revision: `ff43fffc92eb5b15737fc665a8376d240fc8527b`, with preserved
pre-existing uncommitted changes. Each QA source overlay is pinned separately.

| Candidate | Overlay manifest SHA-256 | Actual build result |
|---|---|---|
| R5a | `e7a4325a20557807fb93ffbb32b3a5e596ea1e528a4c91d876d0ad159b7d3b21` | 2212 tests: 2172 passed, 40 platform skips, no failure/error; packaged |
| R5b | `2d47e81577746d4184e1bfc3f5f7754df8b1b135ab636d6a6fba2accc7e3065f` | 2223 tests: 2183 passed, 40 platform skips, no failure/error; packaged |
| R5c | `add92ea872b1af521ad5dcfece79f1bf56aa345f5278de33c9aff9c0ab9df4fc` | 2251 tests: 2211 passed, 40 platform skips, no failure/error; packaged and locally staged |
| R5d | `1805d7a5f9ced4834258634f6478ac1f1c2d036f7e538050c56d36b5ea8957c0` | **Failed:** 2273 records: 2231 passed, 2 failed, 40 skipped; not packaged or installed |
| R5e | `2d30d2a015d91215e93e9f9e08a81ad4693a4dd20924c7f270f2472c3f96b6b2` | 2274 records: 2234 passed, 40 skipped, no failure/error; packaged and locally staged |
| R5f | `f61c07552fdb7d16d712af01570e736866f42fe604134e904395f5782effde6c` | **Failed:** 2279 records: 2233 passed, 6 failed, 40 skipped; not packaged or installed |
| R5g | `f61c07552fdb7d16d712af01570e736866f42fe604134e904395f5782effde6c` | Same-source symlink-capable CI: 2279 records, 2239 passed, 40 skipped, no failure/error; packaged and locally staged |

R5b checks 1638 source files before/after build phases; package guard, Python
package tests and ktlint pass. Its 490-file image is installed only under the
isolated `NemessixPaste Acceptance` directory with profile/SQLite/shortcut backup.
Only the QA user.home property changes the package cfg; other 489 file hashes
remain identical. App JAR SHA-256:
`4cb49dd64d06c1131069a7d3646841db823dd5ed40c7d6659b67facc6c6c1c1c`.
QA peer sending/receiving remains paused to avoid populating the Mac clipboard
with synthetic fixtures. Temporary AT changes are confined to this QA home.

## R5b runtime findings

### System high contrast

Same native process PID 13192 was observed at 288 DPI (300% scaling).
Windows Night sky palette was followed: WINDOW `#000000`, WINDOWTEXT `#FFFFFF`,
HIGHLIGHT `#D6B4FD`, HIGHLIGHTTEXT `#2B2B2B`.
Switching to Desert changed the product to WINDOW `#FFFAEF`, WINDOWTEXT
`#3D3D3D`, HIGHLIGHT `#903909`, HIGHLIGHTTEXT `#FFF5E3`.
Turning contrast off restored the original normal product theme without
changing `isFollowSystemTheme=true`, `isDarkTheme=false`, or the font preference.
SPI confirmed contrast off and both native Light theme flags equal 1.

These are scoped actual palette/restoration observations, not complete formal
cell parity, hot-change latency or renderer-provenance acceptance. Some first
captures after reopen still show the prior frame; later original captures show
the updated content/theme. No early frame is silently accepted as current.
At 300% this 3600-pixel desktop uses the existing REGULAR layout; the header
identity mark is a WIDE-layout slot and requires separate wide-state inspection.

### Ordinary Edge clipboard task

Local synthetic trial `R5B_PLAIN_NATIVE_20260910`: manual Ctrl+V, history Enter,
and history double-click produced three trusted browser paste events. Each has
181-byte event text SHA `777b1f6312d92a86cabd641adf43dd81c00e1a999fddd815e528d73a1da5ced8`,
169-byte target text SHA `ba5c51cb3114167845375e5ac53840ac1be903c519ab91fcd5185e5aaf169487`,
and 379-byte target HTML SHA `6b378c5032e5b666abddb7c0187791fff5f70515eb7b1ac3ec25d25959a98da4`.
Right selected card 2 without a history click; Escape restored Edge.
Raw fixture phase fields all say `product` because the Clear target control sets
that field. The first event is known to be manual baseline from actual input
transcript, not by rewriting the raw event label.

### Actual assistive technology

Portable NVDA 2026.2 and the QA-only temporary JAB startup opt-in were used with
a fresh R5b JVM PID 13252. Actual NVDA speech queue output includes the Text and
HTML cards' visible, bounded excerpts, type/index and selected state, not merely
the generic old item label. This confirms the specific accessible-name repair.

The first AT rapid sequence `R5B_AT_PLAIN_20260910` is **retained as failed**:
the final two events read the previous trial payload; the third target contained
twice that content. New item 157 had already been collected. The later double
click explicitly picked 156. The first Enter's selected ID was not logged, so
its original selection cannot be inferred from a delayed final clipboard read.
NVDA recorded JAB CallCancelled/freezes, and the next operation began before the
previous browser paste receipt. Command-return success was not a sufficient
semantic barrier. The exact product-versus-AT timing cause remains unresolved.

A separate paced trial `R5B_AT_RETRY_20260910` waited for each actual browser
receipt and inspected the selected item before the next action. Manual, Enter
and double-click all match: event text 177 bytes / `884d54ea736afe1db2bf5a608096842aca7a0035f3b4edeba3c06bf63a2b9040`,
target text 165 bytes / `2740f96b1e77e3b757a0997f871443fd97b138a1ec64ebbb5d4d62327c87ae09`,
target HTML 375 bytes / `78425710a6ff180da052b97f0336c8b7caadc929946863bcae2de0fa03019209`.
NVDA read the selected retry excerpt. This is a different paced task pass,
**not** a replacement for the failed fast interaction or AT latency coverage.

### Settings-origin focus failure and R5c repair

R5b fails to take system foreground when invoked from Windows Settings, despite
showing the history and assigning AWT's local focus. Ordinary Edge succeeds.
Read-only native probe v3 retained 189 samples over 20 seconds, without observer
errors: Settings frame HWND458872/TID12600 stays foreground; real focused child
HWND787466/TID7928 is a different CoreWindow, rooted/owned by that same frame.
Frame, child, product and observer are all Medium integrity, not elevated,
UIAccess 0, same Session 1 and Default input desktop. No menu/capture was observed.
Product owner-thread GTI changes to its history HWND but system foreground does
not. Therefore the failure is not explained by asserting that Settings is admin.

R5c adds a narrowly validated focused-child thread route ahead of the preserved
frame/product-owner route. It checks two bounded observations, current foreground,
window identity, ancestry and ownership; no Alt injection, elevation, registry
workaround or unbounded retry is added. Every attach edge/result/immediate error
and actual foreground BOOL/state is recorded. Independent review found and then
verified a cleanup correction: all successful edges are detached in reverse even
if cleanup throws; original operation errors survive with cleanup suppressed.
28 new pure regressions are in the new build. Source review is not native proof.

## Evidence and formal gate

Original/private evidence is retained under ignored
`build/verification/windows-release-20260910/`; original MCP PNGs and command
responses are under `build/verification/windows-serial-20260909/mcp-reconnected/`
run `windows-1789011659769536000`. R5b pre-AT, first-AT-failure and paced-retry
collections are separate and retain original hashes. Raw probe v2 preflight
failure is retained alongside v3's real successful acquisition.

Fresh UIOS `release-check` and `report` both exit 1. Contract/direction/design/
handoff and implementation authorization are ready. Exact implementation binding,
authoritative captures, full computed parity, independent fidelity verification,
bound human acceptance and release eligibility are not ready. Prior frozen
revision/dirty-state evidence is stale and is not edited to appear current.
Implementation-only capability debt remains; source/build/screenshots cannot
compensate for missing protected native lanes or prove full Windows usability.

At the preceding checkpoint, remaining work included current-candidate Settings
focus verification, rapid AT reliability, session/restart/lock and idle performance,
full HC/DPI/OS-dark cells, wide identity slot and remaining UIOS engineering/qualification.
The later R5c sections below close only their explicitly observed narrow checks. Other platform
results are not borrowed to close Windows, nor vice versa.


## R5c native continuation (afternoon)

Native build completed at 14:32:43 +08:00. Python package checks, ktlint,
all 258 desktop test suites and package verification exited 0. The 28 new focus
regressions actually executed. One 9,853,062-byte WebSocket authentication XML
exceeded the collector's 5 MiB filter; it was retrieved unchanged into the separate
`r5c-large-suite-original` collection, not fabricated from console output. The
258 XML roots, individual testcases and test log independently agree on 2251
(total), 2211 passed and 40 skipped. Existing collections are not rewritten.

The QA-only staged image uses JAR SHA
`1aa7f41b2deab8fbb95d77cad27cbefbe9a434d40cc0d27ec05f8d97ef861bf1`;
source overlay remains `add92ea872b1af521ad5dcfece79f1bf56aa345f5278de33c9aff9c0ab9df4fc`.
Profile, SQLite and previous desktop shortcut were backed up before staging.
The temporary JAB property was removed only after matching its known QA hash;
NVDA had exited. The fresh JVM is PID 16052, Session 1, not elevated.

### Settings-origin focus and keyboard

At 14:52:43 and 14:53:37, actual Settings frame HWND 458872 / TID 12600
was foreground before hotkey dispatch. R5c validated focused child HWND 787466 /
TID 7928, attached to it successfully, and then attached its own native owner
TID 2156. The frame attachment still returned false / error 5; the extra
validated child route nevertheless allowed SetForegroundWindow to return true.
Actual foreground became history HWND 7210026, separately observed by MCP.
Focus-await timings were 83 ms and 51 ms; these two samples are **not** a full
latency benchmark. Both rounds selected item 2/50 with Right, without clicking a
history card, and Escape returned actual foreground to Settings. Original MCP
screenshots 281, 283 and 289 and window queries 280/285/287/291 retain the task.

A prior post-launch synthetic hotkey had no matching Open-search log event.
It is retained as unclassified command-delivery/readiness evidence, not silently
counted as either a successful focus route or proof of a product route failure.

### Reversible DPI check and identity

Windows Display was changed natively from the observed 300% to 250%, keeping
3600 x 2186 resolution. The existing WIDE layout showed the Tile N header mark
(original old-run screenshot 300 and new-run screenshot 2). This confirms that
specific normal-theme wide slot, not all high-contrast/renderer/asset lanes.
An early `native-dpi-250.json` still reported 288 DPI for the hidden history HWND;
a later read reported 240 DPI. The latter file is named `native-wide-visible`,
but its actual foreground field is Settings: the name is not evidence that the
history was foreground at that sampling instant. Windows Display was restored
to 300%; fresh history sampling at 15:07:51 reported 288 DPI, HC false and both
Light flags 1. App preferences were not changed by the DPI switch.

### Current-candidate ordinary paste

Separate trial `R5C_PLAIN_NATIVE_20260910` has manual Ctrl+V, Enter and double-click
trusted target paste events at 15:06:59, 15:08:30 and 15:10:51. All three have:

- event text: 181 bytes, `f0a153d2a6ccebce65884310062a1555bc4455c07c9b0a5e6277028f423abf43`;
- actual target text: 169 bytes, `ec7800b888ebae3a057e570c1fd9ed789e99e9861ba0ee5e01b7fad8000390e8`;
- target HTML: 379 bytes, `23fe97a3a5b17c8766e42f36cb276b4b34bdc7f1844ade0b6b2db03e370f0db3`.

Target focus was restored to Edge. The baseline label is derived from the native
command transcript, not the fixture's uniform `phase=product` field. Each product
action waited for the previous real target receipt; this is not a rapid-AT pass.

An earlier, different `R5C_NATIVE_RESTORE_20260910` trial has an **empty manual
Ctrl+V baseline** before any history paste. The native Ctrl+C-to-Ctrl+V sequence
was close together; subsequent collection completed after that paste event.
The cause is not established. Keep this original result and its timing, rather
than replacing it with the later paced success or asserting a product-paste
failure from a failed baseline. Parallels shared clipboard was independently read
as off; no host clipboard-sharing explanation is assumed.

### Acquisition and remaining acceptance boundary

The original MCP stream `windows-1789011659769536000` retained 300 calls before
the local tool session reset. Its helper was no longer running; a new stream
`windows-1789023741170631000` continued from current native state. No missing
commands were replayed as if they had not executed. Some GDI first captures show
a prior window while the native foreground query already identifies history;
current-frame capture versus app-render delay remains a separate unresolved
acquisition/performance question. Old images are not silently accepted as current.

The R5c runtime collection (`r5c-focused-runtime-v2-native-results`) retains 276
original files with matching hashes. The first collection's Parallels return-255
failure is preserved separately. R5c build-only independent review and R5b AT
first-failure/slow-retry review remain scoped; neither is a release approval.

Desktop `NemessixPaste (Preview).lnk` was atomically updated at 15:12:02 to the
R5c native EXE, with empty arguments and that EXE's N icon, after verifying the
old link against its backup. This is a reversible QA shortcut, not a Setup EXE.
Actual native shortcut relaunch is recorded separately when completed.

Remaining work still includes rapid AT reliability, complete session/lock/idle
performance and the full formal cell/lane matrix. The UIOS maintainer has the
new native AT and GDI observations and has been asked to implement missing native
producers without using certificate installation or raw collection as release
proof. Neither 0.12 installation nor native qualification is claimed here.

A read-only token snapshot at 15:15:39 independently confirmed R5c PID 16052,
Settings and Edge all at Medium integrity (8192), UIAccess 0 and elevation 0.
This snapshot did not elevate or impersonate any process.


### Native desktop shortcut relaunch and user-operation pause

After native tray Quit and confirmation that no QA product process remained,
the existing Preview desktop shortcut was double-clicked through the native
input connector (second MCP run calls 67–69). Read-only process inspection later
confirmed Explorer PID 6460 → native EXE launcher 16928 → JVM 12792, all in
Session 1, with the exact R5c EXE, JAR and QA cfg hashes. There is no CMD launcher
in this observed process chain. The previous shortcut-update receipt's
`nativeLaunchChecked=false` is retained unchanged; the subsequent
`desktop-cold-relaunch-identity.json` and token snapshot are separate evidence.
PID 12792 is Medium integrity with UIAccess 0 and elevation 0. The temporary QA
JAB property remains absent.

After startup, the global shortcut from Edge activated the new history HWND
2491232. Right selected 2/50 (original screenshot 77), and Escape returned actual
foreground to Edge (calls 72–79). The MCP transcript lacks per-call timestamps;
no cold-start latency threshold is claimed from command order. Startup logs
remain original and independently timestamped. This is an ordinary app
Quit/relaunch check, not OS reboot/login, autostart, AT or installer acceptance.

The next connector attempt to focus Settings failed (call 80). The helper
stopped immediately; the following click and hotkey commands were **not sent**.
Current window inspection showed unrelated foreground activity. The owner then
confirmed they were operating Windows to activate the system. All native input,
lock/reboot tests and VM-state changes were paused, not retried against the
owner's session. No product regression is inferred from this interrupted setup.
Windows remains running and Debian suspended. Subsequent work here is local
source/evidence review only until the owner explicitly resumes Windows testing.

The separate `r5c-final-native-results` collection contains 279 original files,
all independently recomputed locally without a mismatch. The oversized suite
XML remains in `r5c-large-suite-original`, not omitted from the build total.
Fresh UIOS `fidelity-check`, `release-check` and `report` all return 1. The exact
implementation plan hash remains unchanged. Diagnostics additionally report the
unprovisioned system trust-root path, while stale manifest revision/dirty state,
missing authoritative native capture, missing computed readiness and the
implementation-only stage continue blocking release. Installing a root alone
would not create the missing native evidence or close these obligations; no
root, frozen manifest or active plugin was replaced to force a green result.


### Post-activation resumption

The owner subsequently confirmed system activation was finished and previously
unavailable contrast/personalization controls were now usable. Native Windows
verification resumed in a new MCP stream `windows-1789026113268082000`, retaining
the ended stream and its failure unchanged. The same R5c JVM PID 12792 is still
running; Debian remains suspended. The new baseline is sampled after the owner's
changes, rather than restoring an older Windows theme over their selection.


### Post-activation native contrast checks (same R5c JVM)

Native Settings interaction selected and applied Night sky, Desert, and finally
None in MCP stream `1789026113268082000`. R5c JVM 12792 did not restart. The
individually timestamped interactive-session environment probes confirmed actual
HC flags and system WINDOW/TEXT/HIGHLIGHT colors, with DPI 288 throughout. The
Night sky and Desert history surfaces, Night sky management/Devices/Pairing
pages, and Desert context menu have original native screenshots. Right selected
the second history item in Night sky. Pairing remained idle; no new pairing
acceptance or network synchronization was performed in this palette check.

The final native probe (`native-activated-restored.json`, 16:04:54 +08:00) reports
HC off, normal system colors, Apps/System light flags 1/1, transparency enabled
and client-area animations enabled, matching the post-owner-activation baseline.
The app's explicitly sampled font/theme preferences remain unchanged: empty font,
follow-system true, app dark preference false (16:18:16 restored snapshot).
The successful `r5c-activated-v2-native-results` collection contains 285 original
files whose hashes were recomputed; the first collection's Parallels return-255
failure is retained separately. These are scoped native observations, not
UIOS-authoritative all-lane release evidence.

A genuine interaction defect remains in the R5c originals: opening the context
menu (call 56), pressing Escape (57), and reopening history (70–72) resurrected
the old context menu. Escape had hidden history rather than retiring the menu's
remembered state. An outside click subsequently dismissed it; history is hidden
and the owner's normal theme is restored. This failure is not removed from the
palette test record. R5d source work addresses owning-presentation menu cleanup
and the separately identified history paste publication/target lifecycle gaps.
Neither work is counted as native-fixed before the new candidate is tested.


### R5d corrective source candidate — build and runtime still pending

A new, separate 70-file cumulative overlay retains R5c and adds the final
22-file mechanical correction delta. The cumulative manifest SHA-256 is
`1805d7a5f9ced4834258634f6478ac1f1c2d036f7e538050c56d36b5ea8957c0`;
the 22-file final delta manifest is
`d230b96e0f465f730529bee9946a1dd15686eefe4b3eaf33a05d68212cfb43ae`.
The guest source-stage receipt verifies 1,645 exact source files before the
full Windows build. Previous manifests, formatter originals, source backups,
R1/R2 review failures and the R5c installed image remain intact.

The changes bind history paste requests before asynchronous dispatch, guard
original destination/presentation/operation, and coordinate the two Windows
pasteboard service write APIs (including ordinary Copy and remote writes)
through publication and native enqueue. All produced types carry a private
ownership nonce; no native clipboard handle is held across focus restoration
or key injection. Recency database maintenance occurs after enqueue and is not
reported as a second copy outcome; cancellation propagates. Empty transferable
results do not authorize old-clipboard injection. Old completion no longer
resets a newer selection or hides its window. Context menus synchronously reject
a prior window/presentation before rendering, including skipped hidden frames.

The independent source reviews distinguish these fixes from the still-unproven
R5b AT incident cause. Application-level writer exclusion and nonce checks do
not make another process's asynchronous clipboard consumption atomic. Direct
legacy/global latest-paste shortcut paths have not been claimed migrated to the
new history owner. A successful native enqueue is not target consumption.

The final formatter attempt retained an exit-1 report for three overlong lines
in the new service API test; those test-format/name lines were then explicitly
repaired. No formatter result is called a build/test pass. The immutable R5d
full build must run actual ktlintCheck, desktop tests and distribution checks.
R5c exited by its native tray Quit before these tests; read-only inspection found
no remaining QA R5c native launcher/JVM. Debian is still suspended, and no daily
macOS installation or user theme was changed.

### R5d actual build result — failed, not installed

The R5d runner completed with exit 1. Python script tests and `ktlintCheck`
passed, and both production and test Kotlin compilation completed. The actual
desktop run contained 2,273 test cases in 262 suites: 2,231 passed, 2 failed,
40 skipped, and 0 errors. Distribution creation was not reached. R5d has not
been installed or accepted from these results.

All small original reports/logs/XML were copied into
`r5d-failed-build-native-results`; the 9,853,649-byte WebSocket test XML was
collected separately with SHA-256
`ef06713f1b64ff07777e384e664e2c2e65fd2df570317a2bf0b67659f113016c`.
All 262 XML suite totals and all 2,273 individual testcase records reconcile
with the runner's totals. The failed attempt remains immutable.

- The new null-payload menu regression reached a missing mock default:
  `PasteboardService.getConfigManager()` was not configured when Kotlin
  evaluated the default primary-type argument. The subsequent false-prepared
  assertion consequently saw null. A test-setup-only correction supplies the
  real `TestConfigManager(TestAppConfig())`; it does not weaken the assertion
  or change production behavior.
- `SyncIntegrationTest.testTelnetDiscovery` returned null after the real local
  Ktor request exceeded its existing 500 ms timeout. Its original log also
  contains a pairing rotation job from an earlier test still active across
  suites. The timeout is established; whether leaked test work caused this
  particular timeout is not yet established. No timeout increase, retry-to-pass
  rule, or skipped assertion has been substituted for diagnosis.

Another task briefly requested the same VM for its separate RCU candidate.
The request was explicitly withdrawn before any RCU guest action because that
candidate was not ready. The old release is invalid; any future guest handoff
requires a fresh bounded confirmation. This has no effect on NemessixPaste's
test or release verdicts.

### R5e — completed Windows build and bounded native retest

R5e retains the R5d production implementation. Its three-file test-only delta
supplies the missing config mock, gives each integration fixture its own
SupervisorJob with joined cleanup, and adds a real paired-fixture lifecycle
regression. No timeout increase, retry-to-pass, removed assertion or new skip
was introduced. The prior leaked pairing job was independently established;
it is not claimed to be the proven cause of R5d's particular 500 ms timeout.

The actual Windows runner completed 17:17:27–17:30:26 +08:00 with Python tests,
ktlintCheck, the full integration-enabled desktop test run, distribution creation
and package checks all returning zero. Original XML from all 262 suites reconciles
to 2,274 testcase records: 2,234 passed and 40 skipped. These are testcase records,
not a claim that every display name is unique. The large WebSocket XML was
collected separately rather than omitted. All 1,645 source hashes were checked
around the build phases. Independent source and original-build reviews remain
under `a11y-review/`, with their actual scope and residual limitations.

Current product JAR SHA-256:
`76113f1c0be0393ae7725489a4bcf29675bcdbe741a8e3a0d8ba4c0f38fd12fb`.
The isolated R5e image was staged with profile/database/shortcut backup; 489
non-config file hashes remain identical to the build. Only the QA user.home
property changes the cfg. Launcher PID 15232 and JVM PID 5408 ran in Session 1.
A real token probe at 18:07:35 confirms product, fixture Edge and Settings are
Medium integrity, elevation=0, UIAccess=0. No JAB opt-in was present during this
ordinary-input retest.

The original MCP stream `1789030769721815000` has 151 calls and final JSON
SHA-256 `12589bb7c9bcf927e280178e09255038a8d8bfff42dca1ccb2821fa639ac66bb`.
Its host command round-trip timestamps are explicitly **not app latency**.
Original PNGs and transitional/stale captures are retained, not replaced by
later successful frames. The 17-file native-detail original collection has
manifest SHA-256 `d6272ff807e96db11ec41e28a3184f1de27ce533e15b1b655e642ad17254970c`.
Its file hashes and all fixture comparisons were recomputed locally.

| Native task | Observed result and boundary |
|---|---|
| Settings-origin hotkey, Right, Esc | System foreground becomes R5e history; Right selects the second card without a preceding click; Esc returns to Settings. |
| Plain text | Manual Ctrl+V baseline, history Enter and double-click each deliver one trusted event to the real fixture target, with identical event/target hashes. |
| Link | Manual baseline, **double-click of the second/non-first Link**, then Enter after recency reordering all match. The synthetic URL contains literal `&amp;` and percent-encoded text; no real user URL was opened. |
| HTML | Manual baseline, Enter and double-click all match exact text, HTML and resulting DOM hashes, including bold/italic/pre whitespace/link-target shape. No BOM discrepancy was observed in this trial. |
| Context-menu lifecycle | An actual menu is opened, Esc hides history/restores target, and reopening does not resurrect that menu. Normal-theme originals 33/38 and Night-sky-to-Desert originals 122/135 retain the sequence. |
| High contrast, same JVM | Native Settings applies Night sky, Desert, then None without restarting JVM 5408. History selection and menu colors change with the actual system palette. Native probes bind PID/HWND/DPI/palette, not a hardcoded theme expectation. |
| Restore | At 18:06:27, native HC=false, light flags=1/1, transparency=1, client-area animations=true, DPI=288. Original 149 shows normal history again and 151 shows Esc restoring Settings. |

Each of the three clipboard trials has exactly three actual trusted browser
paste events and a focused target. This is bounded ordinary Edge consumption
evidence, not proof for every application, rapid AT sequences or clipboard
writers outside the process. The previous R5b failed rapid AT trial remains
unresolved and is not rewritten as passing by these ordinary-input results.

The backed-up desktop Preview shortcut now targets the R5e EXE with no arguments
and its own icon; updated shortcut SHA-256 is
`95fef4bee0f83144101b7fc11dbe9e628db2812b5302ea4435ce56e931eb0d13`.
The shortcut itself has not yet been used for a fresh R5e launch in this retest.

Fresh installed-0.10.4 `fidelity-check`, `release-check` and `report` still return
1. Contract, direction, package, handoff and implementation authorization are
ready; binding, authoritative capture, complete parity, independent fidelity,
human acceptance and release eligibility remain not ready. The stale earlier
revision/dirty manifest is reported verbatim alongside the implementation-only
stage and missing capture. No frozen evidence, authority root or gate was edited
to turn these diagnostics green. UIOS 0.14 handoff files were hash-verified on
the Mac only; they are neither installed nor Windows-native-qualified here.

Remaining work is specifically the R5e real AT/rapid interaction regression,
lock/unlock and OS restart/login recovery, idle wake/performance coverage,
outstanding normal-theme contrast/font evidence, complete native UIOS lanes and
actual publish rejection integration. Installer and additional architecture/OS
coverage are still outside this bounded runtime pass. **Full Windows release
acceptance and final release packaging remain incomplete.**

### R5e — actual NVDA follow-up and restoration

The ordinary-session R5e process was natively quit before starting the real
portable NVDA 2026.2 with add-ons disabled and a temporary JAB opt-in only in
the isolated QA `user.home`. Before-AT and launch receipts show the property
originally absent. AT ran with R5e PID 8328 in Session 1. The collected 28-file
original manifest has SHA-256
`3dd3f7d8d7cb01bdca7a1bed17207637f88de8f98224b2ff61dd98496e093eb0`.

The actual browser fixture trial `R5E_AT_NATIVE_20260910` recorded exactly three
trusted, focused-target paste events: manual Ctrl+V at 18:26:25, history Enter
at 18:29:19, and native double-click at 18:30:57. All payload and resulting-target
hashes match. The read-only reconciliation is preserved separately. This proves
these three deliveries, not uninterrupted rapid navigation or full AT parity.

The NVDA log contains repeated cancelled accessibility calls and watchdog
recoveries, including `getAccessibleContextInfo` at 18:28:31. Correct item speech
later occurs, but the interruption remains unresolved. A later fast
Right/Left/Esc batch does not independently prove every intermediate selected
item or completed focus restoration: its immediate foreground observation can
precede the application's eventual activation/hide. Do not classify these NVDA
messages alone as a proven JVM deadlock or treat dispatch success as consumption.

Sixteen thread snapshots at approximately 18:31:04–18:31:21 were taken **after**
the failing interaction, while idle. They do not cover the 18:28 interruption
and are not a latency benchmark. Their manifest explicitly records diagnostic
perturbation. Original MCP stream `1789035751272058000` also retains its final
PNG encoding failure. A failed restoration attempt used a wrong receipt field
name and raised KeyError before deletion; the subsequent corrected attempt was
read back, rather than assuming that failed command restored anything.

At 18:39:47, the actual restoration receipt confirms: the product was quit,
only the owned QA NVDA had exited, the temporary property matched its original
launch hash, and the original property absence was restored. The user's daily
profile and unrelated accessibility settings were not changed. A subsequent
real double-click on the desktop Preview shortcut launched R5e PID 14384 with
the native EXE and no command arguments in Session 1; its later window/session
checks are a separate step, not an installer verdict.

RCU's first bounded read-only handoff completed and cleaned its own tasks and
processes. A separately authorized final Codex-client observation window runs
18:42:55–18:47:55 +08:00, with NemessixPaste guest input paused. No handoff grants
permanent ownership or authorizes input/theme/clipboard changes. After cleanup,
the Windows VM returns to the remaining product session tests.

### R5e — desktop launch, short no-recall interval, lock and OS restart

The final RCU window was actually cleaned at 18:45:55 +08:00, before its deadline:
zero owned processes and zero owned tasks remained. Its parent later confirmed
no in-flight guest calls. Its inactive run state remains as evidence; complete
disk removal is not claimed. The RCU observation did not complete its image
step and is not counted as a NemessixPaste acceptance test. No further small
handoff windows were inserted during these product session checks.

The real Preview desktop shortcut started R5e PID 14384 in the ordinary user
session. At 18:56:06, the first history recall since its approximately 18:42
startup acquired the Compose content focus; the application reported 118 ms
for that particular focus-acquisition interval. Background heartbeat and later
clipboard capture continued during the no-recall interval. This is **not** a
14-minute idle-system benchmark, end-to-end paint timing, cold-start speed,
long-sleep/resume or repeated percentile performance acceptance.

The native session trial has three trusted, focused-target paste events:
manual baseline at 18:55:44, history Enter at 18:56:38, and Right/Left/Enter
after unlock at 19:01:15. Their payload and resulting DOM hashes all match.
Original images 45/46 in MCP stream `1789037549645000000` show actual 2/50
selection after unlock, not just a successful key-dispatch response. Esc
subsequently returns to the actual Edge fixture window.

Injected Win+L did **not** lock Windows; that failed attempt remains recorded.
The separately authorized ordinary-session `LockWorkStation` request at
18:59:53 succeeded. The read-only WTS observer then records:

| Time (+08:00) | Native observation |
|---|---|
| 18:59:52.651 | Session 1 interactive, product history foreground |
| 18:59:54.658 | Session 1 locked, no foreground HWND available |
| 19:00:02.712 | Session 1 interactive again, actual Edge target foreground |

The observer does not establish who or what unlocked the session. This task
sent no unlock/authentication command and does not claim an app auto-unlock
feature. The same R5e process survived and post-unlock selection/paste/Esc
worked. No actual paste event was recorded during the observed locked interval;
this is not an exhaustive attempt to exercise every action on the secure desktop.

Pre-reboot original collection: eight files, manifest SHA-256
`3505931a6fe51ca005973c028680acb9844400472a0d1232ba56df865c9809c6`.
The two sampling tasks were intentionally stopped; their 267014 task results
are preserved as stopped observations, not successful completed 600-second runs.

The authorized OS restart was requested at 19:05:30 without a forced application
termination flag. Native boot time changed from **2026-09-08 14:24:59** to
**2026-09-10 19:07:01**. Guest-agent startup unavailability was retained as a
boot/automation observation; the VM's actual desktop subsequently returned.
No application autostart is claimed. Another real double-click of the retained
desktop shortcut started launcher 8556 and R5e process 7748, Session 1.

After restart, the history visibly retained the `R5E_SESSION_NATIVE_20260910`
item. Without recopying any source, Enter delivered that existing history item
into the new `R5E_REBOOT_RETAINED_20260910` fixture target at 19:25:14.899.
Its trusted payload and resulting target hashes match the **pre-reboot** manual
baseline. The immediate foreground query was early and still reported history;
the later original 27 independently reads the actual Edge target. Originals
30/31 show keyboard selection at 2/50 and 33 confirms Esc back to Edge.

The post-reboot native Progman bounds are 3024×1824, rather than the
pre-reboot 3600×2186. The DPI 240 (250%) probe belongs to the main window
(HWND 66604), with Edge foreground; it does not measure a visible history
window's DPI. The history window reports width 3025, one pixel beyond the
desktop bounds. The difference is retained; its cause has not been established.
No manual scale/display change was performed by this task. Normal light theme,
transparency and client-area animations remain enabled; high contrast is off.
These are bounded environment and input observations, not complete DPI or
geometry parity acceptance.

The native EXE, QA cfg and production JAR hashes were re-read after restart and
still exactly match R5e. The temporary JAB property remains absent. Post-reboot
original collection: eight files, manifest SHA-256
`a26f44bfa3ec667df3556643ece7142bf38e1677637eda267eb220d4855620b7`.
The local reconciliation compares all eight-file manifests, boot identity and
actual paste hashes; it does not manufacture a release-authoritative verdict.

The owned fixture browser window was closed, the exact verified localhost
fixture PID was stopped, the six named continuation-only tasks were removed
with readback, and the MCP input stream was closed. The installed product and
MCP service, other user applications and original evidence were preserved.
Debian remained suspended and the daily Mac app was not tested or changed.

These results close the **bounded ordinary Windows desktop launch, lock/unlock,
restart/history-retention and associated input recovery checks**. Remaining
release debt is still actual rapid AT/bridge behavior, full performance and
font/contrast/native-fidelity evidence, publish-gate integration, and the later
installer/architecture matrix. No release, tag, commit or push was made here.

The final installed UIOS 0.10.4 `release-check` and `report` were actually rerun
after these session checks and still exit **1**. Original outputs are retained
as `uios-release-check-r5e-session-final.txt` and
`uios-report-r5e-session-final.txt`, with command/hash receipts in
`uios-r5e-session-final-checkpoint.json`. They still reject the stale revision
and dirty-state binding, absent release-authoritative capture, ineligible
computed fidelity and implementation-only capability stage. Passing scoped
runtime checks has not silently removed those obligations or changed a frozen
manifest into a passing release record.


A separate read-only reviewer checked both eight-file original collections,
the 52-call and 35-call native MCP streams, and 17 original PNGs. The scoped
review agrees with the observed lock/recovery, native desktop startup after a
real reboot, retained-history payload consumption, and keyboard/Esc results.
It explicitly retains the unknown unlock source, early transitional captures,
and the 3025-versus-3024-pixel width difference without assigning its cause.
It does not approve autostart, installers, AT, performance or full release.
Report: `a11y-review/independent-r5e-session-reboot-scoped-review-r1.md`,
SHA-256 `d03342c57d576a857091af983455f522e59b89329004628b096f72cc2067aea7`.
The root independently read the report and recomputed that hash.


### Subsequent RCU M2 coordination — not product acceptance

After the completed scoped session checks and cleanup, the RCU parent was
given a separate exclusive Windows window for 2026-09-10 12:00–13:00 UTC
(20:00–21:00 +08:00), with the final five minutes reserved for exact cleanup.
The grant is confined to `M2-task-loop-20260910-01`, candidate manifest
`7b0fbd8611de10b3e1290bfc2b451af3cdfbe4bb98a8bd5d46a02940311f3193`,
and that run's temporary path/new Notepad fixtures. It does not authorize
changes to NemessixPaste, user applications, shared clipboard settings, DPI,
theme, lock/reboot, candidate recompilation or an extension beyond the window.
Any setup collaboration must use the two supplied fresh fixture files and
return actual window identities before exclusive input begins. This is a
coordination grant only; no M2 runtime success or cleanup outcome is asserted
here, and it supplies no new Windows product acceptance result.

### R5e — synchronized rapid-input/AT diagnosis and a narrow R5f fix

M2 actually handed back early at 20:02:32 +08. Its local cleanup/readback
receipts were read, and the unused remainder of that window was revoked before
product testing resumed. The only retained M2 item was the original candidate
ZIP; its long-argv transfer failed before installation or input. This failed
automation attempt is not a product failure or an acceptance result.

The next product trial, `R5E_AT_SYNC01`, ran real NVDA 2026.2 with add-ons
disabled and the isolated QA JAB opt-in. Product PID 10996/Search HWND 263270
were bound to R5e. A temporary, bounded AWT probe sampled the **same interval**
as the first failing interaction, unlike the earlier after-the-fact dumps.
The 12 original files under `at-sync-01/observed-01` were copied and hash-checked;
manifest SHA-256 is
`37aebff3954a75dd9f123dab261deb3831f3e1ca55a62482fc83b5056e0551ad`.

- At 20:28:35.348, an immediate Right still reached the old Edge editing
  context. The app confirmed native foreground at .596 and combined content
  focus at .663. These are different milestones, not paint latency.
- NVDA recovery/cancellation at approximately 20:28:35.914–36.283 overlaps
  actual EDT samples doing changing Compose/layout/Skia work. There is no
  evidence of a sustained EDT lock in those samples. Nor do discrete samples
  rule out every gap or bridge-worker problem.
- Two later Right gestures, 132 ms apart, produced both actual AWT key pairs;
  NVDA read the third selected item. Original PNG 34 subsequently shows 3/50.
  PNG 34, the later Left/Left/Enter paste, and Esc all occur **after** the
  65-second sampling interval; do not present them as synchronized stacks.
- The actual trusted product paste at 20:29:57.803 matched the manual baseline
  in MIME, event bytes and resulting target text/HTML hashes. Esc returned to
  the fixture. Further NVDA cancellations remain; successful delivery does
  not close the full AT/responsiveness obligation.
- Probe startup itself incurred class-linking work on EDT. This is diagnostic
  evidence, not an uninstrumented performance benchmark. Queue limits, absent
  named bridge-thread samples and early/stale screenshots remain documented.

One specific defect was captured at 20:28:35.302800: the Compose collector's
target-app label lookup synchronously entered the EXE version/resource-name
resolver on EDT. The independently reviewed **three-file mechanical delta**
moves only that lookup to the existing IO dispatcher, keeps the Flow identity
stable, cancels superseded mappings and rejects a late label for an old target.
The original null/fallback, captured paste target, payload and focus routing
remain unchanged. Synchronous native work is not forcibly interrupted; a new
label may still wait for an old call to return. This is not a complete NVDA RCA.

Five focused host-JVM tests pass with no failures/errors/skips: off-collector
execution/null, old→new, old→null, cancellation during blocking lookup, and
missing-name fallback. The initial test compile failure is retained separately.
The final source manifest/result/XML are in `target-labels-r2`; the source was
unchanged across that successful run. Desktop-test ktlint ran; desktop-main
ktlint's valid cached result was reused. These are **Mac-host JVM tests**, not
Windows-native acceptance.

The source archive for R5f has SHA-256
`1e55bae866f0e1065448ee5dc4aff910c421ee1dc1642cf27401980bf6a11efe`;
its 74-file cumulative patch manifest has SHA-256
`f61c07552fdb7d16d712af01570e736866f42fe604134e904395f5782effde6c`.
At 21:02:53 the guest staging receipt verified 1647 total source files after
backing up the three-file delta. **This stages source only: R5f has not yet been
built, installed or natively accepted at this checkpoint.** R5e installed bytes
and every earlier failed observation remain preserved.

Independent reports, read and rehashed by the root:

- `a11y-review/independent-r5e-at-sync01-observed-review-r1.md`,
  SHA `5be75b25cf837ab7089269d9b16573169a8c104b1312755ef84ecd85dde6e926`.
- `a11y-review/independent-windows-target-labels-mechanical-review-r1.md`,
  SHA `e3467100e6c9490bb2359e762f1f846e4cc092562ac15097159a36e46613cf9a`.

At 21:06:07, readback confirmed the diagnostic JVM, owned NVDA, fixture server
and fixture browser had exited; the single attach task was removed and the
QA JAB property restored to its original absence after exact hash verification.
The product cfg is unchanged. The failed Run command (first character omitted)
and first noninteractive Stop-Process prompt failure were retained, rather than
reported as successful cleanup. Corrected cleanup receipt SHA is
`1a19fba9c10b6c2843c147ad945fe0685148e1ca10163d57e451e101199d6442`.
The final native input stream was closed normally. The app remains stopped
while the separately authorized RCU slot owns the guest.

### RCU M2 r2 coordination checkpoint

After an independently reviewed local transport repair, the RCU parent was
authorized for a new, non-overlapping **21:10–22:10 +08** window, run
`M2-task-loop-20260910-r2-01`, manifest
`c7ec9806a491793fb5448151f27cf4ff9967a7e4c206df9186cef2ed3b28f452`.
The grant remains limited to its new temporary directory, Limited Rust service,
two new Notepad files, bounded actual-model/readback and exact cleanup; the final
five minutes are cleanup-only. No theme, clipboard-sharing, business-app,
lock/reboot, on-VM recompilation, replay or deadline extension is authorized.
The root provides only one explicit two-file Notepad setup when requested.
Product input and Windows builds are paused during this slot, not run in
competition. Installation/runtime success has not been inferred from the grant.

Formal UIOS, complete AT/performance/native fidelity and actual publishing-path
enforcement remain separate outstanding work. No commit, push, tag, installer
or release is claimed by these source changes or coordination receipts.

Fresh installed-0.10.4 `release-check`/`report` after the R5f source checkpoint
both actually exit 1. Original outputs and command hashes are retained in
`uios-r5f-source-checkpoint.json` (SHA
`e1cc723d2f7078184e0052370c918b3741576f23ea25a26973c63396d8efb416`).
The same stale revision/dirty binding, missing authoritative capture and
implementation-only capability stage remain; no frozen evidence was edited.


### RCU r2 early handback and resuming R5f

At 21:25:16 +08, RCU r2 stopped before Rust/bootstrap/model input. The actual
installer passed, but Notepad restored four old tabs; the new decoy opened in
that old window, not an isolated fixture window. Only the new decoy tab was
closed, without edit/save; baseline was never opened. HWND394290/PID7524 and
the old tabs are preserved. The setup did not pass. The frozen bootstrap also
required more than 50 minutes remaining, so its own fixed budget prevented
starting once setup extended beyond the first ten minutes. No runtime input
success or failure is inferred from this orchestration limitation.

The root read and rehashed the actual cleanup/result/setup-return files. The
cleanup reports zero owned processes/tasks and no forced process termination,
retaining evidence and both fixtures. SHA:
`19388f8969a2e679d1e9caf3745800399bbfd54ac2d883bc54a3b17b11cdd897`.
RCU explicitly returned the guest, promised no further calls for the run, and
the unused remainder of the grant was revoked. Product build/input then resumed;
no repeat trial-install slot is allowed to interrupt in-progress R5f acceptance.

### R5f actual full-suite failure and separately scoped R5g

The Limited interactive R5f build actually stopped at tests, not packaging:
Python tests passed, ktlint passed, and 263 native Windows XML suites contain
2279 records = 2233 passed + 6 failures + 40 skips, zero errors. All five new
WindowsTargetLabelsTest cases passed. The original 271 collected files have
collection manifest SHA `1b3cda085f11df60e218e5990affa28a6ee94487c06da70c024d7c07a8defb01`.
These failures are preserved, not retried in-place or relabeled as a pass.

Independent original-file/source review identifies five failures while creating
real symlink fixtures without the required Windows privilege. The sixth runs
the test's intentionally simulated macOS CLI install path: symlink creation
fails, then the expected macOS `osascript` does not exist on Windows. The real
Windows CLI branch writes the user's PATH instead; it does not use that install
path. The migration test failed before invoking its root-symlink rejection
assertion. This does **not** establish normal-user migration of a directory
containing internal symlinks, which remains a distinct unverified path.
Independent report SHA: `1292bf44ee4c011c33946493e794a997bd84e37f7856c4a6e41b99864f42c594`.

At 21:55:12 +08, a new, one-hour-bounded R5g build/test task started with a
Highest interactive token. Source manifest bytes and build commands are exactly
the R5f bytes; no production/test code, assertions, skip annotations, Developer
Mode, global privilege or security policy changed. R5g uses a new output directory.
The same packaged JDK actually created, resolved and removed its own isolated
symlink fixture. Both wrapper PID6860 and Java preflight PID5656 were observed
as the expected user SID, Session 1, High integrity 12288, elevation 1, UIAccess 0.
The wrapper also samples an actual descendant GradleWorkerMain token; that
observation, when present, is only for the recorded worker, not an assertion
about every future Java process. GUI installation/launch is separate and must
use an ordinary Medium/no-elevation token. No GUI is launched by this task.

The independent wrapper review notes that an observer exception does not itself
stop the already launched child build. Accordingly, neither `wrapper.exit` nor
the scheduled-task return alone is treated as proof of build completion or
cleanup: the actual runner result, XML and owned process readback are required.
This is a test-environment precondition repair, not a request for application
elevation and not a Windows runtime or formal release pass.

The actual first Java test worker was sampled at 21:58:52: PID5272,
Gradle Test Executor 1, the expected project/JBR command line, descendant of the
R5g runner, High 12288/elevation 1/UIAccess 0 in the same user/session. A separate
current JDK/base-manifest hash observation is recorded during R5g; it does not
retroactively prove R5f toolchain identity. Independent wrapper source report:
`c45ac9afe6ecc987e2a565647cdf876828e1dd2aea74bac3da0805504d76f439`.

During the elevated tests, Windows displayed a firewall prompt for that exact
build-JDK `java.exe`, not NemessixPaste. The path was expanded and inspected,
then the prompt dismissed with Escape; public/private inbound access was not
approved. The tests continued. Original native stream
`windows-1789048822305790000` preserves the prompt, expanded path and actual
foreground change back to the build console. This is not a product permission
flow pass or evidence that no native UI occurred during testing.

### R5g completed build and ordinary-user native regression

R5g completed at 22:04:48 +08. Python's 29 packaging tests, ktlint, the full
263-suite desktop run, createDistributable and package verification passed.
Independent comparison confirms all 2279 testcase identities are unchanged from
R5f: only the original six failing cases now pass, and the same 40 skips remain.
Build collection SHA `619c68bb2b4ea2b5ce1984283ac6909e797eb05d4ceb87fb12abe54c3cd70877`;
preflight collection SHA `8cd1fe46e3daaf96819a4ecb1cdc10f7e6fda93b8589b4e77d109cb37e59bc61`.
Independent original review SHA
`2cf38171ce0a9b7c40e80939660a0fae2197afeb75d8bd1dbfe91c399c1c0933`.

At 22:07:13 the isolated QA profile, database and desktop shortcut were backed
up, and the new image staged. All 490 files were checked against native build
hashes, with only the documented QA user.home change to the cfg. At 22:08:31
the Preview shortcut was atomically updated from R5e to R5g. The initial native
desktop capture still displayed its previous position; early clicks/Enter there
did not launch the application. These unsuccessful actions are retained.
A fresh capture showed the relocated shortcut at the upper left. Selecting that
real icon and pressing Enter successfully launched the new native executable.
This is a desktop-EXE launch, not a CMD requirement or Setup installer pass.

The actual launcher PID9240 is a child of Explorer PID6504; product PID3004 is
its child. All three tokens were read as Medium integrity 8192, elevation 0,
UIAccess 0. Product executable SHA is
`66879fee42357e675840a6d7a9ca245a0113bc60ba8ba893d950fa25fa1a03ff`;
the new app JAR SHA is
`6ac6f463110a3777842b1055d79fa3437ff0b65365ba5c1eac82351b8e895d22`.
The QA cfg SHA is
`3b1a03b327bf6c4485af21cc618d24f1ded307468561e84fe0ebe045c08f4dd9`.
JAB temporary startup opt-in is absent; no AT agent/NVDA was started for this run.

The new product path also prompted for inbound firewall access. Unlike the
build-JDK prompt, initial Escape did not visibly dismiss this product prompt;
the later native Cancel click did, as shown by the original before/after images.
No Allow action was performed. This limits this run to local clipboard tasks,
not a cross-device network-permission or sync test.

The same ordinary JVM completed three local synthetic browser tasks. Each used
actual source selection/Ctrl+C and actual browser paste, never a clipboard API
or script-assigned pasted target. For **plain text, Link and HTML**, manual
Ctrl+V, history Enter and history double-click produced **nine trusted paste
events**. Event text, HTML bytes, final target text/HTML, and applicable bold,
italic, preformatted whitespace and href shape hashes all match each task's
manual baseline. For both Link product actions the item was deliberately second,
behind an independently copied five-character `https` text item: keyboard
selection/Enter and double-click each pasted that Link successfully first time.

Native PNG57 shows Right moving selection to item 2 without clicking history;
Left followed by Enter pasted item 1's exact current plain-text payload.
PNG94 binds the selected second Link before Enter; PNG110 binds the second Link
before double-click while the first item was selected. Product log operations
and actual browser receipts agree. Final history invocation/Escape returned
foreground to the same Edge HWND and did not add a paste event (still nine).
The earlier first-open screenshot PNG55 is a stale browser frame despite a
native focused history HWND; it is retained, not used as current UI evidence.
The existing 3025-pixel history versus 3024-pixel desktop difference remains.

Final native collection SHA
`f7b0f399a6e082b595694e6fc867fb7a6e04f921b262b1a353a0732a3e2c1598`.
Raw browser JSONL SHA
`c3bdeea0c50a48632f3b4c1be087952fe517c317a31987b4f954d39fcc2cc174`;
derived reconciliation SHA
`0d06a1934807d7cbcde3c0e727cea719f90412943ce3893168f4ba6c5e34cb0e`.
The original native stream `windows-1789048822305790000.json` and its host timing
file were closed normally. Host tool round trips are not application latency.

At 22:42:14, readback confirms both completed build tasks were removed, no
build-JDK Java process remains, only the exact owned fixture server was stopped,
and port 18884 is no longer listening. The owned Edge fixture was closed through
Alt+F4. The R5g product remains running as the same ordinary user. Its 490 image
files were rechecked after native testing. Debian is still suspended; Mac's daily
application was not operated/replaced. Prior unrelated Notepad tabs are untouched.

This closes this candidate's ordinary local clipboard/input regression and
same-source build, **not** rapid NVDA/JAB stability, a cold/idle performance
benchmark, every display/contrast cell, user PATH installation, migration edge
cases, architecture/OS matrix, Setup install/uninstall or formal release.

Final native input stream has 147 tool calls, empty stderr, SHA
`5ffd0610894a34548a9d40b53e8c4fc5a9e28c8cd5afb3e089ffb88a4cc7765f`;
its host-timing file SHA is
`5bd4f3b41b071b5a0faf06edeb041e9ee8c292eb91033a75758fbc8cde42ae76`.
The final cleanup record SHA is
`a3c5632e41602726327cb299b778de55a3319978ded545bf62c4065909323a82`.

Fresh installed UIOS 0.10.4 `fidelity-check`, `release-check` and `report` each
actually exit 1 after these native results. Checkpoint SHA
`1dd6ac6e35d7fc7de5ac069f61b8873c4a65f167bfdcbcbef70e2bd50bb8904e`.
Fidelity acquisition is stopped by the unprovisioned system trust-root path;
the workflow also lacks a complete all-lane release-authoritative native broker.
This is not addressed by creating an arbitrary trust root or using these local
MCP screenshots as authoritative inputs. Legacy evidence revision/dirty binding
is stale; implementation binding, complete parity, independent formal fidelity,
bound human and release gates remain not ready. Contract, selected direction,
design package, handoff and implementation authorization remain ready.
The implementation-only stage and all inherited macOS/Windows/Linux obligations
are unchanged. The successful scoped Windows results do not erase those debts.

The native log also retains a real `cannot open system clipboard` error at
22:20:26.687 in the clipboard-read/backoff path. Subsequent collection and this
run's nine content checks succeeded, but neither that recovery nor the matching
paste results justify claiming an error-free runtime or changing the log level
to hide it. Independent native review explicitly retained this observation.

Final independent native original review was read and rehashed by the root:
`a11y-review/independent-r5g-native-scoped-review-r1.md`, SHA
`056e77f3c033e90f77a6ad29d9035d6573ddd3cee75e7ec435cad9644104baa8`.
It confirms the scoped nine-paste/input result while retaining the failed early
launcher actions, firewall cancellation sequence, clipboard-read error and
synthetic invalid-domain preview warnings. Its local independent binary scope
is 49 JAR hash records plus exact cfg reconstruction, not physical rereading of
all 490 guest files. It does not close AT, performance or formal release gates.

## 2026-09-11: RCU r4 handback and separately verified owner recovery

This is automation-tool housekeeping, **not additional NemessixPaste acceptance**.
The exclusive `M3-native-20260911-r4-01` allocation was revoked on early handback.
Its parent reported `observed_package_origin_untrusted` before launch, activation,
input, capture or the main model task. The original cleanup transport exited 255
with guest execution unknown; its original independent audit found zero processes
and two tasks. Those original results remain unchanged, with no `closed.json`.

After handback, the owner separately enumerated the two actual root-path tasks,
verified their run-specific executable/actions, ordinary-user principal and idle
state, and retained their complete XML. Each removal rechecked the XML SHA and
`Ready` state before unregistering that exact task. Fresh subsequent queries at
2026-09-10 20:07:18 UTC confirmed zero r4 tasks and zero r4 candidate processes.
All 17 retained files still matched the original audit's paths, sizes and hashes.
No process was killed, no user window/tab was manipulated, and no R5g, VM-global
or other-run cleanup was performed. The older r2 independent-audit gap remains
separate and unresolved.

Owner evidence: `build/verification/windows-release-20260911/rcu-r4-owner-recovery/`.
The `evidence-manifest.json` SHA-256 is
`91f0fd8b05155296b04f58a6473b2d5a2999530afc3fded54a019611f616c49b`.
This recovery does not turn the original tool cleanup or preflight into a pass,
and does not close any AT, performance, UIOS fidelity or product release gate.

## 2026-09-11: RCU r6 transport failure and separate owner recovery

The r6 allocation was revoked on early handback. Original receipts read back by
the owner distinguish `PrlJob_GetResult` for start-preflight from
`PrlJob_GetRetCode` for cleanup. Both exited 255 with guest execution unknown;
no application-preflight RPC or main model task ran. This is not a new native
flags/pin rejection, and the .7 native compatibility remains unverified.

The original audit reported zero processes and one task. The owner separately
enumerated the actual r6 bootstrap task, verified its exact executable, root
TaskPath, ordinary-user principal and idle state, retained the XML, and rechecked
its SHA and `Ready` state immediately before unregistering that exact task.
Fresh queries completed at 2026-09-10 21:55:21 UTC: zero r6 tasks and processes;
all 16 retained files still matched the original paths, sizes and SHA hashes.
No process was killed or user window manipulated; other runs were not touched.
The original parent failure evidence and absent `closed.json` remain unchanged.

Evidence: `build/verification/windows-release-20260911/rcu-r6-owner-recovery/`.
Its `evidence-manifest.json` SHA-256 is
`442c75fa0c23f435bba62fbc8e388f7bc13637b6c950ddb67c4de0759e3574e7`.
This is post-handback owner recovery only, not successful original tool cleanup,
native application acceptance, or closure of any NemessixPaste release gate.

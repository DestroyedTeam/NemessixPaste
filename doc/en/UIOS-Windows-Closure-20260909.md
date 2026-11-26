# Windows acceptance closure and UIOS infrastructure boundary

This is a work checklist, not a passing release receipt. Product targets remain
macOS, Windows and Linux; execution is serial Windows → Debian → Mac.

Latest checkpoint: see **R4 theme correction and 0.10.2 native acquisition** below.
Earlier sections are retained candidate-specific history, not current pass flags.

## Actual UIOS blocker, not just missing screenshots

The earlier investigation used `0.9.0+codex.20260909081451` on September 9.
The earlier `0.8` investigation failed contract verification because
`/Library/Application Support/UI Quality OS/trust-root.json` is not provisioned.
The frozen contract pins a specific trust-root digest; generating a replacement
key or editing that pin would not legitimately complete this gate.

Version 0.9 supplies owner-run enrollment/request tooling, Windows CNG signing
components and a raw Windows app-window observation component. The Windows
packages are cross-compiled candidates, not yet guest-runtime-qualified here.
The shipped authority/capability references explicitly do **not** claim a
validated full-lane release broker. Explorer-owned tray acquisition, Compose JAB
acquisition, complete environment/font/symbol bindings and all required fidelity
lanes still need their appropriate adapters and independent enrollment. Actual
CrossMacro Windows screenshots, native UIA/JAB observations, process/build hashes
and trusted browser paste receipts remain local evidence, not an enrolled,
externally attested release capture. No owner signing ceremony was performed.

Product-side work must continue while those infrastructure obligations remain
explicit. No test-mode root, self-issued release signature, forged human receipt,
expanded comparison tolerance or edited frozen baseline is an acceptable fix.

## Frozen tray scope

Active design: `nemessixpaste-tray-b-20260907-r2` (implementation-only).
Its Windows cells are `tray-icon` × `idle-light`, `idle-dark`, `high-contrast`.
Each requires visual, geometry, semantic, tokens, content, assets, interaction,
motion, accessibility and focus observations. A keyboard-opened clipboard shelf
alone does not prove the tray button's native accessible name, role, actions,
keyboard reachability, contrast, or origin-focus restoration.

The design references are provisional headless Skia renders, not verified
Windows-native references. Runtime obligations must be resolved through an
explicitly reviewed new design/candidate binding; not by changing the old
implementation-only receipt into a release receipt.

On 2026-09-09 the owner further approved reuse of Tile N on all app surfaces:
“是的，应该统一，任何地方”. The existing glyph is reused unchanged. Asset exports
and wiring are implementation work; this approval is not broader runtime
acceptance. Keep the old tray package/selection intact and explicitly account
for the added launcher/window/About surfaces before any full UIOS release claim.

## Product-side checklist

- [x] Observe unlock before injecting input: no deferred history shelf.
- [x] First post-unlock hotkey, Right and Esc without a history click.
- [x] First post-unlock selected-item Enter: actual trusted Edge paste, exact
  synthetic sentinel hash and returned target focus.
- [x] Current R4 Unicode-format/brand candidate: native build, targeted tests,
  package identity, isolated installation and scoped runtime regression. This
  does not mark R4 as the final fully accepted release candidate.
- [ ] Native format names, exact text whitespace, CF_HTML content and offsets,
  wrong-owner/wrong-sequence rejection, image/file mixed-format regression.
- [ ] Reboot/login/autostart, native Quit/reopen, lock/unlock on final candidate.
- [ ] Tray light/dark/high contrast, primary and secondary actions, keyboard
  invocation/Esc return, accessible name/role/actions from the actual OS.
- [ ] Application window/About/Explorer/launcher N artwork on final candidate.
- [ ] Settings/history scale, focus traversal, explicit search/editor behavior,
  reduced motion and native assistive-tech observation.
- [ ] Measured end-to-end cold/warm/idle presentation/selection/paste latency;
  focus-only log duration is not the whole user-visible latency.
- [x] Current R4 source/build/installation/observation hash index for local QA;
  Windows x64-under-ARM64-emulation remains distinct from native x64 or ARM64
  acceptance. Formal immutable candidate/enrollment is still pending.

## Infrastructure closure required from UIOS

1. Supply an actual OS capture broker with protected enrollment, provenance,
   exact build/PID/window/geometry binding and the required lanes. Preserve the
   distinction between host screenshots and guest-native acquisition.
2. Provision a real independent trust/enrollment chain through the supported
   owner/admin ceremony, rather than using the implementer's signing material.
3. Resolve the staged design's native-reference/capability debt through normal
   review/freeze, then bind a fresh immutable candidate and all required cells.
4. Recompute parity, obtain independent review and owner task acceptance bound
   to those exact roots, then run release-check. Other platforms are still
   required; scheduling them later never makes the product Windows-only.

An isolated review was requested in this pass, but its agent failed at startup
with an unsupported-model error and produced no review. Independent verifier
status therefore remains pending; the implementing agent does not substitute
its own opinion for that review.

## Native accessibility investigation — same Windows session

At 15:39 on 2026-09-09, a compiled, read-only .NET UIAutomation client in user
session 1 observed the real Explorer-owned tray button: accessible name
`NemessixPaste`, role `Button`, keyboard focusable, enabled and onscreen, with
Invoke and ScrollItem patterns. This is actual OS metadata, not an invoked
action or a complete screen-reader acceptance result.

The Compose main window exposed only `SunAwtFrame` and `SunAwtCanvas` Panes to
UIA. That is not evidence of an empty Java semantic tree. The shipped runtime's
`release` file proves `jdk.accessibility` was omitted, both native JAB DLLs were
absent, and the user's JAB preference was not enabled. The framework's
[Windows accessibility instructions](https://kotlinlang.org/docs/multiplatform/compose-desktop-accessibility.html)
require the JAB module and an enabled bridge. Packaging now includes that module
on Windows; the package verifier rejects missing modules or empty/missing native
bridges. A real JAB tree and native assistive-tech interaction are separate
checks, not inferred from this packaging fix; initial JAB results follow below.

The first PowerShell-file observer was rejected by the guest's existing script
policy. No policy was changed or bypassed. The subsequent compiled native
read-only observer completed normally; its temporary interactive-user scheduled
task was removed. Raw observations and the failed attempt are both retained
privately. The UIOS task was notified that Explorer UIA tray evidence and app
JAB evidence need separate ownership and acquisition bindings.

## Actual module/brand runtime and remaining focus defect

The `unicode-brand-accessibility` Windows package built, passed its native
package guard and reused 130 unchanged targeted JVM/native tests (all passing).
The prior Unicode/brand build actually reran those tests; the accessibility-only
packaging build's Gradle `UP-TO-DATE` result is not a second execution. The module
guard's 29 Python tests also passed. Native normal-user shortcut launch, About
and tray N artwork, and both packaged bridge DLLs were observed on that package.

With a reversible JAB opt-in **only in the isolated QA home**, an actual native
JAB client read Devices/Pairing tabs, controls, action metadata and editable
search text from JVM PID 6592. A subsequent windowless client read 34 history
semantic nodes without stealing foreground focus. Launching the first observer
with `python.exe` had opened a console and hidden the shelf: that failed capture
is excluded, not called a product paste failure. `pythonw.exe` corrected this
observer interference. None of this substitutes for NVDA/JAWS task acceptance.

The exact tagged HTML control `BRAND_U1` passed at 16:54:39: trusted Edge paste,
returned target focus, event text/HTML, final DOM/text, bold/italic/pre/link hashes
all matched its distinct 16:50:09 native baseline. A mouse click was required to
restore card focus first. At 16:51–16:52, native foreground status was true but
Right and Enter did not act; global Escape still hid the window. The application
log claimed focus success with `owner=ComposeWindow`, i.e. the frame rather than
the Compose keyboard component. Therefore **keyboard-first recall is not passed
on this candidate**. A focused correction rejects frame-only acknowledgement
and requests a ready content descendant instead; its new build/runtime evidence
must be checked separately.

The old baseline-to-itself HTML comparison is explicitly marked invalid and
retained. The tagged comparison requires distinct timestamps, case/trial identity
and an incremented trusted paste count. Earlier byte-exact native CF_UNICODETEXT
and CF_HTML fragment/content observations remain valid for their own candidate;
CF_HTML header serialization is not claimed byte-identical.

## Recomputed 0.9 gate result

On September 9, `release-check`, `report` and `fidelity-check` each returned 1.
Implementation is authorized only under the retained `implementation_only`
stage. Current implementation binding, complete parity evidence, independent
verification, candidate-bound human acceptance and release eligibility are all
missing. The evidence manifest is stale (`d30a0735...`, clean) against current
`ff43fffc...` plus dirty changes; all nine tray cells lack verified captures.
Raw outputs are retained in `build/verification/windows-serial-20260909/uios-0.9/`.
No frozen baseline, policy, signature or pass flag was edited to remove a failure.

## Content-focus candidate — 18:06–18:51, not the final Windows candidate

The `content-focus-r2` candidate actually reran **132 targeted tests**, with zero
failures/errors/skips; ktlint, 29 Python package tests and the real native image
guard passed. Its application JAR SHA-256 is
`1268346626b75feae5d8e9957c44eb30513f5f67f735caa6084b603494cd7efb`.
Native shortcut launch ran PID 15160 in normal user session 1. It is Windows x64
under Windows 11 ARM64 emulation, not two separately accepted architectures.

Observed through genuine guest-native MCP input and browser paste events:

- First invocation / first Right / Enter selected the second HTML item without
  a history click. A windowless JAB observation independently read that item's
  focused/selected state. Logs identified `org.jetbrains.skiko.SkiaLayer$1`, not
  `ComposeWindow`, as the AWT content owner.
- Three consecutive reopen / first Right / Esc cycles returned to Edge.
- `FOCUS_R2_H1`: event text, HTML, final DOM/text and bold/italic/pre/link matched
  the distinct native baseline exactly.
- `FOCUS_R2_L1`: non-first Link double-click and context Paste Plain Text each
  delivered on their first activation. The 91-byte URL, including literal and
  percent-encoded entities, matched the native control in both cases.
- `FOCUS_R2_P1`: tabs, leading/trailing spaces, blank lines, Chinese/emoji and URL
  text matched native Ctrl+V (event text 167 bytes and identical resulting DOM).
- `FOCUS_R2_H2`: HTML context Paste Plain Text matched native Ctrl+Shift+V:
  101-byte text, no HTML flavor, identical resulting DOM and no rich-format nodes.
- Image: native baseline and history Right / Enter each delivered one image;
  96×64 RGBA pixel SHA-256 matched. PNG encoding was 385 versus 261 bytes, so
  compressed-file identity is **not** claimed for browser image copy.
- The running candidate's Tile N tray was captured in Explorer overflow (347).

Raw records, native build/install hashes and comparisons are retained privately
under `build/verification/windows-serial-20260909/content-focus-r2-results/`.
They do not replace formal UIOS attestation or human/screen-reader acceptance.

### New blocking Explorer result, preserved rather than averaged into a pass

At 18:39:52, invocation from Explorer HWND 2688138 displayed the shelf but native
foreground acquisition failed. At 18:39:54 the application truthfully logged
`confirmed=false`, and the first Right did not select the second card. Clicking
the File card then pressing Enter hid the shelf, but two synthetic files appeared
on Desktop instead of the empty Explorer target folder. Both file bytes/names
were intact. The foreground observer now reported Progman; the Windows manager
had been using a continuously changing foreground record as the paste target,
rather than capturing the invocation's window. This is a **failed destination
and keyboard-first case**, not passed file acceptance.

The exact two synthetic Desktop outputs were hash-checked and moved into the
private fixture's `misplaced-desktop-output` directory; no unrelated files were
removed. The current fix captures HWND/process/thread before presentation,
attaches the calling EDT (not merely the two native window owners) during the
single activation attempt, and suppresses paste when identity/foreground cannot
be confirmed. Seven focused regression cases were added. A new `focus-routing`
Windows build and fresh runtime acceptance are required; earlier Edge/image
passes do not establish this new build's correctness.


## R3 native routing closure and 0.10.1 acquisition — 20:17 onward

The `focus-routing-r2` build passed 139 targeted tests and repaired Explorer
routing, but **tray-origin recall still failed**: Windows 11's
`TopLevelWindowForOverflowXamlIsland` was recorded as the destination rather than
the application behind the notification overflow. That native failure is kept.
R3 excludes exactly the four Windows notification-host classes, without excluding
Explorer/Progman/browser/editor windows or weakening target identity checks.

R3 source manifest `2df78d9ac706c6babe4c4b77e5f1b2c4e5fa0ec8ee94b36a59c8b01efad20a9e`
binds 44 modified/new source paths. Native Windows testing actually reran
**141 targeted tests, zero failures/errors/skips**, plus 29 Python package tests,
ktlint and the packaged-runtime guard. The installed application JAR SHA-256 is
`5911accc6df9587eb581a044c793b2cd8411a5b7d0989a157f9e42e6f4c4fc86`.
Native Explorer launch uses the actual EXE, not a CMD wrapper; JVM PID 4108 is
session 1. The original QA profile, database and shortcut were backed up after
R2's native Quit. No Mac or Debian installation was changed.

Fresh R3 native results (not rolled forward from R2):

- Tray primary click, first Right and first Enter paste a non-first Link into
  the originating Edge input. The distinct native baseline and two real product
  paste receipts have identical 98-byte URL text and resulting DOM hashes.
  Literal `&amp;` and percent-encoded entities are preserved. Esc restores Edge;
  the global-shortcut entry also passes on the same current candidate.
- Explorer first Right/Enter copies two files into the selected empty target
  directory, not Desktop. Names including Chinese/spaces and both file hashes
  match the distinct native Ctrl+V baseline exactly.
- Tile N is visible in the native firewall identity prompt, tray overflow and
  About footer. About is checked in both app Light/System and app Dark themes.
  The native shortcut's target and icon location point to the R3 EXE.
- At DPI 240, actual native high-contrast `Night sky` was enabled through Settings.
  The tray/native menu remains visible and the menu adopts system colors, but
  the Compose main page remains light. **Main-UI high-contrast adaptation is a
  failing/missing behavior**, not closed by the tray observation.
- Normal OS dark-theme selection is disabled by Windows activation state. No
  activation bypass was attempted. App Dark is a separate tested state, not a
  substitute for the system-dark tray cell. Dark history first Right and Esc
  work, but Settings/Close icons incorrectly inherit black. A mechanical
  token-wiring correction is in `theme-icons-r4`; its acceptance is separate.
- Native environment/JAB observers in the same normal user session returned
  without changing foreground HWND. This establishes acquisition, not a real
  screen-reader task pass. OS contrast was restored to None; native readback
  confirms highContrast=false, AppsUseLightTheme=1, SystemUsesLightTheme=1,
  transparency=1. App theme was restored to its original System choice.

Private evidence: `focus-routing-r3-results/focus-routing-r3/` beneath the
Windows serial verification root, including `link-hotkey-tray-comparison.json`,
`file-product-comparison.json`, staging/build receipts, original logs and native
high-contrast/restored-light observation directories. Screenshots remain in the
MCP transcript. No full-suite, native Windows ARM64, other-platform or overall
Windows acceptance claim follows from these scoped results.

### Actual UIOS 0.10.1 collector feedback

Cache `0.10.1+codex.20260909124539`, x64 probe manifest SHA-256
`853d6020b55f3e206703ffc2a61b0617db9552268718acb2b02dfa5e91c81b5e` was
checked against the plugin delivery before use. The real R3 package was exported
and hashed; the request uses the fresh PID and actual TRAY owner 263558/UID 1000,
verified from the runtime dependency and native GetRect. No key was transferred.

The first explicit native request still failed exact-name matching. The new
trace establishes why: Explorer's actual Button Name is `" NemessixPaste"`,
including the leading U+0020. The request expected `"NemessixPaste"`. The native
bounds, PID/session and Button role were otherwise correct. A new request binds
the **observed exact name**, without trimming or weakening ownership/uniqueness.
Its three native 100x100 frames were acquired and the trace reached capture.ready.

Both failure and success paths then exposed a collector defect: Program.Main
reads diagnostics.jsonl for hashing while its writer still prevents that read.
Windows Application Event 1026 records the IOException; exit 0xe0434352, no final
observation/error receipt. Thus this is **not a completed native producer pass**.
Both attempts leave the original foreground HWND unchanged. Raw traces and
failed attempts remain in `uios-0101-native-results/`; the UI OS maintenance task
received the exact native cause and is correcting its writer lifecycle only.

All three current 0.10.1 checks (`release-check`, `report`, `fidelity-check`)
return **1**. Outputs are in `uios-0.10.1-gates/`. Implementation-only authority,
stale exact-candidate binding, missing authoritative capture/parity, independent
review and bound human acceptance remain separate obligations. Native reference
mappings, executable per-lane producers, protected broker integration and owner
custody are not solved merely by installing a signing root. No frozen contract,
tolerance, trust pin or release flag was changed.

## R4 theme correction and 0.10.2 native acquisition — 21:21–21:55

The R4 delta explicitly wires history Settings/Close `IconButton` content colors
to the existing `searchOnSurface`/`searchSecondary` tokens. It introduces no new
palette, layout or action. The source manifest binds 46 paths, SHA-256
`5e7bfa805ab164138b1d2df3a04b98018a48b6e392605e371033916c57221bdb`;
all 46 files were rechecked unchanged after native acceptance. The actual R4
Windows build reran **152 targeted tests, zero failures/errors/skips**, 29 Python
package tests, ktlint and the packaged-runtime guard. This is not a full-suite
claim. Application JAR SHA-256:
`2a8cbe11d949081f8a9ef15f122c0fa432de1d712e57c32f6532c738a6cd7832`.

The QA native EXE/shortcut runs version `0.0.1-preview.2`, not a CMD launcher.
The initial R4 JVM PID was 14144 in normal session 1. Observed on this candidate:

- Dark history Settings/Close now render with light glyphs. Actual Close restores
  Edge HWND 1376714, and actual Settings opens the General management page.
- In Dark, the first Right selects the second HTML card without a history mouse
  click; first Enter pastes into the original Edge target. `THEME_R4_H1` has a
  distinct native baseline at 21:16:57 and product receipt at 21:34:10. Event text
  (101 bytes), CF_HTML exposed to the browser (1605 bytes), final text/DOM,
  bold/italic/preformatted whitespace and link value all match exactly.
- System/Light history glyphs, first Right and Esc also work. App theme is
  restored to System; the previously restored OS high-contrast None remains.
- After native Quit and removal of only the exact QA-created JAB opt-in file,
  the same package was relaunched through its native shortcut at 21:46:04.
  JVM PID 16304 has no AccessBridge modules loaded. Its first non-first-card
  Right/Enter paste at 21:48:05 again matches the baseline; reopening, first
  Right and Esc also restore Edge. No dependency on the diagnostic bridge is
  inferred merely from a restart: both the absence and actual task are recorded.
- Fresh R4 About renders Tile N and version `0.0.1-preview.2`; native tray also
  renders Tile N. Launcher/icon-location binding is retained. This is Windows
  observation, not a claim that Mac/Linux installations have been updated.

MCP transcript `windows-1788960737993499000`: images 9/25 show Dark glyphs,
33 the Settings outcome, 39 the System restoration, 44/46 Light selection,
71/73/79 post-restart selection, 87/90 About version and Tile N. Early screenshots
4/6 lagged the rendering state; the full input trace is retained rather than
using a stale screenshot to infer a dropped key or end-to-end latency. Product
logs and subsequent selected indices corroborate the key sequence. Focus-log
milliseconds are not a complete cold/warm/idle latency campaign.

### Completed raw acquisition, not formal release promotion

UIOS cache `0.10.2+codex.20260909131910`, x64 probe manifest
`be13a755981156cb1b9a5ba7fa41189846f20dcbe0529787b6f544253603aa39`
was used against the complete exported R4 installed package. The request binds
PID 14144, live TRAY owner 656724/UID 1000 and the exact observed native name
`" NemessixPaste"` including U+0020. Request SHA-256:
`708301cd0bdf10584278382a471ccbcbc7a8e34c0169568fcc5e54402c65cea8`.

- Native probe exit **0**, 3.938 seconds: complete `observation.json`, 243
  diagnostic records and three 100×100 PNG frames. Each frame SHA-256 is
  `35db83f7ff35a678d061acbbcbb877cb4581e78f5a34433341675fd6a914331a`.
  Foreground HWND is 722368 both before and after. Host `diagnose` and `inspect`
  return **0**, with one exact product-owned/shell-UIA match in each sample.
- A separate wrong-name request intentionally omits the leading space. Native
  exit **1**, 2.235 seconds, complete `error.json`, `diagnostics_closed=true`,
  no secondary errors and unchanged foreground. It no longer crashes with an
  unhandled CLR exception. Host `diagnose` correctly returns **1**. The native
  name remains unnormalized. This is one controlled negative case, not the full
  qualification matrix.
- The filesystem-only probe self-test passes 15 checks and explicitly reports
  `native_ui_tested=false`; it is separate from the above native capture.
- Actual unchanged-reference `compare` returns **1** in all three samples:
  a 16×16 design glyph is not the 100×100 native notification hit rectangle.
  No resizing, crop, baseline overwrite, mapping invention or threshold change
  was made to obtain a pass.
- UI OS maintenance independently read back these files for tool-maintenance
  purposes and closed only its diagnostic-writer lifecycle defect. That readback
  is not an independent product-fidelity or formal-broker release approval.

The actual `release-check`, `report` and `fidelity-check` with 0.10.2 all return
**1**; full outputs are retained in `uios-0.10.2-gates/`. The system trust root is
not provisioned, but that is not the only obligation: reviewed native glyph/
hit-target/action/JVM/font mappings, per-lane task producers, independently
qualified protected broker integration, exact candidate binding and distinct
reviewer/human approvals remain missing. All raw release flags remain false.

### Cleanup and remaining product work

Three exact owned observer tasks were exported then removed. Three exact
fixture-server processes were identity/hash checked and stopped; loopback ports
18878/18879/18880 are closed. No MCP service, unrelated process, global JAB
setting, Mac installation or Debian session was changed. The original QA JAB
file absence and System theme were restored. R4 remains installed/running.

**The Windows QA profile's paired-Mac send/receive switches remain OFF on
purpose.** Synthetic QA history is retained as evidence; enabling send would
also make it eligible for the existing peer-pull API. This is a documented
temporary test isolation, not a synchronization regression or an invitation to
silently bulk-delete history. Restore only after the synthetic-data boundary is
resolved at the end of the broader serial acceptance phase.

Still open: main-UI high-contrast support, actual OS-dark coverage (normal OS
personalization is activation-restricted), final-candidate reboot/login/lock
and autostart matrix, real assistive-technology tasks, end-to-end performance
campaign, and formal UIOS obligations above. Other-platform native rounds and
the requested installer release remain deferred. No commit, push, tag, merge or
release was performed in this pass.

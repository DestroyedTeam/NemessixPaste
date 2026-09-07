# Selected Tile N tray artwork — 2026-09-07

The user selected **B**: a rounded tile with a transparent N cutout. Source
commit: `eca1ee069e8f9fd81971fcbe5105b0e984984507`, based on `2a286062`.
This is a private, reversible local trial, not a release or full UIOS acceptance.
The version remains `0.0.1-preview.2`; no tag or release was created.

## Scope and implementation

- macOS uses the selected black/alpha 40 px asset through the existing native
  20 pt template image. Cocoa still handles menu-bar appearance.
- Windows and Linux use the selected blue `#0A84FF` SVG through the existing
  ComposeNativeTray painter API, independently of the application/window icon.
- The N is negative space, not a white glyph painted over a blue background.
- Launcher, window and About artwork, native menus, callbacks, shortcut/focus
  behavior, and the macOS status-item identifier are unchanged.
- No GNOME companion or replacement for the working keyboard-only Wayland
  RemoteDesktop portal was implemented. Its persistent system indicator is a
  separate, unresolved UX request.

The three packaged assets exactly match the frozen B handoff:

| Asset | SHA-256 |
| --- | --- |
| Blue tray SVG | `f82a15bc6db44c1d6a3215d4724f8d85c86117bce33432d62228d73d123ab167` |
| Black template SVG | `244d1eaa7731931c5e20f23782691d4e962210c7f953007f35e3effac42ed7c4` |
| macOS template PNG | `5effacbf1fb8e12230f90bb76a406370620b57e0a5fb57a5800124b951fda175` |

## Build and test evidence

| Target | Tests | Native package |
| --- | --- | --- |
| macOS arm64 / JBR 21.0.9 | 2,032 tests, 0 failures/errors, 20 conditional skips; 50 private-pasteboard Swift assertions | Built and package-verified; native CLI rebuilt |
| Windows 11 ARM64 VM / x64 emulation | 23 focused tests, 0 failures/errors/skips | Built and package-verified on Windows; unchanged cached Windows CLI reused |
| Debian 13 arm64 / GNOME 48.7 Wayland | 23 focused tests, 0 failures/errors/skips | Built and package-verified on Debian; unchanged cached Linux CLI reused |

`ktlintCheck` passed on all three build hosts. The three new asset tests pin
packaged bytes and render the real Skia SVG at 16/20/22/24/32/40 px. The initial
16 px test incorrectly required over 20% completely transparent pixels;
antialiased edges made that assertion fail despite byte-identical renders.
The test now measures alpha-weighted transparency, retaining exact center/outer
alpha checks. Neither production artwork nor frozen references changed to make
that test pass. The initial failure is retained in local evidence.

These checks do not prove native high-contrast, accessibility, or menu behavior.

## Installed runtime results

### Debian

- New package installed at `/opt/NemessixPaste`; all 442 packaged files read back.
- Same-PID control-plane readiness verified for PID **16630**.
- The active AppIndicator host exposes the running app as SNI `:1.110` at
  `/StatusNotifierItem`, title `NemessixPaste`, status `Active`.
- A real Parallels guest-framebuffer capture shows the new N in the GNOME panel.
  Published SNI ARGB buffers were also captured, not substituted with mockups.
- Native painter scaling differs slightly from direct SVGDOM rendering: center
  alpha is 7/255 at 16 px and 1/255 at 22 px; some larger buffers have one-level
  RGB rounding. This is recorded as observed rasterization variance, **not exact
  native parity**. Frozen design references were not replaced with these pixels.
- The preceding installation and a private data archive remain available for
  rollback. Clipboard history, pairing data and portal consent were not reset.

### Windows

- Installed the new `candidate-eca1ee06` package; all 485 packaged files read back.
- The existing Start Menu wrapper now targets that candidate and keeps the same
  `home-e573e493` data directory. The old candidate, wrapper and data were backed up.
- Runtime PID **2052** belongs to the existing interactive user session **1**.
  Windows native read-only process inspection and the existing authenticated CLI
  status check passed as that user, with the same endpoint PID before/after.
- The POSIX `os.kill(pid, 0)` readiness wrapper is not suitable for Windows and
  raised `WinError 87`. It was not modified or declared passing; the native
  Windows check above was used instead. Temporary one-shot verification tasks
  were removed after collecting their results.
- Explorer registered the new 32 px Tile N icon; its actual `IconSnapshot` was
  saved. A real guest screenshot also shows N in the notification area.
- The new candidate path initially put the icon in overflow. Only this app's
  existing `IsPromoted=1` preference was copied to the new matching entry, with
  the original new-entry state saved. No tray-cache reset or Explorer restart.
- Existing host-only firewall allowances were preserved for the new executable:
  TCP 13129 and UDP 5353, remote address `10.211.55.2/32`, same Public profile.
  There is no blanket inbound allowance or firewall disable. A Windows network
  consent dialog was observed; no broad Allow action was taken through that UI.
- This is installation/startup/tray evidence, not a fresh end-to-end sync,
  native menu, screen-reader or high-contrast acceptance run.

### macOS: candidate retained; accepted build restored

The new package built, passed signature/package verification, and was installed
with the existing local ad-hoc signing process. Its application JAR SHA-256 is
`45e37671c22303764014def773c80acf8a7ce84abc6cf292ac228dd6ec7200ea`.

The default installer correctly failed its readiness deadline and rolled back.
A subsequent supported `--no-launch` installation allowed diagnosis without
relaxing that guard. Candidate PID 18535 blocked in the native existing-Keychain
read (`MacosKeychainHelper.getPassword`) before publishing its own ready endpoint.
The system prompt requires the user; no new keychain/certificate, password lookup,
TCC reset, identifier-only signature, or permission-store edit was used.

Rather than leave the daily clipboard unavailable, the previous verified bundle
was restored unchanged. Its runtime PID **26141** passed the normal same-PID
readiness guard. Data was not rolled back or rewritten. The new signed candidate
is retained privately as `NemessixPaste-tray-b-signed-pending.zip` with SHA-256
`d6ccdd89ab18658311c6b02d561fee620277adecb1d4f143e32ceca0fbc174c7`.

**B is not currently active or accepted on the Mac.** Switching to it and native
menu-bar/Bartender verification remain pending the user's system authorization.

## Design / verification boundary

The selected B handoff received independent **implementation-only** review.
The immutable implementation plan was checked before editing and before delivery:
`1ec92d28ac689613741a95a4368853d43123c3e5011aa7a8fc3164ad0470c804`.
An independent source review found no blocking findings within the tray-only diff.

The actual UIOS `fidelity-check`, `release-check`, and `report` were run. Formal
fidelity remains blocked: the system UIOS trust-root is not provisioned, there is
no attested implementation candidate or authoritative OS capture matrix, and the
nine native accessibility/platform/performance obligations remain unverified.
The old release evidence manifest also refers to another source revision. None
of these gates or frozen references was rewritten to claim success.

Local logs, source/package identities, rollback records, SNI/Explorer pixels and
VM screenshots are retained in the ignored `build/verification/tray-b` directory.
They are not uploaded as clipboard/user-data artifacts. PR #14 remains draft;
this change does not merge it or publish a release.

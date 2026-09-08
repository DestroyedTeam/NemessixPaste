# Linux recall focus regression — 2026-09-08

## Report and observed boundary

On the Debian 13 GNOME/Wayland trial, the user reported that neither arrow
navigation nor Escape worked, even after clicking a history card. Authorizing
the keyboard-only RemoteDesktop session and invoking history again restored
input. Local recall navigation must not require that permission; only posting
an automatic paste chord into another application uses it.

The installed `eca1ee06`-based process (PID 16630) logged a `show_search`
activation at 08:53:35 without a corresponding new window-focus event. A
keyboard authorization completed at 08:55:08. Later recalls at 09:03–09:04
did log window-focus events. This supports a focus-transition investigation;
it does **not** prove that RemoteDesktop directly disabled local key handling.
The exact initial failure has not been deterministically reproduced.

Read-only inspection after authorization found the history ComposeWindow and
its Skia child owning AWT focus. A temporary, self-expiring diagnostic recorded
only arrow/Escape metadata, never typed text or clipboard content. The native
automation surface could capture Debian but its click/keyboard routing was
not reliable, including after user-assisted host focus. Failed automated input
attempts are not counted as application failures or acceptance passes.

## Fix

- Linux previously returned `true` immediately after sending an EWMH message,
  including when no ready search window existed. It now waits asynchronously
  for the showing, enabled, focusable AWT peer, requests focus once, and only
  confirms after AWT actually reports focus.
- The wait is bounded to one second, does not block the render/event thread,
  and stops on cancellation, hidden/replaced windows or a superseded
  presentation. It does not repeatedly raise the window over another app.
- Portal timestamps are no longer reused as X server timestamps. The
  [GlobalShortcuts specification](https://flatpak.github.io/xdg-desktop-portal/docs/doc-org.freedesktop.portal.GlobalShortcuts.html#org-freedesktop-portal-globalshortcuts-activated)
  gives them an undefined time base. XWayland activation uses `CurrentTime`;
  existing X11 native-event timing remains unchanged.
- Focus confirmation is logged with presentation ID and elapsed time, but no
  clipboard content or portal tokens. Opening/navigating/dismissing recall
  does not initialize or authorize the RemoteDesktop keyboard service.
- No shared visual design, card/search behavior, portal consent store,
  desktop session, network configuration, macOS installation or Windows
  installation is changed.

## Verification

- Local desktop compilation, `ktlintCheck` and **48 focused tests passed**:
  9 new Linux focus tests, 10 Wayland paste tests, 7 shortcut protocol tests,
  and 22 recall key/session policy tests. Zero failures/errors/skips.
- The new tests cover delayed peer/focus readiness, rejected requests,
  bounded waits, cancellation, stale presentations, replaced peers and
  clock separation. The first lint attempts failed formatting and are not
  represented as passing runs; the formatted rerun passed.
- Native Debian desktop compilation, the same **48 focused tests** and
  `ktlintCheck` also passed with zero failures/errors/skips. The unchanged
  Kotlin/Native CLI is reused from the previously validated arm64 cache;
  the JVM desktop code is compiled on Debian itself.
- The first package attempt correctly rejected a missing native CLI in the
  fresh checkout. Copying the previously validated **unchanged** `cli/dist`
  artifact (SHA-256 `41dd39ca040178f0eacf321a36d0de086d97c90548b0a175c26e3d9a42896e80`)
  fixed the staging input; the packaging check was not disabled. Native
  `createDistributable` and `preview-package.py verify` then passed.
- All **442 packaged files** were read back after staging. The old process
  stopped gracefully, private user data was backed up, and an atomic directory
  swap retained the old application at
  `/opt/NemessixPaste.before-linux-focus-20260908`. No data/consent reset.
- Installed process **145650** passed the PRODUCTION-identity and same-PID
  authenticated readiness guards. Application JAR SHA-256:
  `e31bcd4d8f825d4f40eb78142472c5072695a1f95a40143de515ddd44d3764b9`.

### Real Wayland trial

The new process logged confirmed AWT focus for recall presentations at
**09:45:46** and **09:45:51**, before its first keyboard-only RemoteDesktop
authorization completed at **09:45:55**. Focus-wait measurements were 102 ms
and 44 ms, respectively (not end-to-end shortcut latency). After authorization,
the existing paste path logged a delivered chord at 09:45:57 and another
recall confirmed focus at 09:45:59.

Asked explicitly whether arrow navigation and Escape worked in **both**
pre-authorization recalls, the user answered **“是的”**. This is human-confirmed
local acceptance of the affected navigation/dismissal state, backed by the
current process/build and event timeline. It is not unattended CUA keyboard
acceptance, a long-idle soak test, or an all-platform release verdict. Merely
delivering a paste chord does not independently prove insertion into a target
application; this change did not re-certify every paste target.

This is a focused implementation repair of the existing keyboard contract,
not a new UI direction. UIOS `release-check` and `report` were rerun; formal
release remains blocked by stale release evidence, missing authoritative
fidelity capture and the existing implementation-only capability stage.
PR #14 remains draft; this work does not merge it or create a release.

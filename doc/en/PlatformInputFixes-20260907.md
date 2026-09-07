# Platform input fixes — 2026-09-07

Private, local verification on top of the merged PR #11 baseline (`bddfa916`).
This is not a stable release or cross-platform/UIOS acceptance certificate.

## macOS URL capture

The bundled JBR 21.0.9 can expose a native `public.url` with an ampersand as
HTML-escaped `application/x-java-url`. Transport faithfully synchronizes that
already altered value; it is not a sync encoder problem (issue #13).

The fix snapshots the native URL before asynchronous collection, using the
pasteboard change count to reject a different generation. It accepts only a
single native item and does not substitute an unrelated plain-text anchor title.
Only the internal URL flavor is replaced. Text, HTML and file representations
remain untouched. There is no global HTML-unescape, percent-decode, whitespace
normalization, or historical database rewrite.

Verification:

- Native Swift tests: 50 assertions, using a private pasteboard, including
  literal entities, Unicode, percent escapes, generation changes and multi-item
  rejection. They do not modify the user's general clipboard.
- Kotlin tests cover the wrapper and the real URL collector/storage/producer
  path for all three desktop platform identifiers. This is shared-code fidelity
  coverage, not three-platform native clipboard acceptance.
- Interactive acceptance of a newly installed Mac build is tracked separately.

## Wayland global shortcuts

Wayland now uses the GlobalShortcuts portal on a private GIO session-bus
connection and a dedicated GLib context. It does not start an X11-wide native
keyboard hook. A local AWT dispatcher is retained only for shortcut editing and
Escape, including releases so the Escape latch cannot remain stuck.

The portal session owns global shortcut dispatch. Its actual granted bindings,
not just application preferences, are shown in settings. Duplicate effective
bindings cannot dispatch conflicting actions. Local shortcut editing also
rejects assigning a chord already used by another action. Cancellation, timeout,
session closure and portal-owner loss leave a retryable unavailable state.

The portable desktop identity must be visible: GNOME's Applications panel filters
out `NoDisplay` entries. Existing user-maintained desktop files are preserved.
Portal v2 uses `ConfigureShortcuts`; GNOME v1 opens the app's Applications settings.

### GNOME 48.0 inconsistent success response

The Debian 13 VM has `xdg-desktop-portal 1.20.3+ds-1` and
`xdg-desktop-portal-gnome 48.0-2`. An independent Python GIO probe reproduced
`ShortcutsChanged` with granted bindings followed by response code 2 containing
those same bindings. This also occurred in the application.

GNOME's success-path response variable was uninitialized, fixed upstream by
[54087ebf0b46](https://github.com/GNOME/xdg-desktop-portal-gnome/commit/54087ebf0b46).
The compatibility path is deliberately narrow: GNOME, response 2, nonempty
matching signal/results, then a **successful ListShortcuts response from the same
fresh session** with exactly matching bindings. A cancellation, empty result,
mismatched readback or another desktop is never reinterpreted as success.

At 17:24 CST the installed VM build logged both the positive GNOME readback and
`Wayland portal binding result: ready`. Its existing `Shift+Alt+V` history chord
was preserved. A conflicting monitoring-toggle assignment was removed and Escape
restored, with the prior app-specific preferences backed up locally.

### Interactive shortcut result

The user confirmed two consecutive `Shift+Alt+V` invocations and Escape dismissals
from another application after installation. Native Wayland automatic paste was
then reported separately: Firefox could paste the selected item with manual
Ctrl+V, while automatic paste still failed. Clipboard transfer is therefore not
the missing step in that reported case; the old paste injector only targeted X11.

## Native Wayland automatic paste

The keyboard-only RemoteDesktop portal is now used instead of XTest for Wayland
sessions. It selects **only KEYBOARD (types = 1)**, explicitly asks for system
consent, and never requests ScreenCast, pointer/touchscreen control or clipboard
sharing. This is local D-Bus input delivery, not a remote network service.
The separate authorization control appears in Keyboard & Accessibility, only in
Wayland sessions. Supported session restore tokens are stored owner-only and
never logged; a cancelled/closed session remains retryable.

History/main-window paste transactions authorize before committing content,
serialize the clipboard write with hiding the application's windows and sending
the paste chord, and wait for our AWT focus and global shortcut latch to clear.
Native Wayland targets are not activated through stale `_NET_ACTIVE_WINDOW`
information. All attempted keys are released in reverse order on failure and
cancellation; an uncertain key-down is never automatically replayed.

The gesture that opens a permission dialog is deliberately not replayed after
consent. The user must select the item again after the ready message. This avoids
pasting into whichever unrelated window may have gained focus during the dialog.
The existing X11, Windows and macOS input paths are not replaced by this service.

### Verification and limits

- macOS host: `:app:desktopTest -PintegrationTests ktlintCheck --offline` passed:
  2,106 tests reported, 0 failures/errors, 22 platform/conditional skips.
- Debian ARM64: native distributable built; 22 focused tests passed (no skips),
  including actual GIO GlobalShortcuts CreateSession/Close and keyboard-only
  RemoteDesktop CreateSession/SelectDevices/Close. These integration tests do
  **not** authorize input or send keys.
- Ten new isolated paste tests cover consent, denied authorization, failed
  clipboard preparation, focus rejection, serialization, ordered key delivery,
  uncertain sends, cancellation and release cleanup, and keysym conversion.
- Installed Debian paste-enabled candidate at 17:55 CST: PID 45175,
  app JAR SHA-256
  `ecd5bad373571023405323a2664ca8488e49c5f95b8b73a67df8a29177b73929`.
  The running executable, deployed JAR and Wayland session were read back.
- The repaired build replaces `/opt/NemessixPaste`; previous installations are
  retained as rollbacks. Autostart and desktop identity point to that stable path.
- The user accepted outside-app invocation/Escape on the shortcut-only build.
  After granting keyboard-only system consent, the user also confirmed that
  automatic paste now works on the paste-enabled Debian build. The same PID and
  JAR were read back; the runtime logged delivered paste chords at 18:12:55,
  18:13:10, 18:13:31 and 18:15:40 CST. This is local interactive acceptance of
  the reported Firefox/Wayland case, not acceptance of every Linux compositor.
- The newly built Mac candidate has not yet replaced the accepted installed Mac
  build. macOS native URL runtime acceptance remains separate from unit coverage.
- No changes to Parallels clipboard sharing, VM networking, pairing secrets,
  or the user's clipboard history are included. OS input consent is not bypassed
  or pre-written into the portal permission store.
- No new tag, release asset, paid signature, public repository, or CI/billing
  configuration change is part of this patch.

### Debian tray follow-up

The missing tray icon was a desktop-host configuration issue. Debian's installed
`gnome-shell-extension-appindicator` 59-4 was disabled, with no
`org.kde.StatusNotifierWatcher` on the session bus. Enabling the existing
`ubuntu-appindicators@ubuntu.com` extension made it ACTIVE. The already-running
application then registered `org.kde.StatusNotifierItem-45175-1`, with title
`NemessixPaste` and status `Active`, without an application restart or logout.
The Parallels guest-window screenshot also showed the icon in the top panel.
Other extensions, pairing data, clipboard sharing and keyboard consent were not
reset. See [Linux desktop integration](LinuxDesktopIntegration.md) for diagnosis
and the distinction between tray hosting and automatic-paste permission.

References: [GlobalShortcuts protocol](https://flatpak.github.io/xdg-desktop-portal/docs/doc-org.freedesktop.portal.GlobalShortcuts.html),
[RemoteDesktop keyboard protocol](https://flatpak.github.io/xdg-desktop-portal/docs/doc-org.freedesktop.portal.RemoteDesktop.html),
[XDG shortcut syntax](https://specifications.freedesktop.org/shortcuts/latest/),
[GNOME app shortcut settings](https://gitlab.gnome.org/GNOME/gnome-control-center/-/blob/gnome-48/panels/applications/cc-applications-panel.c).

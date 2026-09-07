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

### Verification and limits

- macOS host: `:app:desktopTest -PintegrationTests ktlintCheck --offline` passed:
  2,095 tests reported, 0 failures/errors, 21 platform/conditional skips.
- Debian ARM64: native distributable built; 11 focused tests passed, including
  the real GIO asynchronous CreateSession/Close integration test (not skipped).
- Debian installed app JAR SHA-256:
  `84fee6eec383515083e5dc9a7f4f6963bc1e541823f227723c312cd12f655e56`.
- The repaired build replaces `/opt/NemessixPaste`; the previous installation is
  retained as a rollback. Autostart and desktop identity point to that stable
  installation path, not to a temporary build directory.
- The live binding/readback check is not proof of outside-app invocation,
  focus restoration or automatic paste into native Wayland clients. Those still
  need interactive verification; native Wayland paste-back is not implemented
  by this patch. The existing focus/paste injector remains X11/XWayland-specific.
- No changes to Parallels clipboard sharing, VM networking, system portal
  permissions, pairing secrets, or the user's clipboard history are included.
- No new tag, release asset, paid signature, public repository, or CI/billing
  configuration change is part of this patch.

References: [GlobalShortcuts protocol](https://flatpak.github.io/xdg-desktop-portal/docs/doc-org.freedesktop.portal.GlobalShortcuts.html),
[XDG shortcut syntax](https://specifications.freedesktop.org/shortcuts/latest/),
[GNOME app shortcut settings](https://gitlab.gnome.org/GNOME/gnome-control-center/-/blob/gnome-48/panels/applications/cc-applications-panel.c).

# GNOME companion — opt-in local trial

This is **not** the RemoteDesktop portal and does not suppress its indicator. It
is a separately enabled GNOME Shell extension, currently limited to **GNOME 48**.
Enabling a Shell extension trusts its code inside the desktop compositor. It has
no screen/pointer/network functionality. The existing portable portal backend
remains the default; KDE, X11, macOS and Windows are unchanged.

## Contract

- Only the same-user `/opt/NemessixPaste/bin/NemessixPaste` process may call it.
  The session bus supplies the caller PID/UID, not caller-provided metadata. Its
  executable and package path must be root-owned, non-symlink and not writable
  by group/others. The installed package must have normal root-owned permissions.
- The client verifies that the service's unique bus owner is `org.gnome.Shell`.
- The only input operation is **Ctrl+V** or **Ctrl+Shift+V**. No arbitrary key,
  shell command, clipboard payload, remote connection or target identifier RPC.
- Before hiding history, `BeginPaste` pins a normal external window. A short,
  single-use ticket binds the request to that window and bus connection. Changed
  focus, closed target, lock screen, overview, desktop modal UI, or held physical
  modifiers prevent injection. There is no focus stealing.
- Chord release is finally-protected, including an uncertain failed key-down.
  Disable invalidates transactions, timers, exports and the virtual device. A
  failed/uncertain paste is never retried through the portal or another backend.
- Original clipboard formats, whitespace, storage and device sync are unchanged.
- This is not protection against root compromise or arbitrary code already
  running inside the trusted NemessixPaste/Shell processes. It does not authorize
  unrelated same-user processes just because they know the bus interface.

## Install / enable (after explicit user confirmation)

1. Build and install the matching NemessixPaste trial package. Preserve the old
   app and user data separately. Do not weaken extension version validation.
2. Copy `companion@nemessixpaste.destroyedteam/` into
   `~/.local/share/gnome-shell/extensions/` as the desktop user. Do not run Shell
   or the app as root. New extensions may require logout/login on Wayland.
3. Enable `companion@nemessixpaste.destroyedteam` using GNOME Extensions or:

   ```sh
   gnome-extensions enable companion@nemessixpaste.destroyedteam
   ```

4. After `gnome-extensions info` reports ACTIVE, explicitly opt the app in:

   ```sh
   mkdir -p "${XDG_CONFIG_HOME:-$HOME/.config}/nemessixpaste"
   printf '1\n' > "${XDG_CONFIG_HOME:-$HOME/.config}/nemessixpaste/gnome-paste-v1.enabled"
   ```

5. Restart **only** NemessixPaste. Closing its old owned portal connection ends
   its own RemoteDesktop session; no permission-store reset or shell-indicator
   modification is needed. Unrelated remote-control sessions are untouched.

The existing Wayland automatic-paste settings row connects the selected backend;
the companion connection requires no RemoteDesktop dialogue and can complete
the first explicit paste gesture. New onboarding/selection UI is **not** part
of this local trial. Selection is sampled at app startup; no mid-gesture switch.

## Rollback

Remove only `gnome-paste-v1.enabled`, disable this extension and restart the app.
The keyboard-only RemoteDesktop portal becomes the default again. Its existing
consent/restore token is retained. Restore the saved application bundle if needed;
do not replace the current user database with an older backup unnecessarily.

## Verification

```sh
node --test integrations/gnome/tests/policy.test.js
gjs -m integrations/gnome/tests/identity-gjs.js
./gradlew :app:desktopTest --tests '*GnomeCompanionBackendTest' \
  --tests '*WaylandKeyboardPasteTest' --tests '*WaylandShortcutProtocolTest' \
  --tests '*LinuxWindowFocusTest'
```

The GJS smoke is **read-only** and deliberately rejects its own unrelated GJS
process. It does not create a virtual keyboard. Unit/credential tests do **not**
prove real paste. Native acceptance must separately cover:

1. No active NemessixPaste RemoteDesktop session/indicator.
2. Firefox native Wayland: history → arrows → Enter and double-click → exactly
   one paste into the original editor; whitespace/URL unchanged.
3. Repeat without a new consent dialogue, including after app restart.
4. Esc/focus restoration and local shortcuts remain independent of paste access.
5. Ctrl+Shift+V in a terminal configured to use that paste chord.
6. Lock/unlock, extension disable, unavailable extension and wrong-focus cases:
   no stale paste, no stuck keys, no silent portal fallback.

Current stage is a local trial, not a release or full Linux-desktop parity claim.

## Primary references (consulted 2026-09-08)

- [GNOME extension lifecycle](https://gjs.guide/extensions/development/creating.html)
- [GJS D-Bus services](https://gjs.guide/guides/gio/dbus.html)
- [GNOME session modes](https://gjs.guide/extensions/topics/session-modes.html)
- [Mutter virtual-key API](https://mutter.gnome.org/clutter/method.VirtualInputDevice.notify_keyval.html)

Current online Mutter docs target a newer API; the required constants/methods
must also be checked against Debian's installed Mutter 16 / Shell 48.7.

# Linux desktop integration

Tray hosting, global shortcuts, clipboard contents and automatic paste are
separate capabilities. A working clipboard transfer does not prove automatic
keyboard delivery, and a missing tray host does not mean synchronization failed.

## GNOME top-panel icon

NemessixPaste publishes a StatusNotifierItem. GNOME needs a compatible panel
extension to display it, such as
[AppIndicator and KStatusNotifierItem Support](https://github.com/ubuntu/gnome-shell-extension-appindicator).
Installing the extension package does not necessarily enable it for the logged-in
desktop user.

On the tested Debian 13 GNOME desktop, the distribution package is
`gnome-shell-extension-appindicator` and its extension UUID is
`ubuntu-appindicators@ubuntu.com`. Run these commands as the logged-in desktop
user, not as root:

```sh
gnome-extensions info ubuntu-appindicators@ubuntu.com
gnome-extensions enable ubuntu-appindicators@ubuntu.com
busctl --user get-property org.kde.StatusNotifierWatcher /StatusNotifierWatcher \
  org.kde.StatusNotifierWatcher RegisteredStatusNotifierItems
```

The tested extension activates live and the running application re-registers
automatically. Wait for registration before diagnosing an empty item list.
Other distributions or manually installed upstream versions may use a different
UUID: inspect `gnome-extensions list` rather than changing every extension setting.
If this package was not installed, install the distribution's compatible package
first. Do not disable GNOME extension version checks or reset the user's extension
list. KDE and other desktops with an existing StatusNotifier host do not need the
GNOME extension.

To reverse only this GNOME preference:

```sh
gnome-extensions disable ubuntu-appindicators@ubuntu.com
```

## Why automatic paste asks for keyboard control

By default on native Wayland, NemessixPaste uses the
[RemoteDesktop portal's keyboard capability](https://flatpak.github.io/xdg-desktop-portal/docs/doc-org.freedesktop.portal.RemoteDesktop.html)
to deliver the paste chord to the foreground application. The system's consent
dialog/indicator uses remote-control wording, but NemessixPaste starts no RDP/VNC
server and requests no screen capture, pointer/touch control or portal clipboard
sharing. Its input connection is local to the desktop's session bus.

In NemessixPaste, open **Keyboard & Accessibility → Wayland automatic paste** to
authorize. A paste request can also open this system dialog. After a dialog,
select the item again: the application intentionally does not replay a gesture
whose target may have changed during consent.

Portal v2 persistence is already requested (`persist_mode=2`). An available
restore token is kept in an owner-only file and exchanged for a fresh token when
restoring a session. Its contents must never enter logs or diagnostics. Persistence
depends on the compositor/portal and the user's current grant; it does not promise
that the system will never prompt again. Stopping the system-controlled session
also stops automatic input delivery. Do not hide that system indicator or
pre-populate permission-store entries.

## Alternatives and boundaries

- **Copy, then manual Ctrl+V:** no automatic-input permission is needed. Use
  Ctrl+Shift+V in terminals when appropriate. This is already available.
- **The accepted X11 session:** uses the existing X11 input backend. Switching
  the entire desktop session is an environment choice, not a Wayland fix.
- **libei:** a modern input transport, not a permission-free alternative. Its
  [portal wrapper](https://libinput.pages.freedesktop.org/libei/api/group__liboeffis.html)
  still starts RemoteDesktop and calls ConnectToEIS.
- **Optional GNOME companion extension:** GNOME Shell extensions can use the
  compositor's local virtual keyboard; for example, the
  [Pano implementation](https://github.com/oae/gnome-shell-pano/blob/1bb7d222ae8dd4efb461bdf175bf84acf9f16fdb/src/utils/ui.ts#L85-L96)
  creates one without a RemoteDesktop session. An opt-in NemessixPaste companion
  is now implemented and locally tested on Debian 13 / GNOME 48.7. It requires
  explicit installation and version compatibility checks, authenticates the
  installed application, permits only fixed paste chords, and rejects locked or
  changed-target transactions. See the [trial setup](../../integrations/gnome/README.md).
  It is not a default backend or a claim of support for every GNOME version.
- **uinput helper:** tools such as
  [ydotool](https://github.com/ReimuNotMoe/ydotool) use a persistent virtual-input
  daemon with `/dev/uinput` access (usually root). They avoid the portal session
  but add privileged installation, device lifecycle and access-control work.
  NemessixPaste has not installed or enabled such a helper.

Keep the standard, keyboard-only portal as the portable default. The optional
desktop-specific companion is offered explicitly, and must not silently
change input permissions, replace the user's compositor, or claim coverage of
all Linux desktops.

## Verification scope

Shortcut invocation, automatic paste, and live panel-icon registration were
verified on Debian 13 ARM64 GNOME Wayland (GNOME Shell 48.7). Enabling the
distribution AppIndicator extension restored the running app's panel icon
without restarting. Other desktop environments and compositors are tracked
separately.

Because the Wayland RemoteDesktop portal displays a persistent system sharing
indicator that can be clicked accidentally (terminating the session and
interrupting the next paste), keep the portable keyboard-only portal backend as
the default and never hide or patch the desktop's system-controlled indicator.

When enabled explicitly on Debian 13 / GNOME 48.7, the opt-in GNOME companion
passed Firefox Enter-selection and double-click paste checks without opening a
RemoteDesktop dialog or sharing indicator. This does not change the portable
default. See [ReleaseAcceptance-20261201-Linux.md](ReleaseAcceptance-20261201-Linux.md)
for the broader Linux acceptance matrix and environment boundaries.

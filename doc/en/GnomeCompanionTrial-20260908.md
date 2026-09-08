# GNOME companion local trial — 2026-09-08

## Correction and scope

The 2026-09-07 work was **feasibility research**, not an implemented or installed
companion. The earlier tray report remains an accurate record of that day's
scope. This trial implements the separate GNOME-only backend and records its
first native acceptance; it does not retroactively turn research into testing.

The user explicitly authorized extension installation/enablement and a desktop
logout with no unsaved work. Only Debian was changed. macOS/Windows installations,
network isolation, portal permission stores and unrelated extensions are untouched.

Environment: Debian 13 arm64, GNOME Shell **48.7**, Mutter ABI **16**, native
Wayland, Parallels on the previously confirmed built-in display. Firefox ESR was
the real paste target. The extension declares only GNOME 48 compatibility.

## Implementation

- Optional `companion@nemessixpaste.destroyedteam` extension; no RemoteDesktop
  session, RDP/VNC service, screen capture, pointer control or arbitrary key RPC.
- Session-bus credentials supply caller PID/UID. The extension permits only the
  same-user root-installed `/opt/NemessixPaste/bin/NemessixPaste` executable with
  protected package-path permissions. The app pins the genuine Shell bus owner.
- `BeginPaste` pins the external window before the app commits content/hides.
  `Paste` consumes a 3-second, connection-bound ticket once, waits for that exact
  foreground window and physical modifier release, then sends only Ctrl+V or
  Ctrl+Shift+V. Expiry, changed target, lock, overview/modal state, or closed target
  reject the operation. No injection retry or automatic portal fallback.
- All virtual key-downs have finally-protected releases. Disable invalidates
  tickets/timers, removes the bus export/name and disposes the owned device.
- The portable keyboard-only portal remains the default. A GNOME/Wayland-only
  marker explicitly selects the companion on app startup. First connection does
  not open consent UI, so it need not discard the first explicit paste gesture.
- No changes to clipboard payloads, whitespace, original formats, database, sync,
  main/settings/history layout, or global-shortcut behavior.

## Build and installation evidence

Built from base `1334d76124c74c613c4868f65c16d31b43b2a29f` plus the hash-recorded
working delta, not an unrelated installed build.

- Local and native Debian: **31 Kotlin tests**, zero failures/errors/skips
  (5 companion, 10 Wayland paste, 7 shortcut protocol, 9 Linux focus).
- Pure extension policy: **16 Node tests**, zero failures. Tests cover identity,
  supported modes, single-use tickets, wrong sender/PID, changed/closed targets,
  lock/disable during wait, held modifiers, expiry, cancellation and key release.
- Native GJS credentials smoke passed; an unrelated GJS process was rejected.
- Debian desktop package built and all **442 files** matched the staged manifest;
  packaged runtime identity is **PRODUCTION**. The unchanged cached Linux CLI was
  reused; this is not a claim that Kotlin/Native CLI was rebuilt on arm64 Linux.
- Installed app JAR SHA-256:
  `f596e3ed5f11ad588f026303ce5fcdcd8cac1fd01780ded2a2152056e9a38be9`.
- Extension archive SHA-256:
  `fc43d7bb929912b1d78bd20b7644be2e4f93951c7810ffc930dc761f07e54a4c`.
- Prior executable/path group-write bits were rejected by the new boundary.
  Only the staged replacement was normalized to root-owned, non-group/world-
  writable permissions before swapping it into place. The old app is preserved.
- Bundle rollback: `/opt/NemessixPaste.before-gnome-companion-20260908`.
  A separate owner-only user-data backup was made after graceful app shutdown;
  clipboard contents/tokens are not attached to this repository.

## Native observations and human acceptance

1. Fresh files initially reported “extension does not exist” until the authorized
   logout/login loaded them. Afterwards `gnome-extensions info` reported **ACTIVE**.
2. Companion and `org.gnome.Shell` shared unique bus owner `:1.21` in this session.
   A real unrelated `gdbus` client calling `Connect` received **Rejected**.
3. App PID **156697** passed installed readiness and made five logged companion
   deliveries at **10:36:52.785, 10:36:59.808, 10:37:06.311, 10:37:12.274,
   10:37:27.989**. The extension separately logged the fixed-chord deliveries.
   No new keyboard-only RemoteDesktop authorization-ready event accompanied them.
4. The user explicitly confirmed both **arrow selection + Enter** and **card
   double-click** pasted on the first attempt, with **no authorization window or
   sharing indicator**. This is human outcome evidence, not an inference from
   “keys delivered” logs. CUA observation also showed the system indicator absent;
   VM click/keyboard transport was unreliable, so these were not claimed as
   agent-driven automated end-to-end tests.
5. Preserve the negative observations: five rejected transactions at 10:36:35–38
   preceded Firefox's process start at **10:36:46**. They are consistent with no
   external target while on the desktop, but that build's sanitized error does
   not identify the precise guard. They are not hidden or counted as successes.
6. Native disable → **INACTIVE**, with bus `NameHasOwner=false`; re-enable →
   **ACTIVE**, with no JS lifecycle error. The portal permission store was not
   reset. A subsequent app restart to PID **158018** passed installed readiness.
   The new process delivered three more companion chords at **10:44:12.856,
   10:44:18.115, 10:44:24.875**, with zero keyboard-only RemoteDesktop authorization
   events. The user confirmed paste still worked after restart without renewed
   consent or a sharing indicator. A final CUA observation showed Firefox and
   the NemessixPaste tray icon, with no RemoteDesktop sharing indicator.

## Boundaries

The core GNOME/Firefox trial is accepted. Native lock/unlock, terminal-specific
Ctrl+Shift+V, payload byte-for-byte fidelity, other applications/GNOME releases,
full reboot and malicious-peer compositor stress are not newly accepted here.
Some negative cases have deterministic unit coverage only. No permission-free
claim: the user explicitly trusted a Shell extension inside the compositor.

This remains **local-only**, with the existing private draft PR unmerged and no
tag/release. UIOS formal release is still blocked by stale evidence, missing
authoritative capture, and an implementation-only capability stage. Functional
acceptance is not a UI parity/signing/release attestation.

Reproducible setup/rollback: [GNOME companion README](../../integrations/gnome/README.md).
Local raw evidence is kept under `build/verification/gnome-companion-20260908`
and the corresponding guest work directory; private environment/data backups are
not part of commits or PR attachments.

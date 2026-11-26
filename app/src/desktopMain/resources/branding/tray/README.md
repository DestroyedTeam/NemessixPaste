# NemessixPaste Tile N tray artwork

Original artwork for NemessixPaste, copyright 2026 DestroyedTeam, under the
repository's AGPL-3.0 license. Existing upstream notices remain unchanged.

The owner selected **B / Tile N** on 2026-09-07: a rounded tile with a genuinely
transparent N cutout. On 2026-09-09 the owner also selected this identity for
launcher, window and About icons. Their packaging exports are documented in
`../README.md`; the native tray assets themselves remain unchanged.

- macOS loads `nemessixpaste-mac-tray.png`: the approved 40 px black-alpha export
  of `tile-n-template.svg`, displayed at the existing 20 pt size. AppKit's
  `isTemplate` handles system light/dark/highlight appearance. Keep the stable
  status-item identifier and existing native lifecycle.
- Windows and Linux load the dedicated Compose drawable
  `nemessixpaste_tray.svg`. ComposeNativeTray rasterizes this vector for the
  native tray. Its body stays `#0A84FF`; HICON/SNI do not imply automatic tinting.
- The N must remain negative alpha, not an opaque white stroke. Do not flatten
  the icon against a menu-bar background or reuse the full-size application icon.

`TrayIconAssetTest` verifies the approved asset hashes, transparent cutout, and
Skia SVG renders at 16, 20, 22, 24, 32 and 40 px. Diagnostic exports go to
`app/build/reports/tray-icon/`; these are not native OS acceptance screenshots.
The macOS template SVG is retained here as the reproducible source for its PNG.

Design: `nemessixpaste-tray-b-20260907-r2`, implementation-only review
`a6cca814d8abaf22d31d7897197e111ace168c998593d51cfad9221db3731bf7`.
Native accessibility, system appearance and lifecycle verification remain
separate from these asset tests; no release authority is asserted by this file.

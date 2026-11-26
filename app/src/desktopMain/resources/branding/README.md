# NemessixPaste application artwork

On 2026-09-09 the owner explicitly extended the selected B / Tile N identity to
every application surface: “是的，应该统一，任何地方”. This supersedes the earlier
instruction to retain the packager's default Kotlin launcher artwork. No new
shape, palette, layout or icon concept is introduced.

`scripts/generate-brand-assets.mjs` exports the existing approved tray vector as
`application_icon.png` (1024 px), `NemessixPaste.ico` (16–256 px) and
`NemessixPaste.icns` (standard and Retina sizes). `manifest.json` records source
and output hashes and the renderer version. The N remains truly transparent.

Compose application windows and About use that same PNG on every desktop OS.
Compose native packaging and Conveyor reference these exports explicitly;
Windows must never silently fall back to the default Kotlin launcher icon.
The macOS menu bar retains its separate black-alpha template so AppKit can tint
it correctly. Windows/Linux trays retain the unchanged approved blue vector.

Asset tests are not native package, accessibility or UIOS release acceptance.
Each target still requires its own build/runtime checks. Existing upstream
software copyright and license notices remain unchanged.

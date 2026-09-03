# Chrome extension identity compatibility

NemessixPaste currently retains the existing public `key` in `manifest.json`.
That keeps the installed extension ID stable as
`aajpcfbdbnaidaaljamjpmmjcfebhmlh`, so existing browser profiles remain
connected after the user-visible product rename.

The desktop native-messaging allowlist in
`app/src/desktopMain/resources/native-messaging.properties` deliberately keeps
that extension ID (and the historical development ID) during this compatibility
period. Do not remove either allowed origin as part of a cosmetic rename.

A future independent extension identity requires a fork-controlled signing key
or a store-assigned ID. That must be a planned migration: add the new ID to the
desktop allowlist, ship the desktop update first, then publish the new extension
while retaining the old allowed origin for an overlap period. Never generate an
ephemeral private key during a build.

Protocol headers, cryptographic domain separators, the `@crosspaste/core` ABI,
and the existing `crosspaste` IndexedDB names are also compatibility contracts;
they are intentionally unchanged.

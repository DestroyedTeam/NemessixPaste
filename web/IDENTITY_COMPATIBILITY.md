# NemessixPaste extension identity

Active product, protocol, and storage identities are independent of upstream
CrossPaste:

- Product, module, and native messaging host: `NemessixPaste`,
  `@nemessixpaste/core`, `com.destroyedteam.nemessixpaste.desktop`.
- Manifest public key and Chrome Extension ID: independent NemessixPaste
  RSA-2048 public key deriving Chrome Extension ID
  `khcifolmhblmhkcpmdpgpcmneloadanh` (matching the desktop native-messaging
  allowlist). This key is a public key used to stabilize the extension ID, not
  a signing private key.
- Browser storage: IndexedDB databases `nemessixpaste` and
  `nemessixpaste-blobs`.
- Sync protocol and cryptographic domains: HTTP headers `nemessixpaste-host`,
  `nemessixpaste-sync-info`, `nemessixpaste-exchange-timestamp`; WebSocket
  authentication domains `nemessixpaste-ws-handshake-v1` and
  `nemessixpaste-ws-envelope-v1`.

Desktop and extension must be built together from this revision. See
`../IDENTITY_COMPATIBILITY.md` and `../UPSTREAM_NOTICES.md`.

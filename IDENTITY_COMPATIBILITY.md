# NemessixPaste identity boundary

## Active independent identity

NemessixPaste is 100% independent of upstream CrossPaste across product
branding, network protocols, local/browser storage, OS integrations, and the
Chrome extension:

- Product / repository / canonical folder: `NemessixPaste`
- Kotlin packages, SQLDelight, and generated resources: `com.destroyedteam.nemessixpaste`
- JVM entry point: `com.destroyedteam.nemessixpaste.NemessixPaste`
- CLI: `nemessixpaste` / `nemessixpaste-cli`
- JavaScript module: `@nemessixpaste/core`; `NemessixPaste`-prefixed exports
- macOS bundle / native host: `com.destroyedteam.nemessixpaste`
- JVM overrides and environment variables: `nemessixpaste.*` / `NEMESSIXPASTE_*`
- Network discovery and sync protocol:
  - DNS-SD / mDNS service: `_nemessixpasteService._tcp.local.` (instance prefix `nemessixpaste@`)
  - HTTP sync headers: `nemessixpaste-sync-info`, `nemessixpaste-host`, `nemessixpaste-exchange-timestamp`
  - WebSocket, Pairing v3 (SPAKE2), and PeerAuth cryptographic domains: `nemessixpaste-*` / `NemessixPaste-*`
- Local and browser storage:
  - Desktop SQLite database: `nemessixpaste.db` (plus `-wal` / `-shm`)
  - Browser extension IndexedDB: `nemessixpaste` and `nemessixpaste-blobs`
- Chrome extension identity: independent public manifest key and extension ID `khcifolmhblmhkcpmdpgpcmneloadanh`
- Release and update channels: only DestroyedTeam-controlled release endpoints are used; upstream update channels and store identities are disabled and guarded.

### Coexistence and interoperability boundary

- NemessixPaste does **not** discover, pair, or synchronize with upstream CrossPaste instances.
- NemessixPaste runs safely side-by-side with upstream CrossPaste on the same machine without touching upstream CrossPaste's data directories, macOS LaunchAgents, Windows Run registry keys, or Keychain entries.

## Deliberate legacy exceptions

Only the following narrow legacy references remain by design; do not remove
them blindly by search-and-replace:

1. **One-time SQLite database filename migration**: automatic migration of
   `crosspaste.db` (plus `-wal` / `-shm` sidecars) to `nemessixpaste.db`
   strictly inside NemessixPaste's own data directory, preserving history for
   existing NemessixPaste `0.0.1-preview.1`–`preview.3` users.
2. **AGPL-3.0 attribution, provenance, and pinned third-party artifacts**:
   upstream attribution notices (`UPSTREAM_NOTICES.md`, `LICENSE`,
   `doc/UPSTREAM_CHANGELOG.md`, and the in-app About legal notice) and the
   SHA-256-pinned third-party OpenSSL download URLs in `app/openssl.yaml`.
3. **Release-isolation and identity guard tests**: verification scripts and
   test fixtures intentionally reference forbidden upstream identifiers to
   prevent accidental regressions.

All active source paths, classes, packages, protocols, storage namespaces, and
resources use NemessixPaste. Neither this boundary nor the renaming implies
ownership of upstream code or alters GNU AGPL-3.0 obligations. See
`UPSTREAM_NOTICES.md` and `LICENSE`.

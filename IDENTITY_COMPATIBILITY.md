# NemessixPaste identity boundary

## Active identity

- Product/repository/local canonical folder: NemessixPaste
- Kotlin packages, SQLDelight and generated resources: com.destroyedteam.nemessixpaste
- JVM entry: com.destroyedteam.nemessixpaste.NemessixPaste
- CLI: nemessixpaste / nemessixpaste-cli
- JavaScript module: @nemessixpaste/core; NemessixPaste-prefixed exports
- macOS bundle/native host: com.destroyedteam.nemessixpaste
- New JVM overrides: nemessixpaste.*; new environment: NEMESSIXPASTE_*
- Only fork-controlled release/update endpoints are used by the product.

## Deliberate legacy exceptions

Do not replace these by search-and-replace:

1. SQLite crosspaste.db (including WAL/SHM) and browser IndexedDB crosspaste /
   crosspaste-blobs: retained inside the independent product data directory.
   Renaming without a coordinated desktop/CLI/browser migration would hide data.
2. Legacy data directories, LaunchAgents, keychain service prefixes, guide names,
   and pasteboard marker: read only for migration/recognition. New writes use
   the branded product identity. Regression fixtures preserve the old spelling.
3. DNS-SD service names, HTTP headers, websocket authentication domains, pairing
   domain separators/HKDF labels: byte-level protocol compatibility. Renaming
   these changes discovery and cryptographic transcripts, not just presentation.
4. Installed extension ID/public manifest key and allowed native origins: stable
   profile compatibility; independent store identity is a separate migration.
5. Original license notices, upstream issue links, archived documentation and
   third-party pinned download URLs: truthful provenance, not product branding.
6. Release-isolation tests intentionally contain forbidden upstream names.

All current source paths/classes/packages/resources use NemessixPaste. The
compatibility literals above do not imply ownership of upstream code or remove
AGPL obligations. See UPSTREAM_NOTICES.md and LICENSE.

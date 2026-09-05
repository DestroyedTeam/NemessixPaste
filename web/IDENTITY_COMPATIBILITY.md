# NemessixPaste extension identity

Active product and source identities are NemessixPaste, @nemessixpaste/core,
and com.destroyedteam.nemessixpaste. The old Kotlin/JS export ABI is no longer
published; desktop and extension must be built together from this revision.

The manifest public key and native-messaging allowed extension IDs are retained
for installed browser profile compatibility. This key is public, not a signing
private key. A separately planned, stable extension-ID migration is required
before independent store publishing; no ephemeral signing key is generated.

The existing IndexedDB database names, sync headers and cryptographic domain
separators are retained byte-for-byte. They are storage/protocol contracts,
not branding. See ../IDENTITY_COMPATIBILITY.md and ../UPSTREAM_NOTICES.md.

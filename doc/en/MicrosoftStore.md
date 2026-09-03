# Microsoft Store publishing (disabled)

NemessixPaste does not currently own a Microsoft Store product, publisher or
Store signing identity. The upstream CrossPaste Store identity is not valid for
this fork and must never be reused.

Both publication entry points therefore fail closed:

- [`.github/workflows/msstore-publish.yml`](../../.github/workflows/msstore-publish.yml)
  is manual-only, reads no credentials, and exits with an error.
- `scripts/publish-msstore.sh` performs no authentication, download, upload or
  Store API operation.

`build.conveyor.conf` intentionally contains no `windows.store` block. Release
builds may create a non-Store Windows package for private testing, but cannot
submit it to Microsoft.

## Requirements before enabling

Do not replace the stubs until all of the following are available and reviewed:

1. A DestroyedTeam-owned Partner Center product and package identity.
2. A fork-owned publisher certificate and documented signing rotation policy.
3. Repository/environment secrets dedicated to that identity, with protected
   default-branch deployment approval.
4. A private package source whose checksum and signature are verified before
   any upload.
5. A dry-run path and a human approval gate immediately before submission.
6. Tests proving that no upstream CrossPaste product ID, publisher, bucket or
   credentials are referenced.

Until then, a Microsoft Store release is unsupported by design.

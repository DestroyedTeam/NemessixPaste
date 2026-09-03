#!/usr/bin/env bash
set -euo pipefail

cat >&2 <<'EOF'
NemessixPaste Microsoft Store publishing is disabled.

The private fork has no DestroyedTeam-owned Store product, publisher or signing
identity. This fail-closed stub intentionally performs no authentication,
download, upload, submission lookup or publication.

Replace the stub only after the fork receives its own Store identity and the
repository documents the package source, signing verification and release gate.
EOF
exit 2

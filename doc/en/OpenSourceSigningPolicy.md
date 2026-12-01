# Open-Source Signing & Supply-Chain Verification Policy

NemessixPaste is an open-source project and does **not** require maintainers to purchase a paid Apple Developer Program membership or a commercial Windows Authenticode EV/OV certificate to build, distribute, and verify releases.

This policy adopts the standard zero-cost open-source desktop distribution model (aligned with projects such as Clash Party / Mihomo Party on Windows & Linux and modern GitHub Sigstore/SLSA provenance tooling):

## 1. Universal Supply-Chain Integrity (All Platforms)

Every packaged preview or release artifact ships with three layers of cryptographic verification:

1. **Per-Artifact SHA-256 Checksum Files (`*.sha256`) & Consolidated `SHA256SUMS-*.txt`**:
   - Generated automatically by `scripts/preview-package.py package` for both portable archives (`.zip`, `.tar.gz`) and native installers (`.msi`, `.dmg`, `.deb`).
   - Users can verify downloads locally:
     - **Windows (PowerShell)**: `Get-FileHash .\NemessixPaste-*.msi -Algorithm SHA256`
     - **macOS / Linux**: `shasum -a 256 -c SHA256SUMS-*.txt`
2. **Immutable Build Manifest (`BUILD-INFO.json` / `NemessixPaste-<tag>-<target>.json`)**:
   - Binds the exact Git commit SHA (`sourceCommit`), pinned JetBrains Runtime version, pinned OpenSSL `libcrypto` SHA-256, launcher/CLI SHA-256 digests, installer digest, and signing mode (`ad-hoc` or `unsigned`).
3. **GitHub Artifact Build Provenance Attestations (SLSA v1.0 / Sigstore OIDC)**:
   - Wired into `.github/workflows/build-preview.yml` via `actions/attest-build-provenance` using GitHub's built-in OIDC identity (zero stored private keys, zero paid accounts).
   - Once emitted on a public repository (or GitHub Team/Enterprise plan), any user can cryptographically verify that a downloaded `.msi`, `.zip`, or `.tar.gz` was built directly from the exact source commit in GitHub Actions:
     ```bash
     gh attestation verify NemessixPaste-v0.0.1-preview.3-windows-x64.msi \
       --repo DestroyedTeam/NemessixPaste
     ```

## 2. Platform-Specific Standards

| Platform | Default Zero-Cost OSS Signing | End-User First-Run / Verification Notes | Optional Upgrade Path (Never Required) |
| :--- | :--- | :--- | :--- |
| **Windows** | Unsigned `.msi` & portable `.zip` + `.sha256` + `SHA256SUMS` + GitHub Artifact Attestation (same pattern as Clash Party's Windows workflow) | On first run of an unsigned `.msi`, Windows SmartScreen may show *Windows protected your PC* -> click **More info** -> **Run anyway** after verifying the SHA-256 digest / GitHub attestation. | Once the repository is public and OSI-listed, eligible for **SignPath Foundation** free HSM-backed open-source Authenticode signing (`signpath.org`). |
| **macOS** | Certificate-free **ad-hoc deep code signature** (`codesign --force --deep --sign "-"`) verified strictly with `codesign --verify --deep --strict` by `scripts/macos-bundle-version.py` & `scripts/preview-package.py` | Required for Apple Silicon execution. Because ad-hoc builds are not Apple-notarized, downloaded bundles tagged with `com.apple.quarantine` can be cleared after verifying SHA-256: `xattr -cr /Applications/NemessixPaste.app`. | Local maintainers who have a personal signing identity may pass `-PmacSigningIdentity="..."` to Gradle; CI never requires paid Apple secrets. |
| **Linux** | `.tar.gz` / `.deb` + `.sha256` + `SHA256SUMS` + GitHub Artifact Attestation | Verify with `sha256sum -c` or `gh attestation verify`. | Optional detached GPG signature (`.asc`) if a maintainer chooses to publish a project GPG key. |

## 3. Hard Guardrails

- Preview and release workflows must never fall back to upstream third-party update channels, upstream signing identities, or leaked repository secrets (enforced by `.github/scripts/check-fork-release-isolation.sh`).
- Every unsigned or ad-hoc artifact truthfully declares `"signing": "unsigned"` or `"signing": "ad-hoc"` in its manifest and documentation; never misrepresent checksums or ad-hoc signatures as Apple Notarization or Windows EV Authenticode.

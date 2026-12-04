#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
cd "$ROOT"

release_files=(
    .github/workflows/build-preview.yml
    .github/workflows/release-pr.yml
    scripts/preview-package.py
    scripts/release-pr.py
    .github/workflows/build-release.yml
    .github/workflows/publish-release.yml
    .github/workflows/msstore-publish.yml
    .github/workflows/build-beta-linux.yml
    .github/scripts/validateAndUpdateVersion.js
    .github/scripts/package_appimage.sh
    scripts/build-oss-test-update.sh
    scripts/serve-fake-update.sh
    scripts/publish-msstore.sh
    build.conveyor.conf
    cli.conveyor.conf
    cli/build.gradle.kts
    conveyor.conf
    doc/en/MicrosoftStore.md
    doc/en/WindowsZipSelfUpdateTest.md
)

for file in "${release_files[@]}"; do
    [[ -f "$file" ]] || {
        echo "release isolation check: missing $file" >&2
        exit 1
    }
done

# These identifiers belong to the upstream project's publication channels.
# None may be executable or documented as a target in fork release tooling.
forbidden_regex='oss://crosspaste-desktop|https?://oss\.crosspaste\.com|ossutil|secrets\.ALIYUN_|secrets\.WINDOWS_(CLIENT_ID|CLIENT_SECRET|IDENTITY_NAME|PUBLISHER|PUBLISHER_DISPLAY_NAME|SELLER_ID|STORE_ID|TENANT_ID)|microsoft-store-apppublisher|msstore (publish|reconfigure|submission)'
if grep -En "$forbidden_regex" "${release_files[@]}"; then
    echo "release isolation check: upstream OSS/Store identity detected" >&2
    exit 1
fi

grep -q 'updates = none' conveyor.conf || {
    echo "release isolation check: Conveyor updates must remain disabled" >&2
    exit 1
}

grep -q 'display-name = "NemessixPaste"' conveyor.conf || {
    echo "release isolation check: unexpected Conveyor display identity" >&2
    exit 1
}

if grep -Eq '^[[:space:]]*((windows\.)?store[[:space:]]*(=|\{)|(store-id|identity-name|publisher|publisher-display-name)[[:space:]]*=)' build.conveyor.conf; then
    echo "release isolation check: a Microsoft Store identity is configured before fork provisioning" >&2
    exit 1
fi

if grep -Eq '^[[:space:]]+release:' .github/workflows/publish-release.yml .github/workflows/msstore-publish.yml; then
    echo "release isolation check: disabled publishers must not have automatic release triggers" >&2
    exit 1
fi

if grep -En 'crosspaste-cli' \
    cli/build.gradle.kts \
    cli.conveyor.conf \
    .github/scripts/package_appimage.sh \
    .github/workflows/build-release.yml; then
    echo "release isolation check: legacy CLI product name detected in packaged payload" >&2
    exit 1
fi

grep -Fq 'RELEASE_VERSION: ${{ inputs.release_version }}' .github/workflows/build-release.yml || {
    echo "release isolation check: manual release input is not wired into RELEASE_VERSION" >&2
    exit 1
}

release_input_block="$(grep -A4 -F '      release_version:' .github/workflows/build-release.yml || true)"
if ! grep -Eq '^[[:space:]]+required:[[:space:]]+true$' <<< "$release_input_block"; then
    echo "release isolation check: release_version dispatch input must remain required" >&2
    exit 1
fi

if grep -En 'GITHUB_REF(_NAME)?|github\.ref(_name)?' .github/workflows/build-release.yml; then
    echo "release isolation check: build-release must not derive versions from the dispatch branch ref" >&2
    exit 1
fi

if grep -Fq 'process.env.GITHUB_REF' .github/scripts/validateAndUpdateVersion.js; then
    echo "release isolation check: version validator must consume RELEASE_VERSION, not the dispatch branch ref" >&2
    exit 1
fi

cli_version_uses="$(grep -Fc '"-PcliVersion=${RELEASE_VERSION}"' .github/workflows/build-release.yml)"
if [[ "$cli_version_uses" -ne 2 ]]; then
    echo "release isolation check: every CLI platform must use the validated RELEASE_VERSION" >&2
    exit 1
fi

grep -Fq 'name: nemessixpaste-${{ env.RELEASE_VERSION }}-packages' .github/workflows/build-release.yml || {
    echo "release isolation check: private artifact name must use RELEASE_VERSION" >&2
    exit 1
}

echo "release isolation check: PASS"

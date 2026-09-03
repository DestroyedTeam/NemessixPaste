#!/bin/bash
set -euo pipefail

# Build an AppImage for every Linux tarball Conveyor produced under output/.
# Conveyor emits one tarball per Linux machine, named
#   nemessixpaste-<version>-linux-<arch>.tar.gz   (arch = amd64 | aarch64)
# so we iterate the known arches instead of assuming a single amd64 archive.
#
# The build runs on an x86_64 runner: the x86_64 appimagetool can package a
# foreign-arch AppDir as long as ARCH is set to the target — it fetches the
# matching runtime (runtime-<arch>) the same way it does for amd64. No qemu or
# arch-specific appimagetool binary is needed.

OUTPUT_DIR="output"
PRODUCT_ID="nemessixpaste"
# appimagetool was downloaded into the workspace root by the CI step.
APPIMAGETOOL="$(pwd)/appimagetool.AppImage"

# build_appimage <tar_file> <arch_token> <appimage_arch>
#   arch_token    matches the Conveyor tarball suffix and the output suffix (amd64 | aarch64)
#   appimage_arch the ARCH value appimagetool expects (x86_64 | aarch64)
build_appimage() {
    local TAR_FILE="$1"
    local ARCH_TOKEN="$2"
    local APPIMAGE_ARCH="$3"

    local BUILD_DIR="build/AppDir_${ARCH_TOKEN}"

    # Extract version from the strictly branded filename.
    # Example: nemessixpaste-1.2.4-1730-linux-amd64.tar.gz -> 1.2.4-1730
    local APP_VERSION
    local TAR_NAME
    local TAR_SUFFIX="-linux-${ARCH_TOKEN}.tar.gz"
    TAR_NAME="$(basename "$TAR_FILE")"
    case "$TAR_NAME" in
        "${PRODUCT_ID}-"*"${TAR_SUFFIX}") ;;
        *) echo "Error: unexpected NemessixPaste tarball name: $TAR_NAME" >&2; return 1 ;;
    esac
    APP_VERSION="${TAR_NAME#${PRODUCT_ID}-}"
    APP_VERSION="${APP_VERSION%${TAR_SUFFIX}}"
    echo "Packaging AppImage: arch=${ARCH_TOKEN} version=${APP_VERSION} (${TAR_FILE})"

    # Prepare the AppDir directory
    rm -rf "$BUILD_DIR"
    mkdir -p "$BUILD_DIR"

    echo "Extracting archive..."
    # Use --strip-components=1 to remove the top-level directory
    # (e.g. nemessixpaste-1.2.4/) and extract contents directly into BUILD_DIR
    tar -xzf "$TAR_FILE" -C "$BUILD_DIR" --strip-components=1

    # The CLI arrives with the tarball itself (it is an app input landing in
    # lib/app/bin/ — decision D6); just verify it is really there so a
    # packaging regression fails the build instead of silently shipping an
    # AppImage without the CLI.
    # The CLI payload is fully fork-branded; fail instead of shipping an
    # AppImage whose documented command cannot exist.
    test -x "$BUILD_DIR/lib/app/bin/nemessixpaste-cli"

    local GUI_LAUNCHER_NAME=""
    local candidate
    for candidate in NemessixPaste nemessixpaste; do
        if [[ -x "$BUILD_DIR/bin/$candidate" ]]; then
            GUI_LAUNCHER_NAME="$candidate"
            break
        fi
    done
    [[ -n "$GUI_LAUNCHER_NAME" ]] || {
        echo "Error: NemessixPaste GUI launcher missing from $BUILD_DIR/bin" >&2
        return 1
    }

    # Configure AppImage metadata (AppRun, Desktop file, Icon) inside a subshell
    # so the working directory stays at the workspace root for appimagetool.
    (
        cd "$BUILD_DIR"

        # Create the public NemessixPaste launcher.
        cat > AppRun <<EOF
#!/bin/sh
HERE="\$(dirname "\$(readlink -f "\${0}")")"
exec "\${HERE}/bin/${GUI_LAUNCHER_NAME}" "\$@"
EOF
        chmod +x AppRun

        # Move and fix the .desktop file
        # Find the .desktop file (assumed to be under share/applications)
        DESKTOP_FILE=$(find share/applications -name "*.desktop" -print -quit)
        test -n "$DESKTOP_FILE"
        cp "$DESKTOP_FILE" nemessixpaste.desktop
        sed -i.bak "s|^Exec=.*|Exec=${GUI_LAUNCHER_NAME}|g" nemessixpaste.desktop
        sed -i.bak 's|^Icon=.*|Icon=nemessixpaste|g' nemessixpaste.desktop
        rm -f nemessixpaste.desktop.bak

        # Conveyor may choose an rdns-based installed icon filename. Discover
        # the packaged icon instead of depending on any legacy filename, then
        # expose the AppImage-standard root icon under the fork's product id.
        ICON_SOURCE=$(find share/icons/hicolor -type f -path '*/apps/*.png' -print -quit)
        test -n "$ICON_SOURCE"
        cp "$ICON_SOURCE" nemessixpaste.png

        ln -s nemessixpaste.png .DirIcon
    )

    echo "Building AppImage..."
    # ARCH tells appimagetool the target architecture (and which runtime to use).
    # --appimage-extract-and-run avoids FUSE issues in CI environments.
    ARCH="$APPIMAGE_ARCH" "$APPIMAGETOOL" --appimage-extract-and-run \
        "$BUILD_DIR" \
        "${OUTPUT_DIR}/${PRODUCT_ID}-${APP_VERSION}-${ARCH_TOKEN}.AppImage"

    echo "Success! AppImage generated at: ${OUTPUT_DIR}/${PRODUCT_ID}-${APP_VERSION}-${ARCH_TOKEN}.AppImage"
}

# Map Conveyor's Linux tarball suffix -> appimagetool ARCH value, as
# "<tarball-suffix>:<appimagetool-arch>" pairs (avoids bash 4 associative arrays).
ARCH_PAIRS="amd64:x86_64 aarch64:aarch64"

shopt -s nullglob
built=0
for PAIR in $ARCH_PAIRS; do
    ARCH_TOKEN="${PAIR%%:*}"
    APPIMAGE_ARCH="${PAIR##*:}"
    for TAR_FILE in "${OUTPUT_DIR}/${PRODUCT_ID}-"*"-linux-${ARCH_TOKEN}.tar.gz"; do
        build_appimage "$TAR_FILE" "$ARCH_TOKEN" "$APPIMAGE_ARCH"
        built=1
    done
done

if [ "$built" -eq 0 ]; then
    echo "Error: No nemessixpaste-*-linux-*.tar.gz archive found in ${OUTPUT_DIR}"
    exit 1
fi

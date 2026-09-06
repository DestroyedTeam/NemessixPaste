#!/usr/bin/env bash

set -euo pipefail
umask 077

readonly APP_NAME="NemessixPaste"
readonly BUNDLE_ID="com.destroyedteam.nemessixpaste"
readonly LEGACY_APP_NAME="CrossPaste"
readonly LEGACY_BUNDLE_ID="com.crosspaste.mac"
readonly SCRIPT_DIR="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd)"
readonly REPO_ROOT="$(cd -- "${SCRIPT_DIR}/.." && pwd)"
readonly SOURCE_APP="${REPO_ROOT}/app/build/compose/binaries/main/app/${APP_NAME}.app"
readonly TARGET_APP="/Applications/${APP_NAME}.app"
readonly LEGACY_APP="/Applications/${LEGACY_APP_NAME}.app"
readonly JBR_HOME="${REPO_ROOT}/app/jbr/jbrsdk-21.0.9-osx-aarch64-b1163.94/Contents/Home"
readonly LAUNCH_AGENTS_DIRECTORY="${HOME}/Library/LaunchAgents"
readonly DISABLED_LAUNCH_AGENTS_DIRECTORY="${HOME}/Library/LaunchAgents.disabled"
readonly CURRENT_LAUNCH_AGENT="${LAUNCH_AGENTS_DIRECTORY}/${BUNDLE_ID}.plist"
readonly LEGACY_LAUNCH_AGENT="${LAUNCH_AGENTS_DIRECTORY}/${LEGACY_BUNDLE_ID}.plist"
readonly LEGACY_DISABLED_LAUNCH_AGENT="${DISABLED_LAUNCH_AGENTS_DIRECTORY}/${LEGACY_BUNDLE_ID}.plist.disabled-by-nemessixpaste"
readonly LEGACY_LAUNCH_AGENT_BACKUP_ROOT="${HOME}/Library/Application Support/NemessixPaste Installer/Legacy LaunchAgents"
readonly LEGACY_APP_SUPPORT="${HOME}/Library/Application Support/CrossPaste"
readonly CURRENT_APP_SUPPORT="${HOME}/Library/Application Support/NemessixPaste"
readonly LEGACY_APP_CONFIG="${LEGACY_APP_SUPPORT}/appConfig.json"
readonly CURRENT_APP_CONFIG="${CURRENT_APP_SUPPORT}/appConfig.json"
readonly ROLLBACK_ROOT="${HOME}/Library/Application Support/NemessixPaste Installer/Previous"
readonly LEGACY_ROLLBACK_APP="${ROLLBACK_ROOT}/${APP_NAME}.app"
readonly LEGACY_ROLLBACK_BACKUP="${ROLLBACK_ROOT}/${APP_NAME}.app.backup"
# LaunchServices registers bundle-shaped directories even when their terminal
# suffix is not .app. Keep the verified previous bundle inside an archive so it
# cannot become a second installed NemessixPaste instance.
readonly ROLLBACK_ARCHIVE="${ROLLBACK_ROOT}/${APP_NAME}.rollback.zip"
readonly LSREGISTER="/System/Library/Frameworks/CoreServices.framework/Frameworks/LaunchServices.framework/Support/lsregister"

build=true
launch=true
verify_only=false
staging_dir=""
install_transaction_dir=""
backup_app=""
rollback_staging=""
rollback_archive_created_this_run=""
runtime_state_backup_dir=""
legacy_launch_agent_backup_dir=""
install_in_progress=false
install_verified=false
had_existing_target=false
runtime_prepared=false
launch_agent_state_preserved=false
current_was_running=false
legacy_was_running=false
current_agent_was_loaded=false
legacy_agent_was_loaded=false
legacy_launch_agent_existed=false
legacy_disabled_launch_agent_existed=false
target_registration_attempted=false

usage() {
    cat <<EOF
Usage: $(basename "$0") [--no-build] [--no-launch] [--verify-only]

Build, locally ad-hoc sign, and install the NemessixPaste macOS app.

This script never creates, imports, unlocks, or changes a keychain. It uses a
certificate-free, build-bound ad-hoc signature while preserving hardened-runtime
flags and the packaged entitlements. macOS may require Accessibility permission
again after installing a different build; this avoids a spoofable identifier-only
signing requirement. The previously installed NemessixPaste bundle is retained
outside /Applications as a one-version rollback for Keychain authorization issues.
The rollback is stored as a verified zip archive so LaunchServices cannot treat
it as an installed app.

--verify-only builds/signs/verifies an isolated staging copy and exits before
stopping any process or changing /Applications. It also runs the isolated
LaunchAgent lifecycle and relocation/rollback self-tests without touching
~/Library. --no-launch never starts a RunAtLoad LaunchAgent.
EOF
}

path_exists() {
    [[ -e "$1" || -L "$1" ]]
}

copy_path_preserving_metadata() {
    local source_path="$1"
    local destination_path="$2"

    /bin/mkdir -p "$(/usr/bin/dirname "$destination_path")"
    /bin/rm -rf "$destination_path"
    /usr/bin/ditto "$source_path" "$destination_path"
}

atomic_restore_path() {
    local snapshot_path="$1"
    local destination_path="$2"
    local destination_directory
    local destination_name
    local restore_staging

    destination_directory="$(/usr/bin/dirname "$destination_path")"
    destination_name="$(/usr/bin/basename "$destination_path")"
    /bin/mkdir -p "$destination_directory"
    restore_staging="${destination_directory}/.${destination_name}.nemessixpaste-restore-${$}-${RANDOM}"
    /bin/rm -rf "$restore_staging"
    if ! /usr/bin/ditto "$snapshot_path" "$restore_staging"; then
        /bin/rm -rf "$restore_staging"
        return 1
    fi
    if ! /bin/mv -f "$restore_staging" "$destination_path"; then
        /bin/rm -rf "$restore_staging"
        return 1
    fi
}

preserve_legacy_launch_agent_files() {
    runtime_state_backup_dir="${staging_dir}/runtime-state"
    /bin/mkdir -p "$runtime_state_backup_dir"

    legacy_launch_agent_existed=false
    legacy_disabled_launch_agent_existed=false
    if path_exists "$LEGACY_LAUNCH_AGENT"; then
        copy_path_preserving_metadata \
            "$LEGACY_LAUNCH_AGENT" \
            "${runtime_state_backup_dir}/active/${LEGACY_BUNDLE_ID}.plist"
        legacy_launch_agent_existed=true
    fi
    if path_exists "$LEGACY_DISABLED_LAUNCH_AGENT"; then
        copy_path_preserving_metadata \
            "$LEGACY_DISABLED_LAUNCH_AGENT" \
            "${runtime_state_backup_dir}/preexisting-disabled/$(/usr/bin/basename "$LEGACY_DISABLED_LAUNCH_AGENT")"
        legacy_disabled_launch_agent_existed=true
    fi
    launch_agent_state_preserved=true
}

restore_preserved_legacy_launch_agent_files() {
    local restore_failed=false

    [[ "$launch_agent_state_preserved" == true ]] || return 0
    if [[ "$legacy_launch_agent_existed" == true ]]; then
        if ! atomic_restore_path \
            "${runtime_state_backup_dir}/active/${LEGACY_BUNDLE_ID}.plist" \
            "$LEGACY_LAUNCH_AGENT"; then
            echo "Failed to restore ${LEGACY_LAUNCH_AGENT}." >&2
            restore_failed=true
        fi
    fi
    if [[ "$legacy_disabled_launch_agent_existed" == true ]]; then
        if ! atomic_restore_path \
            "${runtime_state_backup_dir}/preexisting-disabled/$(/usr/bin/basename "$LEGACY_DISABLED_LAUNCH_AGENT")" \
            "$LEGACY_DISABLED_LAUNCH_AGENT"; then
            echo "Failed to restore ${LEGACY_DISABLED_LAUNCH_AGENT}." >&2
            restore_failed=true
        fi
    fi

    if [[ "$restore_failed" == true ]]; then
        return 1
    fi
    launch_agent_state_preserved=false
}

require_atomic_move_supported() {
    local source_path="$1"
    local destination_directory="$2"
    local source_device
    local destination_device

    source_device="$(/usr/bin/stat -f '%d' "$source_path")"
    destination_device="$(/usr/bin/stat -f '%d' "$destination_directory")"
    if [[ "$source_device" != "$destination_device" ]]; then
        echo "Refusing a non-atomic legacy LaunchAgent move across filesystems: ${source_path}" >&2
        return 1
    fi
}

relocate_launch_agent_files() {
    local active_source="$1"
    local disabled_source="$2"
    local backup_directory="$3"
    local active_destination="${backup_directory}/active/$(/usr/bin/basename "$active_source")"
    local disabled_destination="${backup_directory}/preexisting-disabled/$(/usr/bin/basename "$disabled_source")"

    /bin/mkdir -p \
        "$(/usr/bin/dirname "$active_destination")" \
        "$(/usr/bin/dirname "$disabled_destination")"
    if path_exists "$active_source"; then
        require_atomic_move_supported "$active_source" "$backup_directory"
        /bin/mv "$active_source" "$active_destination"
    fi
    if path_exists "$disabled_source"; then
        require_atomic_move_supported "$disabled_source" "$backup_directory"
        /bin/mv "$disabled_source" "$disabled_destination"
    fi
}

retire_legacy_launch_agent_files() {
    local backup_template

    if [[ "$legacy_launch_agent_existed" != true && "$legacy_disabled_launch_agent_existed" != true ]]; then
        return 0
    fi

    # Refuse to silently consume or lose a launch file that appeared/disappeared
    # while the application bundle was being replaced.
    if [[ "$legacy_launch_agent_existed" == true ]]; then
        if ! path_exists "$LEGACY_LAUNCH_AGENT"; then
            echo "Legacy LaunchAgent disappeared during installation: ${LEGACY_LAUNCH_AGENT}" >&2
            return 1
        fi
    elif path_exists "$LEGACY_LAUNCH_AGENT"; then
        echo "Legacy LaunchAgent appeared during installation: ${LEGACY_LAUNCH_AGENT}" >&2
        return 1
    fi
    if [[ "$legacy_disabled_launch_agent_existed" == true ]]; then
        if ! path_exists "$LEGACY_DISABLED_LAUNCH_AGENT"; then
            echo "Disabled legacy LaunchAgent disappeared during installation: ${LEGACY_DISABLED_LAUNCH_AGENT}" >&2
            return 1
        fi
    elif path_exists "$LEGACY_DISABLED_LAUNCH_AGENT"; then
        echo "Disabled legacy LaunchAgent appeared during installation: ${LEGACY_DISABLED_LAUNCH_AGENT}" >&2
        return 1
    fi

    /bin/mkdir -p "$LEGACY_LAUNCH_AGENT_BACKUP_ROOT"
    backup_template="${LEGACY_LAUNCH_AGENT_BACKUP_ROOT}/retired-$(/bin/date -u '+%Y%m%dT%H%M%SZ').XXXXXX"
    legacy_launch_agent_backup_dir="$(/usr/bin/mktemp -d "$backup_template")"
    relocate_launch_agent_files \
        "$LEGACY_LAUNCH_AGENT" \
        "$LEGACY_DISABLED_LAUNCH_AGENT" \
        "$legacy_launch_agent_backup_dir"

    if path_exists "$LEGACY_LAUNCH_AGENT" || path_exists "$LEGACY_DISABLED_LAUNCH_AGENT"; then
        echo "A legacy LaunchAgent remained in a launchd-visible location." >&2
        return 1
    fi
    if [[ "$legacy_launch_agent_existed" == true ]] && ! /usr/bin/cmp -s \
        "${runtime_state_backup_dir}/active/${LEGACY_BUNDLE_ID}.plist" \
        "${legacy_launch_agent_backup_dir}/active/${LEGACY_BUNDLE_ID}.plist"; then
        echo "Retired legacy LaunchAgent does not match its pre-install snapshot." >&2
        return 1
    fi
    if [[ "$legacy_disabled_launch_agent_existed" == true ]] && ! /usr/bin/cmp -s \
        "${runtime_state_backup_dir}/preexisting-disabled/$(/usr/bin/basename "$LEGACY_DISABLED_LAUNCH_AGENT")" \
        "${legacy_launch_agent_backup_dir}/preexisting-disabled/$(/usr/bin/basename "$LEGACY_DISABLED_LAUNCH_AGENT")"; then
        echo "Retired disabled LaunchAgent does not match its pre-install snapshot." >&2
        return 1
    fi
}

run_launch_agent_transaction_self_test() {
    local test_root="${staging_dir}/launch-agent-transaction-self-test"
    local active_path="${test_root}/Library/LaunchAgents/${LEGACY_BUNDLE_ID}.plist"
    local disabled_path="${test_root}/Library/LaunchAgents.disabled/${LEGACY_BUNDLE_ID}.plist.disabled-by-nemessixpaste"
    local snapshot_active="${test_root}/snapshots/active.plist"
    local snapshot_disabled="${test_root}/snapshots/disabled.plist"
    local retired_path="${test_root}/Library/Application Support/installer-backup/retired-test"

    /bin/mkdir -p \
        "$(/usr/bin/dirname "$active_path")" \
        "$(/usr/bin/dirname "$disabled_path")"
    /usr/bin/printf 'active launch agent\n' >"$active_path"
    /usr/bin/printf 'preexisting disabled launch agent\n' >"$disabled_path"
    copy_path_preserving_metadata "$active_path" "$snapshot_active"
    copy_path_preserving_metadata "$disabled_path" "$snapshot_disabled"

    relocate_launch_agent_files "$active_path" "$disabled_path" "$retired_path"
    ! path_exists "$active_path"
    ! path_exists "$disabled_path"
    /usr/bin/cmp -s "$snapshot_active" "${retired_path}/active/$(/usr/bin/basename "$active_path")"
    /usr/bin/cmp -s "$snapshot_disabled" "${retired_path}/preexisting-disabled/$(/usr/bin/basename "$disabled_path")"

    atomic_restore_path "$snapshot_active" "$active_path"
    atomic_restore_path "$snapshot_disabled" "$disabled_path"
    /usr/bin/cmp -s "$snapshot_active" "$active_path"
    /usr/bin/cmp -s "$snapshot_disabled" "$disabled_path"
    /bin/rm -rf "$test_root"
}

rollback_replacement_bundle() {
    local previous_bundle_existed="$1"
    local target_bundle="$2"
    local previous_bundle="$3"

    if [[ "$previous_bundle_existed" == true ]]; then
        if [[ -d "$previous_bundle" ]]; then
            /bin/rm -rf "$target_bundle" || return 1
            /bin/mv "$previous_bundle" "$target_bundle" || return 1
        elif [[ ! -d "$target_bundle" ]]; then
            echo "Previous application bundle is missing from both ${target_bundle} and ${previous_bundle}." >&2
            return 1
        fi
    else
        /bin/rm -rf "$target_bundle" || return 1
    fi
}

run_precommit_rollback_self_test() {
    local test_root="${staging_dir}/precommit-rollback-self-test"
    local target_bundle="${test_root}/${APP_NAME}.app"
    local replacement_bundle="${test_root}/${APP_NAME}.replacement.app"
    local previous_bundle="${test_root}/${APP_NAME}.previous.app"
    local old_marker="${target_bundle}/old-build"
    local new_marker="${replacement_bundle}/new-build"

    /bin/mkdir -p "$target_bundle" "$replacement_bundle"
    /usr/bin/printf 'old build\n' >"$old_marker"
    /usr/bin/printf 'new build\n' >"$new_marker"

    # Model a failure after the replacement is in place but before the commit
    # flag is set. The same rollback primitive is used by the EXIT trap.
    /bin/mv "$target_bundle" "$previous_bundle"
    /bin/mv "$replacement_bundle" "$target_bundle"
    rollback_replacement_bundle true "$target_bundle" "$previous_bundle"

    [[ -f "$old_marker" ]]
    [[ ! -e "${target_bundle}/new-build" ]]
    [[ ! -e "$previous_bundle" ]]
    /bin/rm -rf "$test_root"
}

cleanup() {
    local original_exit_status=$?
    local rollback_failed=false
    local safe_to_restore_runtime=true

    trap - EXIT HUP INT TERM
    # Cleanup must finish every rollback step even if one step fails. Restore
    # bundle/files before launchd and runtime so an old agent cannot start a new
    # bundle (or vice versa) during an interrupted transaction.
    set +e
    if [[ "$install_in_progress" == true && "$install_verified" != true ]]; then
        # A successful `open` can leave the replacement running even when it
        # exits the installer readiness gate. Stop only the exact executable
        # inside the target bundle before replacing that bundle on disk.
        bootout_launch_agent "$BUNDLE_ID" "$CURRENT_LAUNCH_AGENT"
        bootout_launch_agent "$LEGACY_BUNDLE_ID" "$LEGACY_LAUNCH_AGENT"
        if ! stop_bundle_process "$APP_NAME" "$TARGET_APP"; then
            echo "Failed to stop the interrupted replacement at ${TARGET_APP}." >&2
            rollback_failed=true
            safe_to_restore_runtime=false
        fi
        if [[ "$safe_to_restore_runtime" == true && "$had_existing_target" != true && "$target_registration_attempted" == true ]]; then
            if ! "$LSREGISTER" -u "$TARGET_APP" >/dev/null 2>&1; then
                echo "Failed to remove interrupted LaunchServices registration for ${TARGET_APP}." >&2
                rollback_failed=true
            fi
        fi
        if [[ "$safe_to_restore_runtime" == true ]] && \
            ! rollback_replacement_bundle "$had_existing_target" "$TARGET_APP" "$backup_app"; then
            echo "Failed to restore the previous application bundle from ${backup_app}." >&2
            rollback_failed=true
            safe_to_restore_runtime=false
        fi
    fi
    if [[ "$runtime_prepared" == true && "$install_verified" != true ]]; then
        if ! restore_preserved_legacy_launch_agent_files; then
            rollback_failed=true
        fi
        if [[ "$safe_to_restore_runtime" == true && "$had_existing_target" == true && -d "$TARGET_APP" && -x "$LSREGISTER" ]]; then
            if ! "$LSREGISTER" -f "$TARGET_APP" >/dev/null 2>&1; then
                echo "Failed to restore LaunchServices registration for ${TARGET_APP}." >&2
                rollback_failed=true
            fi
        fi
        if [[ "$safe_to_restore_runtime" == true ]]; then
            if ! restore_previous_runtime_state; then
                rollback_failed=true
            fi
        else
            echo "Skipped restoring launchd/running state because the application bundle could not be safely restored." >&2
            rollback_failed=true
        fi
    fi
    if [[ -n "$legacy_launch_agent_backup_dir" && -d "$legacy_launch_agent_backup_dir" && "$install_verified" != true ]]; then
        if [[ "$rollback_failed" == true ]]; then
            echo "Retained interrupted legacy LaunchAgent backup at ${legacy_launch_agent_backup_dir}." >&2
        else
            /bin/rm -rf "$legacy_launch_agent_backup_dir"
        fi
    fi
    if [[ "$install_verified" == true && "$had_existing_target" == true && \
        "$rollback_archive_created_this_run" != "$ROLLBACK_ARCHIVE" && \
        -n "$backup_app" && -d "$backup_app" ]]; then
        # The replacement is already committed, so do not roll it back merely
        # because archive publication failed. Preserve the immediate previous
        # bundle and any verified staged zip for explicit recovery instead of
        # deleting the only rollback generation during EXIT cleanup.
        echo "Retained the immediate previous app after rollback archive publication failed: ${backup_app}" >&2
        rollback_failed=true
    fi
    if [[ "$rollback_failed" == true ]]; then
        [[ -n "$install_transaction_dir" && -d "$install_transaction_dir" ]] && \
            echo "Retained installer transaction for manual recovery at ${install_transaction_dir}." >&2
        [[ -n "$staging_dir" && -d "$staging_dir" ]] && \
            echo "Retained installer runtime snapshots for manual recovery at ${staging_dir}." >&2
        [[ -n "$rollback_staging" ]] && path_exists "$rollback_staging" && \
            echo "Retained rollback staging for manual recovery at ${rollback_staging}." >&2
    else
        if [[ -n "$install_transaction_dir" && -d "$install_transaction_dir" ]]; then
            /bin/rm -rf "$install_transaction_dir"
        fi
        if [[ -n "$staging_dir" && -d "$staging_dir" ]]; then
            /bin/rm -rf "$staging_dir"
        fi
        if [[ -n "$rollback_staging" ]] && path_exists "$rollback_staging"; then
            /bin/rm -rf "$rollback_staging"
        fi
    fi

    if [[ "$rollback_failed" == true ]]; then
        exit 1
    fi
    exit "$original_exit_status"
}

trap cleanup EXIT
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 143' TERM

while (($# > 0)); do
    case "$1" in
        --no-build)
            build=false
            ;;
        --no-launch)
            launch=false
            ;;
        --verify-only)
            verify_only=true
            launch=false
            ;;
        -h | --help)
            usage
            exit 0
            ;;
        *)
            echo "Unknown argument: $1" >&2
            usage >&2
            exit 2
            ;;
    esac
    shift
done

if [[ "$(uname -s)" != "Darwin" ]]; then
    echo "This installer only supports macOS." >&2
    exit 1
fi

extract_entitlements() {
    local app_path="$1"
    local output_path="$2"

    /usr/bin/codesign -d --entitlements :- "$app_path" >"$output_path" 2>/dev/null
    /usr/bin/plutil -convert binary1 "$output_path"
}

verify_bundle_metadata() {
    local app_path="$1"
    local info_plist="${app_path}/Contents/Info.plist"
    local actual_bundle_id
    local actual_executable
    local actual_bundle_name

    actual_bundle_id="$(/usr/bin/plutil -extract CFBundleIdentifier raw "$info_plist")"
    actual_executable="$(/usr/bin/plutil -extract CFBundleExecutable raw "$info_plist")"
    actual_bundle_name="$(/usr/bin/plutil -extract CFBundleName raw "$info_plist")"
    if [[ "$actual_bundle_id" != "$BUNDLE_ID" ]]; then
        echo "Unexpected CFBundleIdentifier '${actual_bundle_id}' in ${info_plist}." >&2
        exit 1
    fi
    if [[ "$actual_executable" != "$APP_NAME" || "$actual_bundle_name" != "$APP_NAME" ]]; then
        echo "Unexpected executable/name metadata in ${info_plist}." >&2
        exit 1
    fi
    # Preview is a version label, not a different local data/Keychain identity.
    /usr/bin/python3 "${SCRIPT_DIR}/packaged-runtime-guard.py" identity \
        --config "${app_path}/Contents/app/${APP_NAME}.cfg"
}

verify_signed_app() {
    local app_path="$1"
    local expected_entitlements="$2"
    local actual_entitlements="${staging_dir}/actual-entitlements-$RANDOM.plist"
    local signature_details
    local requirement

    /usr/bin/codesign --verify --deep --strict --verbose=2 "$app_path"
    signature_details="$(/usr/bin/codesign -d --verbose=4 "$app_path" 2>&1)"
    requirement="$(/usr/bin/codesign -d -r- "$app_path" 2>&1)"
    extract_entitlements "$app_path" "$actual_entitlements"

    if ! printf '%s\n' "$signature_details" | /usr/bin/grep -Eq 'flags=.*runtime'; then
        echo "Hardened runtime flag is missing from ${app_path}." >&2
        exit 1
    fi
    if ! /usr/bin/cmp -s "$expected_entitlements" "$actual_entitlements"; then
        echo "Signing changed the packaged entitlements for ${app_path}." >&2
        exit 1
    fi
    if [[ "$requirement" != *'designated => cdhash H"'* ]]; then
        echo "Designated requirement is not bound to this build's code-directory hash." >&2
        exit 1
    fi
    if ! printf '%s\n' "$signature_details" | /usr/bin/grep -Fq 'Signature=adhoc'; then
        echo "The local installation unexpectedly used a keychain-backed signing identity." >&2
        exit 1
    fi
}

registered_nemessixpaste_bundle_paths_from_dump() {
    /usr/bin/awk -v expected_id="$BUNDLE_ID" '
        /^---/ || /^bundle id:[[:space:]]+/ {
            path = ""
        }
        /^path:[[:space:]]+/ {
            path = $0
            sub(/^path:[[:space:]]+/, "", path)
            sub(/[[:space:]]+\(0x[[:xdigit:]]+\)$/, "", path)
        }
        /^identifier:[[:space:]]+/ {
            identifier = $0
            sub(/^identifier:[[:space:]]+/, "", identifier)
            if (identifier == expected_id && path != "") print path
            path = ""
        }
    ' | /usr/bin/sort -u
}

registered_nemessixpaste_bundle_paths() {
    # The LaunchServices dump can be tens of megabytes. Stream it through awk
    # instead of expanding the full database as one argv entry to /usr/bin/printf
    # (which fails with E2BIG on a populated machine). `pipefail` preserves a
    # non-zero lsregister status.
    "$LSREGISTER" -dump 2>/dev/null | registered_nemessixpaste_bundle_paths_from_dump
}

launch_services_paths_include_target() {
    local paths="$1"
    local expected_target="$2"
    local candidate

    while IFS= read -r candidate; do
        if [[ "$candidate" == "$expected_target" ]]; then
            return 0
        fi
    done <<<"$paths"
    return 1
}

launch_services_paths_are_target_only() {
    local paths="$1"
    local expected_target="$2"
    local candidate
    local target_count=0

    while IFS= read -r candidate; do
        [[ -n "$candidate" ]] || continue
        if [[ "$candidate" != "$expected_target" ]]; then
            return 1
        fi
        target_count=$((target_count + 1))
    done <<<"$paths"
    [[ "$target_count" -eq 1 ]]
}

verify_target_launch_services_registration() {
    local registered_paths

    registered_paths="$(registered_nemessixpaste_bundle_paths)" || return 1
    if ! launch_services_paths_include_target "$registered_paths" "$TARGET_APP"; then
        echo "LaunchServices did not retain the installed bundle registration: ${TARGET_APP}" >&2
        return 1
    fi
}

unregister_duplicate_bundle_paths() {
    local candidate
    local candidate_bundle_id
    local remaining_paths
    local registered_paths

    # LaunchServices can remember jpackage output, installer transaction and
    # rollback copies even after those paths disappear. Multiple registrations
    # with one production bundle ID make TCC and menu-bar managers resolve an
    # arbitrary copy. Keep only the installed /Applications bundle registered.
    registered_paths="$(registered_nemessixpaste_bundle_paths)" || return 1
    if ! launch_services_paths_include_target "$registered_paths" "$TARGET_APP"; then
        echo "LaunchServices is missing the installed bundle before deduplication: ${TARGET_APP}" >&2
        return 1
    fi

    # Validate every live path before mutating LaunchServices. In particular,
    # never pass a path alias for TARGET_APP to `lsregister -u`: LaunchServices
    # may treat it as the production registration and remove the target too.
    while IFS= read -r candidate; do
        [[ -n "$candidate" && "$candidate" != "$TARGET_APP" ]] || continue
        if [[ -d "$candidate" ]]; then
            if [[ "$candidate" -ef "$TARGET_APP" ]]; then
                echo "Refusing to unregister a LaunchServices alias of ${TARGET_APP}: ${candidate}" >&2
                return 1
            fi
            candidate_bundle_id="$(
                /usr/bin/plutil -extract CFBundleIdentifier raw \
                    "${candidate}/Contents/Info.plist" 2>/dev/null || true
            )"
            if [[ "$candidate_bundle_id" != "$BUNDLE_ID" ]]; then
                echo "LaunchServices path changed identity while deduplicating: ${candidate}" >&2
                return 1
            fi
        fi
    done <<<"$registered_paths"

    while IFS= read -r candidate; do
        [[ -n "$candidate" && "$candidate" != "$TARGET_APP" ]] || continue
        if ! "$LSREGISTER" -u "$candidate" >/dev/null 2>&1; then
            # LaunchServices may coalesce stale records while processing an
            # earlier unregister and then return non-zero for a path that has
            # already disappeared. Re-read the database before treating that
            # idempotent state as a failure.
            remaining_paths="$(registered_nemessixpaste_bundle_paths)" || return 1
            if launch_services_paths_include_target "$remaining_paths" "$candidate"; then
                echo "Failed to unregister duplicate LaunchServices bundle: ${candidate}" >&2
                return 1
            fi
            echo "Duplicate LaunchServices bundle was already absent: ${candidate}"
            continue
        fi
        echo "Unregistered duplicate LaunchServices bundle: ${candidate}"
    done <<<"$registered_paths"

    # Reassert the production path even if LaunchServices coalesced one of the
    # removed records more broadly than its literal path.
    if ! "$LSREGISTER" -f "$TARGET_APP" >/dev/null 2>&1; then
        echo "Failed to reassert the production LaunchServices registration: ${TARGET_APP}" >&2
        return 1
    fi
    registered_paths="$(registered_nemessixpaste_bundle_paths)" || return 1
    if ! launch_services_paths_are_target_only "$registered_paths" "$TARGET_APP"; then
        echo "LaunchServices registration is not uniquely bound to ${TARGET_APP}." >&2
        /usr/bin/printf '%s\n' "$registered_paths" >&2
        return 1
    fi
}

run_launch_services_parser_self_test() {
    local parsed
    local expected

    parsed="$(
        /usr/bin/printf '%s\n' \
            'path:                       /Applications/NemessixPaste.app (0x1)' \
            'identifier:                 com.destroyedteam.nemessixpaste' \
            'path:                       /tmp/build/NemessixPaste.app (0x2)' \
            'identifier:                 com.destroyedteam.nemessixpaste' \
            'path:                       /Applications/Unrelated.app (0x3)' \
            'identifier:                 example.unrelated' \
            'path:                       /tmp/stale/NemessixPaste.app (0x4)' \
            '--------------------------------------------------------------------------------' \
            'identifier:                 com.destroyedteam.nemessixpaste' |
            registered_nemessixpaste_bundle_paths_from_dump
    )"
    expected="$(
        /usr/bin/printf '%s\n' \
            '/Applications/NemessixPaste.app' \
            '/tmp/build/NemessixPaste.app'
    )"
    [[ "$parsed" == "$expected" ]]
    launch_services_paths_include_target "$parsed" '/Applications/NemessixPaste.app'
    ! launch_services_paths_include_target '' '/Applications/NemessixPaste.app'
    ! launch_services_paths_include_target '/tmp/build/NemessixPaste.app' '/Applications/NemessixPaste.app'
    ! launch_services_paths_are_target_only "$parsed" '/Applications/NemessixPaste.app'
    launch_services_paths_are_target_only '/Applications/NemessixPaste.app' '/Applications/NemessixPaste.app'
    ! launch_services_paths_are_target_only '' '/Applications/NemessixPaste.app'
}

prepare_rollback_storage_root() {
    local rollback_root="$1"

    # Inspect the nearest existing ancestor before mkdir. Creating first would
    # allow a symlinked ancestor to redirect writes into the installed bundle
    # before rollback_storage_paths_are_safe() had a chance to reject it.
    if ! /usr/bin/python3 - "$rollback_root" <<'PY'
import os
import sys

path = sys.argv[1]
if not os.path.isabs(path) or os.path.abspath(path) != path:
    raise SystemExit(1)
cursor = path
while not os.path.lexists(cursor):
    parent = os.path.dirname(cursor)
    if parent == cursor:
        raise SystemExit(1)
    cursor = parent
if not os.path.isdir(cursor):
    raise SystemExit(1)
raise SystemExit(0 if os.path.abspath(cursor) == os.path.realpath(cursor) else 1)
PY
    then
        return 1
    fi
    /bin/mkdir -p "$rollback_root"
}

rollback_storage_paths_are_safe() {
    local legacy_app="$1"
    local legacy_backup="$2"
    local rollback_archive="$3"
    local rollback_root="$4"

    [[ "$rollback_root" == /* && -d "$rollback_root" && ! -L "$rollback_root" ]] || return 1
    [[ "$legacy_app" == "${rollback_root}/${APP_NAME}.app" ]] || return 1
    [[ "$legacy_backup" == "${rollback_root}/${APP_NAME}.app.backup" ]] || return 1
    [[ "$rollback_archive" == "${rollback_root}/${APP_NAME}.rollback.zip" ]] || return 1

    # Reject a symlink in any ancestor of the storage root, not only a symlink
    # at the final component. Otherwise a crafted Previous -> /Applications
    # alias could make a rollback migration move the production bundle.
    if ! /usr/bin/python3 - "$rollback_root" <<'PY'
import os
import sys
path = sys.argv[1]
raise SystemExit(0 if os.path.abspath(path) == os.path.realpath(path) else 1)
PY
    then
        return 1
    fi

    local candidate
    for candidate in "$legacy_app" "$legacy_backup"; do
        if path_exists "$candidate" && [[ -e "$TARGET_APP" && "$candidate" -ef "$TARGET_APP" ]]; then
            return 1
        fi
    done
    if path_exists "$rollback_archive" && [[ -L "$rollback_archive" || ! -f "$rollback_archive" ]]; then
        return 1
    fi
}

rollback_bundle_is_usable() {
    local app_path="$1"
    local bundle_id
    local executable
    local bundle_name

    [[ -d "$app_path" && ! -L "$app_path" ]] || return 1
    bundle_id="$(
        /usr/bin/plutil -extract CFBundleIdentifier raw \
            "${app_path}/Contents/Info.plist" 2>/dev/null || true
    )"
    executable="$(
        /usr/bin/plutil -extract CFBundleExecutable raw \
            "${app_path}/Contents/Info.plist" 2>/dev/null || true
    )"
    bundle_name="$(
        /usr/bin/plutil -extract CFBundleName raw \
            "${app_path}/Contents/Info.plist" 2>/dev/null || true
    )"
    [[ "$bundle_id" == "$BUNDLE_ID" ]] || return 1
    [[ "$executable" == "$APP_NAME" && "$bundle_name" == "$APP_NAME" ]] || return 1
    /usr/bin/codesign --verify --deep --strict "$app_path" >/dev/null 2>&1
}

rollback_archive_is_usable() {
    local archive_path="$1"
    local verify_root="${staging_dir}/rollback-archive-verify-${RANDOM}-${RANDOM}"
    local verified_app="${verify_root}/${APP_NAME}.app"
    local result=1

    [[ -f "$archive_path" && ! -L "$archive_path" ]] || return 1
    if ! /usr/bin/python3 - "$archive_path" "$APP_NAME" <<'PY'
import pathlib
import sys
import zipfile

archive = sys.argv[1]
expected_root = f"{sys.argv[2]}.app"
try:
    with zipfile.ZipFile(archive) as source:
        names = [item.filename for item in source.infolist()]
except (OSError, zipfile.BadZipFile):
    raise SystemExit(1)

roots = set()
for name in names:
    path = pathlib.PurePosixPath(name)
    if path.is_absolute() or ".." in path.parts or "\\" in name:
        raise SystemExit(1)
    if path.parts and path.parts[0] != "__MACOSX":
        roots.add(path.parts[0])
raise SystemExit(0 if roots == {expected_root} else 1)
PY
    then
        return 1
    fi
    /bin/rm -rf "$verify_root"
    /bin/mkdir -p "$verify_root"
    if /usr/bin/ditto -x -k "$archive_path" "$verify_root" >/dev/null 2>&1 && \
        rollback_bundle_is_usable "$verified_app"; then
        result=0
    fi
    /bin/rm -rf "$verify_root"
    return "$result"
}

stage_previous_bundle_for_rollback() {
    local previous_app="$1"
    local rollback_archive="${2:-$ROLLBACK_ARCHIVE}"
    local rollback_root="${3:-$ROLLBACK_ROOT}"
    local legacy_app="${4:-${rollback_root}/${APP_NAME}.app}"
    local legacy_backup="${5:-${rollback_root}/${APP_NAME}.app.backup}"
    local bundle_staging_root="${staging_dir}/rollback-bundle-${RANDOM}-${RANDOM}"
    local bundle_staging="${bundle_staging_root}/${APP_NAME}.app"

    if ! prepare_rollback_storage_root "$rollback_root"; then
        echo "Refusing a rollback storage root with an unsafe existing ancestor: ${rollback_root}" >&2
        return 1
    fi
    if ! rollback_storage_paths_are_safe \
        "$legacy_app" "$legacy_backup" "$rollback_archive" "$rollback_root"; then
        echo "Refusing unsafe rollback storage before retaining the previous bundle." >&2
        return 1
    fi
    if ! rollback_bundle_is_usable "$previous_app"; then
        echo "Refusing to archive an unusable previous bundle: ${previous_app}" >&2
        return 1
    fi

    /bin/rm -rf "$bundle_staging_root"
    /bin/mkdir -p "$bundle_staging_root"
    /usr/bin/ditto "$previous_app" "$bundle_staging"
    rollback_bundle_is_usable "$bundle_staging"

    rollback_staging="${rollback_root}/.${APP_NAME}.rollback-${RANDOM}-${RANDOM}.zip"
    /bin/rm -f "$rollback_staging"
    /usr/bin/ditto -c -k --sequesterRsrc --keepParent "$bundle_staging" "$rollback_staging"
    if ! rollback_archive_is_usable "$rollback_staging"; then
        echo "The staged rollback archive failed extraction and signature verification." >&2
        return 1
    fi
    /bin/rm -rf "$bundle_staging_root"
}

publish_staged_rollback_archive() {
    local rollback_archive="${1:-$ROLLBACK_ARCHIVE}"
    local rollback_root="${2:-$ROLLBACK_ROOT}"
    local legacy_app="${3:-${rollback_root}/${APP_NAME}.app}"
    local legacy_backup="${4:-${rollback_root}/${APP_NAME}.app.backup}"

    [[ -n "$rollback_staging" && -f "$rollback_staging" && ! -L "$rollback_staging" ]] || return 1
    rollback_storage_paths_are_safe \
        "$legacy_app" "$legacy_backup" "$rollback_archive" "$rollback_root"
    rollback_archive_is_usable "$rollback_staging"
    # Staging and destination share one directory. A single forced rename
    # atomically replaces an older archive; never unlink the known-good archive
    # first, because a subsequent move failure would otherwise lose both
    # rollback generations.
    /bin/mv -f "$rollback_staging" "$rollback_archive"
    rollback_staging=""
    rollback_archive_created_this_run="$rollback_archive"
}

retain_previous_bundle_for_rollback() {
    local previous_app="$1"
    local rollback_archive="${2:-$ROLLBACK_ARCHIVE}"
    local rollback_root="${3:-$ROLLBACK_ROOT}"
    local legacy_app="${4:-${rollback_root}/${APP_NAME}.app}"
    local legacy_backup="${5:-${rollback_root}/${APP_NAME}.app.backup}"

    stage_previous_bundle_for_rollback \
        "$previous_app" "$rollback_archive" "$rollback_root" "$legacy_app" "$legacy_backup"
    publish_staged_rollback_archive \
        "$rollback_archive" "$rollback_root" "$legacy_app" "$legacy_backup"
}

retire_legacy_rollback_bundles() {
    local legacy_app="${1:-$LEGACY_ROLLBACK_APP}"
    local legacy_backup="${2:-$LEGACY_ROLLBACK_BACKUP}"
    local rollback_archive="${3:-$ROLLBACK_ARCHIVE}"
    local rollback_root="${4:-$ROLLBACK_ROOT}"
    local candidate
    local source_bundle=""

    if ! path_exists "$legacy_app" && ! path_exists "$legacy_backup"; then
        return 0
    fi
    if ! rollback_storage_paths_are_safe \
        "$legacy_app" "$legacy_backup" "$rollback_archive" "$rollback_root"; then
        echo "Refusing unsafe rollback storage paths under ${rollback_root}." >&2
        return 1
    fi
    # .app.backup was the immediately previous installed build written by the
    # last installer generation; the plain .app is the still older legacy copy.
    # Validate both, but prefer the newer backup whenever a current install has
    # not already produced the authoritative archive for this run.
    for candidate in "$legacy_backup" "$legacy_app"; do
        path_exists "$candidate" || continue
        if ! rollback_bundle_is_usable "$candidate"; then
            echo "Refusing to retire an unusable legacy rollback: ${candidate}" >&2
            return 1
        fi
        [[ -n "$source_bundle" ]] || source_bundle="$candidate"
    done

    # Never trust a preexisting user-writable archive as the sole reason to
    # delete signed bundle backups. Either the current install already created
    # this exact archive from its verified previous app, or recreate it now
    # from one of the verified legacy bundles.
    if [[ "$rollback_archive_created_this_run" != "$rollback_archive" ]]; then
        retain_previous_bundle_for_rollback \
            "$source_bundle" "$rollback_archive" "$rollback_root" "$legacy_app" "$legacy_backup"
    fi
    if ! rollback_archive_is_usable "$rollback_archive"; then
        echo "Refusing to retire legacy rollback bundles without a verified archive." >&2
        return 1
    fi

    for candidate in "$legacy_app" "$legacy_backup"; do
        path_exists "$candidate" || continue
        if ! /bin/rm -rf "$candidate"; then
            echo "Failed to retire LaunchServices-visible rollback bundle: ${candidate}" >&2
            return 1
        fi
    done
}

run_rollback_storage_self_test() {
    local test_root
    test_root="$(
        /usr/bin/python3 - "${staging_dir}/rollback-storage-self-test" <<'PY'
import os
import sys
print(os.path.realpath(sys.argv[1]))
PY
    )"
    local legacy_app="${test_root}/${APP_NAME}.app"
    local legacy_backup="${test_root}/${APP_NAME}.app.backup"
    local rollback_archive="${test_root}/${APP_NAME}.rollback.zip"
    local archive_extract="${test_root}.archive-extract"
    local unrelated_target="${test_root}/unrelated"
    local ancestor_real="${test_root}.ancestor-real"
    local ancestor_link="${test_root}.ancestor-link"
    local redirected_root="${ancestor_link}/missing/Previous"
    local ancestor_source="${staging_dir}/rollback-ancestor-source-${RANDOM}.app"
    # Keep fixture calls from mutating the real install run's archive receipt.
    # Bash dynamic scoping lets the helpers above update this local test value.
    local rollback_archive_created_this_run=""

    create_signed_rollback_fixture() {
        local fixture="$1"
        local marker="$2"

        /bin/mkdir -p "${fixture}/Contents/MacOS" "${fixture}/Contents/Resources"
        /usr/bin/python3 - "${fixture}/Contents/Info.plist" "$BUNDLE_ID" "$APP_NAME" <<'PY'
import plistlib
import sys
with open(sys.argv[1], "wb") as output:
    plistlib.dump(
        {
            "CFBundleIdentifier": sys.argv[2],
            "CFBundleExecutable": sys.argv[3],
            "CFBundleName": sys.argv[3],
            "CFBundlePackageType": "APPL",
        },
        output,
    )
PY
        /usr/bin/printf '#!/bin/sh\nexit 0\n' >"${fixture}/Contents/MacOS/${APP_NAME}"
        /bin/chmod 0700 "${fixture}/Contents/MacOS/${APP_NAME}"
        /usr/bin/printf '%s\n' "$marker" >"${fixture}/Contents/Resources/${marker}-marker"
        /usr/bin/codesign --force --deep --sign - "$fixture" >/dev/null
    }

    # A missing storage root below a symlinked ancestor must be rejected before
    # mkdir can create any redirected directory or write archive data there.
    create_signed_rollback_fixture "$ancestor_source" ancestor
    /bin/mkdir -p "$ancestor_real"
    /bin/ln -s "$ancestor_real" "$ancestor_link"
    ! retain_previous_bundle_for_rollback \
        "$ancestor_source" \
        "${redirected_root}/${APP_NAME}.rollback.zip" \
        "$redirected_root" \
        "${redirected_root}/${APP_NAME}.app" \
        "${redirected_root}/${APP_NAME}.app.backup" 2>/dev/null
    [[ ! -e "${ancestor_real}/missing" ]]
    /bin/rm -rf "$ancestor_link" "$ancestor_real" "$ancestor_source"

    /bin/mkdir -p "$test_root"
    create_signed_rollback_fixture "$legacy_app" legacy
    retire_legacy_rollback_bundles "$legacy_app" "$legacy_backup" "$rollback_archive" "$test_root"
    ! path_exists "$legacy_app"
    rollback_archive_is_usable "$rollback_archive"
    /bin/rm -rf "$archive_extract"
    /bin/mkdir -p "$archive_extract"
    /usr/bin/ditto -x -k "$rollback_archive" "$archive_extract"
    [[ -f "${archive_extract}/${APP_NAME}.app/Contents/Resources/legacy-marker" ]]

    # Both LaunchServices-visible legacy generations are retired only after a
    # verified archive is already available. Simulate a fresh installer run so
    # the newer .app.backup must replace the older archive created above.
    rollback_archive_created_this_run=""
    create_signed_rollback_fixture "$legacy_app" older
    create_signed_rollback_fixture "$legacy_backup" backup
    retire_legacy_rollback_bundles "$legacy_app" "$legacy_backup" "$rollback_archive" "$test_root"
    ! path_exists "$legacy_app"
    ! path_exists "$legacy_backup"
    rollback_archive_is_usable "$rollback_archive"
    /bin/rm -rf "$archive_extract"
    /bin/mkdir -p "$archive_extract"
    /usr/bin/ditto -x -k "$rollback_archive" "$archive_extract"
    [[ -f "${archive_extract}/${APP_NAME}.app/Contents/Resources/backup-marker" ]]
    [[ ! -e "${archive_extract}/${APP_NAME}.app/Contents/Resources/older-marker" ]]

    # Never follow or delete a symlink placed at a legacy rollback path.
    /bin/mkdir -p "$unrelated_target"
    /usr/bin/printf 'unrelated\n' >"${unrelated_target}/marker"
    /bin/ln -s "$unrelated_target" "$legacy_app"
    ! retire_legacy_rollback_bundles \
        "$legacy_app" "$legacy_backup" "$rollback_archive" "$test_root" 2>/dev/null
    [[ -L "$legacy_app" ]]
    [[ -f "${unrelated_target}/marker" ]]

    [[ "$legacy_app" == *.app ]]
    [[ "$legacy_backup" == *.app.backup ]]
    [[ "$rollback_archive" == *.zip ]]

    # A symlinked storage root must never redirect retirement into another
    # directory, even when the leaf itself is a normal application bundle.
    /bin/rm -rf "$test_root"
    /bin/mkdir -p "${test_root}.real"
    /bin/ln -s "${test_root}.real" "$test_root"
    create_signed_rollback_fixture "${test_root}.real/${APP_NAME}.app" redirected
    ! retire_legacy_rollback_bundles \
        "$legacy_app" "$legacy_backup" "$rollback_archive" "$test_root" 2>/dev/null
    [[ -f "${test_root}.real/${APP_NAME}.app/Contents/Resources/redirected-marker" ]]

    /bin/rm -rf "$test_root"
    /bin/rm -rf "$archive_extract"
    /bin/rm -rf "$ancestor_link" "$ancestor_real" "$ancestor_source"
    /bin/rm -rf "${test_root}.real"
}

read_auto_start_preference() {
    local config_path="${1:-}"
    if [[ -n "$config_path" ]]; then
        :
    elif [[ -f "$CURRENT_APP_CONFIG" ]]; then
        config_path="$CURRENT_APP_CONFIG"
    elif [[ -f "$LEGACY_APP_CONFIG" ]]; then
        config_path="$LEGACY_APP_CONFIG"
    else
        /usr/bin/printf 'unknown\n'
        return 0
    fi
    /usr/bin/python3 - "$config_path" <<'PY'
import json
import sys
try:
    with open(sys.argv[1], encoding="utf-8") as source:
        value = json.load(source).get("enableAutoStartUp")
except (OSError, UnicodeError, json.JSONDecodeError, AttributeError):
    value = None
print("enabled" if value is True else "disabled" if value is False else "unknown")
PY
}

current_launch_agent_matches_expected() {
    local plist_path="${1:-$CURRENT_LAUNCH_AGENT}"
    [[ -f "$plist_path" && ! -L "$plist_path" ]] || return 1
    /usr/bin/python3 - "$plist_path" "$BUNDLE_ID" "${TARGET_APP}/Contents/MacOS/${APP_NAME}" <<'PY'
import plistlib
import sys
expected = {
    "Label": sys.argv[2],
    "ProgramArguments": [sys.argv[3], "--minimize"],
    "RunAtLoad": True,
}
try:
    with open(sys.argv[1], "rb") as source:
        actual = plistlib.load(source)
except (OSError, plistlib.InvalidFileException):
    raise SystemExit(1)
raise SystemExit(0 if actual == expected else 1)
PY
}

select_install_launch_mode() {
    local launch_requested="$1"
    local was_loaded="$2"
    local preference="$3"
    local plist_valid="$4"
    if [[ "$launch_requested" != true ]]; then
        /usr/bin/printf 'none\n'
    elif [[ "$plist_valid" == true ]] && \
        { [[ "$preference" == enabled ]] || [[ "$preference" == unknown && "$was_loaded" == true ]]; }; then
        /usr/bin/printf 'bootstrap\n'
    else
        /usr/bin/printf 'open\n'
    fi
}

select_restore_running_mode() {
    local was_running="$1"
    local agent_loaded="$2"
    if [[ "$was_running" != true ]]; then
        /usr/bin/printf 'none\n'
    elif [[ "$agent_loaded" == true ]]; then
        /usr/bin/printf 'wait\n'
    else
        /usr/bin/printf 'open\n'
    fi
}

run_launch_agent_lifecycle_self_test() {
    local root="${staging_dir}/launch-agent-lifecycle-self-test"
    /bin/mkdir -p "$root"
    /usr/bin/python3 - "$root" "$BUNDLE_ID" "${TARGET_APP}/Contents/MacOS/${APP_NAME}" <<'PY'
import json
import pathlib
import plistlib
import sys
root = pathlib.Path(sys.argv[1])
valid = {"Label": sys.argv[2], "ProgramArguments": [sys.argv[3], "--minimize"], "RunAtLoad": True}
for name, value in {
    "valid": valid,
    "wrong-path": {**valid, "ProgramArguments": ["/tmp/wrong", "--minimize"]},
    "extra-key": {**valid, "KeepAlive": True},
}.items():
    with (root / f"{name}.plist").open("wb") as output:
        plistlib.dump(value, output)
(root / "malformed.plist").write_text("invalid", encoding="utf-8")
(root / "enabled.json").write_text(json.dumps({"enableAutoStartUp": True}), encoding="utf-8")
(root / "disabled.json").write_text(json.dumps({"enableAutoStartUp": False}), encoding="utf-8")
(root / "malformed.json").write_text("invalid", encoding="utf-8")
PY
    current_launch_agent_matches_expected "${root}/valid.plist"
    ! current_launch_agent_matches_expected "${root}/wrong-path.plist"
    ! current_launch_agent_matches_expected "${root}/extra-key.plist"
    ! current_launch_agent_matches_expected "${root}/malformed.plist"
    [[ "$(read_auto_start_preference "${root}/enabled.json")" == enabled ]]
    [[ "$(read_auto_start_preference "${root}/disabled.json")" == disabled ]]
    [[ "$(read_auto_start_preference "${root}/malformed.json")" == unknown ]]
    [[ "$(read_auto_start_preference "${root}/missing.json")" == unknown ]]
    [[ "$(select_install_launch_mode false true enabled true)" == none ]]
    [[ "$(select_install_launch_mode true false enabled true)" == bootstrap ]]
    [[ "$(select_install_launch_mode true true unknown true)" == bootstrap ]]
    [[ "$(select_install_launch_mode true true disabled true)" == open ]]
    [[ "$(select_install_launch_mode true false enabled false)" == open ]]
    [[ "$(select_restore_running_mode true true)" == wait ]]
    [[ "$(select_restore_running_mode true false)" == open ]]
    [[ "$(select_restore_running_mode false true)" == none ]]
    /bin/rm -rf "$root"
}

bootout_launch_agent() {
    local label="$1"
    local plist_path="$2"
    local user_domain="gui/$(id -u)"

    /bin/launchctl bootout "${user_domain}/${label}" 2>/dev/null || true
    if [[ -f "$plist_path" ]]; then
        /bin/launchctl bootout "$user_domain" "$plist_path" 2>/dev/null || true
    fi
}

is_launch_agent_loaded() {
    local label="$1"
    /bin/launchctl print "gui/$(id -u)/${label}" >/dev/null 2>&1
}

bootstrap_launch_agent_if_needed() {
    local should_be_loaded="$1"
    local label="$2"
    local plist_path="$3"
    [[ "$should_be_loaded" == true ]] || return 0
    if [[ ! -f "$plist_path" ]]; then
        echo "Cannot load LaunchAgent ${label}; plist is missing: ${plist_path}" >&2
        return 1
    fi
    if is_launch_agent_loaded "$label"; then
        return 0
    fi
    if ! /bin/launchctl bootstrap "gui/$(id -u)" "$plist_path" 2>/dev/null; then
        echo "Failed to load LaunchAgent ${label} from ${plist_path}." >&2
        return 1
    fi
    if ! is_launch_agent_loaded "$label"; then
        echo "LaunchAgent ${label} did not become loaded after bootstrap." >&2
        return 1
    fi
}

is_bundle_process_running() {
    local process_name="$1"
    local bundle_path="$2"
    local expected_executable="${bundle_path}/Contents/MacOS/${process_name}"
    local pid
    local executable

    while IFS= read -r pid; do
        [[ -n "$pid" ]] || continue
        executable="$(/bin/ps -p "$pid" -o comm= 2>/dev/null || true)"
        [[ "$executable" == "$expected_executable" ]] && return 0
    done < <(/usr/bin/pgrep -x "$process_name" 2>/dev/null || true)
    return 1
}

find_bundle_process_pid() {
    local process_name="$1"
    local bundle_path="$2"
    local expected_executable="${bundle_path}/Contents/MacOS/${process_name}"
    local pid
    local executable

    while IFS= read -r pid; do
        [[ -n "$pid" ]] || continue
        executable="$(/bin/ps -p "$pid" -o comm= 2>/dev/null || true)"
        if [[ "$executable" == "$expected_executable" ]]; then
            /usr/bin/printf '%s\n' "$pid"
            return 0
        fi
    done < <(/usr/bin/pgrep -x "$process_name" 2>/dev/null || true)
    return 1
}

wait_for_bundle_process() {
    local process_name="$1"
    local bundle_path="$2"
    local attempts="${3:-100}"
    local attempt

    for ((attempt = 0; attempt < attempts; attempt++)); do
        if is_bundle_process_running "$process_name" "$bundle_path"; then
            return 0
        fi
        /bin/sleep 0.1
    done
    return 1
}

verify_launched_bundle_readiness() {
    local process_name="$1"
    local bundle_path="$2"
    local expected_executable="${bundle_path}/Contents/MacOS/${process_name}"
    local pid=""
    local executable

    # `open` returning only proves that LaunchServices accepted the request.
    # Wait for the exact executable, then require the same process to survive a
    # short grace period so an immediate startup crash/exit rolls back.
    for _ in {1..100}; do
        pid="$(find_bundle_process_pid "$process_name" "$bundle_path" || true)"
        [[ -n "$pid" ]] && break
        /bin/sleep 0.1
    done
    if [[ -z "$pid" ]]; then
        echo "${expected_executable} did not start within 10 seconds." >&2
        return 1
    fi

    for _ in {1..20}; do
        /bin/sleep 0.1
        executable="$(/bin/ps -p "$pid" -o comm= 2>/dev/null || true)"
        if [[ "$executable" != "$expected_executable" ]]; then
            echo "${expected_executable} exited during the startup readiness check." >&2
            return 1
        fi
    done
    # A startup-error dialog also keeps the process alive. Only commit the
    # installation after the installed PID owns a working control plane.
    /usr/bin/python3 "${SCRIPT_DIR}/packaged-runtime-guard.py" ready \
        --cli "${bundle_path}/Contents/app/resources/bin/nemessixpaste-cli" \
        --data "$CURRENT_APP_SUPPORT" --pid "$pid" --timeout 60
}

restore_previous_runtime_state() {
    local restore_failed=false
    local current_agent_loaded=false
    local legacy_agent_loaded=false
    local restore_mode

    bootstrap_launch_agent_if_needed "$current_agent_was_loaded" "$BUNDLE_ID" "$CURRENT_LAUNCH_AGENT" || restore_failed=true
    bootstrap_launch_agent_if_needed "$legacy_agent_was_loaded" "$LEGACY_BUNDLE_ID" "$LEGACY_LAUNCH_AGENT" || restore_failed=true
    is_launch_agent_loaded "$BUNDLE_ID" && current_agent_loaded=true
    is_launch_agent_loaded "$LEGACY_BUNDLE_ID" && legacy_agent_loaded=true

    # A single user-data lock means these apps should not both have been live.
    # Prefer restoring the current branded app if an unusual state says both.
    if [[ "$current_was_running" == true && -d "$TARGET_APP" ]]; then
        restore_mode="$(select_restore_running_mode true "$current_agent_loaded")"
        if [[ "$restore_mode" == open ]] && ! /usr/bin/open "$TARGET_APP" 2>/dev/null; then
            echo "Failed to relaunch ${TARGET_APP} during rollback." >&2
            restore_failed=true
        elif ! wait_for_bundle_process "$APP_NAME" "$TARGET_APP"; then
            echo "${TARGET_APP} did not return to its previous running state during rollback." >&2
            restore_failed=true
        fi
    elif [[ "$legacy_was_running" == true && -d "$LEGACY_APP" ]]; then
        restore_mode="$(select_restore_running_mode true "$legacy_agent_loaded")"
        if [[ "$restore_mode" == open ]] && ! /usr/bin/open "$LEGACY_APP" 2>/dev/null; then
            echo "Failed to relaunch ${LEGACY_APP} during rollback." >&2
            restore_failed=true
        elif ! wait_for_bundle_process "$LEGACY_APP_NAME" "$LEGACY_APP"; then
            echo "${LEGACY_APP} did not return to its previous running state during rollback." >&2
            restore_failed=true
        fi
    fi

    [[ "$restore_failed" == false ]]
}

stop_bundle_process() {
    local process_name="$1"
    local bundle_path="$2"
    local expected_executable="${bundle_path}/Contents/MacOS/${process_name}"
    local matched_pids=""
    local pid
    local executable

    while IFS= read -r pid; do
        [[ -n "$pid" ]] || continue
        executable="$(/bin/ps -p "$pid" -o comm= 2>/dev/null || true)"
        if [[ "$executable" == "$expected_executable" ]]; then
            matched_pids="${matched_pids} ${pid}"
            /bin/kill -TERM "$pid" 2>/dev/null || true
        fi
    done < <(/usr/bin/pgrep -x "$process_name" 2>/dev/null || true)

    [[ -n "$matched_pids" ]] || return 0
    for _ in {1..50}; do
        local any_running=false
        for pid in $matched_pids; do
            if /bin/kill -0 "$pid" 2>/dev/null; then
                any_running=true
                break
            fi
        done
        [[ "$any_running" == false ]] && return 0
        /bin/sleep 0.1
    done

    # Escalate only the exact bundle executables matched above; never use a
    # name-only pkill that could terminate an unrelated process.
    for pid in $matched_pids; do
        executable="$(/bin/ps -p "$pid" -o comm= 2>/dev/null || true)"
        if [[ "$executable" == "$expected_executable" ]]; then
            /bin/kill -KILL "$pid" 2>/dev/null || true
        fi
    done
    /bin/sleep 0.2
    for pid in $matched_pids; do
        if /bin/kill -0 "$pid" 2>/dev/null; then
            echo "${expected_executable} did not exit; refusing to replace a running bundle." >&2
            return 1
        fi
    done
}

verify_data_lock_available() {
    local lock_path="$1"

    # Java FileChannel uses a POSIX record lock on macOS. Probe that same lock
    # without unlinking the persistent app.lock inode; deleting it would allow
    # two processes to hold locks on different inodes at the same pathname.
    if ! /usr/bin/python3 - "$lock_path" <<'PY'
import fcntl
import os
import sys

fd = os.open(sys.argv[1], os.O_RDWR)
try:
    fcntl.lockf(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
    fcntl.lockf(fd, fcntl.LOCK_UN)
except OSError as error:
    print(f"The clipboard database lock is still held: {error}", file=sys.stderr)
    raise SystemExit(1)
finally:
    os.close(fd)
PY
    then
        echo "Refusing to install while another process is using the clipboard data at ${lock_path}." >&2
        exit 1
    fi
}

prepare_running_state() {
    local app_support
    local app_lock

    # Snapshot both the launchd-visible legacy plist and any preexisting
    # disabled copy before changing launchd, a running process, or /Applications.
    preserve_legacy_launch_agent_files

    current_agent_was_loaded=false
    legacy_agent_was_loaded=false
    current_was_running=false
    legacy_was_running=false
    is_launch_agent_loaded "$BUNDLE_ID" && current_agent_was_loaded=true
    is_launch_agent_loaded "$LEGACY_BUNDLE_ID" && legacy_agent_was_loaded=true
    is_bundle_process_running "$APP_NAME" "$TARGET_APP" && current_was_running=true
    is_bundle_process_running "$LEGACY_APP_NAME" "$LEGACY_APP" && legacy_was_running=true
    runtime_prepared=true

    # Boot out both labels first so launchd cannot race the exact-process stop
    # and reacquire the data directory's shared lock during installation.
    bootout_launch_agent "$BUNDLE_ID" "$CURRENT_LAUNCH_AGENT"
    bootout_launch_agent "$LEGACY_BUNDLE_ID" "$LEGACY_LAUNCH_AGENT"
    if is_launch_agent_loaded "$BUNDLE_ID" || is_launch_agent_loaded "$LEGACY_BUNDLE_ID"; then
        echo "A clipboard LaunchAgent remained loaded; refusing a racy installation." >&2
        exit 1
    fi
    stop_bundle_process "$APP_NAME" "$TARGET_APP"
    stop_bundle_process "$LEGACY_APP_NAME" "$LEGACY_APP"

    # The first renamed launch migrates the complete legacy directory. Check
    # both sides of that migration without deleting either data directory.
    for app_support in "$LEGACY_APP_SUPPORT" "$CURRENT_APP_SUPPORT"; do
        app_lock="${app_support}/app.lock"
        if [[ -f "$app_lock" ]]; then
            verify_data_lock_available "$app_lock"
        fi
        /bin/rm -f "${app_support}/crosspaste.pid" "${app_support}/nemessixpaste.pid"
    done

    # Keep legacy launch files until the renamed app has actually launched,
    # unlocked the migrated Keychain identity, and passed data verification.
    # The explicit post-verification cleanup removes them; retaining them here
    # makes any install-time rollback complete.
}

if [[ "$build" == true ]]; then
    if [[ ! -x "${JBR_HOME}/bin/java" ]]; then
        echo "Bundled build JDK not found: ${JBR_HOME}" >&2
        exit 1
    fi
    (
        cd "$REPO_ROOT"
        JAVA_HOME="$JBR_HOME" JAVA_TOOL_OPTIONS="-Djava.io.tmpdir=/tmp" \
            ./gradlew --no-daemon :app:createDistributable -PappEnv=PRODUCTION
    )
fi

if [[ ! -d "$SOURCE_APP" ]]; then
    echo "Built app not found: ${SOURCE_APP}" >&2
    exit 1
fi

staging_dir="$(mktemp -d "${TMPDIR:-/tmp}/nemessixpaste-install.XXXXXX")"
readonly staged_app="${staging_dir}/${APP_NAME}.app"
readonly packaged_entitlements="${staging_dir}/packaged-entitlements.plist"

/usr/bin/ditto "$SOURCE_APP" "$staged_app"
verify_bundle_metadata "$staged_app"
# Reject a GUI-only build before stopping the installed application. Building
# the CLI separately is not enough: the executable must be inside this payload.
packaged_cli="${staged_app}/Contents/app/resources/bin/nemessixpaste-cli"
if [[ ! -f "$packaged_cli" || ! -x "$packaged_cli" ]]; then
    echo "Packaged command line executable missing or not executable: ${packaged_cli}" >&2
    exit 1
fi
"$packaged_cli" version
extract_entitlements "$staged_app" "$packaged_entitlements"

# Preserve verified nested components byte-for-byte, including pinned OpenSSL.
# Only refresh the outer signature without consulting a keychain. The default
# ad-hoc requirement stays bound to this build, never just the bundle id.
/usr/bin/codesign --verify --deep --strict "$staged_app"
/usr/bin/codesign \
    --force \
    --options runtime \
    --timestamp=none \
    --generate-entitlement-der \
    --preserve-metadata=entitlements,flags \
    --sign - \
    "$staged_app"
verify_signed_app "$staged_app" "$packaged_entitlements"

if [[ "$verify_only" == true ]]; then
    run_launch_agent_transaction_self_test
    run_launch_agent_lifecycle_self_test
    run_precommit_rollback_self_test
    run_launch_services_parser_self_test
    run_rollback_storage_self_test
    echo "Verified isolated ${APP_NAME} staging bundle (no installed app was changed)."
    echo "Verified isolated legacy LaunchAgent relocation and rollback."
    echo "Verified isolated LaunchAgent lifecycle decisions."
    echo "Verified isolated pre-commit application replacement rollback."
    echo "Verified isolated LaunchServices registration parser and target invariants."
    echo "Verified isolated rollback archive storage and legacy retirement."
    exit 0
fi

prepare_running_state

# Build and verify the replacement inside /Applications before touching the
# current bundle. The existing app is then moved aside atomically and restored
# automatically by the EXIT trap if any replacement verification fails.
install_transaction_dir="$(/usr/bin/mktemp -d "/Applications/.nemessixpaste-install.XXXXXX")"
readonly replacement_app="${install_transaction_dir}/${APP_NAME}.app"
backup_app="${install_transaction_dir}/${APP_NAME}.previous.app"
/usr/bin/ditto "$staged_app" "$replacement_app"
verify_bundle_metadata "$replacement_app"
verify_signed_app "$replacement_app" "$packaged_entitlements"

if [[ -e "$TARGET_APP" ]]; then
    had_existing_target=true
    install_in_progress=true
    /bin/mv "$TARGET_APP" "$backup_app"
else
    install_in_progress=true
fi
/bin/mv "$replacement_app" "$TARGET_APP"
verify_bundle_metadata "$TARGET_APP"
verify_signed_app "$TARGET_APP" "$packaged_entitlements"

# Only after the replacement bundle has passed metadata and signature
# verification, atomically retire every legacy LaunchAgent copy to a unique,
# non-launchd-scanned backup generation. The EXIT trap restores the exact
# original paths and loaded/running state if any later transaction step fails.
retire_legacy_launch_agent_files

if [[ -x "$LSREGISTER" ]]; then
    target_registration_attempted=true
    if ! "$LSREGISTER" -f "$TARGET_APP"; then
        echo "LaunchServices refused to register ${TARGET_APP}." >&2
        exit 1
    fi
    verify_target_launch_services_registration
else
    echo "LaunchServices registration tool is missing: ${LSREGISTER}" >&2
    exit 1
fi

current_plist_valid=false
current_launch_agent_matches_expected && current_plist_valid=true
launch_mode="$(
    select_install_launch_mode \
        "$launch" \
        "$current_agent_was_loaded" \
        "$(read_auto_start_preference)" \
        "$current_plist_valid"
)"
if [[ "$launch_mode" == bootstrap ]]; then
    if is_launch_agent_loaded "$BUNDLE_ID" ||
        is_bundle_process_running "$APP_NAME" "$TARGET_APP" ||
        is_bundle_process_running "$LEGACY_APP_NAME" "$LEGACY_APP"; then
        echo "NemessixPaste restarted concurrently; refusing to bootstrap a second instance." >&2
        exit 1
    fi
    for app_support in "$LEGACY_APP_SUPPORT" "$CURRENT_APP_SUPPORT"; do
        [[ ! -f "${app_support}/app.lock" ]] || verify_data_lock_available "${app_support}/app.lock"
    done
    bootstrap_launch_agent_if_needed true "$BUNDLE_ID" "$CURRENT_LAUNCH_AGENT"
    verify_launched_bundle_readiness "$APP_NAME" "$TARGET_APP"
elif [[ "$launch_mode" == open ]]; then
    if ! /usr/bin/open -n "$TARGET_APP"; then
        echo "LaunchServices refused to open ${TARGET_APP}." >&2
        exit 1
    fi
    verify_launched_bundle_readiness "$APP_NAME" "$TARGET_APP"
fi

/usr/bin/codesign -d --verbose=4 -r- "$TARGET_APP" 2>&1

# Prepare and fully verify the rollback zip before the application transaction
# commits, but do not replace the known-good prior archive yet. Any staging
# failure therefore restores the old application through the normal EXIT trap.
if [[ "$had_existing_target" == true ]]; then
    stage_previous_bundle_for_rollback "$backup_app"
fi

# This is the single transaction commit point. For --no-launch it is reached
# immediately after successful LaunchServices registration; for the default
# path it is reached only after the exact installed executable stayed alive
# through the startup readiness grace period.
install_verified=true
install_in_progress=false

# The app transaction is already committed and its staged rollback was verified
# above. Publish it with one same-directory rename; cleanup preserves both the
# staged archive and backup_app if this final metadata operation cannot finish.
if [[ "$had_existing_target" == true ]]; then
    publish_staged_rollback_archive
fi

# Older installers retained bundle-shaped directories that LaunchServices
# registered as additional installed copies. Only retire those paths after the
# new installation is committed and a signed, extraction-verified zip rollback
# exists. A failure here leaves the verified installation and legacy bundles
# intact rather than weakening the install transaction.
retire_legacy_rollback_bundles

# LaunchServices cleanup is deliberately post-commit. Removing registrations
# for build, transaction, and rollback copies is not part of the reversible app
# replacement transaction. If cleanup fails, the verified installation remains
# intact and this script reports failure without pretending those registrations
# were restored. The target registration itself was verified before commit.
unregister_duplicate_bundle_paths

if ! /bin/rm -rf "$backup_app"; then
    echo "Installed successfully, but could not remove the temporary previous-bundle copy at ${backup_app}." >&2
fi
backup_app=""

echo "Installed ${TARGET_APP}"
if [[ -f "$ROLLBACK_ARCHIVE" ]]; then
    echo "Retained one previous build for rollback at ${ROLLBACK_ARCHIVE}"
fi
if [[ -n "$legacy_launch_agent_backup_dir" && -d "$legacy_launch_agent_backup_dir" ]]; then
    echo "Retired legacy LaunchAgent files to ${legacy_launch_agent_backup_dir}"
fi

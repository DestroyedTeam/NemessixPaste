package com.destroyedteam.nemessixpaste.platform.macos

/**
 * macOS privacy & input-control guidance metadata, covering the macOS 27.3+ split where Apple
 * renamed `Privacy_Accessibility` to "System & App Protection Override" (leaving "Accessibility"
 * solely for assistive technologies such as screen readers) alongside "Input Monitoring".
 */
object MacosPermissionGuide {

    /**
     * Deep-link to System Settings -> Privacy & Security -> System & App Protection Override
     * (macOS 27.3+) or Accessibility (macOS < 27.3).
     *
     * Verified against macOS 27.3 `SecurityPrivacyExtension.appex`: `Privacy_Accessibility` opens
     * the System & App Protection Override pane (whereas `Privacy_AccessibilityApps` is the
     * screen-reader-only Accessibility pane).
     */
    const val PRIVACY_ACCESSIBILITY_URI: String =
        "x-apple.systempreferences:com.apple.settings.PrivacySecurity.extension?Privacy_Accessibility"

    /**
     * Deep-link to System Settings -> Privacy & Security -> Input Monitoring (`ListenEvent`).
     * Verified against macOS 27.3 `SecurityPrivacyExtension.appex` `PrivacySecurity.searchTerms`.
     */
    const val PRIVACY_INPUT_MONITORING_URI: String =
        "x-apple.systempreferences:com.apple.settings.PrivacySecurity.extension?Privacy_ListenEvent"

    /**
     * Returns true on macOS 27.3 and newer, where Apple moved non-assistive automation/control
     * permissions into "System & App Protection Override" with a dedicated review flow.
     */
    fun isSystemProtectionOverrideEra(osVersion: String = System.getProperty("os.version").orEmpty()): Boolean {
        val parts = osVersion.trim().split('.')
        val major = parts.getOrNull(0)?.toIntOrNull() ?: return false
        val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
        return major > 27 || (major == 27 && minor >= 3)
    }

    /**
     * Captures the live macOS permission truth for both System & App Protection Override
     * (Accessibility API) and Input Monitoring (`CGPreflightListenEventAccess`).
     */
    fun readLiveSnapshot(osVersion: String = System.getProperty("os.version").orEmpty()): MacosPermissionSnapshot =
        MacosPermissionSnapshot(
            appControlGranted = MacAppUtils.checkAccessibilityPermissions(),
            inputMonitoringGranted = MacAppUtils.checkInputMonitoringPermissions(),
            isSystemProtectionOverrideEra = isSystemProtectionOverrideEra(osVersion),
        )
}

data class MacosPermissionSnapshot(
    val appControlGranted: Boolean,
    val inputMonitoringGranted: Boolean,
    val isSystemProtectionOverrideEra: Boolean,
) {
    val allGranted: Boolean
        get() = appControlGranted && inputMonitoringGranted

    val anyMissing: Boolean
        get() = !allGranted
}

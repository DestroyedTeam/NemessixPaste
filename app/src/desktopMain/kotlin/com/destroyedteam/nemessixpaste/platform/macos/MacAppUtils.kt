package com.destroyedteam.nemessixpaste.platform.macos

import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi.Companion.INSTANCE
import com.sun.jna.Pointer
import com.sun.jna.ptr.LongByReference
import java.util.Base64
import java.util.concurrent.atomic.AtomicLong

object MacAppUtils {

    internal fun isAndroidEmulatorIdentifier(identifier: String): Boolean {
        val normalized = identifier.trim().lowercase()
        val executable = normalized.removePrefix("unbundled.")
        return executable.startsWith("qemu-system-") ||
            executable == "emulator" ||
            normalized.contains("com.android.emulator") ||
            normalized.contains("android emulator")
    }

    fun saveAppIcon(
        bundleIdentifier: String,
        path: String,
    ) {
        INSTANCE.saveAppIcon(bundleIdentifier, path)
    }

    fun mainToBack(appName: String) {
        INSTANCE.mainToBack(appName)
    }

    fun mainToBackAndPaste(
        appName: String,
        array: Pointer,
        count: Int,
    ) {
        INSTANCE.mainToBackAndPaste(appName, array, count)
    }

    fun mainToBackForProcess(processIdentifier: Long) {
        INSTANCE.mainToBackForProcess(processIdentifier)
    }

    fun mainToBackAndPasteForProcess(
        processIdentifier: Long,
        array: Pointer,
        count: Int,
    ) {
        INSTANCE.mainToBackAndPasteForProcess(processIdentifier, array, count)
    }

    fun searchToBackAndControlVPaste(
        targetToken: Long,
        generation: Long,
        request: Long,
        timeoutMillis: Int,
    ): Int = INSTANCE.searchToBackAndControlVPaste(targetToken, generation, request, timeoutMillis)

    fun startSearchFocusTargetMonitor() {
        INSTANCE.startSearchFocusTargetMonitor()
    }

    internal fun captureSearchFocusTarget(
        excludedBundleIdentifier: String,
        requestedAtEpochMillis: Long,
    ): MacCapturedFocusTarget? {
        val leasedTargetToken = LongByReference(0L)
        val raw =
            try {
                MacosApi.getString(
                    INSTANCE.captureSearchFocusTarget(
                        excludedBundleIdentifier,
                        requestedAtEpochMillis,
                        leasedTargetToken,
                    ),
                )
            } catch (error: Throwable) {
                leasedTargetToken.value.takeIf { it > 0L }?.let(::releaseSearchFocusTarget)
                throw error
            }
        return consumeCapturedFocusEnvelope(
            raw = raw,
            leasedTargetToken = leasedTargetToken.value,
            releaseNative = ::releaseSearchFocusTarget,
        )
    }

    fun bindSearchFocusTarget(
        targetToken: Long,
        generation: Long,
    ): Boolean = INSTANCE.bindSearchFocusTarget(targetToken, generation) != 0

    fun releaseSearchFocusTarget(targetToken: Long): Boolean = INSTANCE.releaseSearchFocusTarget(targetToken) != 0

    fun restoreSearchFocusTarget(
        targetToken: Long,
        generation: Long,
        timeoutMillis: Int,
    ): Int = INSTANCE.restoreSearchFocusTarget(targetToken, generation, timeoutMillis)

    fun searchToBackAndPaste(
        targetToken: Long,
        array: Pointer,
        count: Int,
        generation: Long,
        request: Long,
        timeoutMillis: Int,
    ): Int = INSTANCE.searchToBackAndPaste(targetToken, array, count, generation, request, timeoutMillis)

    fun simulateControlVPasteForGeneration(
        targetToken: Long,
        generation: Long,
        request: Long,
        timeoutMillis: Int,
    ): Int = INSTANCE.simulateControlVPasteForGeneration(targetToken, generation, request, timeoutMillis)

    fun cancelSearchPasteRequest(request: Long): Boolean = INSTANCE.cancelSearchPasteRequest(request) != 0

    fun isSearchPasteTargetCurrent(
        targetToken: Long,
        generation: Long,
        timeoutMillis: Int,
    ): Boolean = INSTANCE.isSearchPasteTargetCurrent(targetToken, generation, timeoutMillis) != 0

    fun setWindowLevelPopUpMenu(windowPtr: Pointer?) {
        INSTANCE.setWindowLevelPopUpMenu(windowPtr)
    }

    fun configureFloatingGuideWindow(windowPtr: Pointer?) {
        runCatching { INSTANCE.configureFloatingGuideWindow(windowPtr) }
    }

    fun applyNativeShelfMaterial(
        windowPtr: Pointer?,
        isDark: Boolean,
    ) {
        INSTANCE.applyNativeShelfMaterial(windowPtr, if (isDark) 1 else 0)
    }

    fun bringWindowToFront(
        windowPtr: Pointer?,
        showDockIcon: Boolean,
        generation: Long,
        timeoutMillis: Int,
    ): Int =
        INSTANCE.bringWindowToFront(
            windowPtr,
            if (showDockIcon) 1 else 0,
            generation,
            timeoutMillis,
        )

    fun activateWindowFocusGeneration(generation: Long): Boolean =
        INSTANCE.activateWindowFocusGeneration(generation) != 0

    fun retireWindowFocusGeneration(generation: Long): Boolean = INSTANCE.retireWindowFocusGeneration(generation) != 0

    fun completeWindowFocusGeneration(generation: Long): Boolean =
        INSTANCE.completeWindowFocusGeneration(generation) != 0

    fun orderOutSearchWindows(
        generation: Long,
        bubbleWindowTitle: String,
        searchWindowTitle: String,
        timeoutMillis: Int,
    ): Boolean = INSTANCE.orderOutSearchWindows(generation, bubbleWindowTitle, searchWindowTitle, timeoutMillis) != 0

    fun enqueueSearchWindowFocusOrdering(
        generation: Long,
        windowTitle: String,
        showDockIcon: Boolean,
    ): Boolean =
        INSTANCE.enqueueSearchWindowFocusOrdering(
            generation,
            windowTitle,
            if (showDockIcon) 1 else 0,
        ) != 0

    fun drainWindowFocusMainQueue(timeoutMillis: Int): Boolean = INSTANCE.drainWindowFocusMainQueue(timeoutMillis) != 0

    fun bringToFront(
        appName: String,
        showDockIcon: Boolean,
    ) {
        INSTANCE.bringToFront(appName, if (showDockIcon) 1 else 0)
    }

    fun setDockIconVisibility(
        showDockIcon: Boolean,
        preserveActivation: Boolean,
        mainWindowTitle: String,
    ) {
        INSTANCE.setDockIconVisibility(
            if (showDockIcon) 1 else 0,
            if (preserveActivation) 1 else 0,
            mainWindowTitle,
        )
    }

    fun getCurrentActiveAppInfo(): String? = MacosApi.getString(INSTANCE.getCurrentActiveAppInfo())

    fun getRunningApplications(): List<Pair<String, String>> {
        val raw = MacosApi.getString(INSTANCE.getRunningApplications()) ?: return emptyList()
        return raw.split("\n\n").mapNotNull { entry ->
            val parts = entry.split("\n", limit = 2)
            if (parts.size == 2) Pair(parts[0], parts[1]) else null
        }
    }

    fun checkAccessibilityPermissions(): Boolean = INSTANCE.checkAccessibilityPermissions()

    /**
     * Live hardware modifier families from `CGEventSource.flagsState(.combinedSessionState)`,
     * or `null` when the native library is unavailable.
     *
     * `libuiohook` caches a global modifier mask that can latch on macOS (for example a stale
     * `SHIFT` bit after a Secure Input or Keychain prompt). The shortcut listener compares every
     * candidate paste/show-search shortcut against this authoritative mask so a phantom modifier
     * can never hijack a physical `Cmd+V` or defeat synthetic paste suppression.
     */
    fun getCurrentModifierFamilyMask(): Int? =
        runCatching { decodeLiveModifierFamilyMask(INSTANCE.getCurrentModifierFlags()) }.getOrNull()

    fun requestAccessibilityPermissions(): Boolean =
        runCatching { INSTANCE.requestAccessibilityPermissions() }.getOrDefault(false)

    fun checkInputMonitoringPermissions(): Boolean =
        runCatching { INSTANCE.checkInputMonitoringPermissions() }.getOrDefault(true)

    fun requestInputMonitoringPermissions(): Boolean =
        runCatching { INSTANCE.requestInputMonitoringPermissions() }.getOrDefault(false)

    fun revealAppBundleInFinder(): Boolean = runCatching { INSTANCE.revealAppBundleInFinder() }.getOrDefault(false)

    fun getSystemSettingsWindowBounds(): MacScreenRect? =
        runCatching {
            parseMacScreenRect(MacosApi.getString(INSTANCE.getSystemSettingsWindowBounds()))
        }.getOrNull()

    fun isReduceMotionEnabled(): Boolean = INSTANCE.isReduceMotionEnabled()

    fun saveIconByExt(
        ext: String,
        path: String,
    ) {
        INSTANCE.saveIconByExt(ext, path)
    }

    fun createThumbnail(
        originalImagePath: String,
        thumbnailImagePath: String,
        metadataPath: String,
    ): Boolean = INSTANCE.createThumbnail(originalImagePath, thumbnailImagePath, metadataPath)

    fun createVideoThumbnail(
        videoPath: String,
        thumbnailPath: String,
    ): Boolean = INSTANCE.createVideoThumbnail(videoPath, thumbnailPath)
}

/**
 * Consumes the native capture envelope while retaining an independent out-of-band lease token.
 * A malformed or newer metadata version therefore cannot orphan a native registry entry.
 */
internal fun consumeCapturedFocusEnvelope(
    raw: String?,
    leasedTargetToken: Long,
    releaseNative: (Long) -> Boolean,
): MacCapturedFocusTarget? {
    val parsed = raw?.let(MacCapturedFocusTarget::parse)
    if (leasedTargetToken <= 0L || parsed?.token != leasedTargetToken) {
        if (leasedTargetToken > 0L) releaseNative(leasedTargetToken)
        return null
    }
    return parsed
}

/**
 * Versioned JVM-side identity for a native retained focus target. [windowIdentifier] identifies
 * the exact retained AX window lease, not a title that could collide across application windows.
 */
internal data class MacCapturedFocusTarget(
    val version: Int,
    val token: Long,
    val processIdentifier: Long,
    val bundleIdentifier: String,
    val localizedName: String,
    val windowIdentifier: String,
) {
    init {
        require(version == CURRENT_VERSION)
        require(token > 0L)
        require(processIdentifier > 0L)
        require(bundleIdentifier.isNotBlank())
        require(windowIdentifier.isNotBlank())
    }

    companion object {
        const val CURRENT_VERSION: Int = 1
        private const val FIELD_COUNT: Int = 6

        fun parse(raw: String): MacCapturedFocusTarget? =
            runCatching {
                val fields = raw.split('|', limit = FIELD_COUNT)
                if (fields.size != FIELD_COUNT) return null
                MacCapturedFocusTarget(
                    version = fields[0].toInt(),
                    token = fields[1].toLong(),
                    processIdentifier = fields[2].toLong(),
                    bundleIdentifier = decode(fields[3]),
                    localizedName = decode(fields[4]),
                    windowIdentifier = decode(fields[5]),
                )
            }.getOrNull()

        private fun decode(value: String): String {
            val decoded = Base64.getDecoder().decode(value)
            return String(decoded, Charsets.UTF_8)
        }
    }
}

internal object MacSearchPasteStatus {
    const val FAILED: Int = 0
    const val SUCCEEDED: Int = 1
    const val CANCELLED: Int = 2
    const val TIMED_OUT: Int = 3

    fun succeeded(status: Int): Boolean = status == SUCCEEDED

    fun label(status: Int): String =
        when (status) {
            SUCCEEDED -> "events_posted"
            CANCELLED -> "cancelled_before_delivery"
            TIMED_OUT -> "timed_out"
            else -> "failed"
        }
}

internal object MacFocusRestoreStatus {
    const val FAILED: Int = 0
    const val EXACT: Int = 1
    const val APPLICATION_ONLY: Int = 2
    const val CANCELLED: Int = 3
    const val TIMED_OUT: Int = 4

    fun restored(status: Int): Boolean = status == EXACT || status == APPLICATION_ONLY
}

internal object MacSearchPasteRequestSource {
    private val allocatedRequest = AtomicLong(0L)

    fun next(): Long = allocatedRequest.incrementAndGet().also { check(it > 0L) }
}

data class MacScreenRect(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)

internal fun parseMacScreenRect(raw: String?): MacScreenRect? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    val parts = text.split(',')
    if (parts.size != 4) return null
    val x = parts[0].toIntOrNull() ?: return null
    val y = parts[1].toIntOrNull() ?: return null
    val width = parts[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
    val height = parts[3].toIntOrNull()?.takeIf { it > 0 } ?: return null
    return MacScreenRect(x = x, y = y, width = width, height = height)
}

/**
 * Independently testable half of `MacosApi.getCurrentModifierFlags()`.
 *
 * Native layout (must stay in sync with `getCurrentModifierFlags` in MacosApi.swift and
 * `DesktopShortcutKeysListener.MODIFIER_FAMILY_*`):
 * bit 0 = Shift, bit 1 = Control, bit 2 = Option, bit 3 = Command, bit 4 = Caps Lock,
 * bit 5 = Function, bit 6 = Numeric Pad. Only the four logical modifier families survive
 * decoding; Caps Lock / Fn / NumPad are deliberately dropped because they never form a
 * shortcut chord and Caps Lock is a lock state that can stay set indefinitely.
 */
internal fun decodeLiveModifierFamilyMask(nativeFlags: Int): Int =
    nativeFlags and (
        LIVE_MODIFIER_SHIFT_FLAG or
            LIVE_MODIFIER_CONTROL_FLAG or
            LIVE_MODIFIER_OPTION_FLAG or
            LIVE_MODIFIER_COMMAND_FLAG
    )

private const val LIVE_MODIFIER_SHIFT_FLAG: Int = 1 shl 0
private const val LIVE_MODIFIER_CONTROL_FLAG: Int = 1 shl 1
private const val LIVE_MODIFIER_OPTION_FLAG: Int = 1 shl 2
private const val LIVE_MODIFIER_COMMAND_FLAG: Int = 1 shl 3

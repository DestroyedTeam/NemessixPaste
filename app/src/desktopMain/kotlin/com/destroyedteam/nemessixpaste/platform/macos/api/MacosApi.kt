package com.destroyedteam.nemessixpaste.platform.macos.api

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.LongByReference

interface MacosApi : Library {

    /** Caller owns the returned strdup allocation. Null means no matching URL snapshot. */
    fun copyPasteboardUrl(expectedChangeCount: Int): Pointer?

    /** malloc-owned raw bytes; size < 0 means changed/ambiguous/oversized, not an absent format. */
    fun copyPasteboardBinary(
        expectedChangeCount: Int,
        nativeType: String,
        size: IntByReference,
    ): Pointer?

    fun getPasteboardChangeCount(
        currentChangeCount: Int,
        remote: IntByReference,
        isNemessixPaste: IntByReference,
        isNexusDroidOrigin: IntByReference = IntByReference(),
        isConcealed: IntByReference = IntByReference(),
    ): Int

    fun markPasteboardOriginMarkers(expectedChangeCount: Int = -1): Int

    fun writePasteboardTestData(
        nativeType: String,
        data: String,
        itemCount: Int,
    ): Int

    fun deliverNexusDroidInteropV1(
        socketPath: String,
        requestJson: String,
        statusOut: IntByReference,
    ): Pointer?

    fun writeFilesToPasteboard(
        count: Int,
        resolver: FileResolverCallback,
    ): Int

    fun getProvideDataCallCount(): Int

    fun resetProvideDataCallCount()

    fun getPassword(
        service: String,
        account: String,
    ): Pointer?

    fun setPassword(
        service: String,
        account: String,
        password: String,
    ): Boolean

    fun updatePassword(
        service: String,
        account: String,
        password: String,
    ): Boolean

    fun deletePassword(
        service: String,
        account: String,
    ): Boolean

    fun getComputerName(): Pointer?

    fun getHardwareUUID(): Pointer?

    fun getCurrentActiveAppInfo(): Pointer?

    fun getRunningApplications(): Pointer?

    fun saveAppIcon(
        bundleIdentifier: String,
        path: String,
    )

    fun mainToBack(appName: String)

    fun mainToBackAndPaste(
        appName: String,
        array: Pointer,
        count: Int,
    )

    fun mainToBackForProcess(processIdentifier: Long)

    fun mainToBackAndPasteForProcess(
        processIdentifier: Long,
        array: Pointer,
        count: Int,
    )

    /**
     * Captures the exact frontmost process plus its focused AX window/control in the native
     * registry. The returned string is versioned metadata; AX IPC itself is queued separately on
     * the native serial transition queue so this call is safe on the shortcut callback thread.
     */
    fun startSearchFocusTargetMonitor()

    fun captureSearchFocusTarget(
        excludedBundleIdentifier: String,
        requestedAtEpochMillis: Long,
        leasedTargetToken: LongByReference,
    ): Pointer?

    /** Short registry-only bind. No AppKit or AX call is made synchronously. */
    fun bindSearchFocusTarget(
        targetToken: Long,
        generation: Long,
    ): Int

    /** Removes one native strong-reference lease. Returns 1 only for the first release. */
    fun releaseSearchFocusTarget(targetToken: Long): Int

    fun getSearchFocusTargetCount(): Int

    fun restoreSearchFocusTarget(
        targetToken: Long,
        generation: Long,
        timeoutMillis: Int,
    ): Int

    fun searchToBackAndPaste(
        targetToken: Long,
        array: Pointer,
        count: Int,
        generation: Long,
        request: Long,
        timeoutMillis: Int,
    ): Int

    fun searchToBackAndControlVPaste(
        targetToken: Long,
        generation: Long,
        request: Long,
        timeoutMillis: Int,
    ): Int

    /** Short-lock tombstone; safe from AWT/coroutine cancellation callbacks. */
    fun cancelSearchPasteRequest(request: Long): Int

    fun getSearchPasteRequestPhase(request: Long): Int

    fun isSearchPasteTargetCurrent(
        targetToken: Long,
        generation: Long,
        timeoutMillis: Int,
    ): Int

    fun setWindowLevelPopUpMenu(windowPtr: Pointer?)

    fun configureFloatingGuideWindow(windowPtr: Pointer?)

    fun applyNativeShelfMaterial(
        windowPtr: Pointer?,
        isDark: Int,
    )

    /**
     * Orders and focuses a specific NSWindow, returning the observed AppKit
     * visibility/key/application-active bit mask after the operation.
     */
    fun activateWindowFocusGeneration(generation: Long): Int

    fun retireWindowFocusGeneration(generation: Long): Int

    /** Completes regular focus work without cancelling the queued AppKit ordering turn. */
    fun completeWindowFocusGeneration(generation: Long): Int

    fun orderOutSearchWindows(
        generation: Long,
        bubbleWindowTitle: String,
        searchWindowTitle: String,
        timeoutMillis: Int,
    ): Int

    fun enqueueSearchWindowFocusOrdering(
        generation: Long,
        windowTitle: String,
        showDockIcon: Int,
    ): Int

    fun isWindowFocusOrderingGenerationActive(generation: Long): Int

    fun getLastCompletedWindowFocusOrderingGeneration(): Long

    fun drainWindowFocusMainQueue(timeoutMillis: Int): Int

    fun isWindowFocusGenerationLatest(generation: Long): Int

    fun bringWindowToFront(
        windowPtr: Pointer?,
        showDockIcon: Int,
        generation: Long,
        timeoutMillis: Int,
    ): Int

    // showDockIcon is an Int (0/1) rather than Boolean: JNA marshals Java boolean
    // as a 32-bit -1 for true, which does not match Swift's zero-extended i1 Bool ABI
    fun bringToFront(
        windowTitle: String,
        showDockIcon: Int,
    )

    /**
     * Updates NSApplication.activationPolicy. Both flags are Int (0/1) to keep the JNA ABI
     * aligned with Swift Int32. When preserveActivation is 0, native code must not activate the
     * app after demoting it; this is used when the main window is being hidden or pasted away.
     */
    fun setDockIconVisibility(
        showDockIcon: Int,
        preserveActivation: Int,
        mainWindowTitle: String,
    )

    fun simulatePasteCommand(
        array: Pointer,
        count: Int,
    )

    fun simulatePasteCommandForGeneration(
        targetToken: Long,
        array: Pointer,
        count: Int,
        generation: Long,
        request: Long,
        timeoutMillis: Int,
    ): Int

    fun simulateControlVPasteForGeneration(
        targetToken: Long,
        generation: Long,
        request: Long,
        timeoutMillis: Int,
    ): Int

    fun checkAccessibilityPermissions(): Boolean

    fun requestAccessibilityPermissions(): Boolean

    /**
     * Live hardware modifier bitmask from `CGEventSource.flagsState(.combinedSessionState)`.
     * `libuiohook` keeps its own static modifier mask that can stay stuck on macOS; this is the
     * authoritative WindowServer view used to sanitize phantom modifiers.
     */
    fun getCurrentModifierFlags(): Int

    fun checkInputMonitoringPermissions(): Boolean

    fun requestInputMonitoringPermissions(): Boolean

    fun revealAppBundleInFinder(): Boolean

    /** Caller owns returned strdup allocation via [getString]; format "x,y,width,height" or null. */
    fun getSystemSettingsWindowBounds(): Pointer?

    fun isReduceMotionEnabled(): Boolean

    fun saveIconByExt(
        ext: String,
        path: String,
    )

    fun createThumbnail(
        originalImagePath: String,
        thumbnailImagePath: String,
        metadataPath: String,
    ): Boolean

    fun createVideoThumbnail(
        videoPath: String,
        thumbnailPath: String,
    ): Boolean

    fun trayInit(
        iconData: ByteArray,
        iconDataLength: Int,
        tooltip: String,
        statusItemIdentifier: String,
        leftClickCallback: LeftClickCallback,
    ): Int

    fun trayAddMenuItem(
        itemId: Int,
        title: String,
        enabled: Int,
    )

    fun trayAddSeparator()

    fun traySetCallback(callback: MenuCallback)

    fun trayUpdateMenuItem(
        itemId: Int,
        title: String,
        enabled: Int,
    )

    fun trayCleanup()

    fun startNetworkStateMonitor(callback: NetworkChangeCallback)

    fun stopNetworkStateMonitor()

    /** Native Apple Vision OCR (caller owns returned strdup allocation via [getString]). */
    fun recognizeTextInImage(imagePath: String): Pointer?

    companion object {
        val INSTANCE: MacosApi = Native.load("MacosApi", MacosApi::class.java)

        fun getString(ptr: Pointer?): String? {
            val pointer = ptr ?: return null
            return try {
                pointer.getString(0)
            } finally {
                Native.free(Pointer.nativeValue(pointer))
            }
        }
    }
}

fun interface MenuCallback : Callback {
    fun invoke(itemId: Int)
}

fun interface LeftClickCallback : Callback {
    fun invoke()
}

fun interface FileResolverCallback : Callback {
    fun invoke(
        index: Int,
        buffer: Pointer,
        bufferSize: Int,
    ): Int
}

fun interface NetworkChangeCallback : Callback {
    fun invoke()
}

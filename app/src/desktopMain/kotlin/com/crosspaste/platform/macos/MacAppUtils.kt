package com.crosspaste.platform.macos

import com.crosspaste.platform.macos.api.MacosApi
import com.crosspaste.platform.macos.api.MacosApi.Companion.INSTANCE
import com.sun.jna.Pointer
import java.util.concurrent.atomic.AtomicLong

object MacAppUtils {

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

    fun searchToBack(
        appName: String,
        generation: Long,
    ) {
        INSTANCE.searchToBack(appName, generation)
    }

    fun searchToBackAndPaste(
        appName: String,
        array: Pointer,
        count: Int,
        generation: Long,
        request: Long,
        timeoutMillis: Int,
    ): Int = INSTANCE.searchToBackAndPaste(appName, array, count, generation, request, timeoutMillis)

    fun cancelSearchPasteRequest(request: Long): Boolean = INSTANCE.cancelSearchPasteRequest(request) != 0

    fun isSearchPasteTargetCurrent(generation: Long): Boolean = INSTANCE.isSearchPasteTargetCurrent(generation) != 0

    fun setWindowLevelPopUpMenu(windowPtr: Pointer?) {
        INSTANCE.setWindowLevelPopUpMenu(windowPtr)
    }

    fun applyAcrylicBackground(
        windowPtr: Pointer?,
        isDark: Boolean,
    ) {
        INSTANCE.applyAcrylicBackground(windowPtr, isDark)
    }

    fun bringWindowToFront(
        windowPtr: Pointer?,
        showDockIcon: Boolean,
        generation: Long,
    ): Int = INSTANCE.bringWindowToFront(windowPtr, if (showDockIcon) 1 else 0, generation)

    fun activateWindowFocusGeneration(generation: Long): Boolean =
        INSTANCE.activateWindowFocusGeneration(generation) != 0

    fun retireWindowFocusGeneration(generation: Long): Boolean = INSTANCE.retireWindowFocusGeneration(generation) != 0

    fun completeWindowFocusGeneration(generation: Long): Boolean =
        INSTANCE.completeWindowFocusGeneration(generation) != 0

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

    fun drainWindowFocusMainQueue() {
        INSTANCE.drainWindowFocusMainQueue()
    }

    fun bringToFront(
        appName: String,
        showDockIcon: Boolean,
    ) {
        INSTANCE.bringToFront(appName, if (showDockIcon) 1 else 0)
    }

    fun setDockIconVisibility(showDockIcon: Boolean) {
        INSTANCE.setDockIconVisibility(if (showDockIcon) 1 else 0)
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

internal object MacSearchPasteStatus {
    const val FAILED: Int = 0
    const val SUCCEEDED: Int = 1
    const val CANCELLED: Int = 2
    const val TIMED_OUT: Int = 3

    fun succeeded(status: Int): Boolean = status == SUCCEEDED
}

internal object MacSearchPasteRequestSource {
    private val allocatedRequest = AtomicLong(0L)

    fun next(): Long = allocatedRequest.incrementAndGet().also { check(it > 0L) }
}

package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.awt.ComposeWindow
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.PASTE
import com.destroyedteam.nemessixpaste.listener.ShortcutKeys
import com.destroyedteam.nemessixpaste.listener.ShortcutKeysListener
import com.destroyedteam.nemessixpaste.paste.PasteboardCommit
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.windows.WinAppInfo
import com.destroyedteam.nemessixpaste.platform.windows.WinAppInfoCaches
import com.destroyedteam.nemessixpaste.platform.windows.WindowFocusRecorder
import com.destroyedteam.nemessixpaste.platform.windows.WindowsFocusUtils
import com.destroyedteam.nemessixpaste.platform.windows.api.User32.Companion.INSTANCE
import com.destroyedteam.nemessixpaste.platform.windows.api.WndEnumProc
import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinDef.HWND
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.time.Duration.Companion.milliseconds

class WinAppWindowManager(
    appInfo: AppInfo,
    appSize: DesktopAppSize,
    private val lazyShortcutKeys: Lazy<ShortcutKeys>,
    private val lazyShortcutKeysListener: Lazy<ShortcutKeysListener>,
    userDataPathProvider: UserDataPathProvider,
) : DesktopAppWindowManager(appSize) {

    private var _cachedMainHWND: HWND? = null
    private var _cachedSearchHWND: HWND? = null
    private var _cachedBubbleHWND: HWND? = null

    val mainHWND: HWND?
        get() {
            if (_cachedMainHWND == null) {
                _cachedMainHWND = WindowsFocusUtils.findPasteWindow(mainWindowTitle)
            }
            return _cachedMainHWND
        }

    val searchHWND: HWND?
        get() {
            if (_cachedSearchHWND == null) {
                _cachedSearchHWND = WindowsFocusUtils.findPasteWindow(searchWindowTitle)
            }
            return _cachedSearchHWND
        }

    val bubbleHWND: HWND?
        get() {
            if (_cachedBubbleHWND == null) {
                _cachedBubbleHWND = WindowsFocusUtils.findPasteWindow(bubbleWindowTitle)
            }
            return _cachedBubbleHWND
        }

    private val winAppInfoCaches = WinAppInfoCaches(appInfo, userDataPathProvider, ioScope)

    private val windowFocusRecorder = WindowFocusRecorder(this)

    override fun getPrevAppName(): Flow<String?> =
        windowFocusRecorder.lastWinAppInfo.map { appInfo ->
            appInfo?.getAppName(winAppInfoCaches)
        }

    /**
     * Resolves the app behind the current clipboard change.
     *
     * Prefers User32 GetClipboardOwner — the window that actually wrote the clipboard — so
     * that background tools writing the clipboard without taking focus (e.g. dictation tools
     * injecting text into another app) are attributed correctly instead of being mistaken for
     * the foreground app. Falls back to the foreground window when the clipboard owner is null
     * (owner already exited or a delayed-rendering clipboard) or its app name cannot be
     * resolved.
     */
    override fun getCurrentActiveAppName(): String? =
        INSTANCE.GetClipboardOwner()?.let { ownerHwnd ->
            WinAppInfo(ownerHwnd).getAppName(winAppInfoCaches)
        } ?: getForegroundAppName()

    private fun getForegroundAppName(): String? =
        WinAppInfo(INSTANCE.GetForegroundWindow()).getAppName(winAppInfoCaches)

    override fun getRunningAppNames(): List<String> {
        val appNames = mutableSetOf<String>()
        val ignoredClasses = setOf("Shell_TrayWnd", "Shell_SecondaryTrayWnd")
        val enumProc =
            object : WndEnumProc {
                override fun callback(
                    hWnd: WinDef.HWND,
                    lParam: com.sun.jna.Pointer?,
                ): Boolean {
                    if (INSTANCE.IsWindowVisible(hWnd)) {
                        val titleLength = INSTANCE.GetWindowTextLengthW(hWnd)
                        if (titleLength > 0) {
                            val buffer = CharArray(512)
                            INSTANCE.GetClassNameW(hWnd, buffer, 512)
                            val className = Native.toString(buffer).trim()
                            if (className !in ignoredClasses) {
                                WinAppInfo(hWnd).getAppName(winAppInfoCaches)?.let { appNames.add(it) }
                            }
                        }
                    }
                    return true
                }
            }
        INSTANCE.EnumWindows(enumProc, null)
        return appNames.sorted()
    }

    override fun startWindowService() {
        windowFocusRecorder.start()
    }

    override fun stopWindowService() {
        windowFocusRecorder.stop()
    }

    override fun saveCurrentActiveAppInfo() {
        // do nothing, the WindowFocusRecorder will update the lastWinAppInfo automatically
    }

    override suspend fun focusMainWindow(windowTrigger: WindowTrigger) {
        // Wait for the window to be ready, otherwise bringToFront may cause the window to fail to get focus
        delay(500.milliseconds)
        WindowsFocusUtils.bringToFront(
            windowFocusRecorder.lastWinAppInfo.value?.getThreadId(winAppInfoCaches),
            mainHWND,
        )
    }

    override suspend fun hideMainWindowAndPaste(preparePaste: suspend () -> Boolean) {
        logger.info { "unActive main window" }
        bringToBack(preparePaste(), mainHWND)
        hideMainWindow()
    }

    override suspend fun focusSearchWindow(windowTrigger: WindowTrigger): Boolean {
        // Wait for the window to be ready, otherwise bringToFront may cause the window to fail to get focus
        delay(500.milliseconds)
        WindowsFocusUtils.bringToFront(
            windowFocusRecorder.lastWinAppInfo.value?.getThreadId(winAppInfoCaches),
            searchHWND,
        )
        return true
    }

    override suspend fun focusBubbleWindow() {
        delay(500.milliseconds)
        WindowsFocusUtils.bringToFront(
            windowFocusRecorder.lastWinAppInfo.value?.getThreadId(winAppInfoCaches),
            bubbleHWND,
        )
    }

    override suspend fun hideSearchWindowAndRestoreFocus() {
        bringToBack(toPaste = false, backHWND = searchHWND)
        hideSearchWindow()
    }

    override suspend fun hideSearchWindowAndPaste(
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    ) {
        logger.info { "unActive search window" }
        bringToBack(preparePaste(0, PasteboardCommit.IMMEDIATE), searchHWND)
        for (i in 1 until size) {
            delay(1000.milliseconds)
            if (preparePaste(i, PasteboardCommit.IMMEDIATE)) {
                toPaste()
            }
        }
        hideSearchWindow()
    }

    private fun bringToBack(
        toPaste: Boolean,
        backHWND: HWND?,
    ) {
        if (toPaste) {
            lazyShortcutKeysListener.value.beginPasteSuppression(
                ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
            )
            val keyCodes =
                lazyShortcutKeys.value.shortcutKeysCore.value.keys[PASTE]?.let {
                    it.map { key -> key.rawCode }
                } ?: listOf()
            WindowsFocusUtils.bringToBackAndPaste(
                backHWND,
                windowFocusRecorder.lastWinAppInfo.value?.hwnd,
                keyCodes,
            )
        } else {
            WindowsFocusUtils.backToBack(backHWND, windowFocusRecorder.lastWinAppInfo.value?.hwnd)
        }
    }

    override suspend fun toPaste() {
        val keyCodes =
            lazyShortcutKeys.value.shortcutKeysCore.value.keys[PASTE]?.let {
                it.map { key -> key.rawCode }
            } ?: listOf()

        lazyShortcutKeysListener.value.beginPasteSuppression(
            ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
        )
        WindowsFocusUtils.paste(keyCodes)
    }

    override fun onMainComposeWindowChanged(window: ComposeWindow?) {
        logger.debug { "Main ComposeWindow changed, invalidating HWND cache" }
        _cachedMainHWND = null
    }

    override fun onSearchComposeWindowChanged(window: ComposeWindow?) {
        logger.debug { "Search ComposeWindow changed, invalidating HWND cache" }
        _cachedSearchHWND = null
    }

    override fun onBubbleComposeWindowChanged(window: ComposeWindow?) {
        logger.debug { "Bubble ComposeWindow changed, invalidating HWND cache" }
        _cachedBubbleHWND = null
    }
}

package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.awt.ComposeWindow
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.PASTE
import com.destroyedteam.nemessixpaste.listener.ShortcutKeys
import com.destroyedteam.nemessixpaste.listener.ShortcutKeysAction
import com.destroyedteam.nemessixpaste.listener.ShortcutKeysListener
import com.destroyedteam.nemessixpaste.paste.PasteboardCommit
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.linux.LinuxActiveAppResolver
import com.destroyedteam.nemessixpaste.platform.linux.LinuxDesktopAppIcon
import com.destroyedteam.nemessixpaste.platform.linux.api.X11Api
import com.destroyedteam.nemessixpaste.platform.linux.api.X11Api.Companion.bringToBack
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandSession
import com.sun.jna.NativeLong
import com.sun.jna.platform.unix.X11.Window
import io.ktor.util.collections.ConcurrentSet
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

class LinuxAppWindowManager(
    private val appInfo: AppInfo,
    appSize: DesktopAppSize,
    private val lazyShortcutKeys: Lazy<ShortcutKeys>,
    private val lazyShortcutKeysAction: Lazy<ShortcutKeysAction>,
    private val lazyShortcutKeysListener: Lazy<ShortcutKeysListener>,
    private val userDataPathProvider: UserDataPathProvider,
) : DesktopAppWindowManager(appSize) {

    private val prevLinuxAppInfo: MutableStateFlow<LinuxAppInfo?> = MutableStateFlow(null)

    // Wayland sessions resolve the focused app through compositor IPC where
    // available; X11 sessions (and the paste-back focus logic below, which is
    // X11-only either way) keep the _NET_ACTIVE_WINDOW path.
    private val activeAppResolver = LinuxActiveAppResolver.detect()

    private val classNameSet: MutableSet<String> = ConcurrentSet()

    private var _cachedMainWindow: Window? = null
    private var _cachedSearchWindow: Window? = null
    private var _cachedBubbleWindow: Window? = null

    val mainWindow: Window?
        get() {
            if (_cachedMainWindow == null) {
                _cachedMainWindow = X11Api.getWindow(mainWindowTitle)
            }
            return _cachedMainWindow
        }

    val searchWindow: Window?
        get() {
            if (_cachedSearchWindow == null) {
                _cachedSearchWindow = X11Api.getWindow(searchWindowTitle)
            }
            return _cachedSearchWindow
        }

    val bubbleWindow: Window?
        get() {
            if (_cachedBubbleWindow == null) {
                _cachedBubbleWindow = X11Api.getWindow(bubbleWindowTitle)
            }
            return _cachedBubbleWindow
        }

    override fun getCurrentActiveAppName(): String? =
        activeAppResolver.getActiveApp()?.let { activeApp ->
            registerApp(activeApp.appName, activeApp.x11Window)
        }

    override fun getRunningAppNames(): List<String> =
        runCatching {
            X11Api
                .getRunningWindows()
                .map { linuxAppInfo ->
                    getAppName(linuxAppInfo)
                }.distinct()
                .sorted()
        }.getOrElse { e ->
            logger.error(e) { "Failed to get running applications" }
            emptyList()
        }

    override fun getPrevAppName(): Flow<String?> =
        prevLinuxAppInfo.map { appInfo ->
            appInfo?.let {
                getAppName(appInfo)
            }
        }

    private fun getAppName(linuxAppInfo: LinuxAppInfo): String =
        registerApp(linuxAppInfo.className, linuxAppInfo.window)

    private fun registerApp(
        appName: String,
        window: Window?,
    ): String {
        if (!classNameSet.contains(appName)) {
            ioScope.launch {
                saveAppImage(appName, window)
            }
            classNameSet.add(appName)
        }
        return appName
    }

    @Synchronized
    private fun saveAppImage(
        appName: String,
        window: Window?,
    ) {
        runCatching {
            val iconPath = userDataPathProvider.resolveIconPath(appInfo.appInstanceId, appName)
            if (iconPath.toFile().exists()) {
                return
            }
            if (window != null) {
                X11Api.saveAppIcon(window, iconPath.toNioPath())
            } else if (!LinuxDesktopAppIcon.saveAppIcon(appName, iconPath.toNioPath())) {
                logger.debug { "No desktop-entry icon found for $appName" }
            }
        }.onFailure { e ->
            logger.warn(e) { "Failed to save app icon for $appName" }
        }
    }

    override fun startWindowService() {
        // do nothing
    }

    override fun stopWindowService() {
        // do nothing
    }

    override fun saveCurrentActiveAppInfo() {
        prevLinuxAppInfo.value = X11Api.getActiveWindow()
    }

    override suspend fun focusMainWindow(windowTrigger: WindowTrigger) {
        if (windowTrigger == WindowTrigger.SHORTCUT) {
            val xServerTime =
                if (WaylandSession.enabled) {
                    WaylandSession.activationTimestamp
                } else {
                    lazyShortcutKeysAction.value.event
                        ?.`when`
                }
            X11Api.bringToFront(mainWindow, source = NativeLong(2), xServerTime?.let { NativeLong(it) })
        } else {
            X11Api.bringToFront(mainWindow, source = NativeLong(1))
        }
    }

    override suspend fun hideMainWindowAndPaste(preparePaste: suspend () -> Boolean) {
        logger.info { "unActive main window" }
        bringToBack(preparePaste())
        hideMainWindow()
    }

    override suspend fun focusSearchWindow(windowTrigger: WindowTrigger): Boolean {
        if (windowTrigger == WindowTrigger.SHORTCUT) {
            val xServerTime =
                if (WaylandSession.enabled) {
                    WaylandSession.activationTimestamp
                } else {
                    lazyShortcutKeysAction.value.event
                        ?.`when`
                }
            X11Api.bringToFront(searchWindow, source = NativeLong(2), xServerTime?.let { NativeLong(it) })
        } else {
            X11Api.bringToFront(searchWindow, source = NativeLong(1))
        }
        return true
    }

    override suspend fun focusBubbleWindow() {
        X11Api.bringToFront(bubbleWindow, source = NativeLong(1))
    }

    override suspend fun hideSearchWindowAndRestoreFocus() {
        bringToBack(toPaste = false)
        hideSearchWindow()
    }

    override suspend fun hideSearchWindowAndPaste(
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    ) {
        logger.info { "unActive search window" }
        bringToBack(preparePaste(0, PasteboardCommit.IMMEDIATE))
        for (i in 1 until size) {
            delay(1000.milliseconds)
            if (preparePaste(i, PasteboardCommit.IMMEDIATE)) {
                toPaste()
            }
        }
        hideSearchWindow()
    }

    private suspend fun bringToBack(toPaste: Boolean) {
        if (toPaste) {
            lazyShortcutKeysListener.value.beginPasteSuppression(
                ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
            )
            val keyCodes =
                lazyShortcutKeys.value.shortcutKeysCore.value.keys[PASTE]?.let {
                    it.map { key -> key.rawCode }
                } ?: listOf()
            bringToBack(prevLinuxAppInfo.value, keyCodes)
        } else {
            bringToBack(prevLinuxAppInfo.value)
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
        X11Api.toPaste(keyCodes)
    }

    override fun onMainComposeWindowChanged(window: ComposeWindow?) {
        logger.debug { "Main ComposeWindow changed (Linux), invalidating X11 Window cache" }
        _cachedMainWindow = null
    }

    override fun onSearchComposeWindowChanged(window: ComposeWindow?) {
        logger.debug { "Search ComposeWindow changed (Linux), invalidating X11 Window cache" }
        _cachedSearchWindow = null
    }

    override fun onBubbleComposeWindowChanged(window: ComposeWindow?) {
        logger.debug { "Bubble ComposeWindow changed (Linux), invalidating X11 Window cache" }
        _cachedBubbleWindow = null
    }
}

data class LinuxAppInfo(
    val window: Window,
    val className: String,
) {

    override fun toString(): String = "LinuxAppInfo(window=$window, className='$className')"
}

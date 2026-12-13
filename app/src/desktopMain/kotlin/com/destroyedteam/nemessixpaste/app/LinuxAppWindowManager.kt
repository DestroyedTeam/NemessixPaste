package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.awt.ComposeWindow
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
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
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandKeyboardPaste
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandSession
import com.destroyedteam.nemessixpaste.utils.mainDispatcher
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.platform.unix.X11.Window
import io.ktor.util.collections.ConcurrentSet
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.Rectangle
import kotlin.time.Duration.Companion.milliseconds

class LinuxAppWindowManager(
    private val appInfo: AppInfo,
    appSize: DesktopAppSize,
    private val lazyShortcutKeys: Lazy<ShortcutKeys>,
    private val lazyShortcutKeysAction: Lazy<ShortcutKeysAction>,
    private val lazyShortcutKeysListener: Lazy<ShortcutKeysListener>,
    private val userDataPathProvider: UserDataPathProvider,
    private val lazyWaylandKeyboard: Lazy<WaylandKeyboardPaste>? = null,
    lazyConfigManager: Lazy<DesktopConfigManager>? = null,
) : DesktopAppWindowManager(appSize, lazyConfigManager) {

    private val prevLinuxAppInfo: MutableStateFlow<LinuxAppInfo?> = MutableStateFlow(null)

    // Wayland sessions resolve the focused app through compositor IPC where
    // available. Only X11 sessions use _NET_ACTIVE_WINDOW for paste-back;
    // native Wayland targets receive input through the authorized portal.
    private val activeAppResolver = LinuxActiveAppResolver.detect()

    private val classNameSet: MutableSet<String> = ConcurrentSet()

    private var _cachedMainWindow: Window? = null
    private var _cachedSearchWindow: Window? = null
    private var _cachedBubbleWindow: Window? = null

    val mainWindow: Window?
        get() = resolveCachedX11Window(mainComposeWindow, mainWindowTitle, _cachedMainWindow) { _cachedMainWindow = it }

    val searchWindow: Window?
        get() =
            resolveCachedX11Window(searchComposeWindow, searchWindowTitle, _cachedSearchWindow) {
                _cachedSearchWindow = it
            }

    val bubbleWindow: Window?
        get() =
            resolveCachedX11Window(bubbleComposeWindow, bubbleWindowTitle, _cachedBubbleWindow) {
                _cachedBubbleWindow = it
            }

    private fun resolveCachedX11Window(
        composeWindow: ComposeWindow?,
        windowTitle: String,
        cachedWindow: Window?,
        forceRefresh: Boolean = false,
        updateCache: (Window?) -> Unit,
    ): Window? {
        val resolved =
            resolveLinuxX11Window(
                isPeerDisplayable = composeWindow?.isDisplayable == true,
                cachedWindow = cachedWindow,
                forceRefresh = forceRefresh,
                resolveLivePeerWindow = {
                    composeWindow?.let { awtWindow ->
                        runCatching { Native.getWindowID(awtWindow) }
                            .getOrNull()
                            ?.takeIf { it > 0L }
                            ?.let(::Window)
                    }
                },
                findWindowByTitle = { X11Api.getWindow(windowTitle) },
            )
        if (resolved?.toLong() != cachedWindow?.toLong()) {
            updateCache(resolved)
        }
        return resolved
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
        if (lazyWaylandKeyboard?.isInitialized() == true) lazyWaylandKeyboard.value.close()
    }

    override fun saveCurrentActiveAppInfo() {
        prevLinuxAppInfo.value =
            if (WaylandSession.enabled) {
                activeAppResolver.getActiveApp()?.let { app -> app.x11Window?.let { LinuxAppInfo(it, app.appName) } }
            } else {
                X11Api.getActiveWindow()
            }
    }

    override suspend fun focusMainWindow(windowTrigger: WindowTrigger) {
        if (windowTrigger == WindowTrigger.SHORTCUT) {
            val xServerTime =
                linuxActivationTimestamp(
                    windowTrigger,
                    WaylandSession.enabled,
                    lazyShortcutKeysAction.value.event?.`when`,
                )
            X11Api.bringToFront(mainWindow, source = NativeLong(2), xServerTime?.let { NativeLong(it) })
        } else {
            X11Api.bringToFront(mainWindow, source = NativeLong(1))
        }
    }

    override suspend fun hideMainWindowAndPaste(preparePaste: suspend () -> Boolean) {
        if (WaylandSession.enabled) {
            waylandKeyboard().paste(pasteKeys()) {
                val prepared = preparePaste()
                hideWaylandPasteWindows()
                prepared
            }
            return
        }
        logger.info { "unActive main window" }
        val prepared = preparePaste()
        withContext(mainDispatcher) {
            hideMainWindow()
        }
        bringToBack(prepared)
    }

    override suspend fun focusSearchWindow(windowTrigger: WindowTrigger): Boolean =
        withContext(mainDispatcher) {
            val presentation = getCurrentSearchWindowInfo()
            if (!presentation.show || windowTrigger == WindowTrigger.PREVIEW) return@withContext false
            val startedAt = System.nanoTime()
            var activationAttempt = 0
            val confirmed =
                awaitLinuxWindowFocus(
                    isCurrent = {
                        val current = getCurrentSearchWindowInfo()
                        current.show &&
                            current.presentationId == presentation.presentationId &&
                            current.trigger == windowTrigger
                    },
                    acquireReadyWindow = {
                        searchComposeWindow?.takeIf { it.isShowing && it.isFocusableWindow && it.isEnabled }
                    },
                    isFocused = { it.isFocused },
                    requestFocus = { window ->
                        activationAttempt++
                        enforceWindowBoundsInUsableArea(
                            window = window,
                            target =
                                Rectangle(
                                    presentation.state.position.x.value
                                        .toInt(),
                                    presentation.state.position.y.value
                                        .toInt(),
                                    presentation.state.size.width.value
                                        .toInt(),
                                    presentation.state.size.height.value
                                        .toInt(),
                                ),
                            usable = presentation.monitorUsableBounds?.toRectangle(),
                            label = "SearchWindow",
                        )?.let(::updateRealizedSearchBounds)
                        val timestamp =
                            linuxActivationTimestamp(
                                windowTrigger,
                                WaylandSession.enabled,
                                lazyShortcutKeysAction.value.event?.`when`,
                            )
                        val resolvedX11Window =
                            resolveCachedX11Window(
                                composeWindow = window,
                                windowTitle = searchWindowTitle,
                                cachedWindow = _cachedSearchWindow,
                                forceRefresh = activationAttempt > 1,
                            ) { _cachedSearchWindow = it }
                        X11Api.bringToFront(
                            resolvedX11Window,
                            source = NativeLong(if (windowTrigger == WindowTrigger.SHORTCUT) 2L else 1L),
                            xServerTime = timestamp?.let { NativeLong(it) },
                        )
                        // The XWayland/X11 peer and AWT focus owner must agree before
                        // Compose can accept the recall-list FocusRequester.
                        window.toFront()
                        window.requestFocus()
                        window.requestFocusInWindow()
                    },
                )
            logger.info {
                "Linux recall focus confirmed=$confirmed attempts=$activationAttempt " +
                    "presentation=${presentation.presentationId} " +
                    "wayland=${WaylandSession.enabled} elapsedMs=${(System.nanoTime() - startedAt) / 1_000_000}"
            }
            confirmed
        }

    override suspend fun focusBubbleWindow() {
        val current = bubbleWindowInfo.value
        if (!current.show || !current.requestFocus) return
        withContext(mainDispatcher) {
            val latest = bubbleWindowInfo.value
            if (!latest.show || !latest.requestFocus) return@withContext
            bubbleComposeWindow?.let { window ->
                val usable = getCurrentSearchWindowInfo().monitorUsableBounds?.toRectangle()
                val targetBounds = getCurrentTargetBubbleBounds()?.toRectangle()
                if (usable != null && window.isShowing && window.width > 0 && window.height > 0) {
                    enforceWindowBoundsInUsableArea(
                        window = window,
                        target = targetBounds ?: window.bounds,
                        usable = usable,
                        label = "BubbleWindow",
                    )
                }
                window.toFront()
                window.requestFocus()
            }
        }
        val after = bubbleWindowInfo.value
        if (!after.show || !after.requestFocus) return
        X11Api.bringToFront(bubbleWindow, source = NativeLong(1))
    }

    override suspend fun hideSearchWindowAndRestoreFocus() {
        if (!WaylandSession.enabled) bringToBack(toPaste = false)
        hideSearchWindow()
    }

    override suspend fun hideSearchWindowAndPaste(
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    ) {
        if (size <= 0) return
        if (WaylandSession.enabled) {
            for (i in 0 until size) {
                if (i > 0) delay(1000.milliseconds)
                if (!waylandKeyboard().paste(pasteKeys()) {
                        if (!preparePaste(i, PasteboardCommit.IMMEDIATE)) return@paste false
                        hideWaylandPasteWindows()
                        true
                    }
                ) {
                    break
                }
            }
            return
        }
        logger.info { "unActive search window" }
        val firstPrepared = preparePaste(0, PasteboardCommit.IMMEDIATE)
        withContext(mainDispatcher) {
            hideSearchWindow()
        }
        bringToBack(firstPrepared)
        if (!firstPrepared) return
        for (i in 1 until size) {
            delay(1000.milliseconds)
            if (preparePaste(i, PasteboardCommit.IMMEDIATE)) {
                toPaste()
            }
        }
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
        if (WaylandSession.enabled) {
            waylandKeyboard().paste(pasteKeys())
            return
        }
        val keyCodes =
            lazyShortcutKeys.value.shortcutKeysCore.value.keys[PASTE]?.let {
                it.map { key -> key.rawCode }
            } ?: listOf()
        lazyShortcutKeysListener.value.beginPasteSuppression(
            ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
        )
        X11Api.toPaste(keyCodes)
    }

    private fun waylandKeyboard(): WaylandKeyboardPaste =
        requireNotNull(lazyWaylandKeyboard) { "Wayland keyboard service was not configured" }.value

    private fun pasteKeys() =
        lazyShortcutKeys.value.shortcutKeysCore.value.keys[PASTE]
            .orEmpty()

    private suspend fun hideWaylandPasteWindows() {
        withContext(mainDispatcher) {
            hideSearchWindow()
            hideMainWindow()
        }
        // The compositor restores the previous native window. Never activate the
        // stale X11 _NET_ACTIVE_WINDOW before sending input to a Wayland client.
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

    internal fun enforceWindowBoundsInUsableArea(
        window: ComposeWindow,
        target: Rectangle,
        usable: Rectangle?,
        label: String,
    ): RealizedWindowBounds? {
        val actual = window.bounds
        if (usable == null || usable.width <= 0 || usable.height <= 0) {
            return RealizedWindowBounds.fromRectangle(actual)
        }
        val clamped = clampWindowBoundsToUsableArea(actual = actual, target = target, usableBounds = usable)
        if (clamped != actual) {
            logger.info {
                "Clamping Linux $label bounds from $actual to $clamped (target=$target usable=$usable " +
                    "wayland=${WaylandSession.enabled})"
            }
            runCatching {
                window.setBounds(clamped)
                window.revalidate()
                window.repaint()
            }.onFailure { e ->
                logger.warn(e) { "Failed to clamp Linux $label bounds to $clamped" }
            }
            return RealizedWindowBounds.fromRectangle(window.bounds) ?: RealizedWindowBounds.fromRectangle(clamped)
        }
        return RealizedWindowBounds.fromRectangle(actual)
    }
}

data class LinuxAppInfo(
    val window: Window,
    val className: String,
) {

    override fun toString(): String = "LinuxAppInfo(window=$window, className='$className')"
}

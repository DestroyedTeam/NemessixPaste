package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.awt.ComposeWindow
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.PASTE
import com.destroyedteam.nemessixpaste.listener.ShortcutKeys
import com.destroyedteam.nemessixpaste.listener.ShortcutKeysListener
import com.destroyedteam.nemessixpaste.paste.PasteboardCommit
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.windows.WinAppInfo
import com.destroyedteam.nemessixpaste.platform.windows.WinAppInfoCaches
import com.destroyedteam.nemessixpaste.platform.windows.WindowClipboard
import com.destroyedteam.nemessixpaste.platform.windows.WindowFocusRecorder
import com.destroyedteam.nemessixpaste.platform.windows.WindowsFocusUtils
import com.destroyedteam.nemessixpaste.platform.windows.WindowsPasteOwner
import com.destroyedteam.nemessixpaste.platform.windows.WindowsPastePublication
import com.destroyedteam.nemessixpaste.platform.windows.WindowsPasteTarget
import com.destroyedteam.nemessixpaste.platform.windows.WindowsSessionState
import com.destroyedteam.nemessixpaste.platform.windows.api.User32.Companion.INSTANCE
import com.destroyedteam.nemessixpaste.platform.windows.api.WndEnumProc
import com.destroyedteam.nemessixpaste.platform.windows.pasteToWindowsTarget
import com.destroyedteam.nemessixpaste.platform.windows.publishAndDispatchWindowsPaste
import com.destroyedteam.nemessixpaste.platform.windows.queryWindowsSessionState
import com.destroyedteam.nemessixpaste.platform.windows.resolveValidCachedHwnd
import com.destroyedteam.nemessixpaste.platform.windows.runWindowsPasteSequence
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.mainDispatcher
import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinDef.HWND
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.time.Duration.Companion.milliseconds

class WinAppWindowManager(
    appInfo: AppInfo,
    appSize: DesktopAppSize,
    private val lazyShortcutKeys: Lazy<ShortcutKeys>,
    private val lazyShortcutKeysListener: Lazy<ShortcutKeysListener>,
    userDataPathProvider: UserDataPathProvider,
    lazyConfigManager: Lazy<DesktopConfigManager>? = null,
) : DesktopAppWindowManager(appSize, lazyConfigManager) {

    private var _cachedMainHWND: HWND? = null
    private var _cachedSearchHWND: HWND? = null
    private var _cachedBubbleHWND: HWND? = null

    val mainHWND: HWND?
        get() {
            val resolved =
                resolveValidCachedHwnd(
                    cached = _cachedMainHWND,
                    isWindowValid = INSTANCE::IsWindow,
                    findWindow = { WindowsFocusUtils.findPasteWindow(mainWindowTitle, hideFromTaskbar = false) },
                )
            _cachedMainHWND = resolved
            return resolved
        }

    val searchHWND: HWND?
        get() {
            val resolved =
                resolveValidCachedHwnd(
                    cached = _cachedSearchHWND,
                    isWindowValid = INSTANCE::IsWindow,
                    findWindow = { WindowsFocusUtils.findPasteWindow(searchWindowTitle) },
                )
            _cachedSearchHWND = resolved
            return resolved
        }

    val bubbleHWND: HWND?
        get() {
            val resolved =
                resolveValidCachedHwnd(
                    cached = _cachedBubbleHWND,
                    isWindowValid = INSTANCE::IsWindow,
                    findWindow = { WindowsFocusUtils.findPasteWindow(bubbleWindowTitle) },
                )
            _cachedBubbleHWND = resolved
            return resolved
        }

    private val winAppInfoCaches = WinAppInfoCaches(appInfo, userDataPathProvider, ioScope)

    private val windowFocusRecorder = WindowFocusRecorder(this)

    // The live foreground hook is for discovery, not this presentation's paste destination.
    // Hiding/activating a tool window can briefly make Progman foreground; do not follow it.
    private val capturedPasteTarget = MutableStateFlow<WindowsPasteTarget?>(null)

    private val capturedPasteTargetLabel =
        capturedPasteTarget.resolveWindowsTargetLabels(ioDispatcher) { target ->
            target?.let { WinAppInfo(it.hwnd).getAppName(winAppInfoCaches) }
        }

    private val pasteOwner = WindowsPasteOwner()

    @Volatile
    private var lastSessionState: WindowsSessionState? = null

    override fun canHandleUserInteraction(): Boolean {
        val state = runCatching { queryWindowsSessionState() }.getOrDefault(WindowsSessionState.UNKNOWN)
        if (lastSessionState != state) {
            logger.info { "Windows interactive desktop state=$state" }
            lastSessionState = state
        }
        return state == WindowsSessionState.INTERACTIVE
    }

    override fun getPrevAppName(): Flow<String?> = capturedPasteTargetLabel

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
        capturedPasteTarget.value = WindowsPasteTarget.capture(windowFocusRecorder.captureCurrentApp()?.hwnd)
        logger.info { "Captured Windows paste target=${capturedPasteTarget.value}" }
    }

    override suspend fun focusMainWindow(windowTrigger: WindowTrigger) {
        // Wait for the window to be ready, otherwise bringToFront may cause the window to fail to get focus
        delay(500.milliseconds)
        if (!canHandleUserInteraction()) return
        WindowsFocusUtils.bringToFront(
            windowFocusRecorder.lastWinAppInfo.value?.getThreadId(winAppInfoCaches),
            mainHWND,
        )
    }

    override suspend fun hideMainWindowAndPaste(preparePaste: suspend () -> Boolean) {
        if (!canHandleUserInteraction()) return
        logger.info { "unActive main window" }
        val target = capturedPasteTarget.value
        val presentation = getCurrentMainWindowInfo().presentationId
        val prepared = preparePaste()
        if (getCurrentMainWindowInfo().presentationId != presentation || !getCurrentMainWindowInfo().show) return
        bringToBack(prepared, mainHWND, target)
        hideMainWindowIfPresentation(presentation)
        hideBubbleWindow()
    }

    override suspend fun focusSearchWindow(windowTrigger: WindowTrigger): Boolean =
        withContext(mainDispatcher) {
            val presentation = getCurrentSearchWindowInfo()
            if (!presentation.show || windowTrigger == WindowTrigger.PREVIEW) return@withContext false

            fun isInteractivePresentation(): Boolean {
                if (canHandleUserInteraction()) return true
                // Retire only this request, never a newer presentation or another app's focus.
                hideSearchWindowIfPresentation(presentation.presentationId)
                return false
            }
            val startedAt = System.nanoTime()
            val confirmed =
                awaitWindowsRecallFocus(
                    isCurrent = {
                        val current = getCurrentSearchWindowInfo()
                        current.show &&
                            current.presentationId == presentation.presentationId &&
                            current.trigger == windowTrigger &&
                            isInteractivePresentation()
                    },
                    acquireReadyWindow = {
                        searchComposeWindow?.takeIf {
                            it.isShowing &&
                                it.isFocusableWindow &&
                                it.isEnabled &&
                                windowsRecallContentFocusTarget(it) != null
                        }
                    },
                    isFocused = { window ->
                        window.isFocused &&
                            isWindowsRecallContentFocusOwner(window, window.focusOwner) &&
                            searchHWND?.let { it == INSTANCE.GetForegroundWindow() } == true
                    },
                    requestFocus = { window ->
                        // Request the renderer's ordinary AWT focus while AttachThreadInput and
                        // native foreground ownership are confirmed. Focusing ComposeWindow itself
                        // can strand Right/Enter at the frame on reopen; respecting bringToFront's
                        // confirmation prevents blind AWT focus calls when Foreground Lock rejects.
                        val foregroundConfirmed =
                            WindowsFocusUtils.bringToFront(
                                prevThreadId = windowFocusRecorder.lastWinAppInfo.value?.getThreadId(winAppInfoCaches),
                                searchWindow = searchHWND,
                                onForegroundConfirmed = {
                                    windowsRecallContentFocusTarget(window)?.let { contentTarget ->
                                        if (!contentTarget.requestFocusInWindow()) {
                                            contentTarget.requestFocus()
                                        }
                                    }
                                },
                            )
                        if (foregroundConfirmed && !isWindowsRecallContentFocusOwner(window, window.focusOwner)) {
                            windowsRecallContentFocusTarget(window)?.let { contentTarget ->
                                if (!contentTarget.requestFocusInWindow()) {
                                    contentTarget.requestFocus()
                                }
                            }
                        }
                    },
                )
            logger.info {
                "Windows recall focus confirmed=$confirmed presentation=${presentation.presentationId} " +
                    "owner=${searchComposeWindow?.focusOwner?.javaClass?.name} " +
                    "elapsedMs=${(System.nanoTime() - startedAt) / 1_000_000}"
            }
            confirmed
        }

    override suspend fun focusBubbleWindow() {
        val current = bubbleWindowInfo.value
        if (!current.show || !current.requestFocus) return
        delay(500.milliseconds)
        val latest = bubbleWindowInfo.value
        if (!canHandleUserInteraction() || !latest.show || !latest.requestFocus) return
        WindowsFocusUtils.bringToFront(
            windowFocusRecorder.lastWinAppInfo.value?.getThreadId(winAppInfoCaches),
            bubbleHWND,
        )
        withContext(mainDispatcher) {
            bubbleComposeWindow?.let { window ->
                (windowsRecallContentFocusTarget(window) ?: window).requestFocus()
            }
        }
    }

    override suspend fun hideSearchWindowAndRestoreFocus() {
        bringToBack(toPaste = false, backHWND = searchHWND)
        hideSearchWindow()
    }

    override fun createMainPasteAction(preparePaste: suspend (PasteboardCommit) -> Boolean): suspend () -> Unit =
        createOwnedPasteAction(false, 1) { _, commit -> preparePaste(commit) }

    override fun createSearchPasteAction(
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    ): suspend () -> Unit = createOwnedPasteAction(true, size, preparePaste)

    private fun createOwnedPasteAction(
        search: Boolean,
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    ): suspend () -> Unit {
        // This part runs synchronously at submission: no native calls, IO, or publication lock.
        val target = capturedPasteTarget.value
        val mainPresentation = getCurrentMainWindowInfo().presentationId
        val searchPresentation = getCurrentSearchWindowInfo().presentationId
        val sourceWindow = if (search) getCurrentSearchWindowInfo() else getCurrentMainWindowInfo()
        val interactiveSource = sourceWindow.show && sourceWindow.trigger != WindowTrigger.PREVIEW
        val operation = pasteOwner.claim()
        return {
            withContext(ioDispatcher) {
                val jobContext = currentCoroutineContext()

                fun ownsPresentation(): Boolean =
                    pasteOwner.isCurrent(operation) &&
                        getCurrentMainWindowInfo().presentationId == mainPresentation &&
                        getCurrentSearchWindowInfo().presentationId == searchPresentation

                fun isCurrent(allowHidden: Boolean): Boolean =
                    interactiveSource &&
                        jobContext.isActive &&
                        ownsPresentation() &&
                        (
                            allowHidden ||
                                if (search) getCurrentSearchWindowInfo().show else getCurrentMainWindowInfo().show
                        ) &&
                        canHandleUserInteraction() &&
                        target?.isValid() == true

                logger.info {
                    "Windows paste operation=$operation main=$mainPresentation search=$searchPresentation target=$target"
                }
                var nativeHideAttempted = false
                runWindowsPasteSequence(
                    size = size,
                    isCurrent = ::isCurrent,
                    prepare = preparePaste,
                    publishAndDispatch = { index, publication ->
                        WindowsPastePublication.shared.exclusive {
                            var restoring = index > 0
                            val keys =
                                lazyShortcutKeys.value.shortcutKeysCore.value.keys[PASTE]
                                    ?.map { it.rawCode }
                                    .orEmpty()
                            val dispatched =
                                if (keys.isEmpty()) {
                                    false
                                } else {
                                    publishAndDispatchWindowsPaste(
                                        isCurrent = {
                                            isCurrent(restoring) &&
                                                (index == 0 || INSTANCE.GetForegroundWindow() == target?.hwnd)
                                        },
                                        publish = publication,
                                        ownsClipboard = {
                                            WindowClipboard.ownsPublication(
                                                WindowsPastePublication.shared.writeNonce(),
                                            )
                                        },
                                        restore = {
                                            // Our own native hide may update show=false before SendInput.
                                            // Presentation/operation, session and immutable target still guard it.
                                            if (!isCurrent(restoring)) {
                                                false
                                            } else if (index == 0) {
                                                restoring = true
                                                nativeHideAttempted = true
                                                WindowsFocusUtils.backToBack(
                                                    if (search) searchHWND else mainHWND,
                                                    target?.hwnd,
                                                    auxiliaryWindows = listOfNotNull(bubbleHWND),
                                                )
                                            } else {
                                                INSTANCE.GetForegroundWindow() == target?.hwnd
                                            }
                                        },
                                        isTargetForeground = { INSTANCE.GetForegroundWindow() == target?.hwnd },
                                        dispatch = {
                                            lazyShortcutKeysListener.value.beginPasteSuppression(
                                                ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
                                            )
                                            if (!isCurrent(restoring) ||
                                                INSTANCE.GetForegroundWindow() != target?.hwnd
                                            ) {
                                                false
                                            } else {
                                                WindowsFocusUtils.paste(keys)
                                            }
                                        },
                                    )
                                }
                            logger.info { "Windows paste operation=$operation item=$index nativeEnqueued=$dispatched" }
                            dispatched
                        }
                    },
                    betweenItems = { delay(1000.milliseconds) },
                    finish = {
                        if (nativeHideAttempted && ownsPresentation()) {
                            if (search) {
                                hideSearchWindowIfPresentation(
                                    searchPresentation,
                                )
                            } else {
                                hideMainWindowIfPresentation(mainPresentation)
                            }
                            hideBubbleWindow()
                        }
                    },
                )
            }
        }
    }

    override suspend fun hideSearchWindowAndPaste(
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    ) {
        createSearchPasteAction(size, preparePaste)()
    }

    private fun bringToBack(
        toPaste: Boolean,
        backHWND: HWND?,
        target: WindowsPasteTarget? = capturedPasteTarget.value,
    ) {
        if (!canHandleUserInteraction()) return
        val auxiliaryWindows = listOfNotNull(bubbleHWND)
        if (toPaste) {
            lazyShortcutKeysListener.value.beginPasteSuppression(
                ShortcutKeysListener.PASTE_INJECTION_SUPPRESS_TIMEOUT,
            )
            val keyCodes =
                lazyShortcutKeys.value.shortcutKeysCore.value.keys[PASTE]?.let {
                    it.map { key -> key.rawCode }
                } ?: listOf()
            val pasted =
                pasteToWindowsTarget(
                    target = target,
                    isValid = { canHandleUserInteraction() && it.isValid() },
                    restore = {
                        WindowsFocusUtils.backToBack(
                            backHWND,
                            it?.hwnd,
                            auxiliaryWindows = auxiliaryWindows,
                        )
                    },
                    isForeground = { INSTANCE.GetForegroundWindow() == it.hwnd },
                    paste = { WindowsFocusUtils.paste(keyCodes) },
                )
            logger.info { "Windows paste target=$target dispatched=$pasted" }
        } else {
            WindowsFocusUtils.backToBack(
                backHWND,
                target?.takeIf { it.isValid() }?.hwnd,
                auxiliaryWindows = auxiliaryWindows,
            )
        }
    }

    override suspend fun toPaste() {
        if (!canHandleUserInteraction()) return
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

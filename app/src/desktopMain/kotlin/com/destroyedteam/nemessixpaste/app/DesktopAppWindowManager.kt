package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowState
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.listener.ShortcutKeys
import com.destroyedteam.nemessixpaste.listener.ShortcutKeysAction
import com.destroyedteam.nemessixpaste.listener.ShortcutKeysListener
import com.destroyedteam.nemessixpaste.paste.PasteboardCommit
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.linux.portal.WaylandKeyboardPaste
import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope.mainCoroutineDispatcher
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.namedScope
import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.awt.Frame
import java.awt.Rectangle

fun getDesktopAppWindowManager(
    appInfo: AppInfo,
    appSize: DesktopAppSize,
    lazyConfigManager: Lazy<DesktopConfigManager>,
    lazyShortcutKeys: Lazy<ShortcutKeys>,
    lazyShortcutKeysAction: Lazy<ShortcutKeysAction>,
    lazyShortcutKeysListener: Lazy<ShortcutKeysListener>,
    platform: Platform,
    userDataPathProvider: UserDataPathProvider,
    lazyWaylandKeyboard: Lazy<WaylandKeyboardPaste>? = null,
): DesktopAppWindowManager =
    if (platform.isMacos()) {
        MacAppWindowManager(
            appInfo,
            appSize,
            lazyConfigManager,
            lazyShortcutKeys,
            lazyShortcutKeysListener,
            userDataPathProvider,
        )
    } else if (platform.isWindows()) {
        WinAppWindowManager(
            appInfo,
            appSize,
            lazyShortcutKeys,
            lazyShortcutKeysListener,
            userDataPathProvider,
            lazyConfigManager,
        )
    } else if (platform.isLinux()) {
        LinuxAppWindowManager(
            appInfo,
            appSize,
            lazyShortcutKeys,
            lazyShortcutKeysAction,
            lazyShortcutKeysListener,
            userDataPathProvider,
            lazyWaylandKeyboard,
            lazyConfigManager,
        )
    } else {
        throw IllegalStateException("Unsupported platform: $platform")
    }

enum class WindowTrigger {
    MENU,
    SHORTCUT,
    TRAY_ICON,
    INIT,
    SYSTEM,

    // Non-interactive preview (e.g. appearance settings): the window is shown
    // without taking focus and must not trigger platform focus activation
    PREVIEW,
}

data class RealizedWindowBounds(
    val x: Dp,
    val y: Dp,
    val width: Dp,
    val height: Dp,
) {
    val right: Dp get() = x + width
    val bottom: Dp get() = y + height
    val isValid: Boolean get() = width > 0.dp && height > 0.dp

    fun toRectangle(): Rectangle =
        Rectangle(
            x.value.toInt(),
            y.value.toInt(),
            width.value.toInt(),
            height.value.toInt(),
        )

    companion object {
        fun fromRectangle(rect: Rectangle): RealizedWindowBounds? =
            if (rect.width > 0 && rect.height > 0) {
                RealizedWindowBounds(
                    x = rect.x.dp,
                    y = rect.y.dp,
                    width = rect.width.dp,
                    height = rect.height.dp,
                )
            } else {
                null
            }
    }
}

data class WindowInfo(
    val show: Boolean,
    val state: WindowState,
    val trigger: WindowTrigger,
    val presentationId: Long = 0L,
    val monitorTopY: Dp = 0.dp,
    val monitorUsableBounds: RealizedWindowBounds? = null,
)

abstract class DesktopAppWindowManager(
    val appSize: DesktopAppSize,
    private val bubbleConfigManager: Lazy<DesktopConfigManager>? = null,
) : AppWindowManager() {

    companion object {
        private const val MAIN_WINDOW_TITLE: String = AppName

        private const val SEARCH_WINDOW_TITLE = "$AppName Search"

        private const val BUBBLE_WINDOW_TITLE = "$AppName Editor"

        private const val PERMISSION_GUIDE_HUD_TITLE = "$AppName Permission Guide"
    }

    protected val logger: KLogger = KotlinLogging.logger {}

    val mainWindowTitle: String = MAIN_WINDOW_TITLE

    val searchWindowTitle: String = SEARCH_WINDOW_TITLE

    val bubbleWindowTitle: String = BUBBLE_WINDOW_TITLE

    val permissionGuideHudTitle: String = PERMISSION_GUIDE_HUD_TITLE

    protected val ioScope = namedScope(ioDispatcher, "DesktopAppWindowManager")

    private val _mainWindowInfo =
        MutableStateFlow(
            WindowInfo(
                show = false,
                state = appSize.getMainWindowState(),
                trigger = WindowTrigger.INIT,
            ),
        )
    val mainWindowInfo: StateFlow<WindowInfo> = _mainWindowInfo

    private val _alwaysOnTopMainWindow = MutableStateFlow(false)
    val alwaysOnTopMainWindow: StateFlow<Boolean> = _alwaysOnTopMainWindow

    var mainComposeWindow: ComposeWindow? = null
        set(value) {
            if (field != value) {
                field = value
                onMainComposeWindowChanged(value)
            }
        }

    private val _searchWindowInfo =
        MutableStateFlow(
            WindowInfo(
                show = false,
                state = appSize.getSearchWindowState(true),
                trigger = WindowTrigger.INIT,
                monitorTopY = appSize.lastSearchUsableTopY,
                monitorUsableBounds = RealizedWindowBounds.fromRectangle(appSize.lastSearchUsableBounds),
            ),
        )
    var searchWindowInfo: StateFlow<WindowInfo> = _searchWindowInfo

    private val _realizedSearchBounds = MutableStateFlow<RealizedWindowBounds?>(null)
    val realizedSearchBounds: StateFlow<RealizedWindowBounds?> = _realizedSearchBounds

    fun updateRealizedSearchBounds(bounds: RealizedWindowBounds?) {
        if (_realizedSearchBounds.value != bounds) {
            _realizedSearchBounds.value = bounds
        }
    }

    @Volatile
    private var targetBubbleBounds: RealizedWindowBounds? = null

    fun updateTargetBubbleBounds(bounds: RealizedWindowBounds?) {
        targetBubbleBounds = bounds
    }

    fun getCurrentTargetBubbleBounds(): RealizedWindowBounds? = targetBubbleBounds

    var searchComposeWindow: ComposeWindow? = null
        set(value) {
            if (field != value) {
                field = value
                onSearchComposeWindowChanged(value)
            }
        }

    enum class BubbleWindowTab {
        EDIT,
        BIG_BANG,
        SUB_ITEMS,
    }

    data class BubbleWindowInfo(
        val show: Boolean = false,
        val pasteId: Long = 0L,
        val initialTab: BubbleWindowTab = BubbleWindowTab.EDIT,
        val overrideText: String? = null,
        val requestFocus: Boolean = true,
        val autoTriggered: Boolean = false,
        val fromSearchWindow: Boolean = true,
    )

    private val _bubbleWindowInfo = MutableStateFlow(BubbleWindowInfo())
    val bubbleWindowInfo: StateFlow<BubbleWindowInfo> = _bubbleWindowInfo

    private val _autoBubbleEnabled =
        MutableStateFlow(
            runCatching {
                bubbleConfigManager
                    ?.value
                    ?.config
                    ?.value
                    ?.autoBubbleEnabled
            }.getOrNull() ?: true,
        )
    val autoBubbleEnabled: StateFlow<Boolean> = _autoBubbleEnabled

    private val _dismissedAutoBubblePasteId = MutableStateFlow<Long?>(null)
    val dismissedAutoBubblePasteId: StateFlow<Long?> = _dismissedAutoBubblePasteId

    var bubbleComposeWindow: ComposeWindow? = null
        set(value) {
            if (field != value) {
                field = value
                onBubbleComposeWindowChanged(value)
            }
        }

    fun showBubbleWindow(
        pasteId: Long,
        initialTab: BubbleWindowTab = BubbleWindowTab.EDIT,
        overrideText: String? = null,
        requestFocus: Boolean = true,
        autoTriggered: Boolean = false,
        fromSearchWindow: Boolean =
            _searchWindowInfo.value.show && _searchWindowInfo.value.trigger != WindowTrigger.PREVIEW,
    ) {
        if (!canHandleUserInteraction()) return
        // Never allow a debounced auto-bubble timer to open BubbleWindow after SearchWindow has
        // already been hidden/dismissed or after auto-bubble has been disabled.
        if (autoTriggered && (!_searchWindowInfo.value.show || !_autoBubbleEnabled.value)) return
        if (!autoTriggered) {
            _dismissedAutoBubblePasteId.value = null
        }
        _bubbleWindowInfo.value =
            BubbleWindowInfo(
                show = true,
                pasteId = pasteId,
                initialTab = initialTab,
                overrideText = overrideText,
                requestFocus = requestFocus,
                autoTriggered = autoTriggered,
                fromSearchWindow = fromSearchWindow,
            )
    }

    fun hideBubbleWindow() {
        targetBubbleBounds = null
        _bubbleWindowInfo.value = BubbleWindowInfo(show = false, requestFocus = false)
    }

    fun dismissAutoBubbleFor(pasteId: Long) {
        _dismissedAutoBubblePasteId.value = pasteId
        hideBubbleWindow()
    }

    fun clearDismissedAutoBubble() {
        _dismissedAutoBubblePasteId.value = null
    }

    fun toggleAutoBubble() {
        val next = !_autoBubbleEnabled.value
        _autoBubbleEnabled.value = next
        _dismissedAutoBubblePasteId.value = null
        bubbleConfigManager?.value?.updateConfig("autoBubbleEnabled", next)
        val synced =
            bubbleConfigManager
                ?.value
                ?.config
                ?.value
                ?.autoBubbleEnabled ?: next
        _autoBubbleEnabled.value = synced
        if (!synced && _bubbleWindowInfo.value.autoTriggered) {
            hideBubbleWindow()
        }
    }

    fun isBubbleWindowVisible(): Boolean = _bubbleWindowInfo.value.show

    enum class PermissionGuideStep {
        APP_CONTROL,
        INPUT_MONITORING,
    }

    data class PermissionGuideHudInfo(
        val show: Boolean = false,
        val focusedStep: PermissionGuideStep = PermissionGuideStep.APP_CONTROL,
        val openedInputMonitoring: Boolean = false,
        val requestId: Long = 0L,
    )

    private val _permissionGuideHudInfo = MutableStateFlow(PermissionGuideHudInfo())
    val permissionGuideHudInfo: StateFlow<PermissionGuideHudInfo> = _permissionGuideHudInfo

    fun showPermissionGuideHud(step: PermissionGuideStep) {
        if (!canHandleUserInteraction()) return
        _permissionGuideHudInfo.update { current ->
            current.copy(
                show = true,
                focusedStep = step,
                openedInputMonitoring =
                    current.openedInputMonitoring || step == PermissionGuideStep.INPUT_MONITORING,
                requestId = current.requestId + 1L,
            )
        }
    }

    fun hidePermissionGuideHud() {
        _permissionGuideHudInfo.update { current ->
            current.copy(show = false)
        }
    }

    abstract suspend fun focusBubbleWindow()

    abstract fun startWindowService()

    abstract fun stopWindowService()

    /** A locked/disconnected desktop must not queue activation or paste for a later unlock. */
    open fun canHandleUserInteraction(): Boolean = true

    fun getCurrentMainWindowInfo(): WindowInfo = _mainWindowInfo.value

    fun getCurrentSearchWindowInfo(): WindowInfo = _searchWindowInfo.value

    fun hideMainWindow() {
        _mainWindowInfo.value =
            _mainWindowInfo.value.copy(
                show = false,
            )
        val currentBubble = _bubbleWindowInfo.value
        if (currentBubble.show && !currentBubble.fromSearchWindow) {
            hideBubbleWindow()
        }
    }

    var managementReopenHandler: ((WindowTrigger) -> Unit)? = null

    fun requestManagementWindow(windowTrigger: WindowTrigger) {
        if (!canHandleUserInteraction()) return
        val reopen = managementReopenHandler
        if (reopen == null) showMainWindow(windowTrigger) else reopen(windowTrigger)
    }

    fun showMainWindow(windowTrigger: WindowTrigger) {
        if (!canHandleUserInteraction()) return
        // Navigation has been applied by the management actor for named/reopen requests.
        // Presentation never resets geometry or restores a legacy route-specific window size.
        _mainWindowInfo.update { current ->
            current.copy(
                show = true,
                trigger = windowTrigger,
                presentationId = current.presentationId + 1L,
            )
        }
        mainCoroutineDispatcher.launch {
            if (!canHandleUserInteraction()) return@launch
            // AWT-level bring-to-front handles the already-visible case via the JVM's
            // platform window APIs; focusMainWindow then runs the platform-specific
            // aggressive activation (handles tray-menu focus race / app activation policy).
            mainComposeWindow?.let { window ->
                if (window.state == Frame.ICONIFIED) {
                    window.state = Frame.NORMAL
                }
                window.toFront()
                window.requestFocus()
            }
            focusMainWindow(windowTrigger)
        }
    }

    abstract fun saveCurrentActiveAppInfo()

    abstract suspend fun focusMainWindow(windowTrigger: WindowTrigger)

    /**
     * Hides the search window without changing the operating-system focus owner.
     *
     * Use this for passive focus loss, previews, application shutdown, or a transition to another
     * NemessixPaste window. User-initiated dismissal must use [dismissSearchWindow].
     */
    fun hideSearchWindow() {
        _searchWindowInfo.value = _searchWindowInfo.value.copy(show = false)
        _realizedSearchBounds.value = null
        hideBubbleWindow()
    }

    internal fun hideSearchWindowIfPresentation(presentationId: Long) {
        var hidden = false
        _searchWindowInfo.update { current ->
            if (current.presentationId == presentationId) {
                hidden = true
                current.copy(show = false)
            } else {
                hidden = false
                current
            }
        }
        if (hidden) {
            _realizedSearchBounds.value = null
            hideBubbleWindow()
        }
    }

    /**
     * Platform primitive that hides interactive history and restores the application which owned
     * focus when the shelf was invoked. UI callers should use [dismissSearchWindow], which rejects
     * stale and preview sessions before invoking this operation.
     */
    abstract suspend fun hideSearchWindowAndRestoreFocus()

    /**
     * Resolves a user-requested close against the current window session.
     *
     * Interactive history restores its captured application. A preview never owned focus, and an
     * already-hidden window means passive focus loss won the race, so neither may activate an older
     * application.
     */
    suspend fun dismissSearchWindow() {
        val current = _searchWindowInfo.value
        when {
            !current.show -> Unit
            current.trigger == WindowTrigger.PREVIEW -> hideSearchWindowPreview()
            else -> hideSearchWindowAndRestoreFocus()
        }
    }

    fun hideSearchWindowPreview() {
        _searchWindowInfo.update { current ->
            if (current.show && current.trigger == WindowTrigger.PREVIEW) {
                current.copy(show = false)
            } else {
                current
            }
        }
        if (!_searchWindowInfo.value.show) {
            _realizedSearchBounds.value = null
        }
    }

    suspend fun switchSearchWindow(
        windowTrigger: WindowTrigger,
        saveCurrentActiveAppInfo: () -> Unit,
    ) {
        if (!canHandleUserInteraction()) return
        val currentShow = _searchWindowInfo.value.show
        if (currentShow) {
            // Invoking the same shortcut again is an explicit dismissal. Restore the
            // application that owned focus when this search-window session opened.
            dismissSearchWindow()
        } else {
            saveCurrentActiveAppInfo()
            val state = appSize.getSearchWindowState(false)
            val monitorTopY = appSize.lastSearchUsableTopY
            val usableBounds = RealizedWindowBounds.fromRectangle(appSize.lastSearchUsableBounds)
            _realizedSearchBounds.value = null
            _searchWindowInfo.update { current ->
                current.copy(
                    show = true,
                    state = state,
                    trigger = windowTrigger,
                    presentationId = current.presentationId + 1L,
                    monitorTopY = monitorTopY,
                    monitorUsableBounds = usableBounds,
                )
            }
        }
    }

    fun showSearchWindow(windowTrigger: WindowTrigger) {
        if (!canHandleUserInteraction()) return
        val state = appSize.getSearchWindowState(false)
        val monitorTopY = appSize.lastSearchUsableTopY
        val usableBounds = RealizedWindowBounds.fromRectangle(appSize.lastSearchUsableBounds)
        _realizedSearchBounds.value = null
        _searchWindowInfo.update { current ->
            current.copy(
                show = true,
                state = state,
                trigger = windowTrigger,
                // A visible preview can be claimed without a false visibility frame, and a rapid
                // hide -> show pair can be conflated by StateFlow/Compose. Give every interactive
                // presentation its own identity so focus/session effects cannot reuse a retired
                // native generation merely because the final show/trigger values are unchanged.
                presentationId = current.presentationId + 1L,
                monitorTopY = monitorTopY,
                monitorUsableBounds = usableBounds,
            )
        }
    }

    fun showSearchWindowPreview() {
        if (!canHandleUserInteraction()) return
        val state = appSize.getSearchWindowState(false)
        val monitorTopY = appSize.lastSearchUsableTopY
        val usableBounds = RealizedWindowBounds.fromRectangle(appSize.lastSearchUsableBounds)
        _searchWindowInfo.update { current ->
            current.copy(
                show = true,
                state = state,
                trigger = if (current.show) current.trigger else WindowTrigger.PREVIEW,
                // Repeated preview refreshes must not replace an interactive session. A preview
                // opened from hidden state still gets an identity so its own lifecycle is isolated.
                presentationId =
                    if (current.show) {
                        current.presentationId
                    } else {
                        current.presentationId + 1L
                    },
                monitorTopY = monitorTopY,
                monitorUsableBounds = usableBounds,
            )
        }
    }

    fun refreshSearchWindowState() {
        val state = appSize.getSearchWindowState(false)
        val monitorTopY = appSize.lastSearchUsableTopY
        val usableBounds = RealizedWindowBounds.fromRectangle(appSize.lastSearchUsableBounds)
        _searchWindowInfo.update { current ->
            current.copy(
                state = state,
                monitorTopY = monitorTopY,
                monitorUsableBounds = usableBounds,
            )
        }
    }

    /**
     * Requests platform focus for the recall shelf and reports whether content
     * focus may be requested. macOS and Linux wait for native confirmation;
     * Windows also requires the native foreground and AWT keyboard owner to agree.
     */
    abstract suspend fun focusSearchWindow(windowTrigger: WindowTrigger): Boolean

    fun switchAlwaysOnTopMainWindow() {
        _alwaysOnTopMainWindow.value = !_alwaysOnTopMainWindow.value
    }

    abstract fun getCurrentActiveAppName(): String?

    abstract fun getRunningAppNames(): List<String>

    // Factories are called at action submission, before the UI queues work. Platforms may freeze
    // destination/presentation here without moving production or native IO to the event thread.
    open fun createMainPasteAction(preparePaste: suspend (PasteboardCommit) -> Boolean): suspend () -> Unit =
        {
            hideMainWindowAndPaste { preparePaste(PasteboardCommit.IMMEDIATE) }
        }

    open fun createSearchPasteAction(
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean,
    ): suspend () -> Unit = { hideSearchWindowAndPaste(size, preparePaste) }

    internal fun hideMainWindowIfPresentation(presentationId: Long) {
        var hidden = false
        _mainWindowInfo.update { current ->
            if (current.presentationId == presentationId) {
                hidden = true
                current.copy(show = false)
            } else {
                hidden = false
                current
            }
        }
        if (hidden) {
            val currentBubble = _bubbleWindowInfo.value
            if (currentBubble.show && !currentBubble.fromSearchWindow) {
                hideBubbleWindow()
            }
        }
    }

    abstract suspend fun hideMainWindowAndPaste(preparePaste: suspend () -> Boolean = { false })

    abstract suspend fun hideSearchWindowAndPaste(
        size: Int,
        preparePaste: suspend (Int, PasteboardCommit) -> Boolean = { _, _ -> false },
    )

    abstract fun getPrevAppName(): Flow<String?>

    protected open fun onMainComposeWindowChanged(window: ComposeWindow?) {}

    protected open fun onSearchComposeWindowChanged(window: ComposeWindow?) {}

    protected open fun onBubbleComposeWindowChanged(window: ComposeWindow?) {}
}

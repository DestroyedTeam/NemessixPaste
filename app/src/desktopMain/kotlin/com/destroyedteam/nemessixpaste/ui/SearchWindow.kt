package com.destroyedteam.nemessixpaste.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.LinuxAppWindowManager
import com.destroyedteam.nemessixpaste.app.MacAppWindowManager
import com.destroyedteam.nemessixpaste.app.MacWindowFocusGenerationSource
import com.destroyedteam.nemessixpaste.app.RealizedWindowBounds
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.paste.MacShelfPasteDecisionController
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.macos.MacAppUtils
import com.destroyedteam.nemessixpaste.platform.windows.applyWindowsDwmWindowChrome
import com.destroyedteam.nemessixpaste.ui.DesktopContext.SearchWindowContext
import com.destroyedteam.nemessixpaste.ui.model.FocusedElement
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchState
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.PasteSelectionViewModel
import com.destroyedteam.nemessixpaste.ui.model.SearchRequestFingerprint
import com.destroyedteam.nemessixpaste.ui.paste.side.LocalMacShelfPasteDecisionController
import com.destroyedteam.nemessixpaste.ui.paste.side.SidePastePreviewIdentity
import com.destroyedteam.nemessixpaste.ui.search.side.SearchNavigationDirection
import com.destroyedteam.nemessixpaste.ui.search.side.SearchShelfSessionState
import com.destroyedteam.nemessixpaste.ui.search.side.SideSearchWindowContent
import com.destroyedteam.nemessixpaste.ui.theme.DesktopReducedMotionDetector
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import com.destroyedteam.nemessixpaste.ui.theme.SearchShelfShapes
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.sun.jna.Pointer
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.awt.GraphicsDevice
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.geom.Path2D
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun SearchWindow(windowIcon: Painter?) {
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val pasteSearchViewModel = koinInject<PasteSearchViewModel>()
    val pasteSelectionViewModel = koinInject<PasteSelectionViewModel>()
    val platform = koinInject<Platform>()
    val reducedMotionDetector = koinInject<DesktopReducedMotionDetector>()
    val searchWindowInfo by appWindowManager.searchWindowInfo.collectAsState()
    val reducedMotion by reducedMotionDetector.reducedMotion.collectAsState()
    val inputSearch by pasteSearchViewModel.inputSearch.collectAsState()
    val searchBaseParams by pasteSearchViewModel.searchBaseParams.collectAsState()
    val searchState by pasteSearchViewModel.searchState.collectAsState()
    val resolvedRequestFingerprint by pasteSearchViewModel.resolvedRequestFingerprint.collectAsState()

    val isMac = remember { platform.isMacos() }
    val isWindows = remember { platform.isWindows() }
    val isLinux = remember { platform.isLinux() }
    val macPasteDecisionController = if (isMac) koinInject<MacShelfPasteDecisionController>() else null
    val isCurrentThemeDark = LocalThemeState.current.isCurrentThemeDark
    val macAppWindowManager =
        remember(isMac, appWindowManager) {
            if (isMac) appWindowManager as? MacAppWindowManager else null
        }
    val linuxAppWindowManager =
        remember(isLinux, appWindowManager) {
            if (isLinux) appWindowManager as? LinuxAppWindowManager else null
        }
    val latestSearchWindowInfo by rememberUpdatedState(searchWindowInfo)

    val windowState =
        remember {
            WindowState(
                placement = searchWindowInfo.state.placement,
                position = searchWindowInfo.state.position,
                size = searchWindowInfo.state.size,
            )
        }

    val logger = remember { KotlinLogging.logger("SearchWindow") }
    val scope = rememberCoroutineScope()
    val searchShelfSessionState = remember { SearchShelfSessionState() }
    val openSessionId =
        remember(
            searchWindowInfo.show,
            searchWindowInfo.trigger,
            searchWindowInfo.presentationId,
        ) {
            searchShelfSessionState.reserveSession(
                interactive = searchWindowInfo.show && searchWindowInfo.trigger != WindowTrigger.PREVIEW,
            )
        }
    // Swift keeps a process-wide monotonic tombstone. Keep its generation independent from the
    // composable-local selection session, which may restart if this composition is recreated.
    val macFocusGeneration =
        remember(isMac, openSessionId, searchWindowInfo.presentationId) {
            reserveMacSearchFocusGeneration(isMac, openSessionId)
        }
    val activeMacFocusGeneration = remember { AtomicLong(0L) }
    val focusLossStartupGate = remember { SearchFocusLossStartupGate() }
    // Reserving an id is harmless during speculative composition. Only a successfully committed
    // composition may replace the active input session and disarm its gate.
    SideEffect {
        searchShelfSessionState.commitSession(openSessionId)
    }
    DisposableEffect(
        macAppWindowManager,
        macFocusGeneration,
        openSessionId,
        searchWindowInfo.show,
        searchWindowInfo.presentationId,
    ) {
        // Arm before any suspending activation/focus work. An A restore already executing on
        // AppKit main can transiently take focus while B is becoming visible; that callback must
        // not close B before B's own main-queue focus request gets its turn.
        if (searchWindowInfo.show && openSessionId > 0L) {
            focusLossStartupGate.arm(openSessionId)
            if (macFocusGeneration > 0L) activeMacFocusGeneration.set(macFocusGeneration)
        }
        onDispose {
            focusLossStartupGate.disarm(openSessionId)
            if (macFocusGeneration > 0L) {
                macAppWindowManager?.cancelSearchWindowFocusSession(macFocusGeneration)
                activeMacFocusGeneration.compareAndSet(macFocusGeneration, 0L)
            }
        }
    }
    val navigationReplayQueue = remember { SearchNavigationReplayQueue() }
    val requestFingerprint =
        remember(inputSearch, searchBaseParams) {
            pasteSearchViewModel.currentRequestFingerprint()
        }

    if (macPasteDecisionController != null) {
        val decisionEntries by pasteSearchViewModel.searchResults.collectAsState()
        val decisionSelection by pasteSelectionViewModel.selectedIndexes.collectAsState()
        LaunchedEffect(
            SidePastePreviewIdentity(decisionEntries),
            decisionSelection,
            requestFingerprint,
            searchWindowInfo.show,
            searchWindowInfo.presentationId,
            macFocusGeneration,
        ) { macPasteDecisionController.revalidate() }
    }

    // Prime this while the search window is hidden, then refresh whenever its visibility
    // changes so a system accessibility change is applied by the next interactive frame.
    LaunchedEffect(searchWindowInfo.show, searchWindowInfo.presentationId) {
        reducedMotionDetector.refresh()
    }

    // Apply the effective window state synchronously during composition.
    // The Window composable must see the active display's bottom-aligned position on the
    // same frame where visible becomes true, preventing the flash when macOS recreates
    // the native window after reclaiming it during long background periods. Hiding is
    // handled by visible=false instead of translating the root below the screen.
    // Similar to the theme flash fix (9086f28): compute effective state before rendering.
    remember(searchWindowInfo.state) {
        windowState.placement = searchWindowInfo.state.placement
        windowState.size = searchWindowInfo.state.size
        windowState.position = searchWindowInfo.state.position
    }

    fun requestPassiveSearchFocusLoss(
        expectedSessionId: Long,
        expectedGeneration: Long,
    ) {
        if (
            !searchShelfSessionState.isCurrent(expectedSessionId) ||
            !appWindowManager.getCurrentSearchWindowInfo().show ||
            appWindowManager.isBubbleWindowVisible() ||
            macPasteDecisionController?.hasOwnedPopupFocus(expectedGeneration) == true
        ) {
            return
        }
        if (macAppWindowManager != null && expectedGeneration > 0L) {
            // The short native tombstone must be visible before returning to AWT/main. Native
            // draining and the generation-owned final hide remain on the existing suspend path.
            if (macAppWindowManager.retireSearchWindowFocusSessionForPassiveLoss(expectedGeneration)) {
                scope.launch {
                    macAppWindowManager.finishPassiveSearchWindowFocusLoss(expectedGeneration)
                }
            }
        } else {
            appWindowManager.hideSearchWindow()
        }
    }

    LaunchedEffect(
        searchWindowInfo.show,
        searchWindowInfo.trigger,
        searchWindowInfo.presentationId,
        openSessionId,
        macFocusGeneration,
    ) {
        if (searchWindowInfo.show) {
            // Generation publication is a short lock-only native call. Any prior restore already
            // executing on AppKit main cannot hide this shelf; B's focus request is queued after it
            // and therefore wins without an activation-time barrier.
            val macActivationConfirmed =
                if (macAppWindowManager != null && macFocusGeneration > 0L) {
                    macAppWindowManager.activateSearchWindowFocusSession(macFocusGeneration).also { activated ->
                        if (activated) activeMacFocusGeneration.set(macFocusGeneration)
                    }
                } else {
                    true
                }
            searchShelfSessionState.recall(openSessionId)
            // Clear any prior query from the outer composition, which remains active while the
            // native Window content is hidden. The child show effect cannot reliably observe a
            // reopen and must not leave a stale query armed for a trailing IME edit.
            pasteSearchViewModel.resetSearch()
            if (searchWindowInfo.trigger != WindowTrigger.PREVIEW) {
                // Reset selection and scroll before an interactive window paints. Preview must
                // not mutate user state, and a user action can claim an already-visible preview.
                // Selection reset and focus must happen in the same turn. The scroll is a
                // non-blocking request applied by LazyListState on its next measure pass.
                pasteSelectionViewModel.resetToTop()
                val windowFocusConfirmed =
                    if (macActivationConfirmed) {
                        macAppWindowManager?.focusSearchWindowForSession(
                            windowTrigger = searchWindowInfo.trigger,
                            generation = macFocusGeneration,
                        ) ?: appWindowManager.focusSearchWindow(searchWindowInfo.trigger)
                    } else {
                        false
                    }
                if (windowFocusConfirmed && searchShelfSessionState.isCurrent(openSessionId)) {
                    // On macOS this is reached only after the owned NSWindow is showing and
                    // AppKit confirms it is key/active. Requesting Compose focus any earlier
                    // can be silently discarded during the visible=true peer transition.
                    pasteSelectionViewModel.requestPasteListFocus()
                } else if (searchShelfSessionState.isCurrent(openSessionId)) {
                    logger.warn { "Search window focus was not confirmed; input focus was deferred" }
                }
            }
            delay(1000.milliseconds)
            val deferredPassiveLoss = focusLossStartupGate.disarmAndConsumePassiveLoss(openSessionId)
            val currentWindowFocused =
                appWindowManager.searchComposeWindow?.isFocused == true ||
                    macPasteDecisionController?.hasOwnedPopupFocus(macFocusGeneration) == true
            if (
                deferredPassiveLoss &&
                shouldFinishDeferredSearchFocusLoss(
                    expectedSessionId = openSessionId,
                    currentSessionId = searchShelfSessionState.currentSessionId(),
                    expectedGeneration = macFocusGeneration,
                    activeGeneration = activeMacFocusGeneration.get(),
                    isWindowVisible = appWindowManager.getCurrentSearchWindowInfo().show,
                    isWindowFocused = currentWindowFocused,
                )
            ) {
                requestPassiveSearchFocusLoss(openSessionId, macFocusGeneration)
            }
        }
    }

    LaunchedEffect(openSessionId, requestFingerprint) {
        // A key event can observe the ViewModel's new fingerprint before collectAsState triggers
        // this effect. Do not let a stale effect reclaim the queue, and do not reset after that
        // key already isolated/applied the new request.
        val fingerprintIsCurrent =
            pasteSearchViewModel.currentRequestFingerprint() == requestFingerprint
        val newlyIsolated =
            fingerprintIsCurrent && navigationReplayQueue.isolate(openSessionId, requestFingerprint)
        if (newlyIsolated && searchShelfSessionState.isCurrent(openSessionId)) {
            pasteSelectionViewModel.resetToTop()
        }
    }

    LaunchedEffect(openSessionId, requestFingerprint, resolvedRequestFingerprint, searchState) {
        val replay =
            navigationReplayQueue.onReady(
                sessionId = openSessionId,
                requestedFingerprint = requestFingerprint,
                resolvedFingerprint = resolvedRequestFingerprint,
                searchState = searchState,
            )
        if (replay != null && searchShelfSessionState.isCurrent(openSessionId)) {
            pasteSelectionViewModel.applyReplay(replay)
        }
    }

    Window(
        onCloseRequest = {
            // Cmd+W / a native close request is an explicit dismissal. Do not use this
            // path for WindowLostFocus below: a user who clicked another app already chose
            // the next focus owner and must not be pulled back to the originally captured app.
            // The suspend dismissal path first waits for the native generation gate, then queues
            // focus restoration. Do not pre-cancel only the Kotlin session here or it would lose
            // the generation needed to enforce that ordering.
            scope.launch { appWindowManager.dismissSearchWindow() }
        },
        visible = searchWindowInfo.show,
        state = windowState,
        title = appWindowManager.searchWindowTitle,
        icon = windowIcon,
        alwaysOnTop = true,
        undecorated = true,
        // macOS needs alpha for AppKit NSVisualEffectView; Linux uses alpha for top-rounded
        // shelf corners. Windows stays opaque and uses native DWM rounded corners (DWMWCP_ROUND),
        // because WS_EX_LAYERED transparent ComposeWindows render completely invisible on Skiko
        // OpenGL/software fallback on Windows.
        transparent = !isWindows,
        resizable = false,
        // During an appearance preview the window must not steal focus from the
        // settings window (AWT setVisible would otherwise auto-request focus)
        focusable = searchWindowInfo.trigger != WindowTrigger.PREVIEW,
    ) {
        if (isMac) {
            MacNativeShelfMaterialEffect(
                window = this.window,
                isDark = isCurrentThemeDark,
                refreshKey = searchWindowInfo.show,
            )
        } else {
            NonMacShelfWindowShapeEffect(
                window = this.window,
                isWindows = isWindows,
                isDark = isCurrentThemeDark,
                refreshKey = searchWindowInfo.show,
            )
        }

        DisposableEffect(Unit) {
            appWindowManager.searchComposeWindow = window

            fun syncRealizedSearchBounds(enforceLinuxClamp: Boolean) {
                val info = latestSearchWindowInfo
                if (!info.show || !window.isShowing) return
                val realized =
                    if (enforceLinuxClamp && linuxAppWindowManager != null) {
                        val targetRect =
                            Rectangle(
                                info.state.position.x.value
                                    .toInt(),
                                info.state.position.y.value
                                    .toInt(),
                                info.state.size.width.value
                                    .toInt(),
                                info.state.size.height.value
                                    .toInt(),
                            )
                        linuxAppWindowManager.enforceWindowBoundsInUsableArea(
                            window = window,
                            target = targetRect,
                            usable = info.monitorUsableBounds?.toRectangle(),
                            label = "SearchWindow",
                        )
                    } else {
                        RealizedWindowBounds.fromRectangle(window.bounds)
                    }
                if (realized != null) {
                    appWindowManager.updateRealizedSearchBounds(realized)
                }
            }

            val componentListener =
                object : ComponentAdapter() {
                    override fun componentShown(e: ComponentEvent?) {
                        syncRealizedSearchBounds(enforceLinuxClamp = isLinux)
                    }

                    override fun componentMoved(e: ComponentEvent?) {
                        syncRealizedSearchBounds(enforceLinuxClamp = false)
                    }

                    override fun componentResized(e: ComponentEvent?) {
                        syncRealizedSearchBounds(enforceLinuxClamp = false)
                    }
                }

            val windowListener =
                object : WindowAdapter() {
                    override fun windowGainedFocus(e: WindowEvent) {
                        logger.info { "Search window gained focus" }
                        val focusedSessionId = searchShelfSessionState.currentSessionId()
                        macAppWindowManager?.signalSearchWindowFocused(activeMacFocusGeneration.get())
                        searchShelfSessionState.recall(focusedSessionId)
                        pasteSelectionViewModel.requestPasteListFocus()
                    }

                    override fun windowLostFocus(e: WindowEvent) {
                        val lostSessionId = searchShelfSessionState.currentSessionId()
                        val lostGeneration = activeMacFocusGeneration.get()
                        if (macPasteDecisionController?.keepOwnedPopupFocus(
                                lostGeneration,
                                window,
                                e.oppositeWindow,
                                onExternalLoss = { requestPassiveSearchFocusLoss(lostSessionId, lostGeneration) },
                            ) == true
                        ) {
                            return
                        }
                        if (focusLossStartupGate.deferPassiveLoss(lostSessionId)) {
                            logger.info { "Deferred focus loss during startup grace period" }
                            return
                        }

                        logger.info { "Search window lost focus" }
                        requestPassiveSearchFocusLoss(
                            expectedSessionId = lostSessionId,
                            expectedGeneration = activeMacFocusGeneration.get(),
                        )
                    }
                }

            window.addComponentListener(componentListener)
            window.addWindowFocusListener(windowListener)

            onDispose {
                window.removeComponentListener(componentListener)
                window.removeWindowFocusListener(windowListener)
                appWindowManager.searchComposeWindow = null
            }
        }

        LaunchedEffect(
            window,
            searchWindowInfo.show,
            searchWindowInfo.presentationId,
            searchWindowInfo.state,
            searchWindowInfo.monitorUsableBounds,
        ) {
            if (!searchWindowInfo.show) return@LaunchedEffect
            snapshotFlow { window.isDisplayable }.first { it }
            val targetRect =
                Rectangle(
                    searchWindowInfo.state.position.x.value
                        .toInt(),
                    searchWindowInfo.state.position.y.value
                        .toInt(),
                    searchWindowInfo.state.size.width.value
                        .toInt(),
                    searchWindowInfo.state.size.height.value
                        .toInt(),
                )
            val usableRect = searchWindowInfo.monitorUsableBounds?.toRectangle()
            val verifyAndPublish = {
                val realized =
                    if (isLinux && linuxAppWindowManager != null) {
                        linuxAppWindowManager.enforceWindowBoundsInUsableArea(
                            window = window,
                            target = targetRect,
                            usable = usableRect,
                            label = "SearchWindow",
                        )
                    } else {
                        RealizedWindowBounds.fromRectangle(window.bounds)
                    }
                if (realized != null) {
                    appWindowManager.updateRealizedSearchBounds(realized)
                }
            }
            verifyAndPublish()
            if (isLinux) {
                delay(60.milliseconds)
                if (latestSearchWindowInfo.show && window.isShowing) {
                    verifyAndPublish()
                }
            }
        }

        SearchWindowContext(searchWindowInfo) {
            CompositionLocalProvider(
                LocalSearchShelfReducedMotion provides reducedMotion,
                LocalMacShelfPasteDecisionController provides macPasteDecisionController,
            ) {
                SideSearchWindowContent(
                    sessionState = searchShelfSessionState,
                    openSessionId = openSessionId,
                    onDismiss = appWindowManager::dismissSearchWindow,
                    onHistoryNavigation = { direction ->
                        searchShelfSessionState.recall(openSessionId)
                        if (searchShelfSessionState.isCurrent(openSessionId)) {
                            navigationReplayQueue
                                .onNavigation(
                                    sessionId = openSessionId,
                                    requestedFingerprint = pasteSearchViewModel.currentRequestFingerprint(),
                                    resolvedFingerprint = pasteSearchViewModel.resolvedRequestFingerprint.value,
                                    searchState = pasteSearchViewModel.searchState.value,
                                    direction = direction,
                                )?.let(pasteSelectionViewModel::applyReplay)
                        }
                    },
                )
            }
        }
    }
}

/** PREVIEW reserves session zero, so it can never allocate or activate native focus ordering. */
internal fun reserveMacSearchFocusGeneration(
    isMac: Boolean,
    openSessionId: Long,
    nextGeneration: () -> Long = MacWindowFocusGenerationSource::next,
): Long = if (isMac && openSessionId > 0L) nextGeneration() else 0L

/**
 * Generation-safe startup grace for AWT focus callbacks. An old effect may dispose after a newer
 * recall has armed the gate, so only the owning session may disarm it.
 */
internal class SearchFocusLossStartupGate {
    private var session: Long = 0L
    private var pendingPassiveLossSession: Long = 0L

    @Synchronized
    fun arm(candidate: Long) {
        if (candidate <= 0L) return
        session = candidate
        pendingPassiveLossSession = 0L
    }

    @Synchronized
    fun disarm(candidate: Long): Boolean {
        if (candidate <= 0L || session != candidate) return false
        session = 0L
        if (pendingPassiveLossSession == candidate) pendingPassiveLossSession = 0L
        return true
    }

    /** Records a real loss instead of swallowing it while an older AppKit turn settles. */
    @Synchronized
    fun deferPassiveLoss(candidate: Long): Boolean {
        if (candidate <= 0L || session != candidate) return false
        pendingPassiveLossSession = candidate
        return true
    }

    /** Disarms only the owning session and atomically transfers its deferred-loss responsibility. */
    @Synchronized
    fun disarmAndConsumePassiveLoss(candidate: Long): Boolean {
        if (candidate <= 0L || session != candidate) return false
        session = 0L
        val pending = pendingPassiveLossSession == candidate
        pendingPassiveLossSession = 0L
        return pending
    }

    @Synchronized
    fun isArmed(candidate: Long): Boolean = candidate > 0L && session == candidate
}

internal fun shouldFinishDeferredSearchFocusLoss(
    expectedSessionId: Long,
    currentSessionId: Long,
    expectedGeneration: Long,
    activeGeneration: Long,
    isWindowVisible: Boolean,
    isWindowFocused: Boolean,
): Boolean =
    expectedSessionId > 0L &&
        expectedSessionId == currentSessionId &&
        expectedGeneration == activeGeneration &&
        isWindowVisible &&
        !isWindowFocused

internal data class SearchNavigationReplay(
    val resetToTop: Boolean,
    val directions: List<SearchNavigationDirection>,
)

internal class SearchNavigationReplayQueue(
    private val capacity: Int = 16,
) {
    private var sessionId: Long = 0
    private var fingerprint: SearchRequestFingerprint? = null
    private val pending = ArrayDeque<SearchNavigationDirection>()

    init {
        require(capacity > 0)
    }

    fun isolate(
        sessionId: Long,
        fingerprint: SearchRequestFingerprint,
    ): Boolean {
        if (this.sessionId == sessionId && this.fingerprint == fingerprint) return false
        pending.clear()
        this.sessionId = sessionId
        this.fingerprint = fingerprint
        return true
    }

    fun onNavigation(
        sessionId: Long,
        requestedFingerprint: SearchRequestFingerprint,
        resolvedFingerprint: SearchRequestFingerprint?,
        searchState: PasteSearchState,
        direction: SearchNavigationDirection,
    ): SearchNavigationReplay? {
        if (sessionId <= 0) return null
        val newlyIsolated = isolate(sessionId, requestedFingerprint)

        val resultMatchesRequest = resolvedFingerprint == requestedFingerprint
        if (
            resultMatchesRequest &&
            (searchState == PasteSearchState.READY || searchState == PasteSearchState.LOADING_MORE)
        ) {
            val queued = drain()
            return SearchNavigationReplay(
                // If the live key saw a new request before the Compose request effect, this is
                // the one owner of both the reset and navigation. The later effect observes the
                // established scope and must not move the selection back to zero.
                resetToTop = newlyIsolated || queued.isNotEmpty(),
                directions = queued + direction,
            )
        }

        if (searchState == PasteSearchState.SEARCHING || searchState == PasteSearchState.READY) {
            if (pending.size == capacity) pending.removeFirst()
            pending.addLast(direction)
        }
        return null
    }

    fun onReady(
        sessionId: Long,
        requestedFingerprint: SearchRequestFingerprint,
        resolvedFingerprint: SearchRequestFingerprint?,
        searchState: PasteSearchState,
    ): SearchNavigationReplay? {
        if (
            searchState != PasteSearchState.READY ||
            this.sessionId != sessionId ||
            this.fingerprint != requestedFingerprint ||
            resolvedFingerprint != requestedFingerprint ||
            pending.isEmpty()
        ) {
            return null
        }
        return SearchNavigationReplay(resetToTop = true, directions = drain())
    }

    internal fun pendingCount(): Int = pending.size

    private fun drain(): List<SearchNavigationDirection> =
        buildList(pending.size) {
            while (pending.isNotEmpty()) add(pending.removeFirst())
        }
}

private fun PasteSelectionViewModel.applyNavigation(direction: SearchNavigationDirection) {
    when (direction) {
        SearchNavigationDirection.PREVIOUS -> selectPrev()
        SearchNavigationDirection.NEXT -> selectNext()
    }
}

internal fun shouldRequestPasteListFocusOnNavigation(
    currentFocusedElement: FocusedElement,
    hasDirections: Boolean,
): Boolean = hasDirections && currentFocusedElement != FocusedElement.PASTE_LIST

private fun PasteSelectionViewModel.applyReplay(replay: SearchNavigationReplay) {
    if (replay.resetToTop) resetToTop()
    replay.directions.forEach(::applyNavigation)
    if (shouldRequestPasteListFocusOnNavigation(focusedElement.value, replay.directions.isNotEmpty())) {
        requestPasteListFocus()
    }
}

@Composable
fun MacNativeShelfMaterialEffect(
    window: ComposeWindow,
    isDark: Boolean,
    refreshKey: Boolean,
) {
    LaunchedEffect(window, isDark, refreshKey) {
        snapshotFlow { window.isDisplayable }
            .first { it }

        window.background = java.awt.Color(0, 0, 0, 0)
        // ComposeWindow/AWT peer state is read only on the composition/EDT context. The detached
        // IO work receives an immutable native-handle value and never dereferences the AWT window.
        val windowHandle = window.windowHandle
        if (windowHandle == 0L) return@LaunchedEffect

        // Material installation is deliberately detached from first-input focus. Native returns
        // after queueing AppKit work; neither Compose input nor the AWT event thread waits for it.
        withContext(ioDispatcher) {
            runCatching {
                val pointer = Pointer(windowHandle)
                MacAppUtils.setWindowLevelPopUpMenu(pointer)
                MacAppUtils.applyNativeShelfMaterial(pointer, isDark)
            }
        }
    }
}

/**
 * Ensures Windows and Linux recall shelves preserve platform-adapted top rounded corners instead
 * of rendering inside an opaque square AWT frame. Uses transparent compositing + Windows DWM
 * rounded-corner preference where supported, and falls back to an explicit AWT window shape on
 * non-composited X11/RDP sessions.
 */
@Composable
private fun NonMacShelfWindowShapeEffect(
    window: ComposeWindow,
    isWindows: Boolean,
    isDark: Boolean,
    refreshKey: Boolean,
) {
    val target = if (isWindows) "windows" else "linux-generic"
    val topRadiusDp = SearchShelfShapes.windowCornerRadius(target).value.toDouble()

    LaunchedEffect(window, isWindows, isDark, refreshKey) {
        snapshotFlow { window.isDisplayable }
            .first { it }
        if (isWindows) {
            applyWindowsDwmWindowChrome(window, isDark = isDark)
            return@LaunchedEffect
        }
        val device =
            runCatching {
                window.graphicsConfiguration?.device
                    ?: GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice
            }.getOrNull()
        val supportsTranslucent =
            device?.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT) == true
        if (supportsTranslucent) {
            runCatching { window.background = java.awt.Color(0, 0, 0, 0) }
        }
        if (!supportsTranslucent &&
            device?.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSPARENT) == true
        ) {
            applyTopRoundedWindowShape(window, topRadiusDp)
        }
    }

    if (!isWindows) {
        DisposableEffect(window) {
            val listener =
                object : ComponentAdapter() {
                    override fun componentResized(e: ComponentEvent?) {
                        val device = window.graphicsConfiguration?.device ?: return
                        val supportsTranslucent =
                            device.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT)
                        if (!supportsTranslucent &&
                            device.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSPARENT)
                        ) {
                            applyTopRoundedWindowShape(window, topRadiusDp)
                        }
                    }
                }
            window.addComponentListener(listener)
            onDispose { window.removeComponentListener(listener) }
        }
    }
}

private fun applyTopRoundedWindowShape(
    window: java.awt.Window,
    topRadius: Double,
) {
    val width = window.width.toDouble()
    val height = window.height.toDouble()
    if (width <= 0.0 || height <= 0.0) return
    val r = minOf(topRadius, width / 2.0, height)
    val path =
        Path2D.Double().apply {
            moveTo(0.0, height)
            lineTo(0.0, r)
            quadTo(0.0, 0.0, r, 0.0)
            lineTo(width - r, 0.0)
            quadTo(width, 0.0, width, r)
            lineTo(width, height)
            closePath()
        }
    runCatching { window.shape = path }
}

/** Bubble-window compatibility: it needs popup level only and never installs the shelf material. */
@Composable
fun MacAcrylicEffect(
    window: ComposeWindow,
    refreshKey: Any = Unit,
) {
    LaunchedEffect(window, refreshKey) {
        snapshotFlow { window.isDisplayable }
            .first { it }
        val windowHandle = window.windowHandle
        if (windowHandle == 0L) return@LaunchedEffect
        withContext(ioDispatcher) {
            runCatching {
                MacAppUtils.setWindowLevelPopUpMenu(Pointer(windowHandle))
            }
        }
    }
}

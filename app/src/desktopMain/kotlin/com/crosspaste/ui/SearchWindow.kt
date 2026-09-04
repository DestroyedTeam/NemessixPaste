package com.crosspaste.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import com.crosspaste.app.DesktopAppWindowManager
import com.crosspaste.app.MacAppWindowManager
import com.crosspaste.app.MacWindowFocusGenerationSource
import com.crosspaste.app.WindowTrigger
import com.crosspaste.platform.Platform
import com.crosspaste.platform.macos.MacAppUtils
import com.crosspaste.ui.DesktopContext.SearchWindowContext
import com.crosspaste.ui.model.PasteSearchState
import com.crosspaste.ui.model.PasteSearchViewModel
import com.crosspaste.ui.model.PasteSelectionViewModel
import com.crosspaste.ui.model.SearchRequestFingerprint
import com.crosspaste.ui.search.side.SearchNavigationDirection
import com.crosspaste.ui.search.side.SearchShelfSessionState
import com.crosspaste.ui.search.side.SideSearchWindowContent
import com.crosspaste.ui.theme.DesktopReducedMotionDetector
import com.crosspaste.ui.theme.LocalSearchShelfReducedMotion
import com.crosspaste.utils.cpuDispatcher
import com.sun.jna.Pointer
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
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
    val macAppWindowManager =
        remember(isMac, appWindowManager) {
            if (isMac) appWindowManager as? MacAppWindowManager else null
        }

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
        remember(searchWindowInfo.show, searchWindowInfo.trigger) {
            searchShelfSessionState.reserveSession(
                interactive = searchWindowInfo.show && searchWindowInfo.trigger != WindowTrigger.PREVIEW,
            )
        }
    // Swift keeps a process-wide monotonic tombstone. Keep its generation independent from the
    // composable-local selection session, which may restart if this composition is recreated.
    val macFocusGeneration =
        remember(isMac, openSessionId) {
            reserveMacSearchFocusGeneration(isMac, openSessionId)
        }
    val activeMacFocusGeneration = remember { AtomicLong(0L) }
    val focusLossStartupGate = remember { SearchFocusLossStartupGate() }
    // Reserving an id is harmless during speculative composition. Only a successfully committed
    // composition may replace the active input session and disarm its gate.
    SideEffect {
        searchShelfSessionState.commitSession(openSessionId)
    }
    DisposableEffect(macAppWindowManager, macFocusGeneration, openSessionId, searchWindowInfo.show) {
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

    // Prime this while the search window is hidden, then refresh whenever its visibility
    // changes so a system accessibility change is applied by the next interactive frame.
    LaunchedEffect(searchWindowInfo.show) {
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

    LaunchedEffect(searchWindowInfo.show, searchWindowInfo.trigger, openSessionId, macFocusGeneration) {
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
                    pasteSelectionViewModel.requestSearchInputFocus()
                } else if (searchShelfSessionState.isCurrent(openSessionId)) {
                    logger.warn { "Search window focus was not confirmed; input focus was deferred" }
                }
            }
            delay(1000.milliseconds)
            focusLossStartupGate.disarm(openSessionId)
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
        // Direction A is an opaque, edge-to-edge shelf on every desktop platform.
        // Platform acrylic/backdrop would be hidden by its semantic surface anyway and
        // can introduce theme-dependent contrast, so only the macOS popup window level
        // behavior is retained below.
        transparent = false,
        resizable = false,
        // During an appearance preview the window must not steal focus from the
        // settings window (AWT setVisible would otherwise auto-request focus)
        focusable = searchWindowInfo.trigger != WindowTrigger.PREVIEW,
    ) {
        if (isMac) {
            MacAcrylicEffect(window = this.window)
        }

        DisposableEffect(Unit) {
            appWindowManager.searchComposeWindow = window

            val windowListener =
                object : WindowAdapter() {
                    override fun windowGainedFocus(e: WindowEvent) {
                        logger.info { "Search window gained focus" }
                        val focusedSessionId = searchShelfSessionState.currentSessionId()
                        macAppWindowManager?.signalSearchWindowFocused(activeMacFocusGeneration.get())
                        searchShelfSessionState.recall(focusedSessionId)
                        pasteSelectionViewModel.requestSearchInputFocus()
                    }

                    override fun windowLostFocus(e: WindowEvent) {
                        if (focusLossStartupGate.isArmed(searchShelfSessionState.currentSessionId())) {
                            logger.info { "Ignored focus loss during startup grace period" }
                            return
                        }

                        logger.info { "Search window lost focus" }
                        if (!appWindowManager.isBubbleWindowVisible()) {
                            val lostGeneration = activeMacFocusGeneration.get()
                            if (macAppWindowManager != null && lostGeneration > 0L) {
                                // The short native tombstone must be visible before this AWT
                                // callback returns. Drain the AppKit queue off EDT, then hide only
                                // if this generation still owns the shelf. Passive loss never
                                // activates the app captured when the shelf opened.
                                macAppWindowManager.retireSearchWindowFocusSessionForPassiveLoss(
                                    lostGeneration,
                                )
                                scope.launch {
                                    macAppWindowManager.finishPassiveSearchWindowFocusLoss(
                                        lostGeneration,
                                    )
                                }
                            } else {
                                appWindowManager.hideSearchWindow()
                            }
                        }
                    }
                }

            window.addWindowFocusListener(windowListener)

            onDispose {
                window.removeWindowFocusListener(windowListener)
                appWindowManager.searchComposeWindow = null
            }
        }

        SearchWindowContext(searchWindowInfo) {
            CompositionLocalProvider(LocalSearchShelfReducedMotion provides reducedMotion) {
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
    private val session = AtomicLong(0L)

    fun arm(candidate: Long) {
        if (candidate > 0L) session.set(candidate)
    }

    fun disarm(candidate: Long): Boolean = candidate > 0L && session.compareAndSet(candidate, 0L)

    fun isArmed(candidate: Long): Boolean = candidate > 0L && session.get() == candidate
}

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

private fun PasteSelectionViewModel.applyReplay(replay: SearchNavigationReplay) {
    if (replay.resetToTop) resetToTop()
    replay.directions.forEach(::applyNavigation)
}

@Composable
fun MacAcrylicEffect(
    window: ComposeWindow,
    isDark: Boolean? = null,
) {
    LaunchedEffect(window, isDark) {
        snapshotFlow { window.isDisplayable }
            .first { it }

        if (isDark != null) {
            window.background = java.awt.Color(0, 0, 0, 0)
        }

        withContext(cpuDispatcher) {
            runCatching {
                val pointer = Pointer(window.windowHandle)
                MacAppUtils.setWindowLevelPopUpMenu(pointer)
                if (isDark != null) {
                    MacAppUtils.applyAcrylicBackground(pointer, isDark)
                }
            }
        }
    }
}

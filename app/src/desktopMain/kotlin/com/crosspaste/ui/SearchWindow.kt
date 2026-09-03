package com.crosspaste.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowState
import com.crosspaste.app.DesktopAppWindowManager
import com.crosspaste.app.WindowTrigger
import com.crosspaste.platform.Platform
import com.crosspaste.platform.macos.MacAppUtils
import com.crosspaste.ui.DesktopContext.SearchWindowContext
import com.crosspaste.ui.model.PasteSelectionViewModel
import com.crosspaste.ui.search.side.SideSearchWindowContent
import com.crosspaste.ui.theme.DesktopReducedMotionDetector
import com.crosspaste.ui.theme.LocalSearchShelfReducedMotion
import com.crosspaste.utils.cpuDispatcher
import com.sun.jna.Pointer
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun SearchWindow(windowIcon: Painter?) {
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val pasteSelectionViewModel = koinInject<PasteSelectionViewModel>()
    val platform = koinInject<Platform>()
    val reducedMotionDetector = koinInject<DesktopReducedMotionDetector>()
    val searchWindowInfo by appWindowManager.searchWindowInfo.collectAsState()
    val reducedMotion by reducedMotionDetector.reducedMotion.collectAsState()

    val isMac = remember { platform.isMacos() }

    val windowState =
        remember {
            WindowState(
                placement = searchWindowInfo.state.placement,
                position = searchWindowInfo.state.position,
                size = searchWindowInfo.state.size,
            )
        }

    val logger = remember { KotlinLogging.logger("SearchWindow") }

    // AtomicBoolean instead of mutableStateOf: this flag is read from the AWT EDT thread
    // in the WindowAdapter callback, so it needs thread-safe access rather than Compose snapshot state.
    // Note: kotlinx.atomicfu.atomic() cannot be used here because the atomicfu compiler plugin
    // only supports class property initializers, not local variables inside functions.
    val ignoreFocusLoss = remember { AtomicBoolean(true) }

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

    LaunchedEffect(searchWindowInfo.show, searchWindowInfo.trigger) {
        if (searchWindowInfo.show) {
            ignoreFocusLoss.set(true)
            if (searchWindowInfo.trigger != WindowTrigger.PREVIEW) {
                // Reset selection and scroll before an interactive window paints. Preview must
                // not mutate user state, and a user action can claim an already-visible preview.
                // Selection reset and focus must happen in the same turn. The scroll is a
                // non-blocking request applied by LazyListState on its next measure pass.
                pasteSelectionViewModel.resetToTop()
                val windowFocusConfirmed = appWindowManager.focusSearchWindow(searchWindowInfo.trigger)
                if (windowFocusConfirmed) {
                    // On macOS this is reached only after the owned NSWindow is showing and
                    // AppKit confirms it is key/active. Requesting Compose focus any earlier
                    // can be silently discarded during the visible=true peer transition.
                    pasteSelectionViewModel.requestSearchInputFocus()
                } else {
                    logger.warn { "Search window focus was not confirmed; input focus was deferred" }
                }
            }
            delay(1000.milliseconds)
        }
        ignoreFocusLoss.set(false)
    }

    Window(
        onCloseRequest = {
            appWindowManager.hideSearchWindow()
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
                        pasteSelectionViewModel.requestSearchInputFocus()
                    }

                    override fun windowLostFocus(e: WindowEvent) {
                        if (ignoreFocusLoss.get()) {
                            logger.info { "Ignored focus loss during startup grace period" }
                            return
                        }

                        logger.info { "Search window lost focus" }
                        if (!appWindowManager.isBubbleWindowVisible()) {
                            appWindowManager.hideSearchWindow()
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
                SideSearchWindowContent()
            }
        }
    }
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

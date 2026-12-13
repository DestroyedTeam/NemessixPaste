package com.destroyedteam.nemessixpaste.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Auto_awesome
import com.composables.icons.materialsymbols.rounded.Close
import com.composables.icons.materialsymbols.rounded.Edit
import com.composables.icons.materialsymbols.rounded.Settings
import com.composables.icons.materialsymbols.rounded.Stacks
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.BubbleWindowTab
import com.destroyedteam.nemessixpaste.app.LinuxAppWindowManager
import com.destroyedteam.nemessixpaste.app.RealizedWindowBounds
import com.destroyedteam.nemessixpaste.app.windowsRecallContentFocusTarget
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.platform.windows.WindowsFocusUtils
import com.destroyedteam.nemessixpaste.platform.windows.applyWindowsBubbleNoActivate
import com.destroyedteam.nemessixpaste.platform.windows.applyWindowsDwmWindowChrome
import com.destroyedteam.nemessixpaste.ui.DesktopContext.BubbleWindowContext
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.createPasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.edit.PasteHtmlEditContentView
import com.destroyedteam.nemessixpaste.ui.paste.edit.PasteTextEditContentView
import com.destroyedteam.nemessixpaste.ui.paste.inspector.BigBangContentView
import com.destroyedteam.nemessixpaste.ui.paste.inspector.BigBangOptionsMenu
import com.destroyedteam.nemessixpaste.ui.paste.inspector.BigBangOptionsState
import com.destroyedteam.nemessixpaste.ui.paste.inspector.InspectorAnalysisCache
import com.destroyedteam.nemessixpaste.ui.paste.inspector.SubItemInspectorView
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.DesktopReducedMotionDetector
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.utils.getPlatformUtils
import com.sun.jna.Native
import com.sun.jna.platform.win32.WinDef
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.koin.compose.koinInject
import java.awt.GraphicsDevice
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.geom.RoundRectangle2D
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

private val AppleFluidOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val BUBBLE_EDGE_MARGIN = 16.dp
private val BUBBLE_VERTICAL_GAP = 10.dp
private val BUBBLE_TOP_MARGIN = 8.dp
private val BUBBLE_BEACON_WIDTH = 40.dp
private val BUBBLE_BEACON_HEIGHT = 4.dp
internal val BUBBLE_DEFAULT_WIDTH = 576.dp
internal val BUBBLE_DEFAULT_HEIGHT = 368.dp
internal val BUBBLE_MIN_WIDTH = 360.dp
internal val BUBBLE_MIN_HEIGHT = 240.dp

/**
 * Stationary bottom-center screen geometry for the floating [BubbleWindow] inspector.
 *
 * All dimensions depend solely on the hosting display and `SearchWindow` geometry so switching
 * cards, changing tabs, or scrolling the shelf never resizes or shifts the native window.
 */
internal data class BubbleAnchorLayout(
    val bubbleX: Dp,
    val bubbleY: Dp,
    val bubbleWidth: Dp,
    val bubbleHeight: Dp,
    val beaconFraction: Float,
)

/**
 * Computes fixed, display-fitted dimensions for [BubbleWindow] based solely on the hosting
 * display and `SearchWindow` bounds.
 *
 * - Standard displays use the exact `576×368dp` design frame.
 * - Narrow displays (`searchWindowWidth < 608dp`, i.e., `576dp + 2 * 16dp` margins) shrink
 *   horizontally so the bubble stays centered inside `SearchWindow` with zero right-edge overflow.
 * - Short or high-DPI displays clamp height to the usable band above `SearchWindow` so the
 *   bubble never overlaps the search bar or extends above [monitorTopY].
 */
internal fun resolveEffectiveSearchAnchorFrame(
    plannedState: WindowState,
    realizedSearchBounds: RealizedWindowBounds?,
    monitorUsableBounds: RealizedWindowBounds?,
): RealizedWindowBounds {
    val planned =
        RealizedWindowBounds(
            x = plannedState.position.x,
            y = plannedState.position.y,
            width = plannedState.size.width,
            height = plannedState.size.height,
        )
    val usable = monitorUsableBounds?.takeIf { it.isValid }
    val candidate =
        if (realizedSearchBounds != null && realizedSearchBounds.isValid) {
            if (usable == null || (realizedSearchBounds.y < usable.bottom && realizedSearchBounds.bottom > usable.y)) {
                realizedSearchBounds
            } else {
                planned
            }
        } else {
            planned
        }
    if (usable == null) return candidate
    val clampedWidth = candidate.width.coerceIn(1.dp, usable.width)
    val clampedHeight = candidate.height.coerceIn(1.dp, usable.height)
    val minX = usable.x
    val maxX = (usable.right - clampedWidth).coerceAtLeast(minX)
    val minY = usable.y
    val maxY = (usable.bottom - clampedHeight).coerceAtLeast(minY)
    return RealizedWindowBounds(
        x = candidate.x.coerceIn(minX, maxX),
        y = candidate.y.coerceIn(minY, maxY),
        width = clampedWidth,
        height = clampedHeight,
    )
}

internal fun computeBubbleWindowSize(
    searchWindowWidth: Dp = 1440.dp,
    searchWindowY: Dp = 820.dp,
    monitorTopY: Dp = 0.dp,
    monitorBottomY: Dp? = null,
    desiredWidth: Dp = BUBBLE_DEFAULT_WIDTH,
    desiredHeight: Dp = BUBBLE_DEFAULT_HEIGHT,
    edgeMargin: Dp = BUBBLE_EDGE_MARGIN,
    verticalGap: Dp = BUBBLE_VERTICAL_GAP,
    topMargin: Dp = BUBBLE_TOP_MARGIN,
): DpSize {
    val maxUsableWidth =
        if (searchWindowWidth > 0.dp) {
            (searchWindowWidth - edgeMargin * 2).coerceAtLeast(minOf(BUBBLE_MIN_WIDTH, searchWindowWidth))
        } else {
            desiredWidth
        }
    val width = minOf(desiredWidth, maxUsableWidth).coerceAtLeast(1.dp)

    val anchorBottomLimit =
        if (monitorBottomY != null && monitorBottomY > monitorTopY) {
            minOf(searchWindowY, monitorBottomY)
        } else {
            searchWindowY
        }
    val availableAboveShelf = anchorBottomLimit - monitorTopY - verticalGap - topMargin
    val height =
        if (anchorBottomLimit > monitorTopY + verticalGap) {
            val hardCap = (anchorBottomLimit - monitorTopY - verticalGap).coerceAtLeast(1.dp)
            val targetCap = availableAboveShelf.coerceAtLeast(minOf(BUBBLE_MIN_HEIGHT, hardCap))
            minOf(desiredHeight, targetCap, hardCap).coerceAtLeast(1.dp)
        } else if (monitorBottomY != null && monitorBottomY > monitorTopY) {
            minOf(desiredHeight, (monitorBottomY - monitorTopY).coerceAtLeast(1.dp)).coerceAtLeast(1.dp)
        } else {
            desiredHeight.coerceAtLeast(1.dp)
        }

    return DpSize(width = width, height = height)
}

/**
 * Computes the stationary bottom-center screen frame of [BubbleWindow] cleanly above
 * `SearchWindow`. Keeping `bubbleX` horizontally centered on `SearchWindow`, `beaconFraction`
 * fixed at `0.5f`, and dimensions clamped once to the monitor's usable bounds ensures arrow-key
 * navigation, mouse scrolling, and card/tab switches never cause the floating inspector window
 * to shift, resize, overflow, or jump across stacked monitors.
 */
internal fun computeBubbleAnchorLayout(
    searchWindowX: Dp,
    searchWindowY: Dp,
    searchWindowWidth: Dp,
    monitorTopY: Dp = 0.dp,
    monitorBottomY: Dp? = null,
    bubbleWidth: Dp = BUBBLE_DEFAULT_WIDTH,
    bubbleHeight: Dp = BUBBLE_DEFAULT_HEIGHT,
    edgeMargin: Dp = BUBBLE_EDGE_MARGIN,
    verticalGap: Dp = BUBBLE_VERTICAL_GAP,
    topMargin: Dp = BUBBLE_TOP_MARGIN,
): BubbleAnchorLayout {
    val fittedSize =
        computeBubbleWindowSize(
            searchWindowWidth = searchWindowWidth,
            searchWindowY = searchWindowY,
            monitorTopY = monitorTopY,
            monitorBottomY = monitorBottomY,
            desiredWidth = bubbleWidth,
            desiredHeight = bubbleHeight,
            edgeMargin = edgeMargin,
            verticalGap = verticalGap,
            topMargin = topMargin,
        )
    val effectiveWidth = fittedSize.width
    val effectiveHeight = fittedSize.height

    val minX =
        if (searchWindowWidth >= effectiveWidth + edgeMargin * 2) {
            searchWindowX + edgeMargin
        } else {
            searchWindowX
        }
    val maxX =
        if (searchWindowWidth >= effectiveWidth + edgeMargin * 2) {
            searchWindowX + searchWindowWidth - effectiveWidth - edgeMargin
        } else {
            (searchWindowX + searchWindowWidth - effectiveWidth).coerceAtLeast(minX)
        }
    val centeredBubbleX = (searchWindowX + (searchWindowWidth - effectiveWidth) / 2).coerceIn(minX, maxX)

    val anchorBottomLimit =
        if (monitorBottomY != null && monitorBottomY > monitorTopY) {
            minOf(searchWindowY, monitorBottomY)
        } else {
            searchWindowY
        }
    val rawBubbleY =
        computeBubbleWindowY(
            searchWindowY = anchorBottomLimit,
            bubbleWindowHeight = effectiveHeight,
            gap = verticalGap,
            monitorTopY = monitorTopY,
        )
    val bubbleY =
        if (monitorBottomY != null && monitorBottomY > monitorTopY) {
            val maxY = (monitorBottomY - effectiveHeight).coerceAtLeast(monitorTopY)
            rawBubbleY.coerceIn(monitorTopY, maxY)
        } else {
            rawBubbleY
        }
    return BubbleAnchorLayout(
        bubbleX = centeredBubbleX,
        bubbleY = bubbleY,
        bubbleWidth = effectiveWidth,
        bubbleHeight = effectiveHeight,
        beaconFraction = 0.5f,
    )
}

@Composable
fun BubbleWindow(windowIcon: Painter?) {
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val pasteDao = koinInject<PasteDao>()
    val pasteSearchViewModel = koinInject<PasteSearchViewModel>()
    val reducedMotionDetector = koinInject<DesktopReducedMotionDetector>()
    val inspectorCache = koinInject<InspectorAnalysisCache>()
    val platform = getPlatformUtils().platform

    val bubbleWindowInfo by appWindowManager.bubbleWindowInfo.collectAsState()
    val searchWindowInfo by appWindowManager.searchWindowInfo.collectAsState()
    val realizedSearchBounds by appWindowManager.realizedSearchBounds.collectAsState()
    val searchResults by pasteSearchViewModel.searchResults.collectAsState()
    val reducedMotion by reducedMotionDetector.reducedMotion.collectAsState()

    val isMac = remember { platform.isMacos() }
    val isWindows = remember { platform.isWindows() }
    val isLinux = remember { platform.isLinux() }
    val linuxAppWindowManager =
        remember(isLinux, appWindowManager) {
            if (isLinux) appWindowManager as? LinuxAppWindowManager else null
        }
    val isCurrentThemeDark = LocalThemeState.current.isCurrentThemeDark
    val latestBubbleShow by rememberUpdatedState(bubbleWindowInfo.show)

    var activeTab by remember(
        bubbleWindowInfo.pasteId,
        bubbleWindowInfo.initialTab,
        bubbleWindowInfo.overrideText,
    ) {
        mutableStateOf(bubbleWindowInfo.initialTab)
    }

    var pasteData by remember(bubbleWindowInfo.pasteId) {
        mutableStateOf(
            bubbleWindowInfo.pasteId.takeIf { it > 0L }?.let { pid ->
                searchResults.firstOrNull { it.id == pid }
            },
        )
    }
    var loading by remember(bubbleWindowInfo.pasteId) {
        mutableStateOf(bubbleWindowInfo.pasteId > 0L && pasteData == null)
    }
    var dynamicBigBangText by remember(bubbleWindowInfo.pasteId, bubbleWindowInfo.overrideText) {
        mutableStateOf(bubbleWindowInfo.overrideText)
    }

    LaunchedEffect(bubbleWindowInfo.pasteId, bubbleWindowInfo.show) {
        if (!bubbleWindowInfo.show) return@LaunchedEffect
        val pid = bubbleWindowInfo.pasteId
        if (pid > 0L) {
            val cached = searchResults.firstOrNull { it.id == pid }
            if (cached != null) {
                pasteData = cached
                loading = false
            } else {
                loading = true
                pasteData = pasteDao.getNoDeletePasteData(pid)
                loading = false
            }
        } else {
            pasteData = null
            loading = false
        }
    }

    var cardSnapshot by remember(pasteData?.id, pasteData?.hash) {
        mutableStateOf(pasteData?.let { inspectorCache.peekCard(it.id, it.hash) })
    }
    var analyzingCard by remember(pasteData?.id, pasteData?.hash) {
        mutableStateOf(pasteData != null && cardSnapshot == null)
    }

    LaunchedEffect(pasteData?.id, pasteData?.hash, bubbleWindowInfo.show) {
        if (!bubbleWindowInfo.show) return@LaunchedEffect
        val data = pasteData
        if (data == null) {
            cardSnapshot = null
            analyzingCard = false
            return@LaunchedEffect
        }
        val hit = inspectorCache.peekCard(data.id, data.hash)
        if (hit != null) {
            cardSnapshot = hit
            analyzingCard = false
        } else {
            analyzingCard = true
            cardSnapshot = inspectorCache.getOrAnalyzeCard(data)
            analyzingCard = false
        }
    }

    val bigBangText =
        dynamicBigBangText?.takeIf(String::isNotBlank)
            ?: cardSnapshot?.bigBangText
    val subItemCount = cardSnapshot?.subItems?.size ?: 0
    val effectiveLoading = loading || (analyzingCard && dynamicBigBangText.isNullOrBlank())
    val activeCardPositionIndex =
        remember(searchResults, bubbleWindowInfo.pasteId) {
            searchResults.indexOfFirst { it.id == bubbleWindowInfo.pasteId }
        }

    val logger = remember { KotlinLogging.logger("BubbleWindow") }
    val ignoreFocusLoss = remember { AtomicBoolean(true) }

    val effectiveSearchFrame =
        resolveEffectiveSearchAnchorFrame(
            plannedState = searchWindowInfo.state,
            realizedSearchBounds = realizedSearchBounds,
            monitorUsableBounds = searchWindowInfo.monitorUsableBounds,
        )
    val monitorTopY = searchWindowInfo.monitorUsableBounds?.y ?: searchWindowInfo.monitorTopY
    val monitorBottomY = searchWindowInfo.monitorUsableBounds?.bottom
    val anchorLayout =
        computeBubbleAnchorLayout(
            searchWindowX = effectiveSearchFrame.x,
            searchWindowY = effectiveSearchFrame.y,
            searchWindowWidth = effectiveSearchFrame.width,
            monitorTopY = monitorTopY,
            monitorBottomY = monitorBottomY,
        )
    val windowSize = DpSize(width = anchorLayout.bubbleWidth, height = anchorLayout.bubbleHeight)

    val windowState =
        remember {
            WindowState(
                size = windowSize,
                position = WindowPosition(x = anchorLayout.bubbleX, y = anchorLayout.bubbleY),
            )
        }

    // Track hide->show transitions in the outer unpaused ApplicationScope so child effects inside
    // Window(visible = ...) reliably observe every re-show even though Compose pauses hidden window
    // subcompositions.
    var prevShow by remember { mutableStateOf(false) }
    var showGeneration by remember { mutableStateOf(0L) }
    remember(bubbleWindowInfo.show) {
        if (!prevShow && bubbleWindowInfo.show) {
            showGeneration++
        }
        prevShow = bubbleWindowInfo.show
    }

    var windowsInteractiveFocus by remember(bubbleWindowInfo.show, showGeneration) {
        mutableStateOf(bubbleWindowInfo.requestFocus)
    }
    var interactionFocusTick by remember(bubbleWindowInfo.show, showGeneration) {
        mutableStateOf(0)
    }
    LaunchedEffect(bubbleWindowInfo.requestFocus) {
        if (bubbleWindowInfo.requestFocus) {
            windowsInteractiveFocus = true
        }
    }

    // Apply stationary bottom-center bounds synchronously during composition so the persistent
    // native window already sits at exact display coordinates on the very first visible frame.
    remember(bubbleWindowInfo.show, anchorLayout, windowSize) {
        if (bubbleWindowInfo.show) {
            appWindowManager.updateTargetBubbleBounds(
                RealizedWindowBounds(
                    x = anchorLayout.bubbleX,
                    y = anchorLayout.bubbleY,
                    width = anchorLayout.bubbleWidth,
                    height = anchorLayout.bubbleHeight,
                ),
            )
            if (windowState.size != windowSize) {
                windowState.size = windowSize
            }
            val targetPosition = WindowPosition(x = anchorLayout.bubbleX, y = anchorLayout.bubbleY)
            if (windowState.position != targetPosition) {
                windowState.position = targetPosition
            }
        } else {
            appWindowManager.updateTargetBubbleBounds(null)
        }
    }

    LaunchedEffect(bubbleWindowInfo.show, bubbleWindowInfo.pasteId, bubbleWindowInfo.requestFocus) {
        if (bubbleWindowInfo.show) {
            ignoreFocusLoss.set(true)
            val current = appWindowManager.bubbleWindowInfo.value
            if (current.show && current.requestFocus) {
                appWindowManager.focusBubbleWindow()
            }
            delay(500.milliseconds)
            // Hiding recreates BubbleWindowInfo with show=false, which cancels this effect. Re-assert
            // it here so a bubble hidden inside the 500 ms grace period can never be focused later.
            if (appWindowManager.bubbleWindowInfo.value.show) {
                ignoreFocusLoss.set(false)
            }
        } else {
            ignoreFocusLoss.set(false)
        }
    }

    Window(
        onCloseRequest = {
            appWindowManager.dismissAutoBubbleFor(bubbleWindowInfo.pasteId)
        },
        visible = bubbleWindowInfo.show,
        state = windowState,
        title = appWindowManager.bubbleWindowTitle,
        icon = windowIcon,
        alwaysOnTop = true,
        undecorated = true,
        transparent = !isWindows,
        resizable = false,
        focusable = !isWindows || windowsInteractiveFocus,
    ) {
        if (isMac) {
            MacAcrylicEffect(window = this.window, refreshKey = showGeneration)
        } else if (isWindows) {
            LaunchedEffect(window, isCurrentThemeDark, showGeneration) {
                snapshotFlow { window.isDisplayable }
                    .first { it }
                applyWindowsDwmWindowChrome(window, isDark = isCurrentThemeDark)
            }
            LaunchedEffect(window, isWindows, windowsInteractiveFocus, showGeneration) {
                snapshotFlow { window.isDisplayable }
                    .first { it }
                applyWindowsBubbleNoActivate(window, noActivate = !windowsInteractiveFocus)
            }
            LaunchedEffect(window, bubbleWindowInfo.show, anchorLayout, windowSize, showGeneration) {
                if (!bubbleWindowInfo.show) return@LaunchedEffect
                snapshotFlow { window.isDisplayable }
                    .first { it }
                applyWindowsDwmWindowChrome(window, isDark = isCurrentThemeDark)
                applyWindowsBubbleNoActivate(window, noActivate = !windowsInteractiveFocus)
                window.revalidate()
                window.repaint()
            }
        } else {
            LinuxBubbleWindowEffect(
                window = this.window,
                linuxAppWindowManager = linuxAppWindowManager,
                anchorLayout = anchorLayout,
                monitorUsableBounds = searchWindowInfo.monitorUsableBounds,
                visible = bubbleWindowInfo.show,
                isVisibleNow = { latestBubbleShow },
                refreshKey = showGeneration,
            )
        }

        DisposableEffect(Unit) {
            // Keep passive auto-preview bubbles from stealing keyboard focus away from SearchWindow
            // so Left/Right arrow navigation, Enter paste, and live typing stay uninterrupted.
            window.isAutoRequestFocus = false
            if (isWindows && window.isDisplayable) {
                applyWindowsBubbleNoActivate(window, noActivate = !windowsInteractiveFocus)
            }
            appWindowManager.bubbleComposeWindow = window

            val windowListener =
                object : WindowAdapter() {
                    override fun windowGainedFocus(e: WindowEvent) {
                        logger.info { "Bubble window gained focus" }
                    }

                    override fun windowLostFocus(e: WindowEvent) {
                        if (!appWindowManager.isBubbleWindowVisible()) return
                        if (ignoreFocusLoss.get()) {
                            logger.info { "Ignored focus loss during startup grace period" }
                            return
                        }

                        logger.info { "Bubble window lost focus" }
                        val oppositeWindow = e.oppositeWindow
                        val isSearchWindow = oppositeWindow == appWindowManager.searchComposeWindow
                        val isMainWindow = oppositeWindow == appWindowManager.mainComposeWindow
                        if (!isSearchWindow && !isMainWindow) {
                            appWindowManager.hideBubbleWindow()
                        }
                    }
                }

            window.addWindowFocusListener(windowListener)

            onDispose {
                window.removeWindowFocusListener(windowListener)
                appWindowManager.bubbleComposeWindow = null
            }
        }

        val activateWindowsBubbleFocus: () -> Unit = {
            if (isWindows) {
                val wasPassive = !windowsInteractiveFocus
                if (wasPassive) {
                    windowsInteractiveFocus = true
                    applyWindowsBubbleNoActivate(window, noActivate = false)
                    if (!window.focusableWindowState) {
                        window.focusableWindowState = true
                    }
                    runCatching {
                        Native.getWindowPointer(window)?.let { ptr ->
                            WindowsFocusUtils.bringToFront(null, WinDef.HWND(ptr))
                        }
                    }
                    (windowsRecallContentFocusTarget(window) ?: window).requestFocus()
                    interactionFocusTick++
                } else if (!window.isFocused) {
                    (windowsRecallContentFocusTarget(window) ?: window).requestFocus()
                    interactionFocusTick++
                }
            }
        }
        val windowsInteractionModifier =
            if (isWindows) {
                Modifier.pointerInput(window, isWindows, windowsInteractiveFocus) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.type == PointerEventType.Press) {
                                activateWindowsBubbleFocus()
                            }
                        }
                    }
                }
            } else {
                Modifier
            }

        BubbleWindowContext {
            CompositionLocalProvider(LocalSearchShelfReducedMotion provides reducedMotion) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .then(windowsInteractionModifier),
                ) {
                    BubbleWindowContent(
                        visible = bubbleWindowInfo.show,
                        showGeneration = showGeneration,
                        pasteId = bubbleWindowInfo.pasteId,
                        pasteData = pasteData,
                        loading = effectiveLoading,
                        cardPositionNumber =
                            if (activeCardPositionIndex >= 0) activeCardPositionIndex + 1 else null,
                        activeTab = activeTab,
                        onActiveTabChange = { activeTab = it },
                        bigBangText = bigBangText,
                        hasOverriddenBigBangText = !dynamicBigBangText.isNullOrBlank(),
                        fromSearchWindow = bubbleWindowInfo.fromSearchWindow,
                        requestInitialFocus =
                            bubbleWindowInfo.requestFocus || (isWindows && windowsInteractiveFocus),
                        interactionFocusTrigger = interactionFocusTick,
                        onUserInteract = activateWindowsBubbleFocus,
                        subItemCount = subItemCount,
                        onOverrideBigBangText = { dynamicBigBangText = it },
                        onEscape = { appWindowManager.dismissAutoBubbleFor(bubbleWindowInfo.pasteId) },
                        beaconFraction = anchorLayout.beaconFraction,
                        isMac = isMac,
                        isWindows = isWindows,
                        reducedMotion = reducedMotion,
                    )
                }
            }
        }
    }
}

@Composable
private fun BubbleWindowContent(
    visible: Boolean,
    showGeneration: Long,
    pasteId: Long,
    pasteData: PasteData?,
    loading: Boolean,
    cardPositionNumber: Int?,
    activeTab: BubbleWindowTab,
    onActiveTabChange: (BubbleWindowTab) -> Unit,
    bigBangText: String?,
    hasOverriddenBigBangText: Boolean,
    fromSearchWindow: Boolean,
    requestInitialFocus: Boolean,
    interactionFocusTrigger: Int,
    onUserInteract: () -> Unit,
    subItemCount: Int,
    onOverrideBigBangText: (String) -> Unit,
    onEscape: () -> Unit,
    beaconFraction: Float,
    isMac: Boolean,
    isWindows: Boolean,
    reducedMotion: Boolean,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    var bigBangOptionsExpanded by remember(pasteId) { mutableStateOf(false) }
    val bigBangOptionsState = remember(pasteId) { BigBangOptionsState() }

    val pasteType = pasteData?.getType()
    val canEdit = pasteType != null && (pasteType.isText() || pasteType.isHtml())
    val canBigBang = !bigBangText.isNullOrBlank()
    val canInspect = subItemCount > 0

    BubbleWindowShell(
        visible = visible,
        showGeneration = showGeneration,
        pasteId = pasteId,
        loading = loading,
        hasData = pasteData != null,
        typeLabel = pasteData?.let { copywriter.getText(it.getTypeName()) }.orEmpty(),
        cardPositionNumber = cardPositionNumber,
        activeTab = activeTab,
        onActiveTabChange = onActiveTabChange,
        canBigBang = canBigBang,
        canInspect = canInspect,
        canEdit = canEdit,
        subItemCount = subItemCount,
        copywriter = copywriter,
        bigBangOptionsState = bigBangOptionsState,
        bigBangOptionsExpanded = bigBangOptionsExpanded,
        onBigBangOptionsExpandedChange = { bigBangOptionsExpanded = it },
        onEscape = onEscape,
        beaconFraction = beaconFraction,
        isMac = isMac,
        isWindows = isWindows,
        reducedMotion = reducedMotion,
    ) { tab ->
        if (pasteData != null && pasteType != null) {
            when (tab) {
                BubbleWindowTab.EDIT -> {
                    val scope: PasteDataScope? = createPasteDataScope(pasteData)
                    if (scope != null) {
                        when {
                            pasteType.isText() -> scope.PasteTextEditContentView()
                            pasteType.isHtml() -> scope.PasteHtmlEditContentView()
                        }
                    }
                }
                BubbleWindowTab.BIG_BANG -> {
                    BigBangContentView(
                        sourceText = bigBangText.orEmpty(),
                        optionsState = bigBangOptionsState,
                        showInlineOptionsButton = false,
                        fromSearchWindow = fromSearchWindow,
                        pasteData = pasteData,
                        hasOverriddenText = hasOverriddenBigBangText,
                        requestInitialFocus = requestInitialFocus,
                        focusRequestTrigger = interactionFocusTrigger,
                        onUserInteract = onUserInteract,
                    )
                }
                BubbleWindowTab.SUB_ITEMS -> {
                    SubItemInspectorView(
                        pasteData = pasteData,
                        onOpenBigBangWithText = { extractedText ->
                            onOverrideBigBangText(extractedText)
                            onActiveTabChange(BubbleWindowTab.BIG_BANG)
                        },
                        fromSearchWindow = fromSearchWindow,
                    )
                }
            }
        }
    }
}

@Composable
internal fun BubbleWindowShell(
    visible: Boolean,
    pasteId: Long,
    loading: Boolean,
    hasData: Boolean,
    typeLabel: String,
    cardPositionNumber: Int?,
    activeTab: BubbleWindowTab,
    onActiveTabChange: (BubbleWindowTab) -> Unit,
    canBigBang: Boolean,
    canInspect: Boolean,
    canEdit: Boolean,
    subItemCount: Int,
    copywriter: GlobalCopywriter,
    bigBangOptionsState: BigBangOptionsState,
    bigBangOptionsExpanded: Boolean,
    onBigBangOptionsExpandedChange: (Boolean) -> Unit,
    onEscape: () -> Unit,
    beaconFraction: Float,
    isMac: Boolean,
    isWindows: Boolean,
    reducedMotion: Boolean,
    showGeneration: Long = 0L,
    tabContent: @Composable (BubbleWindowTab) -> Unit,
) {
    val isDark = LocalThemeState.current.isCurrentThemeDark
    val highContrast = LocalSystemContrast.current != null

    // Stationary pure-opacity fade (zero scale, zero vertical translation) so hide->show
    // transitions across non-bubble cards never bounce or shift pixels. On Windows (opaque DWM
    // surface), skip the 0f alpha snap so HiDPI frames render immediately without stalling blank.
    val enterProgress = remember { Animatable(if (visible) 1f else 0f) }
    LaunchedEffect(visible, showGeneration, isWindows) {
        if (visible) {
            if (isWindows) {
                enterProgress.snapTo(1f)
            } else {
                enterProgress.snapTo(if (reducedMotion) 0.85f else 0f)
                enterProgress.animateTo(
                    targetValue = 1f,
                    animationSpec =
                        if (reducedMotion) {
                            tween(durationMillis = 80)
                        } else {
                            tween(durationMillis = 120, easing = AppleFluidOut)
                        },
                )
            }
        } else {
            enterProgress.snapTo(0f)
        }
    }

    val staticBeaconFraction = beaconFraction.coerceIn(0f, 1f)

    val cornerRadius =
        when {
            isWindows -> 8.dp
            isMac -> 18.dp
            else -> 16.dp
        }
    val sheetShape = RoundedCornerShape(cornerRadius)
    val surfaceColor =
        when {
            highContrast -> AppUIColors.searchCardBackground
            isWindows -> AppUIColors.searchCardBackground
            isDark -> AppUIColors.searchCardBackground.copy(alpha = 0.96f)
            else -> AppUIColors.searchCardBackground.copy(alpha = 0.97f)
        }
    val borderColor =
        when {
            highContrast -> AppUIColors.searchDivider
            isDark -> Color.White.copy(alpha = 0.13f)
            else -> Color(0xFF0F172A).copy(alpha = 0.09f)
        }

    val progress = enterProgress.value.coerceIn(0f, 1f)

    // Pure-opacity crossfade with zero scale and zero translation on macOS and Linux.
    // On Windows (opaque DWM-rounded window), render immediately at full opacity with no 0f layer.
    val outerLayerModifier =
        if (isWindows) {
            Modifier
        } else {
            Modifier.graphicsLayer {
                alpha = progress
            }
        }
    val innerLayerModifier = Modifier

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .testTag("bubble_window_shell")
                .then(outerLayerModifier)
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.key == Key.Escape && keyEvent.type == KeyEventType.KeyDown) {
                        if (bigBangOptionsExpanded) {
                            onBigBangOptionsExpandedChange(false)
                        } else {
                            onEscape()
                        }
                        true
                    } else {
                        false
                    }
                }.then(if (isWindows) Modifier else Modifier.clip(sheetShape))
                .background(surfaceColor)
                .border(1.dp, borderColor, sheetShape),
    ) {
        // Subtle 1px top specular highlight rim (Apple Liquid Glass depth cue)
        if (!highContrast) {
            Box(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            if (isDark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.92f),
                        ),
            )
        }

        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .then(innerLayerModifier)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = AppUIColors.searchPrimary,
                )
            } else if (hasData) {
                val resolvedTab =
                    when (activeTab) {
                        BubbleWindowTab.EDIT ->
                            when {
                                canEdit -> BubbleWindowTab.EDIT
                                canBigBang -> BubbleWindowTab.BIG_BANG
                                else -> BubbleWindowTab.SUB_ITEMS
                            }
                        BubbleWindowTab.BIG_BANG ->
                            when {
                                canBigBang -> BubbleWindowTab.BIG_BANG
                                canInspect -> BubbleWindowTab.SUB_ITEMS
                                else -> BubbleWindowTab.EDIT
                            }
                        BubbleWindowTab.SUB_ITEMS ->
                            when {
                                canInspect -> BubbleWindowTab.SUB_ITEMS
                                canBigBang -> BubbleWindowTab.BIG_BANG
                                else -> BubbleWindowTab.EDIT
                            }
                    }

                LaunchedEffect(resolvedTab) {
                    if (resolvedTab != activeTab) {
                        onActiveTabChange(resolvedTab)
                    }
                }

                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    // Zone 1: Slim Apple-style Recessed Segmented Header
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        // Recessed segmented track (ZERO hard outer border)
                        Box(
                            modifier =
                                Modifier
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(
                                        if (isDark) {
                                            Color(0xFF161920).copy(alpha = 0.72f)
                                        } else {
                                            AppUIColors.searchFieldBackground
                                        },
                                    ).padding(3.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                if (canBigBang) {
                                    BubbleModeTabPill(
                                        label = copywriter.getText("split_words"),
                                        icon = MaterialSymbols.Rounded.Auto_awesome,
                                        selected = resolvedTab == BubbleWindowTab.BIG_BANG,
                                        isDark = isDark,
                                        testTag = "bubble_tab_BIG_BANG",
                                        onClick = { onActiveTabChange(BubbleWindowTab.BIG_BANG) },
                                    )
                                }
                                if (canInspect) {
                                    BubbleModeTabPill(
                                        label = copywriter.getText("inspect_and_extract"),
                                        countBadge = subItemCount,
                                        icon = MaterialSymbols.Rounded.Stacks,
                                        selected = resolvedTab == BubbleWindowTab.SUB_ITEMS,
                                        isDark = isDark,
                                        testTag = "bubble_tab_SUB_ITEMS",
                                        onClick = { onActiveTabChange(BubbleWindowTab.SUB_ITEMS) },
                                    )
                                }
                                if (canEdit) {
                                    BubbleModeTabPill(
                                        label = copywriter.getText("edit"),
                                        icon = MaterialSymbols.Rounded.Edit,
                                        selected = resolvedTab == BubbleWindowTab.EDIT,
                                        isDark = isDark,
                                        testTag = "bubble_tab_EDIT",
                                        onClick = { onActiveTabChange(BubbleWindowTab.EDIT) },
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.weight(1f))

                        // Contextual Card Anchor Badge (#5 · Text) for unmistakable spatial binding
                        val badgeText =
                            if (cardPositionNumber != null) {
                                "#$cardPositionNumber · $typeLabel"
                            } else {
                                typeLabel
                            }
                        Surface(
                            modifier = Modifier.testTag("bubble_card_badge"),
                            shape = RoundedCornerShape(8.dp),
                            color = AppUIColors.searchPrimary.copy(alpha = if (isDark) 0.16f else 0.09f),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Box(
                                    modifier =
                                        Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(AppUIColors.searchPrimary),
                                )
                                Text(
                                    text = badgeText,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isDark) Color(0xFF7CC0FF) else AppUIColors.searchPrimary,
                                )
                            }
                        }

                        // Compact gear popover trigger for secondary Big Bang options (replaces 5 noisy pills)
                        if (resolvedTab == BubbleWindowTab.BIG_BANG) {
                            Box {
                                HeaderIconAction(
                                    icon = MaterialSymbols.Rounded.Settings,
                                    contentDescription = copywriter.getText("settings"),
                                    active = bigBangOptionsExpanded,
                                    isDark = isDark,
                                    testTag = "bigbang_options_btn",
                                    onClick = { onBigBangOptionsExpandedChange(!bigBangOptionsExpanded) },
                                )
                                BigBangOptionsMenu(
                                    expanded = bigBangOptionsExpanded,
                                    state = bigBangOptionsState,
                                    copywriter = copywriter,
                                    onDismiss = { onBigBangOptionsExpandedChange(false) },
                                )
                            }
                        }

                        HeaderIconAction(
                            icon = MaterialSymbols.Rounded.Close,
                            contentDescription = copywriter.getText("cancel"),
                            active = false,
                            isDark = isDark,
                            testTag = "bubble_close_btn",
                            onClick = onEscape,
                        )
                    }

                    // Zone 2 + 3: Smooth Tab Content Crossfade
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        AnimatedContent(
                            targetState = resolvedTab,
                            transitionSpec = {
                                if (reducedMotion) {
                                    fadeIn(tween(80)) togetherWith fadeOut(tween(60))
                                } else {
                                    fadeIn(tween(130, easing = AppleFluidOut)) togetherWith fadeOut(tween(80))
                                }
                            },
                            label = "BubbleTabTransition",
                        ) { tab ->
                            tabContent(tab)
                        }
                    }
                }
            }
        }

        // Stationary bottom-center rim accent pill (40×4dp) — stays locked at center with zero jitter.
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(BUBBLE_BEACON_HEIGHT)
                    .align(Alignment.BottomStart)
                    .testTag("bubble_tracking_beacon"),
        ) {
            val maxOffset = (maxWidth - BUBBLE_BEACON_WIDTH).coerceAtLeast(0.dp)
            val minBeaconX = 18.dp.coerceAtMost(maxOffset / 2)
            val maxBeaconX = (maxOffset - minBeaconX).coerceAtLeast(minBeaconX)
            val beaconX =
                (maxWidth * staticBeaconFraction - BUBBLE_BEACON_WIDTH / 2)
                    .coerceIn(minBeaconX, maxBeaconX)
            Box(
                modifier =
                    Modifier
                        .offset(x = beaconX)
                        .width(BUBBLE_BEACON_WIDTH)
                        .height(BUBBLE_BEACON_HEIGHT)
                        .clip(CircleShape)
                        .background(AppUIColors.searchPrimary.copy(alpha = 0.88f)),
            )
        }
    }
}

@Composable
private fun HeaderIconAction(
    icon: ImageVector,
    contentDescription: String,
    active: Boolean,
    isDark: Boolean,
    testTag: String? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val reducedMotion = LocalSearchShelfReducedMotion.current
    val pressScale by animateFloatAsState(
        targetValue = if (pressed && !reducedMotion) 0.93f else 1f,
        animationSpec = tween(durationMillis = 80),
    )
    val bg =
        when {
            active -> AppUIColors.searchPrimary.copy(alpha = if (isDark) 0.22f else 0.13f)
            hovered -> if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFF0F172A).copy(alpha = 0.06f)
            else -> Color.Transparent
        }
    val tint = if (active) AppUIColors.searchPrimary else AppUIColors.searchSecondary

    Box(
        modifier =
            Modifier
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .size(28.dp)
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                }.clip(RoundedCornerShape(8.dp))
                .background(bg)
                .hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
internal fun BubbleModeTabPill(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    isDark: Boolean = false,
    countBadge: Int? = null,
    testTag: String? = null,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val reducedMotion = LocalSearchShelfReducedMotion.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reducedMotion) 0.965f else 1f,
        animationSpec = tween(durationMillis = 80),
    )
    val activeThumbColor =
        if (isDark) {
            Color(0xFF363C4B)
        } else {
            AppUIColors.searchCardBackground
        }
    val bg =
        when {
            selected -> activeThumbColor
            hovered -> if (isDark) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.5f)
            else -> Color.Transparent
        }
    val fg =
        if (selected) {
            AppUIColors.searchOnSurface
        } else {
            AppUIColors.searchSecondary
        }
    val iconTint =
        if (selected) {
            if (isDark) Color(0xFF60A5FA) else AppUIColors.searchPrimary
        } else {
            AppUIColors.searchSecondary
        }

    val shape = RoundedCornerShape(8.5.dp)
    Box(
        modifier =
            Modifier
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }.then(
                    if (selected) {
                        Modifier.shadow(elevation = if (isDark) 2.dp else 1.5.dp, shape = shape, clip = false)
                    } else {
                        Modifier
                    },
                ).clip(shape)
                .background(bg)
                .hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(13.5.dp),
            )
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = fg,
            )
            if (countBadge != null) {
                Text(
                    text = countBadge.toString(),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (selected && isDark) Color(0xFF93C5FD) else AppUIColors.searchSecondary,
                )
            }
        }
    }
}

/**
 * Computes the vertical screen position of [BubbleWindow] cleanly above `SearchWindow`, clamped
 * to [monitorTopY] so stacked multi-monitor setups with negative Y coordinates stay on the
 * active display and primary displays respect top system bar insets.
 */
internal fun computeBubbleWindowY(
    searchWindowY: Dp,
    bubbleWindowHeight: Dp,
    gap: Dp = BUBBLE_VERTICAL_GAP,
    monitorTopY: Dp = 0.dp,
): Dp = (searchWindowY - bubbleWindowHeight - gap).coerceAtLeast(monitorTopY)

@Composable
private fun LinuxBubbleWindowEffect(
    window: ComposeWindow,
    linuxAppWindowManager: LinuxAppWindowManager?,
    anchorLayout: BubbleAnchorLayout,
    monitorUsableBounds: RealizedWindowBounds?,
    visible: Boolean,
    isVisibleNow: () -> Boolean,
    refreshKey: Long,
) {
    val cornerRadius = 16.0
    LaunchedEffect(window, visible, refreshKey, anchorLayout, monitorUsableBounds) {
        if (!visible) return@LaunchedEffect
        snapshotFlow { window.isDisplayable }.first { it }
        val device =
            runCatching {
                window.graphicsConfiguration?.device
                    ?: GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice
            }.getOrNull()
        val supportsTranslucent =
            device?.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT) == true
        if (supportsTranslucent) {
            runCatching { window.background = java.awt.Color(0, 0, 0, 0) }
        } else if (
            device?.isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSPARENT) == true
        ) {
            applyRoundedBubbleWindowShape(window, cornerRadius)
        }

        val targetRect =
            Rectangle(
                anchorLayout.bubbleX.value.toInt(),
                anchorLayout.bubbleY.value.toInt(),
                anchorLayout.bubbleWidth.value.toInt(),
                anchorLayout.bubbleHeight.value.toInt(),
            )
        val usableRect = monitorUsableBounds?.toRectangle()
        linuxAppWindowManager?.enforceWindowBoundsInUsableArea(
            window = window,
            target = targetRect,
            usable = usableRect,
            label = "BubbleWindow",
        )
        delay(60.milliseconds)
        if (isVisibleNow() && window.isShowing) {
            linuxAppWindowManager?.enforceWindowBoundsInUsableArea(
                window = window,
                target = targetRect,
                usable = usableRect,
                label = "BubbleWindow",
            )
        }
    }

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
                        applyRoundedBubbleWindowShape(window, cornerRadius)
                    }
                }
            }
        window.addComponentListener(listener)
        onDispose { window.removeComponentListener(listener) }
    }
}

private fun applyRoundedBubbleWindowShape(
    window: java.awt.Window,
    radius: Double,
) {
    val width = window.width.toDouble()
    val height = window.height.toDouble()
    if (width <= 0.0 || height <= 0.0) return
    val arc = minOf(radius * 2.0, width, height)
    runCatching {
        window.shape = RoundRectangle2D.Double(0.0, 0.0, width, height, arc, arc)
    }
}

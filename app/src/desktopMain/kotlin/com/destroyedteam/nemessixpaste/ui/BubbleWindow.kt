package com.destroyedteam.nemessixpaste.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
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
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.platform.windows.applyWindowsDwmWindowChrome
import com.destroyedteam.nemessixpaste.ui.DesktopContext.BubbleWindowContext
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.PasteSelectionViewModel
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
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds

private val AppleFluidOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val BUBBLE_EDGE_MARGIN = 16.dp
private val BUBBLE_VERTICAL_GAP = 10.dp
private val BUBBLE_BEACON_WIDTH = 40.dp
private val BUBBLE_BEACON_HEIGHT = 4.dp
private val BUBBLE_CORNER_INSET = 32.dp
private val BUBBLE_WIDTH = 576.dp

/**
 * Exact screen coordinates and flush bottom-edge tracking beacon position for the Anchor Option A
 * floating inspector window.
 */
internal data class BubbleAnchorLayout(
    val bubbleX: Dp,
    val bubbleY: Dp,
    val beaconFraction: Float,
)

internal fun resolveSearchListDensity(
    searchListDensity: Density?,
    fallbackDensity: Density,
): Density = searchListDensity ?: fallbackDensity

/**
 * Computes the horizontal center of a visible [LazyRow] card in `SearchWindow` coordinates.
 *
 * In Compose `LazyRow`, `itemOffsetPx` is relative to `beforeContentPadding` (e.g. `20.dp`), so
 * adding `beforeContentPaddingPx` yields the exact card center inside `SearchWindow`.
 */
internal fun computeCardCenterXInSearchWindow(
    itemOffsetPx: Int,
    itemSizePx: Int,
    beforeContentPaddingPx: Int,
    density: Density,
): Dp = with(density) { (beforeContentPaddingPx + itemOffsetPx + itemSizePx / 2).toDp() }

/**
 * Predicts the horizontal resting center of an off-screen card while the shelf is starting its
 * minimal-delta smooth scroll (e.g., card #7 entering from the right edge of a 6-card viewport),
 * preventing any center-of-screen flash before the first layout frame arrives.
 */
internal fun estimateOffscreenCardCenterX(
    targetIndex: Int,
    firstVisibleIndex: Int?,
    lastVisibleIndex: Int?,
    searchWindowWidth: Dp,
    cardWidth: Dp,
    railPadding: Dp = 20.dp,
): Dp? {
    if (firstVisibleIndex == null || lastVisibleIndex == null) return null
    return when {
        targetIndex > lastVisibleIndex -> (searchWindowWidth - railPadding - cardWidth / 2).coerceAtLeast(cardWidth / 2)
        targetIndex < firstVisibleIndex -> railPadding + cardWidth / 2
        else -> null
    }
}

/**
 * Computes the screen position of [BubbleWindow] and its flush bottom tracking beacon (Anchor
 * Option A). The window clamps cleanly inside `[searchX + edgeMargin, searchX + searchWidth -
 * bubbleWidth - edgeMargin]` while `beaconFraction` shifts along the bottom rim to stay aligned
 * directly above `itemCenterXInSearchWindow`.
 */
internal fun computeBubbleAnchorLayout(
    searchWindowX: Dp,
    searchWindowY: Dp,
    searchWindowWidth: Dp,
    bubbleWidth: Dp,
    bubbleHeight: Dp,
    itemCenterXInSearchWindow: Dp?,
    sideSearchTopBarHeight: Dp,
    isLinux: Boolean,
    edgeMargin: Dp = BUBBLE_EDGE_MARGIN,
    verticalGap: Dp = BUBBLE_VERTICAL_GAP,
    cornerInset: Dp = BUBBLE_CORNER_INSET,
): BubbleAnchorLayout {
    val minX =
        if (searchWindowWidth >= bubbleWidth + edgeMargin * 2) {
            searchWindowX + edgeMargin
        } else {
            searchWindowX
        }
    val maxX =
        if (searchWindowWidth >= bubbleWidth + edgeMargin * 2) {
            searchWindowX + searchWindowWidth - bubbleWidth - edgeMargin
        } else {
            (searchWindowX + searchWindowWidth - bubbleWidth).coerceAtLeast(minX)
        }
    val idealBubbleX =
        if (itemCenterXInSearchWindow != null) {
            searchWindowX + itemCenterXInSearchWindow - bubbleWidth / 2
        } else {
            searchWindowX + (searchWindowWidth - bubbleWidth) / 2
        }
    val clampedBubbleX = idealBubbleX.coerceIn(minX, maxX)

    val minFrac = (cornerInset / bubbleWidth).coerceIn(0.08f, 0.45f)
    val maxFrac = (1f - minFrac).coerceAtLeast(minFrac)
    val beaconFraction =
        if (itemCenterXInSearchWindow != null && bubbleWidth > 0.dp) {
            val cardScreenX = searchWindowX + itemCenterXInSearchWindow
            ((cardScreenX - clampedBubbleX) / bubbleWidth).coerceIn(minFrac, maxFrac)
        } else {
            0.5f
        }

    val bubbleY =
        computeBubbleWindowY(
            searchWindowY = searchWindowY,
            bubbleWindowHeight = bubbleHeight,
            gap = verticalGap,
            sideSearchTopBarHeight = sideSearchTopBarHeight,
            isLinux = isLinux,
        )
    return BubbleAnchorLayout(
        bubbleX = clampedBubbleX,
        bubbleY = bubbleY,
        beaconFraction = beaconFraction,
    )
}

/**
 * Computes content-adaptive floating inspector height so short texts and compact 2–3 item stacks
 * never leave empty dead space while long content expands smoothly up to 392dp.
 */
internal fun computeAdaptiveBubbleSize(
    activeTab: BubbleWindowTab,
    bigBangTextLength: Int,
    subItemCount: Int,
    hasEntities: Boolean = false,
): DpSize {
    val height =
        when (activeTab) {
            BubbleWindowTab.EDIT -> 352.dp
            BubbleWindowTab.BIG_BANG ->
                when {
                    bigBangTextLength <= 70 -> if (hasEntities) 286.dp else 264.dp
                    bigBangTextLength <= 180 -> 332.dp
                    else -> 390.dp
                }
            BubbleWindowTab.SUB_ITEMS ->
                when {
                    subItemCount <= 2 -> 284.dp
                    subItemCount <= 3 -> 352.dp
                    else -> 392.dp
                }
        }
    return DpSize(width = BUBBLE_WIDTH, height = height)
}

@Composable
fun BubbleWindow(windowIcon: Painter?) {
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val pasteDao = koinInject<PasteDao>()
    val pasteSearchViewModel = koinInject<PasteSearchViewModel>()
    val pasteSelectionViewModel = koinInject<PasteSelectionViewModel>()
    val reducedMotionDetector = koinInject<DesktopReducedMotionDetector>()
    val inspectorCache = koinInject<InspectorAnalysisCache>()
    val platform = getPlatformUtils().platform
    val appSizeValue = LocalDesktopAppSizeValueState.current
    val density = LocalDensity.current

    val bubbleWindowInfo by appWindowManager.bubbleWindowInfo.collectAsState()
    val searchWindowInfo by appWindowManager.searchWindowInfo.collectAsState()
    val searchResults by pasteSearchViewModel.searchResults.collectAsState()
    val selectedIndexes by pasteSelectionViewModel.selectedIndexes.collectAsState()
    val reducedMotion by reducedMotionDetector.reducedMotion.collectAsState()

    val isMac = remember { platform.isMacos() }
    val isWindows = remember { platform.isWindows() }
    val isLinux = remember { platform.isLinux() }
    val isCurrentThemeDark = LocalThemeState.current.isCurrentThemeDark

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
    val estimatedBigBangLength =
        bigBangText?.length ?: (pasteData?.pasteAppearItem as? PasteText)?.text?.length ?: 0
    val effectiveLoading = loading || (analyzingCard && dynamicBigBangText.isNullOrBlank())
    val activeCardPositionIndex =
        remember(searchResults, bubbleWindowInfo.pasteId) {
            searchResults.indexOfFirst { it.id == bubbleWindowInfo.pasteId }
        }

    val windowSize =
        computeAdaptiveBubbleSize(
            activeTab = activeTab,
            bigBangTextLength = estimatedBigBangLength,
            subItemCount = subItemCount,
            hasEntities = estimatedBigBangLength >= 16,
        )

    val logger = remember { KotlinLogging.logger("BubbleWindow") }
    val ignoreFocusLoss = remember { AtomicBoolean(true) }

    // Reactively track the target item's exact center-X in SearchWindow coordinates (Dp).
    // Reads LazyListState.layoutInfo snapshot state -> updates every single frame during scroll.
    val visibleItemCenterX: Dp? by remember(bubbleWindowInfo.pasteId, searchResults, density) {
        derivedStateOf {
            if (!bubbleWindowInfo.show) return@derivedStateOf null
            val listState = pasteSelectionViewModel.searchListState ?: return@derivedStateOf null
            val index = searchResults.indexOfFirst { it.id == bubbleWindowInfo.pasteId }
            if (index < 0) return@derivedStateOf null

            val layoutInfo = listState.layoutInfo
            val itemInfo =
                layoutInfo.visibleItemsInfo.find { it.index == index }
                    ?: return@derivedStateOf null

            computeCardCenterXInSearchWindow(
                itemOffsetPx = itemInfo.offset,
                itemSizePx = itemInfo.size,
                beforeContentPaddingPx = layoutInfo.beforeContentPadding,
                density = resolveSearchListDensity(pasteSelectionViewModel.searchListDensity, density),
            )
        }
    }

    // Directional edge prediction while an off-screen target (e.g., card #7) is scrolling in,
    // eliminating any mid-screen jump before the target item enters visibleItemsInfo.
    val effectiveCenterX: Dp? by remember(
        bubbleWindowInfo.pasteId,
        searchResults,
        searchWindowInfo.state.size.width,
    ) {
        derivedStateOf {
            visibleItemCenterX ?: run {
                if (!bubbleWindowInfo.show) return@run null
                val listState = pasteSelectionViewModel.searchListState ?: return@run null
                val index = searchResults.indexOfFirst { it.id == bubbleWindowInfo.pasteId }
                if (index < 0) return@run null
                val dataVis = listState.layoutInfo.visibleItemsInfo.filter { it.index in searchResults.indices }
                estimateOffscreenCardCenterX(
                    targetIndex = index,
                    firstVisibleIndex = dataVis.firstOrNull()?.index,
                    lastVisibleIndex = dataVis.lastOrNull()?.index,
                    searchWindowWidth = searchWindowInfo.state.size.width,
                    cardWidth = appSizeValue.sidePasteSize.width,
                )
            }
        }
    }

    val anchorLayout =
        computeBubbleAnchorLayout(
            searchWindowX = searchWindowInfo.state.position.x,
            searchWindowY = searchWindowInfo.state.position.y,
            searchWindowWidth = searchWindowInfo.state.size.width,
            bubbleWidth = windowSize.width,
            bubbleHeight = windowSize.height,
            itemCenterXInSearchWindow = effectiveCenterX,
            sideSearchTopBarHeight = appSizeValue.sideSearchTopBarHeight,
            isLinux = isLinux,
        )

    val windowState =
        remember {
            WindowState(
                size = windowSize,
                position = WindowPosition(x = anchorLayout.bubbleX, y = anchorLayout.bubbleY),
            )
        }

    // Track horizontal glides smoothly between visible cards while snapping 1:1 during active
    // shelf scrolling so the floating sheet rides glued above the moving card with zero lag.
    val animatedX = remember { Animatable(anchorLayout.bubbleX.value) }
    var hasShownOnce by remember { mutableStateOf(false) }

    LaunchedEffect(bubbleWindowInfo.show) {
        if (!bubbleWindowInfo.show) {
            hasShownOnce = false
        }
    }

    LaunchedEffect(
        bubbleWindowInfo.show,
        anchorLayout.bubbleX,
        anchorLayout.bubbleY,
        windowSize,
        reducedMotion,
    ) {
        if (!bubbleWindowInfo.show) return@LaunchedEffect
        windowState.size = windowSize
        val targetX = anchorLayout.bubbleX.value
        val targetY = anchorLayout.bubbleY
        val isShelfScrolling = pasteSelectionViewModel.searchListState?.isScrollInProgress == true
        val distanceDp = abs(targetX - animatedX.value)

        if (!hasShownOnce || reducedMotion || isShelfScrolling || distanceDp < 1.5f) {
            animatedX.snapTo(targetX)
            windowState.position = WindowPosition(x = targetX.dp, y = targetY)
            hasShownOnce = true
        } else {
            animatedX.animateTo(
                targetValue = targetX,
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 540f),
            ) {
                windowState.position = WindowPosition(x = value.dp, y = targetY)
            }
        }
    }

    // Auto-hide smoothly if the user manually scrolls the target card completely out of view,
    // waiting for active scroll/inertia flings to settle so Card #7 auto-scroll never hides
    // prematurely and long trackpad flings still clean up once the card stays off-screen.
    LaunchedEffect(visibleItemCenterX, bubbleWindowInfo.show, selectedIndexes) {
        if (bubbleWindowInfo.show && visibleItemCenterX == null) {
            delay(220.milliseconds)
            val listState = pasteSelectionViewModel.searchListState
            var waited = 0
            while (listState?.isScrollInProgress == true && waited < 10) {
                delay(60.milliseconds)
                waited++
            }
            val index = searchResults.indexOfFirst { it.id == bubbleWindowInfo.pasteId }
            val stillMissing =
                listState
                    ?.layoutInfo
                    ?.visibleItemsInfo
                    ?.none { it.index == index } == true
            if (listState?.isScrollInProgress != true && stillMissing) {
                appWindowManager.hideBubbleWindow()
            }
        }
    }

    LaunchedEffect(bubbleWindowInfo.show, bubbleWindowInfo.pasteId, bubbleWindowInfo.requestFocus) {
        if (bubbleWindowInfo.show) {
            ignoreFocusLoss.set(true)
            if (bubbleWindowInfo.requestFocus) {
                appWindowManager.focusBubbleWindow()
            }
            delay(500.milliseconds)
        }
        ignoreFocusLoss.set(false)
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
    ) {
        if (isMac) {
            MacAcrylicEffect(window = this.window)
        } else if (isWindows) {
            LaunchedEffect(window, isCurrentThemeDark, bubbleWindowInfo.show) {
                applyWindowsDwmWindowChrome(window, isDark = isCurrentThemeDark)
            }
        }

        DisposableEffect(Unit) {
            // Keep passive auto-preview bubbles from stealing keyboard focus away from SearchWindow
            // so Left/Right arrow navigation, Enter paste, and live typing stay uninterrupted.
            window.isAutoRequestFocus = false
            appWindowManager.bubbleComposeWindow = window

            val windowListener =
                object : WindowAdapter() {
                    override fun windowGainedFocus(e: WindowEvent) {
                        logger.info { "Bubble window gained focus" }
                    }

                    override fun windowLostFocus(e: WindowEvent) {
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

        BubbleWindowContext {
            CompositionLocalProvider(LocalSearchShelfReducedMotion provides reducedMotion) {
                BubbleWindowContent(
                    visible = bubbleWindowInfo.show,
                    pasteId = bubbleWindowInfo.pasteId,
                    pasteData = pasteData,
                    loading = effectiveLoading,
                    cardPositionNumber = if (activeCardPositionIndex >= 0) activeCardPositionIndex + 1 else null,
                    activeTab = activeTab,
                    onActiveTabChange = { activeTab = it },
                    bigBangText = bigBangText,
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

@Composable
private fun BubbleWindowContent(
    visible: Boolean,
    pasteId: Long,
    pasteData: PasteData?,
    loading: Boolean,
    cardPositionNumber: Int?,
    activeTab: BubbleWindowTab,
    onActiveTabChange: (BubbleWindowTab) -> Unit,
    bigBangText: String?,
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
                        fromSearchWindow = true,
                    )
                }
                BubbleWindowTab.SUB_ITEMS -> {
                    SubItemInspectorView(
                        pasteData = pasteData,
                        onOpenBigBangWithText = { extractedText ->
                            onOverrideBigBangText(extractedText)
                            onActiveTabChange(BubbleWindowTab.BIG_BANG)
                        },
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
    tabContent: @Composable (BubbleWindowTab) -> Unit,
) {
    val isDark = LocalThemeState.current.isCurrentThemeDark
    val highContrast = LocalSystemContrast.current != null

    // Origin-aware Liquid Materialize entrance (0.955 -> 1.0, +10px -> 0, 175ms Apple ease-out)
    val enterProgress = remember { Animatable(0f) }
    LaunchedEffect(visible) {
        if (visible) {
            enterProgress.snapTo(if (reducedMotion) 0.85f else 0f)
            enterProgress.animateTo(
                targetValue = 1f,
                animationSpec =
                    if (reducedMotion) {
                        tween(durationMillis = 100)
                    } else {
                        tween(durationMillis = 175, easing = AppleFluidOut)
                    },
            )
        } else {
            enterProgress.snapTo(0f)
        }
    }

    // Smoothly track the bottom beacon pill along the floating sheet's bottom rim
    val animatedBeaconFraction by animateFloatAsState(
        targetValue = beaconFraction,
        animationSpec =
            if (reducedMotion) {
                snap()
            } else {
                spring(dampingRatio = 0.92f, stiffness = 560f)
            },
    )

    // One-shot crisp micro-glow pulse on the beacon when switching cards (never an idle loop)
    val beaconPulse = remember { Animatable(0f) }
    LaunchedEffect(pasteId) {
        if (!reducedMotion && pasteId > 0L) {
            beaconPulse.snapTo(1f)
            beaconPulse.animateTo(0f, tween(durationMillis = 240, easing = AppleFluidOut))
        }
    }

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

    val progress = enterProgress.value
    val scaleFactor = if (reducedMotion) 1f else 0.955f + 0.045f * progress
    val translateYPx = if (reducedMotion) 0f else (1f - progress) * 10f

    // On Windows (opaque DWM-rounded window), keep the outer surface stationary to prevent any
    // opaque AWT frame flash during entrance and animate the inner content smoothly instead.
    val outerLayerModifier =
        if (isWindows) {
            Modifier
        } else {
            Modifier.graphicsLayer {
                alpha = progress.coerceIn(0f, 1f)
                scaleX = scaleFactor
                scaleY = scaleFactor
                translationY = translateYPx
                transformOrigin = TransformOrigin(animatedBeaconFraction, 1f)
            }
        }
    val innerLayerModifier =
        if (isWindows) {
            Modifier.graphicsLayer {
                alpha = progress.coerceIn(0f, 1f)
                translationY = if (reducedMotion) 0f else (1f - progress) * 6f
            }
        } else {
            Modifier
        }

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
                                    (
                                        fadeIn(tween(150, easing = AppleFluidOut)) +
                                            slideInVertically(tween(150, easing = AppleFluidOut)) { 6 }
                                    ) togetherWith fadeOut(tween(95))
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

        // Anchor Option A: Flush Bottom-Edge Card-Tracking Beacon Pill (40×4dp)
        // Slides smoothly along the bottom rim to stay vertically locked over the selected card center.
        BoxWithConstraints(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(BUBBLE_BEACON_HEIGHT)
                    .align(Alignment.BottomStart)
                    .testTag("bubble_tracking_beacon"),
        ) {
            val maxOffset = (maxWidth - BUBBLE_BEACON_WIDTH).coerceAtLeast(0.dp)
            val beaconX =
                (maxWidth * animatedBeaconFraction - BUBBLE_BEACON_WIDTH / 2)
                    .coerceIn(18.dp.coerceAtMost(maxOffset), (maxOffset - 18.dp).coerceAtLeast(0.dp))
            val pulseScaleX = 1f + 0.14f * beaconPulse.value
            Box(
                modifier =
                    Modifier
                        .offset(x = beaconX)
                        .width(BUBBLE_BEACON_WIDTH)
                        .height(BUBBLE_BEACON_HEIGHT)
                        .graphicsLayer {
                            scaleX = pulseScaleX
                        }.clip(CircleShape)
                        .background(
                            AppUIColors.searchPrimary.copy(
                                alpha = (0.88f + 0.12f * beaconPulse.value).coerceAtMost(1f),
                            ),
                        ),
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
 * Computes the vertical screen position of [BubbleWindow] cleanly above `SearchWindow`.
 *
 * Under the approved UI Quality OS Anchor Option A design, the floating inspector sits cleanly
 * above `SearchWindow`'s top edge across macOS, Windows, and Linux so the search input bar stays
 * 100% unobstructed and Linux XWayland `alwaysOnTop` stacking never clips bottom actions.
 */
internal fun computeBubbleWindowY(
    searchWindowY: Dp,
    bubbleWindowHeight: Dp,
    gap: Dp,
    @Suppress("UNUSED_PARAMETER") sideSearchTopBarHeight: Dp,
    @Suppress("UNUSED_PARAMETER") isLinux: Boolean,
): Dp = (searchWindowY - bubbleWindowHeight - gap).coerceAtLeast(0.dp)

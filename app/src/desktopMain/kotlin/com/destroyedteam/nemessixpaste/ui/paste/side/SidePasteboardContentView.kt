package com.destroyedteam.nemessixpaste.ui.paste.side

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Auto_awesome
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.DesktopPasteMenuService
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.composite.CompositeCollectorService
import com.destroyedteam.nemessixpaste.ui.LocalDesktopAppSizeValueState
import com.destroyedteam.nemessixpaste.ui.LocalSearchWindowInfoState
import com.destroyedteam.nemessixpaste.ui.model.FocusedElement
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchState
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.PasteSelectionViewModel
import com.destroyedteam.nemessixpaste.ui.model.RequestPasteListFocus
import com.destroyedteam.nemessixpaste.ui.model.RequestSearchInputFocus
import com.destroyedteam.nemessixpaste.ui.paste.createPasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.inspector.InspectorAnalysisCache
import com.destroyedteam.nemessixpaste.ui.paste.side.preview.ShelfPreviewPrefetch
import com.destroyedteam.nemessixpaste.ui.paste.side.preview.SidePreviewView
import com.destroyedteam.nemessixpaste.ui.search.side.LocalShelfRuntimeTarget
import com.destroyedteam.nemessixpaste.ui.search.side.shelfRuntimeTag
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny2X
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny3XRoundedCornerShape
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxLarge
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.SearchShelfShapes
import com.destroyedteam.nemessixpaste.ui.theme.SearchShelfStrokes
import com.destroyedteam.nemessixpaste.ui.theme.contrastAwareAlpha
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.math.abs
import kotlin.math.exp
import kotlin.time.Duration.Companion.milliseconds

internal fun shouldShowPasteList(
    searchState: PasteSearchState,
    resultCount: Int,
): Boolean =
    resultCount > 0 &&
        (searchState == PasteSearchState.READY || searchState == PasteSearchState.LOADING_MORE)

internal fun selectedFocusPasteId(
    searchResult: List<PasteData>,
    selectedIndexes: List<Int>,
): Long? = activeSelectedIndex(selectedIndexes)?.let { searchResult.getOrNull(it)?.id }

internal fun activeSelectedIndex(selectedIndexes: List<Int>): Int? = selectedIndexes.lastOrNull()

internal fun shelfSelectionScrollDelta(
    itemStart: Int,
    itemSize: Int,
    viewportStart: Int,
    viewportEnd: Int,
): Float {
    val viewportWidth = viewportEnd - viewportStart
    if (viewportWidth <= 0 || itemSize >= viewportWidth) {
        return (itemStart - viewportStart).toFloat()
    }
    return when {
        itemStart < viewportStart -> (itemStart - viewportStart).toFloat()
        itemStart + itemSize > viewportEnd -> (itemStart + itemSize - viewportEnd).toFloat()
        else -> 0f
    }
}

/**
 * Computes the minimal horizontal scroll delta (in pixels) needed to bring an off-screen card
 * cleanly inside the viewport's leading or trailing edge—e.g. selecting card #7 in a 6-card
 * viewport glides the rail left by just 1 card slot so card #7 rests on the right edge instead
 * of teleporting it to slot 0.
 *
 * Returns `null` for far jumps (> [maxAnimatedSlotDistance] slots away), signaling the caller to
 * reposition near the trailing/leading edge directly before fine-tuning.
 */
internal fun computeOffscreenSelectionScrollDelta(
    selectedIndex: Int,
    firstVisibleIndex: Int,
    firstVisibleStart: Int,
    lastVisibleIndex: Int,
    lastVisibleEnd: Int,
    slotPitchPx: Int,
    viewportStart: Int,
    viewportEnd: Int,
    maxAnimatedSlotDistance: Int = 6,
): Float? {
    if (slotPitchPx <= 0 || firstVisibleIndex > lastVisibleIndex) return null
    return when {
        selectedIndex > lastVisibleIndex -> {
            val slotDelta = selectedIndex - lastVisibleIndex
            if (slotDelta > maxAnimatedSlotDistance) return null
            val estimatedItemEnd = lastVisibleEnd + slotDelta * slotPitchPx
            (estimatedItemEnd - viewportEnd).toFloat().coerceAtLeast(0f)
        }
        selectedIndex < firstVisibleIndex -> {
            val slotDelta = firstVisibleIndex - selectedIndex
            if (slotDelta > maxAnimatedSlotDistance) return null
            val estimatedItemStart = firstVisibleStart - slotDelta * slotPitchPx
            (estimatedItemStart - viewportStart).toFloat().coerceAtMost(0f)
        }
        else -> 0f
    }
}

internal data class ShelfVisibleItemMetrics(
    val index: Int,
    val offset: Int,
    val size: Int,
)

internal data class ShelfScrollViewportSnapshot(
    val selectedIndex: Int,
    val resultCount: Int,
    val firstVisibleIndex: Int,
    val viewportStart: Int,
    val viewportEnd: Int,
    val mainAxisItemSpacing: Int,
    val visibleDataItems: List<ShelfVisibleItemMetrics>,
) {
    fun estimatedSlotPitchPx(): Int = visibleDataItems.firstOrNull()?.let { it.size + mainAxisItemSpacing } ?: 0
}

internal sealed interface ShelfSelectionScrollAction {
    data object Settled : ShelfSelectionScrollAction

    data class ScrollBy(
        val deltaPx: Float,
        val immediate: Boolean,
    ) : ShelfSelectionScrollAction

    data class JumpToItem(
        val index: Int,
        val offsetPx: Int = 0,
    ) : ShelfSelectionScrollAction
}

internal data class ShelfSelectionScrollTarget(
    val selectedIndex: Int,
    val navigationEpoch: Int = 0,
)

internal data class ShelfSelectionOverlayTarget(
    val pasteId: Long,
    val leftPx: Float,
    val widthPx: Float,
)

/**
 * Pure scroll planner evaluated on each frame by the persistent target-tracking scroll coordinator.
 * Keeps single-step moves smooth and minimal while ensuring rapid arrow-key bursts never stall or
 * leave the selected card stranded outside the viewport.
 */
internal fun planShelfSelectionScrollAction(
    snapshot: ShelfScrollViewportSnapshot,
    reducedMotion: Boolean,
): ShelfSelectionScrollAction {
    val selectedIndex = snapshot.selectedIndex
    if (selectedIndex !in 0..<snapshot.resultCount || snapshot.visibleDataItems.isEmpty()) {
        return ShelfSelectionScrollAction.Settled
    }
    if (selectedIndex == 0) {
        if (snapshot.firstVisibleIndex > 4) {
            return ShelfSelectionScrollAction.JumpToItem(index = 0, offsetPx = 0)
        }
        val firstItem = snapshot.visibleDataItems.firstOrNull { it.index == 0 }
        if (firstItem != null) {
            val delta =
                shelfSelectionScrollDelta(
                    itemStart = firstItem.offset,
                    itemSize = firstItem.size,
                    viewportStart = snapshot.viewportStart,
                    viewportEnd = snapshot.viewportEnd,
                )
            return if (delta == 0f) {
                ShelfSelectionScrollAction.Settled
            } else {
                ShelfSelectionScrollAction.ScrollBy(deltaPx = delta, immediate = reducedMotion)
            }
        }
        val firstVis = snapshot.visibleDataItems.first()
        val lastVis = snapshot.visibleDataItems.last()
        val minimalDelta =
            computeOffscreenSelectionScrollDelta(
                selectedIndex = 0,
                firstVisibleIndex = firstVis.index,
                firstVisibleStart = firstVis.offset,
                lastVisibleIndex = lastVis.index,
                lastVisibleEnd = lastVis.offset + lastVis.size,
                slotPitchPx = snapshot.estimatedSlotPitchPx(),
                viewportStart = snapshot.viewportStart,
                viewportEnd = snapshot.viewportEnd,
            )
        return if (minimalDelta != null && minimalDelta != 0f) {
            ShelfSelectionScrollAction.ScrollBy(deltaPx = minimalDelta, immediate = reducedMotion)
        } else {
            ShelfSelectionScrollAction.JumpToItem(index = 0, offsetPx = 0)
        }
    }

    val visibleItem = snapshot.visibleDataItems.firstOrNull { it.index == selectedIndex }
    if (visibleItem != null) {
        val delta =
            shelfSelectionScrollDelta(
                itemStart = visibleItem.offset,
                itemSize = visibleItem.size,
                viewportStart = snapshot.viewportStart,
                viewportEnd = snapshot.viewportEnd,
            )
        return if (delta == 0f) {
            ShelfSelectionScrollAction.Settled
        } else {
            ShelfSelectionScrollAction.ScrollBy(deltaPx = delta, immediate = reducedMotion)
        }
    }

    val firstVis = snapshot.visibleDataItems.first()
    val lastVis = snapshot.visibleDataItems.last()
    val minimalDelta =
        computeOffscreenSelectionScrollDelta(
            selectedIndex = selectedIndex,
            firstVisibleIndex = firstVis.index,
            firstVisibleStart = firstVis.offset,
            lastVisibleIndex = lastVis.index,
            lastVisibleEnd = lastVis.offset + lastVis.size,
            slotPitchPx = snapshot.estimatedSlotPitchPx(),
            viewportStart = snapshot.viewportStart,
            viewportEnd = snapshot.viewportEnd,
        )
    if (minimalDelta != null && minimalDelta != 0f) {
        return ShelfSelectionScrollAction.ScrollBy(deltaPx = minimalDelta, immediate = reducedMotion)
    }

    val visibleCount = snapshot.visibleDataItems.size.coerceAtLeast(1)
    val targetFirst =
        if (selectedIndex > lastVis.index) {
            (selectedIndex - visibleCount + 1).coerceAtLeast(0)
        } else {
            selectedIndex
        }
    return ShelfSelectionScrollAction.JumpToItem(index = targetFirst, offsetPx = 0)
}

/**
 * Velocity-preserving chase step for frame-driven horizontal rail tracking. Never resets velocity
 * when new keypresses arrive mid-glide, and clamps maximum lag to <= 1.5 card slots during fast
 * key repeat bursts so the selected card never drops out of view.
 */
internal fun computeChaseScrollStepPx(
    remainingDeltaPx: Float,
    dtSeconds: Float,
    slotPitchPx: Int,
    reducedMotion: Boolean,
): Float {
    if (remainingDeltaPx == 0f) return 0f
    if (reducedMotion || abs(remainingDeltaPx) <= 0.75f) return remainingDeltaPx
    val clampedDt = dtSeconds.coerceIn(1f / 240f, 1f / 20f)
    val absDelta = abs(remainingDeltaPx)
    val pitch = slotPitchPx.coerceAtLeast(1).toFloat()
    val distanceSlots = absDelta / pitch
    val lambda =
        when {
            distanceSlots > 2.0f -> 30f
            distanceSlots > 1.1f -> 24f
            else -> 18f
        }
    val fraction = 1f - exp(-lambda * clampedDt)
    var stepMag = absDelta * fraction
    val maxLagPx = pitch * 1.5f
    if (absDelta - stepMag > maxLagPx) {
        stepMag = absDelta - maxLagPx
    }
    stepMag = stepMag.coerceAtLeast(minOf(absDelta, 1.5f)).coerceAtMost(absDelta)
    return if (remainingDeltaPx > 0f) stepMag else -stepMag
}

/**
 * Normalizes horizontal (`scrollDelta.x`) and vertical (`scrollDelta.y`) wheel/trackpad scroll
 * deltas consistently without double-scrolling events already consumed by [LazyRow].
 */
internal fun resolveShelfWheelScrollDeltaPx(
    scrollDeltaX: Float,
    scrollDeltaY: Float,
    alreadyConsumed: Boolean,
    scalePx: Float = 50f,
): Float {
    if (alreadyConsumed) return 0f
    val rawDelta =
        when {
            abs(scrollDeltaX) > abs(scrollDeltaY) && scrollDeltaX != 0f -> scrollDeltaX
            scrollDeltaY != 0f -> scrollDeltaY
            else -> 0f
        }
    return rawDelta * scalePx
}

internal fun resolveShelfSelectionOverlayTarget(
    searchResult: List<PasteData>,
    selectedIndexes: List<Int>,
    visibleDataItems: List<ShelfVisibleItemMetrics>,
    beforeContentPadding: Int,
    visibleKeysByIndex: Map<Int, Any>,
): ShelfSelectionOverlayTarget? {
    if (selectedIndexes.size != 1) return null
    val selectedIndex = selectedIndexes.single()
    val pasteId = searchResult.getOrNull(selectedIndex)?.id ?: return null
    val item = visibleDataItems.firstOrNull { it.index == selectedIndex } ?: return null
    if (visibleKeysByIndex[selectedIndex] != pasteId) return null
    return ShelfSelectionOverlayTarget(
        pasteId = pasteId,
        leftPx = (item.offset + beforeContentPadding).toFloat(),
        widthPx = item.size.toFloat(),
    )
}

internal fun shouldSuppressCardSelectionBorder(
    isSlidingOverlayActive: Boolean,
    selectedCount: Int,
    reducedMotion: Boolean,
): Boolean = isSlidingOverlayActive && selectedCount == 1 && !reducedMotion

/** Stable item identity, not transient LazyRow position, owns expensive preview visibility. */
internal fun stableVisiblePasteIds(keys: List<Any?>): Set<Long> = keys.mapNotNull { it as? Long }.toSet()

internal fun recallShelfStatus(
    selectedIndex: Int?,
    resultCount: Int,
    localizedType: String?,
    source: String?,
): String {
    if (resultCount <= 0) return "0"
    val position = ((selectedIndex ?: 0).coerceIn(0, resultCount - 1) + 1)
    return listOfNotNull(
        "$position / $resultCount",
        localizedType?.takeIf(String::isNotBlank),
        source?.takeIf(String::isNotBlank),
    ).joinToString("  ·  ")
}

/** Merges high-frequency trackpad/wheel events before asking LazyRow for one layout mutation. */
internal class ShelfScrollDeltaAccumulator {
    private var pending = 0f

    @Synchronized
    fun add(deltaPx: Float) {
        pending += deltaPx
    }

    @Synchronized
    fun drain(): Float = pending.also { pending = 0f }
}

internal fun searchShelfHoverDurationMillis(reducedMotion: Boolean): Int = if (reducedMotion) 0 else 300

internal fun canActivateSidePasteItem(
    searchState: PasteSearchState,
    isShiftPressed: Boolean,
    renderedPasteId: Long,
    currentPasteId: Long?,
): Boolean =
    !isShiftPressed &&
        (searchState == PasteSearchState.READY || searchState == PasteSearchState.LOADING_MORE) &&
        currentPasteId == renderedPasteId

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun SidePasteboardContentView(
    isCtrlPressed: Boolean,
    isShiftPressed: Boolean,
    onFallbackContainerFocus: () -> Unit = {},
) {
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val pasteMenuService = koinInject<DesktopPasteMenuService>()
    val compositeCollector = koinInject<CompositeCollectorService>()
    val inspectorCache = koinInject<InspectorAnalysisCache>()
    val copywriter = koinInject<GlobalCopywriter>()
    val pasteSearchViewModel = koinInject<PasteSearchViewModel>()
    val pasteSelectionViewModel = koinInject<PasteSelectionViewModel>()

    val collectorState by compositeCollector.state.collectAsState()
    val autoBubbleEnabled by appWindowManager.autoBubbleEnabled.collectAsState()
    val dismissedAutoBubbleId by appWindowManager.dismissedAutoBubblePasteId.collectAsState()

    val appSizeValue = LocalDesktopAppSizeValueState.current
    val searchWindowInfo = LocalSearchWindowInfoState.current
    val runtimeTarget = LocalShelfRuntimeTarget.current
    val reducedMotion = LocalSearchShelfReducedMotion.current
    val searchResult by pasteSearchViewModel.searchResults.collectAsState()
    val searchState by pasteSearchViewModel.searchState.collectAsState()
    val selectedIndexes by pasteSelectionViewModel.selectedIndexes.collectAsState()
    val focusedElement by pasteSelectionViewModel.focusedElement.collectAsState()
    val loadAll by pasteSearchViewModel.loadAll.collectAsState()

    // Stable scroll state shared with the ViewModel. The list is reset to the top on window open
    // from SearchWindow.resetToTop(), not here: the window content's composition is paused while
    // the window is hidden, so a show-keyed effect/remember inside this composable never observes
    // the hide/show transition and cannot reliably reset scroll on reopen.
    val searchListState = remember { LazyListState() }
    pasteSelectionViewModel.searchListState = searchListState
    ShelfPreviewPrefetch(searchResult, searchListState)
    val adapter = rememberScrollbarAdapter(scrollState = searchListState)
    var showScrollbar by remember { mutableStateOf(false) }
    var scrollJob: Job? by remember { mutableStateOf(null) }
    val coroutineScope = rememberCoroutineScope()
    val scrollDeltas =
        remember {
            MutableSharedFlow<Unit>(
                extraBufferCapacity = 1,
                onBufferOverflow = BufferOverflow.DROP_OLDEST,
            )
        }
    val scrollDeltaAccumulator = remember { ShelfScrollDeltaAccumulator() }
    val latestSearchResult = rememberUpdatedState(searchResult)
    val latestSelectedIndexes = rememberUpdatedState(selectedIndexes)
    val latestOnFallbackContainerFocus = rememberUpdatedState(onFallbackContainerFocus)
    val isCardFocusMode = focusedElement == FocusedElement.PASTE_LIST
    var cardFocusRequestEpoch by remember { mutableIntStateOf(0) }
    var previousFirstItemId by remember { mutableStateOf<Long?>(null) }
    var isSelectionScrollTracking by remember { mutableStateOf(false) }
    val selectedFocusPasteId = selectedFocusPasteId(searchResult, selectedIndexes)

    val density = LocalDensity.current
    val overlayX = remember { Animatable(0f) }
    val overlayWidth = remember { Animatable(0f) }
    var overlayVisible by remember { mutableStateOf(false) }
    var overlayActivePasteId by remember { mutableStateOf<Long?>(null) }

    val currentOverlayTarget by remember(searchListState) {
        derivedStateOf {
            val layout = searchListState.layoutInfo
            val results = latestSearchResult.value
            val visibleItems = layout.visibleItemsInfo.filter { it.index in results.indices }
            resolveShelfSelectionOverlayTarget(
                searchResult = results,
                selectedIndexes = latestSelectedIndexes.value,
                visibleDataItems =
                    visibleItems.map {
                        ShelfVisibleItemMetrics(index = it.index, offset = it.offset, size = it.size)
                    },
                beforeContentPadding = layout.beforeContentPadding,
                visibleKeysByIndex = visibleItems.associate { it.index to it.key },
            )
        }
    }

    val isSlidingOverlayActive =
        !reducedMotion &&
            selectedIndexes.size == 1 &&
            overlayVisible &&
            currentOverlayTarget != null &&
            overlayWidth.value > 0f

    val showToStart by remember(searchListState) {
        derivedStateOf {
            // Show "to start" button when scrolled beyond three screens
            val visibleSize = searchListState.layoutInfo.visibleItemsInfo.size
            visibleSize > 0 && searchListState.firstVisibleItemIndex >= visibleSize * 3
        }
    }

    val visibleSearchItemIds by remember(searchListState) {
        derivedStateOf {
            stableVisiblePasteIds(searchListState.layoutInfo.visibleItemsInfo.map { it.key })
        }
    }

    LaunchedEffect(searchListState, scrollDeltas) {
        scrollDeltas.collect {
            // One short frame-sized merge window turns a burst of native wheel events into a
            // single scroll/layout operation without adding perceptible pointer latency.
            delay(8)
            val delta = scrollDeltaAccumulator.drain()
            if (delta != 0f) searchListState.scrollBy(delta)
        }
    }

    // Persistent target-tracking scroll coordinator: never cancels/restarts mid-glide when rapid
    // arrow keypresses arrive at 30-80ms intervals, keeping velocity continuous and the active card
    // inside the viewport across both single steps and rapid key-repeat bursts.
    LaunchedEffect(searchListState, reducedMotion) {
        var latestTarget: ShelfSelectionScrollTarget? = null
        val targetSignals = Channel<Unit>(Channel.CONFLATED)

        fun buildViewportSnapshot(target: ShelfSelectionScrollTarget): ShelfScrollViewportSnapshot {
            val layout = searchListState.layoutInfo
            val resultCount = latestSearchResult.value.size
            val visibleDataItems =
                layout.visibleItemsInfo
                    .filter { it.index in 0..<resultCount }
                    .map { ShelfVisibleItemMetrics(index = it.index, offset = it.offset, size = it.size) }
            return ShelfScrollViewportSnapshot(
                selectedIndex = target.selectedIndex,
                resultCount = resultCount,
                firstVisibleIndex = searchListState.firstVisibleItemIndex,
                viewportStart = layout.viewportStartOffset + layout.beforeContentPadding,
                viewportEnd = layout.viewportEndOffset - layout.afterContentPadding,
                mainAxisItemSpacing = layout.mainAxisItemSpacing,
                visibleDataItems = visibleDataItems,
            )
        }

        val observerJob =
            launch {
                snapshotFlow {
                    val results = latestSearchResult.value
                    val idx = activeSelectedIndex(latestSelectedIndexes.value)
                    if (idx != null && idx in results.indices) {
                        ShelfSelectionScrollTarget(
                            selectedIndex = idx,
                            navigationEpoch = pasteSelectionViewModel.selectionScrollEpoch,
                        )
                    } else {
                        null
                    }
                }.distinctUntilChanged().collect { target ->
                    latestTarget = target
                    if (target != null) {
                        targetSignals.trySend(Unit)
                    }
                }
            }

        try {
            for (unusedSignal in targetSignals) {
                isSelectionScrollTracking = true
                try {
                    var layoutWaitFrames = 0
                    while (
                        isActive &&
                        searchListState.layoutInfo.visibleItemsInfo.isEmpty() &&
                        layoutWaitFrames < 4
                    ) {
                        layoutWaitFrames++
                        withFrameNanos { }
                    }

                    var jumpCount = 0
                    while (isActive) {
                        val target = latestTarget ?: break
                        val snapshot = buildViewportSnapshot(target)
                        when (val action = planShelfSelectionScrollAction(snapshot, reducedMotion)) {
                            ShelfSelectionScrollAction.Settled -> break
                            is ShelfSelectionScrollAction.JumpToItem -> {
                                searchListState.scrollToItem(action.index, action.offsetPx)
                                jumpCount++
                                if (jumpCount >= 3) break
                                withFrameNanos { }
                            }
                            is ShelfSelectionScrollAction.ScrollBy -> {
                                if (action.immediate) {
                                    val consumed = searchListState.scrollBy(action.deltaPx)
                                    if (abs(consumed) < 0.5f) break
                                    withFrameNanos { }
                                } else {
                                    var interruptedByUser = false
                                    var hitBoundary = false
                                    try {
                                        searchListState.scroll {
                                            var lastFrameNanos = 0L
                                            var stagnantFrames = 0
                                            while (isActive) {
                                                val nowNanos = withFrameNanos { it }
                                                val dtSeconds =
                                                    if (lastFrameNanos == 0L) {
                                                        1f / 60f
                                                    } else {
                                                        (nowNanos - lastFrameNanos) / 1_000_000_000f
                                                    }
                                                lastFrameNanos = nowNanos
                                                val currentTarget = latestTarget ?: break
                                                val currentSnapshot = buildViewportSnapshot(currentTarget)
                                                val stepAction =
                                                    planShelfSelectionScrollAction(
                                                        snapshot = currentSnapshot,
                                                        reducedMotion = false,
                                                    )
                                                when (stepAction) {
                                                    ShelfSelectionScrollAction.Settled -> break
                                                    is ShelfSelectionScrollAction.JumpToItem -> break
                                                    is ShelfSelectionScrollAction.ScrollBy -> {
                                                        val stepPx =
                                                            computeChaseScrollStepPx(
                                                                remainingDeltaPx = stepAction.deltaPx,
                                                                dtSeconds = dtSeconds,
                                                                slotPitchPx = currentSnapshot.estimatedSlotPitchPx(),
                                                                reducedMotion = false,
                                                            )
                                                        if (abs(stepPx) < 0.01f) break
                                                        val consumed = scrollBy(stepPx)
                                                        if (abs(consumed) < 0.25f) {
                                                            stagnantFrames++
                                                            if (stagnantFrames >= 2) {
                                                                hitBoundary = true
                                                                break
                                                            }
                                                        } else {
                                                            stagnantFrames = 0
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    } catch (cancelled: CancellationException) {
                                        if (!isActive) throw cancelled
                                        // Interrupted by user wheel/drag scroll; yield cleanly until next target change.
                                        interruptedByUser = true
                                    }
                                    if (interruptedByUser || hitBoundary) break
                                }
                            }
                        }
                    }
                } finally {
                    isSelectionScrollTracking = false
                }
            }
        } finally {
            isSelectionScrollTracking = false
            observerJob.cancel()
        }
    }

    // Shelf-level sliding selection overlay coordinator: glides smoothly between cards on selection
    // changes while tracking rail/wheel scrolling 1:1 with zero rubber-band lag.
    LaunchedEffect(searchListState, reducedMotion) {
        var xAnimJob: Job? = null
        var widthAnimJob: Job? = null
        val slideSpring = spring<Float>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 560f)
        snapshotFlow { currentOverlayTarget }.collect { target ->
            if (target == null || reducedMotion) {
                xAnimJob?.cancel()
                widthAnimJob?.cancel()
                xAnimJob = null
                widthAnimJob = null
                overlayVisible = false
                if (latestSelectedIndexes.value.size != 1) {
                    overlayActivePasteId = null
                }
                return@collect
            }
            val wasVisible = overlayVisible
            val sameItem = wasVisible && overlayActivePasteId == target.pasteId
            overlayActivePasteId = target.pasteId
            if (!wasVisible) {
                xAnimJob?.cancel()
                widthAnimJob?.cancel()
                xAnimJob = null
                widthAnimJob = null
                overlayX.snapTo(target.leftPx)
                overlayWidth.snapTo(target.widthPx)
                overlayVisible = true
            } else if (sameItem) {
                if (xAnimJob?.isActive == true) {
                    val targetX = target.leftPx
                    val preservedVelocity = overlayX.velocity
                    xAnimJob?.cancel()
                    xAnimJob =
                        launch {
                            overlayX.animateTo(
                                targetValue = targetX,
                                animationSpec = slideSpring,
                                initialVelocity = preservedVelocity,
                            )
                        }
                } else {
                    overlayX.snapTo(target.leftPx)
                }
                if (widthAnimJob?.isActive != true) {
                    overlayWidth.snapTo(target.widthPx)
                }
            } else {
                val targetX = target.leftPx
                val targetW = target.widthPx
                val preservedXVelocity = overlayX.velocity
                xAnimJob?.cancel()
                xAnimJob =
                    launch {
                        overlayX.animateTo(
                            targetValue = targetX,
                            animationSpec = slideSpring,
                            initialVelocity = preservedXVelocity,
                        )
                    }
                if (abs(overlayWidth.value - targetW) > 0.5f) {
                    val preservedWVelocity = overlayWidth.velocity
                    widthAnimJob?.cancel()
                    widthAnimJob =
                        launch {
                            overlayWidth.animateTo(
                                targetValue = targetW,
                                animationSpec = slideSpring,
                                initialVelocity = preservedWVelocity,
                            )
                        }
                } else {
                    overlayWidth.snapTo(targetW)
                }
            }
        }
    }

    LaunchedEffect(
        searchWindowInfo.show,
        searchWindowInfo.trigger,
        selectedIndexes,
        selectedFocusPasteId,
        searchState,
        autoBubbleEnabled,
        dismissedAutoBubbleId,
    ) {
        if (!searchWindowInfo.show || searchWindowInfo.trigger == WindowTrigger.PREVIEW) {
            return@LaunchedEffect
        }
        if (!autoBubbleEnabled || selectedIndexes.size != 1) {
            if (appWindowManager.bubbleWindowInfo.value.autoTriggered) {
                appWindowManager.hideBubbleWindow()
            }
            return@LaunchedEffect
        }
        if (searchState != PasteSearchState.READY && searchState != PasteSearchState.LOADING_MORE) {
            return@LaunchedEffect
        }
        val selectedData = activeSelectedIndex(selectedIndexes)?.let(searchResult::getOrNull)
        if (selectedData == null || selectedData.id <= 0L) {
            if (appWindowManager.bubbleWindowInfo.value.autoTriggered) {
                appWindowManager.hideBubbleWindow()
            }
            return@LaunchedEffect
        }
        if (dismissedAutoBubbleId == selectedData.id) {
            return@LaunchedEffect
        }
        val currentBubble = appWindowManager.bubbleWindowInfo.value
        if (currentBubble.show && !currentBubble.autoTriggered && currentBubble.pasteId == selectedData.id) {
            return@LaunchedEffect
        }
        // Brief debounce keeps rapid Left/Right arrow scrubbing buttery-smooth with zero flicker.
        delay(160.milliseconds)
        if (!appWindowManager.getCurrentSearchWindowInfo().show) {
            return@LaunchedEffect
        }
        val targetTab = inspectorCache.getOrAnalyzeCard(selectedData).autoBubbleTab
        if (!appWindowManager.getCurrentSearchWindowInfo().show) {
            return@LaunchedEffect
        }
        if (targetTab != null) {
            appWindowManager.showBubbleWindow(
                pasteId = selectedData.id,
                initialTab = targetTab,
                requestFocus = false,
                autoTriggered = true,
            )
        } else if (appWindowManager.bubbleWindowInfo.value.autoTriggered) {
            appWindowManager.hideBubbleWindow()
        }
    }

    // Keep keyboard shortcuts alive if the user wheels the active selected card completely
    // off-screen while in PASTE_LIST mode; never yank container focus while keyboard navigation is
    // actively scrolling the newly selected card into view. When scrolled back in, SidePasteItemView
    // automatically reclaims card focus.
    LaunchedEffect(
        isCardFocusMode,
        selectedFocusPasteId,
        visibleSearchItemIds,
        searchResult.size,
        isSelectionScrollTracking,
    ) {
        if (!isCardFocusMode || isSelectionScrollTracking) return@LaunchedEffect
        if (searchResult.isEmpty()) {
            latestOnFallbackContainerFocus.value()
            return@LaunchedEffect
        }
        val activeId = selectedFocusPasteId ?: return@LaunchedEffect
        if (visibleSearchItemIds.isNotEmpty() && activeId !in visibleSearchItemIds) {
            // Wait one frame so a newly-selected off-screen card gives the target-tracking scroll
            // coordinator a chance to claim tracking before falling back to container focus.
            withFrameNanos { }
            if (
                !isSelectionScrollTracking &&
                visibleSearchItemIds.isNotEmpty() &&
                activeId !in visibleSearchItemIds
            ) {
                latestOnFallbackContainerFocus.value()
            }
        }
    }

    LaunchedEffect(searchListState) {
        // Key on indices only; LazyListItemInfo.offset changes per frame and defeats distinctUntilChanged.
        snapshotFlow {
            searchListState.layoutInfo.visibleItemsInfo.map { it.index }
        }.distinctUntilChanged().collect {
            val visibleItems = searchListState.layoutInfo.visibleItemsInfo
            if (visibleItems.isNotEmpty()) {
                // Only consider data items, exclude the loading indicator item
                val lastDataItem = visibleItems.lastOrNull { it.index < latestSearchResult.value.size }
                if (lastDataItem != null) {
                    // Prepare content within 2 times the screen
                    if (latestSearchResult.value.size - lastDataItem.index < visibleItems.size) {
                        pasteSearchViewModel.tryAddLimit()
                    }
                }
            }

            val dataItemCount = visibleItems.count { it.index < latestSearchResult.value.size }
            showScrollbar = latestSearchResult.value.size > dataItemCount
            if (showScrollbar) {
                scrollJob?.cancel()
                scrollJob =
                    coroutineScope.launch {
                        delay(1000.milliseconds)
                        showScrollbar = false
                    }
            }
        }
    }

    LaunchedEffect(searchResult, reducedMotion) {
        if (searchResult.isNotEmpty()) {
            val currentFirstItemId = searchResult.first().id

            if (currentFirstItemId != previousFirstItemId) {
                // Auto-scroll to the newest item only when the user is already viewing the top
                // of the list. Detect that via the previously-newest item's key rather than
                // firstVisibleItemIndex: the list is keyed by item.id, so when several items are
                // prepended at once (e.g. clipboard changes while the search window was closed),
                // the LazyList anchors to the old top item and its index jumps past 1. The old
                // `firstVisibleItemIndex <= 1` guard misread that as "scrolled away" and skipped
                // the scroll, leaving the newest items off-screen above the viewport.
                val firstVisibleKey =
                    searchListState.layoutInfo.visibleItemsInfo
                        .firstOrNull()
                        ?.key
                val wasAtTop =
                    firstVisibleKey == null ||
                        previousFirstItemId == null ||
                        firstVisibleKey == previousFirstItemId

                snapshotFlow { searchListState.layoutInfo }
                    .take(2)
                    .collect { layoutInfo ->
                        val visibleItems = layoutInfo.visibleItemsInfo
                        if (searchResult.size > visibleItems.size) {
                            showScrollbar = true
                        }

                        if (wasAtTop) {
                            searchListState.scrollToItemWithMotion(0, reducedMotion)
                        }
                    }
            }
            previousFirstItemId = currentFirstItemId
        }
    }

    LaunchedEffect(Unit) {
        pasteSelectionViewModel.uiEvent.collect { event ->
            when (event) {
                RequestPasteListFocus -> {
                    cardFocusRequestEpoch++
                }
                RequestSearchInputFocus -> Unit
            }
        }
    }

    val selectedIndex = activeSelectedIndex(selectedIndexes)
    val selectedPasteData = selectedIndex?.let(searchResult::getOrNull)
    val selectedStatus =
        recallShelfStatus(
            selectedIndex = selectedIndex,
            resultCount = searchResult.size,
            localizedType = selectedPasteData?.let { copywriter.getText(it.getTypeName()) },
            source = selectedPasteData?.source,
        )

    Column(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(top = appSizeValue.sideSearchPaddingSize)
                    .clipToBounds(),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (shouldShowPasteList(searchState, searchResult.size)) {
                val suppressCardBorder =
                    shouldSuppressCardSelectionBorder(
                        isSlidingOverlayActive = isSlidingOverlayActive,
                        selectedCount = selectedIndexes.size,
                        reducedMotion = reducedMotion,
                    )
                LazyRow(
                    state = searchListState,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag(shelfRuntimeTag("result-rail", runtimeTarget))
                            .onPointerEvent(PointerEventType.Scroll) { event ->
                                val change = event.changes.firstOrNull()
                                if (change != null) {
                                    val deltaPx =
                                        resolveShelfWheelScrollDeltaPx(
                                            scrollDeltaX = change.scrollDelta.x,
                                            scrollDeltaY = change.scrollDelta.y,
                                            alreadyConsumed = change.isConsumed,
                                        )
                                    if (deltaPx != 0f) {
                                        change.consume()
                                        scrollDeltaAccumulator.add(deltaPx)
                                        scrollDeltas.tryEmit(Unit)
                                    }
                                }
                            },
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(appSizeValue.sideSearchPaddingSize),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    itemsIndexed(
                        searchResult,
                        key = { _, item -> item.id },
                        contentType = { _, item -> item.pasteType },
                    ) { index, pasteData ->
                        val currentIndex by rememberUpdatedState(index)
                        val currentPasteData by rememberUpdatedState(pasteData)
                        val scope = remember(currentPasteData) { createPasteDataScope(currentPasteData) }

                        scope?.SidePasteItemView(
                            index = currentIndex,
                            itemCount = searchResult.size,
                            selected = currentIndex in selectedIndexes,
                            isSearchWindowVisible = searchWindowInfo.show,
                            isCurrentItemVisible = currentPasteData.id in visibleSearchItemIds,
                            requestFocus =
                                isCardFocusMode && currentIndex == activeSelectedIndex(selectedIndexes),
                            focusRequestEpoch = cardFocusRequestEpoch,
                            suppressSelectionBorder = suppressCardBorder,
                            onFocused = {
                                pasteSelectionViewModel.setFocusedElement(FocusedElement.PASTE_LIST)
                                if (currentIndex !in selectedIndexes) {
                                    pasteSelectionViewModel.clickSelectedIndex(currentIndex)
                                }
                            },
                            onPress = { shiftPressed ->
                                pasteSelectionViewModel.clickSelectedIndex(currentIndex, shiftPressed)
                            },
                            onDoubleTap = { shiftPressed ->
                                // The visible card can outlive its request for one frame. Re-read
                                // both state and stable id before crossing the paste boundary.
                                val currentResult =
                                    pasteSearchViewModel.searchResults.value.getOrNull(currentIndex)
                                currentResult
                                    ?.takeIf {
                                        canActivateSidePasteItem(
                                            searchState = pasteSearchViewModel.searchState.value,
                                            isShiftPressed = shiftPressed,
                                            renderedPasteId = currentPasteData.id,
                                            currentPasteId = it.id,
                                        )
                                    }?.let(pasteMenuService::quickPasteFromSearchWindow)
                            },
                        ) {
                            scope.SidePreviewView(
                                showTop9 = isCtrlPressed && currentIndex < 9,
                                index = currentIndex,
                                isSearchWindowVisible = searchWindowInfo.show,
                                isScrolling = searchListState.isScrollInProgress,
                                isCurrentItemVisible = currentPasteData.id in visibleSearchItemIds,
                            )
                        }
                    }

                    if (!loadAll) {
                        item(key = "loading_indicator", contentType = "loading_indicator") {
                            Box(
                                modifier =
                                    Modifier
                                        .width(appSizeValue.sidePasteSize.width)
                                        .fillMaxHeight(),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (reducedMotion) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .size(xxLarge)
                                                .border(tiny2X, AppUIColors.searchSecondary, CircleShape),
                                    )
                                } else {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(xxLarge),
                                        strokeWidth = tiny2X,
                                        color = AppUIColors.searchSecondary,
                                    )
                                }
                            }
                        }
                    }
                }

                if (isSlidingOverlayActive) {
                    Box(
                        modifier =
                            Modifier
                                .align(Alignment.CenterStart)
                                .graphicsLayer {
                                    translationX = overlayX.value
                                }.width(with(density) { overlayWidth.value.toDp() })
                                .height(appSizeValue.sidePasteSize.height)
                                .border(
                                    width = SearchShelfStrokes.cardSelected,
                                    color = AppUIColors.searchFocusRing,
                                    shape = SearchShelfShapes.card,
                                ).testTag(shelfRuntimeTag("selection-overlay", runtimeTarget)),
                    )
                }
            }

            when (searchState) {
                PasteSearchState.SEARCHING -> {
                    SearchFeedbackState(
                        title = copywriter.getText("searching_clipboard_history"),
                        supportingText = copywriter.getText("searching_clipboard_history_desc"),
                        modifier = Modifier.testTag("uios.querying-state"),
                    )
                }

                PasteSearchState.LOADING_MORE -> Unit

                PasteSearchState.ERROR -> {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .testTag(shelfRuntimeTag("error", runtimeTarget)),
                    ) {
                        RecoverableErrorView(
                            onRetry = {
                                pasteSearchViewModel.retrySearch()
                                pasteSelectionViewModel.requestSearchInputFocus()
                            },
                        )
                    }
                }

                PasteSearchState.READY -> {
                    if (searchResult.isEmpty()) {
                        RecallEmptyState(
                            title = copywriter.getText("no_matching_clipboard_items"),
                            supportingText = copywriter.getText("no_matching_clipboard_items_desc"),
                            clearLabel = copywriter.getText("clear_search"),
                            runtimeTarget = runtimeTarget,
                            onClear = {
                                pasteSearchViewModel.resetSearch()
                                pasteSelectionViewModel.initSelectIndex()
                                pasteSelectionViewModel.requestSearchInputFocus()
                            },
                        )
                    }
                }
            }

            if (shouldShowPasteList(searchState, searchResult.size)) {
                HorizontalScrollbar(
                    modifier =
                        Modifier
                            .background(color = Color.Transparent)
                            .fillMaxWidth()
                            .align(Alignment.BottomEnd)
                            .offset(y = (-2).dp)
                            .draggable(
                                orientation = Orientation.Horizontal,
                                state =
                                    rememberDraggableState { delta ->
                                        scrollDeltaAccumulator.add(-delta)
                                        scrollDeltas.tryEmit(Unit)
                                    },
                            ),
                    adapter = adapter,
                    style =
                        ScrollbarStyle(
                            minimalHeight = medium,
                            thickness = tiny2X,
                            shape = tiny3XRoundedCornerShape,
                            hoverDurationMillis = searchShelfHoverDurationMillis(reducedMotion),
                            unhoverColor =
                                if (showScrollbar) {
                                    contrastAwareAlpha(AppUIColors.searchSecondary, 0.7f, LocalSystemContrast.current)
                                } else {
                                    Color.Transparent
                                },
                            hoverColor = AppUIColors.searchSecondary,
                        ),
                )

                if (showToStart) {
                    ToStartView {
                        coroutineScope.launch {
                            searchListState.scrollToItemWithMotion(0, reducedMotion)
                        }
                    }
                }
            }
        }

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .height(appSizeValue.sideSearchFooterHeight)
                    .background(
                        contrastAwareAlpha(AppUIColors.searchChromeBackground, 0.72f, LocalSystemContrast.current),
                    ).border(
                        width = 1.dp,
                        color = contrastAwareAlpha(AppUIColors.searchDivider, 0.7f, LocalSystemContrast.current),
                    ).padding(horizontal = 20.dp)
                    .testTag(shelfRuntimeTag("status", runtimeTarget))
                    .semantics(mergeDescendants = true) {
                        stateDescription = selectedStatus
                        liveRegion = LiveRegionMode.Polite
                    },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = selectedStatus,
                color = AppUIColors.searchSecondary,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
            // Center action strip in the status footer: zero card occlusion!
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selectedIndexes.size >= 2) {
                    val selectedItems = selectedIndexes.mapNotNull(searchResult::getOrNull)
                    FooterActionPill(
                        label = "${copywriter.getText("merge_into_composite")} (${selectedItems.size})",
                        primary = true,
                        testTag = "shelf_footer_merge_selected",
                        onClick = { pasteMenuService.mergeItemsIntoComposite(selectedItems) },
                    )
                }
                if (collectorState.active) {
                    FooterActionPill(
                        label = "${copywriter.getText("collector_finish")} (${collectorState.items.size})",
                        primary = true,
                        enabled = collectorState.items.size >= 2,
                        testTag = "shelf_footer_collector_finish",
                        onClick = { pasteMenuService.finishCollectorMode() },
                    )
                    FooterActionPill(
                        label = copywriter.getText("collector_cancel"),
                        primary = false,
                        testTag = "shelf_footer_collector_cancel",
                        onClick = { pasteMenuService.cancelCollectorMode() },
                    )
                }
                Surface(
                    shape = CircleShape,
                    color =
                        if (autoBubbleEnabled) {
                            AppUIColors.searchPrimary.copy(alpha = 0.12f)
                        } else {
                            Color.Transparent
                        },
                    border =
                        BorderStroke(
                            1.dp,
                            if (autoBubbleEnabled) {
                                AppUIColors.searchPrimary.copy(alpha = 0.35f)
                            } else {
                                AppUIColors.searchDivider
                            },
                        ),
                    modifier =
                        Modifier
                            .clip(CircleShape)
                            .testTag("shelf_footer_auto_bubble_toggle")
                            .clickable { appWindowManager.toggleAutoBubble() },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Auto_awesome,
                            contentDescription = null,
                            tint =
                                if (autoBubbleEnabled) {
                                    AppUIColors.searchPrimary
                                } else {
                                    AppUIColors.searchSecondary
                                },
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = copywriter.getText("auto_bubble_preview"),
                            color =
                                if (autoBubbleEnabled) {
                                    AppUIColors.searchPrimary
                                } else {
                                    AppUIColors.searchSecondary
                                },
                            fontSize = 11.sp,
                            fontWeight = if (autoBubbleEnabled) FontWeight.Medium else FontWeight.Normal,
                            maxLines = 1,
                        )
                    }
                }
            }
            val shortcutPrefix =
                if (com.destroyedteam.nemessixpaste.utils
                        .getPlatformUtils()
                        .platform
                        .isMacos()
                ) {
                    "⌘ 1–9"
                } else {
                    "Ctrl 1–9"
                }
            Text(
                text =
                    "$shortcutPrefix  ·  ${copywriter.getText("paste_card_arrow_hint")}  ·  " +
                        copywriter.getText("paste_card_enter_hint"),
                color = AppUIColors.searchSecondary,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun FooterActionPill(
    label: String,
    primary: Boolean,
    enabled: Boolean = true,
    testTag: String,
    onClick: () -> Unit,
) {
    val bg =
        when {
            !enabled -> AppUIColors.searchDivider.copy(alpha = 0.5f)
            primary -> AppUIColors.searchPrimary
            else -> AppUIColors.searchFieldBackground
        }
    val fg =
        when {
            !enabled -> AppUIColors.searchSecondary
            primary -> AppUIColors.searchOnPrimary
            else -> AppUIColors.searchOnSurface
        }
    Surface(
        shape = CircleShape,
        color = bg,
        border = if (primary) null else BorderStroke(1.dp, AppUIColors.searchDivider),
        modifier =
            Modifier
                .clip(CircleShape)
                .testTag(testTag)
                .clickable(enabled = enabled, onClick = onClick),
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
        )
    }
}

private suspend fun LazyListState.scrollByWithMotion(
    value: Float,
    reducedMotion: Boolean,
) {
    if (reducedMotion) {
        scrollBy(value)
    } else {
        animateScrollBy(value)
    }
}

private suspend fun LazyListState.scrollToItemWithMotion(
    index: Int,
    reducedMotion: Boolean,
) {
    if (reducedMotion) {
        scrollToItem(index)
    } else {
        animateScrollToItem(index)
    }
}

@Composable
private fun RecallEmptyState(
    title: String,
    supportingText: String,
    clearLabel: String,
    runtimeTarget: String,
    onClear: () -> Unit,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .testTag(shelfRuntimeTag("empty", runtimeTarget))
                .semantics(mergeDescendants = true) {
                    contentDescription = title
                    stateDescription = supportingText
                    liveRegion = LiveRegionMode.Polite
                },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            color = AppUIColors.searchOnSurface,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        )
        Text(
            modifier = Modifier.padding(top = 4.dp),
            text = supportingText,
            color = AppUIColors.searchSecondary,
            style = MaterialTheme.typography.bodySmall,
        )
        Button(
            onClick = onClear,
            modifier =
                Modifier
                    .padding(top = 10.dp)
                    .testTag(shelfRuntimeTag("clear", runtimeTarget)),
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = AppUIColors.searchPrimary,
                    contentColor = AppUIColors.searchOnPrimary,
                ),
        ) {
            Text(clearLabel)
        }
    }
}

@Composable
private fun SearchFeedbackState(
    title: String,
    supportingText: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            modifier
                .fillMaxSize()
                .semantics(mergeDescendants = true) {
                    // Compose Desktop does not expose Role.Status; a named polite live region
                    // provides the equivalent announcement for replacement-query progress.
                    contentDescription = title
                    stateDescription = supportingText
                    liveRegion = LiveRegionMode.Polite
                },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = title,
            color = AppUIColors.searchOnSurface,
            style =
                MaterialTheme.typography.titleMedium.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
        )
        Text(
            modifier = Modifier.padding(top = tiny2X),
            text = supportingText,
            color = AppUIColors.searchSecondary,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

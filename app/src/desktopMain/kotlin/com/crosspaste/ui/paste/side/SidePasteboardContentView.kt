package com.crosspaste.ui.paste.side

import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.crosspaste.i18n.GlobalCopywriter
import com.crosspaste.paste.DesktopPasteMenuService
import com.crosspaste.paste.PasteData
import com.crosspaste.ui.LocalDesktopAppSizeValueState
import com.crosspaste.ui.LocalSearchWindowInfoState
import com.crosspaste.ui.model.FocusedElement
import com.crosspaste.ui.model.PasteSearchState
import com.crosspaste.ui.model.PasteSearchViewModel
import com.crosspaste.ui.model.PasteSelectionViewModel
import com.crosspaste.ui.model.RequestPasteListFocus
import com.crosspaste.ui.model.RequestSearchInputFocus
import com.crosspaste.ui.paste.PasteEmptyScreenView
import com.crosspaste.ui.paste.createPasteDataScope
import com.crosspaste.ui.paste.side.preview.SidePreviewView
import com.crosspaste.ui.theme.AppUIColors
import com.crosspaste.ui.theme.AppUISize.medium
import com.crosspaste.ui.theme.AppUISize.tiny2X
import com.crosspaste.ui.theme.AppUISize.tiny3XRoundedCornerShape
import com.crosspaste.ui.theme.AppUISize.xxLarge
import com.crosspaste.ui.theme.LocalSearchShelfReducedMotion
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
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
) {
    val pasteMenuService = koinInject<DesktopPasteMenuService>()
    val copywriter = koinInject<GlobalCopywriter>()
    val pasteSearchViewModel = koinInject<PasteSearchViewModel>()
    val pasteSelectionViewModel = koinInject<PasteSelectionViewModel>()

    val appSizeValue = LocalDesktopAppSizeValueState.current
    val searchWindowInfo = LocalSearchWindowInfoState.current
    val reducedMotion = LocalSearchShelfReducedMotion.current
    val inputSearch by pasteSearchViewModel.inputSearch.collectAsState()
    val searchBaseParams by pasteSearchViewModel.searchBaseParams.collectAsState()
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
    val adapter = rememberScrollbarAdapter(scrollState = searchListState)
    var showScrollbar by remember { mutableStateOf(false) }
    var scrollJob: Job? by remember { mutableStateOf(null) }
    val coroutineScope = rememberCoroutineScope()
    val latestSearchResult = rememberUpdatedState(searchResult)
    val isCardFocusMode = focusedElement == FocusedElement.PASTE_LIST
    var cardFocusRequestEpoch by remember { mutableIntStateOf(0) }
    var previousFirstItemId by remember { mutableStateOf<Long?>(null) }
    val selectedFocusPasteId = selectedFocusPasteId(searchResult, selectedIndexes)

    val showToStart by remember(searchListState) {
        derivedStateOf {
            // Show "to start" button when scrolled beyond three screens
            val visibleSize = searchListState.layoutInfo.visibleItemsInfo.size
            visibleSize > 0 && searchListState.firstVisibleItemIndex >= visibleSize * 3
        }
    }

    val visibleSearchItemIndexes by remember(searchListState, searchResult) {
        derivedStateOf {
            searchListState.layoutInfo.visibleItemsInfo
                .mapNotNull { itemInfo ->
                    itemInfo.index.takeIf { it < searchResult.size }
                }.toSet()
        }
    }

    // Reset selection when the window opens so it matches the freshly recreated
    // scroll state above. Modifier state is tracked at the root so the focused
    // search field cannot hide Ctrl+1..9 or Shift from the paste list.
    LaunchedEffect(searchWindowInfo.show) {
        if (searchWindowInfo.show) {
            pasteSelectionViewModel.initSelectIndex()
        }
    }

    // Reset selection to the first match and scroll to the top whenever the search query or any
    // filter changes (term, sort, type, or tag). Input is debounced, so the matching results
    // arrive a moment after the params change: re-assert once they land so the first item is
    // selected and scrolled into view. This also covers the case where nothing matches.
    LaunchedEffect(
        inputSearch,
        searchBaseParams.sort,
        searchBaseParams.pasteTypeList,
        searchBaseParams.tag,
    ) {
        if (searchWindowInfo.show) {
            pasteSelectionViewModel.initSelectIndex()
            searchListState.scrollToItem(0)
            // Wait for the debounced query to produce its new result set, then pin to the top.
            snapshotFlow { searchResult }.drop(1).first()
            pasteSelectionViewModel.initSelectIndex()
            searchListState.scrollToItem(0)
        }
    }

    LaunchedEffect(selectedIndexes, reducedMotion) {
        val visibleItems = searchListState.layoutInfo.visibleItemsInfo
        val viewportStartOffset = searchListState.layoutInfo.viewportStartOffset
        val viewportEndOffset = searchListState.layoutInfo.viewportEndOffset

        if (visibleItems.isEmpty()) return@LaunchedEffect

        val itemSpacing = visibleItems[0].size

        val selectedIndex = activeSelectedIndex(selectedIndexes) ?: return@LaunchedEffect

        visibleItems.find { it.index == selectedIndex }?.let { selectedItem ->
            val itemStart = selectedItem.offset
            val itemEnd = selectedItem.offset + selectedItem.size

            val isFullyVisible = itemStart >= 0 && itemEnd <= (viewportEndOffset - viewportStartOffset)

            val isPartiallyVisibleAtTop = itemStart < 0 && itemEnd > 0
            val isPartiallyVisibleAtBottom =
                viewportEndOffset - viewportStartOffset in (itemStart + 1)..<itemEnd

            when {
                isFullyVisible -> {
                }
                isPartiallyVisibleAtTop -> {
                    searchListState.scrollByWithMotion(-itemSpacing.toFloat(), reducedMotion)
                }
                isPartiallyVisibleAtBottom -> {
                    searchListState.scrollByWithMotion(itemSpacing.toFloat(), reducedMotion)
                }
            }
        } ?: run {
            val lastVisibleIndex = visibleItems.lastOrNull()?.index ?: 0
            val firstVisibleIndex = visibleItems.firstOrNull()?.index ?: 0

            when {
                selectedIndex > lastVisibleIndex -> {
                    searchListState.scrollByWithMotion(
                        (selectedIndex - lastVisibleIndex) * itemSpacing.toFloat(),
                        reducedMotion,
                    )
                }
                selectedIndex < firstVisibleIndex -> {
                    searchListState.scrollByWithMotion(
                        (selectedIndex - firstVisibleIndex) * itemSpacing.toFloat(),
                        reducedMotion,
                    )
                }
            }
        }
    }

    LaunchedEffect(selectedIndexes, selectedFocusPasteId, isCardFocusMode, searchState) {
        if (
            isCardFocusMode &&
            (searchState == PasteSearchState.READY || searchState == PasteSearchState.LOADING_MORE) &&
            searchResult.isNotEmpty()
        ) {
            cardFocusRequestEpoch++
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

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(bottom = appSizeValue.sideSearchPaddingSize),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize(),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (shouldShowPasteList(searchState, searchResult.size)) {
                LazyRow(
                    state = searchListState,
                    modifier =
                        Modifier
                            .wrapContentWidth()
                            .testTag("uios.paste-list")
                            .onPointerEvent(PointerEventType.Scroll) { event ->
                                val change = event.changes.first()
                                val scrollDelta = change.scrollDelta
                                coroutineScope.launch {
                                    searchListState.scrollBy(scrollDelta.y * 50f)
                                }
                            },
                ) {
                    itemsIndexed(
                        searchResult,
                        key = { _, item -> item.id },
                        contentType = { _, item -> item.pasteType },
                    ) { index, pasteData ->

                        val currentIndex by rememberUpdatedState(index)
                        val currentPasteData by rememberUpdatedState(pasteData)

                        val scope =
                            remember(currentPasteData) {
                                createPasteDataScope(currentPasteData)
                            }

                        scope?.let {
                            Spacer(
                                modifier =
                                    Modifier.width(
                                        if (index == 0) 24.dp else appSizeValue.sideSearchPaddingSize,
                                    ),
                            )
                            scope.SidePasteItemView(
                                index = currentIndex,
                                itemCount = searchResult.size,
                                selected = currentIndex in selectedIndexes,
                                isScrolling = searchListState.isScrollInProgress,
                                requestFocus =
                                    isCardFocusMode &&
                                        currentIndex == activeSelectedIndex(selectedIndexes),
                                focusRequestEpoch = cardFocusRequestEpoch,
                                onFocused = {
                                    pasteSelectionViewModel.setFocusedElement(FocusedElement.PASTE_LIST)
                                    if (currentIndex !in selectedIndexes) {
                                        pasteSelectionViewModel.clickSelectedIndex(currentIndex)
                                    }
                                },
                                onPress = {
                                    pasteSelectionViewModel.clickSelectedIndex(currentIndex, isShiftPressed)
                                },
                                onDoubleTap = {
                                    // Read the StateFlow at activation time. A replacement query can
                                    // enter SEARCHING before Compose has removed the old card, and
                                    // that stale card must never be pasted during that frame.
                                    val currentResult =
                                        pasteSearchViewModel.searchResults.value.getOrNull(currentIndex)
                                    currentResult
                                        ?.takeIf {
                                            canActivateSidePasteItem(
                                                searchState = pasteSearchViewModel.searchState.value,
                                                isShiftPressed = isShiftPressed,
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
                                    isCurrentItemVisible = currentIndex in visibleSearchItemIndexes,
                                )
                            }
                        }

                        if (index == searchResult.size - 1) {
                            Spacer(modifier = Modifier.width(appSizeValue.sideSearchPaddingSize))
                        }
                    }

                    if (!loadAll) {
                        item(key = "loading_indicator") {
                            Box(
                                modifier =
                                    Modifier
                                        .width(appSizeValue.sidePasteSize.width)
                                        .fillMaxHeight(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Center,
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
                }
            }

            when (searchState) {
                PasteSearchState.SEARCHING -> {
                    // Replacement queries must not leave stale results mounted: Enter, Ctrl+1..9,
                    // pointer activation and accessibility actions must all wait for the matching
                    // result set. Limit-only requests use LOADING_MORE below instead.
                    SearchFeedbackState(
                        title = copywriter.getText("searching_clipboard_history"),
                        supportingText = copywriter.getText("searching_clipboard_history_desc"),
                        modifier = Modifier.testTag("uios.querying-state"),
                    )
                }

                PasteSearchState.LOADING_MORE -> Unit

                PasteSearchState.ERROR -> {
                    RecoverableErrorView(
                        onRetry = {
                            pasteSearchViewModel.retrySearch()
                            pasteSelectionViewModel.requestSearchInputFocus()
                        },
                    )
                }

                PasteSearchState.READY -> {
                    if (searchResult.isEmpty()) {
                        PasteEmptyScreenView()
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
                            .offset(y = medium)
                            .draggable(
                                orientation = Orientation.Horizontal,
                                state =
                                    rememberDraggableState { delta ->
                                        coroutineScope.launch(CoroutineName("ScrollPaste")) {
                                            searchListState.scrollBy(-delta)
                                        }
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
                                    AppUIColors.searchSecondary.copy(alpha = 0.75f)
                                } else {
                                    Color.Transparent
                                },
                            hoverColor =
                                AppUIColors.searchSecondary,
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

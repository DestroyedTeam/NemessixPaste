package com.destroyedteam.nemessixpaste.ui.model

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.MacAppWindowManager
import com.destroyedteam.nemessixpaste.paste.MacShelfPasteDecisionController
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PasteSelectionViewModel(
    private val appWindowManager: DesktopAppWindowManager,
    private val pasteboardService: PasteboardService,
    private val searchViewModel: PasteSearchViewModel,
    private val macPasteDecisionController: MacShelfPasteDecisionController? = null,
) : ViewModel() {

    /** Set by SidePasteboardContentView so [resetToTop] can scroll the shelf back to index 0. */
    var searchListState: LazyListState? = null

    private val selectionLock = Any()

    private val _focusedElement: MutableStateFlow<FocusedElement> =
        MutableStateFlow(FocusedElement.PASTE_LIST)

    val focusedElement: StateFlow<FocusedElement> = _focusedElement

    private val _selectedIndexes = MutableStateFlow(listOf(0))

    // Monotonic epoch incremented only by explicit navigation/reset actions so passive list
    // mutations (wheel pagination growth or background head insertions while scrolled away) do
    // not re-trigger the shelf scroll coordinator and yank the viewport back to index 0.
    private var _selectionScrollEpoch by mutableIntStateOf(0)
    internal val selectionScrollEpoch: Int
        get() = _selectionScrollEpoch

    // Kept eagerly and synchronously normalized across macOS, Windows, and Linux so Frame 1 of an
    // opening SearchWindow always observes listOf(0) when searchResults is non-empty, even when
    // no prior collector (such as macOS's paste decision controller) was subscribed while hidden.
    private val _normalizedSelectedIndexes =
        MutableStateFlow(
            normalizeSelectedIndexes(_selectedIndexes.value, searchViewModel.searchResults.value.size),
        )

    val selectedIndexes: StateFlow<List<Int>> = _normalizedSelectedIndexes.asStateFlow()

    private val _uiEvent = MutableSharedFlow<UIEvent>()
    val uiEvent = _uiEvent.asSharedFlow()

    init {
        // Keep both the private navigation source and public normalized flow up to date as results
        // arrive, shrink, or empty while the shelf is hidden. Normalizing only on collection would
        // leave a 1-frame empty window on Windows/Linux and could let pagination resurrect a stale
        // out-of-range index.
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            searchViewModel.searchResults.collect {
                syncSelectionForLatestResults()
            }
        }
    }

    private fun syncSelectionForLatestResults() {
        synchronized(selectionLock) {
            val resultSize = searchViewModel.searchResults.value.size
            val normalized = normalizeSelectedIndexes(_selectedIndexes.value, resultSize)
            if (normalized != _selectedIndexes.value) {
                _selectedIndexes.value = normalized
            }
            if (normalized != _normalizedSelectedIndexes.value) {
                _normalizedSelectedIndexes.value = normalized
            }
        }
    }

    private fun updateRawSelection(transform: (currentNormalized: List<Int>, resultSize: Int) -> List<Int>?) {
        synchronized(selectionLock) {
            val resultSize = searchViewModel.searchResults.value.size
            val currentNormalized = normalizeSelectedIndexes(_selectedIndexes.value, resultSize)
            val nextRaw = transform(currentNormalized, resultSize) ?: return
            _selectedIndexes.value = nextRaw
            val nextNormalized = normalizeSelectedIndexes(nextRaw, resultSize)
            if (nextNormalized != _normalizedSelectedIndexes.value) {
                _normalizedSelectedIndexes.value = nextNormalized
            }
            _selectionScrollEpoch++
        }
    }

    fun requestPasteListFocus() {
        _focusedElement.value = FocusedElement.PASTE_LIST
        viewModelScope.launch { _uiEvent.emit(RequestPasteListFocus) }
    }

    fun requestSearchInputFocus() {
        _focusedElement.value = FocusedElement.SEARCH_INPUT
        viewModelScope.launch { _uiEvent.emit(RequestSearchInputFocus) }
    }

    fun selectPrev() {
        updateRawSelection { indexes, _ ->
            if (indexes.isEmpty()) {
                null
            } else {
                listOf((indexes.min() - 1).coerceAtLeast(0))
            }
        }
    }

    fun selectNext() {
        updateRawSelection { indexes, resultSize ->
            if (resultSize == 0 || indexes.isEmpty()) {
                null
            } else {
                listOf((indexes.max() + 1).coerceAtMost(resultSize - 1))
            }
        }
    }

    fun setFocusedElement(focusedElement: FocusedElement) {
        _focusedElement.value = focusedElement
    }

    fun restorePasteListFocusAfterInlineEditor() {
        // Saving a title is asynchronous. Restore recall focus only if the editor still owns
        // logical focus; a command/search control selected while the save was in flight wins.
        if (_focusedElement.compareAndSet(FocusedElement.INLINE_EDITOR, FocusedElement.PASTE_LIST)) {
            viewModelScope.launch { _uiEvent.emit(RequestPasteListFocus) }
        }
    }

    fun initSelectIndex() {
        updateRawSelection { _, _ -> listOf(0) }
    }

    /**
     * Reset the search list back to the newest item: select index 0 and request a scroll to the
     * top.
     *
     * Must be driven from a composable that stays in the composition while the search window is
     * hidden (e.g. SearchWindow). The window content's own composition is paused while the window
     * is invisible, so effects inside it never observe the hide/show transition and cannot reliably
     * reset on reopen. Requesting the scroll rather than awaiting [LazyListState.scrollToItem]
     * keeps opening the window's focus path synchronous; LazyListState applies the request during
     * its next measure pass.
     */
    fun resetToTop() {
        updateRawSelection { _, _ -> listOf(0) }
        searchListState?.requestScrollToItem(0)
    }

    fun clickSelectedIndex(
        selectedIndex: Int,
        isShiftPressed: Boolean = false,
    ) {
        updateRawSelection { list, _ ->
            if (isShiftPressed) {
                when {
                    selectedIndex in list -> {
                        if (list.size > 1) {
                            list.filter { it != selectedIndex }
                        } else {
                            list
                        }
                    }
                    else -> list + selectedIndex
                }
            } else {
                listOf(selectedIndex)
            }
        }
        requestPasteListFocus()
    }

    internal fun currentSelectionIndexes(): List<Int> =
        synchronized(selectionLock) {
            normalizeSelectedIndexes(_selectedIndexes.value, searchViewModel.searchResults.value.size)
        }

    fun createPasteAction(): suspend () -> Unit {
        val resultsSnapshot = searchViewModel.searchResults.value
        val normalizedIndexes =
            synchronized(selectionLock) {
                normalizeSelectedIndexes(_selectedIndexes.value, resultsSnapshot.size).also { normalized ->
                    _selectedIndexes.value = normalized
                    if (normalized != _normalizedSelectedIndexes.value) {
                        _normalizedSelectedIndexes.value = normalized
                    }
                }
            }
        val pasteDataList = selectedPasteDataSnapshot(resultsSnapshot, normalizedIndexes)
        if (pasteDataList.isEmpty()) return {}
        return createPasteAction(pasteDataList)
    }

    fun createPasteAction(pasteData: PasteData): suspend () -> Unit = createPasteAction(listOf(pasteData))

    private fun createPasteAction(pasteDataList: List<PasteData>): suspend () -> Unit {
        val preparePaste: suspend (
            Int,
            com.destroyedteam.nemessixpaste.paste.PasteboardCommit,
        ) -> Boolean = { index, commit ->
            withContext(ioDispatcher) {
                pasteboardService
                    .tryWritePasteboard(
                        pasteData = pasteDataList[index],
                        localOnly = true,
                        updateCreateTime = true,
                        commit = commit,
                    ).getOrNull() != null
            }
        }
        val originalAction =
            (appWindowManager as? MacAppWindowManager)?.createSearchPasteActionWithInterop(
                pasteDataList = pasteDataList,
                preparePaste = preparePaste,
                onInteropDelivered = { pasteboardService.updatePasteRecency(it) },
            ) ?: appWindowManager.createSearchPasteAction(pasteDataList.size, preparePaste)
        // B1 is a single aggregated entry choice, NOT a multi-record filter or batch policy.
        return if (pasteDataList.size == 1 && macPasteDecisionController != null) {
            macPasteDecisionController.createPasteAction(pasteDataList.single(), originalAction = originalAction)
        } else {
            originalAction
        }
    }

    // Compatibility for non-UI callers. UI entry points freeze the action before launch.
    suspend fun toPaste() = createPasteAction()()

    suspend fun toPaste(pasteData: PasteData) = createPasteAction(pasteData)()
}

internal fun normalizeSelectedIndexes(
    indexes: List<Int>,
    resultSize: Int,
): List<Int> {
    if (resultSize <= 0) return emptyList()

    val validIndexes = indexes.filter { it in 0..<resultSize }
    if (validIndexes.isNotEmpty()) return validIndexes

    // If the selected tail item is deleted, keep navigation near that location rather than
    // jumping all the way back to the newest item. A replacement query/open explicitly calls
    // initSelectIndex/resetToTop and therefore still starts from the first available result.
    val nearestRemainingIndex = indexes.lastOrNull()?.coerceIn(0, resultSize - 1) ?: 0
    return listOf(nearestRemainingIndex)
}

internal fun selectedPasteDataSnapshot(
    results: List<PasteData>,
    indexes: List<Int>,
): List<PasteData> = indexes.mapNotNull(results::getOrNull)

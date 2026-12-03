package com.destroyedteam.nemessixpaste.ui.model

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Density
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.paste.MacShelfPasteDecisionController
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PasteSelectionViewModel(
    private val appWindowManager: DesktopAppWindowManager,
    private val pasteboardService: PasteboardService,
    private val searchViewModel: PasteSearchViewModel,
    private val macPasteDecisionController: MacShelfPasteDecisionController? = null,
) : ViewModel() {

    /** Set by SidePasteboardContentView so BubbleWindow can read item positions. */
    var searchListState: LazyListState? = null

    /**
     * Monitor density of the SearchWindow hosting [searchListState].
     * BubbleWindow lives at ApplicationScope where LocalDensity reflects the primary display,
     * so mixed-DPI multi-monitor setups rely on this to convert LazyRow pixel offsets accurately.
     */
    var searchListDensity: Density? by mutableStateOf(null)

    private val _focusedElement: MutableStateFlow<FocusedElement> =
        MutableStateFlow(FocusedElement.PASTE_LIST)

    val focusedElement: StateFlow<FocusedElement> = _focusedElement

    private val _selectedIndexes = MutableStateFlow(listOf(0))

    val selectedIndexes: StateFlow<List<Int>> =
        combine(
            searchViewModel.searchResults,
            _selectedIndexes,
        ) { results, indexes ->
            normalizeSelectedIndexes(indexes, results.size)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = normalizeSelectedIndexes(_selectedIndexes.value, searchViewModel.searchResults.value.size),
        )

    private val _uiEvent = MutableSharedFlow<UIEvent>()
    val uiEvent = _uiEvent.asSharedFlow()

    init {
        // Keep the private navigation source normalized as results are deleted, replaced, or
        // temporarily emptied. Normalizing only the public derived flow would look correct until
        // pagination made a formerly out-of-range stale index valid again and moved selection.
        viewModelScope.launch {
            searchViewModel.searchResults.collect { results ->
                val normalized = normalizeSelectedIndexes(_selectedIndexes.value, results.size)
                if (normalized != _selectedIndexes.value) {
                    _selectedIndexes.value = normalized
                }
            }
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
        val indexes =
            normalizeSelectedIndexes(
                indexes = _selectedIndexes.value,
                resultSize = searchViewModel.searchResults.value.size,
            )
        if (indexes.isEmpty()) return
        _selectedIndexes.value = listOf((indexes.min() - 1).coerceAtLeast(0))
    }

    fun selectNext() {
        val resultSize = searchViewModel.searchResults.value.size
        if (resultSize == 0) return
        val indexes = normalizeSelectedIndexes(_selectedIndexes.value, resultSize)
        if (indexes.isEmpty()) return
        _selectedIndexes.value = listOf((indexes.max() + 1).coerceAtMost(resultSize - 1))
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
        _selectedIndexes.value = listOf(0)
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
        _selectedIndexes.value = listOf(0)
        searchListState?.requestScrollToItem(0)
    }

    fun clickSelectedIndex(
        selectedIndex: Int,
        isShiftPressed: Boolean = false,
    ) {
        _selectedIndexes.value =
            if (isShiftPressed) {
                val list =
                    normalizeSelectedIndexes(
                        indexes = _selectedIndexes.value,
                        resultSize = searchViewModel.searchResults.value.size,
                    )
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
        requestPasteListFocus()
    }

    internal fun currentSelectionIndexes(): List<Int> =
        normalizeSelectedIndexes(_selectedIndexes.value, searchViewModel.searchResults.value.size)

    fun createPasteAction(): suspend () -> Unit {
        val resultsSnapshot = searchViewModel.searchResults.value
        val normalizedIndexes = normalizeSelectedIndexes(_selectedIndexes.value, resultsSnapshot.size)
        _selectedIndexes.value = normalizedIndexes
        val pasteDataList = selectedPasteDataSnapshot(resultsSnapshot, normalizedIndexes)
        if (pasteDataList.isEmpty()) return {}
        return createPasteAction(pasteDataList)
    }

    fun createPasteAction(pasteData: PasteData): suspend () -> Unit = createPasteAction(listOf(pasteData))

    private fun createPasteAction(pasteDataList: List<PasteData>): suspend () -> Unit {
        val originalAction =
            appWindowManager.createSearchPasteAction(pasteDataList.size) { index, commit ->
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

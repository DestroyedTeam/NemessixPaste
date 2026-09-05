package com.destroyedteam.nemessixpaste.ui.model

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteTag
import com.destroyedteam.nemessixpaste.utils.getDateUtils
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile

enum class PasteSearchState {
    SEARCHING,
    LOADING_MORE,
    READY,
    ERROR,
}

abstract class PasteSearchViewModel : ViewModel() {

    companion object {
        const val QUERY_BATCH_SIZE = 50
        const val LOAD_MORE_THROTTLE_MS = 500L
        const val SEARCH_DEBOUNCE_MS = 150L
    }

    private val _inputSearch = MutableStateFlow("")

    val inputSearch: StateFlow<String> = _inputSearch.asStateFlow()

    private val _searchBaseParams =
        MutableStateFlow(
            SearchBaseParams(
                pasteTypeList = listOf(),
                sort = true,
                tag = null,
                limit = QUERY_BATCH_SIZE,
            ),
        )

    val searchBaseParams: StateFlow<SearchBaseParams> = _searchBaseParams.asStateFlow()

    private val _loadAll = MutableStateFlow(false)

    val loadAll: StateFlow<Boolean> = _loadAll.asStateFlow()

    private val _searchState = MutableStateFlow(PasteSearchState.READY)

    val searchState: StateFlow<PasteSearchState> = _searchState.asStateFlow()

    private val _resolvedRequestFingerprint = MutableStateFlow<SearchRequestFingerprint?>(null)

    val resolvedRequestFingerprint: StateFlow<SearchRequestFingerprint?> =
        _resolvedRequestFingerprint.asStateFlow()

    abstract val convertTerm: (String) -> List<String>

    @Volatile
    private var lastLoadTime = 0L
    private var pendingLoadJob: Job? = null

    private val dateUtils = getDateUtils()

    @OptIn(FlowPreview::class)
    internal val searchRequests =
        combine(
            // Clearing the query should reveal the recent history without waiting. Keep a
            // short debounce for non-empty input so rapid typing only starts the latest search.
            _inputSearch.debounce { input ->
                if (input.isEmpty()) 0L else SEARCH_DEBOUNCE_MS
            },
            _searchBaseParams,
        ) { inputSearch, searchBaseParams ->
            val searchTerms = convertTerm(inputSearch)

            SearchRequestEnvelope(
                fingerprint =
                    SearchRequestFingerprint(
                        rawInput = inputSearch,
                        pasteTypeList = searchBaseParams.pasteTypeList.toList(),
                        sort = searchBaseParams.sort,
                        tag = searchBaseParams.tag,
                    ),
                params =
                    SearchParams(
                        searchTerms = searchTerms,
                        pasteTypeList = searchBaseParams.pasteTypeList,
                        sort = searchBaseParams.sort,
                        tag = searchBaseParams.tag,
                        limit = searchBaseParams.limit,
                    ),
            )
        }

    val searchParams = searchRequests.map { request -> request.params }

    abstract val tagList: StateFlow<List<PasteTag>>

    abstract val searchResults: StateFlow<List<PasteData>>

    abstract fun retrySearch()

    protected fun updateSearchState(state: PasteSearchState) {
        _searchState.value = state
    }

    /**
     * Marks a user-visible query transition before the debounced database request starts.
     * Marketing/demo search models can resolve synchronously and override this hook.
     */
    protected open fun onSearchRequested() {
        clearResolvedSearchRequest()
        updateSearchState(PasteSearchState.SEARCHING)
    }

    /** Keeps already-resolved results actionable while only the result limit is expanding. */
    protected open fun onLoadMoreRequested() {
        updateSearchState(PasteSearchState.LOADING_MORE)
    }

    fun currentRequestFingerprint(): SearchRequestFingerprint {
        val currentBaseParams = _searchBaseParams.value
        return SearchRequestFingerprint(
            rawInput = _inputSearch.value,
            pasteTypeList = currentBaseParams.pasteTypeList.toList(),
            sort = currentBaseParams.sort,
            tag = currentBaseParams.tag,
        )
    }

    /** Prevents an older database flow from resolving a newer, still-debouncing query. */
    internal fun isCurrentSearchRequest(request: SearchRequestEnvelope): Boolean {
        val currentBaseParams = _searchBaseParams.value
        return request.fingerprint == currentRequestFingerprint() &&
            request.params ==
            SearchParams(
                searchTerms = convertTerm(_inputSearch.value),
                pasteTypeList = currentBaseParams.pasteTypeList,
                sort = currentBaseParams.sort,
                tag = currentBaseParams.tag,
                limit = currentBaseParams.limit,
            )
    }

    protected fun markSearchResolved(fingerprint: SearchRequestFingerprint) {
        _resolvedRequestFingerprint.value = fingerprint
    }

    protected fun clearResolvedSearchRequest() {
        _resolvedRequestFingerprint.value = null
    }

    fun updateInputSearch(input: String) {
        val currentBaseParams = _searchBaseParams.value
        val changesRequest =
            input != _inputSearch.value || currentBaseParams.limit != QUERY_BATCH_SIZE
        when {
            changesRequest -> onSearchRequested()
            _searchState.value == PasteSearchState.ERROR -> retrySearch()
        }
        _inputSearch.value = input
        pendingLoadJob?.cancel()
        _searchBaseParams.value =
            currentBaseParams.copy(
                limit = QUERY_BATCH_SIZE,
            )
        _loadAll.value = false
    }

    fun switchSort() {
        onSearchRequested()
        _searchBaseParams.value =
            _searchBaseParams.value.copy(
                sort = !_searchBaseParams.value.sort,
            )
    }

    fun updatePasteType(pasteTypeList: List<Int>) {
        val currentBaseParams = _searchBaseParams.value
        val changesRequest =
            pasteTypeList != currentBaseParams.pasteTypeList ||
                currentBaseParams.limit != QUERY_BATCH_SIZE
        if (changesRequest) onSearchRequested()
        pendingLoadJob?.cancel()
        _searchBaseParams.value =
            currentBaseParams.copy(
                pasteTypeList = pasteTypeList,
                limit = QUERY_BATCH_SIZE,
            )
        _loadAll.value = false
    }

    fun updateTag(tag: Long?) {
        val currentBaseParams = _searchBaseParams.value
        val nextTag = if (currentBaseParams.tag != tag) tag else null
        val changesRequest =
            nextTag != currentBaseParams.tag || currentBaseParams.limit != QUERY_BATCH_SIZE
        when {
            changesRequest -> onSearchRequested()
            _searchState.value == PasteSearchState.ERROR -> retrySearch()
        }
        pendingLoadJob?.cancel()
        _searchBaseParams.value =
            currentBaseParams.copy(
                tag = nextTag,
                limit = QUERY_BATCH_SIZE,
            )
        _loadAll.value = false
    }

    fun tryAddLimit() {
        if (_loadAll.value) return
        if (_searchState.value != PasteSearchState.READY) return
        if (pendingLoadJob?.isActive == true) return

        pendingLoadJob =
            viewModelScope.launch {
                val elapsed = dateUtils.nowEpochMilliseconds() - lastLoadTime
                if (elapsed < LOAD_MORE_THROTTLE_MS) {
                    delay(LOAD_MORE_THROTTLE_MS - elapsed)
                }

                if (!_loadAll.value && _searchState.value == PasteSearchState.READY) {
                    lastLoadTime = dateUtils.nowEpochMilliseconds()
                    onLoadMoreRequested()
                    _searchBaseParams.value =
                        _searchBaseParams.value.copy(
                            limit = _searchBaseParams.value.limit + QUERY_BATCH_SIZE,
                        )
                }
            }
    }

    fun checkLoadAll(size: Int) {
        if (size < _searchBaseParams.value.limit) {
            _loadAll.value = true
        }
    }

    fun resetSearch() {
        val currentBaseParams = _searchBaseParams.value
        val changesRequest =
            _inputSearch.value.isNotEmpty() ||
                currentBaseParams.pasteTypeList.isNotEmpty() ||
                !currentBaseParams.sort ||
                currentBaseParams.tag != null ||
                currentBaseParams.limit != QUERY_BATCH_SIZE
        when {
            changesRequest -> onSearchRequested()
            _searchState.value == PasteSearchState.ERROR -> retrySearch()
        }
        _inputSearch.value = ""
        pendingLoadJob?.cancel()
        _searchBaseParams.value =
            currentBaseParams.copy(
                pasteTypeList = listOf(),
                sort = true,
                tag = null,
                limit = QUERY_BATCH_SIZE,
            )
        _loadAll.value = false
    }
}

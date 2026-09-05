package com.destroyedteam.nemessixpaste.ui.model

import androidx.lifecycle.viewModelScope
import com.destroyedteam.nemessixpaste.db.paste.QueryPasteTag
import com.destroyedteam.nemessixpaste.db.paste.SearchPasteData
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteTag
import com.destroyedteam.nemessixpaste.paste.SearchContentService
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update

class GeneralPasteSearchViewModel(
    private val searchPasteData: SearchPasteData,
    queryPasteTag: QueryPasteTag,
    private val searchContentService: SearchContentService,
) : PasteSearchViewModel() {

    private val logger = KotlinLogging.logger {}

    private val retryGeneration = MutableStateFlow(0L)

    init {
        updateSearchState(PasteSearchState.SEARCHING)
    }

    override val convertTerm: (String) -> List<String> = searchContentService::createSearchTerms

    override val tagList: StateFlow<List<PasteTag>> =
        queryPasteTag
            .getAllTagsFlow()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = listOf(),
            )

    @OptIn(ExperimentalCoroutinesApi::class)
    override val searchResults: StateFlow<List<PasteData>> =
        combine(
            // Do not deduplicate the converted SearchParams here. Two different raw inputs can
            // intentionally normalize to the same terms (for example, "foo" and "foo "). The
            // input path has already exposed SEARCHING for that user action, so suppressing this
            // emission would leave the shelf stuck in SEARCHING with no request able to resolve
            // it. MutableStateFlow already suppresses exact raw-input/base-param no-ops.
            searchRequests,
            retryGeneration,
        ) { request, _ -> request }
            .flatMapLatest { request ->
                val params = request.params
                logger.info { "to searchPasteDataFlow $params" }
                flow {
                    emitAll(
                        searchPasteData.searchPasteDataFlow(
                            searchTerms = params.searchTerms,
                            sort = params.sort,
                            pasteTypeList = params.pasteTypeList,
                            tag = params.tag,
                            limit = params.limit,
                        ),
                    )
                }.onStart {
                    // A limit-only request keeps the already loaded page visible and actionable.
                    // Every replacement request is marked SEARCHING synchronously by the base
                    // mutator before its debounced params arrive here.
                    if (
                        searchState.value != PasteSearchState.LOADING_MORE ||
                        !isCurrentSearchRequest(request)
                    ) {
                        updateSearchState(PasteSearchState.SEARCHING)
                    }
                }.map { pasteDataList ->
                    // Use pre-filter size for pagination: the SQL query already excludes
                    // deleted items (pasteState != -1). isValid() only catches items that
                    // became invalid after the query returned (e.g., concurrent deletion
                    // or corrupted content), which is rare.
                    if (isCurrentSearchRequest(request)) {
                        checkLoadAll(pasteDataList.size)
                    }
                    // distinctBy: id is the table's primary key, so healthy SQL can't
                    // duplicate it — but the Android cursor-reading layer below SQL has
                    // demonstrably emitted corrupted rows (mobile 2.1.5), and a duplicate
                    // id crashes lazy layouts keyed by id downstream.
                    // checkLoadAll must stay on the pre-dedup size: it answers "did the
                    // query hit its LIMIT"; the deduped size would read as "exhausted"
                    // whenever a duplicate shrinks a full page, permanently stopping
                    // pagination and hiding the tail of the history.
                    pasteDataList
                        .filter { it.isValid() }
                        .distinctBy { it.id }
                }.transform { pasteDataList ->
                    // Flow emission is synchronous with stateIn's collector: publish the matching
                    // result value before enabling paste actions. This removes the otherwise-small
                    // READY-with-old-results window between independent StateFlows.
                    if (isCurrentSearchRequest(request)) {
                        emit(pasteDataList)
                        markSearchResolved(request.fingerprint)
                        updateSearchState(PasteSearchState.READY)
                    }
                }.catch { error ->
                    if (error is CancellationException) throw error
                    logger.error(error) { "Failed to search clipboard history" }
                    if (isCurrentSearchRequest(request)) {
                        updateSearchState(PasteSearchState.ERROR)
                    }
                }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = listOf(),
            )

    override fun retrySearch() {
        clearResolvedSearchRequest()
        updateSearchState(PasteSearchState.SEARCHING)
        retryGeneration.update { generation -> generation + 1 }
    }
}

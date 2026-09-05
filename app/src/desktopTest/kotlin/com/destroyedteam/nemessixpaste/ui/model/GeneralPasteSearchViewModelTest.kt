package com.destroyedteam.nemessixpaste.ui.model

import com.destroyedteam.nemessixpaste.db.paste.QueryPasteTag
import com.destroyedteam.nemessixpaste.db.paste.SearchPasteData
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteTag
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.SearchContentService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class GeneralPasteSearchViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private open class FakeSearchPasteData(
        private val results: List<PasteData>,
    ) : SearchPasteData {
        override suspend fun searchPasteData(
            searchTerms: List<String>,
            local: Boolean?,
            pasteTypeList: List<Int>,
            sort: Boolean,
            tag: Long?,
            limit: Int,
        ): List<PasteData> = results

        override fun searchPasteDataFlow(
            searchTerms: List<String>,
            local: Boolean?,
            pasteTypeList: List<Int>,
            sort: Boolean,
            tag: Long?,
            limit: Int,
        ): Flow<List<PasteData>> = flowOf(results)

        override suspend fun searchBySource(source: String): List<PasteData> = listOf()
    }

    private object FakeQueryPasteTag : QueryPasteTag {
        override fun getAllTagsFlow(): Flow<List<PasteTag>> = flowOf(listOf())
    }

    private object FakeSearchContentService : SearchContentService {
        override fun createSearchContent(
            source: String?,
            searchContentList: List<String>,
        ): String = searchContentList.joinToString(" ")

        override fun createSearchTerms(queryString: String): List<String> =
            queryString
                .trim()
                .split("\\s+".toRegex())
                .filterNot { it.isEmpty() }
    }

    private fun pasteData(id: Long) =
        PasteData(
            id = id,
            appInstanceId = "test-instance",
            pasteCollection = PasteCollection(emptyList()),
            pasteType = PasteType.TEXT_TYPE.type,
            size = 1,
            hash = "hash-$id",
        )

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `searchResults drops rows with duplicate ids`() =
        runTest {
            val vm =
                GeneralPasteSearchViewModel(
                    FakeSearchPasteData(listOf(pasteData(1), pasteData(1), pasteData(2))),
                    FakeQueryPasteTag,
                    FakeSearchContentService,
                )

            val job = launch { vm.searchResults.collect {} }
            advanceUntilIdle()

            assertEquals(listOf(1L, 2L), vm.searchResults.value.map { it.id })
            job.cancel()
        }

    @Test
    fun `searchResults passes through unique ids unchanged`() =
        runTest {
            val vm =
                GeneralPasteSearchViewModel(
                    FakeSearchPasteData(listOf(pasteData(3), pasteData(1), pasteData(2))),
                    FakeQueryPasteTag,
                    FakeSearchContentService,
                )

            val job = launch { vm.searchResults.collect {} }
            advanceUntilIdle()

            assertEquals(listOf(3L, 1L, 2L), vm.searchResults.value.map { it.id })
            assertEquals(PasteSearchState.READY, vm.searchState.value)
            job.cancel()
        }

    @Test
    fun `failed search exposes recoverable error and retry reruns the same query`() =
        runTest {
            val expected = listOf(pasteData(7))
            var attempts = 0
            val searchPasteData =
                object : FakeSearchPasteData(expected) {
                    override fun searchPasteDataFlow(
                        searchTerms: List<String>,
                        local: Boolean?,
                        pasteTypeList: List<Int>,
                        sort: Boolean,
                        tag: Long?,
                        limit: Int,
                    ): Flow<List<PasteData>> =
                        flow {
                            attempts++
                            if (attempts == 1) error("recoverable fixture")
                            emit(expected)
                        }
                }
            val vm =
                GeneralPasteSearchViewModel(
                    searchPasteData,
                    FakeQueryPasteTag,
                    FakeSearchContentService,
                )

            val job = launch { vm.searchResults.collect {} }
            advanceUntilIdle()
            assertEquals(PasteSearchState.ERROR, vm.searchState.value)

            vm.retrySearch()
            advanceUntilIdle()

            assertEquals(2, attempts)
            assertEquals(PasteSearchState.READY, vm.searchState.value)
            assertEquals(listOf(7L), vm.searchResults.value.map { it.id })
            job.cancel()
        }

    @Test
    fun `normalized equivalent input still settles the pending search state`() =
        runTest {
            var attempts = 0
            val searchPasteData =
                object : FakeSearchPasteData(listOf(pasteData(9))) {
                    override fun searchPasteDataFlow(
                        searchTerms: List<String>,
                        local: Boolean?,
                        pasteTypeList: List<Int>,
                        sort: Boolean,
                        tag: Long?,
                        limit: Int,
                    ): Flow<List<PasteData>> =
                        flow {
                            attempts++
                            emit(listOf(pasteData(9)))
                        }
                }
            val vm =
                GeneralPasteSearchViewModel(
                    searchPasteData,
                    FakeQueryPasteTag,
                    FakeSearchContentService,
                )
            val job = launch { vm.searchResults.collect {} }
            advanceUntilIdle()

            vm.updateInputSearch("query")
            advanceUntilIdle()
            assertEquals(PasteSearchState.READY, vm.searchState.value)

            // FakeSearchContentService trims, so this produces the same SearchParams as "query".
            // It must nevertheless resolve the SEARCHING state exposed for the raw input change.
            vm.updateInputSearch("query ")
            assertEquals(PasteSearchState.SEARCHING, vm.searchState.value)
            advanceUntilIdle()

            assertEquals(3, attempts)
            assertEquals(PasteSearchState.READY, vm.searchState.value)
            job.cancel()
        }

    @Test
    fun `pagination remains distinct and actionable until the expanded page arrives`() =
        runTest {
            val releaseExpandedPage = CompletableDeferred<Unit>()
            val initialPage = (1L..PasteSearchViewModel.QUERY_BATCH_SIZE.toLong()).map(::pasteData)
            val searchPasteData =
                object : FakeSearchPasteData(initialPage) {
                    override fun searchPasteDataFlow(
                        searchTerms: List<String>,
                        local: Boolean?,
                        pasteTypeList: List<Int>,
                        sort: Boolean,
                        tag: Long?,
                        limit: Int,
                    ): Flow<List<PasteData>> =
                        flow {
                            if (limit > PasteSearchViewModel.QUERY_BATCH_SIZE) {
                                releaseExpandedPage.await()
                            }
                            emit(initialPage)
                        }
                }
            val vm =
                GeneralPasteSearchViewModel(
                    searchPasteData,
                    FakeQueryPasteTag,
                    FakeSearchContentService,
                )
            val job = launch { vm.searchResults.collect {} }
            advanceUntilIdle()
            assertEquals(PasteSearchState.READY, vm.searchState.value)

            vm.tryAddLimit()
            runCurrent()
            assertEquals(PasteSearchState.LOADING_MORE, vm.searchState.value)
            assertEquals(initialPage.map { it.id }, vm.searchResults.value.map { it.id })

            releaseExpandedPage.complete(Unit)
            advanceUntilIdle()
            assertEquals(PasteSearchState.READY, vm.searchState.value)
            job.cancel()
        }

    @Test
    fun `replacement results publish before paste actions become ready`() =
        runTest {
            val initial = pasteData(1)
            val replacement = pasteData(2)
            val searchPasteData =
                object : FakeSearchPasteData(listOf(initial)) {
                    override fun searchPasteDataFlow(
                        searchTerms: List<String>,
                        local: Boolean?,
                        pasteTypeList: List<Int>,
                        sort: Boolean,
                        tag: Long?,
                        limit: Int,
                    ): Flow<List<PasteData>> =
                        flowOf(
                            if (searchTerms == listOf("replacement")) {
                                listOf(replacement)
                            } else {
                                listOf(initial)
                            },
                        )
                }
            val vm =
                GeneralPasteSearchViewModel(
                    searchPasteData,
                    FakeQueryPasteTag,
                    FakeSearchContentService,
                )
            val resultJob = launch { vm.searchResults.collect {} }
            val resultsObservedAtReady = mutableListOf<List<Long>>()
            val stateJob =
                launch {
                    vm.searchState.collect { state ->
                        if (state == PasteSearchState.READY) {
                            resultsObservedAtReady += vm.searchResults.value.map { it.id }
                        }
                    }
                }
            advanceUntilIdle()

            vm.updateInputSearch("replacement")
            assertEquals(PasteSearchState.SEARCHING, vm.searchState.value)
            advanceUntilIdle()

            assertEquals(listOf(2L), resultsObservedAtReady.last())
            assertEquals(listOf(2L), vm.searchResults.value.map { it.id })
            resultJob.cancel()
            stateJob.cancel()
        }
}

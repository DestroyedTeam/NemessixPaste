package com.crosspaste.ui.model

import com.crosspaste.paste.PasteData
import com.crosspaste.paste.PasteTag
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class MarketingPasteSearchViewModel(
    marketingPasteData: MarketingPasteData,
) : PasteSearchViewModel() {
    override val convertTerm: (String) -> List<String> = { inputSearch ->
        inputSearch
            .trim()
            .lowercase()
            .split("\\s+".toRegex())
            .filterNot { it.isEmpty() }
            .distinct()
    }

    override val tagList: StateFlow<List<PasteTag>> =
        MutableStateFlow(listOf())

    override val searchResults: StateFlow<List<PasteData>> =
        MutableStateFlow(marketingPasteData.getPasteDataList())

    override fun retrySearch() {
        updateSearchState(PasteSearchState.READY)
    }

    override fun onSearchRequested() {
        updateSearchState(PasteSearchState.READY)
    }

    override fun onLoadMoreRequested() {
        // Marketing data is an in-memory fixed list; there is no asynchronous next page.
        updateSearchState(PasteSearchState.READY)
    }
}

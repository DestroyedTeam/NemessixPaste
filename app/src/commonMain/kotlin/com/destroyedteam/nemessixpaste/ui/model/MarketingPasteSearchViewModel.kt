package com.destroyedteam.nemessixpaste.ui.model

import androidx.lifecycle.viewModelScope
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteTag
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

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

    init {
        // The marketing list is already in memory, but it still participates in the same exact
        // request handshake as the real database model. READY without a matching resolved
        // fingerprint would otherwise leave recall navigation queued forever.
        markSearchResolved(currentRequestFingerprint())
        viewModelScope.launch {
            searchRequests.collect { request ->
                if (isCurrentSearchRequest(request)) {
                    markSearchResolved(request.fingerprint)
                    updateSearchState(PasteSearchState.READY)
                }
            }
        }
    }

    override fun retrySearch() {
        clearResolvedSearchRequest()
        updateSearchState(PasteSearchState.SEARCHING)
        markSearchResolved(currentRequestFingerprint())
        updateSearchState(PasteSearchState.READY)
    }

    override fun onLoadMoreRequested() {
        // Marketing data is an in-memory fixed list; there is no asynchronous next page.
        markSearchResolved(currentRequestFingerprint())
        updateSearchState(PasteSearchState.READY)
    }
}

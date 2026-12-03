package com.destroyedteam.nemessixpaste.paste.composite

import com.destroyedteam.nemessixpaste.paste.PasteData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class CollectorState(
    val active: Boolean = false,
    val items: List<PasteData> = emptyList(),
)

/**
 * Collector / Append Mode basket: while active, consecutive copies across any apps accumulate
 * sequentially into a single live basket until the user finishes & merges them into a unified
 * composite clip.
 */
class CompositeCollectorService(
    private val compositeClipboardService: CompositeClipboardService,
) {

    private val _state = MutableStateFlow(CollectorState())
    val state: StateFlow<CollectorState> = _state.asStateFlow()

    fun start() {
        _state.update { it.copy(active = true) }
    }

    fun stop() {
        _state.update { it.copy(active = false) }
    }

    fun toggle(): Boolean {
        var nowActive = false
        _state.update { current ->
            nowActive = !current.active
            current.copy(active = nowActive)
        }
        return nowActive
    }

    fun clear() {
        _state.value = CollectorState(active = false, items = emptyList())
    }

    fun append(pasteData: PasteData): Boolean {
        var appended = false
        _state.update { current ->
            if (!current.active) return@update current
            if (current.items.any { it.id > 0 && it.id == pasteData.id }) return@update current
            appended = true
            current.copy(items = current.items + pasteData)
        }
        return appended
    }

    fun removeAt(index: Int) {
        _state.update { current ->
            if (index !in current.items.indices) return@update current
            val mutable = current.items.toMutableList()
            mutable.removeAt(index)
            current.copy(items = mutable)
        }
    }

    fun finishAndMerge(appInstanceId: String): Result<PasteData> {
        val snapshot = _state.value.items
        val merged = compositeClipboardService.mergeIntoComposite(snapshot, appInstanceId)
        if (merged.isSuccess) {
            _state.value = CollectorState(active = false, items = emptyList())
        }
        return merged
    }
}

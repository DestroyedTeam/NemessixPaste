package com.destroyedteam.nemessixpaste.app

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext

/** Resolve process/file metadata away from the UI collector; never publish a superseded lookup. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun <T> StateFlow<T>.resolveWindowsTargetLabels(
    dispatcher: CoroutineDispatcher,
    lookup: (T) -> String?,
): Flow<String?> =
    mapLatest { target -> target to withContext(dispatcher) { lookup(target) } }
        .buffer(0)
        .transform { (target, label) ->
            if (target == value) emit(label)
        }

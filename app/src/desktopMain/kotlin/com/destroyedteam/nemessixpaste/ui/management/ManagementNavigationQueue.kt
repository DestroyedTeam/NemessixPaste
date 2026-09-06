package com.destroyedteam.nemessixpaste.ui.management

import com.destroyedteam.nemessixpaste.ui.NavigateAndClearStack
import com.destroyedteam.nemessixpaste.ui.NavigationEvent
import com.destroyedteam.nemessixpaste.ui.Route
import kotlinx.coroutines.channels.Channel

/** The same actor orders both navigation and reveal, even before the first NavHost mount. */
internal class ManagementNavigationQueue {
    private data class Request(
        val event: NavigationEvent?,
        val reveal: (() -> Unit)?,
    )

    private val requests = Channel<Request>(Channel.UNLIMITED)

    fun enqueue(
        event: NavigationEvent?,
        reveal: (() -> Unit)? = null,
    ) {
        check(requests.trySend(Request(event, reveal)).isSuccess)
    }

    suspend fun dispatchNext(
        safeRoute: () -> Route,
        apply: (NavigationEvent) -> Unit,
    ) {
        val request = requests.receive()
        apply(request.event ?: NavigateAndClearStack(safeRoute()))
        // Never expose the old route if navigation failed. No sleep or polling is needed.
        request.reveal?.invoke()
    }
}

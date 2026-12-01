package com.destroyedteam.nemessixpaste.paste

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One consumer and a bounded waiting queue; capture backpressure never blocks the UI thread. */
internal class BoundedClipboardConsumer(
    scope: CoroutineScope,
    capacity: Int = 2,
    private val onFailure: (Exception) -> Unit,
) {
    private val tasks = Channel<suspend () -> Unit>(capacity)
    private val worker =
        scope.launch(CoroutineName("BoundedClipboardConsumer")) {
            for (task in tasks) {
                try {
                    task()
                } catch (cancelled: CancellationException) {
                    // A single item's timeout is not necessarily cancellation of this worker.
                    currentCoroutineContext().ensureActive()
                    onFailure(cancelled)
                } catch (error: Exception) {
                    onFailure(error)
                }
            }
        }

    suspend fun submit(task: suspend () -> Unit) {
        tasks.send(task)
    }

    suspend fun close(gracePeriodMillis: Long = 3_000) {
        require(gracePeriodMillis > 0)
        tasks.close()
        if (withTimeoutOrNull(gracePeriodMillis) {
                worker.join()
                true
            } != true
        ) {
            worker.cancel()
        }
    }
}

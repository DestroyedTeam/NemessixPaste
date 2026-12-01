package com.destroyedteam.nemessixpaste.paste

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

@OptIn(ExperimentalCoroutinesApi::class)
class BoundedClipboardConsumerTest {
    @Test
    fun `an individually cancelled conversion cannot strand the capture queue`() =
        runTest {
            val events = mutableListOf<Int>()
            val failures = mutableListOf<Exception>()
            val consumer = BoundedClipboardConsumer(this, onFailure = failures::add)
            consumer.submit { throw CancellationException("cancelled fixture conversion") }
            consumer.submit { events.add(2) }
            consumer.close()
            assertEquals(1, failures.size)
            assertEquals(listOf(2), events)
        }

    @Test
    fun `burst capture applies backpressure and drains in order without parallel consumers`() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val events = mutableListOf<Int>()
            val consumer = BoundedClipboardConsumer(this, capacity = 2) { throw it }
            consumer.submit {
                gate.await()
                events.add(1)
            }
            runCurrent()
            consumer.submit { events.add(2) }
            consumer.submit { events.add(3) }
            val fourth = launch { consumer.submit { events.add(4) } }
            runCurrent()
            assertFalse(fourth.isCompleted)
            assertEquals(emptyList(), events)
            gate.complete(Unit)
            runCurrent()
            consumer.close()
            assertEquals(listOf(1, 2, 3, 4), events)
        }

    @Test
    fun `one failed conversion does not stop later captured entries`() =
        runTest {
            val failures = mutableListOf<Exception>()
            val events = mutableListOf<Int>()
            val consumer = BoundedClipboardConsumer(this, onFailure = failures::add)
            consumer.submit { throw IllegalStateException("fixture") }
            consumer.submit { events.add(2) }
            consumer.close()
            assertEquals(1, failures.size)
            assertEquals(listOf(2), events)
            assertFailsWith<ClosedSendChannelException> { consumer.submit { events.add(3) } }
        }

    @Test
    fun `shutdown has a bounded grace period for stalled conversion`() =
        runTest {
            val consumer = BoundedClipboardConsumer(this) { throw it }
            consumer.submit { awaitCancellation() }
            runCurrent()
            val before = testScheduler.currentTime
            consumer.close(gracePeriodMillis = 50)
            runCurrent()
            assertEquals(50L, testScheduler.currentTime - before)
        }
}

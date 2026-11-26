package com.destroyedteam.nemessixpaste.platform.windows

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WindowsPastePublicationTest {
    @Test
    fun `cancellation during final nonce read prevents enqueue into the unchanged foreground`() {
        var current = true
        var reads = 0
        var dispatches = 0
        assertFalse(
            publishAndDispatchWindowsPaste(
                { current },
                {},
                {
                    reads++
                    if (reads == 2) current = false
                    true
                },
                { true },
                { true },
                {
                    dispatches++
                    true
                },
            ),
        )
        assertEquals(0, dispatches)
    }

    @Test
    fun `retired during nonce validation cannot restore or hide a successor`() {
        var current = true
        var restores = 0
        assertFalse(
            publishAndDispatchWindowsPaste(
                { current },
                {},
                {
                    current = false
                    true
                },
                {
                    restores++
                    true
                },
                { true },
                { true },
            ),
        )
        assertEquals(0, restores)
    }

    @Test
    fun `native hide is retired even if subsequent enqueue fails`() =
        runTest {
            var hidden = false
            var retired = false
            runWindowsPasteSequence(
                1,
                { true },
                { _, commit -> commit.publish {} },
                { _, publication ->
                    publishAndDispatchWindowsPaste({ true }, publication, { true }, {
                        hidden = true
                        true
                    }, { true }, { false })
                },
                {},
                { enqueued ->
                    assertFalse(enqueued)
                    retired = hidden
                },
            )
            assertTrue(retired)
        }

    @Test
    fun `stale queued owner never prepares and cannot replace a new target`() =
        runTest {
            val owner = WindowsPasteOwner()
            val old = owner.claim()
            owner.claim()
            var writes = 0
            runWindowsPasteSequence(
                1,
                { owner.isCurrent(old) },
                { _, commit -> commit.publish { writes++ } },
                { _, publication ->
                    publication()
                    true
                },
                {},
                { if (it) error("must not hide newer window") },
            )
            assertEquals(0, writes)
        }

    @Test
    fun `slow producer after dismiss and reopen cannot publish or hide successor`() =
        runTest {
            val owner = WindowsPasteOwner()
            val old = owner.claim()
            val ready = CompletableDeferred<Unit>()
            var writes = 0
            val job =
                launch {
                    runWindowsPasteSequence(
                        1,
                        { owner.isCurrent(old) },
                        { _, commit ->
                            ready.await()
                            commit.publish { writes++ }
                        },
                        { _, publication ->
                            publication()
                            true
                        },
                        {},
                        { if (it) error("stale finish") },
                    )
                }
            runCurrent()
            owner.claim()
            ready.complete(Unit)
            job.join()
            assertEquals(0, writes)
        }

    @Test
    fun `publication injects before a suspended recency update and never retries`() =
        runTest {
            val dao = CompletableDeferred<Unit>()
            var dispatches = 0
            var finishes = 0
            val job =
                launch {
                    runWindowsPasteSequence(
                        1,
                        { true },
                        { _, commit ->
                            commit.publish {}
                            dao.await()
                            false // DAO failure after native enqueue must not trigger another paste.
                        },
                        { _, publication ->
                            publication()
                            dispatches++
                            true
                        },
                        {},
                        { finishes++ },
                    )
                }
            runCurrent()
            assertEquals(1, dispatches)
            assertEquals(0, finishes)
            dao.complete(Unit)
            job.join()
            assertEquals(1, dispatches)
            assertEquals(1, finishes)
        }

    @Test
    fun `a missing or duplicate commit cannot inject the old clipboard twice`() =
        runTest {
            var dispatches = 0
            runWindowsPasteSequence(1, { true }, { _, _ -> true }, { _, _ ->
                dispatches++
                true
            }, {}, {})
            assertEquals(0, dispatches)
            runWindowsPasteSequence(
                1,
                { true },
                { _, commit ->
                    assertTrue(commit.publish {})
                    assertFalse(commit.publish {})
                    true
                },
                { _, _ ->
                    dispatches++
                    true
                },
                {},
                {},
            )
            assertEquals(1, dispatches)
        }

    @Test
    fun `batch survives its own hide but stops before a newer presentation`() =
        runTest {
            val owner = WindowsPasteOwner()
            val operation = owner.claim()
            var visible = true
            var dispatches = 0
            runWindowsPasteSequence(
                3,
                { afterFirst -> owner.isCurrent(operation) && (visible || afterFirst) },
                { _, commit -> commit.publish {} },
                { _, publication ->
                    publication()
                    visible = false
                    dispatches++
                    true
                },
                { if (dispatches == 2) owner.claim() },
                { if (owner.isCurrent(operation)) error("newer presentation must win") },
            )
            assertEquals(2, dispatches)
        }

    @Test
    fun `batch revalidates after second producer suspends and session locks`() =
        runTest {
            val ready = CompletableDeferred<Unit>()
            var interactive = true
            var writes = 0
            val job =
                launch {
                    runWindowsPasteSequence(
                        2,
                        { interactive },
                        { index, commit ->
                            if (index == 1) ready.await()
                            commit.publish { writes++ }
                        },
                        { _, publication ->
                            publication()
                            true
                        },
                        {},
                        {},
                    )
                }
            runCurrent()
            interactive = false
            ready.complete(Unit)
            job.join()
            assertEquals(1, writes)
        }

    @Test
    fun `cancelled producer cannot publish and releases its coroutine`() =
        runTest {
            val neverReady = CompletableDeferred<Unit>()
            var writes = 0
            val job =
                launch {
                    runWindowsPasteSequence(
                        1,
                        { true },
                        { _, commit ->
                            neverReady.await()
                            commit.publish { writes++ }
                        },
                        { _, publication ->
                            publication()
                            true
                        },
                        {},
                        { if (it) error("not dispatched") },
                    )
                }
            runCurrent()
            job.cancel()
            job.join()
            assertEquals(0, writes)
        }

    @Test
    fun `service Copy or remote writer cannot interleave publication and enqueue`() {
        val coordinator = WindowsPastePublication()
        val published = CountDownLatch(1)
        val secondStarted = CountDownLatch(1)
        val allowDispatch = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first =
                pool.submit<Boolean> {
                    coordinator.exclusive {
                        coordinator.recordWrite(byteArrayOf(1))
                        published.countDown()
                        check(allowDispatch.await(5, TimeUnit.SECONDS))
                        coordinator.writeNonce()!!.contentEquals(byteArrayOf(1))
                    }
                }
            assertTrue(published.await(5, TimeUnit.SECONDS))
            val second =
                pool.submit {
                    secondStarted.countDown()
                    coordinator.exclusive { coordinator.recordWrite(byteArrayOf(2)) }
                }
            assertTrue(secondStarted.await(5, TimeUnit.SECONDS))
            assertFalse(second.isDone)
            allowDispatch.countDown()
            assertTrue(first.get(5, TimeUnit.SECONDS))
            second.get(5, TimeUnit.SECONDS)
            assertTrue(coordinator.exclusive { coordinator.writeNonce()!!.contentEquals(byteArrayOf(2)) })
        } finally {
            allowDispatch.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `clipboard ownership lost before or during focus restoration rejects enqueue`() {
        for (loseBefore in listOf(true, false)) {
            var owned = !loseBefore
            var dispatches = 0
            assertFalse(
                publishAndDispatchWindowsPaste(
                    { true },
                    {},
                    { owned },
                    {
                        owned = false
                        true
                    },
                    { true },
                    {
                        dispatches++
                        true
                    },
                ),
            )
            assertEquals(0, dispatches)
        }
    }

    @Test
    fun `retired identity changed foreground or failed restore reject native enqueue`() {
        for (failure in 0..2) {
            var current = true
            var dispatches = 0
            assertFalse(
                publishAndDispatchWindowsPaste(
                    { current },
                    {},
                    { true },
                    {
                        if (failure == 0) current = false
                        failure != 1
                    },
                    { failure != 2 },
                    {
                        dispatches++
                        true
                    },
                ),
            )
            assertEquals(0, dispatches)
        }
    }

    @Test
    fun `only full nonempty key press and release enqueue counts as dispatched`() {
        assertFalse(windowsPasteInputComplete(0, 0, 0))
        assertFalse(windowsPasteInputComplete(2, 0, 0))
        assertFalse(windowsPasteInputComplete(2, 1, 2))
        assertFalse(windowsPasteInputComplete(2, 2, 1))
        assertTrue(windowsPasteInputComplete(2, 2, 2))
    }
}

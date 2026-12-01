package com.destroyedteam.nemessixpaste.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WindowsTargetLabelsTest {
    @Test
    fun `metadata lookup is not run on the UI collector thread and preserves null`() =
        runBlocking {
            Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { io ->
                val collectorThread = Thread.currentThread()
                for (target in listOf("Editor", null)) {
                    val result =
                        MutableStateFlow(target)
                            .resolveWindowsTargetLabels(io) {
                                assertNotEquals(collectorThread, Thread.currentThread())
                                it
                            }.first()
                    assertEquals(target, result)
                }
            }
        }

    @Test
    fun `a blocked old metadata lookup cannot publish after the target changes`() =
        runTest {
            assertSupersededLookup("new")
        }

    @Test
    fun `clearing the target cannot be overwritten by a blocked old lookup`() =
        runTest {
            assertSupersededLookup(null)
        }

    private suspend fun TestScope.assertSupersededLookup(next: String?) {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { io ->
            val targets = MutableStateFlow<String?>("old")
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val delivered = CompletableDeferred<String?>()
            val labels = mutableListOf<String?>()
            val collection =
                launch {
                    targets
                        .resolveWindowsTargetLabels(io) { target ->
                            if (target == "old") {
                                started.countDown()
                                check(release.await(5, TimeUnit.SECONDS))
                            }
                            target
                        }.collect {
                            labels += it
                            if (it == next) delivered.complete(it)
                        }
                }
            try {
                withContext(Dispatchers.IO) { assertTrue(started.await(5, TimeUnit.SECONDS)) }
                targets.value = next
                // Drain the collector scheduler so cancellation precedes the native-style return.
                runCurrent()
                release.countDown()
                assertEquals(next, delivered.await())
                assertEquals(listOf<String?>(next), labels)
            } finally {
                release.countDown()
                collection.cancelAndJoin()
            }
        }
    }

    @Test
    fun `cancelled collection cannot publish a completed blocking lookup`() =
        runTest {
            Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { io ->
                val started = CountDownLatch(1)
                val release = CountDownLatch(1)
                val labels = mutableListOf<String?>()
                val collection =
                    launch {
                        MutableStateFlow("Editor")
                            .resolveWindowsTargetLabels(io) {
                                started.countDown()
                                check(release.await(5, TimeUnit.SECONDS))
                                it
                            }.collect { labels += it }
                    }
                try {
                    withContext(Dispatchers.IO) { assertTrue(started.await(5, TimeUnit.SECONDS)) }
                    collection.cancel()
                    runCurrent()
                    release.countDown()
                    collection.join()
                    assertTrue(collection.isCancelled)
                    assertEquals(emptyList<String?>(), labels)
                } finally {
                    release.countDown()
                    collection.cancelAndJoin()
                }
            }
        }

    @Test
    fun `missing process metadata retains the null fallback`() =
        runBlocking {
            Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { io ->
                assertEquals(
                    null,
                    MutableStateFlow("exited process")
                        .resolveWindowsTargetLabels(io) { null }
                        .first(),
                )
            }
        }
}

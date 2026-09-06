package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.paste.PasteboardCommit
import com.destroyedteam.nemessixpaste.platform.macos.MacCapturedFocusTarget
import com.destroyedteam.nemessixpaste.platform.macos.MacSearchPasteStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacWindowFocusCoordinatorTest {

    @Test
    fun `waits for an owned window before requesting native focus`() {
        val clock = FakeClock()
        var readinessChecks = 0
        var focusRequests = 0
        val coordinator = createCoordinator(clock)
        coordinator.activateSession(TEST_GENERATION)

        val result =
            runBlocking {
                coordinator.focus(
                    generation = TEST_GENERATION,
                    acquireReadyTarget = {
                        readinessChecks++
                        if (readinessChecks >= 3) "window" else null
                    },
                    requestNativeFocus = {
                        focusRequests++
                        CONFIRMED_STATUS
                    },
                )
            }

        assertTrue(result.focused)
        assertEquals(1, result.attempts.size)
        assertEquals(1, focusRequests)
        assertEquals(2L * READY_POLL_MILLIS * NANOS_PER_MILLISECOND, result.attempts.single().readinessNanos)
        assertEquals(0L, result.retryDelayNanos)
    }

    @Test
    fun `retries native focus exactly once after an unconfirmed result`() {
        val clock = FakeClock()
        var focusRequests = 0
        val coordinator = createCoordinator(clock)
        coordinator.activateSession(TEST_GENERATION)

        val result =
            runBlocking {
                coordinator.focus(
                    generation = TEST_GENERATION,
                    acquireReadyTarget = { "window" },
                    requestNativeFocus = {
                        focusRequests++
                        if (focusRequests == 1) MacWindowFocusStatus.VISIBLE else CONFIRMED_STATUS
                    },
                )
            }

        assertTrue(result.focused)
        assertEquals(2, result.attempts.size)
        assertEquals(2, focusRequests)
        assertFalse(result.attempts.first().confirmed)
        assertTrue(result.attempts.last().confirmed)
        assertEquals(RETRY_DELAY_MILLIS * NANOS_PER_MILLISECOND, result.retryDelayNanos)
    }

    @Test
    fun `does not make a third request when both native attempts fail`() {
        val clock = FakeClock()
        var focusRequests = 0
        val coordinator = createCoordinator(clock)
        coordinator.activateSession(TEST_GENERATION)

        val result =
            runBlocking {
                coordinator.focus(
                    generation = TEST_GENERATION,
                    acquireReadyTarget = { "window" },
                    requestNativeFocus = {
                        focusRequests++
                        0
                    },
                )
            }

        assertFalse(result.focused)
        assertEquals(2, result.attempts.size)
        assertEquals(2, focusRequests)
    }

    @Test
    fun `bounds readiness waits when no native window exists`() {
        val clock = FakeClock()
        var focusRequests = 0
        val coordinator = createCoordinator(clock)
        coordinator.activateSession(TEST_GENERATION)

        val result =
            runBlocking {
                coordinator.focus(
                    generation = TEST_GENERATION,
                    acquireReadyTarget = { null },
                    requestNativeFocus = {
                        focusRequests++
                        CONFIRMED_STATUS
                    },
                )
            }

        assertFalse(result.focused)
        assertEquals(2, result.attempts.size)
        assertEquals(0, focusRequests)
        assertNull(result.attempts.first().nativeRequestNanos)
        assertNull(result.attempts.last().nativeRequestNanos)
        assertEquals(
            FIRST_READY_TIMEOUT_MILLIS + RETRY_DELAY_MILLIS + RETRY_READY_TIMEOUT_MILLIS,
            result.totalNanos / NANOS_PER_MILLISECOND,
        )
    }

    @Test
    fun `a native exception consumes the first attempt and can recover once`() {
        val clock = FakeClock()
        var focusRequests = 0
        val coordinator = createCoordinator(clock)
        coordinator.activateSession(TEST_GENERATION)

        val result =
            runBlocking {
                coordinator.focus(
                    generation = TEST_GENERATION,
                    acquireReadyTarget = { "window" },
                    requestNativeFocus = {
                        focusRequests++
                        if (focusRequests == 1) error("native failure") else CONFIRMED_STATUS
                    },
                )
            }

        assertTrue(result.focused)
        assertEquals(2, focusRequests)
        assertNotNull(result.attempts.first().failure)
        assertNull(result.attempts.last().failure)
    }

    @Test
    fun `window focus signal before retry skips fallback request`() =
        runBlocking {
            val retrySleepEntered = CompletableDeferred<Unit>()
            val releaseRetrySleep = CompletableDeferred<Unit>()
            var focusRequests = 0
            val coordinator =
                MacWindowFocusCoordinator(
                    firstReadyTimeoutMillis = FIRST_READY_TIMEOUT_MILLIS,
                    retryReadyTimeoutMillis = RETRY_READY_TIMEOUT_MILLIS,
                    readyPollMillis = READY_POLL_MILLIS,
                    retryDelayMillis = RETRY_DELAY_MILLIS,
                    sleep = { millis ->
                        if (millis == RETRY_DELAY_MILLIS) {
                            retrySleepEntered.complete(Unit)
                            releaseRetrySleep.await()
                        }
                    },
                    nativeRequestDispatcher = Dispatchers.Unconfined,
                )
            coordinator.activateSession(TEST_GENERATION)

            val resultDeferred =
                async {
                    coordinator.focus(
                        generation = TEST_GENERATION,
                        acquireReadyTarget = { "window" },
                        requestNativeFocus = {
                            focusRequests++
                            MacWindowFocusStatus.VISIBLE
                        },
                    )
                }

            retrySleepEntered.await()
            assertTrue(coordinator.signalWindowFocused(TEST_GENERATION))
            releaseRetrySleep.complete(Unit)
            val result = withTimeout(TEST_TIMEOUT_MILLIS) { resultDeferred.await() }

            assertTrue(result.focused)
            assertEquals(MacWindowFocusCompletion.WINDOW_FOCUS_SIGNAL, result.completion)
            assertEquals(1, focusRequests)
            assertEquals(1, result.attempts.size)
        }

    @Test
    fun `old generation signal and focus request are ignored`() =
        runBlocking {
            var focusRequests = 0
            val coordinator = createCoordinator(FakeClock())
            coordinator.activateSession(TEST_GENERATION)
            coordinator.activateSession(NEW_GENERATION)

            assertFalse(coordinator.signalWindowFocused(TEST_GENERATION))
            val staleResult =
                coordinator.focus(
                    generation = TEST_GENERATION,
                    acquireReadyTarget = { "old-window" },
                    requestNativeFocus = {
                        focusRequests++
                        CONFIRMED_STATUS
                    },
                )

            assertFalse(staleResult.focused)
            assertEquals(MacWindowFocusCompletion.CANCELLED, staleResult.completion)
            assertEquals(0, focusRequests)
            assertTrue(coordinator.signalWindowFocused(NEW_GENERATION))
        }

    @Test
    fun `window focus signal completes while native request is still slow`() =
        runBlocking {
            val nativeStarted = CompletableDeferred<Unit>()
            val nativeFinished = CompletableDeferred<Unit>()
            val releaseNative = CountDownLatch(1)
            var focusRequests = 0
            val coordinator = createAsyncCoordinator()
            coordinator.activateSession(TEST_GENERATION)

            try {
                val resultDeferred =
                    async {
                        coordinator.focus(
                            generation = TEST_GENERATION,
                            acquireReadyTarget = { "window" },
                            requestNativeFocus = {
                                focusRequests++
                                nativeStarted.complete(Unit)
                                releaseNative.await()
                                nativeFinished.complete(Unit)
                                MacWindowFocusStatus.VISIBLE
                            },
                        )
                    }

                nativeStarted.await()
                assertTrue(coordinator.signalWindowFocused(TEST_GENERATION))
                val result = withTimeout(TEST_TIMEOUT_MILLIS) { resultDeferred.await() }

                assertTrue(result.focused)
                assertEquals(MacWindowFocusCompletion.WINDOW_FOCUS_SIGNAL, result.completion)
                assertEquals(1, focusRequests)
                assertTrue(result.attempts.isEmpty())
            } finally {
                releaseNative.countDown()
                withTimeout(TEST_TIMEOUT_MILLIS) { nativeFinished.await() }
            }
        }

    @Test
    fun `hiding cancels a slow native result without scheduling fallback`() =
        runBlocking {
            val nativeStarted = CompletableDeferred<Unit>()
            val nativeFinished = CompletableDeferred<Unit>()
            val releaseNative = CountDownLatch(1)
            var focusRequests = 0
            val coordinator = createAsyncCoordinator()
            coordinator.activateSession(TEST_GENERATION)

            try {
                val resultDeferred =
                    async {
                        coordinator.focus(
                            generation = TEST_GENERATION,
                            acquireReadyTarget = { "window" },
                            requestNativeFocus = {
                                focusRequests++
                                nativeStarted.complete(Unit)
                                releaseNative.await()
                                nativeFinished.complete(Unit)
                                CONFIRMED_STATUS
                            },
                        )
                    }

                nativeStarted.await()
                assertTrue(coordinator.cancelSession(TEST_GENERATION))
                val result = withTimeout(TEST_TIMEOUT_MILLIS) { resultDeferred.await() }

                assertFalse(result.focused)
                assertEquals(MacWindowFocusCompletion.CANCELLED, result.completion)
                assertEquals(1, focusRequests)
                assertTrue(result.attempts.isEmpty())
            } finally {
                releaseNative.countDown()
                withTimeout(TEST_TIMEOUT_MILLIS) { nativeFinished.await() }
            }
        }

    @Test
    fun `native generation cancellation status is fail closed without retry`() =
        runBlocking {
            var focusRequests = 0
            val coordinator = createAsyncCoordinator()
            coordinator.activateSession(TEST_GENERATION)

            val result =
                coordinator.focus(
                    generation = TEST_GENERATION,
                    acquireReadyTarget = { "window" },
                    requestNativeFocus = {
                        focusRequests++
                        MacWindowFocusStatus.CANCELLED
                    },
                )

            assertFalse(result.focused)
            assertEquals(MacWindowFocusCompletion.CANCELLED, result.completion)
            assertEquals(1, focusRequests)
            assertEquals(1, result.attempts.size)
            assertTrue(result.attempts.single().cancelled)
            assertEquals(0L, coordinator.currentGeneration())
        }

    @Test
    fun `passive loss retires before late AppKit work and hides only after drain`() =
        runBlocking {
            val events = Collections.synchronizedList(mutableListOf<String>())
            val bringPassedGate = CompletableDeferred<Unit>()
            val releaseBringSideEffect = CompletableDeferred<Unit>()
            val bringFinished = CompletableDeferred<Unit>()
            val restoredCapturedApp = AtomicBoolean(false)

            val oldBring =
                async(Dispatchers.IO) {
                    events += "bring-accepted"
                    bringPassedGate.complete(Unit)
                    releaseBringSideEffect.await()
                    events += "bring-side-effect"
                    bringFinished.complete(Unit)
                }

            bringPassedGate.await()
            // Models retireSearchWindowFocusSessionForPassiveLoss running synchronously inside
            // windowLostFocus, before any coroutine is launched and before the callback returns.
            events += "retire"

            val passiveCompletion =
                async {
                    completeRetiredNativeFocusGenerationBounded(
                        generation = TEST_GENERATION,
                        drainNativeFocus = {
                            bringFinished.await()
                            true
                        },
                        isActionCurrent = { true },
                        action = { events += "hide" },
                    )
                }

            releaseBringSideEffect.complete(Unit)
            assertTrue(withTimeout(TEST_TIMEOUT_MILLIS) { passiveCompletion.await() })
            withTimeout(TEST_TIMEOUT_MILLIS) { oldBring.await() }

            assertEquals(
                listOf("bring-accepted", "retire", "bring-side-effect", "hide"),
                events.toList(),
            )
            assertFalse(restoredCapturedApp.get(), "passive focus loss must never activate captured app")
        }

    @Test
    fun `passive loss still hides when bounded native drain times out`() =
        runBlocking {
            var hidden = false

            assertTrue(
                completeRetiredNativeFocusGenerationBounded(
                    generation = TEST_GENERATION,
                    drainNativeFocus = { false },
                    isActionCurrent = { true },
                    action = { hidden = true },
                ),
            )
            assertTrue(hidden, "a wedged AppKit queue must not leave a visible shelf stuck")
        }

    @Test
    fun `generation B committed after outer guard prevents generation A hide`() {
        val ownership = MacSearchWindowFocusOwnership()
        var hiddenGeneration = 0L

        ownership.activate(TEST_GENERATION)
        assertEquals(TEST_GENERATION, ownership.current(), "A passed the earlier dismissal guard")

        // B commits before A reaches the final synchronized hide boundary.
        ownership.activate(NEW_GENERATION)
        assertFalse(
            ownership.runIfOwned(
                generation = TEST_GENERATION,
                passivelyRetired = false,
                isCurrent = { true },
                action = { hiddenGeneration = TEST_GENERATION },
            ),
        )
        assertEquals(0L, hiddenGeneration)
        assertEquals(NEW_GENERATION, ownership.current())

        assertTrue(
            ownership.runIfOwned(
                generation = NEW_GENERATION,
                passivelyRetired = false,
                isCurrent = { true },
                action = { hiddenGeneration = NEW_GENERATION },
            ),
        )
        assertEquals(NEW_GENERATION, hiddenGeneration)
        assertEquals(0L, ownership.current())
    }

    @Test
    fun `plain dismissal hides A before restore and stale restore cannot hide B`() {
        val ownership = MacSearchWindowFocusOwnership()
        val appKitEvents = mutableListOf<String>()

        ownership.activate(TEST_GENERATION)
        assertTrue(
            ownership.runIfOwned(
                generation = TEST_GENERATION,
                passivelyRetired = false,
                isCurrent = { true },
                action = { appKitEvents += "kotlin-hide-a" },
            ),
        )
        ownership.activate(NEW_GENERATION)

        // The native A restore may still activate its captured target if it already crossed the
        // generation check, but it no longer contains any shelf hide-by-title side effect.
        appKitEvents += "native-activate-a-target"

        assertEquals(NEW_GENERATION, ownership.current())
        assertEquals(listOf("kotlin-hide-a", "native-activate-a-target"), appKitEvents)
    }

    @Test
    fun `passive loss invalidates explicit restore while retaining ownership for final hide`() {
        val ownership = MacSearchWindowFocusOwnership()
        var explicitRestoreRan = false
        var passiveHideRan = false

        ownership.activate(TEST_GENERATION)
        assertTrue(ownership.retirePassively(TEST_GENERATION))
        assertFalse(
            ownership.runIfOwned(
                generation = TEST_GENERATION,
                passivelyRetired = false,
                isCurrent = { true },
                action = { explicitRestoreRan = true },
            ),
        )
        assertFalse(explicitRestoreRan)
        assertEquals(TEST_GENERATION, ownership.current())

        assertTrue(
            ownership.runIfOwned(
                generation = TEST_GENERATION,
                passivelyRetired = true,
                isCurrent = { true },
                action = { passiveHideRan = true },
            ),
        )
        assertTrue(passiveHideRan)
        assertEquals(0L, ownership.current())
    }

    @Test
    fun `new generation focus does not wait for cancelled blocked native request`() =
        runBlocking {
            val firstNativeStarted = CompletableDeferred<Unit>()
            val firstNativeFinished = CompletableDeferred<Unit>()
            val releaseFirstNative = CountDownLatch(1)
            val coordinator = createAsyncCoordinator()
            coordinator.activateSession(TEST_GENERATION)

            try {
                val firstResult =
                    async {
                        coordinator.focus(
                            generation = TEST_GENERATION,
                            acquireReadyTarget = { "first-window" },
                            requestNativeFocus = {
                                firstNativeStarted.complete(Unit)
                                releaseFirstNative.await()
                                firstNativeFinished.complete(Unit)
                                MacWindowFocusStatus.CANCELLED
                            },
                        )
                    }

                firstNativeStarted.await()
                assertTrue(coordinator.cancelSession(TEST_GENERATION))
                assertEquals(
                    MacWindowFocusCompletion.CANCELLED,
                    withTimeout(TEST_TIMEOUT_MILLIS) { firstResult.await() }.completion,
                )

                coordinator.activateSession(NEW_GENERATION)
                val secondResult =
                    withTimeout(FAST_FOCUS_BOUND_MILLIS) {
                        coordinator.focus(
                            generation = NEW_GENERATION,
                            acquireReadyTarget = { "second-window" },
                            requestNativeFocus = { CONFIRMED_STATUS },
                        )
                    }

                assertTrue(secondResult.focused)
                assertEquals(MacWindowFocusCompletion.NATIVE_CONFIRMED, secondResult.completion)
                assertFalse(firstNativeFinished.isCompleted)
            } finally {
                releaseFirstNative.countDown()
                withTimeout(TEST_TIMEOUT_MILLIS) { firstNativeFinished.await() }
            }
        }

    @Test
    fun `native attempt timeout bounds caller when AppKit never returns`() =
        runBlocking {
            val nativeStarted = CountDownLatch(2)
            val nativeFinished = CountDownLatch(2)
            val releaseNative = CountDownLatch(1)
            val focusRequests = AtomicInteger(0)
            val coordinator =
                MacWindowFocusCoordinator(
                    firstReadyTimeoutMillis = FIRST_READY_TIMEOUT_MILLIS,
                    retryReadyTimeoutMillis = RETRY_READY_TIMEOUT_MILLIS,
                    readyPollMillis = READY_POLL_MILLIS,
                    retryDelayMillis = 0L,
                    nativeAttemptTimeoutMillis = NATIVE_ATTEMPT_TIMEOUT_MILLIS,
                    nativeRequestDispatcher = Dispatchers.IO,
                )
            coordinator.activateSession(TEST_GENERATION)

            try {
                val result =
                    withTimeout(FAST_FOCUS_BOUND_MILLIS) {
                        coordinator.focus(
                            generation = TEST_GENERATION,
                            acquireReadyTarget = { "window" },
                            requestNativeFocus = {
                                focusRequests.incrementAndGet()
                                nativeStarted.countDown()
                                releaseNative.await()
                                nativeFinished.countDown()
                                0
                            },
                        )
                    }

                assertEquals(MacWindowFocusCompletion.EXHAUSTED, result.completion)
                assertEquals(2, focusRequests.get())
                assertEquals(2, result.attempts.size)
                assertTrue(
                    result.attempts.all {
                        it.failure is MacWindowFocusRequestTimeoutException
                    },
                )
                assertEquals(0L, nativeStarted.count)
            } finally {
                releaseNative.countDown()
                assertTrue(nativeFinished.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
            }
        }

    @Test
    fun `native request never runs on AWT event dispatch thread`() {
        val requestWasOnEdt = AtomicBoolean(true)
        val resultRef = AtomicReference<MacWindowFocusResult>()

        SwingUtilities.invokeAndWait {
            runBlocking {
                val coordinator = createAsyncCoordinator()
                coordinator.activateSession(TEST_GENERATION)
                resultRef.set(
                    coordinator.focus(
                        generation = TEST_GENERATION,
                        acquireReadyTarget = { "window" },
                        requestNativeFocus = {
                            requestWasOnEdt.set(SwingUtilities.isEventDispatchThread())
                            CONFIRMED_STATUS
                        },
                    ),
                )
            }
        }

        assertFalse(requestWasOnEdt.get())
        assertTrue(resultRef.get().focused)
    }

    @Test
    fun `next clipboard payload waits for acknowledged first native paste`() =
        runBlocking {
            val firstInjectionStarted = CompletableDeferred<Unit>()
            val releaseFirstInjection = CompletableDeferred<Unit>()
            val stabilizationStarted = CompletableDeferred<Unit>()
            val releaseStabilization = CompletableDeferred<Unit>()
            val prepared = Collections.synchronizedList(mutableListOf<Int>())
            val injected = Collections.synchronizedList(mutableListOf<Int>())

            val sequence =
                async {
                    runGenerationOwnedPasteSequence(
                        size = 2,
                        generation = TEST_GENERATION,
                        isGenerationCurrent = { true },
                        isPasteTargetReady = { true },
                        preparePaste = { index, commit ->
                            assertTrue(commit.publish { prepared += index })
                            true
                        },
                        pasteboardCommit = PasteboardCommit.IMMEDIATE,
                        restoreWithoutPaste = {},
                        injectPreparedPaste = { index ->
                            injected += index
                            if (index == 0) {
                                firstInjectionStarted.complete(Unit)
                                releaseFirstInjection.await()
                            }
                            true
                        },
                        waitBetweenPastes = {
                            stabilizationStarted.complete(Unit)
                            releaseStabilization.await()
                        },
                    )
                }

            firstInjectionStarted.await()
            assertEquals(listOf(0), prepared.toList(), "item 1 must not overwrite the clipboard before item 0 ack")
            assertEquals(listOf(0), injected.toList())
            releaseFirstInjection.complete(Unit)

            stabilizationStarted.await()
            assertEquals(
                listOf(0),
                prepared.toList(),
                "item 1 must also wait for the bounded post-injection stabilization interval",
            )
            releaseStabilization.complete(Unit)

            assertEquals(2, withTimeout(TEST_TIMEOUT_MILLIS) { sequence.await() })
            assertEquals(listOf(0, 1), prepared.toList())
            assertEquals(listOf(0, 1), injected.toList())
        }

    @Test
    fun `missing captured target fails before clipboard publication and requests recovery`() =
        runBlocking {
            var prepared = false
            var injected = false
            var recoveryRequested = false

            val pasted =
                runGenerationOwnedPasteSequence(
                    size = 1,
                    generation = TEST_GENERATION,
                    isGenerationCurrent = { true },
                    isPasteTargetReady = { false },
                    preparePaste = { _, commit ->
                        prepared = commit.publish {}
                        true
                    },
                    pasteboardCommit = PasteboardCommit.IMMEDIATE,
                    restoreWithoutPaste = { recoveryRequested = true },
                    injectPreparedPaste = {
                        injected = true
                        true
                    },
                    waitBetweenPastes = {},
                )

            assertEquals(0, pasted)
            assertFalse(prepared, "target readiness must be proven before any clipboard write")
            assertFalse(injected)
            assertTrue(recoveryRequested)
        }

    @Test
    fun `target change after stabilization stops before next clipboard payload`() =
        runBlocking {
            val prepared = mutableListOf<Int>()
            val injected = mutableListOf<Int>()
            var targetChecks = 0

            val pasted =
                runGenerationOwnedPasteSequence(
                    size = 2,
                    generation = TEST_GENERATION,
                    isGenerationCurrent = { true },
                    isPasteTargetReady = { true },
                    preparePaste = { index, commit ->
                        commit.publish { prepared += index }
                    },
                    pasteboardCommit = PasteboardCommit.IMMEDIATE,
                    restoreWithoutPaste = {},
                    injectPreparedPaste = { index ->
                        injected += index
                        true
                    },
                    waitBetweenPastes = {},
                    canPrepareNextPaste = {
                        targetChecks += 1
                        false
                    },
                )

            assertEquals(1, pasted)
            assertEquals(1, targetChecks)
            assertEquals(listOf(0), prepared)
            assertEquals(listOf(0), injected)
        }

    @Test
    fun `new generation between first ack and next item prevents clipboard rewrite`() =
        runBlocking {
            val currentGeneration = AtomicReference(TEST_GENERATION)
            val prepared = mutableListOf<Int>()
            val injected = mutableListOf<Int>()
            val commit =
                PasteboardCommit { publication ->
                    if (currentGeneration.get() != TEST_GENERATION) {
                        false
                    } else {
                        publication()
                        true
                    }
                }

            val pasted =
                runGenerationOwnedPasteSequence(
                    size = 2,
                    generation = TEST_GENERATION,
                    isGenerationCurrent = { currentGeneration.get() == TEST_GENERATION },
                    isPasteTargetReady = { true },
                    preparePaste = { index, guard ->
                        guard.publish { prepared += index }
                    },
                    pasteboardCommit = commit,
                    restoreWithoutPaste = {},
                    injectPreparedPaste = { index ->
                        injected += index
                        true
                    },
                    waitBetweenPastes = { currentGeneration.set(NEW_GENERATION) },
                )

            assertEquals(1, pasted)
            assertEquals(listOf(0), prepared)
            assertEquals(listOf(0), injected)
        }

    @Test
    fun `timeout or cancellation ack stops the paste sequence`() =
        runBlocking {
            for (status in listOf(MacSearchPasteStatus.TIMED_OUT, MacSearchPasteStatus.CANCELLED)) {
                val prepared = mutableListOf<Int>()
                val injected = mutableListOf<Int>()
                var waited = false

                val pasted =
                    runGenerationOwnedPasteSequence(
                        size = 2,
                        generation = TEST_GENERATION,
                        isGenerationCurrent = { true },
                        isPasteTargetReady = { true },
                        preparePaste = { index, commit ->
                            commit.publish { prepared += index }
                        },
                        pasteboardCommit = PasteboardCommit.IMMEDIATE,
                        restoreWithoutPaste = {},
                        injectPreparedPaste = { index ->
                            injected += index
                            MacSearchPasteStatus.succeeded(status)
                        },
                        waitBetweenPastes = { waited = true },
                    )

                assertEquals(0, pasted)
                assertEquals(listOf(0), prepared)
                assertEquals(listOf(0), injected)
                assertFalse(waited)
            }
        }

    @Test
    fun `new generation during slow production rejects stale clipboard commit`() =
        runBlocking {
            val lock = Any()
            val currentGeneration = AtomicReference(TEST_GENERATION)
            val producerStarted = CompletableDeferred<Unit>()
            val releaseProducer = CompletableDeferred<Unit>()
            val published = mutableListOf<Int>()
            var injected = false
            val commit =
                PasteboardCommit { publication ->
                    publishPasteboardIfGenerationCurrent(
                        lock = lock,
                        generation = TEST_GENERATION,
                        isSequenceActive = { true },
                        isGenerationCurrent = { currentGeneration.get() == TEST_GENERATION },
                        publication = publication,
                    )
                }

            val sequence =
                async {
                    runGenerationOwnedPasteSequence(
                        size = 1,
                        generation = TEST_GENERATION,
                        isGenerationCurrent = { currentGeneration.get() == TEST_GENERATION },
                        isPasteTargetReady = { true },
                        preparePaste = { index, guard ->
                            producerStarted.complete(Unit)
                            releaseProducer.await()
                            guard.publish { published += index }
                        },
                        pasteboardCommit = commit,
                        restoreWithoutPaste = {},
                        injectPreparedPaste = {
                            injected = true
                            true
                        },
                        waitBetweenPastes = {},
                    )
                }

            producerStarted.await()
            synchronized(lock) { currentGeneration.set(NEW_GENERATION) }
            releaseProducer.complete(Unit)

            assertEquals(0, withTimeout(TEST_TIMEOUT_MILLIS) { sequence.await() })
            assertTrue(published.isEmpty())
            assertFalse(injected)
        }

    @Test
    fun `generation commit cannot interleave inside clipboard publication`() {
        val lock = Any()
        val currentGeneration = AtomicReference(TEST_GENERATION)
        val bAttemptingCommit = CountDownLatch(1)
        val bCommitted = CountDownLatch(1)
        val releasePublication = CountDownLatch(1)
        val publicationEntered = CountDownLatch(1)

        val publicationThread =
            Thread {
                assertTrue(
                    publishPasteboardIfGenerationCurrent(
                        lock = lock,
                        generation = TEST_GENERATION,
                        isSequenceActive = { true },
                        isGenerationCurrent = { currentGeneration.get() == TEST_GENERATION },
                        publication = {
                            publicationEntered.countDown()
                            assertTrue(releasePublication.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
                        },
                    ),
                )
            }
        publicationThread.start()
        assertTrue(publicationEntered.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))

        val generationThread =
            Thread {
                bAttemptingCommit.countDown()
                synchronized(lock) { currentGeneration.set(NEW_GENERATION) }
                bCommitted.countDown()
            }
        generationThread.start()
        assertTrue(bAttemptingCommit.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
        assertFalse(
            bCommitted.await(50L, TimeUnit.MILLISECONDS),
            "B may wait only for the short clipboard publication critical section",
        )

        releasePublication.countDown()
        publicationThread.join(TEST_TIMEOUT_MILLIS)
        generationThread.join(TEST_TIMEOUT_MILLIS)
        assertFalse(publicationThread.isAlive)
        assertFalse(generationThread.isAlive)
        assertEquals(NEW_GENERATION, currentGeneration.get())
    }

    @Test
    fun `blocking clipboard publication never blocks AWT activation callback`() =
        runBlocking {
            val lock = Any()
            val publicationEntered = CountDownLatch(1)
            val releasePublication = CountDownLatch(1)
            val edtReturned = CountDownLatch(1)
            val activationCompleted = CompletableDeferred<Unit>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

            val publisher =
                Thread {
                    synchronized(lock) {
                        publicationEntered.countDown()
                        assertTrue(releasePublication.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
                    }
                }
            publisher.start()
            assertTrue(publicationEntered.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))

            SwingUtilities.invokeLater {
                scope.launch {
                    withClipboardPublicationLinearized(lock, Dispatchers.IO) {}
                    activationCompleted.complete(Unit)
                }
                // Coroutine activation must suspend onto IO before contending on the publication
                // lock, allowing this AWT callback to return immediately.
                edtReturned.countDown()
            }

            assertTrue(edtReturned.await(FAST_FOCUS_BOUND_MILLIS, TimeUnit.MILLISECONDS))
            assertFalse(activationCompleted.isCompleted)
            releasePublication.countDown()
            withTimeout(TEST_TIMEOUT_MILLIS) { activationCompleted.await() }
            publisher.join(TEST_TIMEOUT_MILLIS)
            assertFalse(publisher.isAlive)
        }

    @Test
    fun `early B request tombstones A injection while publication lock stays off AWT`() =
        runBlocking {
            val lock = Any()
            val generationA = MacWindowFocusGenerationSource.next()
            val generationB = MacWindowFocusGenerationSource.next()
            assertTrue(MacWindowFocusGenerationSource.request(generationA))
            assertTrue(MacWindowFocusGenerationSource.commit(generationA))

            val publicationEntered = CountDownLatch(1)
            val releasePublication = CountDownLatch(1)
            val publicationFinished = CountDownLatch(1)
            val edtReturned = CountDownLatch(1)
            val bCommitted = CompletableDeferred<Boolean>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val aMayInject = AtomicBoolean(true)

            val publisher =
                Thread {
                    assertTrue(
                        publishPasteboardIfGenerationCurrent(
                            lock = lock,
                            generation = generationA,
                            isSequenceActive = { true },
                            isGenerationCurrent = {
                                MacWindowFocusGenerationSource.current() == generationA &&
                                    MacWindowFocusGenerationSource.isLatestRequest(generationA)
                            },
                            publication = {
                                publicationEntered.countDown()
                                assertTrue(releasePublication.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
                            },
                        ),
                    )
                    // B requested ownership while this write was already unavoidable. A must not
                    // restore or inject after returning from the system clipboard call.
                    aMayInject.set(MacWindowFocusGenerationSource.isLatestRequest(generationA))
                    publicationFinished.countDown()
                }
            publisher.start()
            assertTrue(publicationEntered.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))

            SwingUtilities.invokeLater {
                assertTrue(MacWindowFocusGenerationSource.request(generationB))
                scope.launch {
                    val committed =
                        withClipboardPublicationLinearized(lock, Dispatchers.IO) {
                            MacWindowFocusGenerationSource.commit(generationB)
                        }
                    bCommitted.complete(committed)
                }
                edtReturned.countDown()
            }

            assertTrue(edtReturned.await(FAST_FOCUS_BOUND_MILLIS, TimeUnit.MILLISECONDS))
            assertFalse(bCommitted.isCompleted, "B waits off EDT for A's already-started publication")
            assertFalse(MacWindowFocusGenerationSource.isLatestRequest(generationA))
            releasePublication.countDown()
            assertTrue(publicationFinished.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
            assertFalse(aMayInject.get(), "A must fail closed after the unavoidable stale write")
            assertTrue(withTimeout(TEST_TIMEOUT_MILLIS) { bCommitted.await() })
            assertEquals(generationB, MacWindowFocusGenerationSource.current())
            publisher.join(TEST_TIMEOUT_MILLIS)
            assertFalse(publisher.isAlive)
        }

    @Test
    fun `cancelled sequence rejects clipboard publication even without a newer generation`() {
        var published = false
        val accepted =
            publishPasteboardIfGenerationCurrent(
                lock = Any(),
                generation = TEST_GENERATION,
                isSequenceActive = { false },
                isGenerationCurrent = { true },
                publication = { published = true },
            )

        assertFalse(accepted)
        assertFalse(published)
    }

    @Test
    fun `only one explicit paste transaction can prepare a generation`() =
        runBlocking {
            val ownership = MacExplicitSearchActionOwnership()
            val start = CompletableDeferred<Unit>()
            val prepared = AtomicInteger(0)

            val contenders =
                List(2) {
                    async(Dispatchers.IO) {
                        start.await()
                        if (ownership.tryAcquire(TEST_GENERATION)) {
                            prepared.incrementAndGet()
                        }
                    }
                }
            start.complete(Unit)
            contenders.forEach { it.await() }

            assertEquals(1, prepared.get())
            assertTrue(ownership.isOwned(TEST_GENERATION))
            assertFalse(ownership.tryAcquire(TEST_GENERATION))
        }

    @Test
    fun `expected lost focus after explicit hide does not revoke paste transaction`() {
        val focusOwnership = MacSearchWindowFocusOwnership()
        val explicitOwnership = MacExplicitSearchActionOwnership()
        focusOwnership.activate(TEST_GENERATION)
        assertTrue(explicitOwnership.tryAcquire(TEST_GENERATION))

        assertTrue(
            focusOwnership.runIfOwned(
                generation = TEST_GENERATION,
                passivelyRetired = false,
                isCurrent = { explicitOwnership.isOwned(TEST_GENERATION) },
                action = {},
            ),
        )
        val lifecycleClearedVisibleOwner = focusOwnership.clear(TEST_GENERATION)

        assertFalse(lifecycleClearedVisibleOwner)
        assertTrue(
            explicitOwnership.isOwned(TEST_GENERATION),
            "windowLostFocus/dispose after explicit hide must not cancel the independent paste lease",
        )
    }

    @Test
    fun `captured target is bound to one recall generation and released exactly once`() {
        val releases = Collections.synchronizedList(mutableListOf<Long>())
        val binds = Collections.synchronizedList(mutableListOf<Pair<Long, Long>>())
        val store =
            MacCapturedFocusTargetStore(
                bindNative = { token, generation ->
                    binds += token to generation
                    true
                },
                releaseNative = { token ->
                    releases += token
                    true
                },
            )
        val target = capturedTarget(token = 7L)

        store.replace(target)
        assertEquals(target, store.bind(TEST_GENERATION))
        assertEquals(target, store.bind(TEST_GENERATION), "same-generation bind is idempotent")
        assertEquals(target, store.bind(NEW_GENERATION), "newer recall atomically supersedes A")
        assertNull(store.bind(TEST_GENERATION), "stale A cannot reclaim B's exact target")
        assertEquals(listOf(7L to TEST_GENERATION, 7L to NEW_GENERATION), binds)

        val start = CountDownLatch(1)
        val done = CountDownLatch(12)
        repeat(12) {
            Thread {
                start.await()
                store.releaseGeneration(NEW_GENERATION)
                done.countDown()
            }.start()
        }
        start.countDown()
        assertTrue(done.await(TEST_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS))
        assertEquals(listOf(7L), releases)
        assertFalse(store.releaseAll())
    }

    @Test
    fun `new capture releases the replaced native lease without touching its successor`() {
        val releases = mutableListOf<Long>()
        val store =
            MacCapturedFocusTargetStore(
                bindNative = { _, _ -> true },
                releaseNative = { token ->
                    releases += token
                    true
                },
            )

        store.replace(capturedTarget(token = 11L))
        assertNotNull(store.bind(TEST_GENERATION))
        store.replace(capturedTarget(token = 12L))

        assertEquals(listOf(11L), releases)
        assertEquals(0L, store.generation())
        assertNotNull(store.bind(NEW_GENERATION))
        assertTrue(store.releaseGeneration(NEW_GENERATION))
        assertEquals(listOf(11L, 12L), releases)
    }

    @Test
    fun `failed native bind releases rejected capture and leaves no stale metadata`() {
        val releases = mutableListOf<Long>()
        val store =
            MacCapturedFocusTargetStore(
                bindNative = { _, _ -> false },
                releaseNative = { token ->
                    releases += token
                    true
                },
            )

        store.replace(capturedTarget(token = 19L))
        assertNull(store.bind(TEST_GENERATION))
        assertEquals(listOf(19L), releases)
        assertNull(store.target(TEST_GENERATION))
        assertFalse(store.releaseAll())
    }

    @Test
    fun `null capture clears prior lease and cannot rebind stale application`() {
        val releases = mutableListOf<Long>()
        val store =
            MacCapturedFocusTargetStore(
                bindNative = { _, _ -> true },
                releaseNative = { token ->
                    releases += token
                    true
                },
            )
        store.replace(capturedTarget(token = 23L))
        assertNotNull(store.bind(TEST_GENERATION))

        val failedCapture = store.beginCapture()
        assertEquals(listOf(23L), releases, "a new attempt fail-closes the previous lease immediately")
        assertTrue(store.completeCapture(failedCapture, null))
        assertNull(store.bind(NEW_GENERATION))
        assertNull(store.target(TEST_GENERATION))
        assertEquals(0L, store.generation())
    }

    @Test
    fun `capture completing after terminal generation is released without installation`() {
        val releases = mutableListOf<Long>()
        val store =
            MacCapturedFocusTargetStore(
                bindNative = { _, _ -> true },
                releaseNative = { token ->
                    releases += token
                    true
                },
            )
        val pending = store.beginCapture()
        assertNull(store.bind(TEST_GENERATION))
        assertTrue(store.releaseGeneration(TEST_GENERATION))

        assertFalse(store.completeCapture(pending, capturedTarget(token = 29L)))
        assertEquals(listOf(29L), releases)
        assertNull(store.target(TEST_GENERATION))
        assertFalse(store.releaseAll())
    }

    @Test
    fun `capture timeout preserves pending lease for a later action retry`() =
        runBlocking {
            val releases = mutableListOf<Long>()
            val store =
                MacCapturedFocusTargetStore(
                    bindNative = { _, _ -> true },
                    releaseNative = { token -> releases.add(token) },
                )
            val pending = store.beginCapture()
            assertNull(store.awaitAndBind(TEST_GENERATION, timeoutMillis = 1L))
            assertTrue(releases.isEmpty())

            val target = capturedTarget(token = 31L)
            assertTrue(store.completeCapture(pending, target))
            assertEquals(target, store.awaitAndBind(TEST_GENERATION, timeoutMillis = 1L))
            assertTrue(store.releaseGeneration(TEST_GENERATION))
            assertEquals(listOf(31L), releases)
        }

    private fun createCoordinator(clock: FakeClock): MacWindowFocusCoordinator =
        MacWindowFocusCoordinator(
            firstReadyTimeoutMillis = FIRST_READY_TIMEOUT_MILLIS,
            retryReadyTimeoutMillis = RETRY_READY_TIMEOUT_MILLIS,
            readyPollMillis = READY_POLL_MILLIS,
            retryDelayMillis = RETRY_DELAY_MILLIS,
            sleep = clock::sleep,
            nanoTime = clock::nanoTime,
            nativeRequestDispatcher = Dispatchers.Unconfined,
        )

    private fun createAsyncCoordinator(): MacWindowFocusCoordinator =
        MacWindowFocusCoordinator(
            firstReadyTimeoutMillis = FIRST_READY_TIMEOUT_MILLIS,
            retryReadyTimeoutMillis = RETRY_READY_TIMEOUT_MILLIS,
            readyPollMillis = READY_POLL_MILLIS,
            retryDelayMillis = RETRY_DELAY_MILLIS,
            nativeRequestDispatcher = Dispatchers.IO,
        )

    private fun capturedTarget(token: Long): MacCapturedFocusTarget =
        MacCapturedFocusTarget(
            version = MacCapturedFocusTarget.CURRENT_VERSION,
            token = token,
            processIdentifier = 1234L,
            bundleIdentifier = "com.example.target",
            localizedName = "Target",
            windowIdentifier = "ax-window:1234:$token",
        )

    private class FakeClock {
        private var nanos: Long = 0L

        fun nanoTime(): Long = nanos

        suspend fun sleep(millis: Long) {
            nanos += millis * NANOS_PER_MILLISECOND
        }
    }

    private companion object {
        const val FIRST_READY_TIMEOUT_MILLIS: Long = 20L
        const val RETRY_READY_TIMEOUT_MILLIS: Long = 10L
        const val READY_POLL_MILLIS: Long = 5L
        const val RETRY_DELAY_MILLIS: Long = 7L
        const val NATIVE_ATTEMPT_TIMEOUT_MILLIS: Long = 25L
        const val FAST_FOCUS_BOUND_MILLIS: Long = 500L
        const val TEST_TIMEOUT_MILLIS: Long = 1_000L
        const val TEST_GENERATION: Long = 41L
        const val NEW_GENERATION: Long = 42L
        const val NANOS_PER_MILLISECOND: Long = 1_000_000L
        const val CONFIRMED_STATUS: Int =
            MacWindowFocusStatus.VISIBLE or MacWindowFocusStatus.KEY or MacWindowFocusStatus.APP_ACTIVE
    }
}

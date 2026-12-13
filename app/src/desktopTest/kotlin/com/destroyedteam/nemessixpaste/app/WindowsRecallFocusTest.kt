package com.destroyedteam.nemessixpaste.app

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.awt.Container
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class WindowsRecallFocusTest {
    private class FocusComponent : Container() {
        var shown = true

        override fun isShowing(): Boolean = shown
    }

    @Test
    fun `the foreground frame itself is not a Compose keyboard owner`() {
        val frame = FocusComponent()
        assertFalse(isWindowsRecallContentFocusOwner(frame, frame))
        assertFalse(isWindowsRecallContentFocusOwner(frame, null))
    }

    @Test
    fun `only a ready descendant is a content focus owner`() {
        val frame = FocusComponent()
        val panel = FocusComponent()
        val canvas = FocusComponent()
        frame.add(panel)
        panel.add(canvas)
        assertTrue(isWindowsRecallContentFocusOwner(frame, canvas))
        assertFalse(isWindowsRecallContentFocusOwner(frame, FocusComponent()))
        canvas.shown = false
        assertFalse(isWindowsRecallContentFocusOwner(frame, canvas))
        canvas.shown = true
        canvas.isEnabled = false
        assertFalse(isWindowsRecallContentFocusOwner(frame, canvas))
        canvas.isEnabled = true
        canvas.isFocusable = false
        assertFalse(isWindowsRecallContentFocusOwner(frame, canvas))
    }

    @Test
    fun `waits for a showing focusable peer and then an actual focus acknowledgement`() =
        runTest {
            val window = Any()
            var readinessChecks = 0
            var requests = 0
            var focused = false
            val result =
                async {
                    awaitWindowsRecallFocus(
                        isCurrent = { true },
                        acquireReadyWindow = { if (++readinessChecks >= 3) window else null },
                        isFocused = { focused },
                        requestFocus = { requests++ },
                    )
                }
            runCurrent()
            assertEquals(0, requests, "do not request focus before the peer is ready")
            testScheduler.advanceTimeBy(50)
            runCurrent()
            assertEquals(1, requests)
            assertFalse(result.isCompleted, "dispatch is not focus confirmation")
            focused = true
            assertTrue(result.await())
            assertEquals(1, requests)
        }

    @Test
    fun `already focused native and AWT peer needs no repeated activation`() =
        runTest {
            val window = Any()
            assertTrue(
                awaitWindowsRecallFocus(
                    isCurrent = { true },
                    acquireReadyWindow = { window },
                    isFocused = { true },
                    requestFocus = { error("No activation or input-injection service may be needed") },
                ),
            )
            assertEquals(0L, testScheduler.currentTime)
        }

    @Test
    fun `missing peer is bounded and never reports success`() =
        runTest {
            assertFalse(
                awaitWindowsRecallFocus<Any>(
                    isCurrent = { true },
                    acquireReadyWindow = { null },
                    isFocused = { error("No peer") },
                    requestFocus = { error("No peer") },
                ),
            )
            assertEquals(1000L, testScheduler.currentTime)
        }

    @Test
    fun `declined activation is not success and retries are bounded`() =
        runTest {
            val window = Any()
            val attemptTimes = mutableListOf<Long>()
            assertFalse(
                awaitWindowsRecallFocus(
                    isCurrent = { true },
                    acquireReadyWindow = { window },
                    isFocused = { false },
                    requestFocus = { attemptTimes += testScheduler.currentTime },
                ),
            )
            assertEquals(listOf(0L, 75L, 150L, 225L, 300L, 375L), attemptTimes)
            assertEquals(1000L, testScheduler.currentTime)
        }

    @Test
    fun `retries with backoff after initial Foreground Lock or modifier release failure and succeeds`() =
        runTest {
            val window = Any()
            val attemptTimes = mutableListOf<Long>()
            var focused = false
            val confirmed =
                awaitWindowsRecallFocus(
                    isCurrent = { true },
                    acquireReadyWindow = { window },
                    isFocused = { focused },
                    requestFocus = {
                        attemptTimes += testScheduler.currentTime
                        // First two attempts collide with Foreground Lock / Win key-up; 3rd succeeds.
                        if (attemptTimes.size == 3) {
                            focused = true
                        }
                    },
                )
            assertTrue(confirmed)
            assertEquals(listOf(0L, 75L, 150L), attemptTimes)
            assertEquals(150L, testScheduler.currentTime)
        }

    @Test
    fun `delayed focus acknowledgement after retry stops immediately without further retries`() =
        runTest {
            val window = Any()
            var requests = 0
            var focused = false
            val result =
                async {
                    awaitWindowsRecallFocus(
                        isCurrent = { true },
                        acquireReadyWindow = { window },
                        isFocused = { focused },
                        requestFocus = { requests++ },
                    )
                }
            runCurrent()
            assertEquals(1, requests)
            testScheduler.advanceTimeBy(75)
            runCurrent()
            assertEquals(2, requests)
            assertFalse(result.isCompleted)
            // Focus settles asynchronously on the next 25ms poll tick after the 2nd attempt.
            focused = true
            assertTrue(result.await())
            assertEquals(2, requests)
            assertEquals(100L, testScheduler.currentTime)
        }

    @Test
    fun `presentation retired mid-retry stops immediately without stealing focus`() =
        runTest {
            val window = Any()
            var current = true
            var requests = 0
            val result =
                async {
                    awaitWindowsRecallFocus(
                        isCurrent = { current },
                        acquireReadyWindow = { window },
                        isFocused = { false },
                        requestFocus = { requests++ },
                    )
                }
            runCurrent()
            assertEquals(1, requests)
            testScheduler.advanceTimeBy(50)
            runCurrent()
            current = false
            assertFalse(result.await())
            assertEquals(1, requests)
        }

    @Test
    fun `custom maxFocusAttempts cap is respected`() =
        runTest {
            val window = Any()
            var requests = 0
            assertFalse(
                awaitWindowsRecallFocus(
                    isCurrent = { true },
                    acquireReadyWindow = { window },
                    isFocused = { false },
                    requestFocus = { requests++ },
                    maxFocusAttempts = 2,
                    retryIntervalChecks = 2,
                ),
            )
            assertEquals(2, requests)
        }

    @Test
    fun `closed or superseded presentation never activates a late peer`() =
        runTest {
            var current = true
            var ready: Any? = null
            val result =
                async {
                    awaitWindowsRecallFocus(
                        isCurrent = { current },
                        acquireReadyWindow = { ready },
                        isFocused = { false },
                        requestFocus = { error("Retired presentation must not steal focus") },
                    )
                }
            runCurrent()
            current = false
            ready = Any()
            assertFalse(result.await())
        }

    @Test
    fun `replaced peer is not mistaken for the original focus target`() =
        runTest {
            var window = Any()
            var requests = 0
            val result =
                async {
                    awaitWindowsRecallFocus(
                        isCurrent = { true },
                        acquireReadyWindow = { window },
                        isFocused = { false },
                        requestFocus = { requests++ },
                    )
                }
            runCurrent()
            window = Any()
            assertFalse(result.await())
            assertEquals(1, requests)
        }

    @Test
    fun `focus request cannot confirm a presentation closed during activation`() =
        runTest {
            val window = Any()
            var current = true
            var focused = false
            assertFalse(
                awaitWindowsRecallFocus(
                    isCurrent = { current },
                    acquireReadyWindow = { window },
                    isFocused = { focused },
                    requestFocus = {
                        current = false
                        focused = true
                    },
                ),
            )
        }

    @Test
    fun `cancellation prevents any delayed activation`() =
        runTest {
            var ready: Any? = null
            val result =
                async {
                    awaitWindowsRecallFocus(
                        isCurrent = { true },
                        acquireReadyWindow = { ready },
                        isFocused = { false },
                        requestFocus = { error("Cancelled request must never raise a window") },
                    )
                }
            runCurrent()
            result.cancel()
            ready = Any()
            result.join()
            assertTrue(result.isCancelled)
        }
}

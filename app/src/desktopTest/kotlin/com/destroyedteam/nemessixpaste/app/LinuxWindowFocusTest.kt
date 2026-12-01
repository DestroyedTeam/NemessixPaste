package com.destroyedteam.nemessixpaste.app

import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LinuxWindowFocusTest {
    @Test
    fun `waits for a showing focusable peer and then an actual focus acknowledgement`() =
        runTest {
            val window = Any()
            var readinessChecks = 0
            var requests = 0
            var focused = false
            val result =
                async {
                    awaitLinuxWindowFocus(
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
    fun `already focused recall requires no remote desktop authorization or activation`() =
        runTest {
            val window = Any()
            assertTrue(
                awaitLinuxWindowFocus(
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
                awaitLinuxWindowFocus<Any>(
                    isCurrent = { true },
                    acquireReadyWindow = { null },
                    isFocused = { error("No peer") },
                    requestFocus = { error("No peer") },
                ),
            )
            assertEquals(1000L, testScheduler.currentTime)
        }

    @Test
    fun `declined activation is not success and is not repeatedly raised`() =
        runTest {
            val window = Any()
            var requests = 0
            assertFalse(
                awaitLinuxWindowFocus(
                    isCurrent = { true },
                    acquireReadyWindow = { window },
                    isFocused = { false },
                    requestFocus = { requests++ },
                ),
            )
            assertEquals(1, requests)
            assertEquals(1000L, testScheduler.currentTime)
        }

    @Test
    fun `closed or superseded presentation never activates a late peer`() =
        runTest {
            var current = true
            var ready: Any? = null
            val result =
                async {
                    awaitLinuxWindowFocus(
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
                    awaitLinuxWindowFocus(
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
                awaitLinuxWindowFocus(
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
                    awaitLinuxWindowFocus(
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

    @Test
    fun `XWayland activation never uses the portal clock as an X server time`() {
        assertEquals(null, linuxActivationTimestamp(WindowTrigger.SHORTCUT, true, 12345))
        assertEquals(null, linuxActivationTimestamp(WindowTrigger.MENU, false, 12345))
        assertEquals(12345L, linuxActivationTimestamp(WindowTrigger.SHORTCUT, false, 12345))
    }
}

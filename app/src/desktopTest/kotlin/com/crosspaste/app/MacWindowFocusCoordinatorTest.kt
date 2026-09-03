package com.crosspaste.app

import kotlinx.coroutines.runBlocking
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

        val result =
            runBlocking {
                coordinator.focus(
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

        val result =
            runBlocking {
                coordinator.focus(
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

        val result =
            runBlocking {
                coordinator.focus(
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

        val result =
            runBlocking {
                coordinator.focus(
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

        val result =
            runBlocking {
                coordinator.focus(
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

    private fun createCoordinator(clock: FakeClock): MacWindowFocusCoordinator =
        MacWindowFocusCoordinator(
            firstReadyTimeoutMillis = FIRST_READY_TIMEOUT_MILLIS,
            retryReadyTimeoutMillis = RETRY_READY_TIMEOUT_MILLIS,
            readyPollMillis = READY_POLL_MILLIS,
            retryDelayMillis = RETRY_DELAY_MILLIS,
            sleep = clock::sleep,
            nanoTime = clock::nanoTime,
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
        const val NANOS_PER_MILLISECOND: Long = 1_000_000L
        const val CONFIRMED_STATUS: Int =
            MacWindowFocusStatus.VISIBLE or MacWindowFocusStatus.KEY or MacWindowFocusStatus.APP_ACTIVE
    }
}

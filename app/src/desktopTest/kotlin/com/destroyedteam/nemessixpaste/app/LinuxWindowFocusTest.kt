package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.platform.linux.api.sanitizeX11ServerTime
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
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
    fun `declined activation retries up to bounded maxAttempts and stops raising`() =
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
            assertEquals(DEFAULT_LINUX_FOCUS_MAX_ATTEMPTS, requests)
            assertEquals(1000L, testScheduler.currentTime)
        }

    @Test
    fun `transient WM delay or key-release race recovers on a later bounded retry`() =
        runTest {
            val window = Any()
            var requests = 0
            var focused = false
            val result =
                async {
                    awaitLinuxWindowFocus(
                        isCurrent = { true },
                        acquireReadyWindow = { window },
                        isFocused = { focused },
                        requestFocus = {
                            requests++
                            if (requests == 3) focused = true
                        },
                    )
                }
            assertTrue(result.await())
            assertEquals(3, requests)
            assertEquals(200L, testScheduler.currentTime)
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
    fun `activation timestamp never forwards JVM epoch milliseconds or portal clock to X11`() {
        val epochMs = System.currentTimeMillis()
        assertNull(linuxActivationTimestamp(WindowTrigger.SHORTCUT, true, epochMs))
        assertNull(linuxActivationTimestamp(WindowTrigger.MENU, false, epochMs))
        assertNull(linuxActivationTimestamp(WindowTrigger.SHORTCUT, false, epochMs))
        assertNull(linuxActivationTimestamp(WindowTrigger.SHORTCUT, false, 12345L))

        assertEquals(0L, sanitizeX11ServerTime(null))
        assertEquals(0L, sanitizeX11ServerTime(0L))
        assertEquals(0L, sanitizeX11ServerTime(-42L))
        assertEquals(0L, sanitizeX11ServerTime(epochMs))
        assertEquals(0L, sanitizeX11ServerTime(0x1_0000_0000L))
        assertEquals(12345L, sanitizeX11ServerTime(12345L))
        assertEquals(0xFFFF_FFFFL, sanitizeX11ServerTime(0xFFFF_FFFFL))
    }

    @Test
    fun `resolveLinuxX11Window prefers live peer XID and refreshes stale cache on retry`() {
        var titleLookups = 0
        // Live displayable peer XID supersedes a stale cached handle without title lookup.
        val liveResolved =
            resolveLinuxX11Window(
                isPeerDisplayable = true,
                cachedWindow = 0x100L,
                forceRefresh = false,
                resolveLivePeerWindow = { 0x200L },
                findWindowByTitle = {
                    titleLookups++
                    0x300L
                },
            )
        assertEquals(0x200L, liveResolved)
        assertEquals(0, titleLookups)

        // When live peer XID is unavailable, reuse cached window on initial attempt...
        val cachedFallback =
            resolveLinuxX11Window(
                isPeerDisplayable = true,
                cachedWindow = 0x100L,
                forceRefresh = false,
                resolveLivePeerWindow = { null },
                findWindowByTitle = {
                    titleLookups++
                    0x300L
                },
            )
        assertEquals(0x100L, cachedFallback)
        assertEquals(0, titleLookups)

        // ...but forceRefresh bypasses the stale cache and re-queries by title.
        val refreshed =
            resolveLinuxX11Window(
                isPeerDisplayable = false,
                cachedWindow = 0x100L,
                forceRefresh = true,
                resolveLivePeerWindow = { error("Non-displayable peer must not be queried") },
                findWindowByTitle = {
                    titleLookups++
                    0x300L
                },
            )
        assertEquals(0x300L, refreshed)
        assertEquals(1, titleLookups)
    }
}

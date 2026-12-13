package com.destroyedteam.nemessixpaste.platform.macos

import com.destroyedteam.nemessixpaste.app.MacWindowFocusGenerationSource
import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import com.sun.jna.Memory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@EnabledOnOs(OS.MAC)
class MacosWindowFocusApiTest {

    @Test
    fun `malformed capture envelope releases its out of band native lease`() {
        val released = mutableListOf<Long>()
        assertNull(
            consumeCapturedFocusEnvelope(
                raw = "not-versioned-metadata",
                leasedTargetToken = 41L,
                releaseNative = { token -> released.add(token) },
            ),
        )
        assertEquals(listOf(41L), released)

        val validForDifferentToken =
            listOf(
                "1",
                "42",
                "123",
                encodeMetadata("com.example.Editor"),
                encodeMetadata("Editor"),
                encodeMetadata("ax-window:123:42"),
            ).joinToString("|")
        assertNull(
            consumeCapturedFocusEnvelope(
                raw = validForDifferentToken,
                leasedTargetToken = 43L,
                releaseNative = { token -> released.add(token) },
            ),
        )
        assertEquals(listOf(41L, 43L), released)
    }

    @Test
    fun `valid capture envelope preserves its native lease`() {
        val released = mutableListOf<Long>()
        val raw =
            listOf(
                "1",
                "44",
                "321",
                encodeMetadata("com.example.Editor"),
                encodeMetadata("Editor"),
                encodeMetadata("ax-window:321:44"),
            ).joinToString("|")

        val target =
            assertNotNull(
                consumeCapturedFocusEnvelope(
                    raw = raw,
                    leasedTargetToken = 44L,
                    releaseNative = { token -> released.add(token) },
                ),
            )
        assertEquals(44L, target.token)
        assertTrue(released.isEmpty())
    }

    @Test
    fun `native focus ABI enforces monotonic generations and permanent tombstones`() {
        val api = MacosApi.INSTANCE
        val first = MacWindowFocusGenerationSource.next()

        assertEquals(1, api.activateWindowFocusGeneration(first))
        assertEquals(1, api.activateWindowFocusGeneration(first), "current activation is idempotent")
        assertEquals(1, api.isWindowFocusGenerationLatest(first))
        // A current generation reaches the operation and returns the null-handle result without
        // opening or focusing a real window.
        assertEquals(0, api.bringWindowToFront(null, 0, first, NATIVE_CALL_TIMEOUT_MILLIS))

        assertEquals(1, api.retireWindowFocusGeneration(first))
        assertEquals(1, api.drainWindowFocusMainQueue(NATIVE_CALL_TIMEOUT_MILLIS))
        assertEquals(1, api.orderOutSearchWindows(first, "Test Editor", "Test Search", NATIVE_CALL_TIMEOUT_MILLIS))
        // Explicit restore is legal after retirement while A remains the latest generation.
        assertEquals(1, api.isWindowFocusGenerationLatest(first))

        val second = MacWindowFocusGenerationSource.next()
        assertEquals(1, api.activateWindowFocusGeneration(second))
        // B committed between A's Kotlin guard and native restore closure: A must no-op while B's
        // native action remains legal.
        assertEquals(0, api.isWindowFocusGenerationLatest(first))
        assertEquals(0, api.orderOutSearchWindows(first, "Test Editor", "Test Search", NATIVE_CALL_TIMEOUT_MILLIS))
        assertEquals(1, api.isWindowFocusGenerationLatest(second))
        assertEquals(0, api.activateWindowFocusGeneration(first), "late A cannot replace B")
        assertEquals(
            WINDOW_FOCUS_CANCELLED,
            api.bringWindowToFront(null, 0, first, NATIVE_CALL_TIMEOUT_MILLIS),
        )
        assertEquals(0, api.retireWindowFocusGeneration(first), "old cancel cannot affect B")
        assertEquals(0, api.bringWindowToFront(null, 0, second, NATIVE_CALL_TIMEOUT_MILLIS))

        assertEquals(1, api.retireWindowFocusGeneration(second))
        assertEquals(1, api.isWindowFocusGenerationLatest(second), "B restore closure may run")
        val third = MacWindowFocusGenerationSource.next()
        assertEquals(1, api.activateWindowFocusGeneration(third))
        // A newer recall committed after B restored focus but before its delayed 200 ms paste.
        assertEquals(0, api.isWindowFocusGenerationLatest(second), "B delayed paste must no-op")
        assertEquals(1, api.isWindowFocusGenerationLatest(third), "new recall action remains legal")

        val cancelledBeforeActivation = MacWindowFocusGenerationSource.next()
        assertEquals(1, api.retireWindowFocusGeneration(cancelledBeforeActivation))
        assertEquals(
            0,
            api.activateWindowFocusGeneration(cancelledBeforeActivation),
            "cancel-before-activate is a permanent tombstone",
        )
        assertEquals(
            WINDOW_FOCUS_CANCELLED,
            api.bringWindowToFront(null, 0, cancelledBeforeActivation, NATIVE_CALL_TIMEOUT_MILLIS),
        )

        val finalGeneration = MacWindowFocusGenerationSource.next()
        assertEquals(1, api.activateWindowFocusGeneration(finalGeneration))
        assertEquals(1, api.retireWindowFocusGeneration(finalGeneration))
        assertEquals(0, api.activateWindowFocusGeneration(finalGeneration), "cancelled generation cannot revive")
        assertEquals(
            WINDOW_FOCUS_CANCELLED,
            api.bringWindowToFront(null, 0, finalGeneration, NATIVE_CALL_TIMEOUT_MILLIS),
        )
    }

    @Test
    fun `cancel before blocking native paste starts is a permanent request tombstone`() {
        val api = MacosApi.INSTANCE
        val generation = MacWindowFocusGenerationSource.next()
        val request = MacSearchPasteRequestSource.next()
        val target = captureAndBindTarget(api, generation)
        assertEquals(1, api.activateWindowFocusGeneration(generation))
        assertEquals(1, api.retireWindowFocusGeneration(generation))

        try {
            assertEquals(0, api.cancelSearchPasteRequest(request), "no waiter exists yet")
            assertEquals(
                SEARCH_PASTE_CANCELLED,
                api.searchToBackAndPaste(
                    target.token,
                    pasteKeyMemory(),
                    PASTE_KEY_COUNT,
                    generation,
                    request,
                    SEARCH_PASTE_TEST_TIMEOUT_MILLIS,
                ),
            )
            assertEquals(0, api.getSearchPasteRequestPhase(request))
        } finally {
            assertEquals(1, api.releaseSearchFocusTarget(target.token))
        }
    }

    // These three live restore/injection tests require an authorized disposable editor with an
    // editable AX control in the foreground. They must not run against an arbitrary developer app:
    // absence of that control correctly cancels before RESTORED, and a scheduling delay could let
    // the test post a real paste. Deterministic cancellation/publication tests run in the coordinator
    // suite; opt into this integration layer only with the disposable target prepared.
    @Test
    @EnabledIfEnvironmentVariable(named = "NEMESSIXPASTE_LIVE_PASTE_TESTS", matches = "1")
    fun `native paste timeout cancels delayed injection before clipboard can advance`() {
        val api = MacosApi.INSTANCE
        val generation = MacWindowFocusGenerationSource.next()
        val request = MacSearchPasteRequestSource.next()
        val target = captureAndBindTarget(api, generation)
        assertEquals(1, api.activateWindowFocusGeneration(generation))
        assertEquals(1, api.retireWindowFocusGeneration(generation))

        try {
            assertEquals(
                SEARCH_PASTE_TIMED_OUT,
                api.searchToBackAndPaste(
                    target.token,
                    pasteKeyMemory(),
                    PASTE_KEY_COUNT,
                    generation,
                    request,
                    1,
                ),
            )
            assertEquals(0, api.getSearchPasteRequestPhase(request))
        } finally {
            assertEquals(1, api.releaseSearchFocusTarget(target.token))
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "NEMESSIXPASTE_LIVE_PASTE_TESTS", matches = "1")
    fun `new focus generation between restore and delayed paste cancels native ack`() =
        runBlocking {
            val api = MacosApi.INSTANCE
            val firstGeneration = MacWindowFocusGenerationSource.next()
            val request = MacSearchPasteRequestSource.next()
            val target = captureAndBindTarget(api, firstGeneration)
            assertEquals(1, api.activateWindowFocusGeneration(firstGeneration))
            assertEquals(1, api.retireWindowFocusGeneration(firstGeneration))

            try {
                val firstPaste =
                    async(Dispatchers.IO) {
                        api.searchToBackAndPaste(
                            target.token,
                            pasteKeyMemory(),
                            PASTE_KEY_COUNT,
                            firstGeneration,
                            request,
                            SEARCH_PASTE_TEST_TIMEOUT_MILLIS,
                        )
                    }
                withTimeout(SEARCH_PASTE_TEST_TIMEOUT_MILLIS.toLong()) {
                    while (api.getSearchPasteRequestPhase(request) != SEARCH_PASTE_PHASE_RESTORED) {
                        delay(2)
                    }
                }

                val secondGeneration = MacWindowFocusGenerationSource.next()
                assertEquals(1, api.activateWindowFocusGeneration(secondGeneration))
                assertEquals(
                    SEARCH_PASTE_CANCELLED,
                    withTimeout(SEARCH_PASTE_TEST_TIMEOUT_MILLIS.toLong()) { firstPaste.await() },
                )
                assertEquals(0, api.isWindowFocusGenerationLatest(firstGeneration))
                assertEquals(0, api.getSearchPasteRequestPhase(request))
                assertTrue(api.retireWindowFocusGeneration(secondGeneration) != 0)
            } finally {
                assertEquals(1, api.releaseSearchFocusTarget(target.token))
            }
        }

    @Test
    @EnabledIfEnvironmentVariable(named = "NEMESSIXPASTE_LIVE_PASTE_TESTS", matches = "1")
    fun `late stale generation request cannot evict active newer paste request`() =
        runBlocking {
            val api = MacosApi.INSTANCE
            val staleGeneration = MacWindowFocusGenerationSource.next()
            val staleTarget = captureAndBindTarget(api, staleGeneration)
            assertEquals(1, api.activateWindowFocusGeneration(staleGeneration))
            assertEquals(1, api.retireWindowFocusGeneration(staleGeneration))

            val currentGeneration = MacWindowFocusGenerationSource.next()
            val currentRequest = MacSearchPasteRequestSource.next()
            val currentTarget = captureAndBindTarget(api, currentGeneration)
            assertEquals(1, api.activateWindowFocusGeneration(currentGeneration))
            assertEquals(1, api.retireWindowFocusGeneration(currentGeneration))
            try {
                val currentPaste =
                    async(Dispatchers.IO) {
                        api.searchToBackAndPaste(
                            currentTarget.token,
                            pasteKeyMemory(),
                            PASTE_KEY_COUNT,
                            currentGeneration,
                            currentRequest,
                            SEARCH_PASTE_TEST_TIMEOUT_MILLIS,
                        )
                    }
                withTimeout(SEARCH_PASTE_TEST_TIMEOUT_MILLIS.toLong()) {
                    while (api.getSearchPasteRequestPhase(currentRequest) != SEARCH_PASTE_PHASE_RESTORED) {
                        delay(2)
                    }
                }

                val lateStaleRequest = MacSearchPasteRequestSource.next()
                assertEquals(
                    SEARCH_PASTE_CANCELLED,
                    api.searchToBackAndPaste(
                        staleTarget.token,
                        pasteKeyMemory(),
                        PASTE_KEY_COUNT,
                        staleGeneration,
                        lateStaleRequest,
                        SEARCH_PASTE_TEST_TIMEOUT_MILLIS,
                    ),
                )
                assertEquals(
                    SEARCH_PASTE_PHASE_RESTORED,
                    api.getSearchPasteRequestPhase(currentRequest),
                    "stale A must not advance the request watermark or evict B",
                )

                assertEquals(1, api.cancelSearchPasteRequest(currentRequest))
                assertEquals(
                    SEARCH_PASTE_CANCELLED,
                    withTimeout(SEARCH_PASTE_TEST_TIMEOUT_MILLIS.toLong()) { currentPaste.await() },
                )
                assertEquals(0, api.getSearchPasteRequestPhase(lateStaleRequest))
            } finally {
                assertEquals(1, api.releaseSearchFocusTarget(staleTarget.token))
                assertEquals(1, api.releaseSearchFocusTarget(currentTarget.token))
            }
        }

    @Test
    fun `window focus signal completes retries but preserves B ordering turn`() {
        val api = MacosApi.INSTANCE
        val generation = MacWindowFocusGenerationSource.next()
        val completedBefore = api.getLastCompletedWindowFocusOrderingGeneration()

        assertEquals(1, api.activateWindowFocusGeneration(generation))
        assertEquals(
            1,
            api.enqueueSearchWindowFocusOrdering(
                generation,
                "__nemessixpaste_missing_ordering_test_window__",
                0,
            ),
        )
        assertEquals(1, api.isWindowFocusOrderingGenerationActive(generation))

        // Models AWT windowGainedFocus arriving before the fallback retry. It may complete the
        // regular request immediately, but B still needs one native main-queue turn after any A
        // restore that already crossed its generation check.
        assertEquals(1, api.completeWindowFocusGeneration(generation))
        assertEquals(1, api.drainWindowFocusMainQueue(NATIVE_CALL_TIMEOUT_MILLIS))

        assertEquals(0, api.isWindowFocusOrderingGenerationActive(generation))
        assertEquals(generation, api.getLastCompletedWindowFocusOrderingGeneration())
        assertTrue(generation > completedBefore)
        assertEquals(1, api.isWindowFocusGenerationLatest(generation))
        assertEquals(1, api.retireWindowFocusGeneration(generation))
    }

    @Test
    fun `captured target ABI is versioned generation bound and released exactly once`() {
        val api = MacosApi.INSTANCE
        val initialCount = api.getSearchFocusTargetCount()
        val generation = MacWindowFocusGenerationSource.next()
        val target = captureTarget(api)

        assertEquals(MacCapturedFocusTarget.CURRENT_VERSION, target.version)
        assertTrue(target.processIdentifier > 0)
        assertTrue(target.windowIdentifier.startsWith("ax-window:"))
        assertEquals(initialCount + 1, api.getSearchFocusTargetCount())
        assertEquals(1, api.bindSearchFocusTarget(target.token, generation))
        assertEquals(1, api.bindSearchFocusTarget(target.token, generation), "same bind is idempotent")
        assertEquals(1, api.bindSearchFocusTarget(target.token, generation + 1), "new recall supersedes A")
        assertEquals(0, api.bindSearchFocusTarget(target.token, generation))
        assertEquals(1, api.releaseSearchFocusTarget(target.token))
        assertEquals(0, api.releaseSearchFocusTarget(target.token), "native token is exactly-once")
        assertEquals(initialCount, api.getSearchFocusTargetCount())
    }

    @Test
    fun `released exact target fails closed for restore and every paste ABI`() {
        val api = MacosApi.INSTANCE
        val generation = MacWindowFocusGenerationSource.next()
        val target = captureAndBindTarget(api, generation)
        val firstRequest = MacSearchPasteRequestSource.next()
        val laterRequest = MacSearchPasteRequestSource.next()
        assertEquals(1, api.activateWindowFocusGeneration(generation))
        assertEquals(1, api.retireWindowFocusGeneration(generation))
        assertEquals(1, api.releaseSearchFocusTarget(target.token))

        assertEquals(
            FOCUS_RESTORE_FAILED,
            api.restoreSearchFocusTarget(target.token, generation, SEARCH_PASTE_TEST_TIMEOUT_MILLIS),
        )
        assertEquals(
            SEARCH_PASTE_CANCELLED,
            api.searchToBackAndPaste(
                target.token,
                pasteKeyMemory(),
                PASTE_KEY_COUNT,
                generation,
                firstRequest,
                SEARCH_PASTE_TEST_TIMEOUT_MILLIS,
            ),
        )
        assertEquals(
            SEARCH_PASTE_CANCELLED,
            api.simulatePasteCommandForGeneration(
                target.token,
                pasteKeyMemory(),
                PASTE_KEY_COUNT,
                generation,
                laterRequest,
                SEARCH_PASTE_TEST_TIMEOUT_MILLIS,
            ),
        )
        assertEquals(
            0,
            api.isSearchPasteTargetCurrent(target.token, generation, SEARCH_PASTE_TEST_TIMEOUT_MILLIS),
        )
    }

    private fun pasteKeyMemory(): Memory =
        Memory((PASTE_KEY_COUNT * Int.SIZE_BYTES).toLong()).apply {
            setInt(0L, MAC_COMMAND_KEY_CODE)
            setInt(Int.SIZE_BYTES.toLong(), MAC_V_KEY_CODE)
        }

    private fun encodeMetadata(value: String): String =
        Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun captureAndBindTarget(
        api: MacosApi,
        generation: Long,
    ): MacCapturedFocusTarget =
        captureTarget(api).also {
            assertEquals(1, api.bindSearchFocusTarget(it.token, generation))
        }

    private fun captureTarget(api: MacosApi): MacCapturedFocusTarget {
        api.startSearchFocusTargetMonitor()
        assertEquals(1, api.drainWindowFocusMainQueue(NATIVE_CALL_TIMEOUT_MILLIS))
        val target =
            assertNotNull(
                MacAppUtils.captureSearchFocusTarget(
                    excludedBundleIdentifier = "",
                    requestedAtEpochMillis = System.currentTimeMillis(),
                ),
            )
        assertEquals(1, api.drainWindowFocusMainQueue(NATIVE_CALL_TIMEOUT_MILLIS))
        return target
    }

    private companion object {
        const val WINDOW_FOCUS_CANCELLED: Int = 1 shl 3
        const val FOCUS_RESTORE_FAILED: Int = 0
        const val SEARCH_PASTE_CANCELLED: Int = 2
        const val SEARCH_PASTE_TIMED_OUT: Int = 3
        const val SEARCH_PASTE_PHASE_RESTORED: Int = 2
        const val SEARCH_PASTE_TEST_TIMEOUT_MILLIS: Int = 1_000
        const val NATIVE_CALL_TIMEOUT_MILLIS: Int = 1_000
        const val PASTE_KEY_COUNT: Int = 2
        const val MAC_COMMAND_KEY_CODE: Int = 0x37
        const val MAC_V_KEY_CODE: Int = 0x09
    }
}

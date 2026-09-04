package com.crosspaste.platform.macos

import com.crosspaste.app.MacWindowFocusGenerationSource
import com.crosspaste.platform.macos.api.MacosApi
import com.sun.jna.Memory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@EnabledOnOs(OS.MAC)
class MacosWindowFocusApiTest {

    @Test
    fun `native focus ABI enforces monotonic generations and permanent tombstones`() {
        val api = MacosApi.INSTANCE
        val first = MacWindowFocusGenerationSource.next()

        assertEquals(1, api.activateWindowFocusGeneration(first))
        assertEquals(1, api.activateWindowFocusGeneration(first), "current activation is idempotent")
        assertEquals(1, api.isWindowFocusGenerationLatest(first))
        // A current generation reaches the operation and returns the null-handle result without
        // opening or focusing a real window.
        assertEquals(0, api.bringWindowToFront(null, 0, first))

        assertEquals(1, api.retireWindowFocusGeneration(first))
        api.drainWindowFocusMainQueue()
        // Explicit restore is legal after retirement while A remains the latest generation.
        assertEquals(1, api.isWindowFocusGenerationLatest(first))

        val second = MacWindowFocusGenerationSource.next()
        assertEquals(1, api.activateWindowFocusGeneration(second))
        // B committed between A's Kotlin guard and native restore closure: A must no-op while B's
        // native action remains legal.
        assertEquals(0, api.isWindowFocusGenerationLatest(first))
        assertEquals(1, api.isWindowFocusGenerationLatest(second))
        assertEquals(0, api.activateWindowFocusGeneration(first), "late A cannot replace B")
        assertEquals(WINDOW_FOCUS_CANCELLED, api.bringWindowToFront(null, 0, first))
        assertEquals(0, api.retireWindowFocusGeneration(first), "old cancel cannot affect B")
        assertEquals(0, api.bringWindowToFront(null, 0, second))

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
            api.bringWindowToFront(null, 0, cancelledBeforeActivation),
        )

        val finalGeneration = MacWindowFocusGenerationSource.next()
        assertEquals(1, api.activateWindowFocusGeneration(finalGeneration))
        assertEquals(1, api.retireWindowFocusGeneration(finalGeneration))
        assertEquals(0, api.activateWindowFocusGeneration(finalGeneration), "cancelled generation cannot revive")
        assertEquals(WINDOW_FOCUS_CANCELLED, api.bringWindowToFront(null, 0, finalGeneration))
    }

    @Test
    fun `cancel before blocking native paste starts is a permanent request tombstone`() {
        val api = MacosApi.INSTANCE
        val generation = MacWindowFocusGenerationSource.next()
        val request = MacSearchPasteRequestSource.next()
        assertEquals(1, api.activateWindowFocusGeneration(generation))
        assertEquals(1, api.retireWindowFocusGeneration(generation))

        assertEquals(0, api.cancelSearchPasteRequest(request), "no waiter exists yet")
        assertEquals(
            SEARCH_PASTE_CANCELLED,
            api.searchToBackAndPaste(
                activeBundleIdentifier(),
                pasteKeyMemory(),
                PASTE_KEY_COUNT,
                generation,
                request,
                SEARCH_PASTE_TEST_TIMEOUT_MILLIS,
            ),
        )
        assertEquals(0, api.getSearchPasteRequestPhase(request))
    }

    @Test
    fun `native paste timeout cancels delayed injection before clipboard can advance`() {
        val api = MacosApi.INSTANCE
        val generation = MacWindowFocusGenerationSource.next()
        val request = MacSearchPasteRequestSource.next()
        assertEquals(1, api.activateWindowFocusGeneration(generation))
        assertEquals(1, api.retireWindowFocusGeneration(generation))

        assertEquals(
            SEARCH_PASTE_TIMED_OUT,
            api.searchToBackAndPaste(
                activeBundleIdentifier(),
                pasteKeyMemory(),
                PASTE_KEY_COUNT,
                generation,
                request,
                1,
            ),
        )
        assertEquals(0, api.getSearchPasteRequestPhase(request))
    }

    @Test
    fun `new focus generation between restore and delayed paste cancels native ack`() =
        runBlocking {
            val api = MacosApi.INSTANCE
            val firstGeneration = MacWindowFocusGenerationSource.next()
            val request = MacSearchPasteRequestSource.next()
            assertEquals(1, api.activateWindowFocusGeneration(firstGeneration))
            assertEquals(1, api.retireWindowFocusGeneration(firstGeneration))

            val firstPaste =
                async(Dispatchers.IO) {
                    api.searchToBackAndPaste(
                        activeBundleIdentifier(),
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
        }

    @Test
    fun `late stale generation request cannot evict active newer paste request`() =
        runBlocking {
            val api = MacosApi.INSTANCE
            val staleGeneration = MacWindowFocusGenerationSource.next()
            assertEquals(1, api.activateWindowFocusGeneration(staleGeneration))
            assertEquals(1, api.retireWindowFocusGeneration(staleGeneration))

            val currentGeneration = MacWindowFocusGenerationSource.next()
            val currentRequest = MacSearchPasteRequestSource.next()
            assertEquals(1, api.activateWindowFocusGeneration(currentGeneration))
            assertEquals(1, api.retireWindowFocusGeneration(currentGeneration))
            val currentPaste =
                async(Dispatchers.IO) {
                    api.searchToBackAndPaste(
                        activeBundleIdentifier(),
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
                    activeBundleIdentifier(),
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
        api.drainWindowFocusMainQueue()

        assertEquals(0, api.isWindowFocusOrderingGenerationActive(generation))
        assertEquals(generation, api.getLastCompletedWindowFocusOrderingGeneration())
        assertTrue(generation > completedBefore)
        assertEquals(1, api.isWindowFocusGenerationLatest(generation))
        assertEquals(1, api.retireWindowFocusGeneration(generation))
    }

    private fun pasteKeyMemory(): Memory =
        Memory((PASTE_KEY_COUNT * Int.SIZE_BYTES).toLong()).apply {
            setInt(0L, MAC_COMMAND_KEY_CODE)
            setInt(Int.SIZE_BYTES.toLong(), MAC_V_KEY_CODE)
        }

    private fun activeBundleIdentifier(): String {
        val activeAppInfo = assertNotNull(MacAppUtils.getCurrentActiveAppInfo())
        return activeAppInfo.lineSequence().first()
    }

    private companion object {
        const val WINDOW_FOCUS_CANCELLED: Int = 1 shl 3
        const val SEARCH_PASTE_CANCELLED: Int = 2
        const val SEARCH_PASTE_TIMED_OUT: Int = 3
        const val SEARCH_PASTE_PHASE_RESTORED: Int = 2
        const val SEARCH_PASTE_TEST_TIMEOUT_MILLIS: Int = 1_000
        const val PASTE_KEY_COUNT: Int = 2
        const val MAC_COMMAND_KEY_CODE: Int = 0x37
        const val MAC_V_KEY_CODE: Int = 0x09
    }
}

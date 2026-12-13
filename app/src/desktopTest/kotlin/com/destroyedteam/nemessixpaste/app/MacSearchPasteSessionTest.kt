package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.paste.PasteboardCommit
import com.destroyedteam.nemessixpaste.platform.macos.NexusDroidInteropPayload
import com.destroyedteam.nemessixpaste.platform.macos.NexusDroidInteropResult
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MacSearchPasteSessionTest {
    @Test
    fun `factory A and factory zero never acquire B`() =
        runBlocking {
            val lock = Any()
            var current = 10L
            var acquires = 0
            var publications = 0
            val action =
                frozenMacSearchPasteAction(MacSearchPasteSession(current, 1, 7)) { frozen ->
                    val claimed =
                        synchronized(lock) {
                            claimMacSearchPasteGeneration(current, frozen.generation, true) {
                                acquires++
                                true
                            }
                        }
                    if (claimed > 0L) publications++
                }
            val zero = frozenMacSearchPasteAction(null) { publications++ }
            current = 11L
            action()
            zero()
            assertEquals(0, acquires)
            assertEquals(0, publications)
            val valid =
                synchronized(lock) {
                    claimMacSearchPasteGeneration(current, current, true) {
                        acquires++
                        true
                    }
                }
            assertEquals(11L, valid)
            assertEquals(1, acquires)
            assertEquals(0L, claimMacSearchPasteGeneration(current, current, false) { error("capture changed") })
            assertEquals(0L, claimMacSearchPasteGeneration(current, 0L, true) { error("zero") })
        }

    @Test
    fun `capture generation identity cannot adopt a newer pending capture`() {
        val store = MacCapturedFocusTargetStore(bindNative = { _, _ -> true }, releaseNative = { true })
        val first = store.beginCapture()
        assertEquals(null, store.captureIdForGeneration(9))
        store.bind(9, first.id)
        assertEquals(first.id, store.captureIdForGeneration(9))
        val second = store.beginCapture()
        assertEquals(null, store.captureIdForGeneration(9))
        store.bind(10, second.id)
        assertEquals(null, store.captureIdForGeneration(9))
        assertEquals(second.id, store.captureIdForGeneration(10))
        assertFalse(store.releaseCapture(first.id))
        assertTrue(store.releaseCapture(second.id))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `single-select Nexus Droid interop DELIVERED incurs zero throttle delay`() =
        runTest {
            val events = mutableListOf<String>()
            runAndroidEmulatorSearchPasteSequence(
                size = 1,
                isActionCurrent = { true },
                isTargetReadyForItem = { index ->
                    events += "ready:$index"
                    true
                },
                resolveInteropItem = { index, _ ->
                    ResolvedAndroidEmulatorInteropItem(
                        payload = NexusDroidInteropPayload("text", "item-$index", emptyList()),
                        pasteData = null,
                    )
                },
                deliverInterop = { payload ->
                    events += "deliver:${payload.text}"
                    NexusDroidInteropResult.DELIVERED
                },
                onInteropDelivered = { index, _ ->
                    events += "onDelivered:$index"
                },
                preparePaste = { _, _ -> error("fallback preparePaste must not run") },
                pasteboardCommit = PasteboardCommit.IMMEDIATE,
                injectFallbackPaste = { error("fallback paste must not run") },
                onFallbackPasteFailed = { error("fallback failure handler must not run") },
            )

            assertEquals(0L, currentTime, "single-item delivery must incur zero throttle delay")
            assertEquals(listOf("ready:0", "deliver:item-0", "onDelivered:0"), events)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `multi-select Nexus Droid interop DELIVERED throttles between items without trailing delay`() =
        runTest {
            val events = mutableListOf<String>()
            val deliveryTimestamps = mutableListOf<Long>()
            runAndroidEmulatorSearchPasteSequence(
                size = 3,
                isActionCurrent = { true },
                isTargetReadyForItem = { index ->
                    events += "ready:$index"
                    true
                },
                resolveInteropItem = { index, _ ->
                    ResolvedAndroidEmulatorInteropItem(
                        payload = NexusDroidInteropPayload("text", "item-$index", emptyList()),
                        pasteData = null,
                    )
                },
                deliverInterop = { payload ->
                    deliveryTimestamps += currentTime
                    events += "deliver:${payload.text}"
                    NexusDroidInteropResult.DELIVERED
                },
                onInteropDelivered = { index, _ ->
                    events += "onDelivered:$index"
                },
                preparePaste = { _, _ -> error("fallback preparePaste must not run") },
                pasteboardCommit = PasteboardCommit.IMMEDIATE,
                injectFallbackPaste = { error("fallback paste must not run") },
                onFallbackPasteFailed = { error("fallback failure handler must not run") },
            )

            assertEquals(
                listOf(
                    0L,
                    NEXUS_DROID_INTEROP_MULTI_DELIVERY_DELAY_MILLIS,
                    2 * NEXUS_DROID_INTEROP_MULTI_DELIVERY_DELAY_MILLIS,
                ),
                deliveryTimestamps,
            )
            assertEquals(
                2 * NEXUS_DROID_INTEROP_MULTI_DELIVERY_DELAY_MILLIS,
                currentTime,
                "final item must not incur an extra trailing delay",
            )
            assertEquals(
                listOf(
                    "ready:0",
                    "deliver:item-0",
                    "onDelivered:0",
                    "ready:1",
                    "deliver:item-1",
                    "onDelivered:1",
                    "ready:2",
                    "deliver:item-2",
                    "onDelivered:2",
                ),
                events,
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `cancellation during multi-select interop throttle aborts before next delivery`() =
        runTest {
            var current = true
            val delivered = mutableListOf<Int>()
            var throttleCalls = 0

            runAndroidEmulatorSearchPasteSequence(
                size = 3,
                isActionCurrent = { current },
                isTargetReadyForItem = { index ->
                    if (index > 0) error("cancelled sequence must stop before next target check")
                    true
                },
                resolveInteropItem = { index, _ ->
                    ResolvedAndroidEmulatorInteropItem(
                        payload = NexusDroidInteropPayload("text", "item-$index", emptyList()),
                        pasteData = null,
                    )
                },
                deliverInterop = {
                    NexusDroidInteropResult.DELIVERED
                },
                onInteropDelivered = { index, _ ->
                    delivered += index
                },
                preparePaste = { _, _ -> false },
                pasteboardCommit = PasteboardCommit.IMMEDIATE,
                injectFallbackPaste = { false },
                onFallbackPasteFailed = {},
                waitBetweenInteropDeliveries = {
                    throttleCalls++
                    current = false
                },
            )

            assertEquals(1, throttleCalls)
            assertEquals(listOf(0), delivered)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `mid-sequence interop fallback disables bridge for remaining items and switches to Ctrl+V paste`() =
        runTest {
            val events = mutableListOf<String>()
            runAndroidEmulatorSearchPasteSequence(
                size = 3,
                isActionCurrent = { true },
                isTargetReadyForItem = { true },
                resolveInteropItem = { index, bridgeFailed ->
                    events += "resolve:$index:failed=$bridgeFailed"
                    ResolvedAndroidEmulatorInteropItem(
                        payload =
                            if (!bridgeFailed) {
                                NexusDroidInteropPayload("text", "item-$index", emptyList())
                            } else {
                                null
                            },
                        pasteData = null,
                    )
                },
                deliverInterop = { payload ->
                    events += "interop:${payload.text}"
                    if (payload.text == "item-0") {
                        NexusDroidInteropResult.DELIVERED
                    } else {
                        NexusDroidInteropResult.FALLBACK
                    }
                },
                onInteropDelivered = { index, _ ->
                    events += "delivered:$index"
                },
                preparePaste = { index, _ ->
                    events += "prepare:$index"
                    true
                },
                pasteboardCommit = PasteboardCommit.IMMEDIATE,
                injectFallbackPaste = { index ->
                    events += "inject:$index"
                    true
                },
                onFallbackPasteFailed = {},
                waitBetweenInteropDeliveries = { events += "interopThrottle" },
                waitBetweenFallbackPastes = { events += "fallbackDelay" },
            )

            assertEquals(
                listOf(
                    "resolve:0:failed=false",
                    "interop:item-0",
                    "delivered:0",
                    "interopThrottle",
                    "resolve:1:failed=false",
                    "interop:item-1",
                    "fallbackDelay",
                    "prepare:1",
                    "inject:1",
                    "resolve:2:failed=true",
                    "fallbackDelay",
                    "prepare:2",
                    "inject:2",
                ),
                events,
            )
        }
}

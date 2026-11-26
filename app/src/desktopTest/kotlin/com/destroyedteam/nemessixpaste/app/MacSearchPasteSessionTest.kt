package com.destroyedteam.nemessixpaste.app

import kotlinx.coroutines.runBlocking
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
}

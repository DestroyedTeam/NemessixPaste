package com.destroyedteam.nemessixpaste.ui.paste.side

import androidx.compose.ui.input.pointer.PointerEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShelfGestureTraceRecorderTest {
    @Test
    fun onlyExplicitTrueEnablesReceiverTracing() {
        assertTrue(shelfGestureTraceEnabled("true"))
        for (value in listOf(null, "", "false", "TRUE", "1", " true")) {
            assertFalse(shelfGestureTraceEnabled(value))
        }
    }

    @Test
    fun memoryAndLogOutputBothStopAt128Samples() {
        var logs = 0
        val trace = ShelfGestureTraceRecorder { logs++ }
        repeat(200) { trace.recordStage(ShelfGestureStage.GESTURE_PRESS, it.toLong()) }
        assertEquals(128, trace.snapshot().size)
        assertEquals(128, logs)
        assertEquals(72, trace.droppedCount())
        assertEquals(127L, trace.snapshot().last().cardToken)
    }

    @Test
    fun loggerFailureCannotChangeGestureOrPasteControlFlow() {
        val trace = ShelfGestureTraceRecorder { error("fixture sink unavailable") }
        assertTrue(trace.record(ShelfGestureTraceSample(ShelfGestureStage.DOUBLE_TAP, 1L)))
        assertEquals(1, trace.snapshot().size)
    }

    @Test
    fun cardTokensAreEphemeralCountersNotHistoryIds() {
        val trace = ShelfGestureTraceRecorder()
        assertEquals(1L, trace.nextCardToken())
        assertEquals(2L, trace.nextCardToken())
        assertEquals(1L, ShelfGestureTraceRecorder().nextCardToken())
    }

    @Test
    fun sampleSchemaCannotCarryTextTitlesUrlsFilenamesOrCoordinates() {
        assertFalse(ShelfGestureTraceSample::class.java.declaredFields.any { it.type == String::class.java })
        val names = ShelfGestureTraceSample::class.java.declaredFields.map { it.name.lowercase() }
        assertFalse(
            names.any { name ->
                name in
                    setOf("text", "body", "title", "url", "filename", "x", "y", "point", "position")
            },
        )
    }

    @Test
    fun aReadbackCopyCannotChangeTheBoundedInternalSnapshot() {
        val trace = ShelfGestureTraceRecorder()
        trace.recordStage(ShelfGestureStage.CONFIG, 1L)
        val previous = trace.snapshot()
        trace.recordStage(ShelfGestureStage.DOUBLE_TAP, 1L)
        assertEquals(1, previous.size)
        assertEquals(2, trace.snapshot().size)
    }

    @Test
    fun missingAwtMetadataRemainsUnknownRatherThanInventedZeroes() {
        val trace = ShelfGestureTraceRecorder()
        trace.recordPointer(ShelfGestureStage.POINTER_PRESS, 1L, PointerEvent(emptyList()))
        val sample = trace.snapshot().single()
        assertNull(sample.composeUptimeMillis)
        assertNull(sample.awtWhenMillis)
        assertNull(sample.awtClickCount)
        assertNull(sample.awtButton)
        assertNull(sample.awtModifiersEx)
    }
}

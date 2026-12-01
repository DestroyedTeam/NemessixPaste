package com.destroyedteam.nemessixpaste.ui.paste.side

import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropTransferAction
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.DragAndDropTransferable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerKeyboardModifiers
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.ui.search.side.resolveShelfModifierState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import java.awt.Panel
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseEvent
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalComposeUiApi::class)
class SidePasteItemGestureTest {
    private class Harness(
        initialShift: Boolean = false,
        trace: ShelfGestureTraceRecorder? = null,
    ) : AutoCloseable {
        private val scheduler = TestCoroutineScheduler()
        var shift by mutableStateOf(initialShift)
        var revision by mutableStateOf(0)
        var itemKey by mutableStateOf(7L)
        var dragSourceReady by mutableStateOf(false)
        val presses = mutableListOf<Pair<Int, Boolean>>()
        val pastes = mutableListOf<Int>()
        val scene =
            ImageComposeScene(
                width = 100,
                height = 100,
                density = Density(1f),
                coroutineContext = UnconfinedTestDispatcher(scheduler),
            ) {
                val renderedShift = shift
                val renderedRevision = revision
                val dragModifier =
                    if (dragSourceReady) {
                        Modifier.dragAndDropSource { offset ->
                            DragAndDropTransferData(
                                transferable = DragAndDropTransferable(StringSelection("demo")),
                                supportedActions = listOf(DragAndDropTransferAction.Copy),
                                dragDecorationOffset = offset,
                            )
                        }
                    } else {
                        Modifier
                    }
                Box(
                    Modifier
                        .size(100.dp)
                        .sidePasteItemGestures(
                            itemKey = itemKey,
                            onPress = { shiftPressed -> presses += renderedRevision to shiftPressed },
                            onDoubleTap = { shiftPressed -> if (!shiftPressed) pastes += renderedRevision },
                            trace = trace,
                        ).then(dragModifier),
                )
            }

        init {
            render()
        }

        private fun render() {
            scene.render(scheduler.currentTime * 1_000_000L).close()
        }

        fun recompose() {
            scheduler.runCurrent()
            render()
            scheduler.runCurrent()
        }

        private fun event(
            type: PointerEventType,
            down: Boolean = false,
            pointerShift: Boolean = shift,
            nativeEvent: Any? = null,
        ) {
            scene.sendPointerEvent(
                eventType = type,
                position = Offset(40f, 40f),
                timeMillis = scheduler.currentTime,
                buttons = PointerButtons(isPrimaryPressed = down),
                keyboardModifiers = PointerKeyboardModifiers(isShiftPressed = pointerShift),
                nativeEvent = nativeEvent,
                button = if (type == PointerEventType.Move) null else PointerButton.Primary,
            )
            scheduler.runCurrent()
            render()
        }

        fun hover() = event(PointerEventType.Move)

        fun tap(
            pointerShift: Boolean = shift,
            nativeClickCount: Int? = null,
        ) {
            val awtPress =
                nativeClickCount?.let { count ->
                    MouseEvent(
                        Panel(),
                        MouseEvent.MOUSE_PRESSED,
                        scheduler.currentTime,
                        if (pointerShift) MouseEvent.SHIFT_DOWN_MASK else 0,
                        40,
                        40,
                        count,
                        false,
                        MouseEvent.BUTTON1,
                    )
                }
            val awtRelease =
                nativeClickCount?.let { count ->
                    MouseEvent(
                        Panel(),
                        MouseEvent.MOUSE_RELEASED,
                        scheduler.currentTime + 10,
                        if (pointerShift) MouseEvent.SHIFT_DOWN_MASK else 0,
                        40,
                        40,
                        count,
                        false,
                        MouseEvent.BUTTON1,
                    )
                }
            event(PointerEventType.Press, down = true, pointerShift = pointerShift, nativeEvent = awtPress)
            scheduler.advanceTimeBy(10)
            event(PointerEventType.Release, down = false, pointerShift = pointerShift, nativeEvent = awtRelease)
        }

        fun advance(ms: Long) {
            scheduler.advanceTimeBy(ms)
            scheduler.runCurrent()
            render()
        }

        override fun close() {
            scene.close()
        }
    }

    @Test
    fun plainStableCardStillDoubleTapsExactlyOnce() {
        Harness().use {
            it.hover()
            it.tap()
            it.advance(100)
            it.tap()
            assertEquals(listOf(0), it.pastes)
            assertEquals(2, it.presses.size)
        }
    }

    @Test
    fun releasingRecallShiftRefreshesDoubleTapWithoutRestartingRecognition() {
        Harness(initialShift = true).use {
            it.hover() // Start the real pointer coroutine while recall Shift is still represented.
            it.shift = false
            it.recompose()
            it.tap()
            it.advance(100)
            it.tap()
            assertEquals(listOf(0), it.pastes, "The card must not keep the recall chord's old Shift=true callback")
            assertEquals(listOf(false, false), it.presses.map { pair -> pair.second })
        }
    }

    @Test
    fun selectionRecompositionBetweenTwoTapsUsesLatestCallbackWithoutLosingDoubleTap() {
        Harness().use {
            it.hover()
            it.tap()
            it.revision = 1
            it.recompose()
            it.advance(100)
            it.tap()
            assertEquals(listOf(1), it.pastes, "A stable card must call the latest callback, not its first composition")
            assertEquals(listOf(0, 1), it.presses.map { pair -> pair.first })
        }
    }

    @Test
    fun pressingShiftAfterFirstTapDoesNotInvokeTheOldUnmodifiedPasteAction() {
        Harness().use {
            it.hover()
            it.tap()
            it.shift = true
            it.recompose()
            it.advance(100)
            it.tap()
            assertEquals(emptyList(), it.pastes)
            assertEquals(listOf(false, true), it.presses.map { pair -> pair.second })
        }
    }

    @Test
    fun aDifferentCardIdentityCancelsThePreviousPendingDoubleTap() {
        val trace = ShelfGestureTraceRecorder()
        Harness(trace = trace).use {
            it.hover()
            it.tap()
            it.itemKey = 8L
            it.revision = 8
            it.recompose()
            it.advance(100)
            it.tap()
            assertEquals(emptyList(), it.pastes)
            kotlin.test.assertTrue(
                trace.snapshot().any { sample ->
                    sample.stage ==
                        ShelfGestureStage.RECOGNIZER_CANCELLED
                },
            )
        }
    }

    @Test
    fun optInTraceObservesWithoutConsumingTheSuccessfulDoubleTap() {
        val trace = ShelfGestureTraceRecorder()
        Harness(trace = trace).use {
            it.hover()
            it.tap()
            it.advance(100)
            it.tap()
            assertEquals(listOf(0), it.pastes)
            val samples = trace.snapshot()
            assertEquals(2, samples.count { sample -> sample.stage == ShelfGestureStage.POINTER_PRESS })
            assertEquals(2, samples.count { sample -> sample.stage == ShelfGestureStage.POINTER_RELEASE })
            assertEquals(1, samples.count { sample -> sample.stage == ShelfGestureStage.DOUBLE_TAP })
            val config = samples.first { sample -> sample.stage == ShelfGestureStage.CONFIG }
            kotlin.test.assertTrue(config.effectiveDoubleTapMinMillis!! > 0)
            kotlin.test.assertTrue(config.effectiveDoubleTapTimeoutMillis!! > config.effectiveDoubleTapMinMillis)
            val pointer = samples.first { sample -> sample.stage == ShelfGestureStage.POINTER_PRESS }
            kotlin.test.assertNotNull(pointer.composeUptimeMillis)
            kotlin.test.assertNull(pointer.awtWhenMillis) // The offscreen fixture has no AWT/native event.
            kotlin.test.assertNull(pointer.awtClickCount)
        }
    }

    @Test
    fun doubleTapBoundaryMatrixUsesTheActualReceiverConfiguration() {
        for (gap in listOf(20L, 39L, 40L, 60L, 100L, 299L, 300L, 320L)) {
            val trace = ShelfGestureTraceRecorder()
            Harness(trace = trace).use {
                it.hover()
                it.tap()
                it.advance(gap)
                it.tap()
                val config = trace.snapshot().first { sample -> sample.stage == ShelfGestureStage.CONFIG }
                val expected =
                    gap >= config.effectiveDoubleTapMinMillis!! && gap < config.effectiveDoubleTapTimeoutMillis!!
                assertEquals(if (expected) 1 else 0, it.pastes.size, "receiver gap=$gap config=$config")
            }
        }
    }

    @Test
    fun dragSourceBecomingReadyBetweenTwoTapsDoesNotCancelDoubleTap() {
        val trace = ShelfGestureTraceRecorder()
        Harness(trace = trace).use {
            it.hover()
            it.tap()
            it.dragSourceReady = true
            it.recompose()
            it.advance(100)
            it.tap()
            assertEquals(listOf(0), it.pastes, "Attaching drag source after hover IO must not cancel double-tap")
            assertEquals(
                0,
                trace.snapshot().count { sample -> sample.stage == ShelfGestureStage.RECOGNIZER_CANCELLED },
            )
        }
    }

    @Test
    fun nativeAwtDoubleClickBeyondComposeTimeoutStillFiresOnce() {
        Harness().use {
            it.hover()
            it.tap(nativeClickCount = 1)
            it.advance(380) // > Compose 300ms timeout, still valid macOS double-click (500ms default)
            it.tap(nativeClickCount = 2)
            assertEquals(listOf(0), it.pastes, "Native OS double-click should trigger paste even at 380ms gap")
        }
    }

    @Test
    fun nativeAwtDoubleClickInsideComposeWindowDoesNotDoubleFire() {
        Harness().use {
            it.hover()
            it.tap(nativeClickCount = 1)
            it.advance(100) // Inside both native AWT clickCount=2 and Compose 40..300ms window
            it.tap(nativeClickCount = 2)
            assertEquals(listOf(0), it.pastes, "Native double-click must deduplicate against Compose detectTapGestures")
        }
    }

    @Test
    fun staleKeyboardShiftStateDoesNotBlockUnmodifiedPointerDoubleClick() {
        Harness(initialShift = true).use {
            it.hover()
            // Even if keyboard state stayed Shift=true, pointer events with real Shift=false must select & paste cleanly.
            it.tap(pointerShift = false, nativeClickCount = 1)
            it.advance(100)
            it.tap(pointerShift = false, nativeClickCount = 2)
            assertEquals(listOf(0), it.pastes)
            assertEquals(listOf(false, false), it.presses.map { pair -> pair.second })
        }
    }

    @Test
    fun keyUpOfShiftOrPrimaryModifierClearsShelfModifierState() {
        assertEquals(
            false to false,
            resolveShelfModifierState(
                isMacos = true,
                eventType = KeyEventType.KeyUp,
                key = Key.ShiftLeft,
                isCtrlPressed = false,
                isMetaPressed = false,
                isShiftPressed = true,
            ),
        )
        assertEquals(
            false to false,
            resolveShelfModifierState(
                isMacos = true,
                eventType = KeyEventType.KeyUp,
                key = Key.MetaLeft,
                isCtrlPressed = false,
                isMetaPressed = true,
                isShiftPressed = false,
            ),
        )
    }
}

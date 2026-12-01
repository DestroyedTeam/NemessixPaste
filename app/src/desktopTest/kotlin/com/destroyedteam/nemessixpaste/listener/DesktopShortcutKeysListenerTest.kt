package com.destroyedteam.nemessixpaste.listener

import com.destroyedteam.nemessixpaste.platform.Platform
import com.github.kwhat.jnativehook.NativeInputEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration

class DesktopShortcutKeysListenerTest {

    @Test
    fun `portal mode never dispatches an XWayland duplicate chord but still records edits`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener =
            DesktopShortcutKeysListener(
                platform = Platform(Platform.LINUX, "arm64", 64, "13"),
                shortcutKeys = shortcutKeys,
                nativeInputEventSuppressor = suppressor,
                portalShortcuts = true,
            )
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))
        assertEquals(0, shortcutKeys.acceptCount)
        assertTrue(suppressor.eventIds.isEmpty())
        listener.editShortcutKeysMode = true
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertTrue(listener.currentKeys.isNotEmpty())
        assertEquals(0, shortcutKeys.acceptCount)
    }

    @Test
    fun `exclusive hotkey suppresses press repeats and clears latch on release on macos without swallowing keyup`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))

        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(
            listOf(
                NativeKeyEvent.NATIVE_KEY_PRESSED,
                NativeKeyEvent.NATIVE_KEY_PRESSED,
            ),
            suppressor.eventIds,
        )

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(2, shortcutKeys.acceptCount, "release must clear the repeat latch")
    }

    @Test
    fun `exclusive hotkey suppresses press repeats and release on non macos`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener =
            DesktopShortcutKeysListener(
                platform = Platform(Platform.WINDOWS, "amd64", 64, "11"),
                shortcutKeys = shortcutKeys,
                nativeInputEventSuppressor = suppressor,
            )

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))

        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(
            listOf(
                NativeKeyEvent.NATIVE_KEY_PRESSED,
                NativeKeyEvent.NATIVE_KEY_PRESSED,
                NativeKeyEvent.NATIVE_KEY_RELEASED,
            ),
            suppressor.eventIds,
        )
    }

    @Test
    fun `ordinary native event is neither latched nor suppressed`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = false)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))

        assertEquals(2, shortcutKeys.acceptCount)
        assertTrue(suppressor.eventIds.isEmpty())
    }

    @Test
    fun `paste injection suppression keeps synthetic Command V propagating`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.beginPasteSuppression(Duration.parse("500ms"))
        pressSyntheticPaste(listener)
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )

        assertEquals(0, shortcutKeys.acceptCount)
        assertTrue(suppressor.eventIds.isEmpty())

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(listOf(NativeKeyEvent.NATIVE_KEY_PRESSED), suppressor.eventIds)
    }

    @Test
    fun `held recall key does not consume overlapping synthetic paste`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.beginPasteSuppression(Duration.parse("500ms"))

        pressSyntheticPaste(listener)
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )

        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
            "synthetic V down and V up must both propagate",
        )

        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(
            2,
            shortcutKeys.acceptCount,
            "the later physical V release must finish the exclusive latch so a subsequent press dispatches",
        )
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED, NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
            "macOS lets KeyUp propagate to avoid sticking V in HID state while suppressing both KeyDown presses",
        )
    }

    @Test
    fun `physical repeat remains consumed while synthetic paste is pending`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.beginPasteSuppression(Duration.parse("500ms"))
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.META_MASK,
            ),
        )

        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED, NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
        )

        pressSyntheticPaste(listener)
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )

        assertEquals(2, suppressor.eventIds.size, "synthetic paste must not be consumed")
    }

    @Test
    fun `physical release during native handoff does not cancel pending paste suppression`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.beginPasteSuppression(Duration.parse("500ms"))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))

        pressSyntheticPaste(listener)
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )

        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
            "only the original physical press may be consumed on macOS",
        )

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(2, shortcutKeys.acceptCount, "synthetic release must end pending suppression")
    }

    @Test
    fun `modifier-first synthetic release keeps suppression until V is released`() {
        val shortcutKeys = RecordingShortcutKeys(suppress = true)
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.beginPasteSuppression(Duration.parse("500ms"))
        pressSyntheticPaste(listener)
        listener.nativeKeyReleased(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
                rawCode = MacKeyboardKeys.COMMAND.rawCode,
                keyCode = NativeKeyEvent.VC_META,
            ),
        )

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(1, shortcutKeys.acceptCount, "a modifier release must not end injection suppression")
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED, NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
            "the overlapping physical repeat remains consumed",
        )

        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(2, shortcutKeys.acceptCount, "the synthetic V release must end injection suppression")
    }

    @Test
    fun `pending paste lets a Shift-started recall reach the shortcut recognizer`() {
        val shortcutKeys = RecallRecordingShortcutKeys()
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.beginPasteSuppression(Duration.parse("500ms"))
        pressRecallPaste(listener, includeShiftPress = true)

        assertEquals(1, shortcutKeys.recallCount)
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
            "the physical recall V must remain exclusive instead of leaking Cmd+V",
        )

        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
        )
    }

    @Test
    fun `pending paste lets recall dispatch when Shift was already held`() {
        val shortcutKeys = RecallRecordingShortcutKeys()
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.nativeKeyPressed(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.SHIFT_MASK,
                rawCode = MacKeyboardKeys.SHIFT.rawCode,
                keyCode = NativeKeyEvent.VC_SHIFT,
            ),
        )
        listener.beginPasteSuppression(Duration.parse("500ms"))
        pressRecallPaste(listener, includeShiftPress = false)

        assertEquals(1, shortcutKeys.recallCount)
        assertEquals(listOf(NativeKeyEvent.NATIVE_KEY_PRESSED), suppressor.eventIds)
    }

    @Test
    fun `old synthetic release does not clear a newer physical recall latch`() {
        val shortcutKeys = RecallRecordingShortcutKeys()
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        listener.beginPasteSuppression(Duration.parse("500ms"))
        pressSyntheticPaste(listener)
        pressRecallPaste(listener, includeShiftPress = true)

        // A's already-posted synthetic V release must complete only A's matcher. It must not
        // release B's physical recall latch, so a repeat before physical release is still suppressed.
        listener.nativeKeyReleased(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_RELEASED,
                modifiers = 0,
            ),
        )
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))

        assertEquals(1, shortcutKeys.recallCount)
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED, NativeKeyEvent.NATIVE_KEY_PRESSED),
            suppressor.eventIds,
        )
    }

    @Test
    fun `stale suppression token cannot abort the current matcher`() {
        val shortcutKeys = RecallRecordingShortcutKeys()
        val suppressor = RecordingSuppressor()
        val listener = listener(shortcutKeys, suppressor)

        val stale = listener.beginPasteSuppression(Duration.parse("500ms"))
        val current = listener.beginPasteSuppression(Duration.parse("500ms"))
        listener.abortPasteSuppression(stale)
        pressSyntheticPaste(listener)
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED, modifiers = 0))

        assertEquals(0, shortcutKeys.recallCount)
        assertTrue(suppressor.eventIds.isEmpty())

        listener.abortPasteSuppression(current)
        pressRecallPaste(listener, includeShiftPress = true)
        assertEquals(1, shortcutKeys.recallCount)
    }

    @Test
    fun `suppression completion waits for its own synthetic primary release`() =
        runBlocking {
            val shortcutKeys = RecallRecordingShortcutKeys()
            val listener = listener(shortcutKeys, RecordingSuppressor())
            val first = listener.beginPasteSuppression(Duration.parse("500ms"))

            var second: PasteSuppressionToken? = null
            val advance =
                async {
                    if (listener.awaitPasteSuppressionCompletion(first, Duration.parse("500ms"))) {
                        second = listener.beginPasteSuppression(Duration.parse("500ms"))
                    }
                }
            yield()
            assertFalse(advance.isCompleted)
            assertEquals(null, second, "item B cannot replace A's matcher before A release ack")

            pressSyntheticPaste(listener)
            assertFalse(advance.isCompleted)
            listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED, modifiers = 0))
            withTimeout(500) { advance.await() }

            assertTrue(second != null)
        }

    @Test
    fun `aborting the owning suppression token fails its pending completion immediately`() =
        runBlocking {
            val listener = listener(RecallRecordingShortcutKeys(), RecordingSuppressor())
            val token = listener.beginPasteSuppression(Duration.parse("500ms"))
            listener.abortPasteSuppression(token)

            assertFalse(
                listener.awaitPasteSuppressionCompletion(token, Duration.parse("500ms")),
            )
        }

    private fun pressSyntheticPaste(listener: DesktopShortcutKeysListener) {
        listener.nativeKeyPressed(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.META_MASK,
                rawCode = MacKeyboardKeys.COMMAND.rawCode,
                keyCode = NativeKeyEvent.VC_META,
            ),
        )
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = NativeKeyEvent.META_MASK,
            ),
        )
    }

    private fun pressRecallPaste(
        listener: DesktopShortcutKeysListener,
        includeShiftPress: Boolean,
    ) {
        val recallModifiers = NativeKeyEvent.SHIFT_MASK or NativeKeyEvent.META_MASK
        if (includeShiftPress) {
            listener.nativeKeyPressed(
                keyEvent(
                    id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                    modifiers = NativeKeyEvent.SHIFT_MASK,
                    rawCode = MacKeyboardKeys.SHIFT.rawCode,
                    keyCode = NativeKeyEvent.VC_SHIFT,
                ),
            )
        }
        listener.nativeKeyPressed(
            keyEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = recallModifiers,
                rawCode = MacKeyboardKeys.COMMAND.rawCode,
                keyCode = NativeKeyEvent.VC_META,
            ),
        )
        listener.nativeKeyPressed(
            vEvent(
                id = NativeKeyEvent.NATIVE_KEY_PRESSED,
                modifiers = recallModifiers,
            ),
        )
    }

    private fun listener(
        shortcutKeys: ShortcutKeys,
        suppressor: NativeInputEventSuppressor,
    ): DesktopShortcutKeysListener =
        DesktopShortcutKeysListener(
            platform = Platform(Platform.MACOS, "arm64", 64, "15"),
            shortcutKeys = shortcutKeys,
            nativeInputEventSuppressor = suppressor,
        )

    private fun vEvent(
        id: Int,
        modifiers: Int = NativeKeyEvent.SHIFT_MASK or NativeKeyEvent.META_MASK,
    ): NativeKeyEvent =
        keyEvent(
            id = id,
            modifiers = modifiers,
            rawCode = MacKeyboardKeys.V.rawCode,
            keyCode = NativeKeyEvent.VC_V,
        )

    private fun keyEvent(
        id: Int,
        modifiers: Int,
        rawCode: Int,
        keyCode: Int,
    ): NativeKeyEvent =
        NativeKeyEvent(
            id,
            modifiers,
            rawCode,
            keyCode,
            NativeKeyEvent.CHAR_UNDEFINED,
            NativeKeyEvent.KEY_LOCATION_STANDARD,
        )

    private class RecordingShortcutKeys(
        suppress: Boolean,
    ) : ShortcutKeys {
        var acceptCount = 0

        override val shortcutKeysCore: StateFlow<ShortcutKeysCore> =
            MutableStateFlow(
                ShortcutKeysCore(
                    eventConsumer =
                        EventConsumer {
                            acceptCount += 1
                            suppress
                        },
                    keys =
                        mapOf(
                            DesktopShortcutKeys.PASTE to
                                listOf(
                                    MacKeyboardKeys.COMMAND,
                                    MacKeyboardKeys.V,
                                ),
                        ),
                ),
            )

        override fun update(
            keyName: String,
            keys: List<KeyboardKey>,
        ) = Unit
    }

    private class RecallRecordingShortcutKeys : ShortcutKeys {
        var recallCount = 0

        override val shortcutKeysCore: StateFlow<ShortcutKeysCore> =
            MutableStateFlow(
                ShortcutKeysCore(
                    eventConsumer =
                        EventConsumer { event ->
                            event as NativeKeyEvent
                            val isRecall =
                                event.keyCode == NativeKeyEvent.VC_V &&
                                    event.modifiers and NativeKeyEvent.SHIFT_MASK != 0 &&
                                    event.modifiers and NativeKeyEvent.META_MASK != 0
                            if (isRecall) recallCount += 1
                            isRecall
                        },
                    keys =
                        mapOf(
                            DesktopShortcutKeys.PASTE to
                                listOf(
                                    MacKeyboardKeys.COMMAND,
                                    MacKeyboardKeys.V,
                                ),
                        ),
                ),
            )

        override fun update(
            keyName: String,
            keys: List<KeyboardKey>,
        ) = Unit
    }

    private class RecordingSuppressor : NativeInputEventSuppressor {
        val eventIds = mutableListOf<Int>()

        override fun suppress(event: NativeInputEvent): Boolean {
            eventIds += event.id
            return true
        }
    }
}

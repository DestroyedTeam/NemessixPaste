package com.crosspaste.listener

import com.crosspaste.platform.Platform
import com.github.kwhat.jnativehook.NativeInputEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration

class DesktopShortcutKeysListenerTest {

    @Test
    fun `exclusive hotkey suppresses press repeats and release but dispatches once`() {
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
                NativeKeyEvent.NATIVE_KEY_RELEASED,
            ),
            suppressor.eventIds,
        )

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(2, shortcutKeys.acceptCount, "release must clear the repeat latch")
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
        assertEquals(
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED, NativeKeyEvent.NATIVE_KEY_RELEASED),
            suppressor.eventIds,
            "the later physical V release must finish the exclusive latch",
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
            listOf(NativeKeyEvent.NATIVE_KEY_PRESSED, NativeKeyEvent.NATIVE_KEY_RELEASED),
            suppressor.eventIds,
            "only the original physical chord may be consumed",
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

    private class RecordingSuppressor : NativeInputEventSuppressor {
        val eventIds = mutableListOf<Int>()

        override fun suppress(event: NativeInputEvent): Boolean {
            eventIds += event.id
            return true
        }
    }
}

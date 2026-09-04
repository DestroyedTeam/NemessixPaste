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
        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        listener.nativeKeyReleased(vEvent(NativeKeyEvent.NATIVE_KEY_RELEASED))

        assertEquals(0, shortcutKeys.acceptCount)
        assertTrue(suppressor.eventIds.isEmpty())

        listener.nativeKeyPressed(vEvent(NativeKeyEvent.NATIVE_KEY_PRESSED))
        assertEquals(1, shortcutKeys.acceptCount)
        assertEquals(listOf(NativeKeyEvent.NATIVE_KEY_PRESSED), suppressor.eventIds)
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

    private fun vEvent(id: Int): NativeKeyEvent =
        NativeKeyEvent(
            id,
            NativeKeyEvent.SHIFT_MASK or NativeKeyEvent.META_MASK,
            MacKeyboardKeys.V.rawCode,
            NativeKeyEvent.VC_V,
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
                    keys = emptyMap(),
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

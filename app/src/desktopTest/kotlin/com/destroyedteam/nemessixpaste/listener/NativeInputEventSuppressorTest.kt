package com.destroyedteam.nemessixpaste.listener

import com.github.kwhat.jnativehook.NativeInputEvent
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NativeInputEventSuppressorTest {

    @Test
    fun `reflective suppressor sets JNativeHook consume flag`() {
        val event =
            NativeKeyEvent(
                NativeKeyEvent.NATIVE_KEY_PRESSED,
                NativeKeyEvent.SHIFT_MASK or NativeKeyEvent.META_MASK,
                MacKeyboardKeys.V.rawCode,
                NativeKeyEvent.VC_V,
                NativeKeyEvent.CHAR_UNDEFINED,
                NativeKeyEvent.KEY_LOCATION_STANDARD,
            )

        assertTrue(ReflectiveNativeInputEventSuppressor.suppress(event))

        val reservedField =
            NativeInputEvent::class.java
                .getDeclaredField("reserved")
                .apply { isAccessible = true }
        assertEquals(1, reservedField.getShort(event).toInt())
    }
}

package com.crosspaste.listener

import com.crosspaste.listener.DesktopShortcutKeys.Companion.PASTE
import com.crosspaste.listener.DesktopShortcutKeys.Companion.SHOW_SEARCH
import com.crosspaste.platform.Platform
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopShortcutKeysLoaderTest {

    private val action = RecordingShortcutKeysAction()
    private val loader =
        DesktopShortcutKeysLoader(
            platform = Platform(Platform.MACOS, "arm64", 64, "15"),
            shortcutKeysAction = action,
        )

    @Test
    fun `macOS fresh default uses Control Command V for search`() {
        val keys = loader.load(Platform.MACOS).keys.getValue(SHOW_SEARCH)

        assertEquals(
            listOf(
                NativeKeyEvent.VC_CONTROL,
                NativeKeyEvent.VC_META,
                NativeKeyEvent.VC_V,
            ),
            keys.map(KeyboardKey::code),
        )
    }

    @Test
    fun `Control Command V dispatches search before the paste subset`() {
        val shortcutKeys = loader.load(Platform.MACOS)

        shortcutKeys.eventConsumer.accept(
            vKeyEvent(NativeKeyEvent.CTRL_MASK or NativeKeyEvent.META_MASK),
        )

        assertEquals(listOf(SHOW_SEARCH), action.names)
    }

    @Test
    fun `Command V still dispatches system paste`() {
        val shortcutKeys = loader.load(Platform.MACOS)

        shortcutKeys.eventConsumer.accept(vKeyEvent(NativeKeyEvent.META_MASK))

        assertEquals(listOf(PASTE), action.names)
    }

    private fun vKeyEvent(modifiers: Int): NativeKeyEvent =
        NativeKeyEvent(
            NativeKeyEvent.NATIVE_KEY_PRESSED,
            modifiers,
            MacKeyboardKeys.V.rawCode,
            NativeKeyEvent.VC_V,
            NativeKeyEvent.CHAR_UNDEFINED,
            NativeKeyEvent.KEY_LOCATION_STANDARD,
        )

    private class RecordingShortcutKeysAction : ShortcutKeysAction {
        val names = mutableListOf<String>()

        override val actioning: Boolean = false
        override val event: NativeKeyEvent? = null
        override val action: (String, NativeKeyEvent) -> Unit = { name, _ -> names += name }
    }
}

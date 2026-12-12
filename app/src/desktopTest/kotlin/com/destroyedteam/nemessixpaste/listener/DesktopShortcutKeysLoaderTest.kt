package com.destroyedteam.nemessixpaste.listener

import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.PASTE
import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeys.Companion.SHOW_SEARCH
import com.destroyedteam.nemessixpaste.platform.Platform
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import okio.Path.Companion.toOkioPath
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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

        val suppressNativeEvent =
            shortcutKeys.eventConsumer.accept(
                vKeyEvent(NativeKeyEvent.CTRL_MASK or NativeKeyEvent.META_MASK),
            )

        assertEquals(listOf(SHOW_SEARCH), action.names)
        assertTrue(suppressNativeEvent)
    }

    @Test
    fun `Command V still dispatches system paste`() {
        val shortcutKeys = loader.load(Platform.MACOS)

        val suppressNativeEvent = shortcutKeys.eventConsumer.accept(vKeyEvent(NativeKeyEvent.META_MASK))

        assertEquals(listOf(PASTE), action.names)
        assertFalse(suppressNativeEvent)
    }

    @Test
    fun `custom Shift Command V dispatches search and suppresses system paste`() {
        val shortcutFile = Files.createTempFile("nemessixpaste-shortcuts", ".properties").toFile()
        shortcutFile.writeText(
            """
            paste=3675+47
            show_search=42+3675+47
            """.trimIndent(),
        )

        try {
            val shortcutKeys = loader.load(shortcutFile.toOkioPath())
            val suppressNativeEvent =
                shortcutKeys.eventConsumer.accept(
                    vKeyEvent(NativeKeyEvent.SHIFT_MASK or NativeKeyEvent.META_MASK),
                )

            assertEquals(listOf(SHOW_SEARCH), action.names)
            assertTrue(suppressNativeEvent)
        } finally {
            shortcutFile.delete()
        }
    }

    @Test
    fun `empty paste binding on macOS still blocks show_search from hijacking Command V`() {
        val shortcutFile = Files.createTempFile("nemessixpaste-empty-paste-mac", ".properties").toFile()
        shortcutFile.writeText(
            """
            paste=
            show_search=3675+47
            """.trimIndent(),
        )

        try {
            val shortcutKeys = loader.load(shortcutFile.toOkioPath())
            val suppressNativeEvent =
                shortcutKeys.eventConsumer.accept(vKeyEvent(NativeKeyEvent.META_L_MASK))

            assertTrue(action.names.isEmpty(), "show_search=Cmd+V must be blocked even when paste= is empty")
            assertFalse(suppressNativeEvent, "system Cmd+V must propagate to the foreground app")
        } finally {
            shortcutFile.delete()
        }
    }

    @Test
    fun `empty paste binding on Windows still blocks show_search from hijacking Control V`() {
        val winAction = RecordingShortcutKeysAction()
        val winLoader =
            DesktopShortcutKeysLoader(
                platform = Platform(Platform.WINDOWS, "amd64", 64, "11"),
                shortcutKeysAction = winAction,
            )
        val shortcutFile = Files.createTempFile("nemessixpaste-empty-paste-win", ".properties").toFile()
        shortcutFile.writeText(
            """
            paste=
            show_search=29+47
            """.trimIndent(),
        )

        try {
            val shortcutKeys = winLoader.load(shortcutFile.toOkioPath())
            val suppressNativeEvent =
                shortcutKeys.eventConsumer.accept(vKeyEvent(NativeKeyEvent.CTRL_L_MASK))

            assertTrue(winAction.names.isEmpty(), "show_search=Ctrl+V must be blocked even when paste= is empty")
            assertFalse(suppressNativeEvent, "system Ctrl+V must propagate to the foreground app")
        } finally {
            shortcutFile.delete()
        }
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

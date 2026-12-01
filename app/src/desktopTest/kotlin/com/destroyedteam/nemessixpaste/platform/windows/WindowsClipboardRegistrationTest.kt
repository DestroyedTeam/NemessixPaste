package com.destroyedteam.nemessixpaste.platform.windows

import com.destroyedteam.nemessixpaste.platform.windows.api.User32
import com.sun.jna.WString
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Native ABI regression, not a mocked call that could repeat the same truncated name. */
@EnabledOnOs(OS.WINDOWS)
class WindowsClipboardRegistrationTest {
    @Test
    fun `native registration retains the entire Unicode clipboard format name`() {
        val user32 = User32.INSTANCE
        val names =
            listOf(
                "HTML Format",
                "NemessixPaste",
                WINDOWS_CLIPBOARD_OWNER_NATIVE_FORMAT,
                "NemessixPaste QA \u526a\u8d34\u677f",
            )
        val ids =
            names.map { name ->
                val id = user32.RegisterClipboardFormatW(WString(name))
                assertTrue(id > 0, "Native format registration failed")
                val buffer = CharArray(256)
                val length = user32.GetClipboardFormatName(id, buffer, buffer.size)
                assertEquals(name, String(buffer, 0, length))
                assertEquals(id, user32.RegisterClipboardFormatW(WString(name)))
                assertNotEquals(id, user32.RegisterClipboardFormatW(WString(name.take(1))))
                id
            }
        assertEquals(names.size, ids.toSet().size, "Formats sharing N must not collide")
    }
}

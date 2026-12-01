package com.destroyedteam.nemessixpaste.platform.linux.portal

import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeysListener
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.awt.Canvas
import java.awt.event.KeyEvent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import com.destroyedteam.nemessixpaste.listener.LinuxKeyboardKeys as K

class WaylandShortcutProtocolTest {
    @Test
    fun `duplicate compositor grants cannot be reported as usable recall`() {
        val duplicate = grantedShortcutStatus(mapOf("show_search" to "Shift+Alt+V", "toggle_encrypt" to "Shift+Alt+V"))
        assertEquals("conflict", duplicate.phase)
        assertEquals(setOf("show_search", "toggle_encrypt"), duplicate.conflicts)
        val valid = grantedShortcutStatus(mapOf("show_search" to "Shift+Alt+V", "toggle_encrypt" to ""))
        assertEquals("ready", valid.phase)
        assertTrue(valid.conflicts.isEmpty())
        assertEquals("unavailable", grantedShortcutStatus(mapOf("show_search" to "")).phase)
    }

    @Test
    fun `local Escape releases its latch and ordinary keys do not invoke native shortcuts`() {
        val native = mockk<DesktopShortcutKeysListener>(relaxed = true)
        every { native.editShortcutKeysMode } returns false
        val local = WaylandLocalListener(native)
        val canvas = Canvas()
        repeat(2) {
            assertFalse(
                local.dispatchLocalEvent(KeyEvent(canvas, KeyEvent.KEY_PRESSED, 1, 0, KeyEvent.VK_ESCAPE, '\u001b')),
            )
            assertFalse(
                local.dispatchLocalEvent(KeyEvent(canvas, KeyEvent.KEY_RELEASED, 1, 0, KeyEvent.VK_ESCAPE, '\u001b')),
            )
        }
        local.dispatchLocalEvent(KeyEvent(canvas, KeyEvent.KEY_PRESSED, 1, 0, KeyEvent.VK_V, 'v'))
        verify(exactly = 2) { native.nativeKeyPressed(match { it.keyCode == K.ESC.code }) }
        verify(exactly = 2) {
            native.nativeKeyReleased(match { it.keyCode == K.ESC.code && it.id == NativeKeyEvent.NATIVE_KEY_RELEASED })
        }
        verify(exactly = 0) { native.nativeKeyPressed(match { it.keyCode == K.V.code }) }
    }

    @Test
    fun `GNOME compatibility never treats denial or unrelated signals as success`() {
        val grants = listOf(listOf("show_search", mapOf("trigger_description" to "Press Ctrl+V")))
        assertTrue(canReadBackGnomeBinding(PortalDeniedException(2, mapOf("shortcuts" to grants)), grants, "GNOME"))
        assertFalse(canReadBackGnomeBinding(PortalDeniedException(1, mapOf("shortcuts" to grants)), grants, "GNOME"))
        assertFalse(canReadBackGnomeBinding(PortalDeniedException(2), grants, "GNOME"))
        assertFalse(canReadBackGnomeBinding(PortalDeniedException(2, mapOf("shortcuts" to grants)), null, "GNOME"))
        assertFalse(canReadBackGnomeBinding(PortalDeniedException(2, mapOf("shortcuts" to grants)), grants, "KDE"))
        assertFalse(
            canReadBackGnomeBinding(
                PortalDeniedException(2, mapOf("shortcuts" to emptyList<Any>())),
                emptyList<Any>(),
                "GNOME",
            ),
        )
    }

    @Test
    fun `local key conversion retains modifiers without a native global hook`() {
        val event =
            KeyEvent(
                Canvas(),
                KeyEvent.KEY_PRESSED,
                1,
                KeyEvent.CTRL_DOWN_MASK or KeyEvent.SHIFT_DOWN_MASK,
                KeyEvent.VK_V,
                'V',
            )
        val converted = requireNotNull(localNativeEvent(event))
        assertEquals(K.V.code, converted.keyCode)
        assertEquals(NativeKeyEvent.CTRL_MASK or NativeKeyEvent.SHIFT_MASK, converted.modifiers)
        assertEquals(
            K.ESC.code,
            localNativeEvent(KeyEvent(Canvas(), KeyEvent.KEY_PRESSED, 1, 0, KeyEvent.VK_ESCAPE, '\u001b'))?.keyCode,
        )
    }

    @Test
    fun `portal uses XDG modifiers and keysyms not GTK accelerator syntax`() {
        assertEquals("SHIFT+LOGO+space", portalTrigger(listOf(K.SHIFT, K.COMMAND, K.SPACE)))
        assertEquals("ALT+SHIFT+space", portalTrigger(listOf(K.ALT, K.SHIFT, K.SPACE)))
        assertEquals("CTRL+SHIFT+v", portalTrigger(listOf(K.CTRL, K.SHIFT, K.V)))
        assertEquals("LOGO+comma", portalTrigger(listOf(K.COMMAND, K.COMMA)))
        assertEquals("F12", portalTrigger(listOf(K.F12)))
        assertEquals("CTRL+Return", portalTrigger(listOf(K.CTRL, K.ENTER)))
    }

    @Test
    fun `incomplete or multi-primary bindings are rejected`() {
        assertNull(portalTrigger(emptyList()))
        assertNull(portalTrigger(listOf(K.SHIFT)))
        assertNull(portalTrigger(listOf(K.CTRL, K.A, K.B)))
    }

    @Test
    fun `variant string escapes quotes backslashes and control characters`() {
        assertEquals("'plain'", variantString("plain"))
        assertEquals("'a\\'b\\\\c\\n\\r\\t'", variantString("a'b\\c\n\r\t"))
    }
}

package com.destroyedteam.nemessixpaste.platform.linux.portal

import com.destroyedteam.nemessixpaste.listener.DesktopShortcutKeysListener
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.awt.Canvas
import java.awt.Frame
import java.awt.Window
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
    fun `GNOME compatibility reads back response 2 via ListShortcuts and fails closed on denial`() {
        val grants = listOf(listOf("show_search", mapOf("trigger_description" to "Shift+Alt+V")))
        val requested = setOf("show_search", "show_main")

        // GNOME 48 response=2 triggers ListShortcuts readback even when results are empty or
        // ShortcutsChanged has not arrived yet.
        assertTrue(canReadBackGnomeBinding(PortalDeniedException(2, mapOf("shortcuts" to grants)), grants, "GNOME"))
        assertTrue(canReadBackGnomeBinding(PortalDeniedException(2), null, "GNOME"))
        assertTrue(canReadBackGnomeBinding(PortalDeniedException(2), grants, "ubuntu:GNOME"))
        assertTrue(canReadBackGnomeBinding(PortalDeniedException(2, mapOf("shortcuts" to grants)), null, "GNOME"))

        // Explicit user cancel (response=1) and non-GNOME compositors remain strictly fail-closed.
        assertFalse(canReadBackGnomeBinding(PortalDeniedException(1, mapOf("shortcuts" to grants)), grants, "GNOME"))
        assertFalse(canReadBackGnomeBinding(PortalDeniedException(2, mapOf("shortcuts" to grants)), grants, "KDE"))
        assertFalse(canReadBackGnomeBinding(PortalDeniedException(2), null, ""))

        // Readback validation succeeds only when ListShortcuts actually reports a non-blank recall binding.
        val confirmed = validateGnomeReadbackShortcuts(grants, requested, changedBindings = null)
        assertEquals(mapOf("show_search" to "Shift+Alt+V"), confirmed)

        // Genuine denial (empty ListShortcuts or blank trigger) fails closed -> null.
        assertNull(validateGnomeReadbackShortcuts(emptyList<Any>(), requested, changedBindings = null))
        assertNull(
            validateGnomeReadbackShortcuts(
                listOf(listOf("show_search", mapOf("trigger_description" to ""))),
                requested,
                changedBindings = null,
            ),
        )
        assertNull(
            validateGnomeReadbackShortcuts(
                listOf(listOf("show_main", mapOf("trigger_description" to "Super+Shift+Comma"))),
                requested,
                changedBindings = null,
            ),
        )
    }

    @Test
    fun `portal parent window formats X11 handle and prefers focused showing AWT window`() {
        assertEquals("x11:a00008", formatX11PortalParentWindow(0x00A00008L))
        assertEquals("", formatX11PortalParentWindow(0L))
        assertEquals("", formatX11PortalParentWindow(-1L))

        val hidden = mockk<Frame>()
        every { hidden.isShowing } returns false
        every { hidden.isDisplayable } returns true
        every { hidden.width } returns 1080
        every { hidden.height } returns 760

        val unfocused = mockk<Frame>()
        every { unfocused.isShowing } returns true
        every { unfocused.isDisplayable } returns true
        every { unfocused.width } returns 1080
        every { unfocused.height } returns 760
        every { unfocused.isFocused } returns false
        every { unfocused.isActive } returns false

        val focused = mockk<Window>()
        every { focused.isShowing } returns true
        every { focused.isDisplayable } returns true
        every { focused.width } returns 1800
        every { focused.height } returns 332
        every { focused.isFocused } returns true
        every { focused.isActive } returns true

        val resolved =
            resolvePortalParentWindow(
                windowsProvider = { arrayOf(hidden, unfocused, focused) },
                windowIdLookup = { w -> if (w === focused) 0x00A00033L else 0x00A00008L },
            )
        assertEquals("x11:a00033", resolved)

        assertEquals(
            "",
            resolvePortalParentWindow(
                windowsProvider = { arrayOf(hidden) },
                windowIdLookup = { 0x00A00008L },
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

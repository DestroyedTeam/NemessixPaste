package com.destroyedteam.nemessixpaste.platform.windows

import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef.HWND
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WindowsFocusRoutingTest {
    @Test
    fun `taskbar and both native notification overflow hosts never replace the paste destination`() {
        val classes =
            listOf(
                "Shell_TrayWnd",
                "Shell_SecondaryTrayWnd",
                "NotifyIconOverflowWindow",
                "TopLevelWindowForOverflowXamlIsland",
            )
        for (className in classes) {
            assertTrue(isWindowsNotificationSurface(className), className)
        }
    }

    @Test
    fun `excluding notification hosts retains ordinary browser editor and Explorer destinations`() {
        val classes = listOf("Chrome_WidgetWin_1", "MozillaWindowClass", "Notepad", "CabinetWClass", "Progman")
        for (className in classes) {
            assertFalse(isWindowsNotificationSurface(className), className)
        }
    }

    @Test
    fun `activation attaches the calling EDT to both native owners and releases in reverse order`() {
        val calls = mutableListOf<Triple<Int, Int, Boolean>>()
        val result =
            withWindowsInputAttachment(10, listOf(20, 30, 20, 10, 0), { from, to, attach ->
                calls.add(Triple(from, to, attach))
                true
            }) {
                assertEquals(listOf(Triple(10, 20, true), Triple(10, 30, true)), calls)
                "activated"
            }
        assertEquals("activated", result)
        assertEquals(
            listOf(Triple(10, 20, true), Triple(10, 30, true), Triple(10, 30, false), Triple(10, 20, false)),
            calls,
        )
    }

    @Test
    fun `failed attachment still permits ordinary activation and detaches only successful pairs`() {
        val calls = mutableListOf<Pair<Int, Boolean>>()
        assertTrue(
            withWindowsInputAttachment(10, listOf(20, 30), { _, to, attach ->
                calls.add(to to attach)
                to != 20
            }) { true },
        )
        assertEquals(listOf(20 to true, 30 to true, 30 to false), calls)
    }

    @Test
    fun `activation exception still releases the caller input queue`() {
        val calls = mutableListOf<Boolean>()
        assertFailsWith<IllegalStateException> {
            withWindowsInputAttachment(10, listOf(20), { _, _, attach ->
                calls.add(attach)
                true
            }) { error("native activation failed") }
        }
        assertEquals(listOf(true, false), calls)
    }

    @Test
    fun `paste keeps captured Explorer target when hiding the shelf changes live foreground to desktop`() {
        var live = "Explorer"
        val captured = live
        var pastedInto: String? = null
        assertTrue(
            pasteToWindowsTarget(
                target = captured,
                isValid = { it == "Explorer" },
                restore = {
                    live = "Progman"
                    assertEquals("Explorer", it)
                    live = it!!
                    true
                },
                isForeground = { it == live },
                paste = { pastedInto = live },
            ),
        )
        assertEquals("Explorer", pastedInto)
    }

    @Test
    fun `failed restore never pastes into another foreground window`() {
        assertFalse(
            pasteToWindowsTarget("Explorer", { true }, { false }, { true }) {
                error("No key injection after rejected activation")
            },
        )
    }

    @Test
    fun `missing or closed target hides history without redirecting paste`() {
        for (target in listOf(null, "closed")) {
            var restored = false
            assertFalse(
                pasteToWindowsTarget(target, { false }, {
                    assertEquals(null, it)
                    restored = true
                    false
                }, { true }) { error("No target") },
            )
            assertTrue(restored)
        }
    }

    @Test
    fun `target destroyed or focus changed during restore suppresses paste`() {
        var valid = true
        assertFalse(
            pasteToWindowsTarget("Explorer", { valid }, {
                valid = false
                true
            }, { true }) { error("Target was destroyed") },
        )
        assertFalse(
            pasteToWindowsTarget("Explorer", { true }, { true }, { false }) {
                error("Foreground changed after activation")
            },
        )
    }

    @Test
    fun `direct foreground activation skips Foreground Lock nudge and confirms focus callbacks`() {
        val steps = mutableListOf<String>()
        val confirmed =
            activateWindowsForeground(
                targetStillValid = { true },
                tryDirectActivate = {
                    steps += "direct"
                    true
                },
                allowSetForeground = { steps += "allow" },
                tryNudgeActivate = {
                    steps += "nudge"
                    true
                },
                focusNativeWindow = { steps += "setFocus" },
                onForegroundConfirmed = { steps += "awtFocus" },
            )
        assertTrue(confirmed)
        assertEquals(listOf("direct", "setFocus", "awtFocus"), steps)
    }

    @Test
    fun `rejected direct activation falls back to AllowSetForegroundWindow and nudge then focuses`() {
        val steps = mutableListOf<String>()
        val confirmed =
            activateWindowsForeground(
                targetStillValid = { true },
                tryDirectActivate = {
                    steps += "direct"
                    false
                },
                allowSetForeground = { steps += "allow" },
                tryNudgeActivate = {
                    steps += "nudge"
                    true
                },
                focusNativeWindow = { steps += "setFocus" },
                onForegroundConfirmed = { steps += "awtFocus" },
            )
        assertTrue(confirmed)
        assertEquals(listOf("direct", "allow", "nudge", "setFocus", "awtFocus"), steps)
    }

    @Test
    fun `rejected direct and nudge activation never invokes SetFocus or AWT focus callback`() {
        val steps = mutableListOf<String>()
        val confirmed =
            activateWindowsForeground(
                targetStillValid = { true },
                tryDirectActivate = {
                    steps += "direct"
                    false
                },
                allowSetForeground = { steps += "allow" },
                tryNudgeActivate = {
                    steps += "nudge"
                    false
                },
                focusNativeWindow = { steps += "setFocus" },
                onForegroundConfirmed = { steps += "awtFocus" },
            )
        assertFalse(confirmed)
        assertEquals(listOf("direct", "allow", "nudge"), steps)
    }

    @Test
    fun `invalidated target mid-activation aborts fallback nudge and focus callbacks`() {
        var valid = true
        val steps = mutableListOf<String>()
        val confirmed =
            activateWindowsForeground(
                targetStillValid = { valid },
                tryDirectActivate = {
                    steps += "direct"
                    valid = false
                    false
                },
                allowSetForeground = { steps += "allow" },
                tryNudgeActivate = {
                    steps += "nudge"
                    true
                },
                focusNativeWindow = { steps += "setFocus" },
                onForegroundConfirmed = { steps += "awtFocus" },
            )
        assertFalse(confirmed)
        assertEquals(listOf("direct"), steps)
    }

    @Test
    fun `bypass key presses and always releases cleanly even if activation throws`() {
        val events = mutableListOf<String>()
        assertTrue(
            withForegroundLockBypassKey(
                isKeyAlreadyDown = { false },
                pressKey = {
                    events += "down"
                    true
                },
                releaseKey = { events += "up" },
                action = {
                    events += "activate"
                    true
                },
            ),
        )
        assertEquals(listOf("down", "activate", "up"), events)

        events.clear()
        assertFailsWith<IllegalStateException> {
            withForegroundLockBypassKey(
                isKeyAlreadyDown = { false },
                pressKey = {
                    events += "down"
                    true
                },
                releaseKey = { events += "up" },
                action = {
                    events += "activate"
                    error("boom")
                },
            )
        }
        assertEquals(listOf("down", "activate", "up"), events)
    }

    @Test
    fun `bypass key skips press and release when physically held or when press fails`() {
        val events = mutableListOf<String>()
        assertTrue(
            withForegroundLockBypassKey(
                isKeyAlreadyDown = { true },
                pressKey = {
                    events += "down"
                    true
                },
                releaseKey = { events += "up" },
                action = {
                    events += "activate"
                    true
                },
            ),
        )
        assertEquals(listOf("activate"), events)

        events.clear()
        assertTrue(
            withForegroundLockBypassKey(
                isKeyAlreadyDown = { false },
                pressKey = {
                    events += "down-failed"
                    false
                },
                releaseKey = { events += "up" },
                action = {
                    events += "activate"
                    true
                },
            ),
        )
        assertEquals(listOf("down-failed", "activate"), events)
    }

    @Test
    fun `resolveValidCachedHwnd reuses valid handles and refreshes stale or destroyed handles`() {
        val validHwnd = HWND(Pointer.createConstant(0x1001L))
        val staleHwnd = HWND(Pointer.createConstant(0x1002L))
        val freshHwnd = HWND(Pointer.createConstant(0x2002L))
        var lookups = 0

        val reused =
            resolveValidCachedHwnd(
                cached = validHwnd,
                isWindowValid = { it == validHwnd },
                findWindow = {
                    lookups++
                    freshHwnd
                },
            )
        assertSame(validHwnd, reused)
        assertEquals(0, lookups)

        val refreshed =
            resolveValidCachedHwnd(
                cached = staleHwnd,
                isWindowValid = { false },
                findWindow = {
                    lookups++
                    freshHwnd
                },
            )
        assertSame(freshHwnd, refreshed)
        assertEquals(1, lookups)

        val initial =
            resolveValidCachedHwnd(
                cached = null,
                isWindowValid = { error("null cached handle must not query IsWindow") },
                findWindow = {
                    lookups++
                    freshHwnd
                },
            )
        assertSame(freshHwnd, initial)
        assertEquals(2, lookups)
    }
}

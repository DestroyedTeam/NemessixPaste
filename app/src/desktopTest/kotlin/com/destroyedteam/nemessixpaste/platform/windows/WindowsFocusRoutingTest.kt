package com.destroyedteam.nemessixpaste.platform.windows

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
}

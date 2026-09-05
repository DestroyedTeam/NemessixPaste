package com.destroyedteam.nemessixpaste.ui.management

import com.destroyedteam.nemessixpaste.ui.Devices
import com.destroyedteam.nemessixpaste.ui.NavigateAndClearStack
import com.destroyedteam.nemessixpaste.ui.PairingCode
import com.destroyedteam.nemessixpaste.ui.Settings
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ManagementNavigationQueueTest {
    @Test
    fun `queued cold start applies named route before reveal`() =
        runTest {
            val queue = ManagementNavigationQueue()
            val trace = mutableListOf<String>()
            queue.enqueue(NavigateAndClearStack(PairingCode)) { trace += "reveal" }
            assertEquals(emptyList(), trace)
            queue.dispatchNext({ Devices }) { trace += (it as NavigateAndClearStack).route.name }
            assertEquals(listOf(PairingCode.NAME, "reveal"), trace)
        }

    @Test
    fun `reopen resolves the safe destination at consumption not at request time`() =
        runTest {
            val queue = ManagementNavigationQueue()
            var current = Devices.name
            queue.enqueue(NavigateAndClearStack(Settings))
            queue.enqueue(null) { assertEquals(Settings.NAME, current) }
            queue.dispatchNext({ Devices }) { current = (it as NavigateAndClearStack).route.name }
            queue.dispatchNext({ Settings }) { assertEquals(Settings, (it as NavigateAndClearStack).route) }
        }

    @Test
    fun `failed navigation never reveals a stale route`() =
        runTest {
            val queue = ManagementNavigationQueue()
            var reveals = 0
            queue.enqueue(NavigateAndClearStack(Settings)) { reveals++ }
            assertFailsWith<IllegalStateException> { queue.dispatchNext({ Devices }) { error("navigation failed") } }
            assertEquals(0, reveals)
        }

    @Test
    fun `minimized hidden and obscured panes cannot accept pairing`() {
        kotlin.test.assertTrue(managementPaneVisible(true, false, true))
        kotlin.test.assertFalse(managementPaneVisible(true, true, true))
        kotlin.test.assertFalse(managementPaneVisible(false, false, true))
        kotlin.test.assertFalse(managementPaneVisible(true, false, false))
    }

    @Test
    fun `native profile widths preserve the approved large text delta`() {
        assertEquals(272, managementSidebarWidth("macos", false))
        assertEquals(336, managementSidebarWidth("macos", true))
        assertEquals(356, managementSidebarWidth("windows", true))
        assertEquals(322, managementSidebarWidth("linux-generic", true))
        assertEquals(0.164706f, managementPalette("macos", true).selection.alpha, 0.004f)
    }
}

package com.destroyedteam.nemessixpaste.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MacDockIconPolicyTest {

    @Test
    fun `opening main window with dock setting enabled requests visible dock icon`() {
        val policy = MacDockIconPolicy()

        assertNull(policy.next(mainWindowVisible = false, configShowDockIcon = true))
        assertEquals(
            MacDockIconRequest(showDockIcon = true, preserveActivation = true),
            policy.next(mainWindowVisible = true, configShowDockIcon = true),
        )
    }

    @Test
    fun `closing main window requests hidden dock icon without preserving activation`() {
        val policy = MacDockIconPolicy()
        policy.next(mainWindowVisible = false, configShowDockIcon = true)
        policy.next(mainWindowVisible = true, configShowDockIcon = true)

        assertEquals(
            MacDockIconRequest(showDockIcon = false, preserveActivation = false),
            policy.next(mainWindowVisible = false, configShowDockIcon = true),
        )
    }

    @Test
    fun `toggling dock setting while main window is open preserves activation`() {
        val policy = MacDockIconPolicy()
        policy.next(mainWindowVisible = false, configShowDockIcon = true)
        policy.next(mainWindowVisible = true, configShowDockIcon = true)

        assertEquals(
            MacDockIconRequest(showDockIcon = false, preserveActivation = true),
            policy.next(mainWindowVisible = true, configShowDockIcon = false),
        )
    }

    @Test
    fun `toggling dock setting while main window is closed never shows dock icon`() {
        val policy = MacDockIconPolicy()

        assertNull(policy.next(mainWindowVisible = false, configShowDockIcon = true))
        assertNull(policy.next(mainWindowVisible = false, configShowDockIcon = false))
        assertFalse(assertNotNull(policy.next(mainWindowVisible = true, configShowDockIcon = false)).showDockIcon)
    }

    @Test
    fun `tray hide followed by search show cannot request activation`() {
        val policy = MacDockIconPolicy()
        policy.next(mainWindowVisible = false, configShowDockIcon = true)
        policy.next(mainWindowVisible = true, configShowDockIcon = true)

        // The search focus flow owns activation after this transition. The hide request must
        // demote the Dock policy but never ask native code to activate NemessixPaste again.
        val request = assertNotNull(policy.next(mainWindowVisible = false, configShowDockIcon = true))
        assertFalse(request.showDockIcon)
        assertFalse(request.preserveActivation)
    }

    @Test
    fun `hide main window and paste uses non preserving dock demotion`() {
        val policy = MacDockIconPolicy()
        policy.next(mainWindowVisible = false, configShowDockIcon = true)
        policy.next(mainWindowVisible = true, configShowDockIcon = true)

        val request = policy.next(mainWindowVisible = false, configShowDockIcon = true)
        assertEquals(false, request?.showDockIcon)
        assertEquals(false, request?.preserveActivation)
    }
}

package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.path.FakeAppPathProvider
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopAppRestartServiceTest {

    @Test
    fun `mac app bundle path supports Compose app root layout`() {
        val bundle = "/Applications/NemessixPaste.app".toPath()

        assertEquals(bundle, resolveMacAppBundlePath(bundle))
    }

    @Test
    fun `mac app bundle path supports Contents layout`() {
        val bundle = "/Applications/NemessixPaste.app".toPath()

        assertEquals(bundle, resolveMacAppBundlePath(bundle.resolve("Contents")))
    }

    @Test
    fun `mac app bundle path rejects paths outside an app bundle`() {
        assertFailsWith<IllegalArgumentException> {
            resolveMacAppBundlePath("/Applications/NemessixPaste".toPath())
        }
    }

    @Test
    fun `mac restart helper passes unsafe bundle characters only as a positional argument`() {
        val bundle = "/Applications/Nemessix Paste & ${'$'}(touch injected).app".toPath()

        val command = macRestartHelperCommand(4321, bundle)

        assertEquals("/usr/bin/nohup", command[0])
        assertEquals("/bin/sh", command[1])
        assertEquals("-c", command[2])
        assertEquals("nemessixpaste-restart-helper", command[4])
        assertEquals("4321", command[5])
        assertEquals(bundle.toString(), command[6])
        assertFalse(command[3].contains(bundle.toString()))
        assertTrue(command[3].contains("\"${'$'}1\""))
        assertTrue(command[3].contains("\"${'$'}2\""))
    }

    @Test
    fun `mac restart helper rejects invalid pid`() {
        assertFailsWith<IllegalArgumentException> {
            macRestartHelperCommand(0, "/Applications/NemessixPaste.app".toPath())
        }
    }

    @Test
    fun `mac restart keeps current app running when preflight fails`() {
        var exitCalled = false

        MacAppRestartService(FakeAppPathProvider()).restart {
            exitCalled = true
        }

        assertFalse(exitCalled)
    }
}

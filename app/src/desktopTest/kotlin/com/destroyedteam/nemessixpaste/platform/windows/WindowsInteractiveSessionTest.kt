package com.destroyedteam.nemessixpaste.platform.windows

import com.sun.jna.Memory
import kotlin.test.Test
import kotlin.test.assertEquals

class WindowsInteractiveSessionTest {
    @Test
    fun `session structures retain the Windows SDK layout independent of host wchar size`() {
        val info = WindowsSessionInfo()
        assertEquals(224, info.data.size())
        assertEquals(232, info.size())
        info.level = 1
        info.data.sessionId = 7
        info.data.sessionState = 0
        info.data.sessionFlags = 1
        info.write()
        assertEquals(7, info.pointer.getInt(8))
        assertEquals(0, info.pointer.getInt(12))
        assertEquals(1, info.pointer.getInt(16))
        assertEquals(WindowsSessionState.INTERACTIVE, decodeWindowsSessionState(info.pointer, info.size(), 7))
    }

    @Test
    fun `only active unlocked session permits interaction`() {
        Memory(232).use { buffer ->
            buffer.clear()
            buffer.setInt(0, 1)
            buffer.setInt(8, 7)
            val cases =
                listOf(
                    Triple(0, 0, WindowsSessionState.LOCKED),
                    Triple(0, 1, WindowsSessionState.INTERACTIVE),
                    Triple(0, -1, WindowsSessionState.UNKNOWN),
                    Triple(0, 2, WindowsSessionState.UNKNOWN),
                    Triple(4, 1, WindowsSessionState.DISCONNECTED),
                    Triple(4, 0, WindowsSessionState.DISCONNECTED),
                )
            for ((state, flag, expected) in cases) {
                buffer.setInt(12, state)
                buffer.setInt(16, flag)
                assertEquals(expected, decodeWindowsSessionState(buffer, 232, 7), "state=$state flag=$flag")
            }
        }
    }

    @Test
    fun `missing truncated unexpected level and other user data are never interactive`() {
        assertEquals(WindowsSessionState.UNKNOWN, decodeWindowsSessionState(null, 232, 7))
        Memory(232).use { buffer ->
            buffer.clear()
            buffer.setInt(0, 1)
            buffer.setInt(8, 7)
            buffer.setInt(16, 1)
            assertEquals(WindowsSessionState.UNKNOWN, decodeWindowsSessionState(buffer, 20, 7))
            assertEquals(WindowsSessionState.UNKNOWN, decodeWindowsSessionState(buffer, 232, 8))
            buffer.setInt(0, 2)
            assertEquals(WindowsSessionState.UNKNOWN, decodeWindowsSessionState(buffer, 232, 7))
        }
    }
}

package com.destroyedteam.nemessixpaste.listener

import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.github.kwhat.jnativehook.keyboard.NativeKeyEvent
import io.mockk.confirmVerified
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertFalse

class DesktopShortKeysActionSessionTest {
    @Test
    fun `locked shortcut is rejected before it can be queued or mutate clipboard settings and windows`() {
        val manager = mockk<DesktopAppWindowManager>()
        every { manager.canHandleUserInteraction() } returns false
        val actions =
            DesktopShortKeysAction(
                appFileChooser = mockk(),
                appWindowManager = manager,
                configManager = mockk(),
                currentPaste = mockk(),
                notificationManager = mockk(),
                pasteboardService = mockk(),
                pasteDao = mockk(),
            )
        val names =
            listOf(
                DesktopShortcutKeys.SHOW_MAIN,
                DesktopShortcutKeys.SHOW_SEARCH,
                DesktopShortcutKeys.HIDE_WINDOW,
                DesktopShortcutKeys.PASTE_LOCAL_LAST,
                DesktopShortcutKeys.PASTE_REMOTE_LAST,
                DesktopShortcutKeys.PASTE_PLAIN_TEXT,
                DesktopShortcutKeys.PASTE_PRIMARY_TYPE,
                DesktopShortcutKeys.TOGGLE_ENCRYPT,
                DesktopShortcutKeys.TOGGLE_PASTEBOARD_MONITORING,
            )
        val event = mockk<NativeKeyEvent>()
        names.forEach { actions.action(it, event) }
        assertFalse(actions.actioning)
        verify(exactly = names.size) { manager.canHandleUserInteraction() }
        confirmVerified(manager)
    }
}

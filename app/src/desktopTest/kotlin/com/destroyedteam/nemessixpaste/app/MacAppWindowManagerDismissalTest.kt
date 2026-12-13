package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowState
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals

class MacAppWindowManagerDismissalTest {
    @Test
    fun `order out precedes Compose hide and only the still owned presentation restores focus`() =
        runBlocking {
            val size =
                mockk<DesktopAppSize> {
                    every { getMainWindowState() } returns WindowState()
                    every { getSearchWindowState(any()) } returns WindowState()
                    every { lastSearchUsableTopY } returns 0.dp
                    every { lastSearchUsableBounds } returns Rectangle(0, 0, 0, 0)
                }
            val windows = TestWindowManager(size, MockOS())
            for (stillOwned in listOf(true, false)) {
                windows.showSearchWindow(WindowTrigger.SHORTCUT)
                windows.showBubbleWindow(1L)
                val presentation = windows.getCurrentSearchWindowInfo().presentationId
                val events = mutableListOf<String>()
                val dismissed =
                    windows.finishMacSearchDismissal(
                        orderOut = { bubble, search ->
                            assertEquals(true, windows.getCurrentSearchWindowInfo().show)
                            events.add(bubble)
                            events.add(search)
                            if (!stillOwned) windows.showSearchWindow(WindowTrigger.SHORTCUT)
                        },
                        hideIfCurrent = {
                            windows.hideSearchWindowIfPresentation(presentation)
                            !windows.getCurrentSearchWindowInfo().show
                        },
                    )
                if (dismissed) events.add("restore")
                val ordered = listOf(windows.bubbleWindowTitle, windows.searchWindowTitle)
                assertEquals(if (stillOwned) ordered + "restore" else ordered, events)
                assertEquals(!stillOwned, windows.isBubbleWindowVisible())
            }
        }
}

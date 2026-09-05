package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.DesktopAppSize.Companion.clampMainWindowSize
import com.destroyedteam.nemessixpaste.app.DesktopAppSize.Companion.clampWorkspaceWindowSize
import java.awt.Insets
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals

class DesktopAppSizeTest {

    private val designSize = DpSize(width = 600.dp, height = 700.dp)

    @Test
    fun `design size is kept when the usable screen is large enough`() {
        val usable = DpSize(width = 1920.dp, height = 1080.dp)

        assertEquals(designSize, clampMainWindowSize(designSize, usable))
    }

    @Test
    fun `height is clamped when the usable screen is too short`() {
        // e.g. a 1366x768 laptop at 125% scale -> ~614dp usable height
        val usable = DpSize(width = 1092.dp, height = 614.dp)

        val clamped = clampMainWindowSize(designSize, usable)

        assertEquals(designSize.width, clamped.width)
        assertEquals(614.dp - 32.dp, clamped.height)
    }

    @Test
    fun `width keeps the design value even on a narrow screen`() {
        // e.g. XWayland misreporting a 2.5x scale on a 1440p screen (#4759)
        val usable = DpSize(width = 500.dp, height = 576.dp)

        val clamped = clampMainWindowSize(designSize, usable)

        assertEquals(designSize.width, clamped.width)
        assertEquals(576.dp - 32.dp, clamped.height)
    }

    @Test
    fun `implausibly small usable heights are ignored`() {
        val usable = DpSize(width = 1920.dp, height = 50.dp)

        assertEquals(designSize, clampMainWindowSize(designSize, usable))
    }

    @Test
    fun `settings workspace clamps both dimensions to the usable screen`() {
        val settingsSize = DpSize(width = 1100.dp, height = 760.dp)
        val usable = DpSize(width = 900.dp, height = 650.dp)

        assertEquals(
            DpSize(width = 868.dp, height = 618.dp),
            clampWorkspaceWindowSize(settingsSize, usable),
        )
    }

    @Test
    fun `settings workspace keeps its design size on a large screen`() {
        val settingsSize = DpSize(width = 1100.dp, height = 760.dp)

        assertEquals(
            settingsSize,
            clampWorkspaceWindowSize(settingsSize, DpSize(width = 1728.dp, height = 1080.dp)),
        )
    }

    @Test
    fun `settings workspace ignores implausible display reports`() {
        val settingsSize = DpSize(width = 1100.dp, height = 760.dp)

        assertEquals(
            settingsSize,
            clampWorkspaceWindowSize(settingsSize, DpSize(width = 50.dp, height = 50.dp)),
        )
    }

    @Test
    fun `bottom shelf touches the usable edge and avoids every system inset`() {
        val screen = Rectangle(-1920, -120, 1920, 1080)
        val usable = usableScreenBounds(screen, Insets(24, 72, 48, 16))

        assertEquals(Rectangle(-1848, -96, 1832, 1008), usable)
        assertEquals(Rectangle(-1848, 588, 1832, 324), searchShelfBounds(usable, height = 324, init = false))
    }

    @Test
    fun `initial shelf is parked immediately below the same usable display`() {
        val usable = Rectangle(1440, 25, 2560, 1415)

        assertEquals(Rectangle(1440, 1440, 2560, 332), searchShelfBounds(usable, height = 332, init = true))
    }
}

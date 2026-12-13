package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.DesktopAppSize.Companion.clampMainWindowSize
import com.destroyedteam.nemessixpaste.app.DesktopAppSize.Companion.clampWorkspaceWindowSize
import com.destroyedteam.nemessixpaste.utils.containsNativePointInBounds
import java.awt.Insets
import java.awt.Point
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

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

    @Test
    fun `linux wayland applies safe top panel inset fallback only when platform reports all zeros`() {
        val screen = Rectangle(0, 0, 1800, 1093)

        val fallback =
            resolveSearchUsableBounds(
                screenBounds = screen,
                rawInsets = Insets(0, 0, 0, 0),
                displayModeWidth = 1800,
                displayModeHeight = 1093,
                scaleX = 1.0,
                scaleY = 1.0,
                isLinux = true,
                isWayland = true,
            )
        assertEquals(Rectangle(0, LINUX_WAYLAND_FALLBACK_TOP_INSET_DP, 1800, 1093 - 32), fallback)

        // When GNOME already reports top=32 insets, do not double-count.
        val gnomeReported =
            resolveSearchUsableBounds(
                screenBounds = screen,
                rawInsets = Insets(32, 0, 0, 0),
                displayModeWidth = 1800,
                displayModeHeight = 1093,
                scaleX = 1.0,
                scaleY = 1.0,
                isLinux = true,
                isWayland = true,
            )
        assertEquals(Rectangle(0, 32, 1800, 1061), gnomeReported)

        // Non-Wayland / non-Linux keeps zero insets untouched.
        val nonWayland =
            resolveSearchUsableBounds(
                screenBounds = screen,
                rawInsets = Insets(0, 0, 0, 0),
                isLinux = false,
                isWayland = false,
            )
        assertEquals(screen, nonWayland)
    }

    @Test
    fun `HiDPI normalization preserves already-scaled AWT bounds and divides unscaled XWayland physical bounds`() {
        // Standard Retina / AWT 2x: configuration.bounds is already 1920x1080 while displayMode is 3840x2160.
        val standardRetina =
            resolveSearchUsableBounds(
                screenBounds = Rectangle(0, 0, 1920, 1080),
                rawInsets = Insets(32, 0, 0, 0),
                displayModeWidth = 3840,
                displayModeHeight = 2160,
                scaleX = 2.0,
                scaleY = 2.0,
                isLinux = true,
                isWayland = true,
            )
        assertEquals(Rectangle(0, 32, 1920, 1048), standardRetina)

        // Unscaled XWayland physical report: bounds == displayMode (2700x1640) while scale == 1.5.
        val unscaledXWayland =
            resolveSearchUsableBounds(
                screenBounds = Rectangle(0, 0, 2700, 1640),
                rawInsets = Insets(48, 0, 0, 0),
                displayModeWidth = 2700,
                displayModeHeight = 1640,
                scaleX = 1.5,
                scaleY = 1.5,
                isLinux = true,
                isWayland = true,
            )
        assertEquals(Rectangle(0, 32, 1800, 1061), unscaledXWayland)
    }

    @Test
    fun `short scaled screens clamp search shelf height inside usable bounds`() {
        val shortUsable = Rectangle(0, 32, 1280, 320)

        assertEquals(288, clampSearchWindowHeight(requestedHeight = 420, usableHeight = 320))
        val shelf = searchShelfBounds(shortUsable, height = 420, init = false)
        assertEquals(Rectangle(0, 64, 1280, 288), shelf)
        assertTrue(shelf.y >= shortUsable.y)
        assertTrue(shelf.y + shelf.height <= shortUsable.y + shortUsable.height)
    }

    @Test
    fun `clampWindowBoundsToUsableArea snaps off-screen or clipped Linux windows back into workarea`() {
        val usable = Rectangle(0, 32, 1800, 1061)
        val targetShelf = Rectangle(0, 761, 1800, 332)

        // Stuck at init=true off-screen Y=1093 -> snapped cleanly to target bottom shelf.
        val stuckOffscreen = Rectangle(0, 1093, 1800, 332)
        assertEquals(targetShelf, clampWindowBoundsToUsableArea(stuckOffscreen, targetShelf, usable))

        // Clipped past bottom edge -> snapped cleanly inside usable bounds.
        val clippedBottom = Rectangle(0, 900, 1800, 332)
        assertEquals(targetShelf, clampWindowBoundsToUsableArea(clippedBottom, targetShelf, usable))

        // Already exact and inside usable bounds -> untouched.
        assertEquals(targetShelf, clampWindowBoundsToUsableArea(targetShelf, targetShelf, usable))
    }

    @Test
    fun `containsNativePointInBounds aligns HiDPI logical monitor offsets with physical mouse coordinates`() {
        // Right monitor at logical x=1920, width=1920, scale=2.0 -> physical X range [3840, 7680].
        val rightBounds = Rectangle(1920, 0, 1920, 1080)
        assertTrue(
            containsNativePointInBounds(
                point = Point(4200, 500),
                bounds = rightBounds,
                displayModeWidth = 3840,
                displayModeHeight = 2160,
                scaleX = 2.0,
                scaleY = 2.0,
            ),
        )
        assertFalse(
            containsNativePointInBounds(
                point = Point(1000, 500),
                bounds = rightBounds,
                displayModeWidth = 3840,
                displayModeHeight = 2160,
                scaleX = 2.0,
                scaleY = 2.0,
            ),
        )
    }
}

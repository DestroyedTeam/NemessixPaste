package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.DesktopAppSize.Companion.clampMainWindowSize
import com.destroyedteam.nemessixpaste.app.DesktopAppSize.Companion.clampWorkspaceWindowSize
import com.destroyedteam.nemessixpaste.utils.containsNativePointInBounds
import com.destroyedteam.nemessixpaste.utils.resolveNativeOffsetScale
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
                scaleY = 1.0,
                isLinux = true,
                isWayland = true,
            )
        assertEquals(Rectangle(0, LINUX_WAYLAND_FALLBACK_TOP_INSET_DP, 1800, 1093 - 32), fallback)

        // At 2x Linux scale (e.g. GDK_SCALE=2), fallback top inset scales to 16dp and never halves bounds.
        val scaledFallback =
            resolveSearchUsableBounds(
                screenBounds = Rectangle(0, 0, 1024, 557),
                rawInsets = Insets(0, 0, 0, 0),
                scaleY = 2.0,
                isLinux = true,
                isWayland = true,
            )
        assertEquals(Rectangle(0, 16, 1024, 541), scaledFallback)

        // When GNOME already reports top=32 (or top=16 at 2x) insets, do not double-count or re-scale.
        val gnomeReported =
            resolveSearchUsableBounds(
                screenBounds = screen,
                rawInsets = Insets(32, 0, 0, 0),
                scaleY = 1.0,
                isLinux = true,
                isWayland = true,
            )
        assertEquals(Rectangle(0, 32, 1800, 1061), gnomeReported)

        val gnomeScaledReported =
            resolveSearchUsableBounds(
                screenBounds = Rectangle(0, 0, 1024, 557),
                rawInsets = Insets(16, 0, 0, 0),
                scaleY = 2.0,
                isLinux = true,
                isWayland = true,
            )
        assertEquals(Rectangle(0, 16, 1024, 541), gnomeScaledReported)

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
    fun `macOS Retina dual-screen logical bounds and negative secondary origins are never divided by scale`() {
        // Real macOS JBR 21 Retina primary: bounds=(0,0,1800x1169), displayMode=1800x1169, scale=2.0.
        val primaryRetina =
            resolveSearchUsableBounds(
                screenBounds = Rectangle(0, 0, 1800, 1169),
                rawInsets = Insets(38, 0, 0, 0),
                scaleY = 2.0,
                isLinux = false,
                isWayland = false,
            )
        assertEquals(Rectangle(0, 38, 1800, 1131), primaryRetina)

        // Real macOS JBR 21 Retina secondary: bounds=(1800,8,2048x1152), displayMode=2048x1152, scale=2.0.
        val secondaryRetina =
            resolveSearchUsableBounds(
                screenBounds = Rectangle(1800, 8, 2048, 1152),
                rawInsets = Insets(25, 0, 0, 0),
                scaleY = 2.0,
                isLinux = false,
                isWayland = false,
            )
        assertEquals(Rectangle(1800, 33, 2048, 1127), secondaryRetina)

        // Negative-origin left/upper Retina display stays intact.
        val negativeSecondary =
            resolveSearchUsableBounds(
                screenBounds = Rectangle(-1920, -120, 1920, 1080),
                rawInsets = Insets(25, 0, 0, 0),
                scaleY = 2.0,
                isLinux = false,
                isWayland = false,
            )
        assertEquals(Rectangle(-1920, -95, 1920, 1055), negativeSecondary)
    }

    @Test
    fun `Windows 125 150 and 200 percent HiDPI logical bounds and taskbar insets are preserved`() {
        val win125 =
            resolveSearchUsableBounds(
                screenBounds = Rectangle(0, 0, 1536, 864),
                rawInsets = Insets(0, 0, 38, 0),
                scaleY = 1.25,
                isLinux = false,
                isWayland = false,
            )
        assertEquals(Rectangle(0, 0, 1536, 826), win125)

        val win150 =
            resolveSearchUsableBounds(
                screenBounds = Rectangle(0, 0, 1280, 720),
                rawInsets = Insets(0, 0, 32, 0),
                scaleY = 1.5,
                isLinux = false,
                isWayland = false,
            )
        assertEquals(Rectangle(0, 0, 1280, 688), win150)

        val win200 =
            resolveSearchUsableBounds(
                screenBounds = Rectangle(0, 0, 1920, 1080),
                rawInsets = Insets(0, 0, 24, 0),
                scaleY = 2.0,
                isLinux = false,
                isWayland = false,
            )
        assertEquals(Rectangle(0, 0, 1920, 1056), win200)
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
    fun `containsNativePointInBounds handles mixed-DPI, macOS Retina, and homogeneous HiDPI monitors`() {
        // Case 1: Mixed-DPI — Primary 100% (1920x1080) + Secondary 200% at x=1920 (mode 3840x2160).
        // Secondary physical origin is 1920 (primary scale 1.0), NOT 1920*2 = 3840!
        val primary100OffsetScale = resolveNativeOffsetScale(boundsSpan = 1920, displayModeSpan = 1920, scale = 1.0)
        assertEquals(1.0, primary100OffsetScale)
        val mixedRight = Rectangle(1920, 0, 1920, 1080)
        assertTrue(
            containsNativePointInBounds(
                point = Point(2100, 500),
                bounds = mixedRight,
                displayModeWidth = 3840,
                displayModeHeight = 2160,
                defaultOffsetScaleX = primary100OffsetScale,
                defaultOffsetScaleY = primary100OffsetScale,
            ),
        )
        assertFalse(
            containsNativePointInBounds(
                point = Point(1000, 500),
                bounds = mixedRight,
                displayModeWidth = 3840,
                displayModeHeight = 2160,
                defaultOffsetScaleX = primary100OffsetScale,
                defaultOffsetScaleY = primary100OffsetScale,
            ),
        )

        // Case 2: macOS Retina dual-screen — displayMode == bounds @ scale=2.0 -> offset scale stays 1.0.
        val macOffsetScale = resolveNativeOffsetScale(boundsSpan = 1800, displayModeSpan = 1800, scale = 2.0)
        assertEquals(1.0, macOffsetScale)
        val macRight = Rectangle(1800, 8, 2048, 1152)
        assertTrue(
            containsNativePointInBounds(
                point = Point(2200, 500),
                bounds = macRight,
                displayModeWidth = 2048,
                displayModeHeight = 1152,
                defaultOffsetScaleX = macOffsetScale,
                defaultOffsetScaleY = macOffsetScale,
            ),
        )

        // Case 3: Homogeneous 200% X11/Windows — Primary (1920x1080, mode 3840x2160) -> offset scale 2.0.
        val hiDpiOffsetScale = resolveNativeOffsetScale(boundsSpan = 1920, displayModeSpan = 3840, scale = 2.0)
        assertEquals(2.0, hiDpiOffsetScale)
        assertTrue(
            containsNativePointInBounds(
                point = Point(4200, 500),
                bounds = mixedRight,
                displayModeWidth = 3840,
                displayModeHeight = 2160,
                defaultOffsetScaleX = hiDpiOffsetScale,
                defaultOffsetScaleY = hiDpiOffsetScale,
            ),
        )
        assertFalse(
            containsNativePointInBounds(
                point = Point(2000, 500),
                bounds = mixedRight,
                displayModeWidth = 3840,
                displayModeHeight = 2160,
                defaultOffsetScaleX = hiDpiOffsetScale,
                defaultOffsetScaleY = hiDpiOffsetScale,
            ),
        )
    }
}

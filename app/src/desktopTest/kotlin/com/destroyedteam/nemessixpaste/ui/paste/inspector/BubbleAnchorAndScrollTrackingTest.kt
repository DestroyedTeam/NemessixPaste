package com.destroyedteam.nemessixpaste.ui.paste.inspector

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.destroyedteam.nemessixpaste.app.RealizedWindowBounds
import com.destroyedteam.nemessixpaste.ui.BUBBLE_DEFAULT_HEIGHT
import com.destroyedteam.nemessixpaste.ui.BUBBLE_DEFAULT_WIDTH
import com.destroyedteam.nemessixpaste.ui.computeBubbleAnchorLayout
import com.destroyedteam.nemessixpaste.ui.computeBubbleWindowSize
import com.destroyedteam.nemessixpaste.ui.paste.side.computeOffscreenSelectionScrollDelta
import com.destroyedteam.nemessixpaste.ui.resolveEffectiveSearchAnchorFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BubbleAnchorAndScrollTrackingTest {

    @Test
    fun `computeOffscreenSelectionScrollDelta scrolls minimally for card 7 in a 6-card viewport`() {
        // 6 visible cards (#1..#6 -> indices 0..5), cardWidth=218px, spacing=14px -> pitch=232px.
        // Viewport inner span: 0..1378px; card #6 ends right at 1378px.
        val slotPitch = 232
        val viewportStart = 0
        val viewportEnd = 1378

        // Selecting card #7 (index 6) off-screen to the right must glide left by exactly 1 card pitch
        // so cards #2..#7 are visible and card #7 rests cleanly at the right edge (NOT slot 0!).
        val rightDelta =
            computeOffscreenSelectionScrollDelta(
                selectedIndex = 6,
                firstVisibleIndex = 0,
                firstVisibleStart = 0,
                lastVisibleIndex = 5,
                lastVisibleEnd = 1378,
                slotPitchPx = slotPitch,
                viewportStart = viewportStart,
                viewportEnd = viewportEnd,
            )
        assertEquals(232f, rightDelta)

        // Selecting card #1 (index 0) when viewing cards #2..#7 (indices 1..6) glides right by -1 pitch.
        val leftDelta =
            computeOffscreenSelectionScrollDelta(
                selectedIndex = 0,
                firstVisibleIndex = 1,
                firstVisibleStart = 0,
                lastVisibleIndex = 6,
                lastVisibleEnd = 1378,
                slotPitchPx = slotPitch,
                viewportStart = viewportStart,
                viewportEnd = viewportEnd,
            )
        assertEquals(-232f, leftDelta)

        // Far jumps (> 6 slots) return null so the caller repositions cleanly without slow multi-screen scroll.
        val farJump =
            computeOffscreenSelectionScrollDelta(
                selectedIndex = 20,
                firstVisibleIndex = 0,
                firstVisibleStart = 0,
                lastVisibleIndex = 5,
                lastVisibleEnd = 1378,
                slotPitchPx = slotPitch,
                viewportStart = viewportStart,
                viewportEnd = viewportEnd,
            )
        assertNull(farJump)
    }

    @Test
    fun `BubbleWindow uses exact 576x368dp frame and stays strictly bottom-centered on standard displays`() {
        val defaultSize =
            computeBubbleWindowSize(searchWindowWidth = 1440.dp, searchWindowY = 820.dp, monitorTopY = 0.dp)
        assertEquals(DpSize(576.dp, 368.dp), defaultSize)
        assertEquals(BUBBLE_DEFAULT_WIDTH, defaultSize.width)
        assertEquals(BUBBLE_DEFAULT_HEIGHT, defaultSize.height)

        val layout =
            computeBubbleAnchorLayout(
                searchWindowX = 0.dp,
                searchWindowY = 820.dp,
                searchWindowWidth = 1440.dp,
                monitorTopY = 0.dp,
            )
        assertEquals(432.dp, layout.bubbleX)
        assertEquals(442.dp, layout.bubbleY)
        assertEquals(576.dp, layout.bubbleWidth)
        assertEquals(368.dp, layout.bubbleHeight)
        assertEquals(0.5f, layout.beaconFraction)

        // Right secondary monitor offset (searchX = 1920.dp) stays centered on that monitor's SearchWindow.
        val rightMonitorLayout =
            computeBubbleAnchorLayout(
                searchWindowX = 1920.dp,
                searchWindowY = 820.dp,
                searchWindowWidth = 1280.dp,
                monitorTopY = 0.dp,
            )
        assertEquals(1920.dp + (1280.dp - 576.dp) / 2, rightMonitorLayout.bubbleX)
        assertEquals(442.dp, rightMonitorLayout.bubbleY)
        assertEquals(576.dp, rightMonitorLayout.bubbleWidth)
        assertEquals(368.dp, rightMonitorLayout.bubbleHeight)
        assertEquals(0.5f, rightMonitorLayout.beaconFraction)
    }

    @Test
    fun `negative-Y stacked and negative-X left multi-monitor coordinates stay on the active display`() {
        // Upper stacked monitor: usableBounds.y = -1080dp, SearchWindow at y = -332dp.
        val upperMonitor =
            computeBubbleAnchorLayout(
                searchWindowX = 0.dp,
                searchWindowY = (-332).dp,
                searchWindowWidth = 1920.dp,
                monitorTopY = (-1080).dp,
            )
        assertEquals(576.dp, upperMonitor.bubbleWidth)
        assertEquals(368.dp, upperMonitor.bubbleHeight)
        assertEquals((-710).dp, upperMonitor.bubbleY)
        assertTrue(upperMonitor.bubbleY >= (-1080).dp)
        assertTrue(upperMonitor.bubbleY + upperMonitor.bubbleHeight <= (-332).dp - 10.dp)
        assertEquals(0.5f, upperMonitor.beaconFraction)

        // Left secondary monitor: searchWindowX = -1920dp.
        val leftMonitor =
            computeBubbleAnchorLayout(
                searchWindowX = (-1920).dp,
                searchWindowY = 748.dp,
                searchWindowWidth = 1920.dp,
                monitorTopY = 0.dp,
            )
        assertEquals((-1248).dp, leftMonitor.bubbleX)
        assertTrue(leftMonitor.bubbleX >= (-1920).dp)
        assertTrue(leftMonitor.bubbleX + leftMonitor.bubbleWidth <= 0.dp)
        assertEquals(370.dp, leftMonitor.bubbleY)

        // macOS primary display menu bar top inset (monitorTopY = 38dp).
        val macNotchDisplay =
            computeBubbleAnchorLayout(
                searchWindowX = 0.dp,
                searchWindowY = 400.dp,
                searchWindowWidth = 1440.dp,
                monitorTopY = 38.dp,
            )
        assertTrue(macNotchDisplay.bubbleY >= 38.dp, "Must never overlap macOS menu bar: ${macNotchDisplay.bubbleY}")
        assertTrue(
            macNotchDisplay.bubbleY + macNotchDisplay.bubbleHeight <= 400.dp - 10.dp,
            "Must never overlap SearchWindow top bar: bottom=${macNotchDisplay.bubbleY + macNotchDisplay.bubbleHeight}",
        )
    }

    @Test
    fun `short and high-DPI displays clamp bubble height so SearchWindow top bar is never overlapped`() {
        // 1080p @ 150% DPI: usableHeight = 672dp, SearchWindow height = 332dp -> searchWindowY = 340dp.
        val dpi150 =
            computeBubbleAnchorLayout(
                searchWindowX = 0.dp,
                searchWindowY = 340.dp,
                searchWindowWidth = 1280.dp,
                monitorTopY = 0.dp,
            )
        assertEquals(576.dp, dpi150.bubbleWidth)
        assertEquals(322.dp, dpi150.bubbleHeight)
        assertEquals(8.dp, dpi150.bubbleY)
        assertTrue(dpi150.bubbleY >= 0.dp)
        assertTrue(dpi150.bubbleY + dpi150.bubbleHeight <= 340.dp - 10.dp)

        // Tall SearchWindow (420dp) on compact 680dp usable height -> searchWindowY = 260dp.
        val compactShelf =
            computeBubbleAnchorLayout(
                searchWindowX = 0.dp,
                searchWindowY = 260.dp,
                searchWindowWidth = 1280.dp,
                monitorTopY = 0.dp,
            )
        assertEquals(242.dp, compactShelf.bubbleHeight)
        assertEquals(8.dp, compactShelf.bubbleY)
        assertTrue(compactShelf.bubbleY + compactShelf.bubbleHeight <= 260.dp - 10.dp)
    }

    @Test
    fun `narrow displays shrink bubble width so right edge never overflows SearchWindow`() {
        val narrow500 =
            computeBubbleAnchorLayout(
                searchWindowX = 0.dp,
                searchWindowY = 820.dp,
                searchWindowWidth = 500.dp,
                monitorTopY = 0.dp,
            )
        assertEquals(468.dp, narrow500.bubbleWidth)
        assertEquals(16.dp, narrow500.bubbleX)
        assertTrue(narrow500.bubbleX >= 0.dp)
        assertTrue(narrow500.bubbleX + narrow500.bubbleWidth <= 500.dp)
        assertEquals(0.5f, narrow500.beaconFraction)

        val narrow380 =
            computeBubbleAnchorLayout(
                searchWindowX = 100.dp,
                searchWindowY = 820.dp,
                searchWindowWidth = 380.dp,
                monitorTopY = 0.dp,
            )
        assertEquals(360.dp, narrow380.bubbleWidth)
        assertEquals(110.dp, narrow380.bubbleX)
        assertTrue(narrow380.bubbleX >= 100.dp)
        assertTrue(narrow380.bubbleX + narrow380.bubbleWidth <= 480.dp)

        val ultraNarrow300 =
            computeBubbleAnchorLayout(
                searchWindowX = 0.dp,
                searchWindowY = 820.dp,
                searchWindowWidth = 300.dp,
                monitorTopY = 0.dp,
            )
        assertEquals(300.dp, ultraNarrow300.bubbleWidth)
        assertEquals(0.dp, ultraNarrow300.bubbleX)
        assertTrue(ultraNarrow300.bubbleX + ultraNarrow300.bubbleWidth <= 300.dp)
    }

    @Test
    fun `effective anchor prefers realized SearchWindow bounds and clamps BubbleWindow to workarea`() {
        val usable = RealizedWindowBounds(x = 0.dp, y = 32.dp, width = 1800.dp, height = 1061.dp)
        val planned =
            WindowState(
                position = WindowPosition(0.dp, 761.dp),
                size = DpSize(1800.dp, 332.dp),
            )

        // When Mutter shifts SearchWindow slightly upward (e.g. dock/panel adjustment),
        // BubbleWindow anchors to the actual realized frame instead of stale planned coords.
        val shiftedRealized = RealizedWindowBounds(x = 0.dp, y = 700.dp, width = 1800.dp, height = 332.dp)
        val effective = resolveEffectiveSearchAnchorFrame(planned, shiftedRealized, usable)
        assertEquals(shiftedRealized, effective)

        // When a stale off-screen init frame (y=1093) is reported, clamp back inside usable workarea.
        val offscreenRealized = RealizedWindowBounds(x = 0.dp, y = 1093.dp, width = 1800.dp, height = 332.dp)
        val clampedFallback = resolveEffectiveSearchAnchorFrame(planned, offscreenRealized, usable)
        assertEquals(761.dp, clampedFallback.y)

        // Compact / vertically constrained viewport (e.g. 490dp height) keeps BubbleWindow strictly
        // inside [monitorTopY, min(searchWindowY - 10dp, monitorBottomY)] with zero clipping.
        val compact =
            computeBubbleAnchorLayout(
                searchWindowX = 0.dp,
                searchWindowY = 232.dp,
                searchWindowWidth = 1800.dp,
                monitorTopY = 32.dp,
                monitorBottomY = 490.dp,
            )
        assertTrue(compact.bubbleY >= 32.dp, "Bubble top must stay >= monitorTopY: ${compact.bubbleY}")
        assertTrue(
            compact.bubbleY + compact.bubbleHeight <= 232.dp - 10.dp,
            "Bubble bottom must stay above SearchWindow: ${compact.bubbleY + compact.bubbleHeight}",
        )
        assertTrue(
            compact.bubbleY + compact.bubbleHeight <= 490.dp,
            "Bubble bottom must stay <= monitorBottomY: ${compact.bubbleY + compact.bubbleHeight}",
        )
    }
}

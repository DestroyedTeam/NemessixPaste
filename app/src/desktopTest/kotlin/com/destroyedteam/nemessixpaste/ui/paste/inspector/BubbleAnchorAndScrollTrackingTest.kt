package com.destroyedteam.nemessixpaste.ui.paste.inspector

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.BubbleWindowTab
import com.destroyedteam.nemessixpaste.ui.computeAdaptiveBubbleSize
import com.destroyedteam.nemessixpaste.ui.computeBubbleAnchorLayout
import com.destroyedteam.nemessixpaste.ui.computeCardCenterXInSearchWindow
import com.destroyedteam.nemessixpaste.ui.estimateOffscreenCardCenterX
import com.destroyedteam.nemessixpaste.ui.paste.side.computeOffscreenSelectionScrollDelta
import com.destroyedteam.nemessixpaste.ui.resolveSearchListDensity
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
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
    fun `computeCardCenterXInSearchWindow accounts for LazyRow beforeContentPadding accurately`() {
        val density = Density(1f)
        // First card (offset = 0px, width = 218px) with 20px LazyRow beforeContentPadding -> center at 129dp.
        val card1Center =
            computeCardCenterXInSearchWindow(
                itemOffsetPx = 0,
                itemSizePx = 218,
                beforeContentPaddingPx = 20,
                density = density,
            )
        assertEquals(129.dp, card1Center)

        // Card #5 (offset = 4 * 232 = 928px, width = 218px) + 20px padding -> center at 1057dp.
        val card5Center =
            computeCardCenterXInSearchWindow(
                itemOffsetPx = 928,
                itemSizePx = 218,
                beforeContentPaddingPx = 20,
                density = density,
            )
        assertEquals(1057.dp, card5Center)
    }

    @Test
    fun `Anchor Option A clamps bubble inside screen margins while beacon tracks edge cards`() {
        val searchX = 0.dp
        val searchY = 820.dp
        val searchWidth = 1440.dp
        val bubbleW = 516.dp
        val bubbleH = 328.dp

        // Frame 2: Card #5 at center X = 1057dp -> fits comfortably inside [16, 908]? 1057 - 258 = 799dp -> centered!
        val midLayout =
            computeBubbleAnchorLayout(
                searchWindowX = searchX,
                searchWindowY = searchY,
                searchWindowWidth = searchWidth,
                bubbleWidth = bubbleW,
                bubbleHeight = bubbleH,
                itemCenterXInSearchWindow = 1057.dp,
                sideSearchTopBarHeight = 52.dp,
                isLinux = false,
            )
        assertEquals(799.dp, midLayout.bubbleX)
        assertEquals(482.dp, midLayout.bubbleY) // 820 - 328 - 10
        assertTrue(abs(midLayout.beaconFraction - 0.5f) < 0.005f)

        // Frame 3: Card #7 resting at right edge center X = 1311dp -> bubble clamps to 1440 - 516 - 16 = 908dp,
        // and beacon shifts right to (1311 - 908) / 516 = 0.781 so it stays vertically locked above Card #7!
        val rightEdgeLayout =
            computeBubbleAnchorLayout(
                searchWindowX = searchX,
                searchWindowY = searchY,
                searchWindowWidth = searchWidth,
                bubbleWidth = bubbleW,
                bubbleHeight = bubbleH,
                itemCenterXInSearchWindow = 1311.dp,
                sideSearchTopBarHeight = 52.dp,
                isLinux = true,
            )
        assertEquals(908.dp, rightEdgeLayout.bubbleX)
        assertEquals(482.dp, rightEdgeLayout.bubbleY)
        assertTrue(rightEdgeLayout.beaconFraction > 0.75f && rightEdgeLayout.beaconFraction < 0.82f)

        // Card #1 at left edge center X = 129dp -> bubble clamps to 16dp, beacon shifts left to (129 - 16) / 516 = 0.219!
        val leftEdgeLayout =
            computeBubbleAnchorLayout(
                searchWindowX = searchX,
                searchWindowY = searchY,
                searchWindowWidth = searchWidth,
                bubbleWidth = bubbleW,
                bubbleHeight = bubbleH,
                itemCenterXInSearchWindow = 129.dp,
                sideSearchTopBarHeight = 52.dp,
                isLinux = false,
            )
        assertEquals(16.dp, leftEdgeLayout.bubbleX)
        assertTrue(leftEdgeLayout.beaconFraction > 0.19f && leftEdgeLayout.beaconFraction < 0.25f)
    }

    @Test
    fun `off-screen edge prediction avoids center-of-screen flash and adaptive sizing avoids dead space`() {
        val rightEstimate =
            estimateOffscreenCardCenterX(
                targetIndex = 6,
                firstVisibleIndex = 0,
                lastVisibleIndex = 5,
                searchWindowWidth = 1440.dp,
                cardWidth = 218.dp,
            )
        assertNotNull(rightEstimate)
        assertEquals(1311.dp, rightEstimate)

        val leftEstimate =
            estimateOffscreenCardCenterX(
                targetIndex = 0,
                firstVisibleIndex = 1,
                lastVisibleIndex = 6,
                searchWindowWidth = 1440.dp,
                cardWidth = 218.dp,
            )
        assertNotNull(leftEstimate)
        assertEquals(129.dp, leftEstimate)

        val shortText = computeAdaptiveBubbleSize(BubbleWindowTab.BIG_BANG, bigBangTextLength = 42, subItemCount = 0)
        val longText = computeAdaptiveBubbleSize(BubbleWindowTab.BIG_BANG, bigBangTextLength = 420, subItemCount = 0)
        assertTrue(shortText.height < longText.height)

        val twoItems = computeAdaptiveBubbleSize(BubbleWindowTab.SUB_ITEMS, bigBangTextLength = 0, subItemCount = 2)
        val sixItems = computeAdaptiveBubbleSize(BubbleWindowTab.SUB_ITEMS, bigBangTextLength = 0, subItemCount = 6)
        assertTrue(twoItems.height < sixItems.height)
    }

    @Test
    fun `mixed-DPI multi-monitor uses SearchWindow monitor density instead of primary display density`() {
        val primaryDisplay200 = Density(2f)
        val secondaryDisplay100 = Density(1f)
        val secondaryDisplay150 = Density(1.5f)

        // SearchWindow opened on a 100% secondary display while primary display is 200%:
        // Card #5 offset = 928px, width = 218px, padding = 20px at 1.0x -> exact center 1057dp (NOT 528.5dp).
        val resolved100 = resolveSearchListDensity(secondaryDisplay100, fallbackDensity = primaryDisplay200)
        assertEquals(secondaryDisplay100, resolved100)
        assertEquals(
            1057.dp,
            computeCardCenterXInSearchWindow(
                itemOffsetPx = 928,
                itemSizePx = 218,
                beforeContentPaddingPx = 20,
                density = resolved100,
            ),
        )

        // SearchWindow opened on a 150% secondary display while primary display is 100%:
        // Card #1 padding=30px (20dp), width=327px (218dp), offset=0px -> center 129dp.
        val resolved150 = resolveSearchListDensity(secondaryDisplay150, fallbackDensity = secondaryDisplay100)
        assertEquals(secondaryDisplay150, resolved150)
        val center150 =
            computeCardCenterXInSearchWindow(
                itemOffsetPx = 0,
                itemSizePx = 327,
                beforeContentPaddingPx = 30,
                density = resolved150,
            )
        assertTrue(abs(center150.value - 129f) < 0.5f, "Expected ~129dp on 150% display, got $center150")

        // Before SearchWindow mounts, gracefully fall back to ApplicationScope primary density.
        assertEquals(primaryDisplay200, resolveSearchListDensity(null, fallbackDensity = primaryDisplay200))
    }
}

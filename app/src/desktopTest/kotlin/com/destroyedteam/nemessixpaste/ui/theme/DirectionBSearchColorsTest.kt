package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DirectionBSearchColorsTest {

    @Test
    fun `direction B light palette matches the frozen design tokens`() {
        val colors = DirectionBSearchColors.light

        assertEquals(Color(0xFFF8FAFD), colors.shelf)
        assertEquals(Color(0xFFF8FAFD), colors.chrome)
        assertEquals(Color(0xFFEDF2F8), colors.field)
        assertEquals(Color(0xFFFFFFFF), colors.card)
        assertEquals(Color(0xFF0A84FF), colors.primary)
        assertEquals(Color(0xFF18202B), colors.onSurface)
        assertEquals(Color(0xFF667085), colors.secondary)
        assertEquals(Color(0xFF248A3D), colors.success)
        assertEquals(Color(0xFFD92D3A), colors.error)
        assertEquals(Color(0x18172033), colors.divider)
    }

    @Test
    fun `direction B dark palette matches the frozen design tokens`() {
        val colors = DirectionBSearchColors.dark

        assertEquals(Color(0xFF252830), colors.shelf)
        assertEquals(Color(0xFF20232A), colors.chrome)
        assertEquals(Color(0xFF20232A), colors.field)
        assertEquals(Color(0xFF2B2F38), colors.card)
        assertEquals(Color(0xFF0A84FF), colors.primary)
        assertEquals(Color(0xFFF4F6FA), colors.onSurface)
        assertEquals(Color(0xFFA9B0BC), colors.secondary)
        assertEquals(Color(0xFF248A3D), colors.success)
        assertEquals(Color(0xFFD92D3A), colors.error)
        assertEquals(Color(0x1AFFFFFF), colors.divider)
    }

    @Test
    fun `primary content and surface text retain accessible contrast`() {
        listOf(DirectionBSearchColors.light, DirectionBSearchColors.dark).forEach { colors ->
            assertTrue(contrastRatio(colors.onSurface, colors.card) >= 4.5)
            assertTrue(contrastRatio(colors.secondary, colors.card) >= 4.5)
            // Frozen semantic accents are used for large bold status copy, borders, and icons.
            assertTrue(contrastRatio(colors.success, colors.field) >= 3.0)
            assertTrue(contrastRatio(colors.error, colors.field) >= 3.0)
            assertTrue(contrastRatio(colors.onPrimary, colors.primary) >= 3.0)
        }
    }

    @Test
    fun `recall command icons contrast with their field background in both themes`() {
        listOf(DirectionBSearchColors.light, DirectionBSearchColors.dark).forEach { colors ->
            assertTrue(contrastRatio(colors.onSurface, colors.field) >= 3.0)
        }
        // Ambient black is not a valid substitute for the shelf's foreground token.
        assertTrue(contrastRatio(Color.Black, DirectionBSearchColors.dark.field) < 3.0)
    }

    @Test
    fun `light field secondary text uses accessible override without changing frozen token`() {
        assertEquals(Color(0xFF667085), DirectionBSearchColors.light.secondary)
        assertEquals(Color(0xFF626B7A), DirectionBSearchColors.lightFieldSecondary)
        assertTrue(
            contrastRatio(
                DirectionBSearchColors.lightFieldSecondary,
                DirectionBSearchColors.light.field,
            ) >= 4.5,
        )
    }

    private fun contrastRatio(
        first: Color,
        second: Color,
    ): Float {
        val firstLuminance = first.luminance()
        val secondLuminance = second.luminance()
        return (max(firstLuminance, secondLuminance) + 0.05f) /
            (min(firstLuminance, secondLuminance) + 0.05f)
    }
}

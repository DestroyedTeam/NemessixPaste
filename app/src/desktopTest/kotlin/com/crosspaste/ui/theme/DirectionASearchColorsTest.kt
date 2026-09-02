package com.crosspaste.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.max
import kotlin.math.min
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DirectionASearchColorsTest {

    @Test
    fun `direction A light palette matches the frozen design tokens`() {
        val colors = DirectionASearchColors.light

        assertEquals(Color(0xFFF8FAFC), colors.shelf)
        assertEquals(Color(0xFFFFFFFF), colors.chrome)
        assertEquals(Color(0xFFE8EDF4), colors.field)
        assertEquals(Color(0xFFFFFFFF), colors.card)
        assertEquals(Color(0xFF496EF5), colors.primary)
        assertEquals(Color(0xFF18202B), colors.onSurface)
        assertEquals(Color(0xFF5B6472), colors.secondary)
        assertEquals(Color(0xFF0B6B57), colors.success)
        assertEquals(Color(0xFFBA1A1A), colors.error)
        assertEquals(Color(0xFFD8DEE8), colors.divider)
    }

    @Test
    fun `direction A dark palette matches the frozen design tokens`() {
        val colors = DirectionASearchColors.dark

        assertEquals(Color(0xFF171A20), colors.shelf)
        assertEquals(Color(0xFF20242C), colors.chrome)
        assertEquals(Color(0xFF2A303A), colors.field)
        assertEquals(Color(0xFF242933), colors.card)
        assertEquals(Color(0xFFAFC6FF), colors.primary)
        assertEquals(Color(0xFFE7EAF0), colors.onSurface)
        assertEquals(Color(0xFFB9C0CC), colors.secondary)
        assertEquals(Color(0xFF9FE7D0), colors.success)
        assertEquals(Color(0xFFFFB4AB), colors.error)
        assertEquals(Color(0xFF353C48), colors.divider)
    }

    @Test
    fun `primary content and surface text retain accessible contrast`() {
        listOf(DirectionASearchColors.light, DirectionASearchColors.dark).forEach { colors ->
            assertTrue(contrastRatio(colors.onSurface, colors.card) >= 4.5)
            assertTrue(contrastRatio(colors.secondary, colors.card) >= 4.5)
            assertTrue(contrastRatio(colors.success, colors.field) >= 4.5)
            assertTrue(contrastRatio(colors.error, colors.field) >= 4.5)
            assertTrue(contrastRatio(colors.onPrimary, colors.primary) >= 3.0)
        }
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

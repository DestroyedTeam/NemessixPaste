package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SearchShelfTokensTest {

    @Test
    fun `outer shelf corners match the native macOS material on every desktop`() {
        val outline =
            assertIs<Outline.Rounded>(
                SearchShelfShapes.window.createOutline(Size(400f, 332f), LayoutDirection.Ltr, Density(1f)),
            )
        assertEquals(22f, outline.roundRect.topLeftCornerRadius.x)
        assertEquals(22f, outline.roundRect.topRightCornerRadius.x)
        assertEquals(22f, outline.roundRect.bottomLeftCornerRadius.x)
        assertEquals(22f, outline.roundRect.bottomRightCornerRadius.x)
    }

    @Test
    fun `direction B shape and focus tokens match frozen contract`() {
        assertEquals(RoundedCornerShape(13.dp), SearchShelfShapes.destination)
        assertEquals(RoundedCornerShape(10.dp), SearchShelfShapes.searchField)
        assertEquals(RoundedCornerShape(8.dp), SearchShelfShapes.commandControl)
        assertEquals(RoundedCornerShape(14.dp), SearchShelfShapes.card)
        assertEquals(1.dp, SearchShelfStrokes.cardDefault)
        assertEquals(3.dp, SearchShelfStrokes.cardSelected)
        assertEquals(3.dp, SearchShelfStrokes.cardFocused)
    }

    @Test
    fun `every desktop target keeps non-zero platform-adapted top corners and flush bottom`() {
        val cases =
            listOf(
                "macos" to 22f,
                "windows" to 12f,
                "linux-generic" to 16f,
            )
        for ((target, expectedTop) in cases) {
            val outline =
                assertIs<Outline.Rounded>(
                    SearchShelfShapes
                        .windowForTarget(target)
                        .createOutline(Size(400f, 332f), LayoutDirection.Ltr, Density(1f)),
                )
            assertEquals(expectedTop, outline.roundRect.topLeftCornerRadius.x, "target=$target topLeft")
            assertEquals(expectedTop, outline.roundRect.topRightCornerRadius.x, "target=$target topRight")
            assertEquals(0f, outline.roundRect.bottomLeftCornerRadius.x, "target=$target bottomLeft")
            assertEquals(0f, outline.roundRect.bottomRightCornerRadius.x, "target=$target bottomRight")
        }
    }
}

package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

class SearchShelfTokensTest {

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
}

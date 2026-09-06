package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import com.destroyedteam.nemessixpaste.ui.paste.side.shelfSelectionScrollDelta
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ShelfPreviewPrefetchTest {
    @Test
    fun `ten visible cards preload twenty without depending on selection`() {
        assertEquals((0..19).toList(), shelfPreviewPrefetchIndices((0..9).toList(), 100))
        assertEquals((30..49).toList(), shelfPreviewPrefetchIndices((30..39).toList(), 100))
    }

    @Test
    fun `end of list backfills and small lists do not invent indices`() {
        val nearEnd = shelfPreviewPrefetchIndices((90..99).toList(), 100)
        assertEquals(20, nearEnd.size)
        assertEquals((90..99).toList(), nearEnd.take(10))
        assertEquals((89 downTo 80).toList(), nearEnd.drop(10))
        assertEquals(listOf(0, 1), shelfPreviewPrefetchIndices(listOf(0, 1, 2), 2))
    }

    @Test
    fun `empty invalid and huge viewports stay bounded and deduplicated`() {
        assertTrue(shelfPreviewPrefetchIndices(emptyList(), 100).isEmpty())
        assertTrue(shelfPreviewPrefetchIndices(listOf(-1, 100), 100).isEmpty())
        val result = shelfPreviewPrefetchIndices((0..99).toList() + listOf(0), 1000)
        assertEquals(40, result.size)
        assertEquals(result.distinct(), result)
    }

    @Test
    fun `partially clipped selection moves only its missing pixels not a whole card`() {
        assertEquals(-18f, shelfSelectionScrollDelta(-18, 280, 0, 1000))
        assertEquals(20f, shelfSelectionScrollDelta(740, 280, 0, 1000))
        assertEquals(0f, shelfSelectionScrollDelta(0, 280, 0, 1000))
        assertEquals(0f, shelfSelectionScrollDelta(300, 280, 0, 1000))
    }
}

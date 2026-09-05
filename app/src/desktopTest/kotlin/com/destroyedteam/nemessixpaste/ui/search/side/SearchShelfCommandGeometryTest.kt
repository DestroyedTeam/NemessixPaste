package com.destroyedteam.nemessixpaste.ui.search.side

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchShelfCommandGeometryTest {

    @Test
    fun `d9r2 command bar uses bottom shelf responsive disclosure`() {
        val compact = searchShelfCommandLayout(680.dp)
        val regular = searchShelfCommandLayout(960.dp)
        val wide = searchShelfCommandLayout(1440.dp)
        val extraWide = searchShelfCommandLayout(1800.dp)

        assertEquals(SearchShelfCommandWidthClass.COMPACT, compact.widthClass)
        assertFalse(compact.showDestination)
        assertFalse(compact.showHint)

        assertEquals(SearchShelfCommandWidthClass.REGULAR, regular.widthClass)
        assertFalse(regular.showDestination)
        assertFalse(regular.showHint)

        assertEquals(SearchShelfCommandWidthClass.WIDE, wide.widthClass)
        assertTrue(wide.showDestination)
        assertFalse(wide.showHint)
        assertEquals(wide, extraWide)
    }

    @Test
    fun `680 through 1800 widths always reserve a non-overlapping search field`() {
        listOf(680.dp, 960.dp, 1440.dp, 1800.dp).forEach { width ->
            val layout = searchShelfCommandLayout(width)

            assertTrue(
                searchShelfMinimumRequiredWidth(layout) <= width,
                "${layout.widthClass} minimum ${searchShelfMinimumRequiredWidth(layout)} exceeds $width",
            )
            assertTrue(layout.searchMinWidth >= 160.dp)
            assertTrue(layout.searchMaxWidth <= 620.dp)
            assertTrue(layout.searchMinWidth <= layout.searchMaxWidth)
        }
    }

    @Test
    fun `breakpoints consume spare width before disclosing secondary context`() {
        assertTransitionDoesNotOverflow(959.dp, 960.dp)
        assertTransitionDoesNotOverflow(1439.dp, 1440.dp)

        assertEquals(678.dp, searchShelfMinimumRequiredWidth(searchShelfCommandLayout(680.dp)))
        assertEquals(826.dp, searchShelfMinimumRequiredWidth(searchShelfCommandLayout(960.dp)))
        assertEquals(1140.dp, searchShelfMinimumRequiredWidth(searchShelfCommandLayout(1440.dp)))
    }

    @Test
    fun `command hints describe recall first keyboard interaction using platform enter vocabulary`() {
        assertEquals(
            "↑↓ Select  ·  ↩ Paste  ·  Type to search",
            searchShelfCommandHint(isMacos = true, isWindows = false),
        )
        assertEquals(
            "↑↓ Select  ·  Enter Paste  ·  Type to search",
            searchShelfCommandHint(isMacos = false, isWindows = true),
        )
        assertEquals(
            "↑↓ Select  ·  Enter Paste  ·  Type to search",
            searchShelfCommandHint(isMacos = false, isWindows = false),
        )
    }

    @Test
    fun `persistent readiness and input mode badges are suppressed`() {
        assertNull(searchFieldStatusKey(PasteSearchState.READY))
        assertNull(searchFieldStatusKey(PasteSearchState.SEARCHING))
        assertNull(searchFieldStatusKey(PasteSearchState.LOADING_MORE))
        assertEquals("search_status_error", searchFieldStatusKey(PasteSearchState.ERROR))
    }

    @Test
    fun `d9r2 runtime ids remain platform explicit`() {
        assertEquals("nemessix.shelf.query.macos", shelfRuntimeTag("query", "macos"))
        assertEquals("nemessix.shelf.filters.windows", shelfRuntimeTag("filters", "windows"))
        assertEquals("nemessix.shelf.card.linux-generic", shelfRuntimeTag("card", "linux-generic"))
    }

    private fun assertTransitionDoesNotOverflow(
        before: Dp,
        after: Dp,
    ) {
        assertTrue(searchShelfMinimumRequiredWidth(searchShelfCommandLayout(before)) <= before)
        assertTrue(searchShelfMinimumRequiredWidth(searchShelfCommandLayout(after)) <= after)
    }
}

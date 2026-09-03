package com.crosspaste.ui.search.side

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.crosspaste.ui.model.PasteSearchState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchShelfCommandGeometryTest {

    @Test
    fun `direction A command bar uses calm responsive disclosure`() {
        val compact = searchShelfCommandLayout(900.dp)
        val regular = searchShelfCommandLayout(1280.dp)
        val wide = searchShelfCommandLayout(1440.dp)
        val extraWide = searchShelfCommandLayout(1800.dp)

        assertEquals(SearchShelfCommandWidthClass.COMPACT, compact.widthClass)
        assertFalse(compact.showDestination)
        assertFalse(compact.showHint)

        assertEquals(SearchShelfCommandWidthClass.REGULAR, regular.widthClass)
        assertTrue(regular.showDestination)
        assertFalse(regular.showHint)

        assertEquals(SearchShelfCommandWidthClass.WIDE, wide.widthClass)
        assertTrue(wide.showDestination)
        assertTrue(wide.showHint)
        assertEquals(wide, extraWide)
    }

    @Test
    fun `900 through 1800 widths always reserve a non-overlapping search field`() {
        listOf(900.dp, 1280.dp, 1440.dp, 1800.dp).forEach { width ->
            val layout = searchShelfCommandLayout(width)

            assertTrue(
                searchShelfMinimumRequiredWidth(layout) <= width,
                "${layout.widthClass} minimum ${searchShelfMinimumRequiredWidth(layout)} exceeds $width",
            )
            assertTrue(layout.searchMinWidth >= 320.dp)
            assertTrue(layout.searchMaxWidth <= 680.dp)
            assertTrue(layout.searchMinWidth <= layout.searchMaxWidth)
        }
    }

    @Test
    fun `breakpoints consume spare width before disclosing secondary context`() {
        assertTransitionDoesNotOverflow(1199.dp, 1200.dp)
        assertTransitionDoesNotOverflow(1439.dp, 1440.dp)

        assertEquals(660.dp, searchShelfMinimumRequiredWidth(searchShelfCommandLayout(900.dp)))
        assertEquals(880.dp, searchShelfMinimumRequiredWidth(searchShelfCommandLayout(1280.dp)))
        assertEquals(1184.dp, searchShelfMinimumRequiredWidth(searchShelfCommandLayout(1440.dp)))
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

    private fun assertTransitionDoesNotOverflow(
        before: Dp,
        after: Dp,
    ) {
        assertTrue(searchShelfMinimumRequiredWidth(searchShelfCommandLayout(before)) <= before)
        assertTrue(searchShelfMinimumRequiredWidth(searchShelfCommandLayout(after)) <= after)
    }
}

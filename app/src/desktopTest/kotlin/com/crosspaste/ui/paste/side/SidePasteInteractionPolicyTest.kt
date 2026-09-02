package com.crosspaste.ui.paste.side

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import com.crosspaste.paste.PasteCollection
import com.crosspaste.paste.PasteData
import com.crosspaste.paste.PasteType
import com.crosspaste.ui.model.PasteSearchState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SidePasteInteractionPolicyTest {

    private fun pasteData(id: Long) =
        PasteData(
            id = id,
            appInstanceId = "test-instance",
            pasteCollection = PasteCollection(emptyList()),
            pasteType = PasteType.TEXT_TYPE.type,
            size = 1,
            hash = "hash-$id",
        )

    @Test
    fun `enter bubbles to shelf so it can paste the complete selection`() {
        assertFalse(shouldSelectSidePasteItem(KeyEventType.KeyDown, Key.Enter))
        assertTrue(shouldSelectSidePasteItem(KeyEventType.KeyDown, Key.Spacebar))
        assertFalse(shouldSelectSidePasteItem(KeyEventType.KeyUp, Key.Spacebar))
    }

    @Test
    fun `only pagination keeps cached results mounted and actionable`() {
        assertFalse(shouldShowPasteList(PasteSearchState.SEARCHING, resultCount = 50))
        assertTrue(shouldShowPasteList(PasteSearchState.LOADING_MORE, resultCount = 50))
        assertTrue(shouldShowPasteList(PasteSearchState.READY, resultCount = 50))
        assertFalse(shouldShowPasteList(PasteSearchState.SEARCHING, resultCount = 0))
        assertFalse(shouldShowPasteList(PasteSearchState.LOADING_MORE, resultCount = 0))
        assertFalse(shouldShowPasteList(PasteSearchState.ERROR, resultCount = 50))
    }

    @Test
    fun `double tap cannot activate a stale replacement result`() {
        assertFalse(
            canActivateSidePasteItem(PasteSearchState.SEARCHING, false, renderedPasteId = 1, currentPasteId = 1),
        )
        assertFalse(
            canActivateSidePasteItem(PasteSearchState.ERROR, false, renderedPasteId = 1, currentPasteId = 1),
        )
        assertTrue(
            canActivateSidePasteItem(PasteSearchState.LOADING_MORE, false, renderedPasteId = 1, currentPasteId = 1),
        )
        assertTrue(
            canActivateSidePasteItem(PasteSearchState.READY, false, renderedPasteId = 1, currentPasteId = 1),
        )
        assertFalse(
            canActivateSidePasteItem(PasteSearchState.READY, true, renderedPasteId = 1, currentPasteId = 1),
        )
        assertFalse(
            canActivateSidePasteItem(PasteSearchState.READY, false, renderedPasteId = 1, currentPasteId = 2),
        )
        assertFalse(
            canActivateSidePasteItem(PasteSearchState.READY, false, renderedPasteId = 1, currentPasteId = null),
        )
    }

    @Test
    fun `focus target identity changes when an item is prepended or removed`() {
        val first = pasteData(1)
        val second = pasteData(2)
        val prepended = pasteData(3)

        assertEquals(1L, selectedFocusPasteId(listOf(first, second), listOf(0)))
        assertEquals(3L, selectedFocusPasteId(listOf(prepended, first, second), listOf(0)))
        assertEquals(2L, selectedFocusPasteId(listOf(second), listOf(0)))
        assertNull(selectedFocusPasteId(emptyList(), listOf(0)))
        assertEquals(20, activeSelectedIndex(listOf(1, 20)))
    }

    @Test
    fun `reduced motion removes scrollbar hover animation`() {
        assertEquals(0, searchShelfHoverDurationMillis(reducedMotion = true))
        assertEquals(300, searchShelfHoverDurationMillis(reducedMotion = false))
    }
}

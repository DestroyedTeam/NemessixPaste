package com.crosspaste.ui.search.side

import androidx.compose.ui.input.key.KeyEventType
import com.crosspaste.ui.model.PasteSearchState
import java.awt.event.KeyEvent.VK_1
import java.awt.event.KeyEvent.VK_9
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SideSearchWindowKeyPolicyTest {

    @Test
    fun `ctrl number resolves quick paste index before focused child consumes event`() {
        assertEquals(
            0,
            quickPasteIndex(KeyEventType.KeyDown, VK_1, isCtrlPressed = true, searchResultSize = 9),
        )
        assertEquals(
            8,
            quickPasteIndex(KeyEventType.KeyDown, VK_9, isCtrlPressed = true, searchResultSize = 9),
        )
    }

    @Test
    fun `quick paste rejects key up missing ctrl and result indexes outside bounds`() {
        assertNull(
            quickPasteIndex(KeyEventType.KeyUp, VK_1, isCtrlPressed = true, searchResultSize = 9),
        )
        assertNull(
            quickPasteIndex(KeyEventType.KeyDown, VK_1, isCtrlPressed = false, searchResultSize = 9),
        )
        assertNull(
            quickPasteIndex(KeyEventType.KeyDown, VK_9, isCtrlPressed = true, searchResultSize = 8),
        )
    }

    @Test
    fun `replacement search gates stale paste actions while pagination keeps them enabled`() {
        assertFalse(canPasteSearchResults(PasteSearchState.SEARCHING, resultCount = 9))
        assertFalse(canPasteSearchResults(PasteSearchState.ERROR, resultCount = 9))
        assertTrue(canPasteSearchResults(PasteSearchState.LOADING_MORE, resultCount = 9))
        assertTrue(canPasteSearchResults(PasteSearchState.READY, resultCount = 9))
        assertFalse(canPasteSearchResults(PasteSearchState.READY, resultCount = 0))

        assertNull(
            quickPasteIndex(
                eventType = KeyEventType.KeyDown,
                nativeKeyCode = VK_1,
                isCtrlPressed = true,
                searchResultSize = 9,
                pasteActionsEnabled = false,
            ),
        )
        assertEquals(
            0,
            quickPasteIndex(
                eventType = KeyEventType.KeyDown,
                nativeKeyCode = VK_1,
                isCtrlPressed = true,
                searchResultSize = 9,
                pasteActionsEnabled = true,
            ),
        )
    }

    @Test
    fun `reduced status is used only for a ready non-empty shelf`() {
        assertEquals(
            "search_status_reduced",
            searchStatusKey(PasteSearchState.READY, false, false, true),
        )
        assertEquals(
            "search_status_reduced",
            searchStatusKey(PasteSearchState.READY, false, true, true),
        )
        assertEquals(
            "search_status_empty",
            searchStatusKey(PasteSearchState.READY, true, false, true),
        )
        assertEquals(
            "search_status_searching",
            searchStatusKey(PasteSearchState.SEARCHING, false, false, true),
        )
        assertEquals(
            "search_status_error",
            searchStatusKey(PasteSearchState.ERROR, false, false, true),
        )
    }
}

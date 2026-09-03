package com.crosspaste.ui.search.side

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import com.crosspaste.ui.model.FocusedElement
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
    fun `primary modifier plus number resolves quick paste before focused child consumes event`() {
        assertEquals(
            0,
            quickPasteIndex(KeyEventType.KeyDown, VK_1, isPrimaryModifierPressed = true, searchResultSize = 9),
        )
        assertEquals(
            8,
            quickPasteIndex(KeyEventType.KeyDown, VK_9, isPrimaryModifierPressed = true, searchResultSize = 9),
        )
    }

    @Test
    fun `quick paste rejects key up missing modifier and result indexes outside bounds`() {
        assertNull(
            quickPasteIndex(KeyEventType.KeyUp, VK_1, isPrimaryModifierPressed = true, searchResultSize = 9),
        )
        assertNull(
            quickPasteIndex(KeyEventType.KeyDown, VK_1, isPrimaryModifierPressed = false, searchResultSize = 9),
        )
        assertNull(
            quickPasteIndex(KeyEventType.KeyDown, VK_9, isPrimaryModifierPressed = true, searchResultSize = 8),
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
                isPrimaryModifierPressed = true,
                searchResultSize = 9,
                pasteActionsEnabled = false,
            ),
        )
        assertEquals(
            0,
            quickPasteIndex(
                eventType = KeyEventType.KeyDown,
                nativeKeyCode = VK_1,
                isPrimaryModifierPressed = true,
                searchResultSize = 9,
                pasteActionsEnabled = true,
            ),
        )
    }

    @Test
    fun `primary modifier follows the host platform`() {
        assertTrue(
            isPlatformPrimaryModifierPressed(isMacos = true, isCtrlPressed = false, isMetaPressed = true),
        )
        assertFalse(
            isPlatformPrimaryModifierPressed(isMacos = true, isCtrlPressed = true, isMetaPressed = false),
        )
        assertTrue(
            isPlatformPrimaryModifierPressed(isMacos = false, isCtrlPressed = true, isMetaPressed = false),
        )
        assertFalse(
            isPlatformPrimaryModifierPressed(isMacos = false, isCtrlPressed = false, isMetaPressed = true),
        )
    }

    @Test
    fun `first up and down press navigate the existing history selection`() {
        assertEquals(
            SideWindowKeyAction.SELECT_PREVIOUS,
            sideWindowKeyAction(KeyEventType.KeyDown, Key.DirectionUp, false),
        )
        assertEquals(
            SideWindowKeyAction.SELECT_NEXT,
            sideWindowKeyAction(KeyEventType.KeyDown, Key.DirectionDown, false),
        )
    }

    @Test
    fun `horizontal arrows and platform navigation aliases use the same selection policy`() {
        assertEquals(
            SideWindowKeyAction.SELECT_PREVIOUS,
            sideWindowKeyAction(KeyEventType.KeyDown, Key.DirectionLeft, false),
        )
        assertEquals(
            SideWindowKeyAction.SELECT_NEXT,
            sideWindowKeyAction(KeyEventType.KeyDown, Key.DirectionRight, false),
        )
        assertEquals(
            SideWindowKeyAction.SELECT_PREVIOUS,
            sideWindowKeyAction(KeyEventType.KeyDown, Key.P, true),
        )
        assertEquals(
            SideWindowKeyAction.SELECT_NEXT,
            sideWindowKeyAction(KeyEventType.KeyDown, Key.N, true),
        )
        assertNull(
            sideWindowKeyAction(
                KeyEventType.KeyDown,
                Key.DirectionLeft,
                false,
                interactionMode = SearchShelfInteractionMode.SEARCH_INPUT,
            ),
        )
        assertNull(
            sideWindowKeyAction(
                KeyEventType.KeyDown,
                Key.DirectionRight,
                false,
                interactionMode = SearchShelfInteractionMode.SEARCH_INPUT,
            ),
        )
    }

    @Test
    fun `typing remains available to the search field`() {
        assertNull(sideWindowKeyAction(KeyEventType.KeyDown, Key.A, false))
        assertNull(sideWindowKeyAction(KeyEventType.KeyDown, Key.N, false))
        assertNull(sideWindowKeyAction(KeyEventType.KeyUp, Key.DirectionDown, false))
    }

    @Test
    fun `command and nested editor focus retain their own keyboard semantics`() {
        listOf(FocusedElement.COMMAND, FocusedElement.INLINE_EDITOR).forEach { focusedElement ->
            listOf(
                Key.Enter,
                Key.Escape,
                Key.DirectionUp,
                Key.DirectionDown,
                Key.DirectionLeft,
                Key.DirectionRight,
                Key.N,
                Key.P,
            ).forEach { key ->
                assertNull(
                    sideWindowKeyAction(
                        eventType = KeyEventType.KeyDown,
                        key = key,
                        isPrimaryModifierPressed = true,
                        focusedElement = focusedElement,
                    ),
                )
            }
        }
    }

    @Test
    fun `escape and enter keep direct shelf actions`() {
        assertEquals(
            SideWindowKeyAction.DISMISS,
            sideWindowKeyAction(KeyEventType.KeyDown, Key.Escape, false),
        )
        assertEquals(
            SideWindowKeyAction.PASTE_SELECTION,
            sideWindowKeyAction(KeyEventType.KeyDown, Key.Enter, false),
        )
    }

    @Test
    fun `only actionable search failures add status chrome`() {
        assertNull(searchFieldStatusKey(PasteSearchState.READY))
        assertNull(searchFieldStatusKey(PasteSearchState.SEARCHING))
        assertNull(searchFieldStatusKey(PasteSearchState.LOADING_MORE))
        assertEquals("search_status_error", searchFieldStatusKey(PasteSearchState.ERROR))
    }
}

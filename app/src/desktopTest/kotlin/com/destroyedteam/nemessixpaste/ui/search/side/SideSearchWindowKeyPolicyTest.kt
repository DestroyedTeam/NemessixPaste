package com.destroyedteam.nemessixpaste.ui.search.side

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.ui.SearchFocusLossStartupGate
import com.destroyedteam.nemessixpaste.ui.SearchNavigationReplayQueue
import com.destroyedteam.nemessixpaste.ui.model.FocusedElement
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchState
import com.destroyedteam.nemessixpaste.ui.model.SearchRequestFingerprint
import com.destroyedteam.nemessixpaste.ui.reserveMacSearchFocusGeneration
import com.destroyedteam.nemessixpaste.ui.shouldFinishDeferredSearchFocusLoss
import com.destroyedteam.nemessixpaste.ui.shouldRequestPasteListFocusOnNavigation
import java.awt.event.KeyEvent.KEY_LOCATION_NUMPAD
import java.awt.event.KeyEvent.KEY_LOCATION_STANDARD
import java.awt.event.KeyEvent.KEY_LOCATION_UNKNOWN
import java.awt.event.KeyEvent.VK_1
import java.awt.event.KeyEvent.VK_9
import java.awt.event.KeyEvent.VK_ENTER
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SideSearchWindowKeyPolicyTest {

    @Test
    fun `Windows content focus catchup requires the current focused recall session`() {
        assertTrue(
            shouldRestoreWindowsRecallContentFocus(
                true,
                true,
                SearchShelfInteractionMode.RECALL,
                FocusedElement.PASTE_LIST,
            ),
        )
        assertFalse(
            shouldRestoreWindowsRecallContentFocus(
                false,
                true,
                SearchShelfInteractionMode.RECALL,
                FocusedElement.PASTE_LIST,
            ),
        )
        assertFalse(
            shouldRestoreWindowsRecallContentFocus(
                true,
                false,
                SearchShelfInteractionMode.RECALL,
                FocusedElement.PASTE_LIST,
            ),
        )
        assertFalse(
            shouldRestoreWindowsRecallContentFocus(
                true,
                true,
                SearchShelfInteractionMode.SEARCH_INPUT,
                FocusedElement.PASTE_LIST,
            ),
        )
    }

    @Test
    fun `Windows delayed focus never steals from an explicitly chosen control`() {
        for (element in listOf(FocusedElement.SEARCH_INPUT, FocusedElement.COMMAND, FocusedElement.INLINE_EDITOR)) {
            assertFalse(
                shouldRestoreWindowsRecallContentFocus(
                    true,
                    true,
                    SearchShelfInteractionMode.RECALL,
                    element,
                ),
            )
        }
    }

    @Test
    fun `explicit find shortcut enters search from real recall focus`() {
        assertEquals(
            SideWindowKeyAction.FOCUS_SEARCH,
            sideWindowKeyAction(
                KeyEventType.KeyDown,
                Key.F,
                true,
                SearchShelfInteractionMode.RECALL,
                FocusedElement.PASTE_LIST,
            ),
        )
        assertEquals(
            SideWindowKeyAction.SELECT_NEXT,
            sideWindowKeyAction(
                KeyEventType.KeyDown,
                Key.DirectionDown,
                false,
                SearchShelfInteractionMode.RECALL,
                FocusedElement.PASTE_LIST,
            ),
        )
    }

    @Test
    fun `preview session cannot allocate native mac focus ordering`() {
        val state = SearchShelfSessionState()
        var allocations = 0
        val previewSession = state.reserveSession(interactive = false)

        assertEquals(0L, previewSession)
        assertEquals(
            0L,
            reserveMacSearchFocusGeneration(isMac = true, openSessionId = previewSession) {
                allocations += 1
                99L
            },
        )
        assertEquals(0, allocations, "PREVIEW must not call the native focus generation source")
    }

    @Test
    fun `new recall ignores focus loss while prior AppKit restore is still finishing`() {
        val gate = SearchFocusLossStartupGate()
        val firstSession = 41L
        val secondSession = 42L

        gate.arm(firstSession)
        assertTrue(gate.deferPassiveLoss(firstSession))
        gate.arm(secondSession)

        assertFalse(gate.disarm(firstSession), "old effect disposal must not disarm the new recall")
        assertFalse(
            gate.disarmAndConsumePassiveLoss(firstSession),
            "old deferred loss must not transfer responsibility from the new recall",
        )
        assertTrue(gate.isArmed(secondSession), "lostFocus during B startup must not hide B")
        assertTrue(gate.disarm(secondSession))
        assertFalse(gate.isArmed(secondSession))
    }

    @Test
    fun `real focus loss during startup is consumed and hides only when owner remains unfocused`() {
        val gate = SearchFocusLossStartupGate()
        val session = 51L
        val generation = 501L

        gate.arm(session)
        assertTrue(gate.deferPassiveLoss(session))
        assertTrue(gate.disarmAndConsumePassiveLoss(session))
        assertTrue(
            shouldFinishDeferredSearchFocusLoss(
                expectedSessionId = session,
                currentSessionId = session,
                expectedGeneration = generation,
                activeGeneration = generation,
                isWindowVisible = true,
                isWindowFocused = false,
            ),
        )
        assertFalse(
            shouldFinishDeferredSearchFocusLoss(
                expectedSessionId = session,
                currentSessionId = session,
                expectedGeneration = generation,
                activeGeneration = generation,
                isWindowVisible = true,
                isWindowFocused = true,
            ),
            "a transient startup loss that regained focus must not hide the shelf",
        )
    }

    @Test
    fun `deferred focus loss from old session cannot hide a newer recall`() {
        assertFalse(
            shouldFinishDeferredSearchFocusLoss(
                expectedSessionId = 61L,
                currentSessionId = 62L,
                expectedGeneration = 601L,
                activeGeneration = 602L,
                isWindowVisible = true,
                isWindowFocused = false,
            ),
        )
    }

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
    fun `only focused plain key down arms search input`() {
        assertTrue(searchInputIntent())
        assertTrue(searchInputIntent(key = Key.Backspace))
        assertFalse(searchInputIntent(isWindowFocused = false))
        assertFalse(searchInputIntent(eventType = KeyEventType.KeyUp))
        assertFalse(searchInputIntent(key = Key.ShiftLeft))
        assertFalse(searchInputIntent(focusedElement = FocusedElement.PASTE_LIST))
    }

    @Test
    fun `plain paste arms search but opener and non-platform chords do not`() {
        assertTrue(searchInputIntent(key = Key.V, isMacos = true, isMetaPressed = true))
        assertTrue(searchInputIntent(key = Key.V, isMacos = false, isCtrlPressed = true))

        assertFalse(
            searchInputIntent(
                key = Key.V,
                isMacos = true,
                isMetaPressed = true,
                isShiftPressed = true,
            ),
        )
        assertFalse(searchInputIntent(key = Key.V, isMacos = true, isCtrlPressed = true))
        assertFalse(searchInputIntent(key = Key.V, isMacos = false, isMetaPressed = true))
        assertFalse(searchInputIntent(key = Key.V, isMacos = false, isCtrlPressed = true, isAltPressed = true))
    }

    @Test
    fun `session gate rejects stale unfocused and wrong-focus changes`() {
        val state = SearchShelfSessionState()
        val session = state.reserveSession(interactive = true)

        // A reservation from a composition that is later abandoned must not replace/disarm the
        // committed session. Only SideEffect calls commitSession after a successful composition.
        assertFalse(state.isCurrent(session))
        state.commitSession(session)

        assertFalse(state.shouldAcceptInputChange(session, true, FocusedElement.SEARCH_INPUT))
        assertTrue(state.arm(session))
        assertTrue(state.shouldAcceptInputChange(session, true, FocusedElement.SEARCH_INPUT))
        assertFalse(state.shouldAcceptInputChange(session, false, FocusedElement.SEARCH_INPUT))
        assertFalse(state.shouldAcceptInputChange(session, true, FocusedElement.PASTE_LIST))

        val abandonedSession = state.reserveSession(interactive = true)
        assertTrue(state.isCurrent(session))
        assertTrue(state.shouldAcceptInputChange(session, true, FocusedElement.SEARCH_INPUT))
        assertFalse(state.isCurrent(abandonedSession))

        val nextSession = state.reserveSession(interactive = true)
        state.commitSession(nextSession)
        assertFalse(state.shouldAcceptInputChange(session, true, FocusedElement.SEARCH_INPUT))
        assertFalse(state.shouldAcceptInputChange(nextSession, true, FocusedElement.SEARCH_INPUT))
    }

    @Test
    fun `pointer press arms interactive shelf but not preview`() {
        assertTrue(shouldStartSearchInputFromPointer(isPreview = false))
        assertFalse(shouldStartSearchInputFromPointer(isPreview = true))
    }

    @Test
    fun `replacement navigation queue is bounded ordered and request isolated`() {
        val firstRequest = fingerprint("b")
        val nextRequest = fingerprint("ba")
        val queue = SearchNavigationReplayQueue(capacity = 2)

        assertNull(
            queue.onNavigation(
                1,
                firstRequest,
                resolvedFingerprint = null,
                PasteSearchState.SEARCHING,
                SearchNavigationDirection.NEXT,
            ),
        )
        queue.onNavigation(
            1,
            firstRequest,
            resolvedFingerprint = null,
            PasteSearchState.SEARCHING,
            SearchNavigationDirection.PREVIOUS,
        )
        queue.onNavigation(
            1,
            firstRequest,
            resolvedFingerprint = null,
            PasteSearchState.SEARCHING,
            SearchNavigationDirection.NEXT,
        )
        assertEquals(
            listOf(SearchNavigationDirection.PREVIOUS, SearchNavigationDirection.NEXT),
            queue
                .onReady(
                    1,
                    firstRequest,
                    resolvedFingerprint = firstRequest,
                    PasteSearchState.READY,
                )?.directions,
        )

        queue.onNavigation(1, firstRequest, null, PasteSearchState.SEARCHING, SearchNavigationDirection.NEXT)
        queue.isolate(1, nextRequest)
        assertEquals(0, queue.pendingCount())
        queue.onNavigation(1, nextRequest, null, PasteSearchState.SEARCHING, SearchNavigationDirection.NEXT)
        queue.isolate(2, nextRequest)
        assertEquals(0, queue.pendingCount())
    }

    @Test
    fun `ready navigation drains queued directions before the current key exactly once`() {
        val request = fingerprint("ready-race")
        val queue = SearchNavigationReplayQueue()

        assertNull(
            queue.onNavigation(
                sessionId = 1,
                requestedFingerprint = request,
                resolvedFingerprint = null,
                searchState = PasteSearchState.SEARCHING,
                direction = SearchNavigationDirection.NEXT,
            ),
        )

        // READY can become visible to the key handler before the Compose effect that normally
        // replays the queued key. The next key must atomically drain the old key and append itself.
        assertEquals(
            com.destroyedteam.nemessixpaste.ui.SearchNavigationReplay(
                resetToTop = true,
                directions =
                    listOf(
                        SearchNavigationDirection.NEXT,
                        SearchNavigationDirection.NEXT,
                    ),
            ),
            queue.onNavigation(
                sessionId = 1,
                requestedFingerprint = request,
                resolvedFingerprint = request,
                searchState = PasteSearchState.READY,
                direction = SearchNavigationDirection.NEXT,
            ),
        )
        assertNull(
            queue.onReady(
                sessionId = 1,
                requestedFingerprint = request,
                resolvedFingerprint = request,
                searchState = PasteSearchState.READY,
            ),
        )
    }

    @Test
    fun `first live key owns reset when it isolates request before compose effect`() {
        val previousRequest = fingerprint("old")
        val liveRequest = fingerprint("new")
        val queue = SearchNavigationReplayQueue()
        queue.isolate(sessionId = 1, fingerprint = previousRequest)

        val replay =
            queue.onNavigation(
                sessionId = 1,
                requestedFingerprint = liveRequest,
                resolvedFingerprint = liveRequest,
                searchState = PasteSearchState.READY,
                direction = SearchNavigationDirection.NEXT,
            )

        assertEquals(true, replay?.resetToTop)
        assertEquals(listOf(SearchNavigationDirection.NEXT), replay?.directions)
        // The request effect arrives later. Because the key already established the scope, it
        // must not perform a second reset that would erase the move from index zero to index one.
        assertFalse(queue.isolate(sessionId = 1, fingerprint = liveRequest))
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
    fun `standard keypad and unknown location Enter paste once on key down`() {
        for (location in listOf(KEY_LOCATION_STANDARD, KEY_LOCATION_NUMPAD, KEY_LOCATION_UNKNOWN)) {
            val key = Key(VK_ENTER, location)
            assertEquals(SideWindowKeyAction.PASTE_SELECTION, sideWindowKeyAction(KeyEventType.KeyDown, key, false))
            assertNull(sideWindowKeyAction(KeyEventType.KeyUp, key, false))
            assertNull(
                sideWindowKeyAction(KeyEventType.KeyDown, key, false, focusedElement = FocusedElement.INLINE_EDITOR),
            )
        }
        // Raw macOS virtual key 76 is AWT VK_L, not the AWT Enter code.
        assertNull(sideWindowKeyAction(KeyEventType.KeyDown, Key.L, false))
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

    @Test
    fun `navigation does not re-emit paste list focus event when already focused in paste list`() {
        assertFalse(
            shouldRequestPasteListFocusOnNavigation(
                currentFocusedElement = FocusedElement.PASTE_LIST,
                hasDirections = true,
            ),
        )
        assertFalse(
            shouldRequestPasteListFocusOnNavigation(
                currentFocusedElement = FocusedElement.SEARCH_INPUT,
                hasDirections = false,
            ),
        )
        assertTrue(
            shouldRequestPasteListFocusOnNavigation(
                currentFocusedElement = FocusedElement.SEARCH_INPUT,
                hasDirections = true,
            ),
        )
        assertTrue(
            shouldRequestPasteListFocusOnNavigation(
                currentFocusedElement = FocusedElement.COMMAND,
                hasDirections = true,
            ),
        )
    }

    @Test
    fun `outer recall container only takes fallback focus when list is empty or selected card is off-screen`() {
        val items =
            listOf(10L, 20L, 30L).map { id ->
                PasteData(
                    id = id,
                    appInstanceId = "test",
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.TEXT_TYPE.type,
                    size = 1,
                    hash = "hash-$id",
                )
            }

        // Empty list -> outer container must keep focus so Escape/shortcuts still work.
        assertTrue(shouldFocusRecallContainerFallback(emptyList(), listOf(0), emptySet()))
        // Selected card #0 (id=10) is composed & visible -> do NOT yank focus to outer Box.
        assertFalse(shouldFocusRecallContainerFallback(items, listOf(0), setOf(10L, 20L)))
        // Selected card #2 (id=30) was scrolled off-screen -> outer Box takes fallback focus.
        assertTrue(shouldFocusRecallContainerFallback(items, listOf(2), setOf(10L, 20L)))
    }

    private fun searchInputIntent(
        eventType: KeyEventType = KeyEventType.KeyDown,
        key: Key = Key.B,
        isMacos: Boolean = true,
        isCtrlPressed: Boolean = false,
        isMetaPressed: Boolean = false,
        isShiftPressed: Boolean = false,
        isAltPressed: Boolean = false,
        isWindowFocused: Boolean = true,
        focusedElement: FocusedElement = FocusedElement.SEARCH_INPUT,
    ): Boolean =
        shouldStartSearchInput(
            eventType = eventType,
            key = key,
            isMacos = isMacos,
            isCtrlPressed = isCtrlPressed,
            isMetaPressed = isMetaPressed,
            isShiftPressed = isShiftPressed,
            isAltPressed = isAltPressed,
            isWindowFocused = isWindowFocused,
            focusedElement = focusedElement,
        )

    private fun fingerprint(input: String): SearchRequestFingerprint =
        SearchRequestFingerprint(
            rawInput = input,
            pasteTypeList = emptyList(),
            sort = true,
            tag = null,
        )
}

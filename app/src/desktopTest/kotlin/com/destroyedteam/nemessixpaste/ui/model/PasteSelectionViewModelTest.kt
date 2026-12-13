package com.destroyedteam.nemessixpaste.ui.model

import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteTag
import com.destroyedteam.nemessixpaste.paste.PasteboardCommit
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame

@OptIn(ExperimentalCoroutinesApi::class)
class PasteSelectionViewModelTest {

    private val testDispatcher = UnconfinedTestDispatcher()

    private val resultsFlow = MutableStateFlow<List<PasteData>>(listOf())

    private val searchViewModel =
        object : PasteSearchViewModel() {
            override val convertTerm: (String) -> List<String> = { listOf() }
            override val tagList: StateFlow<List<PasteTag>> = MutableStateFlow(listOf())
            override val searchResults: StateFlow<List<PasteData>> = resultsFlow

            override fun retrySearch() = Unit
        }

    private val appWindowManager = mockk<DesktopAppWindowManager>(relaxed = true)
    private val pasteboardService = mockk<PasteboardService>(relaxed = true)

    private fun createVm(): PasteSelectionViewModel =
        PasteSelectionViewModel(appWindowManager, pasteboardService, searchViewModel)

    private fun createMockResults(count: Int): List<PasteData> =
        (0 until count).map { mockk<PasteData>(relaxed = true) }

    /**
     * Helper keeps the tests agnostic to whether the state is collected by Compose.
     */
    private suspend fun PasteSelectionViewModel.awaitSelectedIndexes(): List<Int> = selectedIndexes.first()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `selection freezes before dispatch and late completion does not reset newer selection`() =
        runTest {
            resultsFlow.value = createMockResults(3)
            val vm = createVm()
            vm.clickSelectedIndex(1)
            val selected = resultsFlow.value[1]
            var prepared = true
            every { appWindowManager.createSearchPasteAction(1, any()) } answers {
                val prepare = secondArg<suspend (Int, PasteboardCommit) -> Boolean>()
                suspend {
                    prepared = prepare(0, PasteboardCommit.IMMEDIATE)
                    Unit
                }
            }
            coEvery { pasteboardService.tryWritePasteboard(selected, true, any(), true, any()) } returns
                Result.success(null)
            val action = vm.createPasteAction()
            verify(exactly = 1) { appWindowManager.createSearchPasteAction(1, any()) }
            vm.clickSelectedIndex(2)
            action()
            assertFalse(prepared)
            assertEquals(listOf(2), vm.awaitSelectedIndexes())
        }

    @Test
    fun `recall starts with real list focus instead of requiring a first down key`() {
        val vm = createVm()
        assertEquals(FocusedElement.PASTE_LIST, vm.focusedElement.value)
    }

    @Test
    fun `setFocusedElement changes focused element`() {
        val vm = createVm()
        vm.setFocusedElement(FocusedElement.COMMAND)
        assertEquals(FocusedElement.COMMAND, vm.focusedElement.value)
    }

    @Test
    fun `focus requests update mode before asynchronous focus delivery`() {
        val vm = createVm()

        vm.requestPasteListFocus()
        assertEquals(FocusedElement.PASTE_LIST, vm.focusedElement.value)

        vm.requestSearchInputFocus()
        assertEquals(FocusedElement.SEARCH_INPUT, vm.focusedElement.value)
    }

    @Test
    fun `inline editor completion restores recall focus only while editor still owns it`() {
        val vm = createVm()

        vm.setFocusedElement(FocusedElement.INLINE_EDITOR)
        vm.restorePasteListFocusAfterInlineEditor()
        assertEquals(FocusedElement.PASTE_LIST, vm.focusedElement.value)

        vm.setFocusedElement(FocusedElement.INLINE_EDITOR)
        vm.setFocusedElement(FocusedElement.COMMAND)
        vm.restorePasteListFocusAfterInlineEditor()
        assertEquals(FocusedElement.COMMAND, vm.focusedElement.value)
    }

    @Test
    fun `first available history item is selected immediately`() =
        runTest {
            resultsFlow.value = createMockResults(3)
            val vm = createVm()
            assertEquals(listOf(0), vm.awaitSelectedIndexes())
        }

    @Test
    fun `selectPrev decrements selection index`() =
        runTest {
            resultsFlow.value = createMockResults(5)
            val vm = createVm()
            advanceUntilIdle()

            // Start at 0, go to index 3 via click, then prev
            vm.clickSelectedIndex(3)
            vm.selectPrev()
            advanceUntilIdle()

            assertEquals(listOf(2), vm.awaitSelectedIndexes())
        }

    @Test
    fun `selectPrev does not go below 0`() =
        runTest {
            resultsFlow.value = createMockResults(5)
            val vm = createVm()
            advanceUntilIdle()

            vm.selectPrev()
            advanceUntilIdle()

            assertEquals(listOf(0), vm.awaitSelectedIndexes())
        }

    @Test
    fun `selectNext increments selection index`() =
        runTest {
            resultsFlow.value = createMockResults(5)
            val vm = createVm()
            advanceUntilIdle()

            vm.selectNext()
            advanceUntilIdle()

            assertEquals(listOf(1), vm.awaitSelectedIndexes())
        }

    @Test
    fun `selectNext does not exceed result size`() =
        runTest {
            resultsFlow.value = createMockResults(3)
            val vm = createVm()
            advanceUntilIdle()

            vm.clickSelectedIndex(2)
            vm.selectNext()
            advanceUntilIdle()

            assertEquals(listOf(2), vm.awaitSelectedIndexes())
        }

    @Test
    fun `selectNext with empty results does nothing`() =
        runTest {
            resultsFlow.value = listOf()
            val vm = createVm()
            advanceUntilIdle()

            vm.selectNext()
            advanceUntilIdle()

            // No phantom selection is exposed while there is nothing to paste.
            assertEquals(emptyList(), vm.awaitSelectedIndexes())
        }

    @Test
    fun `clickSelectedIndex without shift replaces selection`() =
        runTest {
            resultsFlow.value = createMockResults(5)
            val vm = createVm()
            advanceUntilIdle()

            vm.clickSelectedIndex(3)
            advanceUntilIdle()

            assertEquals(listOf(3), vm.awaitSelectedIndexes())
        }

    @Test
    fun `clickSelectedIndex with shift adds to selection`() =
        runTest {
            resultsFlow.value = createMockResults(5)
            val vm = createVm()
            advanceUntilIdle()

            vm.clickSelectedIndex(1)
            vm.clickSelectedIndex(3, isShiftPressed = true)
            advanceUntilIdle()

            assertEquals(listOf(1, 3), vm.awaitSelectedIndexes())
        }

    @Test
    fun `clickSelectedIndex with shift removes already selected index`() =
        runTest {
            resultsFlow.value = createMockResults(5)
            val vm = createVm()
            advanceUntilIdle()

            vm.clickSelectedIndex(1)
            vm.clickSelectedIndex(3, isShiftPressed = true)
            // Now [1, 3] are selected. Remove 1 with shift.
            vm.clickSelectedIndex(1, isShiftPressed = true)
            advanceUntilIdle()

            assertEquals(listOf(3), vm.awaitSelectedIndexes())
        }

    @Test
    fun `shift-click on last selected item does not remove it`() =
        runTest {
            resultsFlow.value = createMockResults(5)
            val vm = createVm()
            advanceUntilIdle()

            vm.clickSelectedIndex(2)
            // Try to remove the only selected item
            vm.clickSelectedIndex(2, isShiftPressed = true)
            advanceUntilIdle()

            // Should keep at least one item selected
            assertEquals(listOf(2), vm.awaitSelectedIndexes())
        }

    @Test
    fun `initSelectIndex resets to 0`() =
        runTest {
            resultsFlow.value = createMockResults(5)
            val vm = createVm()
            advanceUntilIdle()

            vm.clickSelectedIndex(3)
            vm.initSelectIndex()
            advanceUntilIdle()

            assertEquals(listOf(0), vm.awaitSelectedIndexes())
        }

    @Test
    fun `selectPrev with multi-selection selects one before minimum`() =
        runTest {
            resultsFlow.value = createMockResults(5)
            val vm = createVm()
            advanceUntilIdle()

            vm.clickSelectedIndex(2)
            vm.clickSelectedIndex(4, isShiftPressed = true)
            // Selected: [2, 4]. selectPrev uses min (2) - 1 = 1
            vm.selectPrev()
            advanceUntilIdle()

            assertEquals(listOf(1), vm.awaitSelectedIndexes())
        }

    @Test
    fun `selectNext with multi-selection selects one after maximum`() =
        runTest {
            resultsFlow.value = createMockResults(5)
            val vm = createVm()
            advanceUntilIdle()

            vm.clickSelectedIndex(1)
            vm.clickSelectedIndex(3, isShiftPressed = true)
            // Selected: [1, 3]. selectNext uses max (3) + 1 = 4
            vm.selectNext()
            advanceUntilIdle()

            assertEquals(listOf(4), vm.awaitSelectedIndexes())
        }

    @Test
    fun `selectedIndexes filters out-of-range indexes when results shrink`() =
        runTest {
            resultsFlow.value = createMockResults(5)
            val vm = createVm()
            advanceUntilIdle()

            vm.clickSelectedIndex(4)
            advanceUntilIdle()
            assertEquals(listOf(4), vm.awaitSelectedIndexes())

            // Results shrink to size 3, index 4 is now out of range
            resultsFlow.value = createMockResults(3)
            advanceUntilIdle()

            // Keep the nearest remaining history item rather than jumping to the start.
            assertEquals(listOf(2), vm.awaitSelectedIndexes())

            // The private navigation source must be normalized too; otherwise this would
            // continue from the stale index 4 and calculate against the wrong range.
            vm.selectNext()
            assertEquals(listOf(2), vm.awaitSelectedIndexes())

            // A later page expansion must not resurrect the deleted stale index 4.
            resultsFlow.value = createMockResults(6)
            advanceUntilIdle()
            assertEquals(listOf(2), vm.awaitSelectedIndexes())
        }

    @Test
    fun `selection normalization keeps only valid indexes and always has an anchor`() {
        assertEquals(listOf(1, 2), normalizeSelectedIndexes(listOf(-1, 1, 2, 5), resultSize = 3))
        assertEquals(listOf(2), normalizeSelectedIndexes(listOf(4), resultSize = 3))
        assertEquals(listOf(0), normalizeSelectedIndexes(emptyList(), resultSize = 3))
        assertEquals(emptyList(), normalizeSelectedIndexes(emptyList(), resultSize = 0))
    }

    @Test
    fun `paste snapshot resolves directly from current results`() {
        val previous = createMockResults(2)
        val current = createMockResults(2)

        assertSame(previous[0], selectedPasteDataSnapshot(previous, listOf(0)).single())
        assertSame(current[0], selectedPasteDataSnapshot(current, listOf(0)).single())
    }

    @Test
    fun `non-macOS ViewModel exposes frame-1 default selection zero with zero prior subscribers`() =
        runTest {
            // Simulate Windows/Linux startup where results start empty and macPasteDecisionController == null,
            // so nothing subscribes to selectedIndexes while SearchWindow is hidden.
            resultsFlow.value = emptyList()
            val vm = PasteSelectionViewModel(appWindowManager, pasteboardService, searchViewModel, null)
            assertEquals(emptyList(), vm.selectedIndexes.value)

            // Clipboard history loads while SearchWindow is still hidden (zero subscribers to selectedIndexes).
            resultsFlow.value = createMockResults(5)

            // Frame 1 of opening SearchWindow synchronously reads selectedIndexes.value via collectAsState().
            assertEquals(listOf(0), vm.selectedIndexes.value)
        }

    @Test
    fun `non-macOS ViewModel with pre-populated results immediately exposes index zero without collection`() {
        resultsFlow.value = createMockResults(4)
        val vm = PasteSelectionViewModel(appWindowManager, pasteboardService, searchViewModel, null)

        assertEquals(listOf(0), vm.selectedIndexes.value)
    }

    @Test
    fun `resetToTop synchronously restores index zero even before queued coroutines run`() {
        val standardDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(standardDispatcher)
        try {
            resultsFlow.value = emptyList()
            val vm = PasteSelectionViewModel(appWindowManager, pasteboardService, searchViewModel, null)
            assertEquals(emptyList(), vm.selectedIndexes.value)

            // Populate results without running StandardTestDispatcher tasks yet, then call resetToTop().
            resultsFlow.value = createMockResults(3)
            vm.resetToTop()

            assertEquals(listOf(0), vm.selectedIndexes.value)
        } finally {
            Dispatchers.setMain(testDispatcher)
        }
    }
}

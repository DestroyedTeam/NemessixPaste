package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.PasteSelectionViewModel
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.side.preview.MacShelfTestFixtures
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class MacShelfPasteEntryPointTest {
    @Suppress("unused")
    private val bootstrap = getJsonUtils()

    @Test
    fun `Enter toolbar number action double click and search plain menu share the same decision controller`() =
        runBlocking {
            Dispatchers.setMain(UnconfinedTestDispatcher())
            val data =
                MacShelfTestFixtures.history(
                    createTextPasteItem(text = "raw \r\n"),
                    MacShelfTestFixtures.files("r.pdf"),
                )
            val host = MacDecisionTestHost(data)
            val controller =
                MacShelfPasteDecisionController(
                    "macos",
                    host,
                    MacShelfReceiverCapabilityProvider { host.receiver },
                    CoroutineScope(
                        SupervisorJob() + Dispatchers.Default,
                    ),
                )
            val manager = mockk<DesktopAppWindowManager>(relaxed = true)
            var nativeCalls = 0
            every { manager.createSearchPasteAction(any(), any()) } answers
                {
                    val action: suspend () -> Unit = { nativeCalls++ }
                    action
                }
            val search = mockk<PasteSearchViewModel>(relaxed = true)
            every { search.searchResults } returns MutableStateFlow(listOf(data.copy(id = 56), data))
            val board = mockk<PasteboardService>(relaxed = true)
            val vm = PasteSelectionViewModel(manager, board, search, controller)
            val service = service(manager, board, search, controller)
            try {
                vm.clickSelectedIndex(1)
                vm.createPasteAction()()
                var state = withTimeout(5000) { controller.state.filterNotNull().first() }
                assertEquals(MacShelfChoiceReason.VERIFIED_RISK, state.reason)
                controller.cancel(state.requestId)
                service.quickPasteFromSearchWindow(data)
                state = withTimeout(5000) { controller.state.filterNotNull().first() }
                assertEquals(MacShelfChoiceReason.VERIFIED_RISK, state.reason)
                controller.cancel(state.requestId)
                val scope =
                    object : PasteDataScope {
                        override val pasteData = data
                    }
                service.sidePasteMenuItemsProvider(scope)().single { it.label == "paste_plain_text" }.onClick()
                state = withTimeout(5000) { controller.state.filterNotNull().first() }
                assertEquals(MacShelfChoiceReason.EXPLICIT_PLAIN, state.reason)
                assertEquals(0, nativeCalls)
                assertEquals(0, host.writes.size)
                controller.cancel(state.requestId)
                Unit // JUnit must collect this runBlocking test as a void/Unit method.
            } finally {
                controller.close()
                Dispatchers.resetMain()
            }
        }

    @Test
    fun `multi selection and MainWindow keep their original complete batch path`() =
        runBlocking {
            Dispatchers.setMain(UnconfinedTestDispatcher())
            val data =
                MacShelfTestFixtures.history(
                    createTextPasteItem(text = "raw"),
                    MacShelfTestFixtures.files("r.pdf"),
                )
            val host = MacDecisionTestHost(data)
            val controller =
                MacShelfPasteDecisionController(
                    "macos",
                    host,
                    MacShelfReceiverCapabilityProvider { host.receiver },
                    CoroutineScope(
                        SupervisorJob() + Dispatchers.Default,
                    ),
                )
            val manager = mockk<DesktopAppWindowManager>(relaxed = true)
            var batchSize = 0
            var mainCalls = 0
            var batchCalls = 0
            every { manager.createSearchPasteAction(any(), any()) } answers
                {
                    batchSize = firstArg()
                    val action: suspend () -> Unit = { batchCalls++ }
                    action
                }
            every { manager.createMainPasteAction(any()) } answers {
                val action: suspend () -> Unit = { mainCalls++ }
                action
            }
            val search = mockk<PasteSearchViewModel>(relaxed = true)
            every { search.searchResults } returns MutableStateFlow(listOf(data.copy(id = 56), data))
            val board = mockk<PasteboardService>(relaxed = true)
            val vm = PasteSelectionViewModel(manager, board, search, controller)
            try {
                vm.clickSelectedIndex(0)
                vm.clickSelectedIndex(1, true)
                vm.createPasteAction()()
                assertEquals(2, batchSize)
                assertEquals(1, batchCalls)
                assertNull(controller.state.value)
                val service = service(manager, board, search, controller)
                service.mainPasteMenuItemsProvider(data)().single { it.label == "paste_plain_text" }.onClick()
                withTimeout(5000) { while (mainCalls != 1)kotlinx.coroutines.delay(5) }
                assertNull(controller.state.value)
                assertEquals(0, host.snapshotCalls)
            } finally {
                controller.close()
                Dispatchers.resetMain()
            }
        }

    private fun service(
        manager: DesktopAppWindowManager,
        board: PasteboardService,
        search: PasteSearchViewModel,
        controller: MacShelfPasteDecisionController,
    ) = DesktopPasteMenuService(
        appControl = mockk(relaxed = true),
        appInfo = mockk(relaxed = true),
        appWindowManager = manager,
        copywriter =
            mockk<GlobalCopywriter> {
                every {
                    getText(any())
                } answers { firstArg() }
            },
        notificationManager = mockk(relaxed = true),
        pasteboardService = board,
        pasteDao = mockk(relaxed = true),
        pasteTagDao = mockk(relaxed = true),
        pasteSearchViewModel = search,
        ocrModule = mockk(relaxed = true),
        syncManager = mockk(relaxed = true),
        taskSubmitter = mockk(relaxed = true),
        uiSupport = mockk(relaxed = true),
        userDataPathProvider = mockk(relaxed = true),
        macPasteDecisionController = controller,
    )
}

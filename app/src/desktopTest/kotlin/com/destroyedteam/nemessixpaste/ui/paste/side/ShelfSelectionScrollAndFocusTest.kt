package com.destroyedteam.nemessixpaste.ui.paste.side

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowState
import coil3.ImageLoader
import coil3.PlatformContext
import com.destroyedteam.nemessixpaste.app.DesktopAppSizeValue
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.UserAttentionService
import com.destroyedteam.nemessixpaste.app.WindowInfo
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.config.AppConfig
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.image.ImageHandler
import com.destroyedteam.nemessixpaste.image.coil.ImageLoaderQualifiers
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.DesktopPasteMenuService
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.paste.TransferableProducer
import com.destroyedteam.nemessixpaste.paste.composite.CollectorState
import com.destroyedteam.nemessixpaste.paste.composite.CompositeCollectorService
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.UpdatePasteItemHelper
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.ui.LocalDesktopAppSizeValueState
import com.destroyedteam.nemessixpaste.ui.LocalSearchWindowInfoState
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchState
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.PasteSelectionViewModel
import com.destroyedteam.nemessixpaste.ui.paste.inspector.InspectorAnalysisCache
import com.destroyedteam.nemessixpaste.ui.search.side.LocalShelfRuntimeTarget
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import com.destroyedteam.nemessixpaste.ui.theme.NemessixPasteColor
import com.destroyedteam.nemessixpaste.ui.theme.SearchShelfStrokes
import com.destroyedteam.nemessixpaste.ui.theme.ThemeExt
import com.destroyedteam.nemessixpaste.ui.theme.ThemeState
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.awt.image.BufferedImage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class, ExperimentalCoroutinesApi::class)
class ShelfSelectionScrollAndFocusTest {

    @Suppress("unused")
    private val jsonBootstrap = getJsonUtils()

    private fun textPasteData(id: Long): PasteData {
        val item = createTextPasteItem(text = "Clipboard card #$id sample text")
        return PasteData(
            id = id,
            appInstanceId = "shelf-test",
            pasteAppearItem = item,
            pasteCollection = PasteCollection(emptyList()),
            pasteType = PasteType.TEXT_TYPE.type,
            size = item.size,
            hash = "hash-$id",
            pasteState = PasteState.LOADED,
        )
    }

    @Test
    fun `rapid arrow-key burst advances rail continuously without stalling or dropping selected card off-screen`() {
        val cardW = 218
        val spacing = 14
        val pitch = cardW + spacing // 232px
        val viewportEnd = 1378 // 6 full cards fit cleanly
        val totalCards = 20

        var scrollPx = 0f
        var selectedIndex = 5 // Start at right edge of first viewport

        fun buildSnapshot(): ShelfScrollViewportSnapshot {
            val visible =
                (0 until totalCards).mapNotNull { idx ->
                    val offset = (idx * pitch - scrollPx).toInt()
                    if (offset + cardW > 0 && offset < viewportEnd) {
                        ShelfVisibleItemMetrics(index = idx, offset = offset, size = cardW)
                    } else {
                        null
                    }
                }
            return ShelfScrollViewportSnapshot(
                selectedIndex = selectedIndex,
                resultCount = totalCards,
                firstVisibleIndex = visible.firstOrNull()?.index ?: 0,
                viewportStart = 0,
                viewportEnd = viewportEnd,
                mainAxisItemSpacing = spacing,
                visibleDataItems = visible,
            )
        }

        // Simulate 10 rapid Right-arrow keypresses at 48ms intervals (every 3 frames @ 60Hz).
        val dt = 1f / 60f
        var previousScrollPx = scrollPx
        var positiveProgressFrames = 0
        for (press in 1..10) {
            selectedIndex++
            repeat(3) {
                val snap = buildSnapshot()
                val action = planShelfSelectionScrollAction(snap, reducedMotion = false)
                assertIs<ShelfSelectionScrollAction.ScrollBy>(action)
                val step =
                    computeChaseScrollStepPx(
                        remainingDeltaPx = action.deltaPx,
                        dtSeconds = dt,
                        slotPitchPx = pitch,
                        reducedMotion = false,
                    )
                assertTrue(step > 0f, "Frame during rapid burst must advance forward, got step=$step")
                scrollPx += step
                if (scrollPx > previousScrollPx) positiveProgressFrames++
                previousScrollPx = scrollPx

                // Lag must stay bounded (<= 1.5 card slots) so selection never races away off-screen.
                val expectedTrailingEdge = selectedIndex * pitch + cardW - scrollPx
                assertTrue(
                    expectedTrailingEdge - viewportEnd <= pitch * 1.55f,
                    "Burst lag exceeded 1.5 slots on press #$press: overflow=${expectedTrailingEdge - viewportEnd}",
                )
            }
        }
        assertEquals(30, positiveProgressFrames, "Every frame in rapid burst must make forward progress")

        // After user releases key at card #15, chase loop settles cleanly with card #15 fully visible.
        repeat(45) {
            val snap = buildSnapshot()
            val action = planShelfSelectionScrollAction(snap, reducedMotion = false)
            if (action is ShelfSelectionScrollAction.ScrollBy) {
                scrollPx +=
                    computeChaseScrollStepPx(
                        remainingDeltaPx = action.deltaPx,
                        dtSeconds = dt,
                        slotPitchPx = pitch,
                        reducedMotion = false,
                    )
            }
        }
        val settled = buildSnapshot()
        assertEquals(ShelfSelectionScrollAction.Settled, planShelfSelectionScrollAction(settled, reducedMotion = false))
        val activeCard = settled.visibleDataItems.firstOrNull { it.index == selectedIndex }
        assertNotNull(activeCard, "Selected card #$selectedIndex must be visible when settled")
        assertTrue(activeCard.offset >= 0 && activeCard.offset + activeCard.size <= viewportEnd)
    }

    @Test
    fun `reduced motion resolves immediate single-step scroll without chase frames`() {
        val snap =
            ShelfScrollViewportSnapshot(
                selectedIndex = 6,
                resultCount = 12,
                firstVisibleIndex = 0,
                viewportStart = 0,
                viewportEnd = 1378,
                mainAxisItemSpacing = 14,
                visibleDataItems =
                    (0..5).map { idx ->
                        ShelfVisibleItemMetrics(index = idx, offset = idx * 232, size = 218)
                    },
            )
        val action = planShelfSelectionScrollAction(snap, reducedMotion = true)
        assertIs<ShelfSelectionScrollAction.ScrollBy>(action)
        assertTrue(action.immediate)
        assertEquals(
            action.deltaPx,
            computeChaseScrollStepPx(
                remainingDeltaPx = action.deltaPx,
                dtSeconds = 1f / 60f,
                slotPitchPx = 232,
                reducedMotion = true,
            ),
        )
    }

    @Test
    fun `wheel scroll resolver handles horizontal x and vertical y consistently without double-scrolling`() {
        // Already consumed by LazyRow's native horizontal scrollable -> must return 0f.
        assertEquals(0f, resolveShelfWheelScrollDeltaPx(scrollDeltaX = 2f, scrollDeltaY = 0f, alreadyConsumed = true))
        // Unconsumed horizontal wheel -> uses X.
        assertEquals(
            100f,
            resolveShelfWheelScrollDeltaPx(scrollDeltaX = 2f, scrollDeltaY = 0f, alreadyConsumed = false),
        )
        // Standard vertical mouse wheel -> maps Y to horizontal shelf scroll.
        assertEquals(
            -150f,
            resolveShelfWheelScrollDeltaPx(scrollDeltaX = 0f, scrollDeltaY = -3f, alreadyConsumed = false),
        )
        // Diagonal unconsumed gesture -> picks dominant axis.
        assertEquals(
            150f,
            resolveShelfWheelScrollDeltaPx(scrollDeltaX = 3f, scrollDeltaY = 1f, alreadyConsumed = false),
        )
        assertEquals(
            -200f,
            resolveShelfWheelScrollDeltaPx(scrollDeltaX = 1f, scrollDeltaY = -4f, alreadyConsumed = false),
        )
    }

    @Test
    fun `card border width uses SearchShelfStrokes cardSelected 3dp and suppresses cleanly when overlay owns frame`() {
        assertEquals(3.dp, SearchShelfStrokes.cardSelected)
        assertEquals(
            SearchShelfStrokes.cardSelected,
            resolveSidePasteCardBorderWidth(selected = true, isFocused = false, suppressSelectionBorder = false),
        )
        assertEquals(
            SearchShelfStrokes.cardFocused,
            resolveSidePasteCardBorderWidth(selected = true, isFocused = true, suppressSelectionBorder = false),
        )
        assertEquals(
            SearchShelfStrokes.cardDefault,
            resolveSidePasteCardBorderWidth(selected = false, isFocused = false, suppressSelectionBorder = false),
        )
        // When shelf-level sliding overlay owns the single-select ring, card border stays subtle 1dp.
        assertEquals(
            SearchShelfStrokes.cardDefault,
            resolveSidePasteCardBorderWidth(selected = true, isFocused = true, suppressSelectionBorder = true),
        )
        assertEquals(
            Color.Gray,
            resolveSidePasteCardBorderColor(
                selected = true,
                isFocused = true,
                suppressSelectionBorder = true,
                focusRingColor = Color.Blue,
                defaultDividerColor = Color.Gray,
            ),
        )
        assertEquals(
            Color.Blue,
            resolveSidePasteCardBorderColor(
                selected = true,
                isFocused = false,
                suppressSelectionBorder = false,
                focusRingColor = Color.Blue,
                defaultDividerColor = Color.Gray,
            ),
        )

        // Overlay suppression rules: active only for single-select under normal motion.
        assertTrue(
            shouldSuppressCardSelectionBorder(isSlidingOverlayActive = true, selectedCount = 1, reducedMotion = false),
        )
        assertFalse(
            shouldSuppressCardSelectionBorder(isSlidingOverlayActive = true, selectedCount = 2, reducedMotion = false),
        )
        assertFalse(
            shouldSuppressCardSelectionBorder(isSlidingOverlayActive = true, selectedCount = 1, reducedMotion = true),
        )
        assertFalse(
            shouldSuppressCardSelectionBorder(isSlidingOverlayActive = false, selectedCount = 1, reducedMotion = false),
        )
    }

    @Test
    fun `sliding overlay target tracks single visible selection and yields to per-card borders on multi-select`() {
        val items = (1L..4L).map(::textPasteData)
        val visible =
            listOf(
                ShelfVisibleItemMetrics(index = 0, offset = 0, size = 218),
                ShelfVisibleItemMetrics(index = 1, offset = 232, size = 218),
            )
        val keys = mapOf<Int, Any>(0 to 1L, 1 to 2L)

        val target =
            resolveShelfSelectionOverlayTarget(
                searchResult = items,
                selectedIndexes = listOf(1),
                visibleDataItems = visible,
                beforeContentPadding = 20,
                visibleKeysByIndex = keys,
            )
        assertEquals(ShelfSelectionOverlayTarget(pasteId = 2L, leftPx = 252f, widthPx = 218f), target)

        // Multi-select -> null so each card renders its own animated 3dp border.
        assertNull(
            resolveShelfSelectionOverlayTarget(
                searchResult = items,
                selectedIndexes = listOf(0, 1),
                visibleDataItems = visible,
                beforeContentPadding = 20,
                visibleKeysByIndex = keys,
            ),
        )

        // Selected item scrolled off-screen -> null.
        assertNull(
            resolveShelfSelectionOverlayTarget(
                searchResult = items,
                selectedIndexes = listOf(3),
                visibleDataItems = visible,
                beforeContentPadding = 20,
                visibleKeysByIndex = keys,
            ),
        )
    }

    @Test
    fun `Compose shelf keeps selection visible on rapid burst, avoids focus ping-pong, and honors reduced motion`() {
        val scheduler = TestCoroutineScheduler()
        val dispatcher = UnconfinedTestDispatcher(scheduler)
        Dispatchers.setMain(dispatcher)

        val items = (1L..14L).map(::textPasteData)
        val resultsFlow = MutableStateFlow(items)
        val searchStateFlow = MutableStateFlow(PasteSearchState.READY)
        val loadAllFlow = MutableStateFlow(true)
        val searchVm =
            mockk<PasteSearchViewModel>(relaxed = true) {
                every { searchResults } returns resultsFlow
                every { searchState } returns searchStateFlow
                every { loadAll } returns loadAllFlow
            }

        val searchWindowInfo =
            WindowInfo(
                show = true,
                state = WindowState(size = DpSize(960.dp, 320.dp)),
                trigger = WindowTrigger.SHORTCUT,
            )
        val appWindowManager =
            mockk<DesktopAppWindowManager>(relaxed = true) {
                every { autoBubbleEnabled } returns MutableStateFlow(false)
                every { dismissedAutoBubblePasteId } returns MutableStateFlow(null)
                every { bubbleWindowInfo } returns
                    MutableStateFlow(
                        DesktopAppWindowManager.BubbleWindowInfo(show = false),
                    )
                every { getCurrentSearchWindowInfo() } returns searchWindowInfo
            }
        val pasteboardService = mockk<PasteboardService>(relaxed = true)
        val selectionVm = PasteSelectionViewModel(appWindowManager, pasteboardService, searchVm, null)

        val catalog = DesktopCopywriter("en")
        val copywriter =
            mockk<GlobalCopywriter>(relaxed = true) {
                every { getText(any()) } answers { catalog.getText(firstArg()) }
                every { getText(any(), *anyVararg()) } answers { firstArg() }
            }
        val menuService =
            mockk<DesktopPasteMenuService>(relaxed = true) {
                every { sidePasteMenuItemsProvider(any()) } returns { emptyList() }
            }
        val collectorService =
            mockk<CompositeCollectorService>(relaxed = true) {
                every { state } returns MutableStateFlow(CollectorState())
            }
        val inspectorCache = mockk<InspectorAnalysisCache>(relaxed = true)
        val configManager =
            mockk<CommonConfigManager>(relaxed = true) {
                every { getCurrentConfig() } returns mockk<AppConfig>(relaxed = true)
            }
        val transferableProducer = mockk<TransferableProducer>(relaxed = true)

        stopKoin()
        startKoin {
            modules(
                module {
                    single<DesktopAppWindowManager> { appWindowManager }
                    single<DesktopPasteMenuService> { menuService }
                    single<CompositeCollectorService> { collectorService }
                    single<InspectorAnalysisCache> { inspectorCache }
                    single<GlobalCopywriter> { copywriter }
                    single<PasteSearchViewModel> { searchVm }
                    single<PasteSelectionViewModel> { selectionVm }
                    single<CommonConfigManager> { configManager }
                    single<TransferableProducer> { transferableProducer }
                    single<UserAttentionService> {
                        mockk(relaxed = true) {
                            every { isSearchWindowVisible } returns MutableStateFlow(true)
                        }
                    }
                    single<PasteItemReader> { mockk(relaxed = true) }
                    single<UserDataPathProvider> { mockk(relaxed = true) }
                    single<ImageHandler<BufferedImage>> { mockk(relaxed = true) }
                    single<ImageLoader>(qualifier = ImageLoaderQualifiers.USER_IMAGE) { mockk(relaxed = true) }
                    single<PlatformContext> { PlatformContext.INSTANCE }
                    single<UpdatePasteItemHelper> { mockk(relaxed = true) }
                    single<NotificationManager> { mockk(relaxed = true) }
                },
            )
        }

        val theme = ThemeState.createThemeState(NemessixPasteColor, false, true, false)
        var reducedMotionState by mutableStateOf(false)
        var fallbackFocusCalls = 0
        var frameTimeMs = 0L

        val scene =
            ImageComposeScene(
                width = 960,
                height = 320,
                density = Density(1f),
                coroutineContext = dispatcher,
            ) {
                CompositionLocalProvider(
                    LocalThemeState provides theme,
                    LocalThemeExtState provides ThemeExt.buildThemeExt(true),
                    LocalDesktopAppSizeValueState provides testDesktopAppSizeValue(),
                    LocalSearchWindowInfoState provides searchWindowInfo,
                    LocalShelfRuntimeTarget provides "windows",
                    LocalSearchShelfReducedMotion provides reducedMotionState,
                ) {
                    MaterialTheme(colorScheme = theme.colorScheme) {
                        SidePasteboardContentView(
                            isCtrlPressed = false,
                            isShiftPressed = false,
                            onFallbackContainerFocus = { fallbackFocusCalls++ },
                        )
                    }
                }
            }

        fun pumpFrames(
            count: Int,
            stepMs: Long = 16L,
        ) {
            repeat(count) {
                frameTimeMs += stepMs
                scheduler.advanceTimeBy(stepMs)
                scheduler.runCurrent()
                scene.render(frameTimeMs * 1_000_000L).close()
            }
        }

        try {
            // Frame 1: non-macOS selectionVm must already expose [0] and render the sliding overlay.
            assertEquals(listOf(0), selectionVm.selectedIndexes.value)
            pumpFrames(6)

            val initialOverlay = findByTag(scene, "nemessix.shelf.selection-overlay.windows")
            assertNotNull(initialOverlay, "Single-select normal motion must render sliding selection overlay")
            val initialOverlayLeft = initialOverlay.boundsInRoot.left
            val fallbackBeforeNav = fallbackFocusCalls

            // Rapidly advance selection 8 times (past the 4-card 960px viewport!) with 32ms gaps.
            repeat(8) {
                selectionVm.selectNext()
                pumpFrames(2, stepMs = 16L)
            }
            // Let chase scroll & overlay spring settle.
            pumpFrames(24, stepMs = 16L)

            assertEquals(listOf(8), selectionVm.selectedIndexes.value)
            val listState = assertNotNull(selectionVm.searchListState)
            val visibleIndicesAfterBurst = listState.layoutInfo.visibleItemsInfo.map { it.index }
            assertTrue(
                8 in visibleIndicesAfterBurst,
                "Selected card #8 must remain visible after rapid burst; visible=$visibleIndicesAfterBurst",
            )
            assertEquals(
                fallbackBeforeNav,
                fallbackFocusCalls,
                "Rapid navigation within visible cards must NOT yank focus back to outer container",
            )

            // Verify overlay moved smoothly and sits on the active card #8.
            val settledOverlay = assertNotNull(findByTag(scene, "nemessix.shelf.selection-overlay.windows"))
            val card8Info = assertNotNull(listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == 8 })
            val expectedCard8Left = card8Info.offset + listState.layoutInfo.beforeContentPadding
            assertTrue(
                abs(settledOverlay.boundsInRoot.left - expectedCard8Left) <= 2f,
                "Sliding overlay left (${settledOverlay.boundsInRoot.left}) should align with card #8 ($expectedCard8Left)",
            )
            assertTrue(
                settledOverlay.boundsInRoot.left != initialOverlayLeft || listState.firstVisibleItemIndex > 0,
                "Rail or overlay must have advanced from initial position",
            )

            // Simulate mouse wheel scrolling selected card #8 completely off-screen -> fallback focus triggers.
            runBlocking { listState.scrollToItem(0, 0) }
            pumpFrames(4)
            assertTrue(
                fallbackFocusCalls > fallbackBeforeNav,
                "Scrolling selected card off-screen must arm outer container fallback focus",
            )

            // Scroll selected card #8 back into view -> overlay reattaches cleanly & card reclaims focus.
            runBlocking { listState.scrollToItem(6, 0) }
            pumpFrames(6)
            assertNotNull(
                findByTag(scene, "nemessix.shelf.selection-overlay.windows"),
                "Scrolling selected card back into view must restore sliding selection overlay",
            )
            assertTrue(
                hasFocusedSelectedCard(scene),
                "Scrolling selected card back into view must restore Compose focus onto the selected card",
            )

            // Multi-select hides sliding overlay so per-card 3dp borders take over cleanly.
            selectionVm.clickSelectedIndex(7, isShiftPressed = true)
            pumpFrames(4)
            assertNull(
                findByTag(scene, "nemessix.shelf.selection-overlay.windows"),
                "Multi-select must yield to animated per-card borders",
            )

            // Back to single select + toggle reducedMotion -> overlay stays off under reduced motion.
            selectionVm.clickSelectedIndex(8, isShiftPressed = false)
            pumpFrames(4)
            assertNotNull(findByTag(scene, "nemessix.shelf.selection-overlay.windows"))
            // Reduced motion must disable sliding overlay and use instant per-card 3dp border
            reducedMotionState = true
            pumpFrames(4)
            assertNull(
                findByTag(scene, "nemessix.shelf.selection-overlay.windows"),
                "Reduced motion must disable sliding overlay and use instant per-card 3dp border",
            )
        } finally {
            scene.close()
            stopKoin()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun `shelfSelectionScrollDelta aligns ultra-narrow viewport to left edge without oscillating`() {
        // Card wider than viewport (218px card in 180px viewport): always align leading edge.
        assertEquals(0f, shelfSelectionScrollDelta(itemStart = 0, itemSize = 218, viewportStart = 0, viewportEnd = 180))
        assertEquals(
            14f,
            shelfSelectionScrollDelta(itemStart = 14, itemSize = 218, viewportStart = 0, viewportEnd = 180),
        )
        assertEquals(
            -20f,
            shelfSelectionScrollDelta(itemStart = -20, itemSize = 218, viewportStart = 0, viewportEnd = 180),
        )
        // Card exactly equal to viewport width with non-zero viewportStart: settles at viewportStart.
        assertEquals(
            0f,
            shelfSelectionScrollDelta(itemStart = 16, itemSize = 180, viewportStart = 16, viewportEnd = 196),
        )
        assertEquals(
            8f,
            shelfSelectionScrollDelta(itemStart = 24, itemSize = 180, viewportStart = 16, viewportEnd = 196),
        )
    }

    @Test
    fun `wheel pagination growth and head insert while scrolled away do not bounce viewport to index 0`() {
        val scheduler = TestCoroutineScheduler()
        val dispatcher = UnconfinedTestDispatcher(scheduler)
        Dispatchers.setMain(dispatcher)

        val initial50 = (1L..50L).map { textPasteData(it) }
        val resultsFlow = MutableStateFlow(initial50)
        val searchStateFlow = MutableStateFlow(PasteSearchState.READY)
        val loadAllFlow = MutableStateFlow(false)
        var tryAddLimitCalls = 0
        val searchVm =
            mockk<PasteSearchViewModel>(relaxed = true) {
                every { searchResults } returns resultsFlow
                every { searchState } returns searchStateFlow
                every { loadAll } returns loadAllFlow
                every { tryAddLimit() } answers {
                    tryAddLimitCalls++
                    if (resultsFlow.value.size == 50) {
                        resultsFlow.value = resultsFlow.value + (51L..100L).map { textPasteData(it) }
                    }
                }
            }
        val searchWindowInfo =
            WindowInfo(
                show = true,
                state = WindowState(size = DpSize(960.dp, 320.dp)),
                trigger = WindowTrigger.SHORTCUT,
            )
        val appWindowManager =
            mockk<DesktopAppWindowManager>(relaxed = true) {
                every { autoBubbleEnabled } returns MutableStateFlow(false)
                every { dismissedAutoBubblePasteId } returns MutableStateFlow(null)
                every { bubbleWindowInfo } returns
                    MutableStateFlow(
                        DesktopAppWindowManager.BubbleWindowInfo(show = false),
                    )
                every { getCurrentSearchWindowInfo() } returns searchWindowInfo
            }
        val pasteboardService = mockk<PasteboardService>(relaxed = true)
        val selectionVm = PasteSelectionViewModel(appWindowManager, pasteboardService, searchVm, null)

        val catalog = DesktopCopywriter("en")
        val copywriter =
            mockk<GlobalCopywriter>(relaxed = true) {
                every { getText(any()) } answers { catalog.getText(firstArg()) }
                every { getText(any(), *anyVararg()) } answers { firstArg() }
            }
        val menuService =
            mockk<DesktopPasteMenuService>(relaxed = true) {
                every { sidePasteMenuItemsProvider(any()) } returns { emptyList() }
            }
        val collectorService =
            mockk<CompositeCollectorService>(relaxed = true) {
                every { state } returns MutableStateFlow(CollectorState())
            }
        val inspectorCache = mockk<InspectorAnalysisCache>(relaxed = true)
        val configManager =
            mockk<CommonConfigManager>(relaxed = true) {
                every { getCurrentConfig() } returns mockk<AppConfig>(relaxed = true)
            }
        val transferableProducer = mockk<TransferableProducer>(relaxed = true)

        stopKoin()
        startKoin {
            modules(
                module {
                    single<DesktopAppWindowManager> { appWindowManager }
                    single<DesktopPasteMenuService> { menuService }
                    single<CompositeCollectorService> { collectorService }
                    single<InspectorAnalysisCache> { inspectorCache }
                    single<GlobalCopywriter> { copywriter }
                    single<PasteSearchViewModel> { searchVm }
                    single<PasteSelectionViewModel> { selectionVm }
                    single<CommonConfigManager> { configManager }
                    single<TransferableProducer> { transferableProducer }
                    single<UserAttentionService> {
                        mockk(relaxed = true) {
                            every { isSearchWindowVisible } returns MutableStateFlow(true)
                        }
                    }
                    single<PasteItemReader> { mockk(relaxed = true) }
                    single<UserDataPathProvider> { mockk(relaxed = true) }
                    single<ImageHandler<BufferedImage>> { mockk(relaxed = true) }
                    single<ImageLoader>(qualifier = ImageLoaderQualifiers.USER_IMAGE) { mockk(relaxed = true) }
                    single<PlatformContext> { PlatformContext.INSTANCE }
                    single<UpdatePasteItemHelper> { mockk(relaxed = true) }
                    single<NotificationManager> { mockk(relaxed = true) }
                },
            )
        }

        val theme = ThemeState.createThemeState(NemessixPasteColor, false, true, false)
        var frameTimeMs = 0L

        val scene =
            ImageComposeScene(
                width = 960,
                height = 320,
                density = Density(1f),
                coroutineContext = dispatcher,
            ) {
                CompositionLocalProvider(
                    LocalThemeState provides theme,
                    LocalThemeExtState provides ThemeExt.buildThemeExt(true),
                    LocalDesktopAppSizeValueState provides testDesktopAppSizeValue(),
                    LocalSearchWindowInfoState provides searchWindowInfo,
                    LocalShelfRuntimeTarget provides "windows",
                    LocalSearchShelfReducedMotion provides false,
                ) {
                    MaterialTheme(colorScheme = theme.colorScheme) {
                        SidePasteboardContentView(
                            isCtrlPressed = false,
                            isShiftPressed = false,
                        )
                    }
                }
            }

        fun pumpFrames(
            count: Int,
            stepMs: Long = 16L,
        ) {
            repeat(count) {
                frameTimeMs += stepMs
                scheduler.advanceTimeBy(stepMs)
                scheduler.runCurrent()
                scene.render(frameTimeMs * 1_000_000L).close()
            }
        }

        try {
            pumpFrames(6)
            assertEquals(listOf(0), selectionVm.selectedIndexes.value)
            val listState = assertNotNull(selectionVm.searchListState)

            // Wheel-scroll near item #44 while selection stays at index 0 -> triggers pagination (50 -> 100).
            runBlocking { listState.scrollToItem(44, 0) }
            pumpFrames(12)
            assertTrue(tryAddLimitCalls > 0, "Scrolling near tail must trigger pagination")
            assertEquals(100, resultsFlow.value.size)
            assertTrue(
                listState.firstVisibleItemIndex >= 40,
                "Pagination growth (50 -> 100) must NOT bounce viewport back to 0; firstVisible=${listState.firstVisibleItemIndex}",
            )

            // Background clipboard arrival inserts a new head item while !wasAtTop -> must NOT bounce to 0.
            resultsFlow.value = listOf(textPasteData(999L)) + resultsFlow.value
            pumpFrames(12)
            assertTrue(
                listState.firstVisibleItemIndex >= 40,
                "Background head insertion while !wasAtTop must NOT bounce viewport back to 0; firstVisible=${listState.firstVisibleItemIndex}",
            )

            // Explicit resetToTop() still returns cleanly to index 0.
            selectionVm.resetToTop()
            pumpFrames(8)
            assertEquals(0, listState.firstVisibleItemIndex, "Explicit resetToTop must still scroll back to index 0")
        } finally {
            scene.close()
            stopKoin()
            Dispatchers.resetMain()
        }
    }

    private fun testDesktopAppSizeValue(): DesktopAppSizeValue =
        DesktopAppSizeValue(
            mainWindowSize = DpSize(600.dp, 700.dp),
            mainPasteSize = DpSize(408.dp, 100.dp),
            deviceHeight = 48.dp,
            dialogWidth = 360.dp,
            settingsItemHeight = 40.dp,
            notificationViewMinWidth = 280.dp,
            notificationViewMaxWidth = 400.dp,
            tokenViewWidth = 320.dp,
            mainMenuSize = DpSize(160.dp, 700.dp),
            mainContentSize = DpSize(440.dp, 700.dp),
            windowDecorationHeight = 64.dp,
            sidePasteContentSize = DpSize(218.dp, 172.dp),
            sidePasteSize = DpSize(218.dp, 226.dp),
            sideSearchTopBarHeight = 44.dp,
            sideSearchPaddingSize = 14.dp,
            sideSearchFooterHeight = 28.dp,
            sideSearchWindowHeight = 320.dp,
            sideTitleHeight = 54.dp,
            bubbleBodySize = DpSize(480.dp, 360.dp),
            bubbleCornerRadius = 12.dp,
            bubbleTailWidth = 24.dp,
            bubbleTailHeight = 12.dp,
        )

    private fun hasFocusedSelectedCard(scene: ImageComposeScene): Boolean {
        fun walk(node: SemanticsNode): Boolean {
            val isCard = node.config.getOrNull(SemanticsProperties.TestTag) == "nemessix.shelf.card.windows"
            val isSelected = node.config.getOrNull(SemanticsProperties.Selected) == true
            val isFocused = node.config.getOrNull(SemanticsProperties.Focused) == true
            if (isCard && isSelected && isFocused) return true
            return node.children.any(::walk)
        }
        return scene.semanticsOwners.any { walk(it.unmergedRootSemanticsNode) }
    }

    private fun findByTag(
        scene: ImageComposeScene,
        tag: String,
    ): SemanticsNode? {
        fun walk(node: SemanticsNode): SemanticsNode? {
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) return node
            for (child in node.children) {
                walk(child)?.let { return it }
            }
            return null
        }
        return scene.semanticsOwners.firstNotNullOfOrNull { walk(it.unmergedRootSemanticsNode) }
    }
}

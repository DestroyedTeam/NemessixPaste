package com.destroyedteam.nemessixpaste.app

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowState
import com.destroyedteam.nemessixpaste.config.DesktopAppConfig
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.ui.handleMainWindowCloseShortcut
import com.destroyedteam.nemessixpaste.utils.getPlatformUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppWindowManagerTest {

    private fun createConfigManager(
        appConfig: DesktopAppConfig = DesktopAppConfig(language = "en"),
    ): DesktopConfigManager =
        mockk<DesktopConfigManager> {
            every { config } returns MutableStateFlow(appConfig)
        }

    private fun createWindowManager(): TestWindowManager {
        val platform = getPlatformUtils().platform
        val appSize =
            spyk(DesktopAppSize(platform, createConfigManager())) {
                every { getSearchWindowState(any()) } returns WindowState()
            }
        return TestWindowManager(appSize, MockOS())
    }

    @Test
    fun `locked desktop rejects all new presentations without changing focus or navigation`() =
        runBlocking {
            val manager = createWindowManager()
            manager.interactive = false
            manager.managementReopenHandler = { error("Locked request must not navigate") }
            manager.requestManagementWindow(WindowTrigger.SHORTCUT)
            manager.showMainWindow(WindowTrigger.SYSTEM)
            manager.showSearchWindow(WindowTrigger.TRAY_ICON)
            manager.showSearchWindowPreview()
            manager.showBubbleWindow(1)
            manager.switchSearchWindow(WindowTrigger.SHORTCUT) { error("Must not capture the lock screen") }
            assertFalse(manager.getCurrentMainWindowInfo().show)
            assertFalse(manager.getCurrentSearchWindowInfo().show)
            assertFalse(manager.isBubbleWindowVisible())
            assertEquals(0L, manager.getCurrentSearchWindowInfo().presentationId)
            assertEquals(0, manager.searchFocusRestoreCount)
        }

    @Test
    fun `unlock does not replay a rejected shortcut but a fresh shortcut opens normally`() =
        runBlocking {
            val manager = createWindowManager()
            manager.interactive = false
            manager.switchSearchWindow(WindowTrigger.SHORTCUT) { error("Locked") }
            manager.interactive = true
            assertFalse(manager.getCurrentSearchWindowInfo().show)
            var captures = 0
            manager.switchSearchWindow(WindowTrigger.SHORTCUT) { captures++ }
            assertTrue(manager.getCurrentSearchWindowInfo().show)
            assertEquals(1, captures)
            manager.switchSearchWindow(WindowTrigger.SHORTCUT) { error("Dismiss must not capture") }
            assertFalse(manager.getCurrentSearchWindowInfo().show)
            assertEquals(1, manager.searchFocusRestoreCount)
        }

    @Test
    fun `late locked focus cancellation cannot hide a newer presentation`() {
        val manager = createWindowManager()
        manager.showSearchWindow(WindowTrigger.SHORTCUT)
        val old = manager.getCurrentSearchWindowInfo().presentationId
        manager.showSearchWindow(WindowTrigger.SHORTCUT)
        manager.hideSearchWindowIfPresentation(old)
        assertTrue(manager.getCurrentSearchWindowInfo().show)
        manager.hideSearchWindowIfPresentation(manager.getCurrentSearchWindowInfo().presentationId)
        assertFalse(manager.getCurrentSearchWindowInfo().show)
        assertEquals(0, manager.searchFocusRestoreCount)
    }

    @Test
    fun testMockTestAppWindowManager() {
        val mockOS = MockOS()

        val platform = getPlatformUtils().platform

        val mockDesktopAppSize =
            spyk(DesktopAppSize(platform, createConfigManager())) {
                every { getSearchWindowState(any()) } returns WindowState()
            }

        val testAppWindowManager =
            TestWindowManager(
                mockDesktopAppSize,
                mockOS,
            )
        assertNull(runBlocking { testAppWindowManager.getPrevAppName().first() })
        runBlocking { testAppWindowManager.toPaste() }
        assertEquals(1, testAppWindowManager.pasterId)
        assertNull(testAppWindowManager.getCurrentActiveAppName())
        runBlocking {
            testAppWindowManager.showMainWindow(WindowTrigger.SYSTEM)
            testAppWindowManager.saveActiveAppInfo("NemessixPaste")
        }
        assertEquals("NemessixPaste", testAppWindowManager.getCurrentActiveAppName())
        runBlocking {
            testAppWindowManager.hideMainWindowAndPaste()
        }
        assertNull(testAppWindowManager.getCurrentActiveAppName())
        runBlocking {
            testAppWindowManager.saveActiveAppInfo("Chrome")
            testAppWindowManager.showMainWindow(WindowTrigger.SYSTEM)
            testAppWindowManager.saveActiveAppInfo("NemessixPaste")
        }
        assertEquals("NemessixPaste", testAppWindowManager.getCurrentActiveAppName())
        assertEquals("Chrome", runBlocking { testAppWindowManager.getPrevAppName().first() })
        runBlocking { testAppWindowManager.hideSearchWindowAndPaste(size = 1, preparePaste = { _, _ -> true }) }
        assertEquals(2, testAppWindowManager.pasterId)
        assertEquals("Chrome", testAppWindowManager.getCurrentActiveAppName())
        runBlocking {
            testAppWindowManager.showMainWindow(WindowTrigger.SYSTEM)
            testAppWindowManager.saveActiveAppInfo("NemessixPaste")
        }
        runBlocking {
            testAppWindowManager.showMainWindow(WindowTrigger.SYSTEM)
            testAppWindowManager.saveActiveAppInfo("NemessixPaste")
        }
        assertEquals("NemessixPaste", testAppWindowManager.getCurrentActiveAppName())
        assertEquals("Chrome", runBlocking { testAppWindowManager.getPrevAppName().first() })
        runBlocking { testAppWindowManager.hideSearchWindowAndPaste(size = 1, preparePaste = { _, _ -> false }) }
        assertEquals(2, testAppWindowManager.pasterId)
        runBlocking { testAppWindowManager.toPaste() }
        assertEquals(3, testAppWindowManager.pasterId)
    }

    @Test
    fun `every main window show advances presentation without overwriting workspace size`() {
        val windowManager = createWindowManager()
        val customWorkspaceSize = DpSize(910.dp, 735.dp)
        windowManager.getCurrentMainWindowInfo().state.size = customWorkspaceSize

        val initialPresentation = windowManager.getCurrentMainWindowInfo().presentationId
        windowManager.showMainWindow(WindowTrigger.MENU)
        val firstPresentation = windowManager.getCurrentMainWindowInfo().presentationId
        windowManager.hideMainWindow()
        windowManager.showMainWindow(WindowTrigger.MENU)
        val secondPresentation = windowManager.getCurrentMainWindowInfo().presentationId

        assertTrue(firstPresentation > initialPresentation)
        assertTrue(secondPresentation > firstPresentation)
        assertEquals(customWorkspaceSize, windowManager.getCurrentMainWindowInfo().state.size)
    }

    @Test
    fun `rapid search hide and show advances presentation even when final visible state is unchanged`() {
        val windowManager = createWindowManager()

        windowManager.showSearchWindow(WindowTrigger.SHORTCUT)
        val firstPresentation = windowManager.getCurrentSearchWindowInfo().presentationId
        windowManager.hideSearchWindow()
        windowManager.showSearchWindow(WindowTrigger.SHORTCUT)
        val secondPresentation = windowManager.getCurrentSearchWindowInfo().presentationId

        assertTrue(windowManager.getCurrentSearchWindowInfo().show)
        assertEquals(WindowTrigger.SHORTCUT, windowManager.getCurrentSearchWindowInfo().trigger)
        assertTrue(firstPresentation > 0L)
        assertTrue(secondPresentation > firstPresentation)
    }

    @Test
    fun `preview refresh preserves presentation while interactive claim advances it`() {
        val windowManager = createWindowManager()

        windowManager.showSearchWindowPreview()
        val previewPresentation = windowManager.getCurrentSearchWindowInfo().presentationId
        windowManager.showSearchWindowPreview()
        assertEquals(previewPresentation, windowManager.getCurrentSearchWindowInfo().presentationId)

        windowManager.showSearchWindow(WindowTrigger.TRAY_ICON)
        val interactivePresentation = windowManager.getCurrentSearchWindowInfo().presentationId
        windowManager.showSearchWindowPreview()

        assertTrue(interactivePresentation > previewPresentation)
        assertEquals(interactivePresentation, windowManager.getCurrentSearchWindowInfo().presentationId)
        assertEquals(WindowTrigger.TRAY_ICON, windowManager.getCurrentSearchWindowInfo().trigger)
    }

    @Test
    fun `preview does not take ownership of an interactive search window`() {
        val windowManager = createWindowManager()

        windowManager.showSearchWindow(WindowTrigger.SHORTCUT)
        windowManager.showSearchWindowPreview()
        windowManager.hideSearchWindowPreview()

        val windowInfo = windowManager.getCurrentSearchWindowInfo()
        assertTrue(windowInfo.show)
        assertEquals(WindowTrigger.SHORTCUT, windowInfo.trigger)
    }

    @Test
    fun `hiding an owned preview does not close the bubble window`() {
        val windowManager = createWindowManager()

        windowManager.showBubbleWindow(1L)
        windowManager.showSearchWindowPreview()
        assertEquals(WindowTrigger.PREVIEW, windowManager.getCurrentSearchWindowInfo().trigger)

        windowManager.hideSearchWindowPreview()

        assertFalse(windowManager.getCurrentSearchWindowInfo().show)
        assertTrue(windowManager.isBubbleWindowVisible())
    }

    @Test
    fun `interactive trigger claims a visible preview`() {
        val windowManager = createWindowManager()

        windowManager.showSearchWindowPreview()
        windowManager.showSearchWindow(WindowTrigger.TRAY_ICON)
        windowManager.hideSearchWindowPreview()

        val windowInfo = windowManager.getCurrentSearchWindowInfo()
        assertTrue(windowInfo.show)
        assertEquals(WindowTrigger.TRAY_ICON, windowInfo.trigger)
    }

    @Test
    fun `explicit shortcut toggle restores the application captured before search opened`() =
        runBlocking {
            val windowManager = createWindowManager()

            // Simulate Chrome owning focus, then the shortcut opening the search shelf and
            // NemessixPaste becoming active.
            windowManager.saveActiveAppInfo("Chrome")
            windowManager.switchSearchWindow(WindowTrigger.SHORTCUT) {
                windowManager.saveActiveAppInfo("NemessixPaste")
            }
            assertTrue(windowManager.getCurrentSearchWindowInfo().show)
            assertEquals("NemessixPaste", windowManager.getCurrentActiveAppName())

            windowManager.switchSearchWindow(WindowTrigger.SHORTCUT) {
                error("A visible-window dismissal must not replace the captured application")
            }

            assertFalse(windowManager.getCurrentSearchWindowInfo().show)
            assertEquals("Chrome", windowManager.getCurrentActiveAppName())
            assertEquals(1, windowManager.searchFocusRestoreCount)
        }

    @Test
    fun `passive search focus loss hides without stealing focus from the selected application`() {
        val windowManager = createWindowManager()

        windowManager.saveActiveAppInfo("Chrome")
        runBlocking {
            windowManager.switchSearchWindow(WindowTrigger.SHORTCUT) {
                windowManager.saveActiveAppInfo("NemessixPaste")
            }
        }
        // The user clicks Safari. WindowLostFocus must only hide the shelf; restoring Chrome
        // here would override the user's explicit focus choice.
        windowManager.saveActiveAppInfo("Safari")
        windowManager.hideSearchWindow()
        // A close callback that was already queued must observe that passive loss won and no-op.
        runBlocking { windowManager.dismissSearchWindow() }

        assertFalse(windowManager.getCurrentSearchWindowInfo().show)
        assertEquals("Safari", windowManager.getCurrentActiveAppName())
        assertEquals(0, windowManager.searchFocusRestoreCount)
    }

    @Test
    fun `dismissing a preview never activates a stale external application`() =
        runBlocking {
            val windowManager = createWindowManager()

            windowManager.saveActiveAppInfo("Settings")
            windowManager.showBubbleWindow(1L)
            windowManager.showSearchWindowPreview()

            windowManager.dismissSearchWindow()

            assertFalse(windowManager.getCurrentSearchWindowInfo().show)
            assertEquals("Settings", windowManager.getCurrentActiveAppName())
            assertEquals(0, windowManager.searchFocusRestoreCount)
            assertTrue(windowManager.isBubbleWindowVisible())
        }

    @Test
    fun `search paste restores the application captured before search opened`() =
        runBlocking {
            val windowManager = createWindowManager()

            windowManager.saveActiveAppInfo("Chrome")
            windowManager.switchSearchWindow(WindowTrigger.SHORTCUT) {
                windowManager.saveActiveAppInfo("NemessixPaste")
            }

            windowManager.hideSearchWindowAndPaste(size = 1, preparePaste = { _, _ -> true })

            assertFalse(windowManager.getCurrentSearchWindowInfo().show)
            assertEquals("Chrome", windowManager.getCurrentActiveAppName())
            assertEquals(1, windowManager.pasterId)
        }

    @Test
    fun `search window height is clamped when config is applied`() {
        val platform = getPlatformUtils().platform
        val oversized =
            DesktopAppSize(
                platform,
                createConfigManager(DesktopAppConfig(language = "en", searchWindowHeight = Int.MAX_VALUE)),
            )
        val undersized =
            DesktopAppSize(
                platform,
                createConfigManager(DesktopAppConfig(language = "en", searchWindowHeight = Int.MIN_VALUE)),
            )

        assertEquals(DesktopAppSize.MAX_SEARCH_WINDOW_HEIGHT.dp, oversized.appSizeValue.value.sideSearchWindowHeight)
        assertEquals(DesktopAppSize.MIN_SEARCH_WINDOW_HEIGHT.dp, undersized.appSizeValue.value.sideSearchWindowHeight)
    }

    @Test
    fun `autoBubbleEnabled loads from config, persists toggles, and hidden search blocks auto-bubble`() {
        val configFlow = MutableStateFlow(DesktopAppConfig(language = "en", autoBubbleEnabled = false))
        val configManager =
            mockk<DesktopConfigManager> {
                every { config } returns configFlow
                every { updateConfig(any<String>(), any()) } answers {
                    val key = firstArg<String>()
                    val value = secondArg<Any>()
                    configFlow.value = configFlow.value.copy(key, value)
                }
            }
        val platform = getPlatformUtils().platform
        val appSize =
            spyk(DesktopAppSize(platform, configManager)) {
                every { getSearchWindowState(any()) } returns WindowState()
            }
        val manager = TestWindowManager(appSize, MockOS(), lazy { configManager })

        assertFalse(manager.autoBubbleEnabled.value, "initial autoBubbleEnabled must honor persisted config")

        manager.toggleAutoBubble()
        assertTrue(manager.autoBubbleEnabled.value)
        assertTrue(configFlow.value.autoBubbleEnabled)
        verify { configManager.updateConfig("autoBubbleEnabled", true) }

        // A stale auto-bubble timer firing while SearchWindow is hidden must be ignored.
        manager.showBubbleWindow(pasteId = 42L, requestFocus = false, autoTriggered = true)
        assertFalse(manager.isBubbleWindowVisible(), "auto-bubble must not open after SearchWindow is hidden")

        // When SearchWindow is visible, auto-bubble opens; hiding SearchWindow clears show and requestFocus.
        manager.showSearchWindow(WindowTrigger.SHORTCUT)
        manager.showBubbleWindow(pasteId = 42L, requestFocus = false, autoTriggered = true)
        assertTrue(manager.isBubbleWindowVisible())

        manager.hideSearchWindow()
        assertFalse(manager.isBubbleWindowVisible())
        assertFalse(manager.bubbleWindowInfo.value.requestFocus, "hideBubbleWindow must clear requestFocus")
    }

    @Test
    fun `BubbleWindowInfo fromSearchWindow tracks SearchWindow visibility and preview state`() {
        val manager = createWindowManager()

        // SearchWindow hidden -> MainWindow-originated bubble
        manager.showBubbleWindow(pasteId = 10L)
        assertTrue(manager.isBubbleWindowVisible())
        assertFalse(manager.bubbleWindowInfo.value.fromSearchWindow)

        // SearchWindow PREVIEW only -> still not an interactive SearchWindow session
        manager.showSearchWindowPreview()
        manager.showBubbleWindow(pasteId = 11L)
        assertFalse(manager.bubbleWindowInfo.value.fromSearchWindow)

        // Interactive SearchWindow shown -> SearchWindow-originated bubble
        manager.showSearchWindow(WindowTrigger.SHORTCUT)
        manager.showBubbleWindow(pasteId = 12L)
        assertTrue(manager.bubbleWindowInfo.value.fromSearchWindow)
    }

    @Test
    fun `hideMainWindow hides MainWindow-opened bubble without disturbing SearchWindow-opened bubble`() {
        val manager = createWindowManager()

        // MainWindow-opened bubble closes with hideMainWindow().
        manager.showMainWindow(WindowTrigger.MENU)
        manager.showBubbleWindow(pasteId = 20L)
        assertFalse(manager.bubbleWindowInfo.value.fromSearchWindow)
        manager.hideMainWindow()
        assertFalse(manager.isBubbleWindowVisible(), "hideMainWindow must close MainWindow-opened bubble")

        // MainWindow-opened bubble also closes on matching hideMainWindowIfPresentation(), not stale ones.
        manager.showMainWindow(WindowTrigger.MENU)
        val firstMainPresentation = manager.getCurrentMainWindowInfo().presentationId
        manager.showMainWindow(WindowTrigger.MENU)
        val secondMainPresentation = manager.getCurrentMainWindowInfo().presentationId
        manager.showBubbleWindow(pasteId = 21L)
        manager.hideMainWindowIfPresentation(firstMainPresentation)
        assertTrue(manager.isBubbleWindowVisible(), "stale main presentation must not hide bubble")
        manager.hideMainWindowIfPresentation(secondMainPresentation)
        assertFalse(manager.isBubbleWindowVisible(), "current main presentation hide must close MainWindow bubble")

        // SearchWindow-opened bubble survives hideMainWindow().
        manager.showMainWindow(WindowTrigger.MENU)
        manager.showSearchWindow(WindowTrigger.SHORTCUT)
        manager.showBubbleWindow(pasteId = 22L)
        assertTrue(manager.bubbleWindowInfo.value.fromSearchWindow)
        manager.hideMainWindow()
        assertTrue(manager.isBubbleWindowVisible(), "hideMainWindow must not close a SearchWindow-opened bubble")
    }

    @Test
    fun `toggleAutoBubble disabling closes active auto-bubble, blocks new auto-bubbles, and rolls back failed saves`() {
        val configFlow = MutableStateFlow(DesktopAppConfig(language = "en", autoBubbleEnabled = true))
        var persistWrites = true
        val configManager =
            mockk<DesktopConfigManager> {
                every { config } returns configFlow
                every { updateConfig(any<String>(), any()) } answers {
                    if (persistWrites) {
                        val key = firstArg<String>()
                        val value = secondArg<Any>()
                        configFlow.value = configFlow.value.copy(key, value)
                    }
                }
            }
        val platform = getPlatformUtils().platform
        val appSize =
            spyk(DesktopAppSize(platform, configManager)) {
                every { getSearchWindowState(any()) } returns WindowState()
            }
        val manager = TestWindowManager(appSize, MockOS(), lazy { configManager })

        manager.showSearchWindow(WindowTrigger.SHORTCUT)
        manager.showBubbleWindow(pasteId = 30L, requestFocus = false, autoTriggered = true)
        assertTrue(manager.isBubbleWindowVisible())

        // Disabling autoBubble closes active auto-triggered bubble and blocks new ones while SearchWindow is open.
        manager.toggleAutoBubble()
        assertFalse(manager.autoBubbleEnabled.value)
        assertFalse(manager.isBubbleWindowVisible(), "disabling autoBubble must close active auto-triggered bubble")

        manager.showBubbleWindow(pasteId = 31L, requestFocus = false, autoTriggered = true)
        assertFalse(
            manager.isBubbleWindowVisible(),
            "auto-triggered bubble must stay blocked while autoBubbleEnabled is false",
        )

        // Simulated disk save failure rolls _autoBubbleEnabled back to persisted config value.
        persistWrites = false
        manager.toggleAutoBubble()
        assertFalse(
            manager.autoBubbleEnabled.value,
            "failed config persistence must roll back autoBubbleEnabled cleanly",
        )
    }

    @Test
    fun `both search dismissals hide the bubble before publishing hidden and reject delayed auto previews`() =
        runBlocking {
            for (byPresentation in listOf(false, true)) {
                val manager = createWindowManager()
                manager.showSearchWindow(WindowTrigger.SHORTCUT)
                manager.showBubbleWindow(42L, requestFocus = false, autoTriggered = true)
                assertTrue(manager.isBubbleWindowVisible())
                // Observe synchronously inside the StateFlow emission, before the hide method returns.
                val visibleAtHide =
                    async(Dispatchers.Unconfined) {
                        manager.searchWindowInfo.first { !it.show }
                        manager.isBubbleWindowVisible()
                    }
                if (byPresentation) {
                    manager.hideSearchWindowIfPresentation(manager.getCurrentSearchWindowInfo().presentationId)
                } else {
                    manager.hideSearchWindow()
                }
                assertFalse(visibleAtHide.await())
                manager.showBubbleWindow(43L, requestFocus = false, autoTriggered = true)
                assertFalse(manager.isBubbleWindowVisible())
            }
        }

    @Test
    @OptIn(InternalComposeUiApi::class)
    fun `only macOS command W without additional modifiers hides the main window`() {
        val manager = createWindowManager()
        manager.showMainWindow(WindowTrigger.MENU)

        fun press(
            mac: Boolean = true,
            type: KeyEventType = KeyEventType.KeyDown,
            key: Key = Key.W,
            meta: Boolean = true,
            shift: Boolean = false,
            alt: Boolean = false,
            ctrl: Boolean = false,
            hasBlockingModal: Boolean = false,
        ): Boolean {
            val event =
                KeyEvent(
                    key,
                    type,
                    isMetaPressed = meta,
                    isShiftPressed = shift,
                    isAltPressed = alt,
                    isCtrlPressed = ctrl,
                )
            return handleMainWindowCloseShortcut(
                isMac = mac,
                event = event,
                hideMainWindow = manager::hideMainWindow,
                hasBlockingModal = hasBlockingModal,
            )
        }

        assertFalse(press(mac = false))
        assertFalse(press(type = KeyEventType.KeyUp))
        assertFalse(press(key = Key.Q))
        assertFalse(press(meta = false))
        assertFalse(press(shift = true))
        assertFalse(press(alt = true))
        assertFalse(press(ctrl = true))
        assertFalse(press(hasBlockingModal = true))
        assertTrue(manager.getCurrentMainWindowInfo().show)
        assertTrue(press())
        assertFalse(manager.getCurrentMainWindowInfo().show)
    }

    @Test
    fun `hideSearchWindowIfPresentation with stale presentationId does not hide a newer presentation bubble`() {
        val manager = createWindowManager()

        manager.showSearchWindow(WindowTrigger.SHORTCUT)
        val stalePresentation = manager.getCurrentSearchWindowInfo().presentationId
        manager.showSearchWindow(WindowTrigger.SHORTCUT)
        val activePresentation = manager.getCurrentSearchWindowInfo().presentationId
        manager.showBubbleWindow(pasteId = 40L)
        assertTrue(manager.isBubbleWindowVisible())

        manager.hideSearchWindowIfPresentation(stalePresentation)
        assertTrue(manager.getCurrentSearchWindowInfo().show)
        assertTrue(manager.isBubbleWindowVisible(), "stale presentation hide must not close newer presentation bubble")

        manager.hideSearchWindowIfPresentation(activePresentation)
        assertFalse(manager.getCurrentSearchWindowInfo().show)
        assertFalse(manager.isBubbleWindowVisible())
    }

    @Test
    fun `MacAccessibilityPromptCooldown suppresses repeated prompts within 30s and allows again after cooldown`() {
        var nowMillis = 1_000L
        val cooldown =
            MacAccessibilityPromptCooldown(
                cooldownMillis = MacAccessibilityPromptCooldown.DEFAULT_COOLDOWN_MILLIS,
                clockMillis = { nowMillis },
            )

        assertTrue(cooldown.tryAcquirePrompt(), "first blocked paste must trigger Accessibility prompt")
        nowMillis += 1_000L
        assertFalse(cooldown.tryAcquirePrompt(), "retry within 30s must not re-prompt")
        nowMillis += 28_999L
        assertFalse(cooldown.tryAcquirePrompt(), "retry at 29.999s must still stay within cooldown")
        nowMillis += 1L
        assertTrue(cooldown.tryAcquirePrompt(), "retry at >= 30s must prompt again")
        nowMillis += 10_000L
        assertFalse(cooldown.tryAcquirePrompt(), "cooldown must reset from the latest prompt timestamp")
    }
}

package com.destroyedteam.nemessixpaste.ui.paste.inspector

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.DesktopPasteMenuService
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.extract.ExtractedSubItem
import com.destroyedteam.nemessixpaste.paste.extract.SubItemKind
import com.destroyedteam.nemessixpaste.paste.extract.SubItemPayload
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.NemessixPasteColor
import com.destroyedteam.nemessixpaste.ui.theme.ThemeExt
import com.destroyedteam.nemessixpaste.ui.theme.ThemeState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.jetbrains.skia.EncodedImageFormat
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import java.awt.event.KeyEvent.KEY_LOCATION_UNKNOWN
import java.awt.event.KeyEvent.VK_ENTER
import java.io.File
import java.util.Base64
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class InspectorUiRenderAndInteractionTest {

    private val tinyPng =
        Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        )

    private fun copywriterFor(lang: String): GlobalCopywriter {
        val catalog = DesktopCopywriter(lang)
        return mockk {
            every { getText(any()) } answers { catalog.getText(firstArg()) }
        }
    }

    @Test
    fun `BigBangPanel renders in light and dark modes, selects entity tokens, and triggers copy and paste`() {
        val sample = "验证码：518290，查看 https://github.com/DestroyedTeam/NemessixPaste 的 getPasteItem 函数"
        for (lang in listOf("zh", "en")) {
            for (dark in listOf(false, true)) {
                var copiedText: String? = null
                var pastedText: String? = null
                val cw = copywriterFor(lang)
                val theme = ThemeState.createThemeState(NemessixPasteColor, false, dark, false)
                val scene =
                    edt {
                        ImageComposeScene(width = 516, height = 290, density = Density(1f)) {
                            CompositionLocalProvider(
                                LocalThemeState provides theme,
                                LocalThemeExtState provides ThemeExt.buildThemeExt(dark),
                            ) {
                                MaterialTheme(colorScheme = theme.colorScheme) {
                                    Surface(
                                        modifier = Modifier.fillMaxSize(),
                                        color = AppUIColors.searchCardBackground,
                                    ) {
                                        Box(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                                            BigBangPanel(
                                                sourceText = sample,
                                                copywriter = cw,
                                                isMac = true,
                                                onPaste = { pastedText = it },
                                                onCopy = { copiedText = it },
                                                onSaveAsClip = {},
                                                onOpenUrl = {},
                                                onClose = {},
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                try {
                    await(scene) { findByTag(scene, "bigbang_entity_OTP_CODE") != null }
                    edt {
                        // Click OTP entity pill -> selects 518290
                        val otpPill = assertNotNull(findByTag(scene, "bigbang_entity_OTP_CODE"))
                        assertTrue(otpPill.boundsInRoot.width > 0f)
                        click(otpPill)
                    }
                    await(scene) {
                        val preview = findByTag(scene, "bigbang_preview_text")
                        preview != null && nodeText(preview).contains("518290")
                    }
                    edt {
                        // Also select URL entity pill -> preview includes both 518290 and URL
                        val urlPill = assertNotNull(findByTag(scene, "bigbang_entity_URL"))
                        click(urlPill)
                    }
                    await(scene) {
                        val preview = findByTag(scene, "bigbang_preview_text")
                        preview != null && nodeText(preview).contains("github.com")
                    }
                    edt {
                        // Advance frame clock past the 130ms chip/pill color transition so visual proof captures steady state.
                        val settledTime = System.nanoTime() + 250_000_000L
                        scene.render(settledTime).close()
                        val outDir = File("build/reports/vnext-ui").apply { mkdirs() }
                        scene.render(settledTime + 16_000_000L).use { img ->
                            img.encodeToData(EncodedImageFormat.PNG)!!.use { encoded ->
                                File(outDir, "bigbang-$lang-${if (dark) "dark" else "light"}.png")
                                    .writeBytes(encoded.bytes)
                            }
                        }
                        click(assertNotNull(findByTag(scene, "bigbang_copy_btn")))
                        click(assertNotNull(findByTag(scene, "bigbang_paste_btn")))
                    }
                    assertNotNull(copiedText)
                    assertTrue(copiedText.contains("518290"))
                    assertTrue(copiedText.contains("https://github.com/DestroyedTeam/NemessixPaste"))
                    assertEquals(copiedText, pastedText)
                } finally {
                    edt { scene.close() }
                }
            }
        }
    }

    @Test
    fun `SubItemInspectorPanel filters categories and invokes granular copy and save callbacks`() {
        val items =
            listOf(
                ExtractedSubItem(
                    id = "img-1",
                    kind = SubItemKind.IMAGE,
                    displayName = "screenshot.png",
                    extension = "png",
                    sizeBytes = tinyPng.size.toLong(),
                    sourceLabel = "RTFD",
                    payload = SubItemPayload.InMemoryBytes(tinyPng, "image/png"),
                ),
                ExtractedSubItem(
                    id = "txt-1",
                    kind = SubItemKind.TEXT,
                    displayName = "Text from RTFD.txt",
                    extension = "txt",
                    sizeBytes = 24L,
                    sourceLabel = "RTFD",
                    payload = SubItemPayload.TextContent("RTF 混排正文内容"),
                ),
                ExtractedSubItem(
                    id = "lnk-1",
                    kind = SubItemKind.LINK,
                    displayName = "NemessixPaste Repo",
                    extension = null,
                    sizeBytes = null,
                    sourceLabel = "HTML Link",
                    payload = SubItemPayload.RemoteUrl("https://github.com/DestroyedTeam/NemessixPaste"),
                ),
            )
        var savedItem: ExtractedSubItem? = null
        var copiedItems: List<ExtractedSubItem>? = null
        var splitText: String? = null

        val cw = copywriterFor("zh")
        val darkTheme = ThemeState.createThemeState(NemessixPasteColor, false, true, false)
        val scene =
            edt {
                ImageComposeScene(width = 516, height = 328, density = Density(1f)) {
                    CompositionLocalProvider(
                        LocalThemeState provides darkTheme,
                        LocalThemeExtState provides ThemeExt.buildThemeExt(true),
                    ) {
                        MaterialTheme(colorScheme = darkTheme.colorScheme) {
                            Surface(
                                modifier = Modifier.fillMaxSize(),
                                color = AppUIColors.searchCardBackground,
                            ) {
                                Box(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                                    SubItemInspectorPanel(
                                        subItems = items,
                                        copywriter = cw,
                                        onCopySubItems = { copiedItems = it },
                                        onSaveSubItemAs = { savedItem = it },
                                        onSaveSubItemsToFolder = {},
                                        onOpenSubItem = {},
                                        onSplitWordsText = { splitText = it },
                                        onOcrAndSplitWords = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
        try {
            await(scene) { findByTag(scene, "subitem_row_img-1") != null }
            edt {
                val outDir = File("build/reports/vnext-ui").apply { mkdirs() }
                scene.render(System.nanoTime()).use { img ->
                    img.encodeToData(EncodedImageFormat.PNG)!!.use { encoded ->
                        File(outDir, "subitems-zh-dark.png").writeBytes(encoded.bytes)
                    }
                }
                click(assertNotNull(findByTag(scene, "subitem_save_img-1")))
                click(assertNotNull(findByTag(scene, "subitem_copy_img-1")))
                click(assertNotNull(findByTag(scene, "subitem_split_txt-1")))
                click(assertNotNull(findByTag(scene, "subitem_filter_IMAGES")))
            }
            await(scene) { findByTag(scene, "subitem_row_lnk-1") == null }
            assertEquals("img-1", savedItem?.id)
            assertEquals(listOf("img-1"), copiedItems?.map { it.id })
            assertEquals("RTF 混排正文内容", splitText)
        } finally {
            edt { scene.close() }
        }
    }

    @Test
    fun `BigBangPanel 0-selection Enter, NumPadEnter, and Cmd+C or Ctrl+C work via auto-acquired focus`() {
        val sample = "Fallback full text 518290"
        for (isMac in listOf(true, false)) {
            var copiedText: String? = null
            val pastedEvents = mutableListOf<Pair<String, Boolean>>()
            val focused = mutableStateOf(!isMac)
            val windowInfo =
                object : WindowInfo {
                    override val isWindowFocused: Boolean get() = focused.value
                }
            val cw = copywriterFor("en")
            val theme = ThemeState.createThemeState(NemessixPasteColor, false, true, false)
            val scene =
                edt {
                    ImageComposeScene(width = 516, height = 290, density = Density(1f)) {
                        CompositionLocalProvider(
                            LocalWindowInfo provides windowInfo,
                            LocalThemeState provides theme,
                            LocalThemeExtState provides ThemeExt.buildThemeExt(true),
                        ) {
                            MaterialTheme(colorScheme = theme.colorScheme) {
                                Surface(
                                    modifier = Modifier.fillMaxSize(),
                                    color = AppUIColors.searchCardBackground,
                                ) {
                                    Box(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                                        BigBangPanel(
                                            sourceText = sample,
                                            requestInitialFocus = !isMac,
                                            copywriter = cw,
                                            isMac = isMac,
                                            onPaste = { pastedEvents += it to false },
                                            onPasteWithSelectionState = { text, hasSelection ->
                                                pastedEvents += text to hasSelection
                                            },
                                            onCopy = { copiedText = it },
                                            onSaveAsClip = {},
                                            onOpenUrl = {},
                                            onClose = {},
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            try {
                await(scene) { findByTag(scene, "bigbang_paste_btn") != null }
                edt {
                    // A passive macOS bubble only takes panel focus when the window becomes key.
                    focused.value = true
                    Snapshot.sendApplyNotifications()
                    scene.render(System.nanoTime()).close()
                    scene.render(System.nanoTime()).close()
                    assertTrue(
                        scene.sendKeyEvent(
                            KeyEvent(
                                Key.C,
                                KeyEventType.KeyDown,
                                isMetaPressed = isMac,
                                isCtrlPressed = !isMac,
                            ),
                        ),
                    )
                    assertTrue(scene.sendKeyEvent(KeyEvent(Key.Enter, KeyEventType.KeyDown)))
                    assertTrue(scene.sendKeyEvent(KeyEvent(Key.NumPadEnter, KeyEventType.KeyDown)))
                    val unknownEnter = Key(VK_ENTER, KEY_LOCATION_UNKNOWN)
                    assertTrue(scene.sendKeyEvent(KeyEvent(unknownEnter, KeyEventType.KeyDown)))
                }
                assertEquals(sample, copiedText, "0-selection Copy shortcut (isMac=$isMac) must copy full sourceText")
                assertEquals(
                    listOf(sample to false, sample to false, sample to false),
                    pastedEvents,
                    "0-selection Enter and NumPadEnter (isMac=$isMac) must paste full sourceText with hasSelection=false",
                )
            } finally {
                edt { scene.close() }
            }
        }
    }

    @Test
    fun `resolveBigBangPasteTarget prefers original item on 0-selection and plain text when selected or overridden`() {
        assertEquals(
            BigBangPasteTarget.OriginalItem,
            resolveBigBangPasteTarget(
                activeText = "hello world",
                hasSelection = false,
                hasOverriddenText = false,
                hasOriginalItem = true,
            ),
        )
        assertEquals(
            BigBangPasteTarget.PlainText("hello"),
            resolveBigBangPasteTarget(
                activeText = "hello",
                hasSelection = true,
                hasOverriddenText = false,
                hasOriginalItem = true,
            ),
        )
        assertEquals(
            BigBangPasteTarget.PlainText("ocr text"),
            resolveBigBangPasteTarget(
                activeText = "ocr text",
                hasSelection = false,
                hasOverriddenText = true,
                hasOriginalItem = true,
            ),
        )
        assertEquals(
            BigBangPasteTarget.PlainText("hello world"),
            resolveBigBangPasteTarget(
                activeText = "hello world",
                hasSelection = false,
                hasOverriddenText = false,
                hasOriginalItem = false,
            ),
        )
    }

    @Test
    fun `Bubble BigBangContentView pastes original item without prematurely calling hideBubbleWindow`() {
        val sample = "Original rich card text"
        val pasteItem = createTextPasteItem(text = sample)
        val pasteData =
            PasteData(
                id = 77L,
                appInstanceId = "test",
                pasteAppearItem = pasteItem,
                pasteCollection = PasteCollection(emptyList()),
                pasteType = PasteType.TEXT_TYPE.type,
                size = pasteItem.size,
                hash = pasteItem.hash,
                pasteState = PasteState.LOADED,
            )
        val events = mutableListOf<String>()
        val cw = copywriterFor("en")
        val menuService =
            mockk<DesktopPasteMenuService>(relaxed = true) {
                every { quickPasteFromSearchWindow(pasteData) } answers { events += "quickPasteFromSearchWindow" }
                every { quickPastePlainText(any(), any()) } answers { events += "quickPastePlainText" }
            }
        val appWindowManager =
            mockk<DesktopAppWindowManager>(relaxed = true) {
                every { hideBubbleWindow() } answers { events += "hideBubbleWindow" }
            }
        val inspectorCache =
            mockk<InspectorAnalysisCache>(relaxed = true) {
                every { tokenCache } returns InspectorAnalysisCache.sharedFallbackTokenCache
            }
        val platform = Platform(Platform.MACOS, "arm64", 64, "15")

        stopKoin()
        startKoin {
            modules(
                module {
                    single<GlobalCopywriter> { cw }
                    single<DesktopPasteMenuService> { menuService }
                    single<DesktopAppWindowManager> { appWindowManager }
                    single<InspectorAnalysisCache> { inspectorCache }
                    single<Platform> { platform }
                },
            )
        }
        val theme = ThemeState.createThemeState(NemessixPasteColor, false, true, false)
        val scene =
            edt {
                ImageComposeScene(width = 516, height = 290, density = Density(1f)) {
                    CompositionLocalProvider(
                        LocalThemeState provides theme,
                        LocalThemeExtState provides ThemeExt.buildThemeExt(true),
                    ) {
                        MaterialTheme(colorScheme = theme.colorScheme) {
                            BigBangContentView(
                                sourceText = sample,
                                fromSearchWindow = true,
                                pasteData = pasteData,
                                hasOverriddenText = false,
                            )
                        }
                    }
                }
            }
        try {
            await(scene) { findByTag(scene, "bigbang_paste_btn") != null }
            edt {
                click(assertNotNull(findByTag(scene, "bigbang_paste_btn")))
            }
            assertEquals(
                listOf("quickPasteFromSearchWindow"),
                events,
                "Bubble paste must freeze and invoke search paste without prematurely hiding BubbleWindow",
            )
            verify(exactly = 0) { appWindowManager.hideBubbleWindow() }
        } finally {
            edt { scene.close() }
            stopKoin()
        }
    }

    @Test
    fun `MainWindow BigBangContentView pastes original item via main window and hides bubble`() {
        val sample = "Main window rich card text"
        val pasteItem = createTextPasteItem(text = sample)
        val pasteData =
            PasteData(
                id = 78L,
                appInstanceId = "test",
                pasteAppearItem = pasteItem,
                pasteCollection = PasteCollection(emptyList()),
                pasteType = PasteType.TEXT_TYPE.type,
                size = pasteItem.size,
                hash = pasteItem.hash,
                pasteState = PasteState.LOADED,
            )
        val events = mutableListOf<String>()
        val cw = copywriterFor("en")
        val menuService =
            mockk<DesktopPasteMenuService>(relaxed = true) {
                every { quickPasteFromMainWindow(pasteData) } answers { events += "quickPasteFromMainWindow" }
                every { quickPasteFromSearchWindow(any()) } answers { events += "quickPasteFromSearchWindow" }
                every { quickPastePlainText(any(), any()) } answers { events += "quickPastePlainText" }
            }
        val appWindowManager =
            mockk<DesktopAppWindowManager>(relaxed = true) {
                every { hideBubbleWindow() } answers { events += "hideBubbleWindow" }
            }
        val inspectorCache =
            mockk<InspectorAnalysisCache>(relaxed = true) {
                every { tokenCache } returns InspectorAnalysisCache.sharedFallbackTokenCache
            }
        val platform = Platform(Platform.MACOS, "arm64", 64, "15")

        stopKoin()
        startKoin {
            modules(
                module {
                    single<GlobalCopywriter> { cw }
                    single<DesktopPasteMenuService> { menuService }
                    single<DesktopAppWindowManager> { appWindowManager }
                    single<InspectorAnalysisCache> { inspectorCache }
                    single<Platform> { platform }
                },
            )
        }
        val theme = ThemeState.createThemeState(NemessixPasteColor, false, true, false)
        val scene =
            edt {
                ImageComposeScene(width = 516, height = 290, density = Density(1f)) {
                    CompositionLocalProvider(
                        LocalThemeState provides theme,
                        LocalThemeExtState provides ThemeExt.buildThemeExt(true),
                    ) {
                        MaterialTheme(colorScheme = theme.colorScheme) {
                            BigBangContentView(
                                sourceText = sample,
                                fromSearchWindow = false,
                                pasteData = pasteData,
                                hasOverriddenText = false,
                            )
                        }
                    }
                }
            }
        try {
            await(scene) { findByTag(scene, "bigbang_paste_btn") != null }
            edt {
                click(assertNotNull(findByTag(scene, "bigbang_paste_btn")))
            }
            assertEquals(
                listOf("quickPasteFromMainWindow", "hideBubbleWindow"),
                events,
                "MainWindow BigBang paste must use quickPasteFromMainWindow and dismiss BubbleWindow locally",
            )
        } finally {
            edt { scene.close() }
            stopKoin()
        }
    }

    @Test
    fun `SubItemInspectorView dismisses bubble only when fromSearchWindow is false`() {
        val pasteItem = createTextPasteItem(text = "Inspector card")
        val pasteData =
            PasteData(
                id = 79L,
                appInstanceId = "test",
                pasteAppearItem = pasteItem,
                pasteCollection = PasteCollection(emptyList()),
                pasteType = PasteType.TEXT_TYPE.type,
                size = pasteItem.size,
                hash = pasteItem.hash,
                pasteState = PasteState.LOADED,
            )
        val subItems =
            listOf(
                ExtractedSubItem(
                    id = "txt-1",
                    kind = SubItemKind.TEXT,
                    displayName = "Note.txt",
                    extension = "txt",
                    sizeBytes = 12L,
                    sourceLabel = "Text",
                    payload = SubItemPayload.TextContent("Hello subitem"),
                ),
            )
        val snapshot =
            InspectorCardSnapshot(
                pasteId = pasteData.id,
                hash = pasteData.hash,
                bigBangText = "Inspector card",
                subItems = subItems,
                autoBubbleTab = null,
            )

        for (fromSearchWindow in listOf(false, true)) {
            val events = mutableListOf<String>()
            val cw = copywriterFor("en")
            val menuService =
                mockk<DesktopPasteMenuService>(relaxed = true) {
                    every { quickPasteFromMainWindow(pasteData) } answers { events += "quickPasteFromMainWindow" }
                    every { quickPasteFromSearchWindow(pasteData) } answers { events += "quickPasteFromSearchWindow" }
                    every { pasteExtractedSubItems(any(), any()) } answers {
                        events += "pasteExtractedSubItems:${secondArg<Boolean>()}"
                    }
                }
            val appWindowManager =
                mockk<DesktopAppWindowManager>(relaxed = true) {
                    every { hideBubbleWindow() } answers { events += "hideBubbleWindow" }
                }
            val inspectorCache =
                mockk<InspectorAnalysisCache>(relaxed = true) {
                    every { peekCard(pasteData.id, pasteData.hash) } returns snapshot
                }

            stopKoin()
            startKoin {
                modules(
                    module {
                        single<GlobalCopywriter> { cw }
                        single<DesktopPasteMenuService> { menuService }
                        single<DesktopAppWindowManager> { appWindowManager }
                        single<InspectorAnalysisCache> { inspectorCache }
                    },
                )
            }
            val theme = ThemeState.createThemeState(NemessixPasteColor, false, true, false)
            val scene =
                edt {
                    ImageComposeScene(width = 516, height = 328, density = Density(1f)) {
                        CompositionLocalProvider(
                            LocalThemeState provides theme,
                            LocalThemeExtState provides ThemeExt.buildThemeExt(true),
                        ) {
                            MaterialTheme(colorScheme = theme.colorScheme) {
                                SubItemInspectorView(
                                    pasteData = pasteData,
                                    onOpenBigBangWithText = {},
                                    fromSearchWindow = fromSearchWindow,
                                )
                            }
                        }
                    }
                }
            try {
                await(scene) { findByTag(scene, "subitem_paste_selected") != null }
                edt {
                    click(assertNotNull(findByTag(scene, "subitem_paste_selected")))
                }
                edt {
                    click(assertNotNull(findByTag(scene, "subitem_row_txt-1")))
                    scene.render(System.nanoTime()).close()
                    click(assertNotNull(findByTag(scene, "subitem_paste_selected")))
                }
                if (fromSearchWindow) {
                    assertEquals(
                        listOf("quickPasteFromSearchWindow", "pasteExtractedSubItems:true"),
                        events,
                        "SearchWindow SubItem paste must not call hideBubbleWindow prematurely",
                    )
                    verify(exactly = 0) { appWindowManager.hideBubbleWindow() }
                } else {
                    assertEquals(
                        listOf(
                            "quickPasteFromMainWindow",
                            "hideBubbleWindow",
                            "pasteExtractedSubItems:false",
                            "hideBubbleWindow",
                        ),
                        events,
                        "MainWindow SubItem paste must dismiss BubbleWindow locally",
                    )
                }
            } finally {
                edt { scene.close() }
                stopKoin()
            }
        }
    }

    @Test
    fun `SubItemInspectorPanel Paste triggers whole item on 0-selection and selected sub-items when checked`() {
        val items =
            listOf(
                ExtractedSubItem(
                    id = "txt-1",
                    kind = SubItemKind.TEXT,
                    displayName = "Note.txt",
                    extension = "txt",
                    sizeBytes = 12L,
                    sourceLabel = "Text",
                    payload = SubItemPayload.TextContent("Hello subitem"),
                ),
                ExtractedSubItem(
                    id = "lnk-1",
                    kind = SubItemKind.LINK,
                    displayName = "Repo",
                    extension = null,
                    sizeBytes = null,
                    sourceLabel = "Link",
                    payload = SubItemPayload.RemoteUrl("https://example.com"),
                ),
            )
        var wholePastedCount = 0
        var pastedSubItems: List<ExtractedSubItem>? = null
        val cw = copywriterFor("en")
        val darkTheme = ThemeState.createThemeState(NemessixPasteColor, false, true, false)
        val scene =
            edt {
                ImageComposeScene(width = 516, height = 328, density = Density(1f)) {
                    CompositionLocalProvider(
                        LocalThemeState provides darkTheme,
                        LocalThemeExtState provides ThemeExt.buildThemeExt(true),
                    ) {
                        MaterialTheme(colorScheme = darkTheme.colorScheme) {
                            Surface(
                                modifier = Modifier.fillMaxSize(),
                                color = AppUIColors.searchCardBackground,
                            ) {
                                Box(modifier = Modifier.fillMaxSize().padding(14.dp)) {
                                    SubItemInspectorPanel(
                                        subItems = items,
                                        copywriter = cw,
                                        onCopySubItems = {},
                                        onPasteSubItems = { pastedSubItems = it },
                                        onPasteWholeItem = { wholePastedCount++ },
                                        onSaveSubItemAs = {},
                                        onSaveSubItemsToFolder = {},
                                        onOpenSubItem = {},
                                        onSplitWordsText = {},
                                        onOcrAndSplitWords = {},
                                    )
                                }
                            }
                        }
                    }
                }
            }
        try {
            await(scene) { findByTag(scene, "subitem_paste_selected") != null }
            edt {
                // 0-selection on ALL tab pastes the whole original item.
                click(assertNotNull(findByTag(scene, "subitem_paste_selected")))
            }
            assertEquals(1, wholePastedCount)
            assertEquals(null, pastedSubItems)

            edt {
                // Checking a specific sub-item switches Paste to the selected sub-item(s).
                click(assertNotNull(findByTag(scene, "subitem_row_txt-1")))
                scene.render(System.nanoTime()).close()
                click(assertNotNull(findByTag(scene, "subitem_paste_selected")))
            }
            assertEquals(1, wholePastedCount)
            assertEquals(listOf("txt-1"), pastedSubItems?.map { it.id })
        } finally {
            edt { scene.close() }
        }
    }

    private fun <T> edt(block: () -> T): T {
        var result: T? = null
        var error: Throwable? = null
        SwingUtilities.invokeAndWait {
            try {
                result = block()
            } catch (t: Throwable) {
                error = t
            }
        }
        error?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun await(
        scene: ImageComposeScene,
        predicate: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + 4_000_000_000L
        while (System.nanoTime() < deadline) {
            val matched =
                edt {
                    Snapshot.sendApplyNotifications()
                    scene.render(System.nanoTime()).close()
                    predicate()
                }
            if (matched) return
            Thread.sleep(16)
        }
        error("Timed out awaiting Compose scene condition")
    }

    private fun allNodes(scene: ImageComposeScene): List<SemanticsNode> {
        val out = mutableListOf<SemanticsNode>()

        fun visit(node: SemanticsNode) {
            out.add(node)
            node.children.forEach(::visit)
        }
        scene.semanticsOwners.forEach { owner -> visit(owner.unmergedRootSemanticsNode) }
        return out
    }

    private fun findByTag(
        scene: ImageComposeScene,
        tag: String,
    ): SemanticsNode? = allNodes(scene).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun nodeText(node: SemanticsNode): String =
        node.config
            .getOrNull(SemanticsProperties.Text)
            .orEmpty()
            .joinToString("") { it.text }

    private fun click(node: SemanticsNode) {
        val action =
            generateSequence(node) { it.parent }
                .firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick) }
        assertNotNull(action, "Node has no clickable ancestor")
        action.action?.invoke()
    }
}

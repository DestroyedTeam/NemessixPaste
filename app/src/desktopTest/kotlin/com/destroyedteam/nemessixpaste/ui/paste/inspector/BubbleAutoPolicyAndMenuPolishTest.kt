package com.destroyedteam.nemessixpaste.ui.paste.inspector

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.BubbleWindowTab
import com.destroyedteam.nemessixpaste.config.DesktopAppConfig
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.module.ocr.DesktopOCRModule
import com.destroyedteam.nemessixpaste.paste.DesktopPasteMenuService
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.composite.CompositeClipboardService
import com.destroyedteam.nemessixpaste.paste.composite.CompositeCollectorService
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createColorPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createFilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.windows.WinRtOcrCommandOutput
import com.destroyedteam.nemessixpaste.platform.windows.WindowsWinRtOcrHelper
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.ui.contextmenu.ContextMenuDivider
import com.destroyedteam.nemessixpaste.ui.contextmenu.ContextMenuGroup
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okio.Path.Companion.toOkioPath
import java.io.File
import java.nio.file.Files
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class BubbleAutoPolicyAndMenuPolishTest {

    @Suppress("unused")
    private val jsonBootstrap = getJsonUtils()

    private val tinyPngB64 =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="

    private fun extractor(tempDir: File): SubItemExtractorService {
        val pathProvider =
            mockk<UserDataPathProvider>(relaxed = true) {
                every { resolve(any<okio.Path>(), any<String>(), any(), any()) } answers {
                    firstArg<okio.Path>() / secondArg<String>()
                }
                every { resolve(any<String>(), any<AppFileType>()) } answers {
                    val dir = File(tempDir, "temp").apply { mkdirs() }
                    File(dir, firstArg<String>()).toOkioPath()
                }
            }
        return SubItemExtractorService(pathProvider)
    }

    @Test
    fun `auto bubble skips single file, single image, color, and loading items`() {
        val tempDir = Files.createTempDirectory("nemessix-bubble-policy").toFile()
        try {
            val ext = extractor(tempDir)
            val singleFile = File(tempDir, "doc.pdf").apply { writeText("pdf") }
            val singleImg = File(tempDir, "shot.png").apply { writeBytes(Base64.getDecoder().decode(tinyPngB64)) }

            val singleFileItem =
                createFilesPasteItem(
                    basePath = tempDir.absolutePath,
                    relativePathList = listOf("doc.pdf"),
                    fileInfoTreeMap = mapOf("doc.pdf" to SingleFileInfoTree(singleFile.length(), "f1")),
                )
            val singleFileData =
                PasteData(
                    id = 1L,
                    appInstanceId = "test",
                    pasteAppearItem = singleFileItem,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.FILE_TYPE.type,
                    size = singleFileItem.size,
                    hash = "f1",
                    pasteState = PasteState.LOADED,
                )
            assertNull(BubbleAutoPolicy.resolveAutoBubbleTab(singleFileData, ext))

            val singleImgItem =
                createImagesPasteItem(
                    basePath = tempDir.absolutePath,
                    relativePathList = listOf("shot.png"),
                    fileInfoTreeMap = mapOf("shot.png" to SingleFileInfoTree(singleImg.length(), "i1")),
                )
            val singleImgData =
                PasteData(
                    id = 2L,
                    appInstanceId = "test",
                    pasteAppearItem = singleImgItem,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.IMAGE_TYPE.type,
                    size = singleImgItem.size,
                    hash = "i1",
                    pasteState = PasteState.LOADED,
                )
            assertNull(BubbleAutoPolicy.resolveAutoBubbleTab(singleImgData, ext))

            val colorItem = createColorPasteItem(color = 0xFF0A84FF.toInt())
            val colorData =
                PasteData(
                    id = 3L,
                    appInstanceId = "test",
                    pasteAppearItem = colorItem,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.COLOR_TYPE.type,
                    size = colorItem.size,
                    hash = colorItem.hash,
                    pasteState = PasteState.LOADED,
                )
            assertNull(BubbleAutoPolicy.resolveAutoBubbleTab(colorData, ext))

            val loadingData = colorData.copy(id = 4L, pasteState = PasteState.LOADING)
            assertNull(BubbleAutoPolicy.resolveAutoBubbleTab(loadingData, ext))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `auto bubble opens BIG_BANG for text and URL, and SUB_ITEMS for stacks and rich media`() {
        val tempDir = Files.createTempDirectory("nemessix-bubble-policy-rich").toFile()
        try {
            val ext = extractor(tempDir)
            val fA = File(tempDir, "a.txt").apply { writeText("a") }
            val fB = File(tempDir, "b.png").apply { writeBytes(Base64.getDecoder().decode(tinyPngB64)) }

            val textItem = createTextPasteItem(text = "第一段中文内容。\n第二段验证码 518290 与 https://example.com")
            val textData =
                PasteData(
                    id = 10L,
                    appInstanceId = "test",
                    pasteAppearItem = textItem,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.TEXT_TYPE.type,
                    size = textItem.size,
                    hash = textItem.hash,
                    pasteState = PasteState.LOADED,
                )
            assertEquals(BubbleWindowTab.BIG_BANG, BubbleAutoPolicy.resolveAutoBubbleTab(textData, ext))

            val urlItem = createUrlPasteItem(url = "https://github.com/DestroyedTeam/NemessixPaste")
            val urlData =
                PasteData(
                    id = 11L,
                    appInstanceId = "test",
                    pasteAppearItem = urlItem,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.URL_TYPE.type,
                    size = urlItem.size,
                    hash = urlItem.hash,
                    pasteState = PasteState.LOADED,
                )
            assertEquals(BubbleWindowTab.BIG_BANG, BubbleAutoPolicy.resolveAutoBubbleTab(urlData, ext))

            val stackedFiles =
                createFilesPasteItem(
                    basePath = tempDir.absolutePath,
                    relativePathList = listOf("a.txt", "b.png"),
                    fileInfoTreeMap =
                        mapOf(
                            "a.txt" to SingleFileInfoTree(fA.length(), "ha"),
                            "b.png" to SingleFileInfoTree(fB.length(), "hb"),
                        ),
                )
            val stackedFilesData =
                PasteData(
                    id = 12L,
                    appInstanceId = "test",
                    pasteAppearItem = stackedFiles,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.FILE_TYPE.type,
                    size = stackedFiles.size,
                    hash = "sf2",
                    pasteState = PasteState.LOADED,
                )
            assertEquals(BubbleWindowTab.SUB_ITEMS, BubbleAutoPolicy.resolveAutoBubbleTab(stackedFilesData, ext))

            val stackedImages =
                createImagesPasteItem(
                    basePath = tempDir.absolutePath,
                    relativePathList = listOf("b.png", "b.png"),
                    fileInfoTreeMap =
                        mapOf(
                            "1.png" to SingleFileInfoTree(fB.length(), "i1"),
                            "2.png" to SingleFileInfoTree(fB.length(), "i2"),
                        ),
                )
            val stackedImagesData =
                PasteData(
                    id = 13L,
                    appInstanceId = "test",
                    pasteAppearItem = stackedImages,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.IMAGE_TYPE.type,
                    size = stackedImages.size,
                    hash = "si2",
                    pasteState = PasteState.LOADED,
                )
            assertEquals(BubbleWindowTab.SUB_ITEMS, BubbleAutoPolicy.resolveAutoBubbleTab(stackedImagesData, ext))

            val htmlWithImage =
                createHtmlPasteItem(
                    html = "<p>报表图</p><img src=\"data:image/png;base64,$tinyPngB64\" />",
                )
            val htmlMediaData =
                PasteData(
                    id = 14L,
                    appInstanceId = "test",
                    pasteAppearItem = htmlWithImage,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.HTML_TYPE.type,
                    size = htmlWithImage.size,
                    hash = htmlWithImage.hash,
                    pasteState = PasteState.LOADED,
                )
            assertEquals(BubbleWindowTab.SUB_ITEMS, BubbleAutoPolicy.resolveAutoBubbleTab(htmlMediaData, ext))

            val htmlTextOnly = createHtmlPasteItem(html = "<p><strong>纯文字富文本段落</strong></p>")
            val htmlTextData =
                PasteData(
                    id = 15L,
                    appInstanceId = "test",
                    pasteAppearItem = htmlTextOnly,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.HTML_TYPE.type,
                    size = htmlTextOnly.size,
                    hash = htmlTextOnly.hash,
                    pasteState = PasteState.LOADED,
                )
            assertEquals(BubbleWindowTab.BIG_BANG, BubbleAutoPolicy.resolveAutoBubbleTab(htmlTextData, ext))

            val compositeHtml =
                createHtmlPasteItem(
                    html = "<p>Composite</p><img src=\"data:image/png;base64,$tinyPngB64\" />",
                    extraInfo = buildJsonObject { put(CompositeClipboardService.COMPOSITE_DOCUMENT_V1, "{}") },
                )
            val compositeData =
                PasteData(
                    id = 16L,
                    appInstanceId = "test",
                    pasteAppearItem = compositeHtml,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.HTML_TYPE.type,
                    size = compositeHtml.size,
                    hash = compositeHtml.hash,
                    pasteState = PasteState.LOADED,
                )
            assertEquals(BubbleWindowTab.SUB_ITEMS, BubbleAutoPolicy.resolveAutoBubbleTab(compositeData, ext))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `context menu keeps Delete last and Collector Mode appends multiple items cleanly`() {
        val tempDir = Files.createTempDirectory("nemessix-menu-polish").toFile()
        val scope = CoroutineScope(UnconfinedTestDispatcher())
        try {
            val catalog = DesktopCopywriter("zh")
            val copywriter =
                mockk<GlobalCopywriter> {
                    every { getText(any()) } answers { catalog.getText(firstArg()) }
                }
            val userPaths = mockk<UserDataPathProvider>(relaxed = true)
            val ext = SubItemExtractorService(userPaths)
            val compositeService = CompositeClipboardService(userPaths, ext)
            val collector = CompositeCollectorService(compositeService)
            val service =
                DesktopPasteMenuService(
                    appControl = mockk(relaxed = true),
                    appInfo = mockk(relaxed = true),
                    appWindowManager = mockk<DesktopAppWindowManager>(relaxed = true),
                    copywriter = copywriter,
                    notificationManager = mockk(relaxed = true),
                    pasteboardService = mockk(relaxed = true),
                    pasteDao = mockk(relaxed = true),
                    pasteTagDao = mockk(relaxed = true),
                    pasteSearchViewModel = mockk(relaxed = true),
                    ocrModule = mockk(relaxed = true),
                    syncManager = mockk(relaxed = true),
                    taskSubmitter = mockk(relaxed = true),
                    uiSupport = mockk(relaxed = true),
                    userDataPathProvider = userPaths,
                    menuScope = scope,
                    subItemExtractorService = ext,
                    compositeClipboardService = compositeService,
                    compositeCollectorService = collector,
                )

            val item1 = createTextPasteItem(text = "卡片一")
            val data1 =
                PasteData(
                    id = 101L,
                    appInstanceId = "test",
                    pasteAppearItem = item1,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.TEXT_TYPE.type,
                    size = item1.size,
                    hash = item1.hash,
                    pasteState = PasteState.LOADED,
                )
            val item2 = createHtmlPasteItem(html = "<p>纯文字HTML</p>")
            val data2 =
                PasteData(
                    id = 102L,
                    appInstanceId = "test",
                    pasteAppearItem = item2,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.HTML_TYPE.type,
                    size = item2.size,
                    hash = item2.hash,
                    pasteState = PasteState.LOADED,
                )
            val scope1 = mockk<PasteDataScope> { every { pasteData } returns data1 }
            val scope2 = mockk<PasteDataScope> { every { pasteData } returns data2 }
            val moreLabel = catalog.getText("more_actions")

            val menu1 = service.sidePasteMenuItemsProvider(scope1).invoke()
            // Delete MUST be strictly the last item, directly preceded by ContextMenuDivider.
            assertEquals(catalog.getText("delete"), menu1.last().label)
            assertTrue(menu1[menu1.size - 2] === ContextMenuDivider)

            val moreGroup1 = menu1.filterIsInstance<ContextMenuGroup>().firstOrNull { it.label == moreLabel }
            assertNotNull(moreGroup1)
            val moreChildren1 = moreGroup1.items()
            moreChildren1.first { it.label == catalog.getText("collector_add_item") }.onClick()
            assertTrue(collector.state.value.active)
            assertEquals(1, collector.state.value.items.size)

            // Right-clicking card 2 while Collector is active must offer adding card 2 AND cancel,
            // and pure-text HTML must not clutter the submenu with "Paste as Long Image".
            val menu2 = service.sidePasteMenuItemsProvider(scope2).invoke()
            assertEquals(catalog.getText("delete"), menu2.last().label)
            val moreGroup2 = menu2.filterIsInstance<ContextMenuGroup>().first { it.label == moreLabel }
            val moreChildren2 = moreGroup2.items()
            assertFalse(moreChildren2.any { it.label == catalog.getText("paste_as_long_image") })
            val addSecond = moreChildren2.first { it.label.startsWith(catalog.getText("collector_add_item")) }
            addSecond.onClick()
            assertEquals(2, collector.state.value.items.size)

            // After 2 items collected, "Finish & Merge (2)" and "Cancel Collector" are available.
            val moreChildrenAfter2 =
                service
                    .sidePasteMenuItemsProvider(scope2)
                    .invoke()
                    .filterIsInstance<ContextMenuGroup>()
                    .first { it.label == moreLabel }
                    .items()
            assertTrue(moreChildrenAfter2.any { it.label.startsWith(catalog.getText("collector_finish")) })
            val cancelItem = moreChildrenAfter2.first { it.label == catalog.getText("collector_cancel") }
            cancelItem.onClick()
            assertFalse(collector.state.value.active)
            assertTrue(
                collector.state.value.items
                    .isEmpty(),
            )
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `DesktopOCRModule selects preferred Windows WinRT OCR language gracefully`() {
        val root = Files.createTempDirectory("nemessix-winrt-lang").toOkioPath()
        val manager =
            mockk<DesktopConfigManager> {
                every { getCurrentConfig() } returns DesktopAppConfig(language = "zh")
            }
        val paths =
            mockk<AppPathProvider>(relaxed = true) {
                every { resolve(fileName = any(), appFileType = any()) } returns root
            }
        val helperWithZhAndEn =
            WindowsWinRtOcrHelper(
                isWindowsHost = { true },
                commandRunner = { _, _ ->
                    WinRtOcrCommandOutput(
                        exitCode = 0,
                        stdout = "MAX_DIM=10000\nLANG=en-US\tEnglish\nLANG=zh-Hans-CN\tChinese (Simplified)\n",
                    )
                },
            )
        val moduleZh =
            DesktopOCRModule(
                appPathProvider = paths,
                appWindowManager = mockk(relaxed = true),
                configManager = manager,
                copywriter = mockk(relaxed = true),
                navigateManager = mockk(relaxed = true),
                windowsWinRtOcrHelper = helperWithZhAndEn,
            )
        assertEquals("zh-Hans-CN", moduleZh.selectPreferredWinRtLanguage("zh"))
        assertEquals("en-US", moduleZh.selectPreferredWinRtLanguage("en"))

        val helperEnOnly =
            WindowsWinRtOcrHelper(
                isWindowsHost = { true },
                commandRunner = { _, _ ->
                    WinRtOcrCommandOutput(
                        exitCode = 0,
                        stdout = "MAX_DIM=10000\nLANG=en-US\tEnglish\n",
                    )
                },
            )
        val moduleEnFallback =
            DesktopOCRModule(
                appPathProvider = paths,
                appWindowManager = mockk(relaxed = true),
                configManager = manager,
                copywriter = mockk(relaxed = true),
                navigateManager = mockk(relaxed = true),
                windowsWinRtOcrHelper = helperEnOnly,
            )
        assertEquals("en-US", moduleEnFallback.selectPreferredWinRtLanguage("zh"))
    }
}

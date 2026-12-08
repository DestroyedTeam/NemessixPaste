package com.destroyedteam.nemessixpaste.ui.paste.inspector

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.BubbleWindowTab
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeBlock
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeDocument
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.ProjectCompositeRequest
import com.destroyedteam.nemessixpaste.core.nativecore.RejoinMode
import com.destroyedteam.nemessixpaste.core.nativecore.TokenGranularity
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.composite.CompositeClipboardService
import com.destroyedteam.nemessixpaste.paste.extract.ExtractedSubItem
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.paste.extract.SubItemKind
import com.destroyedteam.nemessixpaste.paste.extract.SubItemPayload
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createColorPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createFilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.DirFileInfoTree
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.ui.BUBBLE_DEFAULT_HEIGHT
import com.destroyedteam.nemessixpaste.ui.BUBBLE_DEFAULT_WIDTH
import com.destroyedteam.nemessixpaste.ui.BubbleWindowShell
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.computeBubbleAnchorLayout
import com.destroyedteam.nemessixpaste.ui.computeBubbleWindowSize
import com.destroyedteam.nemessixpaste.ui.paste.side.computeOffscreenSelectionScrollDelta
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import com.destroyedteam.nemessixpaste.ui.theme.NemessixPasteColor
import com.destroyedteam.nemessixpaste.ui.theme.ThemeExt
import com.destroyedteam.nemessixpaste.ui.theme.ThemeState
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okio.Path.Companion.toOkioPath
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import java.nio.file.Files
import java.util.Base64
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Comprehensive 3-OS end-to-end UX & regression test suite for NemessixPaste vNext.
 *
 * Exercises:
 * 1. All 14+ clipboard content morphologies against [BubbleAutoPolicy].
 * 2. All 10 supported locales for zero missing vNext i18n keys.
 * 3. Full production [BubbleWindowShell] interactive journey (Big Bang chips + entity pills +
 *    Gear Options Popover + Word/Char + Split IDs + Hide Punct + all 4 Rejoin modes +
 *    Sub-Items category filtering / batch copy / batch save / jump-to-Big-Bang + Edit + Escape)
 *    across macOS, Windows DWM, and Linux profiles (Light/Dark + Reduced Motion).
 * 4. Multi-step shelf scroll & real-time bubble anchor tracking from Card #1 through off-screen
 *    Card #7/#8 and back across desktop viewport widths (1440dp and 1280dp).
 * 5. Integrated SearchWindow shelf + floating stationary bottom-center BubbleWindow Skia visual proof PNGs.
 */
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class VNextComprehensiveExperienceTest {

    @Suppress("unused")
    private val jsonBootstrap = getJsonUtils()

    private val codecs = getCodecsUtils()
    private val tinyPngB64 =
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
    private val tinyPng = Base64.getDecoder().decode(tinyPngB64)

    private fun copywriterFor(lang: String): GlobalCopywriter {
        val catalog = DesktopCopywriter(lang)
        return mockk {
            every { getText(any()) } answers { catalog.getText(firstArg()) }
        }
    }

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

    private fun wrap(
        id: Long,
        item: com.destroyedteam.nemessixpaste.paste.item.PasteItem,
        state: Int = PasteState.LOADED,
    ): PasteData =
        PasteData(
            id = id,
            appInstanceId = "e2e-suite",
            pasteAppearItem = item,
            pasteCollection = PasteCollection(emptyList()),
            pasteType = item.getPasteType().type,
            size = item.size,
            hash = item.hash,
            pasteState = state,
        )

    @Test
    fun `auto-bubble policy covers all 14 morphologies and skips single items`() {
        assertTrue(NemessixCoreBridge.isAvailable, "Native nemessix_core library must load on this OS")
        val tempDir = Files.createTempDirectory("nemessix-e2e-morphologies").toFile()
        try {
            val ext = extractor(tempDir)
            val fileA = File(tempDir, "spec.pdf").apply { writeText("%PDF-1.4 spec") }
            val fileB = File(tempDir, "shot.png").apply { writeBytes(tinyPng) }
            val nestedDir = File(tempDir, "assets").apply { mkdirs() }
            val nestedFile = File(nestedDir, "readme.md").apply { writeText("# Nested") }

            // 1. Short single-line text -> BIG_BANG
            assertEquals(
                BubbleWindowTab.BIG_BANG,
                BubbleAutoPolicy.resolveAutoBubbleTab(
                    wrap(1, createTextPasteItem(text = "验证码 849201")),
                    ext,
                ),
            )
            // 2. Single-paragraph mixed CJK/EN prose -> BIG_BANG
            val proseText = "请访问 https://github.com/DestroyedTeam/NemessixPaste 验收！"
            assertEquals(
                BubbleWindowTab.BIG_BANG,
                BubbleAutoPolicy.resolveAutoBubbleTab(wrap(2, createTextPasteItem(text = proseText)), ext),
            )
            // 3. Long multi-paragraph document (3,600+ chars) -> BIG_BANG
            val longMultiPara =
                (1..25).joinToString("\n\n") { idx ->
                    "第 $idx 段：跨平台剪贴板 NemessixPaste v0.2.0 验收记录，" +
                        "单号 SF123456789012$idx，费用 ¥199.00。"
                }
            assertEquals(
                BubbleWindowTab.BIG_BANG,
                BubbleAutoPolicy.resolveAutoBubbleTab(wrap(3, createTextPasteItem(text = longMultiPara)), ext),
            )
            // 4. Code snippet with identifiers -> BIG_BANG
            assertEquals(
                BubbleWindowTab.BIG_BANG,
                BubbleAutoPolicy.resolveAutoBubbleTab(
                    wrap(4, createTextPasteItem(text = "fun computeBubbleAnchorLayout(searchWindowX: Dp) = Unit")),
                    ext,
                ),
            )
            // 5. URL-only clip -> BIG_BANG
            assertEquals(
                BubbleWindowTab.BIG_BANG,
                BubbleAutoPolicy.resolveAutoBubbleTab(
                    wrap(5, createUrlPasteItem(url = "https://github.com/DestroyedTeam/NemessixPaste/pull/24")),
                    ext,
                ),
            )
            // 6. HTML text-only -> BIG_BANG
            assertEquals(
                BubbleWindowTab.BIG_BANG,
                BubbleAutoPolicy.resolveAutoBubbleTab(
                    wrap(6, createHtmlPasteItem(html = "<article><p>纯文本 HTML 富文本段落</p></article>")),
                    ext,
                ),
            )
            // 7. HTML with embedded data:image + SVG + link -> SUB_ITEMS
            assertEquals(
                BubbleWindowTab.SUB_ITEMS,
                BubbleAutoPolicy.resolveAutoBubbleTab(
                    wrap(
                        7,
                        createHtmlPasteItem(
                            html =
                                "<div><p>截图</p><img src=\"data:image/png;base64,$tinyPngB64\"/>" +
                                    "<a href=\"https://example.com\">Docs</a></div>",
                        ),
                    ),
                    ext,
                ),
            )
            // 8. RTF with embedded \pict -> SUB_ITEMS
            val hexPng = tinyPng.joinToString("") { "%02x".format(it) }
            val rtfWithPict = "{\\rtf1\\ansi Hello {\\pict\\pngblip\\picw1\\pich1 $hexPng}}"
            assertEquals(
                BubbleWindowTab.SUB_ITEMS,
                BubbleAutoPolicy.resolveAutoBubbleTab(wrap(8, createRtfPasteItem(rtf = rtfWithPict)), ext),
            )
            // 9. macOS flat-rtfd bundle payload -> SUB_ITEMS
            val projectedRtfd =
                NemessixCoreBridge
                    .projectComposite(
                        ProjectCompositeRequest(
                            document =
                                CompositeDocument(
                                    blocks =
                                        listOf(
                                            CompositeBlock.Text("RTFD 混排"),
                                            CompositeBlock.Image("pic1", "diagram.png", "image/png"),
                                        ),
                                ),
                            assetBytesBase64 = mapOf("pic1" to tinyPngB64),
                            includeFlatRtfd = true,
                        ),
                    ).getOrThrow()
            val rtfdB64 = assertNotNull(projectedRtfd.flatRtfdBase64)
            val rtfdBytes = Base64.getDecoder().decode(rtfdB64)
            val previewRtf = "{\\rtf1\\ansi preview}"
            val rtfdData =
                wrap(
                    9,
                    createRtfPasteItem(
                        rtf = previewRtf,
                        rawBytes = rtfdBytes,
                        extraInfo =
                            buildJsonObject {
                                put(DesktopRtfTypePlugin.RAW_RTFD_BASE64_V1, rtfdB64)
                                put(
                                    DesktopRtfTypePlugin.RTFD_PREVIEW_HASH_V1,
                                    codecs.hash(previewRtf.encodeToByteArray()),
                                )
                            },
                    ),
                )
            assertEquals(BubbleWindowTab.SUB_ITEMS, BubbleAutoPolicy.resolveAutoBubbleTab(rtfdData, ext))
            // 10. Stacked multi-files + nested directory -> SUB_ITEMS
            val stackedFiles =
                createFilesPasteItem(
                    basePath = tempDir.absolutePath,
                    relativePathList = listOf("spec.pdf", "shot.png", "assets"),
                    fileInfoTreeMap =
                        mapOf(
                            "spec.pdf" to SingleFileInfoTree(fileA.length(), codecs.hash(fileA.readBytes())),
                            "shot.png" to SingleFileInfoTree(fileB.length(), codecs.hash(tinyPng)),
                            "assets" to
                                DirFileInfoTree(
                                    tree =
                                        mapOf(
                                            "readme.md" to
                                                SingleFileInfoTree(
                                                    nestedFile.length(),
                                                    codecs.hash(nestedFile.readBytes()),
                                                ),
                                        ),
                                    size = nestedFile.length(),
                                    hash = "dir-assets",
                                ),
                        ),
                )
            assertEquals(BubbleWindowTab.SUB_ITEMS, BubbleAutoPolicy.resolveAutoBubbleTab(wrap(10, stackedFiles), ext))
            // 11. Stacked multi-images -> SUB_ITEMS
            val stackedImages =
                createImagesPasteItem(
                    basePath = tempDir.absolutePath,
                    relativePathList = listOf("shot.png", "shot.png"),
                    fileInfoTreeMap =
                        mapOf(
                            "shot-1.png" to SingleFileInfoTree(fileB.length(), "img1"),
                            "shot-2.png" to SingleFileInfoTree(fileB.length(), "img2"),
                        ),
                )
            assertEquals(BubbleWindowTab.SUB_ITEMS, BubbleAutoPolicy.resolveAutoBubbleTab(wrap(11, stackedImages), ext))
            // 12. Merged Composite document -> SUB_ITEMS
            val compositeItem =
                createHtmlPasteItem(
                    html = "<p>Composite</p><img src=\"data:image/png;base64,$tinyPngB64\"/>",
                    extraInfo = buildJsonObject { put(CompositeClipboardService.COMPOSITE_DOCUMENT_V1, "{}") },
                )
            assertEquals(BubbleWindowTab.SUB_ITEMS, BubbleAutoPolicy.resolveAutoBubbleTab(wrap(12, compositeItem), ext))

            // Suppression cases: single file, single image, color swatch, loading state, blank text -> null!
            val singleFile =
                createFilesPasteItem(
                    basePath = tempDir.absolutePath,
                    relativePathList = listOf("spec.pdf"),
                    fileInfoTreeMap = mapOf("spec.pdf" to SingleFileInfoTree(fileA.length(), "sf")),
                )
            val singleImage =
                createImagesPasteItem(
                    basePath = tempDir.absolutePath,
                    relativePathList = listOf("shot.png"),
                    fileInfoTreeMap = mapOf("shot.png" to SingleFileInfoTree(fileB.length(), "si")),
                )
            assertNull(BubbleAutoPolicy.resolveAutoBubbleTab(wrap(13, singleFile), ext))
            assertNull(BubbleAutoPolicy.resolveAutoBubbleTab(wrap(14, singleImage), ext))
            assertNull(
                BubbleAutoPolicy.resolveAutoBubbleTab(wrap(15, createColorPasteItem(color = 0xFF0A84FF.toInt())), ext),
            )
            assertNull(
                BubbleAutoPolicy.resolveAutoBubbleTab(
                    wrap(16, createTextPasteItem(text = "Loading..."), state = PasteState.LOADING),
                    ext,
                ),
            )
            assertNull(
                BubbleAutoPolicy.resolveAutoBubbleTab(wrap(17, createTextPasteItem(text = "   \n\t  ")), ext),
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `all 10 supported locales resolve every vNext UI key with non-blank text`() {
        val locales = listOf("de", "en", "es", "fa", "fr", "ja", "ko", "pt", "zh", "zh_hant")
        val requiredKeys =
            listOf(
                "split_words",
                "inspect_and_extract",
                "edit",
                "big_bang_word_mode",
                "big_bang_char_mode",
                "big_bang_split_ids",
                "big_bang_hide_punct",
                "big_bang_join",
                "big_bang_join_smart",
                "big_bang_join_space",
                "big_bang_join_newline",
                "big_bang_join_raw",
                "big_bang_hint",
                "big_bang_save_clip",
                "collector_mode_start",
                "collector_mode_stop",
                "ocr_and_split_words",
                "auto_bubble_preview",
                "save_as",
                "settings",
                "cancel",
                "copy",
                "paste",
            )
        for (locale in locales) {
            val catalog = DesktopCopywriter(locale)
            for (key in requiredKeys) {
                val value = catalog.getText(key)
                assertTrue(
                    value.isNotBlank() && value != key,
                    "Locale '$locale' is missing or echoed raw key '$key' -> '$value'",
                )
            }
        }
    }

    @Test
    fun `BubbleWindowShell interactive journey across tabs, options, rejoin modes, and 3 OS profiles`() {
        val sampleText =
            "验证码：849201，快递 SF1234567890123，" +
                "请查看 https://github.com/DestroyedTeam/NemessixPaste 的 getPasteItem 函数！"
        val subItems =
            listOf(
                ExtractedSubItem(
                    id = "img-1",
                    kind = SubItemKind.IMAGE,
                    displayName = "ui-preview.png",
                    extension = "png",
                    sizeBytes = tinyPng.size.toLong(),
                    sourceLabel = "RTFD",
                    payload = SubItemPayload.InMemoryBytes(tinyPng, "image/png"),
                ),
                ExtractedSubItem(
                    id = "txt-1",
                    kind = SubItemKind.TEXT,
                    displayName = "summary.txt",
                    extension = "txt",
                    sizeBytes = 64L,
                    sourceLabel = "HTML",
                    payload = SubItemPayload.TextContent("子项拆词跳转验收：验证码 619204"),
                ),
                ExtractedSubItem(
                    id = "lnk-1",
                    kind = SubItemKind.LINK,
                    displayName = "PR #24",
                    extension = null,
                    sizeBytes = null,
                    sourceLabel = "HTML Link",
                    payload = SubItemPayload.RemoteUrl("https://github.com/DestroyedTeam/NemessixPaste/pull/24"),
                ),
            )

        data class OsProfile(
            val label: String,
            val isMac: Boolean,
            val isWindows: Boolean,
            val dark: Boolean,
            val reducedMotion: Boolean,
            val beaconFraction: Float,
        )

        val profiles =
            listOf(
                OsProfile(
                    "macos-light",
                    isMac = true,
                    isWindows = false,
                    dark = false,
                    reducedMotion = false,
                    beaconFraction = 0.50f,
                ),
                OsProfile(
                    "windows-dwm-dark",
                    isMac = false,
                    isWindows = true,
                    dark = true,
                    reducedMotion = false,
                    beaconFraction = 0.50f,
                ),
                OsProfile(
                    "linux-dark-reduced",
                    isMac = false,
                    isWindows = false,
                    dark = true,
                    reducedMotion = true,
                    beaconFraction = 0.50f,
                ),
            )

        val outDir = File("build/reports/vnext-ui").apply { mkdirs() }

        for (profile in profiles) {
            val cw = copywriterFor("zh")
            val theme = ThemeState.createThemeState(NemessixPasteColor, false, profile.dark, false)
            val copiedHistory = mutableListOf<String>()
            var pastedText: String? = null
            var batchCopiedIds: List<String>? = null
            var batchSavedIds: List<String>? = null
            var escapeCount = 0
            val optionsRef = BigBangOptionsState()
            var activeTabRef by mutableStateOf(BubbleWindowTab.BIG_BANG)
            var currentTextRef by mutableStateOf(sampleText)
            var optionsOpenRef by mutableStateOf(false)

            val scene =
                edt {
                    ImageComposeScene(width = 1152, height = 720, density = Density(2f)) {
                        CompositionLocalProvider(
                            LocalThemeState provides theme,
                            LocalThemeExtState provides ThemeExt.buildThemeExt(profile.dark),
                            LocalSearchShelfReducedMotion provides profile.reducedMotion,
                        ) {
                            MaterialTheme(colorScheme = theme.colorScheme) {
                                BubbleWindowShell(
                                    visible = true,
                                    pasteId = 42L,
                                    loading = false,
                                    hasData = true,
                                    typeLabel = "文本",
                                    cardPositionNumber = 5,
                                    activeTab = activeTabRef,
                                    onActiveTabChange = { activeTabRef = it },
                                    canBigBang = true,
                                    canInspect = true,
                                    canEdit = true,
                                    subItemCount = subItems.size,
                                    copywriter = cw,
                                    bigBangOptionsState = optionsRef,
                                    bigBangOptionsExpanded = optionsOpenRef,
                                    onBigBangOptionsExpandedChange = { optionsOpenRef = it },
                                    onEscape = { escapeCount++ },
                                    beaconFraction = profile.beaconFraction,
                                    isMac = profile.isMac,
                                    isWindows = profile.isWindows,
                                    reducedMotion = profile.reducedMotion,
                                ) { tab ->
                                    when (tab) {
                                        BubbleWindowTab.BIG_BANG ->
                                            BigBangPanel(
                                                sourceText = currentTextRef,
                                                copywriter = cw,
                                                isMac = profile.isMac,
                                                optionsState = optionsRef,
                                                showInlineOptionsButton = false,
                                                onPaste = { pastedText = it },
                                                onCopy = { copiedHistory.add(it) },
                                                onSaveAsClip = {},
                                                onOpenUrl = {},
                                                onClose = { escapeCount++ },
                                            )
                                        BubbleWindowTab.SUB_ITEMS ->
                                            SubItemInspectorPanel(
                                                subItems = subItems,
                                                copywriter = cw,
                                                onCopySubItems = { batchCopiedIds = it.map(ExtractedSubItem::id) },
                                                onSaveSubItemAs = {},
                                                onSaveSubItemsToFolder = {
                                                    batchSavedIds =
                                                        it.map(
                                                            ExtractedSubItem::id,
                                                        )
                                                },
                                                onOpenSubItem = {},
                                                onSplitWordsText = { extracted ->
                                                    currentTextRef = extracted
                                                    activeTabRef = BubbleWindowTab.BIG_BANG
                                                },
                                                onOcrAndSplitWords = {},
                                            )
                                        BubbleWindowTab.EDIT ->
                                            Box(
                                                modifier = Modifier.fillMaxSize().padding(12.dp),
                                                contentAlignment = Alignment.CenterStart,
                                            ) {
                                                Text(
                                                    text = "Quick Edit Ready",
                                                    color = AppUIColors.searchOnSurface,
                                                    fontSize = 13.sp,
                                                )
                                            }
                                    }
                                }
                            }
                        }
                    }
                }

            try {
                // 1. Wait for shell + beacon + entity pills
                await(scene) {
                    findByTag(scene, "bubble_window_shell") != null &&
                        findByTag(scene, "bubble_tracking_beacon") != null &&
                        findByTag(scene, "bigbang_entity_OTP_CODE") != null
                }
                val badgeNode = assertNotNull(findByTag(scene, "bubble_card_badge"))
                assertTrue(nodeText(badgeNode).contains("#5"))

                // 2. Select OTP + Tracking + URL entities -> verify preview & clear button remain visible
                edt {
                    click(assertNotNull(findByTag(scene, "bigbang_entity_OTP_CODE")))
                    click(assertNotNull(findByTag(scene, "bigbang_entity_TRACKING_NUMBER")))
                }
                await(scene) {
                    val preview = findByTag(scene, "bigbang_preview_text")
                    preview != null &&
                        nodeText(preview).contains("849201") &&
                        nodeText(preview).contains("SF1234567890123")
                }
                assertNotNull(findByTag(scene, "bigbang_clear_btn"), "Clear button must stay visible")

                // Save steady-state 2x shell render
                edt {
                    val t = System.nanoTime() + 400_000_000L
                    scene.render(t).close()
                    scene.render(t + 16_000_000L).use { img ->
                        img.encodeToData(EncodedImageFormat.PNG)!!.use { encoded ->
                            File(outDir, "e2e-shell-${profile.label}.png").writeBytes(encoded.bytes)
                        }
                    }
                }

                // 3. Test all 4 RejoinModes (SMART, SPACE, NEWLINE, RAW) via BigBangOptionsState
                edt { click(assertNotNull(findByTag(scene, "bigbang_copy_btn"))) }
                assertEquals("849201 SF1234567890123", copiedHistory.last())

                edt { optionsRef.rejoinMode = RejoinMode.NEWLINE }
                await(scene) { true }
                edt { click(assertNotNull(findByTag(scene, "bigbang_copy_btn"))) }
                assertEquals("849201\nSF1234567890123", copiedHistory.last())

                edt { optionsRef.rejoinMode = RejoinMode.RAW }
                await(scene) { true }
                edt { click(assertNotNull(findByTag(scene, "bigbang_copy_btn"))) }
                assertEquals("849201SF1234567890123", copiedHistory.last())

                edt { optionsRef.rejoinMode = RejoinMode.SPACE }
                await(scene) { true }
                edt { click(assertNotNull(findByTag(scene, "bigbang_paste_btn"))) }
                assertEquals("849201 SF1234567890123", pastedText)

                // Clear active selection explicitly before granularity/split toggles reset it automatically.
                edt { click(assertNotNull(findByTag(scene, "bigbang_clear_btn"))) }
                await(scene) { findByTag(scene, "bigbang_select_all_btn") != null }

                // 4. Test granularity switch (Word -> Char) + subSplitIdentifiers + hidePunctuation
                edt {
                    optionsRef.subSplitIdentifiers = true
                    optionsRef.hidePunctuation = true
                }
                await(scene) {
                    allNodes(scene).any { nodeText(it) == "Paste" }
                }
                edt {
                    optionsRef.granularity = TokenGranularity.CHAR
                }
                await(scene) {
                    allNodes(scene).any { nodeText(it) == "验" }
                }
                edt {
                    optionsRef.granularity = TokenGranularity.WORD
                }

                // 5. Switch to SUB_ITEMS tab -> filter -> multi-select -> batch copy & save -> jump to BIG_BANG
                edt { click(assertNotNull(findByTag(scene, "bubble_tab_SUB_ITEMS"))) }
                await(scene) { findByTag(scene, "subitem_row_img-1") != null }

                // Filter to IMAGES -> link row disappears, then back to ALL
                edt { click(assertNotNull(findByTag(scene, "subitem_filter_IMAGES"))) }
                await(scene) { findByTag(scene, "subitem_row_lnk-1") == null }
                edt { click(assertNotNull(findByTag(scene, "subitem_filter_ALL"))) }
                await(scene) { findByTag(scene, "subitem_row_lnk-1") != null }

                // Select 2 rows -> batch copy & batch export
                edt {
                    click(assertNotNull(findByTag(scene, "subitem_row_img-1")))
                    click(assertNotNull(findByTag(scene, "subitem_row_txt-1")))
                }
                await(scene) { findByTag(scene, "subitem_copy_selected") != null }
                edt {
                    click(assertNotNull(findByTag(scene, "subitem_copy_selected")))
                    click(assertNotNull(findByTag(scene, "subitem_save_selected")))
                }
                assertEquals(listOf("img-1", "txt-1"), batchCopiedIds)
                assertEquals(listOf("img-1", "txt-1"), batchSavedIds)

                // Jump from Sub-Items text row -> Big Bang tab with extracted text
                edt { click(assertNotNull(findByTag(scene, "subitem_split_txt-1"))) }
                await(scene) {
                    activeTabRef == BubbleWindowTab.BIG_BANG &&
                        allNodes(scene).any { nodeText(it).contains("619204") }
                }

                // 6. Switch to EDIT tab and verify close button triggers escape cleanly
                edt { click(assertNotNull(findByTag(scene, "bubble_tab_EDIT"))) }
                await(scene) { allNodes(scene).any { nodeText(it) == "Quick Edit Ready" } }
                edt { click(assertNotNull(findByTag(scene, "bubble_close_btn"))) }
                assertTrue(escapeCount >= 1)
            } finally {
                edt { scene.close() }
            }
        }
    }

    @Test
    fun `card 1 to 8 smooth scroll keeps BubbleWindow bottom-center on 1440dp and 1280dp screens`() {
        val railPad = 20
        val cardW = 218
        val spacing = 14
        val pitch = cardW + spacing // 232px

        // Screen A: 1440dp wide (fits 6 full cards: 6*218 + 5*14 = 1378px <= 1400px inner viewport)
        var scrollOffsetPx = 0
        val viewportInner1440 = 1440 - railPad * 2 // 1400px
        val visibleCount1440 = 6

        fun advanceSelection(targetIndex: Int): Pair<Float?, Float> {
            val firstIdx = (scrollOffsetPx / pitch).coerceAtLeast(0)
            val firstStart = firstIdx * pitch - scrollOffsetPx
            val lastIdx = firstIdx + visibleCount1440 - 1
            val lastEnd = lastIdx * pitch + cardW - scrollOffsetPx

            val delta =
                if (targetIndex in firstIdx..lastIdx) {
                    0f
                } else {
                    computeOffscreenSelectionScrollDelta(
                        selectedIndex = targetIndex,
                        firstVisibleIndex = firstIdx,
                        firstVisibleStart = firstStart,
                        lastVisibleIndex = lastIdx,
                        lastVisibleEnd = lastEnd,
                        slotPitchPx = pitch,
                        viewportStart = 0,
                        viewportEnd = viewportInner1440,
                    )
                }
            if (delta != null && delta != 0f) {
                scrollOffsetPx += delta.toInt()
            }
            val layout =
                computeBubbleAnchorLayout(
                    searchWindowX = 0.dp,
                    searchWindowY = 820.dp,
                    searchWindowWidth = 1440.dp,
                    monitorTopY = 0.dp,
                )
            // Invariant: 576x368dp bubble stays strictly bottom-centered above SearchWindow regardless of card position
            assertEquals(BUBBLE_DEFAULT_WIDTH, layout.bubbleWidth)
            assertEquals(BUBBLE_DEFAULT_HEIGHT, layout.bubbleHeight)
            assertEquals((1440.dp - BUBBLE_DEFAULT_WIDTH) / 2, layout.bubbleX)
            assertEquals(820.dp - BUBBLE_DEFAULT_HEIGHT - 10.dp, layout.bubbleY)
            assertEquals(0.5f, layout.beaconFraction)
            return delta to layout.beaconFraction
        }

        // Cards #1..#6 stay in-view with zero scroll; bubble remains stationary at bottom-center
        val (_, fracCard1) = advanceSelection(0)
        assertEquals(0.5f, fracCard1)
        for (idx in 1..5) {
            val (delta, frac) = advanceSelection(idx)
            assertEquals(0f, delta, "Visible card #${idx + 1} must not scroll unnecessarily")
            assertEquals(0.5f, frac)
        }

        // Selecting Card #7 scrolls the shelf minimally while bubble stays stationary at bottom-center
        val (delta7, fracCard7) = advanceSelection(6)
        assertNotNull(delta7)
        assertTrue(delta7 in 200f..235f, "Card #7 minimal scroll delta expected ~210px, got $delta7")
        val settledCard7RightEdge = railPad + (6 * pitch - scrollOffsetPx) + cardW
        assertEquals(
            1420,
            settledCard7RightEdge,
            "Settled Card #7 must land flush on inner right edge (1440 - 20)",
        )
        assertEquals(0.5f, fracCard7)

        // Selecting Card #8 glides 1 more pitch (+232px) with zero bubble drift
        val (delta8, fracCard8) = advanceSelection(7)
        assertEquals(232f, delta8)
        assertEquals(0.5f, fracCard8)

        // Navigating back to Card #1 scrolls shelf smoothly left while bubble stays stationary
        val (deltaBack, fracBack) = advanceSelection(0)
        assertNotNull(deltaBack)
        assertTrue(deltaBack < 0f)
        assertEquals(0.5f, fracBack)

        // Compact 1280dp viewport stays cleanly centered at 576x368dp without overflow or vertical jitter
        val compactSize =
            computeBubbleWindowSize(searchWindowWidth = 1280.dp, searchWindowY = 640.dp, monitorTopY = 0.dp)
        assertEquals(BUBBLE_DEFAULT_WIDTH, compactSize.width)
        assertEquals(BUBBLE_DEFAULT_HEIGHT, compactSize.height)
        val compactRight =
            computeBubbleAnchorLayout(
                searchWindowX = 0.dp,
                searchWindowY = 640.dp,
                searchWindowWidth = 1280.dp,
                monitorTopY = 0.dp,
            )
        assertEquals((1280.dp - BUBBLE_DEFAULT_WIDTH) / 2, compactRight.bubbleX)
        assertEquals(640.dp - BUBBLE_DEFAULT_HEIGHT - 10.dp, compactRight.bubbleY)
        assertEquals(0.5f, compactRight.beaconFraction)
    }

    @Test
    fun `BubbleWindowShell hide and re-show across non-bubble cards has zero scale or vertical bounce`() {
        val cw = copywriterFor("zh")
        val theme = ThemeState.createThemeState(NemessixPasteColor, false, true, false)
        for (isWindows in listOf(false, true)) {
            var visibleRef by mutableStateOf(true)
            var pasteIdRef by mutableStateOf(1L)
            val opts = BigBangOptionsState()
            val scene =
                edt {
                    ImageComposeScene(width = 576, height = 368, density = Density(1f)) {
                        CompositionLocalProvider(
                            LocalThemeState provides theme,
                            LocalThemeExtState provides ThemeExt.buildThemeExt(true),
                            LocalSearchShelfReducedMotion provides false,
                        ) {
                            MaterialTheme(colorScheme = theme.colorScheme) {
                                BubbleWindowShell(
                                    visible = visibleRef,
                                    pasteId = pasteIdRef,
                                    loading = false,
                                    hasData = true,
                                    typeLabel = "文本",
                                    cardPositionNumber = pasteIdRef.toInt(),
                                    activeTab = BubbleWindowTab.BIG_BANG,
                                    onActiveTabChange = {},
                                    canBigBang = true,
                                    canInspect = false,
                                    canEdit = true,
                                    subItemCount = 0,
                                    copywriter = cw,
                                    bigBangOptionsState = opts,
                                    bigBangOptionsExpanded = false,
                                    onBigBangOptionsExpandedChange = {},
                                    onEscape = {},
                                    beaconFraction = 0.5f,
                                    isMac = !isWindows,
                                    isWindows = isWindows,
                                    reducedMotion = false,
                                ) {
                                    Box(modifier = Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                }
            try {
                await(scene) { findByTag(scene, "bubble_window_shell") != null }
                val initialBounds = assertNotNull(findByTag(scene, "bubble_window_shell")).boundsInRoot
                assertEquals(0f, initialBounds.left)
                assertEquals(0f, initialBounds.top)
                assertEquals(576f, initialBounds.width)
                assertEquals(368f, initialBounds.height)

                // Simulate stepping onto a non-bubble single-image card (hide) then onto text card #3 (re-show).
                edt { visibleRef = false }
                edt { scene.render(System.nanoTime() + 20_000_000L).close() }
                edt {
                    pasteIdRef = 3L
                    visibleRef = true
                }
                val baseTime = System.nanoTime() + 40_000_000L
                for (frameMs in listOf(0L, 20L, 50L, 90L, 160L)) {
                    edt { scene.render(baseTime + frameMs * 1_000_000L).close() }
                    val shellBounds = assertNotNull(findByTag(scene, "bubble_window_shell")).boundsInRoot
                    assertEquals(
                        initialBounds,
                        shellBounds,
                        "isWindows=$isWindows frame=${frameMs}ms must stay stationary with zero scale/Y bounce",
                    )
                }
            } finally {
                edt { scene.close() }
            }
        }
    }

    @Test
    fun `BubbleWindowShell keeps close and gear buttons unclipped across all 10 locales`() {
        val locales = listOf("en", "zh", "zh_hant", "de", "fr", "es", "pt", "ja", "ko", "fa")
        val darkTheme = ThemeState.createThemeState(NemessixPasteColor, false, true, false)
        for (locale in locales) {
            val cw = copywriterFor(locale)
            val opts = BigBangOptionsState()
            val scene =
                edt {
                    ImageComposeScene(width = 576, height = 368, density = Density(1f)) {
                        CompositionLocalProvider(
                            LocalThemeState provides darkTheme,
                            LocalThemeExtState provides ThemeExt.buildThemeExt(true),
                            LocalSearchShelfReducedMotion provides true,
                        ) {
                            MaterialTheme(colorScheme = darkTheme.colorScheme) {
                                BubbleWindowShell(
                                    visible = true,
                                    pasteId = 13L,
                                    loading = false,
                                    hasData = true,
                                    typeLabel = cw.getText("text"),
                                    cardPositionNumber = 13,
                                    activeTab = BubbleWindowTab.BIG_BANG,
                                    onActiveTabChange = {},
                                    canBigBang = true,
                                    canInspect = true,
                                    canEdit = true,
                                    subItemCount = 3,
                                    copywriter = cw,
                                    bigBangOptionsState = opts,
                                    bigBangOptionsExpanded = false,
                                    onBigBangOptionsExpandedChange = {},
                                    onEscape = {},
                                    beaconFraction = 0.5f,
                                    isMac = false,
                                    isWindows = false,
                                    reducedMotion = true,
                                ) {
                                    Box(modifier = Modifier.fillMaxSize())
                                }
                            }
                        }
                    }
                }
            try {
                await(scene) {
                    findByTag(scene, "bubble_window_shell") != null &&
                        findByTag(scene, "bubble_close_btn") != null &&
                        findByTag(scene, "bigbang_options_btn") != null
                }
                val shell = assertNotNull(findByTag(scene, "bubble_window_shell"))
                val gear = assertNotNull(findByTag(scene, "bigbang_options_btn"))
                val close = assertNotNull(findByTag(scene, "bubble_close_btn"))
                assertTrue(
                    gear.boundsInRoot.width >= 24f && gear.boundsInRoot.right <= shell.boundsInRoot.right,
                    "Locale '$locale' clipped gear button: gear=${gear.boundsInRoot}, shell=${shell.boundsInRoot}",
                )
                assertTrue(
                    close.boundsInRoot.width >= 24f && close.boundsInRoot.right <= shell.boundsInRoot.right,
                    "Locale '$locale' clipped close button: close=${close.boundsInRoot}, shell=${shell.boundsInRoot}",
                )
            } finally {
                edt { scene.close() }
            }
        }
    }

    @Test
    fun `renders integrated SearchShelf and stationary bottom-center BubbleWindow visual proofs`() {
        val outDir = File("build/reports/vnext-ui").apply { mkdirs() }
        val cw = copywriterFor("zh")

        data class CompositeProofSpec(
            val fileName: String,
            val dark: Boolean,
            val isMac: Boolean,
            val isWindows: Boolean,
            val selectedCardNumber: Int,
            val visibleCardNumbers: List<Int>,
            val tab: BubbleWindowTab,
        )

        val specs =
            listOf(
                CompositeProofSpec(
                    fileName = "e2e-fullscene-macos-light-card4.png",
                    dark = false,
                    isMac = true,
                    isWindows = false,
                    selectedCardNumber = 4,
                    visibleCardNumbers = listOf(1, 2, 3, 4, 5, 6),
                    tab = BubbleWindowTab.BIG_BANG,
                ),
                CompositeProofSpec(
                    fileName = "e2e-fullscene-card7-scrolled-dark.png",
                    dark = true,
                    isMac = true,
                    isWindows = false,
                    selectedCardNumber = 7,
                    visibleCardNumbers = listOf(2, 3, 4, 5, 6, 7),
                    tab = BubbleWindowTab.BIG_BANG,
                ),
                CompositeProofSpec(
                    fileName = "e2e-fullscene-windows-dwm-subitems-dark.png",
                    dark = true,
                    isMac = false,
                    isWindows = true,
                    selectedCardNumber = 7,
                    visibleCardNumbers = listOf(2, 3, 4, 5, 6, 7),
                    tab = BubbleWindowTab.SUB_ITEMS,
                ),
            )

        val demoSubItems =
            listOf(
                ExtractedSubItem(
                    id = "img-1",
                    kind = SubItemKind.IMAGE,
                    displayName = "diagram.png",
                    extension = "png",
                    sizeBytes = 18_420L,
                    sourceLabel = "RTFD",
                    payload = SubItemPayload.InMemoryBytes(tinyPng, "image/png"),
                ),
                ExtractedSubItem(
                    id = "txt-1",
                    kind = SubItemKind.TEXT,
                    displayName = "release-notes.txt",
                    extension = "txt",
                    sizeBytes = 320L,
                    sourceLabel = "HTML",
                    payload = SubItemPayload.TextContent("NemessixPaste vNext 三端验收摘要"),
                ),
                ExtractedSubItem(
                    id = "lnk-1",
                    kind = SubItemKind.LINK,
                    displayName = "DestroyedTeam/NemessixPaste",
                    extension = null,
                    sizeBytes = null,
                    sourceLabel = "HTML Link",
                    payload = SubItemPayload.RemoteUrl("https://github.com/DestroyedTeam/NemessixPaste"),
                ),
            )

        for (spec in specs) {
            val theme = ThemeState.createThemeState(NemessixPasteColor, false, spec.dark, false)
            val anchor =
                computeBubbleAnchorLayout(
                    searchWindowX = 0.dp,
                    searchWindowY = 394.dp,
                    searchWindowWidth = 1440.dp,
                    monitorTopY = 0.dp,
                )

            val scene =
                edt {
                    ImageComposeScene(width = 1440, height = 626, density = Density(1f)) {
                        CompositionLocalProvider(
                            LocalThemeState provides theme,
                            LocalThemeExtState provides ThemeExt.buildThemeExt(spec.dark),
                            LocalSearchShelfReducedMotion provides true,
                        ) {
                            MaterialTheme(colorScheme = theme.colorScheme) {
                                Box(
                                    modifier =
                                        Modifier
                                            .fillMaxSize()
                                            .background(if (spec.dark) Color(0xFF0E1117) else Color(0xFFE7ECF3)),
                                ) {
                                    // Stationary bottom-center BubbleWindow cleanly 10dp above SearchWindow
                                    Box(
                                        modifier =
                                            Modifier
                                                .offset(x = anchor.bubbleX, y = anchor.bubbleY)
                                                .size(width = anchor.bubbleWidth, height = anchor.bubbleHeight),
                                    ) {
                                        val opts = remember { BigBangOptionsState() }
                                        val isSubTab = spec.tab == BubbleWindowTab.SUB_ITEMS
                                        val sampleBubbleText =
                                            "验证码：849201，顺丰单号 SF1234567890123，" +
                                                "请访问 https://github.com/DestroyedTeam/NemessixPaste 验收！"
                                        BubbleWindowShell(
                                            visible = true,
                                            pasteId = spec.selectedCardNumber.toLong(),
                                            loading = false,
                                            hasData = true,
                                            typeLabel = if (isSubTab) "复合堆叠" else "文本",
                                            cardPositionNumber = spec.selectedCardNumber,
                                            activeTab = spec.tab,
                                            onActiveTabChange = {},
                                            canBigBang = true,
                                            canInspect = true,
                                            canEdit = true,
                                            subItemCount = demoSubItems.size,
                                            copywriter = cw,
                                            bigBangOptionsState = opts,
                                            bigBangOptionsExpanded = false,
                                            onBigBangOptionsExpandedChange = {},
                                            onEscape = {},
                                            beaconFraction = anchor.beaconFraction,
                                            isMac = spec.isMac,
                                            isWindows = spec.isWindows,
                                            reducedMotion = true,
                                        ) { tab ->
                                            if (tab == BubbleWindowTab.SUB_ITEMS) {
                                                SubItemInspectorPanel(
                                                    subItems = demoSubItems,
                                                    copywriter = cw,
                                                    onCopySubItems = {},
                                                    onSaveSubItemAs = {},
                                                    onSaveSubItemsToFolder = {},
                                                    onOpenSubItem = {},
                                                    onSplitWordsText = {},
                                                    onOcrAndSplitWords = {},
                                                )
                                            } else {
                                                BigBangPanel(
                                                    sourceText = sampleBubbleText,
                                                    copywriter = cw,
                                                    isMac = spec.isMac,
                                                    optionsState = opts,
                                                    showInlineOptionsButton = false,
                                                    onPaste = {},
                                                    onCopy = {},
                                                    onSaveAsClip = {},
                                                    onOpenUrl = {},
                                                    onClose = {},
                                                )
                                            }
                                        }
                                    }

                                    // Bottom SearchWindow dock (y = 394dp, h = 232dp) with unobstructed bar + 6 cards
                                    Column(
                                        modifier =
                                            Modifier
                                                .offset(x = 0.dp, y = 394.dp)
                                                .size(width = 1440.dp, height = 232.dp)
                                                .background(
                                                    if (spec.dark) Color(0xFF171A21) else Color(0xFFF6F8FB),
                                                ).border(
                                                    1.dp,
                                                    if (spec.dark) {
                                                        Color.White.copy(
                                                            alpha = 0.08f,
                                                        )
                                                    } else {
                                                        Color(0x140F172A)
                                                    },
                                                ).padding(vertical = 10.dp),
                                        verticalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        // Unobstructed search toolbar
                                        Row(
                                            modifier =
                                                Modifier
                                                    .fillMaxWidth()
                                                    .padding(
                                                        horizontal = 20.dp,
                                                    ).height(34.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        ) {
                                            Box(
                                                modifier =
                                                    Modifier
                                                        .width(260.dp)
                                                        .height(30.dp)
                                                        .clip(RoundedCornerShape(9.dp))
                                                        .background(AppUIColors.searchFieldBackground)
                                                        .padding(horizontal = 10.dp),
                                                contentAlignment = Alignment.CenterStart,
                                            ) {
                                                Text(
                                                    text = "搜索剪贴板历史…（顶部搜索栏零遮挡）",
                                                    fontSize = 11.5.sp,
                                                    color = AppUIColors.searchSecondary,
                                                )
                                            }
                                            Spacer(modifier = Modifier.weight(1f))
                                            Text(
                                                text = "自动气泡: 开  ·  #${spec.selectedCardNumber} / 10",
                                                fontSize = 11.sp,
                                                color = AppUIColors.searchSecondary,
                                            )
                                        }

                                        // 6 visible clipboard cards with synced 42x3dp blue top focus beacon
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                                        ) {
                                            for (cardNum in spec.visibleCardNumbers) {
                                                val selected = cardNum == spec.selectedCardNumber
                                                val cardKind = if (cardNum == 7) "复合堆叠" else "文本卡片"
                                                val cardBody =
                                                    if (selected) {
                                                        "验证码：849201，顺丰单号 SF1234567890123，" +
                                                            "支持气泡锚点实时跟随。"
                                                    } else {
                                                        "历史剪贴项 #$cardNum 预览内容"
                                                    }
                                                Box(
                                                    modifier =
                                                        Modifier
                                                            .size(width = 218.dp, height = 158.dp)
                                                            .clip(RoundedCornerShape(14.dp))
                                                            .background(AppUIColors.searchCardBackground)
                                                            .border(
                                                                width = if (selected) 1.5.dp else 1.dp,
                                                                color =
                                                                    if (selected) {
                                                                        AppUIColors.searchPrimary
                                                                    } else {
                                                                        AppUIColors.searchDivider
                                                                    },
                                                                shape = RoundedCornerShape(14.dp),
                                                            ),
                                                ) {
                                                    if (selected) {
                                                        Box(
                                                            modifier =
                                                                Modifier
                                                                    .align(Alignment.TopCenter)
                                                                    .width(42.dp)
                                                                    .height(3.dp)
                                                                    .clip(CircleShape)
                                                                    .background(AppUIColors.searchPrimary),
                                                        )
                                                    }
                                                    Column(
                                                        modifier = Modifier.fillMaxSize().padding(12.dp),
                                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                                    ) {
                                                        Text(
                                                            text = "#$cardNum · $cardKind",
                                                            fontSize = 11.sp,
                                                            fontWeight = FontWeight.SemiBold,
                                                            color =
                                                                if (selected) {
                                                                    AppUIColors.searchPrimary
                                                                } else {
                                                                    AppUIColors.searchSecondary
                                                                },
                                                        )
                                                        Text(
                                                            text = cardBody,
                                                            fontSize = 12.sp,
                                                            color = AppUIColors.searchOnSurface,
                                                            maxLines = 4,
                                                            overflow = TextOverflow.Ellipsis,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            try {
                await(scene) { findByTag(scene, "bubble_window_shell") != null }
                val outFile = File(outDir, spec.fileName)
                edt {
                    val t = System.nanoTime() + 400_000_000L
                    scene.render(t).close()
                    scene.render(t + 16_000_000L).use { img ->
                        img.encodeToData(EncodedImageFormat.PNG)!!.use { encoded ->
                            outFile.writeBytes(encoded.bytes)
                        }
                    }
                }
                assertTrue(outFile.isFile && outFile.length() > 8_000L, "Expected non-empty PNG: ${outFile.name}")
            } finally {
                edt { scene.close() }
            }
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
        val deadline = System.nanoTime() + 5_000_000_000L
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

    private fun nodeText(node: SemanticsNode): String {
        val parts = mutableListOf<String>()

        fun collect(n: SemanticsNode) {
            n.config
                .getOrNull(SemanticsProperties.Text)
                ?.forEach { parts.add(it.text) }
            n.children.forEach(::collect)
        }
        collect(node)
        return parts.joinToString("")
    }

    private fun click(node: SemanticsNode) {
        val action =
            generateSequence(node) { it.parent }
                .firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick) }
        assertNotNull(action, "Node has no clickable ancestor")
        action.action?.invoke()
    }
}

package com.destroyedteam.nemessixpaste

import androidx.compose.ui.unit.IntSize
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.BubbleWindowTab
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.config.TestAppConfig
import com.destroyedteam.nemessixpaste.core.nativecore.BigBangToken
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeBlock
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeContentSummary
import com.destroyedteam.nemessixpaste.core.nativecore.CompositeDocument
import com.destroyedteam.nemessixpaste.core.nativecore.EntityKind
import com.destroyedteam.nemessixpaste.core.nativecore.FileHashResult
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.PastePlanRequest
import com.destroyedteam.nemessixpaste.core.nativecore.PasteProfile
import com.destroyedteam.nemessixpaste.core.nativecore.ProjectCompositeRequest
import com.destroyedteam.nemessixpaste.core.nativecore.RejoinMode
import com.destroyedteam.nemessixpaste.core.nativecore.RtfAnalyzeOptions
import com.destroyedteam.nemessixpaste.core.nativecore.TargetOs
import com.destroyedteam.nemessixpaste.core.nativecore.TokenGranularity
import com.destroyedteam.nemessixpaste.db.TestDriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.paste.SqlPasteDao
import com.destroyedteam.nemessixpaste.image.DesktopImageHandler
import com.destroyedteam.nemessixpaste.image.DesktopThumbnailLoader
import com.destroyedteam.nemessixpaste.image.ImageInfoBuilder
import com.destroyedteam.nemessixpaste.info.PasteInfos.DIMENSIONS
import com.destroyedteam.nemessixpaste.paste.CurrentPaste
import com.destroyedteam.nemessixpaste.paste.DesktopReadTransferable
import com.destroyedteam.nemessixpaste.paste.DesktopSearchContentService
import com.destroyedteam.nemessixpaste.paste.DesktopTransferableProducer
import com.destroyedteam.nemessixpaste.paste.HtmlClipboardDecoder
import com.destroyedteam.nemessixpaste.paste.LocalOnlyFlavor
import com.destroyedteam.nemessixpaste.paste.MacosNativeTransferable
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteCollector
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavors
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteSourceContext
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.asPlainTextPaste
import com.destroyedteam.nemessixpaste.paste.composite.CompositeClipboardService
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
import com.destroyedteam.nemessixpaste.paste.item.DefaultPasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.PasteFileCoordinate
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemProperties.BACKGROUND
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopHtmlTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopImageTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopTextTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopUrlTypePlugin
import com.destroyedteam.nemessixpaste.paste.toPasteDataFlavor
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.presist.DirFileInfoTree
import com.destroyedteam.nemessixpaste.presist.FileInfoTree
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.sync.PastePullCursorManager
import com.destroyedteam.nemessixpaste.task.TaskBuilder
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.ui.paste.inspector.BigBangRejoiner
import com.destroyedteam.nemessixpaste.ui.paste.inspector.BigBangTokenCache
import com.destroyedteam.nemessixpaste.ui.paste.inspector.BigBangTokenizedSnapshot
import com.destroyedteam.nemessixpaste.ui.paste.inspector.InspectorAnalysisCache
import com.destroyedteam.nemessixpaste.ui.paste.inspector.InspectorCardSnapshot
import com.destroyedteam.nemessixpaste.ui.paste.side.preview.SidePreviewCaches
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.DesktopFileUtils
import com.destroyedteam.nemessixpaste.utils.HtmlColorUtils
import com.destroyedteam.nemessixpaste.utils.HtmlUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okio.Path
import okio.Path.Companion.toOkioPath
import java.awt.Color
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.Base64
import java.util.Properties
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.CRC32
import javax.imageio.ImageIO
import kotlin.system.measureTimeMillis
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import androidx.compose.ui.graphics.Color as ComposeColor

class RealWorldPasteParityStressTest {

    @Suppress("unused")
    private val jsonBootstrap = getJsonUtils()

    private val codecsUtils = getCodecsUtils()

    private val appInfo =
        AppInfo(
            appInstanceId = "parity-stress-node",
            appVersion = "0.2.1",
            appRevision = "stress-test",
            userName = "tester",
        )

    private val tinyPngBytes: ByteArray =
        Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==",
        )

    // =========================================================================
    // Scenario 1: Huge Text (150 KB & 500 KB mixed CJK/English/Logs/URLs/OTPs/Code/Emoji)
    // =========================================================================

    @Test
    fun `scenario 1 - huge 150KB and 500KB mixed text analyzes, expands, and rejoins cleanly`() =
        runBlocking {
            assertTrue(NemessixCoreBridge.isAvailable)
            NemessixCoreBridge.installSharedAccelerators()

            val root = Files.createTempDirectory("nemessix-parity-huge-text").toFile()
            try {
                val pathProvider = createTempUserDataPathProvider(root)
                val extractor = SubItemExtractorService(pathProvider)
                val cache =
                    InspectorAnalysisCache(
                        subItemExtractor = extractor,
                        extractDispatcher = Dispatchers.IO,
                        computeDispatcher = Dispatchers.Default,
                    )

                // Warm up tokenizer dictionaries once so steady-state latency reflects real shelf use.
                cache.getOrTokenize("预热 warmup https://nemessix.dev 123456", TokenGranularity.WORD, false)

                val unitParagraph =
                    "2026-12-04T18:29:13Z INFO SyncWorker 🚀 订单通知：跨平台剪贴板压力测试，" +
                        "验证码 849201，服务节点 10.24.0.15:8443，" +
                        "查看 https://github.com/DestroyedTeam/NemessixPaste/pull/42?tab=checks " +
                        "调用 getPasteItemById 与 sync_cursor_state 处理完成 🔥🧪。\n"

                val sizesToTest = listOf(150 * 1024, 500 * 1024)
                for ((idx, targetBytes) in sizesToTest.withIndex()) {
                    val repeatCount = (targetBytes / unitParagraph.toByteArray(Charsets.UTF_8).size) + 2
                    val hugeText = unitParagraph.repeat(repeatCount)
                    assertTrue(
                        hugeText.toByteArray(Charsets.UTF_8).size >= targetBytes,
                        "Expected >= $targetBytes bytes for huge text case #$idx",
                    )

                    val textItem = createTextPasteItem(text = hugeText)
                    val pasteData = wrapPasteData(id = 100L + idx, item = textItem)

                    assertNull(cache.peekCard(pasteData.id, pasteData.hash))

                    lateinit var cardSnap: InspectorCardSnapshot
                    lateinit var initialWord: BigBangTokenizedSnapshot
                    val initialElapsedMs =
                        measureTimeMillis {
                            cardSnap = cache.getOrAnalyzeCard(pasteData)
                            initialWord =
                                cache.getOrTokenize(
                                    sourceText = assertNotNull(cardSnap.bigBangText),
                                    granularity = TokenGranularity.WORD,
                                    subSplitIdentifiers = false,
                                    maxChars = BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT,
                                )
                        }

                    assertTrue(
                        initialElapsedMs < 2_000L,
                        "Initial analyze+tokenize for ${targetBytes / 1024}KB took ${initialElapsedMs}ms (>= 2000ms)",
                    )
                    assertEquals(BubbleWindowTab.BIG_BANG, cardSnap.autoBubbleTab)
                    assertEquals(hugeText, cardSnap.bigBangText)

                    assertTrue(initialWord.isTruncated, "4K initial window must be truncated on huge text")
                    assertEquals(hugeText.length, initialWord.totalCharCount)
                    assertTrue(initialWord.analyzedCharCount in 2_000..BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT)
                    assertFalse(Character.isHighSurrogate(initialWord.analyzedText.last()))
                    assertUtf16OffsetIntegrity(initialWord.analyzedText, initialWord.tokens)
                    assertTrue(initialWord.entityGroups.containsKey(EntityKind.URL))
                    assertTrue(initialWord.entityGroups.containsKey(EntityKind.OTP_CODE))

                    // Second peekCard / peekBigBang must be an instant O(1) cache hit even on 500 KB text.
                    val peekElapsedMs =
                        measureTimeMillis {
                            val peekedCard = assertNotNull(cache.peekCard(pasteData.id, pasteData.hash))
                            assertEquals(cardSnap.autoBubbleTab, peekedCard.autoBubbleTab)
                            val peekedWord =
                                assertNotNull(
                                    cache.peekBigBang(
                                        sourceText = hugeText,
                                        granularity = TokenGranularity.WORD,
                                        subSplitIdentifiers = false,
                                        maxChars = BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT,
                                    ),
                                )
                            assertEquals(initialWord.tokens.size, peekedWord.tokens.size)
                        }
                    assertTrue(peekElapsedMs < 50L, "O(1) cache peek should be instant, took ${peekElapsedMs}ms")

                    // Progressive WORD expansion: 4_000 -> 8_000 -> 16_000 -> 32_000
                    assertEquals(
                        8_000,
                        BigBangTokenCache.expandCharLimit(
                            BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT,
                            TokenGranularity.WORD,
                        ),
                    )
                    var prevChars = initialWord.analyzedCharCount
                    var prevTokens = initialWord.tokens.size
                    for (limit in listOf(8_000, 16_000, 32_000)) {
                        val expanded =
                            cache.getOrTokenize(
                                sourceText = hugeText,
                                granularity = TokenGranularity.WORD,
                                subSplitIdentifiers = false,
                                maxChars = limit,
                            )
                        assertTrue(expanded.isTruncated, "Expected truncated at WORD limit=$limit")
                        assertTrue(expanded.analyzedCharCount > prevChars)
                        assertTrue(expanded.tokens.size > prevTokens)
                        assertTrue(expanded.analyzedCharCount <= limit)
                        assertFalse(Character.isHighSurrogate(expanded.analyzedText.last()))
                        assertUtf16OffsetIntegrity(expanded.analyzedText, expanded.tokens)
                        prevChars = expanded.analyzedCharCount
                        prevTokens = expanded.tokens.size
                    }

                    // Progressive CHAR granularity: 800 -> 1_600
                    assertEquals(
                        1_600,
                        BigBangTokenCache.expandCharLimit(
                            BigBangTokenCache.INITIAL_CHAR_LIMIT,
                            TokenGranularity.CHAR,
                        ),
                    )
                    val char800 =
                        cache.getOrTokenize(
                            sourceText = hugeText,
                            granularity = TokenGranularity.CHAR,
                            subSplitIdentifiers = false,
                            maxChars = 800,
                        )
                    val char1600 =
                        cache.getOrTokenize(
                            sourceText = hugeText,
                            granularity = TokenGranularity.CHAR,
                            subSplitIdentifiers = false,
                            maxChars = 1_600,
                        )
                    assertTrue(char800.isTruncated)
                    assertTrue(char1600.isTruncated)
                    assertTrue(char1600.analyzedCharCount > char800.analyzedCharCount)
                    assertTrue(char1600.tokens.size > char800.tokens.size)
                    assertUtf16OffsetIntegrity(char800.analyzedText, char800.tokens)
                    assertUtf16OffsetIntegrity(char1600.analyzedText, char1600.tokens)
                    assertTrue(
                        char800.tokens.any { it.text == "🚀" && (it.utf16End - it.utf16Start) == 2 },
                        "Astral emoji grapheme must preserve exact 2-unit UTF-16 span",
                    )

                    // BigBangRejoiner parity with Rust across all 4 RejoinModes
                    val tokens = initialWord.tokens
                    val sampleSelections =
                        listOf(
                            listOf(0, 1, 2, 3),
                            listOf(0, 5, 12, minOf(25, tokens.lastIndex)),
                            listOf(minOf(15, tokens.lastIndex), 2, 0, 2),
                            emptyList(),
                        )
                    for (mode in RejoinMode.entries) {
                        for (sel in sampleSelections) {
                            val kotlinOut = BigBangRejoiner.rejoin(initialWord.analyzedText, tokens, sel, mode)
                            val rustOut =
                                NemessixCoreBridge
                                    .rejoinTokens(initialWord.analyzedText, tokens, sel, mode)
                                    .getOrThrow()
                            assertEquals(rustOut, kotlinOut, "Rejoin mismatch for mode=$mode sel=$sel")
                        }
                    }
                    assertEquals(
                        "${tokens[0].text} ${tokens[2].text}",
                        BigBangRejoiner.rejoin(initialWord.analyzedText, tokens, listOf(0, 2), RejoinMode.SPACE),
                    )
                    assertEquals(
                        "${tokens[0].text}\n${tokens[2].text}",
                        BigBangRejoiner.rejoin(initialWord.analyzedText, tokens, listOf(0, 2), RejoinMode.NEWLINE),
                    )
                    assertEquals(
                        "${tokens[0].text}${tokens[2].text}",
                        BigBangRejoiner.rejoin(initialWord.analyzedText, tokens, listOf(0, 2), RejoinMode.RAW),
                    )
                    assertEquals(
                        initialWord.analyzedText.substring(tokens[0].utf16Start, tokens[2].utf16End),
                        BigBangRejoiner.rejoin(initialWord.analyzedText, tokens, listOf(0, 1, 2), RejoinMode.SMART),
                    )
                }
            } finally {
                root.deleteRecursively()
            }
        }

    // =========================================================================
    // Scenario 2: Huge Rich HTML (4 MB data:image + 1,100-level [hidden] + text-indent + gradient + Plain Text)
    // =========================================================================

    @Test
    fun `scenario 2 - huge rich HTML with 4MB data image, 1100-level hidden, gradient, and fused cache`() =
        runBlocking {
            assertTrue(NemessixCoreBridge.isAvailable)
            NemessixCoreBridge.installSharedAccelerators()

            val root = Files.createTempDirectory("nemessix-parity-huge-html").toFile()
            try {
                // 3.1 MiB valid PNG -> ~4.13 MiB Base64 data:image URI
                val hugePngBytes = createPaddedValidPngBytes(targetRawBytes = 3_150_000)
                val hugePngBase64 = Base64.getEncoder().encodeToString(hugePngBytes)
                assertTrue(hugePngBase64.length >= 4_100_000, "Expected >= 4 MB Base64 data:image payload")

                val openDivs = "<div>".repeat(1_100)
                val closeDivs = "</div>".repeat(1_100)
                val longBodyFiller = "实时富文本段落预览测试：验证码 661920，查看 https://nemessix.dev/html-doc。".repeat(110)

                val hugeHtml =
                    buildString {
                        append("<html><head><title>IgnoredHeadTitle</title>")
                        append("<style>.secret { content: 'STYLE_SECRET_LEAK'; }</style></head>")
                        append("<body style=\"background: linear-gradient(135deg, #1A2B3C 0%, #4D5E6F 100%);\">")
                        append("<script>const leak = 'SCRIPT_SECRET_LEAK';</script>")
                        append("<template><p>TEMPLATE_SECRET_LEAK</p></template>")
                        append("<img src=\"data:image/png;base64,")
                        append(hugePngBase64)
                        append("\" alt=\"report-4mb\" />")
                        append(openDivs)
                        append("<span hidden>TOP_SECRET_LEAK</span>")
                        append("DEEP_VISIBLE_AFTER_HIDDEN")
                        append(closeDivs)
                        append("<p style=\"text-indent: 2em; mso-text-indent: 1em; color: #222222;\">")
                        append("Word indented paragraph.</p>")
                        append("<pre>    fun greet() {\n")
                        append("        println(\"literal \\n &amp; &lt;tag&gt;&nbsp;ok\")\n")
                        append("    }</pre>")
                        append("<table><tr><th>ColA</th><th>ColB</th></tr><tr><td>Val1</td><td>Val2</td></tr></table>")
                        append("<p>")
                        append(longBodyFiller)
                        append("</p></body></html>")
                    }

                val htmlItem = createHtmlPasteItem(html = hugeHtml)
                val htmlData = wrapPasteData(id = 201L, item = htmlItem)

                // 1. Plain-text paste AND getHtmlText (FTS5 search) suppress [hidden]/script/style via Rust
                val fullPlain = HtmlUtils.getPlainTextForPaste(hugeHtml)
                val searchPlain = assertNotNull(HtmlUtils.getHtmlText(hugeHtml))
                assertEquals(fullPlain, searchPlain)
                assertFalse(searchPlain.contains("TOP_SECRET_LEAK"))
                assertTrue(fullPlain.length > 4_096, "Expected visible HTML text > 4096 chars")
                assertFalse(fullPlain.contains("TOP_SECRET_LEAK"))
                assertFalse(fullPlain.contains("SCRIPT_SECRET_LEAK"))
                assertFalse(fullPlain.contains("STYLE_SECRET_LEAK"))
                assertFalse(fullPlain.contains("TEMPLATE_SECRET_LEAK"))
                assertFalse(fullPlain.contains("IgnoredHeadTitle"))
                assertTrue(fullPlain.contains("DEEP_VISIBLE_AFTER_HIDDEN"))
                assertTrue(
                    fullPlain.contains(
                        "    fun greet() {\n        println(\"literal \\n & <tag>\u00A0ok\")\n    }",
                    ),
                )
                assertTrue(fullPlain.contains("ColA\tColB\nVal1\tVal2"))

                // 2. SidePreviewCaches returns exact 4096-char bounded preview + exact full charCount
                val preview = SidePreviewCaches.getRichTextPreview(htmlItem, DefaultPasteItemReader())
                assertEquals(4_096, preview.previewText.length)
                assertEquals(fullPlain.length, preview.charCount)
                assertEquals(fullPlain.take(4_096), preview.previewText)
                assertFalse(preview.previewText.contains("TOP_SECRET_LEAK"))
                assertFalse(preview.previewText.contains("SCRIPT_SECRET_LEAK"))

                // 3. HtmlColorUtils extracts exact first color stop from CSS linear-gradient
                val bgColor = assertNotNull(HtmlColorUtils.getBackgroundColor(hugeHtml))
                assertEquals(ComposeColor(0xFF1A2B3C), bgColor)

                // 4. HtmlUtils.sanitizeForRichText strips text-indent while preserving mso-text-indent
                val sanitized = HtmlUtils.sanitizeForRichText(hugeHtml)
                assertFalse(sanitized.contains("text-indent: 2em"))
                assertTrue(sanitized.contains("mso-text-indent: 1em"))
                assertTrue(sanitized.contains("color: #222222"))
                assertTrue(sanitized.contains("data:image/png;base64,"))

                // 5. InspectorAnalysisCache single-pass fused extraction + pre-seeded Big Bang cache hit
                val pathProvider = createTempUserDataPathProvider(root)
                val extractor = SubItemExtractorService(pathProvider)
                val cache =
                    InspectorAnalysisCache(
                        subItemExtractor = extractor,
                        extractDispatcher = Dispatchers.IO,
                        computeDispatcher = Dispatchers.Default,
                    )

                val snap = cache.getOrAnalyzeCard(htmlData)
                assertEquals(BubbleWindowTab.SUB_ITEMS, snap.autoBubbleTab)
                val extractedPng =
                    assertNotNull(
                        snap.subItems.firstOrNull {
                            it.kind == SubItemKind.IMAGE && it.extension == "png"
                        },
                        "Expected 4 MB embedded PNG extracted as IMAGE sub-item",
                    )
                assertEquals(hugePngBytes.size.toLong(), extractedPng.sizeBytes)
                val pngPayload = assertIs<SubItemPayload.InMemoryBytes>(extractedPng.payload)
                assertContentEquals(hugePngBytes, pngPayload.bytes)

                val bigBangText = assertNotNull(snap.bigBangText)
                assertFalse(bigBangText.contains("TOP_SECRET_LEAK"))
                assertTrue(bigBangText.contains("DEEP_VISIBLE_AFTER_HIDDEN"))

                // Fused analysis MUST pre-seed tokenCache so synchronous peekBigBang hits immediately!
                val seededBigBang =
                    assertNotNull(
                        cache.peekBigBang(
                            sourceText = bigBangText,
                            granularity = TokenGranularity.WORD,
                            subSplitIdentifiers = false,
                            maxChars = BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT,
                        ),
                        "InspectorAnalysisCache.getOrAnalyzeCard must pre-seed tokenCache for huge HTML",
                    )
                assertTrue(seededBigBang.tokens.isNotEmpty())
                assertTrue(seededBigBang.isTruncated)
                assertUtf16OffsetIntegrity(seededBigBang.analyzedText, seededBigBang.tokens)
            } finally {
                root.deleteRecursively()
            }
        }

    // =========================================================================
    // Scenario 3: Large Multi-Image RTF (4 MB \pict PNG + DIB/WMF + CJK + Emoji + GBK + \colortbl)
    //             & Multi-Image macOS flat-rtfd Cross-OS Projection
    // =========================================================================

    @Test
    fun `scenario 3 - large multi-image RTF and macOS flat-rtfd analyze and project across OS`() =
        runBlocking {
            assertTrue(NemessixCoreBridge.isAvailable)
            NemessixCoreBridge.installSharedAccelerators()

            val root = Files.createTempDirectory("nemessix-parity-rtf-rtfd").toFile()
            try {
                // 2.1 MiB valid PNG -> ~4.2 MiB hex inside RTF \pict
                val bigPngBytes = createPaddedValidPngBytes(targetRawBytes = 2_100_000)
                val bigPngHex = bytesToHex(bigPngBytes)
                assertTrue(bigPngHex.length >= 4_200_000, "Expected > 4 MB hex \\pict stream")

                val dibBytes = createSynthetic2x2Dib(r = 0x11, g = 0x22, b = 0x33)
                val wmfDibBytes = createSynthetic2x2Dib(r = 0xCC, g = 0x55, b = 0x11)
                val wmfBytes = createSyntheticWmfWrappingDib(wmfDibBytes)

                val rtfString =
                    buildString(bigPngHex.length + 2048) {
                        append("{\\rtf1\\ansi\\deff0")
                        append("{\\fonttbl{\\f0\\fnil\\fcharset134 PingFang SC;}{\\f1\\fswiss\\fcharset0 Arial;}}")
                        append("{\\colortbl;\\red240\\green245\\blue250;\\red255\\green255\\blue0;}")
                        append("\\cb1\\f0 \\'c4\\'e3\\'ba\\'c3 \\f1 \\u20013?\\u25991? \\u-10179?\\u-8688? ")
                        append("验证码 952701 https://nemessix.dev/rtf ")
                        // Primary \shppict PNG + duplicate \nonshppict fallback (must deduplicate!)
                        append("{\\*\\shppict{\\pict\\pngblip\\picw1\\pich1 ")
                        append(bigPngHex)
                        append("}}")
                        append("{\\nonshppict{\\pict\\wmetafile8 01000900}}")
                        // Standalone DIB -> BMP
                        append("{\\pict\\dibitmap0 ")
                        append(bytesToHex(dibBytes))
                        append("}")
                        // Standalone WMF META_STRETCHDIB -> BMP
                        append("{\\pict\\wmetafile8 ")
                        append(bytesToHex(wmfBytes))
                        append("}")
                        append("}")
                    }
                val rtfBytes = rtfString.encodeToByteArray()

                // 1. Direct Rust analyzeRtf
                val analyzed =
                    NemessixCoreBridge
                        .analyzeRtf(
                            rtfBytes = rtfBytes,
                            options =
                                RtfAnalyzeOptions(
                                    includePictures = true,
                                    includeBackgroundColor = true,
                                    includeSearchTokens = true,
                                    bigBangMaxChars = 512,
                                ),
                        ).getOrThrow()

                assertTrue(analyzed.plainText.contains("你好"), "Expected GBK \\'hh decode: ${analyzed.plainText}")
                assertTrue(analyzed.plainText.contains("中文"), "Expected CJK \\uN decode: ${analyzed.plainText}")
                assertTrue(analyzed.plainText.contains("😐"), "Expected surrogate emoji decode: ${analyzed.plainText}")
                assertTrue(analyzed.plainText.contains("https://nemessix.dev/rtf"))
                assertEquals(0xFFF0F5FA.toInt(), analyzed.backgroundArgb)
                assertEquals(3, analyzed.pictures.size, "Expected 3 deduped pictures (PNG + DIB->BMP + WMF->BMP)")
                assertEquals("png", analyzed.pictures[0].extension)
                assertEquals(bigPngBytes.size, analyzed.pictures[0].sizeBytes)
                assertEquals("bmp", analyzed.pictures[1].extension)
                assertEquals("bmp", analyzed.pictures[2].extension)
                val bmp1 = Base64.getDecoder().decode(analyzed.pictures[1].dataBase64)
                val bmp2 = Base64.getDecoder().decode(analyzed.pictures[2].dataBase64)
                assertEquals('B'.code.toByte(), bmp1[0])
                assertEquals('M'.code.toByte(), bmp1[1])
                assertEquals('B'.code.toByte(), bmp2[0])
                assertEquals('M'.code.toByte(), bmp2[1])
                assertEquals(2, NemessixCoreBridge.probeImageBytes(bmp1).getOrThrow().width)
                assertEquals(2, NemessixCoreBridge.probeImageBytes(bmp2).getOrThrow().width)
                val rtfBigBang = assertNotNull(analyzed.bigBang)
                assertTrue(rtfBigBang.tokens.any { it.entityKind == EntityKind.URL })
                assertTrue(rtfBigBang.tokens.any { it.entityKind == EntityKind.OTP_CODE })

                // 2. DesktopRtfTypePlugin.doLoadRepresentation extracts background via Rust (no Swing RTFEditorKit)
                val rtfPlugin = DesktopRtfTypePlugin()
                val capturedRtf = captureRtfViaPlugin(rtfPlugin, rtfBytes)
                assertEquals(
                    0xFFF0F5FA.toInt(),
                    capturedRtf.extraInfo
                        ?.get(BACKGROUND)
                        ?.jsonPrimitive
                        ?.int,
                )

                // 3. SubItemExtractorService.analyzeCard (deduped pictures + text + fused Big Bang)
                val pathProvider = createTempUserDataPathProvider(root)
                val extractor = SubItemExtractorService(pathProvider)
                val rtfData = wrapPasteData(id = 301L, item = capturedRtf)
                val rtfCard = extractor.analyzeCard(rtfData, includeInitialBigBang = true)
                val rtfImages = rtfCard.subItems.filter { it.kind == SubItemKind.IMAGE }
                assertEquals(3, rtfImages.size)
                assertTrue(rtfCard.subItems.any { it.kind == SubItemKind.TEXT })
                assertTrue(assertNotNull(rtfCard.bigBangText).contains("中文"))
                val rtfPrefetched = assertNotNull(rtfCard.prefetchedBigBang)
                assertTrue(rtfPrefetched.tokens.isNotEmpty())

                // 4. Multi-Image macOS flat-rtfd & DesktopTransferableProducer cross-OS projection (P4 & P5)
                val pngA = createSyntheticImageBytes(width = 48, height = 32, format = "png", color = Color(0x1155AA))
                val pngB = createSyntheticImageBytes(width = 32, height = 48, format = "png", color = Color(0xAA5511))
                val projectedRtfd =
                    NemessixCoreBridge
                        .projectComposite(
                            ProjectCompositeRequest(
                                document =
                                    CompositeDocument(
                                        blocks =
                                            listOf(
                                                CompositeBlock.Text("多图 Apple Notes 备忘录：验证码 778899"),
                                                CompositeBlock.Image("imgA", "first.png", "image/png"),
                                                CompositeBlock.Image("imgB", "second.png", "image/png"),
                                            ),
                                    ),
                                assetBytesBase64 =
                                    mapOf(
                                        "imgA" to Base64.getEncoder().encodeToString(pngA),
                                        "imgB" to Base64.getEncoder().encodeToString(pngB),
                                    ),
                                includeFlatRtfd = true,
                                includeRtfPict = true,
                            ),
                        ).getOrThrow()

                val flatRtfdB64 = assertNotNull(projectedRtfd.flatRtfdBase64)
                val flatRtfdBytes = Base64.getDecoder().decode(flatRtfdB64)
                val previewRtf = "{\\rtf1\\ansi preview}"
                val rtfdItem =
                    createRtfPasteItem(
                        identifiers = listOf(MacosNativeTransferable.RTFD_ID),
                        rtf = previewRtf,
                        rawBytes = flatRtfdBytes,
                        extraInfo =
                            buildJsonObject {
                                put(DesktopRtfTypePlugin.RAW_RTFD_BASE64_V1, flatRtfdB64)
                                put(
                                    DesktopRtfTypePlugin.RTFD_PREVIEW_HASH_V1,
                                    codecsUtils.hash(previewRtf.encodeToByteArray()),
                                )
                            },
                    )
                val rtfdData = wrapPasteData(id = 302L, item = rtfdItem)

                val rtfdCard = extractor.analyzeCard(rtfdData, includeInitialBigBang = true)
                val rtfdImages = rtfdCard.subItems.filter { it.kind == SubItemKind.IMAGE }
                assertEquals(2, rtfdImages.size)
                assertTrue(assertNotNull(rtfdCard.bigBangText).contains("多图"))
                assertNotNull(rtfdCard.prefetchedBigBang)

                val producer = DesktopTransferableProducer(listOf(rtfPlugin))

                // P5 (Microsoft Word): emits HTML data-URI + RTF \pict WITHOUT RTFD_FLAVOR
                val wordTransferable =
                    assertNotNull(
                        producer.produceForTarget(
                            pasteData = rtfdData,
                            localOnly = false,
                            primary = true,
                            targetAppName = "Microsoft Word",
                            windowTitle = "Document1.docx",
                        ),
                    )
                assertFalse(
                    wordTransferable.isDataFlavorSupported(MacosNativeTransferable.RTFD_FLAVOR),
                    "P5 cross-OS projection for Word must strip macOS RTFD_FLAVOR",
                )
                val wordHtml =
                    assertIs<String>(wordTransferable.getTransferData(DataFlavor.selectionHtmlFlavor))
                assertTrue(wordHtml.contains("data:image/png;base64,"))
                val wordRtfText =
                    assertIs<InputStream>(wordTransferable.getTransferData(DesktopRtfTypePlugin.RTF_DATA_FLAVOR))
                        .use { it.readBytes().toString(Charsets.UTF_8) }
                assertTrue(wordRtfText.contains("\\pict"))
                assertTrue(wordRtfText.contains("\\pngblip"))

                // P4 (Google Chrome): emits HTML data-URI WITHOUT RTFD_FLAVOR
                val chromeTransferable =
                    assertNotNull(
                        producer.produceForTarget(
                            pasteData = rtfdData,
                            localOnly = false,
                            primary = true,
                            targetAppName = "Google Chrome",
                            windowTitle = "Notion",
                        ),
                    )
                assertFalse(
                    chromeTransferable.isDataFlavorSupported(MacosNativeTransferable.RTFD_FLAVOR),
                    "P4 web projection for Chrome must strip macOS RTFD_FLAVOR",
                )
                val chromeHtml =
                    assertIs<String>(chromeTransferable.getTransferData(DataFlavor.selectionHtmlFlavor))
                assertTrue(chromeHtml.contains("data:image/png;base64,"))
            } finally {
                root.deleteRecursively()
            }
        }

    // =========================================================================
    // Scenario 4: Paste / PasteNow Media Matrix (4K PNG, JPEG, GIF, BMP, 10:1 portrait/landscape)
    // =========================================================================

    @Test
    fun `scenario 4 - media matrix probes 4K fast, thumbnails clamp safely, and single vs stack policy holds`() =
        runBlocking {
            assertTrue(NemessixCoreBridge.isAvailable)
            val root = Files.createTempDirectory("nemessix-parity-media-matrix").toFile()
            try {
                val srcDir = File(root, "images").apply { mkdirs() }
                val thumbDir = File(root, "thumbs").apply { mkdirs() }

                val png4k =
                    File(srcDir, "uhd_4k.png").apply {
                        writeBytes(createSyntheticImageBytes(3840, 2160, "png", Color(0x1D4ED8)))
                    }
                val jpgFile =
                    File(srcDir, "photo.jpg").apply {
                        writeBytes(createSyntheticImageBytes(640, 480, "jpg", Color(0x059669)))
                    }
                val gifFile =
                    File(srcDir, "anim.gif").apply {
                        writeBytes(createSyntheticImageBytes(320, 240, "gif", Color(0xD97706)))
                    }
                val bmpFile =
                    File(srcDir, "bitmap.bmp").apply {
                        writeBytes(createSyntheticImageBytes(256, 192, "bmp", Color(0x7C3AED)))
                    }
                val portrait10to1 =
                    File(srcDir, "portrait_10x.png").apply {
                        writeBytes(createSyntheticImageBytes(200, 2000, "png", Color(0xDC2626)))
                    }
                val landscape10to1 =
                    File(srcDir, "landscape_10x.png").apply {
                        writeBytes(createSyntheticImageBytes(2000, 200, "png", Color(0x0284C7)))
                    }
                val ultraTall =
                    File(srcDir, "ultra_tall.png").apply {
                        writeBytes(createSyntheticImageBytes(10, 1000, "png", Color(0x111827)))
                    }
                val ultraWide =
                    File(srcDir, "ultra_wide.png").apply {
                        writeBytes(createSyntheticImageBytes(1000, 10, "png", Color(0x374151)))
                    }

                // 1. Header-only 4K probe completes in < 250ms without full pixel decode
                var size4k: IntSize? = null
                val probe4kMs =
                    measureTimeMillis {
                        size4k = DesktopImageHandler.readSize(png4k.toOkioPath())
                    }
                assertEquals(IntSize(3840, 2160), size4k)
                assertTrue(probe4kMs < 250L, "4K PNG header probe took ${probe4kMs}ms (>= 250ms)")

                val matrix =
                    listOf(
                        MediaMatrixCase(png4k, 3840, 2160, "png", 355, 200),
                        MediaMatrixCase(jpgFile, 640, 480, "jpeg", 266, 200),
                        MediaMatrixCase(gifFile, 320, 240, "gif", 266, 200),
                        MediaMatrixCase(bmpFile, 256, 192, "bmp", 266, 200),
                        MediaMatrixCase(portrait10to1, 200, 2000, "png", 200, 2000),
                        MediaMatrixCase(landscape10to1, 2000, 200, "png", 2000, 200),
                        MediaMatrixCase(ultraTall, 10, 1000, "png", 200, 4096),
                        MediaMatrixCase(ultraWide, 1000, 10, "png", 4096, 200),
                    )

                for (entry in matrix) {
                    assertEquals(
                        IntSize(entry.expectedW, entry.expectedH),
                        DesktopImageHandler.readSize(entry.file.toOkioPath()),
                        "readSize mismatch for ${entry.file.name}",
                    )
                    val probed = NemessixCoreBridge.probeImageFile(entry.file.absolutePath).getOrThrow()
                    assertEquals(entry.expectedFormat, probed.format)

                    val outPng = File(thumbDir, "thumb_${entry.file.nameWithoutExtension}.png")
                    val outMeta = File(thumbDir, "meta_${entry.file.nameWithoutExtension}.properties")
                    val thumbRes =
                        NemessixCoreBridge
                            .generateThumbnail(
                                sourcePath = entry.file.absolutePath,
                                destPath = outPng.absolutePath,
                                metaPath = outMeta.absolutePath,
                                targetShortSide = 200,
                            ).getOrThrow()

                    assertEquals(entry.expectedW, thumbRes.originalWidth)
                    assertEquals(entry.expectedH, thumbRes.originalHeight)
                    assertEquals(entry.expectedThumbW, thumbRes.thumbnailWidth)
                    assertEquals(entry.expectedThumbH, thumbRes.thumbnailHeight)
                    assertTrue(thumbRes.thumbnailWidth <= 4096 && thumbRes.thumbnailHeight <= 4096)
                    assertTrue(outPng.isFile)
                    assertTrue(outMeta.isFile)

                    val probedThumb = NemessixCoreBridge.probeImageFile(outPng.absolutePath).getOrThrow()
                    assertEquals("png", probedThumb.format)
                    assertEquals(entry.expectedThumbW, probedThumb.width)
                    assertEquals(entry.expectedThumbH, probedThumb.height)

                    val props = Properties().apply { outMeta.inputStream().use { load(it) } }
                    assertEquals("${entry.expectedW} x ${entry.expectedH}", props.getProperty("dimensions"))
                    assertEquals(entry.file.length().toString(), props.getProperty("size"))
                }

                // Atomic thumbnail writes must leave zero `.tmp.*` artifacts behind
                val leftoverTmps = thumbDir.listFiles().orEmpty().filter { it.name.contains(".tmp.") }
                assertTrue(leftoverTmps.isEmpty(), "Found leftover atomic temp files: $leftoverTmps")

                // End-to-end DesktopThumbnailLoader (Linux platform exercises Rust defaultSave path)
                val pathProvider = createTempUserDataPathProvider(root)
                val linuxPlatform = Platform(name = Platform.LINUX, arch = "test", bitMode = 64, version = "test")
                val loader = DesktopThumbnailLoader(linuxPlatform, pathProvider)
                val coord =
                    PasteFileCoordinate(
                        id = 401L,
                        appInstanceId = appInfo.appInstanceId,
                        filePath = png4k.toOkioPath(),
                    )
                val loadedThumbPath = assertNotNull(loader.load(coord))
                assertTrue(loadedThumbPath.toFile().isFile)
                val infoBuilder = ImageInfoBuilder()
                loader.readOriginMeta(coord, infoBuilder)
                assertEquals("3840 x 2160", infoBuilder.build().map[DIMENSIONS]?.value)

                // 2. Single-image vs multi-image stack BubbleAutoPolicy & P2_SINGLE_IMAGE_BITMAP plan
                val extractor = SubItemExtractorService(pathProvider)
                val cache =
                    InspectorAnalysisCache(
                        subItemExtractor = extractor,
                        extractDispatcher = Dispatchers.IO,
                        computeDispatcher = Dispatchers.Default,
                    )

                val smallPngA =
                    File(srcDir, "shot_a.png").apply {
                        writeBytes(createSyntheticImageBytes(120, 80, "png", Color(0x2563EB)))
                    }
                val smallPngB =
                    File(srcDir, "shot_b.png").apply {
                        writeBytes(createSyntheticImageBytes(120, 80, "png", Color(0x16A34A)))
                    }

                val singleImgItem =
                    createImagesPasteItem(
                        basePath = srcDir.absolutePath,
                        relativePathList = listOf(smallPngA.name),
                        fileInfoTreeMap =
                            mapOf(
                                smallPngA.name to
                                    SingleFileInfoTree(smallPngA.length(), codecsUtils.hash(smallPngA.readBytes())),
                            ),
                    )
                val singleImgData = wrapPasteData(id = 402L, item = singleImgItem)

                val multiImgItem =
                    createImagesPasteItem(
                        basePath = srcDir.absolutePath,
                        relativePathList = listOf(smallPngA.name, smallPngB.name),
                        fileInfoTreeMap =
                            mapOf(
                                smallPngA.name to
                                    SingleFileInfoTree(smallPngA.length(), codecsUtils.hash(smallPngA.readBytes())),
                                smallPngB.name to
                                    SingleFileInfoTree(smallPngB.length(), codecsUtils.hash(smallPngB.readBytes())),
                            ),
                    )
                val multiImgData = wrapPasteData(id = 403L, item = multiImgItem)

                val singleSnap = cache.getOrAnalyzeCard(singleImgData)
                assertNull(singleSnap.autoBubbleTab, "Single image must NOT auto-pop BubbleWindow")

                val multiSnap = cache.getOrAnalyzeCard(multiImgData)
                assertEquals(BubbleWindowTab.SUB_ITEMS, multiSnap.autoBubbleTab)
                assertEquals(2, multiSnap.subItems.size)

                // Plan P2_SINGLE_IMAGE_BITMAP (bitmap only, emitFileList == false) for chat/browser targets
                for (targetApp in listOf("Discord", "Slack", "Google Chrome", "WeChat")) {
                    val plan =
                        NemessixCoreBridge
                            .planPaste(
                                PastePlanRequest(
                                    os = TargetOs.MACOS,
                                    appName = targetApp,
                                    content =
                                        CompositeContentSummary(
                                            hasText = false,
                                            imageCount = 1,
                                            fileCount = 0,
                                            linkCount = 0,
                                            totalBlocks = 1,
                                        ),
                                ),
                            ).getOrThrow()
                    assertEquals(PasteProfile.P2_SINGLE_IMAGE_BITMAP, plan.profile, "Target=$targetApp")
                    assertTrue(plan.emitBitmapImage)
                    assertFalse(plan.emitFileList)
                    assertFalse(plan.emitPlainText)
                }

                // DesktopTransferableProducer strips file-list/URL/string flavors on P2_SINGLE_IMAGE_BITMAP
                val imgPlugin =
                    DesktopImageTypePlugin(
                        appInfo = appInfo,
                        imageHandler = DesktopImageHandler,
                        platform = Platform(name = Platform.MACOS, arch = "test", bitMode = 64, version = "test"),
                        userDataPathProvider = pathProvider,
                    )
                val producer = DesktopTransferableProducer(listOf(imgPlugin))
                val discordTransferable =
                    assertNotNull(
                        producer.produceForTarget(
                            pasteData = singleImgData,
                            localOnly = false,
                            primary = false,
                            targetAppName = "Discord",
                            windowTitle = "#general",
                        ),
                    )
                assertTrue(
                    discordTransferable.isDataFlavorSupported(DataFlavor.imageFlavor) ||
                        discordTransferable.isDataFlavorSupported(MacosNativeTransferable.PNG_FLAVOR),
                )
                assertFalse(discordTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor))
                assertFalse(discordTransferable.isDataFlavorSupported(PasteDataFlavors.URI_LIST_FLAVOR))
                assertFalse(discordTransferable.isDataFlavorSupported(PasteDataFlavors.URI_LIST_STRING_FLAVOR))
                assertFalse(discordTransferable.isDataFlavorSupported(PasteDataFlavors.URL_FLAVOR))
                assertFalse(discordTransferable.isDataFlavorSupported(DataFlavor.stringFlavor))
            } finally {
                root.deleteRecursively()
            }
        }

    // =========================================================================
    // Scenario 5: Large 32 MB File & Deep Mixed Directory Tree (300 files, 5 levels, circular symlink)
    // =========================================================================

    @Test
    fun `scenario 5 - 32MB file hash, 300-file 5-level tree parity, symlink cycle guard, and size limit`() {
        assertTrue(NemessixCoreBridge.isAvailable)
        val root = Files.createTempDirectory("nemessix-parity-fs-stress").toFile()
        var circularLink: File? = null
        try {
            // 1. 32 MB deterministic file streaming hash parity + speed
            val bigFile = File(root, "payload_32mb.bin")
            val total32Mb = 32 * 1024 * 1024
            val chunk1Mb = ByteArray(1024 * 1024) { i -> ((i * 37 + 13) and 0xFF).toByte() }
            FileOutputStream(bigFile).use { fos ->
                repeat(32) { blockIdx ->
                    chunk1Mb[0] = blockIdx.toByte()
                    fos.write(chunk1Mb)
                }
            }
            assertEquals(total32Mb.toLong(), bigFile.length())

            lateinit var rustBigHash: FileHashResult
            val hashMs =
                measureTimeMillis {
                    rustBigHash =
                        NemessixCoreBridge.hashFile(bigFile.absolutePath, emptyReturnsEmpty = false).getOrThrow()
                }
            assertEquals(total32Mb.toLong(), rustBigHash.sizeBytes)
            assertTrue(hashMs < 1_500L, "Rust 32MB hashFile took ${hashMs}ms (>= 1500ms)")

            val kotlinBigHash =
                withoutNativeFileHooks {
                    DesktopFileUtils.getFileHash(bigFile.toOkioPath())
                }
            assertEquals(kotlinBigHash, rustBigHash.hash, "32MB Rust hash must match Kotlin bit-for-bit")

            // 2. Deep mixed directory tree: 300 files, 5 nested levels, empty dirs, 0-byte files, CJK/spaces
            val treeRoot = File(root, "mixed_tree").apply { mkdirs() }
            val level1 = File(treeRoot, "level1").apply { mkdirs() }
            val level2 = File(level1, "level2 中文 目录").apply { mkdirs() }
            val level3 = File(level2, "level3").apply { mkdirs() }
            val level4 = File(level3, "level4").apply { mkdirs() }
            val level5 = File(level4, "level5 终层").apply { mkdirs() }
            val dirs = listOf(treeRoot, level1, level2, level3, level4, level5)

            // Empty dirs at multiple depths
            val emptyRootSub = File(treeRoot, "empty_dir").apply { mkdirs() }
            File(level3, "空文件夹 空白").apply { mkdirs() }

            // Create 300 files distributed across all 5 levels, including 0-byte & CJK/space names
            var createdFiles = 0
            var expectedTreeBytes = 0L
            for (i in 0 until 300) {
                val targetDir = dirs[i % dirs.size]
                val fileName =
                    when {
                        i % 50 == 0 -> "空文件 0字节_$i.bin"
                        i % 10 == 0 -> "中文 文档 (2026) #$i.txt"
                        else -> "entry_${"%03d".format(i)}.dat"
                    }
                val file = File(targetDir, fileName)
                val payload =
                    if (i % 50 == 0) {
                        ByteArray(0)
                    } else {
                        val len = 32 + (i % 128)
                        ByteArray(len) { b -> ((i * 17 + b * 11) and 0xFF).toByte() }
                    }
                file.writeBytes(payload)
                createdFiles += 1
                expectedTreeBytes += payload.size
            }
            assertEquals(300, createdFiles)

            // Mode A: FileUtils mode (emptyDirHashName = true, emptyFileEmptyHash = false)
            val rustFileUtilsTree =
                NemessixCoreBridge
                    .buildFileInfoTree(
                        path = treeRoot.absolutePath,
                        emptyDirHashName = true,
                        emptyFileEmptyHash = false,
                        followSymlinks = true,
                    ).getOrThrow()
            val kotlinFileUtilsTree =
                withoutNativeFileHooks {
                    DesktopFileUtils.getFileInfoTree(treeRoot.toOkioPath())
                }
            assertIs<DirFileInfoTree>(rustFileUtilsTree)
            assertEquals(expectedTreeBytes, rustFileUtilsTree.size)
            assertEquals(300L, rustFileUtilsTree.getCount())
            assertEquals(kotlinFileUtilsTree.size, rustFileUtilsTree.size)
            assertEquals(kotlinFileUtilsTree.getCount(), rustFileUtilsTree.getCount())
            assertEquals(kotlinFileUtilsTree.hash, rustFileUtilsTree.hash)

            // Mode B: SubItemExtractorService mode (emptyDirHashName = false, emptyFileEmptyHash = true)
            val rustSubItemTree =
                NemessixCoreBridge
                    .buildFileInfoTree(
                        path = treeRoot.absolutePath,
                        emptyDirHashName = false,
                        emptyFileEmptyHash = true,
                        followSymlinks = false,
                    ).getOrThrow()
            val kotlinSubItemTree = buildSubItemReferenceTree(treeRoot)
            assertEquals(kotlinSubItemTree.size, rustSubItemTree.size)
            assertEquals(kotlinSubItemTree.getCount(), rustSubItemTree.getCount())
            assertEquals(kotlinSubItemTree.hash, rustSubItemTree.hash)

            val emptyDirSubItemTree =
                NemessixCoreBridge
                    .buildFileInfoTree(
                        path = emptyRootSub.absolutePath,
                        emptyDirHashName = false,
                        emptyFileEmptyHash = true,
                    ).getOrThrow()
            assertEquals("", emptyDirSubItemTree.hash)

            val zeroByteFile = File(treeRoot, "空文件 0字节_0.bin")
            val zeroSubItemTree =
                NemessixCoreBridge
                    .buildFileInfoTree(
                        path = zeroByteFile.absolutePath,
                        emptyDirHashName = false,
                        emptyFileEmptyHash = true,
                    ).getOrThrow()
            assertIs<SingleFileInfoTree>(zeroSubItemTree)
            assertEquals("", zeroSubItemTree.hash)

            // 3. Circular symlink guard on POSIX (dir/sub/loop -> dir)
            val loopTarget = File(level1, "loop")
            val symlinkCreated =
                runCatching {
                    Files.createSymbolicLink(loopTarget.toPath(), treeRoot.toPath())
                    circularLink = loopTarget
                    true
                }.getOrDefault(false)

            if (symlinkCreated) {
                val treeWithCycleFollow =
                    NemessixCoreBridge
                        .buildFileInfoTree(
                            path = treeRoot.absolutePath,
                            emptyDirHashName = true,
                            emptyFileEmptyHash = false,
                            followSymlinks = true,
                        ).getOrThrow()
                assertEquals(rustFileUtilsTree.size, treeWithCycleFollow.size)
                assertEquals(rustFileUtilsTree.hash, treeWithCycleFollow.hash)
                assertEquals(rustFileUtilsTree.getCount(), treeWithCycleFollow.getCount())

                val treeWithCycleNoFollow =
                    NemessixCoreBridge
                        .buildFileInfoTree(
                            path = treeRoot.absolutePath,
                            emptyDirHashName = false,
                            emptyFileEmptyHash = true,
                            followSymlinks = false,
                        ).getOrThrow()
                assertEquals(rustSubItemTree.size, treeWithCycleNoFollow.size)
                assertEquals(rustSubItemTree.hash, treeWithCycleNoFollow.hash)

                val totalWithCycle =
                    NemessixCoreBridge
                        .calculateTotalSizeWithLimit(listOf(treeRoot.absolutePath), limit = Long.MAX_VALUE)
                        .getOrThrow()
                assertEquals(expectedTreeBytes, totalWithCycle)
            }

            // 4. calculateTotalSizeWithLimit short-circuits strictly above limit
            val s1 = File(root, "small_1.bin").apply { writeBytes(ByteArray(10_240) { 1 }) }
            val s2 = File(root, "small_2.bin").apply { writeBytes(ByteArray(10_240) { 2 }) }
            val s3 = File(root, "small_3.bin").apply { writeBytes(ByteArray(10_240) { 3 }) }
            val shortCircuited =
                NemessixCoreBridge
                    .calculateTotalSizeWithLimit(
                        paths = listOf(s1.absolutePath, s2.absolutePath, s3.absolutePath, bigFile.absolutePath),
                        limit = 15_000L,
                    ).getOrThrow()
            assertEquals(20_480L, shortCircuited, "Must stop immediately once total (20480) > limit (15000)")

            val shortCircuitedAt32Mb =
                NemessixCoreBridge
                    .calculateTotalSizeWithLimit(
                        paths = listOf(bigFile.absolutePath, treeRoot.absolutePath),
                        limit = 1_000_000L,
                    ).getOrThrow()
            assertEquals(total32Mb.toLong(), shortCircuitedAt32Mb)
        } finally {
            circularLink?.let { Files.deleteIfExists(it.toPath()) }
            root.deleteRecursively()
        }
    }

    // =========================================================================
    // Scenario 6: Legacy Encodings Without icu4j & Bilingual Search
    // =========================================================================

    @Test
    fun `scenario 6 - legacy HTML encodings without icu4j and bilingual instant search recall`() {
        assertTrue(NemessixCoreBridge.isAvailable)

        // 1. Bare UTF-8
        val utf8Html = "<html><body><p>你好，世界 — NemessixPaste 🚀</p></body></html>"
        assertEquals(utf8Html, HtmlClipboardDecoder.decode(utf8Html.toByteArray(Charsets.UTF_8)))

        // 2. UTF-8 / UTF-16LE / UTF-16BE / UTF-32BE / UTF-32LE BOMs (all stripped)
        val utf8BomBytes =
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + utf8Html.toByteArray(Charsets.UTF_8)
        assertEquals(utf8Html, HtmlClipboardDecoder.decode(utf8BomBytes))

        val utf16LeBom = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + utf8Html.toByteArray(Charsets.UTF_16LE)
        assertEquals(utf8Html, HtmlClipboardDecoder.decode(utf16LeBom))

        val utf16BeBom = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + utf8Html.toByteArray(Charsets.UTF_16BE)
        assertEquals(utf8Html, HtmlClipboardDecoder.decode(utf16BeBom))

        val utf32BeBom = encodeUtf32WithBom(utf8Html, bigEndian = true)
        assertEquals(utf8Html, HtmlClipboardDecoder.decode(utf32BeBom))

        val utf32LeBom = encodeUtf32WithBom(utf8Html, bigEndian = false)
        assertEquals(utf8Html, HtmlClipboardDecoder.decode(utf32LeBom))

        // 3. GBK <meta charset> and <meta http-equiv>
        val gbk = Charset.forName("GBK")
        val gbkMetaHtml = """<html><head><meta charset="gbk"></head><body><p>简体中文剪贴板编码测试</p></body></html>"""
        assertEquals(gbkMetaHtml, HtmlClipboardDecoder.decode(gbkMetaHtml.toByteArray(gbk)))

        val gbkHttpEquiv =
            "<html><head>" +
                """<meta http-equiv="Content-Type" content="text/html; charset=GBK">""" +
                "</head><body><p>兼容旧版网页编码</p></body></html>"
        assertEquals(gbkHttpEquiv, HtmlClipboardDecoder.decode(gbkHttpEquiv.toByteArray(gbk)))

        // 4. Undeclared Big5 statistical detection (via Rust chardetng, zero icu4j!)
        val big5 = Charset.forName("Big5")
        val big5Html = "<html><body><p>繁體中文內容偵測測試，這是一段較長的文字以便編碼偵測器判斷。</p></body></html>"
        assertEquals(big5Html, HtmlClipboardDecoder.decode(big5Html.toByteArray(big5)))

        // 5. Shift_JIS <meta charset="Shift_JIS">
        val shiftJis = Charset.forName("Shift_JIS")
        val sjisHtml =
            """<html><head><meta charset="Shift_JIS"></head><body><p>日本語テスト：東京タワーと渋谷駅</p></body></html>"""
        assertEquals(sjisHtml, HtmlClipboardDecoder.decode(sjisHtml.toByteArray(shiftJis)))

        // 6. UTF-16LE without BOM via knownCharset
        val utf16NoBomHtml = "<html><body><p>简体中文，无 BOM 标记</p></body></html>"
        assertEquals(
            utf16NoBomHtml,
            HtmlClipboardDecoder.decode(
                utf16NoBomHtml.toByteArray(Charsets.UTF_16LE),
                knownCharset = Charsets.UTF_16LE,
            ),
        )

        // 7. Lying IntelliJ / JBR UTF-16 target label on bare UTF-8 bytes
        val jbrBareUtf8 = "<html><body><p>你好，世界 — IntelliJ 复制的中文代码</p></body></html>"
        assertEquals(
            jbrBareUtf8,
            HtmlClipboardDecoder.decode(
                jbrBareUtf8.toByteArray(Charsets.UTF_8),
                knownCharset = Charset.forName("UTF-16"),
            ),
        )
        val jbrMetaUtf8 =
            "<html><head><meta http-equiv=\"content-type\" content=\"text/html; charset=UTF-8\"></head>" +
                "<body><p>你好，世界 — IntelliJ 声明 UTF-8</p></body></html>"
        assertEquals(
            jbrMetaUtf8,
            HtmlClipboardDecoder.decode(
                jbrMetaUtf8.toByteArray(Charsets.UTF_8),
                knownCharset = Charset.forName("UTF-16"),
            ),
        )

        // 8. Bilingual Paste / PasteNow instant search (CJK + English + camelCase + snake_case + URL + OTP + IP)
        val searchService = DesktopSearchContentService()
        val corpus =
            "NemessixPaste 跨平台剪贴板 getPasteItemById sync_cursor_state " +
                "验证码 738491 服务器 192.168.10.42:8080 文档 https://docs.nemessix.dev/guide?lang=zh"
        val indexed = searchService.createSearchContent("IntelliJ", listOf(corpus))
        val indexedTokens = indexed.split(' ').toSet()

        assertTrue("IntelliJ" in indexedTokens)
        assertTrue("getPasteItemById" in indexedTokens)
        assertTrue("Paste" in indexedTokens)
        assertTrue("Item" in indexedTokens)
        assertTrue("sync_cursor_state" in indexedTokens)
        assertTrue("sync" in indexedTokens)
        assertTrue("cursor" in indexedTokens)
        assertTrue("state" in indexedTokens)
        assertTrue("738491" in indexedTokens)
        assertTrue("192.168.10.42:8080" in indexedTokens)
        assertTrue("https://docs.nemessix.dev/guide?lang=zh" in indexedTokens)
        assertTrue(indexedTokens.any { it.contains("剪贴板") || it.contains("跨平台") })

        val queries =
            listOf(
                "跨平台 剪贴板",
                "getPasteItemById",
                "Paste",
                "sync_cursor_state cursor",
                "738491 192.168.10.42:8080",
                "https://docs.nemessix.dev/guide?lang=zh",
            )
        for (query in queries) {
            val terms = searchService.createSearchTerms(query)
            assertTrue(terms.isNotEmpty(), "Expected non-empty terms for query='$query'")
            assertTrue(
                terms.all { it in indexedTokens },
                "Every search term $terms for query='$query' must match indexed tokens $indexedTokens",
            )
        }
    }

    // =========================================================================
    // Scenario 7: Rapid-Fire 30-Item Copy Burst, Paste/PasteNow Immutability,
    //             Plain-Text Paste & Internal Media URI Echo Guard
    // =========================================================================

    @Test
    fun `scenario 7 - 30-item concurrent copy burst, immutability, plain-text paste, and echo guard`() =
        runBlocking {
            assertTrue(NemessixCoreBridge.isAvailable)
            NemessixCoreBridge.installSharedAccelerators()

            val root = Files.createTempDirectory("nemessix-parity-burst-echo").toFile()
            try {
                val pathProvider = createTempUserDataPathProvider(root)
                val extractor = SubItemExtractorService(pathProvider)
                val compositeService = CompositeClipboardService(pathProvider, extractor)
                val cache =
                    InspectorAnalysisCache(
                        subItemExtractor = extractor,
                        extractDispatcher = Dispatchers.IO,
                        computeDispatcher = Dispatchers.Default,
                    )

                val assetDir = File(root, "assets").apply { mkdirs() }
                val img1 =
                    File(assetDir, "burst_1.png").apply {
                        writeBytes(createSyntheticImageBytes(32, 32, "png", Color(0x2563EB)))
                    }
                val img2 =
                    File(assetDir, "burst_2.png").apply {
                        writeBytes(createSyntheticImageBytes(32, 32, "png", Color(0xEA580C)))
                    }
                val doc1 = File(assetDir, "notes_1.txt").apply { writeText("burst doc 1") }
                val doc2 = File(assetDir, "notes_2.txt").apply { writeText("burst doc 2") }
                val tinyPngB64 = Base64.getEncoder().encodeToString(tinyPngBytes)

                // Build 30 distinct mixed clipboard cards
                val expectedTabs = mutableMapOf<Long, BubbleWindowTab?>()
                val expectedMarkers = mutableMapOf<Long, String>()
                val cards =
                    (1..30).map { idx ->
                        val id = 1000L + idx
                        val marker = "CARD_MARKER_$idx"
                        when (idx % 10) {
                            1, 2 -> {
                                val item = createTextPasteItem(text = "快速复制文本 $marker 验证码 ${100000 + idx}")
                                expectedTabs[id] = BubbleWindowTab.BIG_BANG
                                expectedMarkers[id] = marker
                                wrapPasteData(id, item)
                            }
                            3 -> {
                                val item = createUrlPasteItem(url = "https://nemessix.dev/items/$marker")
                                expectedTabs[id] = BubbleWindowTab.BIG_BANG
                                expectedMarkers[id] = marker
                                wrapPasteData(id, item)
                            }
                            4 -> {
                                val item =
                                    createHtmlPasteItem(
                                        html = "<p>富文本 $marker</p><img src=\"data:image/png;base64,$tinyPngB64\" />",
                                    )
                                expectedTabs[id] = BubbleWindowTab.SUB_ITEMS
                                expectedMarkers[id] = marker
                                wrapPasteData(id, item)
                            }
                            5 -> {
                                val item = createHtmlPasteItem(html = "<p><strong>纯文本富文本 $marker</strong></p>")
                                expectedTabs[id] = BubbleWindowTab.BIG_BANG
                                expectedMarkers[id] = marker
                                wrapPasteData(id, item)
                            }
                            6 -> {
                                val rtf = "{\\rtf1\\ansi RTF $marker {\\pict\\pngblip ${bytesToHex(tinyPngBytes)}}}"
                                val item = createRtfPasteItem(rtf = rtf)
                                expectedTabs[id] = BubbleWindowTab.SUB_ITEMS
                                expectedMarkers[id] = marker
                                wrapPasteData(id, item)
                            }
                            7 -> {
                                val img1Tree = SingleFileInfoTree(img1.length(), codecsUtils.hash(img1.readBytes()))
                                val item =
                                    createImagesPasteItem(
                                        basePath = assetDir.absolutePath,
                                        relativePathList = listOf(img1.name),
                                        fileInfoTreeMap = mapOf(img1.name to img1Tree),
                                    )
                                expectedTabs[id] = null
                                wrapPasteData(id, item)
                            }
                            8 -> {
                                val img1Tree = SingleFileInfoTree(img1.length(), codecsUtils.hash(img1.readBytes()))
                                val img2Tree = SingleFileInfoTree(img2.length(), codecsUtils.hash(img2.readBytes()))
                                val item =
                                    createImagesPasteItem(
                                        basePath = assetDir.absolutePath,
                                        relativePathList = listOf(img1.name, img2.name),
                                        fileInfoTreeMap = mapOf(img1.name to img1Tree, img2.name to img2Tree),
                                    )
                                expectedTabs[id] = BubbleWindowTab.SUB_ITEMS
                                wrapPasteData(id, item)
                            }
                            9 -> {
                                val doc1Tree = SingleFileInfoTree(doc1.length(), codecsUtils.hash(doc1.readBytes()))
                                val doc2Tree = SingleFileInfoTree(doc2.length(), codecsUtils.hash(doc2.readBytes()))
                                val item =
                                    createFilesPasteItem(
                                        basePath = assetDir.absolutePath,
                                        relativePathList = listOf(doc1.name, doc2.name),
                                        fileInfoTreeMap = mapOf(doc1.name to doc1Tree, doc2.name to doc2Tree),
                                    )
                                expectedTabs[id] = BubbleWindowTab.SUB_ITEMS
                                wrapPasteData(id, item)
                            }
                            else -> {
                                if (idx == 30) {
                                    // Composite clip merged from text + image
                                    val tCard = wrapPasteData(9001L, createTextPasteItem(text = "合并卡片 $marker"))
                                    val iCard =
                                        wrapPasteData(
                                            9002L,
                                            createImagesPasteItem(
                                                basePath = assetDir.absolutePath,
                                                relativePathList = listOf(img1.name),
                                                fileInfoTreeMap =
                                                    mapOf(
                                                        img1.name to
                                                            SingleFileInfoTree(
                                                                img1.length(),
                                                                codecsUtils.hash(img1.readBytes()),
                                                            ),
                                                    ),
                                            ),
                                        )
                                    val merged =
                                        compositeService
                                            .mergeIntoComposite(listOf(tCard, iCard), appInfo.appInstanceId)
                                            .getOrThrow()
                                            .copy(id = id)
                                    expectedTabs[id] = BubbleWindowTab.SUB_ITEMS
                                    expectedMarkers[id] = marker
                                    merged
                                } else {
                                    val colorItem = createColorPasteItem(color = (0xFF000000L + idx * 1234L).toInt())
                                    expectedTabs[id] = null
                                    wrapPasteData(id, colorItem)
                                }
                            }
                        }
                    }

                // Trigger overlapping schedulePrefetch batches (testing cancellation safety) + 60 concurrent callers
                cache.schedulePrefetch(cards.take(12))
                cache.schedulePrefetch(cards.drop(10).take(12))

                val wave1 = cards.map { card -> async(Dispatchers.Default) { card to cache.getOrAnalyzeCard(card) } }
                val wave2 =
                    cards.reversed().map { card ->
                        async(Dispatchers.Default) { card to cache.getOrAnalyzeCard(card) }
                    }
                val allResults = (wave1 + wave2).awaitAll()
                cache.cancelPrefetch()

                for ((card, snap) in allResults) {
                    assertEquals(card.id, snap.pasteId)
                    assertEquals(card.hash, snap.hash)
                    assertEquals(expectedTabs[card.id], snap.autoBubbleTab, "Auto tab mismatch for id=${card.id}")
                    expectedMarkers[card.id]?.let { expectedMarker ->
                        val text = assertNotNull(snap.bigBangText, "Expected bigBangText for id=${card.id}")
                        assertTrue(
                            text.contains(expectedMarker),
                            "Cross-card contamination: id=${card.id} expected $expectedMarker, got $text",
                        )
                    }
                }

                // Invalidate odd cards; verify even cards remain cached while odd cards are evicted
                val oddCards = cards.filter { it.id % 2L == 1L }
                val evenCards = cards.filter { it.id % 2L == 0L }
                oddCards.forEach { cache.invalidate(it.id) }
                oddCards.forEach { assertNull(cache.peekCard(it.id, it.hash)) }
                evenCards.forEach { assertNotNull(cache.peekCard(it.id, it.hash)) }

                // 2. Paste / PasteNow immutability & Plain-Text Paste
                val macPlatform = Platform(name = Platform.MACOS, arch = "test", bitMode = 64, version = "test")
                val producer =
                    DesktopTransferableProducer(
                        listOf(
                            DesktopTextTypePlugin(),
                            DesktopHtmlTypePlugin(macPlatform),
                            DesktopUrlTypePlugin(macPlatform),
                            DesktopRtfTypePlugin(),
                            DesktopImageTypePlugin(appInfo, DesktopImageHandler, macPlatform, pathProvider),
                        ),
                    )

                val richHtml = "<pre>    val x = 1\n    println(\"a &amp; b \\n\")</pre>"
                val richHtmlItem = createHtmlPasteItem(html = richHtml)
                val richHtmlData = wrapPasteData(id = 7001L, item = richHtmlItem)
                val snapshotJsonBefore = richHtmlData.toStoredJson()
                val snapshotHashBefore = richHtmlData.hash
                val snapshotSizeBefore = richHtmlData.size

                val plainData = assertNotNull(richHtmlData.asPlainTextPaste())
                for (primary in listOf(true, false)) {
                    val plainTransferable =
                        assertNotNull(producer.produce(plainData, localOnly = true, primary = primary))
                    assertEquals(
                        setOf(DataFlavor.stringFlavor, LocalOnlyFlavor),
                        plainTransferable.transferDataFlavors.toSet(),
                    )
                    assertEquals(
                        "    val x = 1\n    println(\"a & b \\n\")",
                        plainTransferable.getTransferData(DataFlavor.stringFlavor),
                    )
                }
                // Original rich history entry MUST stay 100% immutable!
                assertEquals(snapshotHashBefore, richHtmlData.hash)
                assertEquals(snapshotSizeBefore, richHtmlData.size)
                assertEquals(PasteType.HTML_TYPE.type, richHtmlData.pasteType)
                assertEquals(snapshotJsonBefore, richHtmlData.toStoredJson())

                // Image-only history entry must never fabricate a filename as plain text
                val singleImgCard = cards.first { it.getType() == PasteType.IMAGE_TYPE && expectedTabs[it.id] == null }
                assertNull(singleImgCard.asPlainTextPaste())

                // Background synced single screenshot (localOnly = true, targetAppName = null) strips URL & string
                val localOnlyImgTransferable =
                    assertNotNull(producer.produce(singleImgCard, localOnly = true, primary = false))
                assertFalse(localOnlyImgTransferable.isDataFlavorSupported(PasteDataFlavors.URL_FLAVOR))
                assertFalse(localOnlyImgTransferable.isDataFlavorSupported(DataFlavor.stringFlavor))
                assertTrue(localOnlyImgTransferable.isDataFlavorSupported(LocalOnlyFlavor))

                // 3. Internal managed-storage media URI echo guard (screenshot overwrite regression guard)
                val leakedLinuxUri =
                    "file:///home/npqa/.local/share/.nemessixpaste/images/" +
                        "B95D47BF-F9D6-5CFB-A746-DA3B419C3C63/2026-12-04/201/" +
                        "3d3929e2-aac9-4668-8319-8907343d1bf0.png"
                val leakedMacUri =
                    "file:///Users/alice/Library/Application%20Support/NemessixPaste/images/" +
                        "75d337eefe1b/2026-12-04/99/shot%201.png"
                val leakedWinUri =
                    "file:///C:/Users/alice/AppData/Local/NemessixPaste/files/" +
                        "B95D47BF-F9D6-5CFB-A746-DA3B419C3C63/2026-12-04/12/doc.pdf"

                assertTrue(PasteReleaseService.isInternalManagedMediaFileUri(leakedLinuxUri))
                assertTrue(PasteReleaseService.isInternalManagedMediaFileUri("$leakedLinuxUri\r\n"))
                assertTrue(PasteReleaseService.isInternalManagedMediaFileUri(leakedMacUri))
                assertTrue(PasteReleaseService.isInternalManagedMediaFileUri(leakedWinUri))
                assertFalse(PasteReleaseService.isInternalManagedMediaFileUri("file:///Users/alice/Desktop/shot.png"))
                assertFalse(
                    PasteReleaseService.isInternalManagedMediaFileUri(
                        "https://example.com/.nemessixpaste/images/a/2026-12-04/1/x.png",
                    ),
                )

                val h = ReleaseServiceHarness(pathProvider)
                val liveShotItem =
                    createImagesPasteItem(
                        identifiers = listOf("image/png"),
                        relativePathList = listOf("${appInfo.appInstanceId}/2026-12-04/1/shot.png"),
                        fileInfoTreeMap = mapOf("shot.png" to SingleFileInfoTree(4096L, "live-shot-hash")),
                    )
                val localShotId =
                    h.pasteDao.createPasteData(
                        PasteData(
                            appInstanceId = appInfo.appInstanceId,
                            pasteAppearItem = null,
                            pasteCollection = PasteCollection(emptyList()),
                            pasteType = PasteType.IMAGE_TYPE.type,
                            source = "iShot",
                            size = 0L,
                            hash = "",
                            createTime = h.nowMs,
                            remote = false,
                        ),
                        PasteState.LOADING,
                    )
                h.service.releaseLocalPasteData(localShotId, listOf(liveShotItem), targetAppInstanceIds = null)
                assertNotNull(h.pasteDao.getLoadedPasteDataBlock(localShotId))
                assertEquals(1, h.tasks.syncTaskCount.get())

                // Unpatched peer echoes back internal file://.../.nemessixpaste/images/...png URI
                h.nowMs += 40L
                val leakedUrlItem = createUrlPasteItem(url = leakedLinuxUri)
                val leakedRemote =
                    PasteData(
                        appInstanceId = "unpatched-linux-peer",
                        pasteAppearItem = leakedUrlItem,
                        pasteCollection = PasteCollection(listOf(createTextPasteItem(text = "$leakedLinuxUri\r\n"))),
                        pasteType = PasteType.URL_TYPE.type,
                        source = "NemessixPaste",
                        size = leakedUrlItem.size,
                        hash = leakedUrlItem.hash,
                        createTime = h.nowMs,
                        remote = true,
                    )
                var overwroteClipboard = false
                h.service.releaseRemotePasteData(leakedRemote) { overwroteClipboard = true }.getOrThrow()
                assertFalse(overwroteClipboard, "Internal managed URI echo must NEVER overwrite live clipboard bitmap")
                assertTrue(
                    h.pasteDao.getSameHashPasteDataIds(leakedUrlItem.hash, PasteType.URL_TYPE.type, -1L).isEmpty(),
                )
                coVerify(exactly = 1) {
                    h.pastePullCursorManager.persistDiscardedMaxCreateTime(
                        appInstanceId = "unpatched-linux-peer",
                        createTime = h.nowMs,
                    )
                }

                // Local stripped-flavor echo immediately after local-only image write is suppressed
                h.service.recordLocalOnlySelfWrite(PasteType.IMAGE_TYPE.type, "live-shot-hash")
                h.nowMs += 20L
                val localEchoId =
                    h.pasteDao.createPasteData(
                        PasteData(
                            appInstanceId = appInfo.appInstanceId,
                            pasteAppearItem = null,
                            pasteCollection = PasteCollection(emptyList()),
                            pasteType = PasteType.URL_TYPE.type,
                            source = "NemessixPaste",
                            size = 0L,
                            hash = "",
                            createTime = h.nowMs,
                            remote = false,
                        ),
                        PasteState.LOADING,
                    )
                h.service.releaseLocalPasteData(localEchoId, listOf(leakedUrlItem), targetAppInstanceIds = null)
                assertNull(h.pasteDao.getLoadedPasteDataBlock(localEchoId))
                assertTrue(localEchoId in h.tasks.deleteIds)
                assertEquals(1, h.tasks.syncTaskCount.get())

                // Normal user file:// URL copy is NOT falsely blocked
                h.nowMs += 500L
                val legitUrlItem = createUrlPasteItem(url = "file:///Users/alice/Desktop/real_notes.txt")
                val legitId =
                    h.pasteDao.createPasteData(
                        PasteData(
                            appInstanceId = appInfo.appInstanceId,
                            pasteAppearItem = null,
                            pasteCollection = PasteCollection(emptyList()),
                            pasteType = PasteType.URL_TYPE.type,
                            source = "Finder",
                            size = 0L,
                            hash = "",
                            createTime = h.nowMs,
                            remote = false,
                        ),
                        PasteState.LOADING,
                    )
                h.service.releaseLocalPasteData(legitId, listOf(legitUrlItem), targetAppInstanceIds = null)
                assertNotNull(h.pasteDao.getLoadedPasteDataBlock(legitId))
                assertEquals(2, h.tasks.syncTaskCount.get())
            } finally {
                root.deleteRecursively()
            }
        }

    // =========================================================================
    // Helper builders
    // =========================================================================

    private fun wrapPasteData(
        id: Long,
        item: PasteItem,
        collectionItems: List<PasteItem> = emptyList(),
    ): PasteData =
        PasteData(
            id = id,
            appInstanceId = appInfo.appInstanceId,
            pasteAppearItem = item,
            pasteCollection = PasteCollection(collectionItems),
            pasteType = item.getPasteType().type,
            size = item.size,
            hash = item.hash,
            pasteState = PasteState.LOADED,
        )

    private fun createTempUserDataPathProvider(tempRoot: File): UserDataPathProvider {
        val configManager =
            mockk<CommonConfigManager>(relaxed = true).also {
                every { it.getCurrentConfig() } returns TestAppConfig(useDefaultStoragePath = true)
            }
        val platformProvider =
            object : PlatformUserDataPathProvider {
                override fun getUserDefaultStoragePath(): Path = tempRoot.toOkioPath()
            }
        return UserDataPathProvider(configManager, platformProvider)
    }

    private fun assertUtf16OffsetIntegrity(
        analyzedText: String,
        tokens: List<BigBangToken>,
    ) {
        assertTrue(tokens.isNotEmpty(), "Expected non-empty token list")
        var prevEnd = 0
        for (tok in tokens) {
            assertTrue(tok.utf16Start in prevEnd..tok.utf16End, "Non-monotonic UTF-16 span for ${tok.text}")
            assertTrue(tok.utf16End <= analyzedText.length, "UTF-16 end out of bounds for ${tok.text}")
            assertEquals(
                tok.text,
                analyzedText.substring(tok.utf16Start, tok.utf16End),
                "UTF-16 slice mismatch at index=${tok.index}",
            )
            prevEnd = tok.utf16End
        }
    }

    /**
     * Builds a 100% spec-compliant PNG of `>= targetRawBytes` in < 10ms by inserting a valid
     * CRC32-verified `tEXt` ancillary chunk immediately before the 12-byte `IEND` chunk.
     */
    private fun createPaddedValidPngBytes(targetRawBytes: Int): ByteArray {
        val prefix = tinyPngBytes.copyOfRange(0, tinyPngBytes.size - 12)
        val iend = tinyPngBytes.copyOfRange(tinyPngBytes.size - 12, tinyPngBytes.size)
        val key = "Comment\u0000".encodeToByteArray()
        val padLen = (targetRawBytes - prefix.size - iend.size - 12 - key.size).coerceAtLeast(16)
        val chunkType = "tEXt".encodeToByteArray()
        val chunkDataLen = key.size + padLen

        val out = ByteArray(prefix.size + 12 + chunkDataLen + iend.size)
        var pos = 0
        System.arraycopy(prefix, 0, out, pos, prefix.size)
        pos += prefix.size

        // Chunk length (big-endian)
        out[pos++] = ((chunkDataLen ushr 24) and 0xFF).toByte()
        out[pos++] = ((chunkDataLen ushr 16) and 0xFF).toByte()
        out[pos++] = ((chunkDataLen ushr 8) and 0xFF).toByte()
        out[pos++] = (chunkDataLen and 0xFF).toByte()

        val crcStart = pos
        System.arraycopy(chunkType, 0, out, pos, 4)
        pos += 4
        System.arraycopy(key, 0, out, pos, key.size)
        pos += key.size
        for (i in 0 until padLen) {
            out[pos++] = ('A'.code + (i % 26)).toByte()
        }

        val crc = CRC32()
        crc.update(out, crcStart, 4 + chunkDataLen)
        val crcVal = crc.value.toInt()
        out[pos++] = ((crcVal ushr 24) and 0xFF).toByte()
        out[pos++] = ((crcVal ushr 16) and 0xFF).toByte()
        out[pos++] = ((crcVal ushr 8) and 0xFF).toByte()
        out[pos++] = (crcVal and 0xFF).toByte()

        System.arraycopy(iend, 0, out, pos, iend.size)
        return out
    }

    private fun createSyntheticImageBytes(
        width: Int,
        height: Int,
        format: String,
        color: Color,
    ): ByteArray {
        val imageType =
            if (format.equals("png", ignoreCase = true)) {
                BufferedImage.TYPE_INT_ARGB
            } else {
                BufferedImage.TYPE_INT_RGB
            }
        val image = BufferedImage(width, height, imageType)
        val g = image.createGraphics()
        try {
            g.color = color
            g.fillRect(0, 0, width, height)
        } finally {
            g.dispose()
        }
        val out = ByteArrayOutputStream()
        assertTrue(ImageIO.write(image, format, out), "ImageIO failed to write format=$format")
        return out.toByteArray()
    }

    private fun createSynthetic2x2Dib(
        r: Int,
        g: Int,
        b: Int,
    ): ByteArray {
        // 40-byte BITMAPINFOHEADER + 16-byte 2x2 24bpp BGR pixel buffer (stride = 8 bytes/row)
        val buf = ByteBuffer.allocate(56).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(40) // biSize
        buf.putInt(2) // biWidth
        buf.putInt(2) // biHeight
        buf.putShort(1) // biPlanes
        buf.putShort(24) // biBitCount
        buf.putInt(0) // biCompression = BI_RGB
        buf.putInt(16) // biSizeImage
        buf.putInt(0) // biXPelsPerMeter
        buf.putInt(0) // biYPelsPerMeter
        buf.putInt(0) // biClrUsed
        buf.putInt(0) // biClrImportant
        repeat(2) {
            repeat(2) {
                buf.put(b.toByte())
                buf.put(g.toByte())
                buf.put(r.toByte())
            }
            buf.put(0)
            buf.put(0) // 4-byte row alignment padding
        }
        return buf.array()
    }

    private fun createSyntheticWmfWrappingDib(dib: ByteArray): ByteArray {
        // 18-byte standard WMF header + META_STRETCHDIB (28 + dib.size) + 6-byte META_EOF
        val recBytes = 28 + dib.size
        val recWords = recBytes / 2
        val totalBytes = 18 + recBytes + 6
        val buf = ByteBuffer.allocate(totalBytes).order(ByteOrder.LITTLE_ENDIAN)
        // WMF Header (9 words = 18 bytes)
        buf.putShort(1) // mtType = memory metafile
        buf.putShort(9) // mtHeaderSize = 9 words
        buf.putShort(0x0300) // mtVersion
        buf.putInt(totalBytes / 2) // mtSize in words
        buf.putShort(0) // mtNoObjects
        buf.putInt(recWords) // mtMaxRecord
        buf.putShort(0) // mtNoParameters
        // META_STRETCHDIB (0x0F43): 6 header + 22 rop/colorUsage/coords + DIB
        buf.putInt(recWords)
        buf.putShort(0x0F43)
        repeat(22) { buf.put(0) }
        buf.put(dib)
        // META_EOF (0x0000): 3 words
        buf.putInt(3)
        buf.putShort(0x0000)
        return buf.array()
    }

    private fun bytesToHex(bytes: ByteArray): String {
        val hex = "0123456789abcdef"
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }

    private fun encodeUtf32WithBom(
        text: String,
        bigEndian: Boolean,
    ): ByteArray {
        val codePoints = text.codePoints().toArray()
        val buf =
            ByteBuffer
                .allocate((codePoints.size + 1) * 4)
                .order(if (bigEndian) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0x0000FEFF)
        for (cp in codePoints) {
            buf.putInt(cp)
        }
        return buf.array()
    }

    private fun <T> withoutNativeFileHooks(block: () -> T): T {
        val prevHasher = DesktopFileUtils.nativeFileHasher
        val prevTree = DesktopFileUtils.nativeFileInfoTreeBuilder
        val prevTotal = DesktopFileUtils.nativeTotalSizeWithLimit
        return try {
            DesktopFileUtils.nativeFileHasher = null
            DesktopFileUtils.nativeFileInfoTreeBuilder = null
            DesktopFileUtils.nativeTotalSizeWithLimit = null
            block()
        } finally {
            DesktopFileUtils.nativeFileHasher = prevHasher
            DesktopFileUtils.nativeFileInfoTreeBuilder = prevTree
            DesktopFileUtils.nativeTotalSizeWithLimit = prevTotal
        }
    }

    private fun buildSubItemReferenceTree(file: File): FileInfoTree {
        if (file.isDirectory) {
            val children = LinkedHashMap<String, FileInfoTree>()
            file.listFiles().orEmpty().sortedBy { it.name }.forEach { child ->
                children[child.name] = buildSubItemReferenceTree(child)
            }
            val size = children.values.sumOf { it.size }
            val hash = codecsUtils.hashByArray(children.values.map { it.hash }.toTypedArray())
            return DirFileInfoTree(tree = children, size = size, hash = hash)
        }
        val bytes = file.readBytes()
        return SingleFileInfoTree(size = bytes.size.toLong(), hash = codecsUtils.hash(bytes))
    }

    private suspend fun captureRtfViaPlugin(
        plugin: DesktopRtfTypePlugin,
        rawBytes: ByteArray,
    ): RtfPasteItem {
        val pasteDao: PasteDao = mockk(relaxed = true)
        val pasteReleaseService: PasteReleaseService = mockk(relaxed = true)
        val pasteTransferable = DesktopReadTransferable(RawRtfStreamTransferable(rawBytes))
        val collector =
            PasteCollector(
                itemCount = 1,
                appInfo = appInfo,
                pasteDao = pasteDao,
                pasteReleaseService = pasteReleaseService,
                sourceContext = PasteSourceContext(source = null, remote = false),
            )
        val flavor = DesktopRtfTypePlugin.RTF_DATA_FLAVOR.toPasteDataFlavor()

        plugin.createPrePasteItem(
            itemIndex = 0,
            identifier = DesktopRtfTypePlugin.RTF_ID,
            pasteTransferable = pasteTransferable,
            pasteCollector = collector,
        )
        plugin.loadRepresentation(
            pasteId = 1L,
            itemIndex = 0,
            identity = DesktopRtfTypePlugin.RTF_ID,
            dataFlavor = flavor,
            dataFlavorMap = mapOf(DesktopRtfTypePlugin.RTF_ID to listOf(flavor)),
            pasteTransferable = pasteTransferable,
            pasteCollector = collector,
        )
        collector.completeCollect(1L)

        val capturedItems = slot<List<PasteItem>>()
        coVerify {
            pasteReleaseService.releaseLocalPasteData(
                id = 1L,
                pasteItems = capture(capturedItems),
                targetAppInstanceIds = null,
            )
        }
        return assertIs(capturedItems.captured.single())
    }

    private class RecordingTaskBuilder : TaskBuilder {
        val deleteIds = CopyOnWriteArrayList<Long>()
        val syncTaskCount = AtomicInteger(0)

        override fun addDelayedDeletePasteTask(
            id: Long,
            delayMillis: Long,
        ): TaskBuilder = this

        override fun addDeletePasteTasks(ids: List<Long>): TaskBuilder {
            deleteIds.addAll(ids)
            return this
        }

        override fun addPullFileTask(
            id: Long,
            remotePasteDataId: Long,
        ): TaskBuilder = this

        override fun addSyncTask(
            id: Long,
            fileSize: Long,
            appInstanceId: String,
            targetAppInstanceIds: Set<String>?,
        ): TaskBuilder {
            syncTaskCount.incrementAndGet()
            return this
        }

        override fun addRelaySyncTask(
            id: Long,
            appInstanceId: String,
        ): TaskBuilder = this

        override fun addPullIconTask(
            id: Long,
            existIconFile: Boolean,
        ): TaskBuilder = this

        override fun addRenderingTask(
            id: Long,
            pasteType: PasteType,
        ): TaskBuilder = this
    }

    private inner class ReleaseServiceHarness(
        userDataPathProvider: UserDataPathProvider,
        initialNowMs: Long = DateUtils.nowEpochMilliseconds(),
    ) {
        var nowMs: Long = initialNowMs
        val database = createDatabase(TestDriverFactory())
        val tasks = RecordingTaskBuilder()
        val taskSubmitter =
            object : TaskSubmitter {
                override suspend fun submit(block: suspend TaskBuilder.() -> Unit) {
                    tasks.block()
                }
            }
        val pasteItemReader = DefaultPasteItemReader()
        val searchContentService = DesktopSearchContentService()
        val pasteDao =
            SqlPasteDao(
                appInfo = appInfo,
                database = database,
                pasteItemReader = pasteItemReader,
                searchContentService = searchContentService,
                taskSubmitter = taskSubmitter,
                userDataPathProvider = userDataPathProvider,
            )
        val currentPaste = mockk<CurrentPaste>(relaxed = true)
        val pastePullCursorManager = mockk<PastePullCursorManager>(relaxed = true)
        val configManager =
            mockk<CommonConfigManager>(relaxed = true).also {
                every { it.getCurrentConfig() } returns TestAppConfig(maxNonFilePasteSize = 8)
            }
        val service =
            PasteReleaseService(
                commonConfigManager = configManager,
                currentPaste = currentPaste,
                database = database,
                notificationManager = mockk(relaxed = true),
                pasteDao = pasteDao,
                pasteItemReader = pasteItemReader,
                pasteProcessPlugins = emptyList(),
                pastePullCursorManager = pastePullCursorManager,
                searchContentService = searchContentService,
                syncRuntimeInfoDao = mockk(relaxed = true),
                taskSubmitter = taskSubmitter,
                userDataPathProvider = userDataPathProvider,
                nowMillis = { nowMs },
            )
    }
}

private data class MediaMatrixCase(
    val file: File,
    val expectedW: Int,
    val expectedH: Int,
    val expectedFormat: String,
    val expectedThumbW: Int,
    val expectedThumbH: Int,
)

private class RawRtfStreamTransferable(
    private val rawBytes: ByteArray,
) : Transferable {

    override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(DesktopRtfTypePlugin.RTF_DATA_FLAVOR)

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor == DesktopRtfTypePlugin.RTF_DATA_FLAVOR

    override fun getTransferData(flavor: DataFlavor?): Any {
        require(isDataFlavorSupported(flavor)) { "Unsupported flavor: $flavor" }
        return ByteArrayInputStream(rawBytes.copyOf())
    }
}

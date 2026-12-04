package com.destroyedteam.nemessixpaste.ui.paste.inspector

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.BubbleWindowTab
import com.destroyedteam.nemessixpaste.core.nativecore.BigBangToken
import com.destroyedteam.nemessixpaste.core.nativecore.ChipCategory
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.RejoinMode
import com.destroyedteam.nemessixpaste.core.nativecore.TokenGranularity
import com.destroyedteam.nemessixpaste.core.nativecore.TokenizeOptions
import com.destroyedteam.nemessixpaste.i18n.DesktopCopywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.NemessixPasteColor
import com.destroyedteam.nemessixpaste.ui.theme.ThemeExt
import com.destroyedteam.nemessixpaste.ui.theme.ThemeState
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class InspectorAnalysisCacheTest {

    @Suppress("unused")
    private val jsonBootstrap = getJsonUtils()

    private fun copywriterFor(lang: String): GlobalCopywriter {
        val catalog = DesktopCopywriter(lang)
        return mockk {
            every { getText(any()) } answers { catalog.getText(firstArg()) }
        }
    }

    @Test
    fun `card cache deduplicates concurrent in-flight extraction and serves instant peek hits`() =
        runBlocking {
            val extractCalls = AtomicInteger(0)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)

            val mockExtractor =
                mockk<SubItemExtractorService> {
                    every { extractTextForBigBang(any()) } answers {
                        extractCalls.incrementAndGet()
                        entered.countDown()
                        release.await(3, TimeUnit.SECONDS)
                        "验证码：849201，查看 https://example.com"
                    }
                    every { extractAll(any()) } returns emptyList()
                }

            val cache =
                InspectorAnalysisCache(
                    subItemExtractor = mockExtractor,
                    extractDispatcher = Dispatchers.IO,
                    computeDispatcher = Dispatchers.Default,
                )

            val textItem = createTextPasteItem(text = "验证码：849201，查看 https://example.com")
            val data =
                PasteData(
                    id = 42L,
                    appInstanceId = "test",
                    pasteAppearItem = textItem,
                    pasteCollection = PasteCollection(emptyList()),
                    pasteType = PasteType.TEXT_TYPE.type,
                    size = textItem.size,
                    hash = "hash-42",
                    pasteState = PasteState.LOADED,
                )

            assertNull(cache.peekCard(42L, "hash-42"))

            val jobs = (1..5).map { async(Dispatchers.Default) { cache.getOrAnalyzeCard(data) } }
            assertTrue(entered.await(3, TimeUnit.SECONDS))
            release.countDown()
            val results = jobs.awaitAll()

            assertEquals(1, extractCalls.get(), "Concurrent callers must share one in-flight extraction")
            results.forEach { snap ->
                assertEquals(BubbleWindowTab.BIG_BANG, snap.autoBubbleTab)
                assertEquals("验证码：849201，查看 https://example.com", snap.bigBangText)
            }

            // Subsequent peek and getOrAnalyzeCard must hit cache with zero extra extractor calls.
            val peeked = assertNotNull(cache.peekCard(42L, "hash-42"))
            assertEquals(BubbleWindowTab.BIG_BANG, peeked.autoBubbleTab)
            cache.getOrAnalyzeCard(data)
            assertEquals(1, extractCalls.get())

            // Invalidation evicts the card cleanly.
            cache.invalidate(42L)
            assertNull(cache.peekCard(42L, "hash-42"))
        }

    @Test
    fun `big bang token cache slices long text cleanly, caches hits, and expands progressively`() =
        runBlocking {
            val tokenizeCalls = AtomicInteger(0)
            val tokenCache =
                BigBangTokenCache(
                    computeDispatcher = Dispatchers.Default,
                    tokenizer = { text, opts ->
                        tokenizeCalls.incrementAndGet()
                        tokenizeBigBangWithFallback(text, opts)
                    },
                )

            val paragraph = "NemessixPaste 跨平台剪贴板性能测试：验证码 619204，链接 https://example.com/docs?p=1。\n"
            val hugeText = paragraph.repeat(1_400) // ~98 KB
            assertTrue(hugeText.length > 50_000)

            assertNull(tokenCache.peek(hugeText, TokenGranularity.WORD, subSplitIdentifiers = false))

            val initial =
                tokenCache.getOrTokenize(
                    sourceText = hugeText,
                    granularity = TokenGranularity.WORD,
                    subSplitIdentifiers = false,
                    maxChars = BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT,
                )
            assertTrue(initial.isTruncated)
            assertEquals(hugeText.length, initial.totalCharCount)
            assertTrue(initial.analyzedCharCount <= BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT)
            assertTrue(initial.analyzedCharCount >= BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT / 2)
            assertTrue(initial.tokens.isNotEmpty())
            assertEquals(1, tokenizeCalls.get())

            // Repeat request must hit LRU synchronously without calling tokenizer again.
            val cached =
                assertNotNull(
                    tokenCache.peek(
                        sourceText = hugeText,
                        granularity = TokenGranularity.WORD,
                        subSplitIdentifiers = false,
                        maxChars = BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT,
                    ),
                )
            assertEquals(initial.tokens.size, cached.tokens.size)
            assertEquals(1, tokenizeCalls.get())

            // Expanding window tokenizes a larger slice and caches it independently.
            val nextLimit =
                BigBangTokenCache.expandCharLimit(
                    BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT,
                    TokenGranularity.WORD,
                )
            val expanded =
                tokenCache.getOrTokenize(
                    sourceText = hugeText,
                    granularity = TokenGranularity.WORD,
                    subSplitIdentifiers = false,
                    maxChars = nextLimit,
                )
            assertTrue(expanded.analyzedCharCount > initial.analyzedCharCount)
            assertTrue(expanded.tokens.size > initial.tokens.size)
            assertEquals(2, tokenizeCalls.get())
        }

    @Test
    fun `big bang token cache enforces bounded LRU and token budget`() =
        runBlocking {
            val tokenCache =
                BigBangTokenCache(
                    computeDispatcher = Dispatchers.Default,
                    tokenizer = { text, _ ->
                        (0 until 10).map { i ->
                            BigBangToken(
                                index = i,
                                text = "$text-$i",
                                byteStart = 0,
                                byteEnd = 1,
                                utf16Start = 0,
                                utf16End = 1,
                                category = ChipCategory.IDENTIFIER_EN,
                                rawTag = "x",
                            )
                        }
                    },
                    maxEntries = 3,
                    maxTotalTokens = 25,
                )

            tokenCache.getOrTokenize("alpha", TokenGranularity.WORD, false)
            tokenCache.getOrTokenize("beta", TokenGranularity.WORD, false)
            tokenCache.getOrTokenize("gamma", TokenGranularity.WORD, false)

            // Total budget = 25 tokens (each entry has 10), so only 2 newest entries survive.
            assertNull(tokenCache.peek("alpha", TokenGranularity.WORD, false))
            assertNotNull(tokenCache.peek("beta", TokenGranularity.WORD, false))
            assertNotNull(tokenCache.peek("gamma", TokenGranularity.WORD, false))
        }

    @Test
    fun `BigBangRejoiner matches Rust NemessixCoreBridge byte for byte across all rejoin modes`() {
        val sample = "Hello   world，测试 NemessixPaste v0.2.1 与 getPasteItem！"
        val tokens =
            tokenizeBigBangWithFallback(
                text = sample,
                options = TokenizeOptions(granularity = TokenGranularity.WORD),
            )
        assertTrue(tokens.size >= 5)

        val selections =
            listOf(
                listOf(0, 1), // contiguous slice (preserves triple space in SMART)
                listOf(0, tokens.lastIndex), // discontinuous across CJK/punct
                listOf(tokens.lastIndex, 0, 2, 0), // out-of-order + duplicates
                emptyList(),
            )

        for (mode in RejoinMode.entries) {
            for (sel in selections) {
                val kotlinOut = BigBangRejoiner.rejoin(sample, tokens, sel, mode)
                if (NemessixCoreBridge.isAvailable) {
                    val rustOut =
                        NemessixCoreBridge
                            .rejoinTokens(sample, tokens, sel, mode)
                            .getOrThrow()
                    assertEquals(
                        rustOut,
                        kotlinOut,
                        "Mismatch for mode=$mode selection=$sel",
                    )
                }
            }
        }

        // Direct semantic assertions (run even if native bridge is absent in CI).
        val hi = tokens.indexOfFirst { it.text == "Hello" }
        val wo = tokens.indexOfFirst { it.text == "world" }
        if (hi >= 0 && wo == hi + 1) {
            assertEquals("Hello   world", BigBangRejoiner.rejoin(sample, tokens, listOf(hi, wo), RejoinMode.SMART))
            assertEquals("Hello world", BigBangRejoiner.rejoin(sample, tokens, listOf(hi, wo), RejoinMode.SPACE))
            assertEquals("Hello\nworld", BigBangRejoiner.rejoin(sample, tokens, listOf(hi, wo), RejoinMode.NEWLINE))
            assertEquals("Helloworld", BigBangRejoiner.rejoin(sample, tokens, listOf(hi, wo), RejoinMode.RAW))
        }
    }

    @Test
    fun `packTokensIntoRows preserves every token in exact order`() {
        val tokens =
            (0 until 150).map { idx ->
                BigBangToken(
                    index = idx,
                    text = if (idx % 3 == 0) "中文长词组$idx" else "token_$idx",
                    byteStart = idx,
                    byteEnd = idx + 1,
                    utf16Start = idx,
                    utf16End = idx + 1,
                    category = ChipCategory.IDENTIFIER_EN,
                    rawTag = "x",
                )
            }
        val rows = packTokensIntoRows(tokens, availableWidthDp = 480f)
        assertTrue(rows.size in 10..80, "Expected balanced row packing, got ${rows.size} rows")
        assertEquals(tokens.map { it.index }, rows.flatMap { it.tokens }.map { it.index })
    }

    @Test
    fun `BigBangPanel renders 50KB long text cleanly off EDT and expands progressively on Load More`() {
        val chunk = "订单通知：验证码 849201，查看 https://github.com/DestroyedTeam/NemessixPaste 详情记录。\n"
        val longText = chunk.repeat(700) // ~50 KB
        assertTrue(longText.length > 40_000)

        val localCache = BigBangTokenCache(computeDispatcher = Dispatchers.Default)
        val cw = copywriterFor("zh")
        val theme = ThemeState.createThemeState(NemessixPasteColor, false, true, false)
        var copiedText: String? = null

        val scene =
            edt {
                ImageComposeScene(width = 576, height = 390, density = Density(1f)) {
                    CompositionLocalProvider(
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
                                        sourceText = longText,
                                        copywriter = cw,
                                        isMac = true,
                                        tokenCache = localCache,
                                        onPaste = {},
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
            // Wait for background tokenization to complete and truncated progressive banner to appear
            await(scene) {
                findByTag(scene, "bigbang_truncated_banner") != null &&
                    findByTag(scene, "bigbang_load_more_btn") != null &&
                    findByTag(scene, "bigbang_token_0") != null
            }

            val initialBannerText = nodeText(assertNotNull(findByTag(scene, "bigbang_truncated_banner")))
            val initialAnalyzed = initialBannerText.substringBefore("/").trim().toInt()
            assertTrue(initialAnalyzed <= BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT)

            // Click Load More -> expands analyzed character count cleanly off EDT
            edt {
                click(assertNotNull(findByTag(scene, "bigbang_load_more_btn")))
            }
            await(scene) {
                val banner = findByTag(scene, "bigbang_truncated_banner") ?: return@await false
                val currentAnalyzed = nodeText(banner).substringBefore("/").trim().toIntOrNull() ?: 0
                currentAnalyzed > initialAnalyzed
            }

            // Clicking chip 0 + copy must respond immediately via pure-Kotlin BigBangRejoiner
            edt {
                click(assertNotNull(findByTag(scene, "bigbang_token_0")))
            }
            await(scene) {
                val preview = findByTag(scene, "bigbang_preview_text")
                preview != null && nodeText(preview).isNotBlank() && findByTag(scene, "bigbang_clear_btn") != null
            }
            edt {
                click(assertNotNull(findByTag(scene, "bigbang_copy_btn")))
            }
            assertFalse(copiedText.isNullOrBlank())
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
        val deadline = System.nanoTime() + 6_000_000_000L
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
        buildString {
            fun visit(n: SemanticsNode) {
                n.config.getOrNull(SemanticsProperties.Text)?.forEach { append(it.text) }
                n.children.forEach(::visit)
            }
            visit(node)
        }

    private fun click(node: SemanticsNode) {
        val action =
            generateSequence(node) { it.parent }
                .firstNotNullOfOrNull { it.config.getOrNull(SemanticsActions.OnClick) }
        assertNotNull(action, "Node has no clickable ancestor")
        action.action?.invoke()
    }
}

package com.destroyedteam.nemessixpaste.ui.paste.inspector

import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.BubbleWindowTab
import com.destroyedteam.nemessixpaste.core.nativecore.BigBangResult
import com.destroyedteam.nemessixpaste.core.nativecore.BigBangToken
import com.destroyedteam.nemessixpaste.core.nativecore.ChipCategory
import com.destroyedteam.nemessixpaste.core.nativecore.EntityKind
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.RejoinMode
import com.destroyedteam.nemessixpaste.core.nativecore.TokenGranularity
import com.destroyedteam.nemessixpaste.core.nativecore.TokenizeOptions
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.extract.ExtractedSubItem
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

data class InspectorCardSnapshot(
    val pasteId: Long,
    val hash: String,
    val bigBangText: String?,
    val subItems: List<ExtractedSubItem>,
    val autoBubbleTab: BubbleWindowTab?,
)

data class BigBangTokenizedSnapshot(
    val analyzedText: String,
    val tokens: List<BigBangToken>,
    val entityGroups: Map<EntityKind, List<Int>>,
    val entityGroupsNoPunct: Map<EntityKind, List<Int>>,
    val analyzedCharCount: Int,
    val totalCharCount: Int,
    val isTruncated: Boolean,
)

data class BigBangTokenRow(
    val rowIndex: Int,
    val tokens: List<BigBangToken>,
)

/**
 * Pure-Kotlin exact mirror of `crates/nemessix-core/src/bigbang/rejoin.rs`.
 * Eliminates multi-megabyte JSON + JNA FFI round-trips on every chip click and drag frame.
 */
object BigBangRejoiner {

    fun rejoin(
        originalText: String,
        tokens: List<BigBangToken>,
        selectedIndices: Collection<Int>,
        mode: RejoinMode,
    ): String {
        if (selectedIndices.isEmpty() || tokens.isEmpty()) return ""
        val idxs =
            selectedIndices
                .asSequence()
                .filter { it in tokens.indices }
                .distinct()
                .sorted()
                .toList()
        if (idxs.isEmpty()) return ""

        return when (mode) {
            RejoinMode.SPACE -> idxs.joinToString(" ") { tokens[it].text }
            RejoinMode.NEWLINE -> idxs.joinToString("\n") { tokens[it].text }
            RejoinMode.RAW -> buildString { idxs.forEach { append(tokens[it].text) } }
            RejoinMode.SMART -> rejoinSmart(originalText, tokens, idxs)
        }
    }

    private fun rejoinSmart(
        originalText: String,
        tokens: List<BigBangToken>,
        idxs: List<Int>,
    ): String {
        var contiguous = true
        for (i in 1 until idxs.size) {
            if (idxs[i] != idxs[i - 1] + 1) {
                contiguous = false
                break
            }
        }
        if (contiguous) {
            val first = tokens[idxs.first()]
            val last = tokens[idxs.last()]
            if (first.utf16Start in 0..last.utf16End && last.utf16End <= originalText.length) {
                return originalText.substring(first.utf16Start, last.utf16End)
            }
        }

        val out = StringBuilder()
        for (pos in idxs.indices) {
            val cur = tokens[idxs[pos]].text
            if (pos > 0) {
                val prev = tokens[idxs[pos - 1]].text
                val prevLast = prev.lastOrNull()
                val curFirst = cur.firstOrNull()
                if (prevLast != null && curFirst != null && !isPurePunctuation(prev) && !isPurePunctuation(cur)) {
                    val needSpace =
                        (isLatinOrDigit(prevLast) && isLatinOrDigit(curFirst)) ||
                            (isCjk(prevLast) && isLatinOrDigit(curFirst)) ||
                            (isLatinOrDigit(prevLast) && isCjk(curFirst))
                    if (needSpace) {
                        out.append(' ')
                    }
                }
            }
            out.append(cur)
        }
        return out.toString()
    }

    private fun isCjk(c: Char): Boolean {
        val cp = c.code
        return cp in 0x4E00..0x9FFF ||
            cp in 0x3400..0x4DBF ||
            cp in 0x3040..0x30FF ||
            cp in 0xAC00..0xD7AF
    }

    private fun isLatinOrDigit(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9'

    private fun isPurePunctuation(s: String): Boolean =
        s.isNotEmpty() &&
            s.all { c ->
                val cp = c.code
                (cp in 0x21..0x2F || cp in 0x3A..0x40 || cp in 0x5B..0x60 || cp in 0x7B..0x7E) ||
                    c in "，。！？、；：“”‘’（）【】《》「」『』—…·～¥￥"
            }
}

/**
 * Slices long text cleanly at a nearby newline, sentence end, or whitespace boundary without
 * splitting UTF-16 surrogate pairs so initial Big Bang opening stays sub-16ms even on 500 KB clips.
 */
internal fun sliceTextAtCleanBoundary(
    text: String,
    maxChars: Int,
): String {
    if (maxChars <= 0 || text.length <= maxChars) return text
    var cut = min(maxChars, text.length)
    val searchStart = (cut - 240).coerceAtLeast(maxChars / 2)
    var bestBoundary = -1
    for (i in cut - 1 downTo searchStart) {
        val ch = text[i]
        if (ch == '\n') {
            bestBoundary = i + 1
            break
        }
        if (bestBoundary < 0 && (ch.isWhitespace() || ch in "。！？；.!?,，、")) {
            bestBoundary = i + 1
        }
    }
    if (bestBoundary > 0) {
        cut = bestBoundary
    }
    if (cut > 0 && cut < text.length && Character.isHighSurrogate(text[cut - 1])) {
        cut -= 1
    }
    return text.substring(0, cut.coerceAtLeast(1))
}

/**
 * Packs tokens into approximate display rows in O(N) so [androidx.compose.foundation.lazy.LazyColumn]
 * virtualizes long-text Big Bang token grids instead of eagerly laying out thousands of chips at once.
 */
internal fun packTokensIntoRows(
    tokens: List<BigBangToken>,
    availableWidthDp: Float,
): List<BigBangTokenRow> {
    if (tokens.isEmpty()) return emptyList()
    val maxRowWidth = availableWidthDp.coerceAtLeast(220f)
    val gapDp = 7f
    val rows = ArrayList<BigBangTokenRow>((tokens.size / 6).coerceAtLeast(1))
    var currentRow = ArrayList<BigBangToken>(10)
    var currentWidth = 0f

    for (token in tokens) {
        val chipWidth = estimateTokenChipWidthDp(token)
        val needed = if (currentRow.isEmpty()) chipWidth else currentWidth + gapDp + chipWidth
        if (currentRow.isNotEmpty() && needed > maxRowWidth) {
            rows.add(BigBangTokenRow(rows.size, currentRow))
            currentRow = ArrayList(10)
            currentRow.add(token)
            currentWidth = chipWidth
        } else {
            currentRow.add(token)
            currentWidth = needed
        }
    }
    if (currentRow.isNotEmpty()) {
        rows.add(BigBangTokenRow(rows.size, currentRow))
    }
    return rows
}

private fun estimateTokenChipWidthDp(token: BigBangToken): Float {
    val padding = if (token.isPunctuation) 16f else 22f
    val accentBar = if (token.entityKind != null) 8f else 0f
    var textWidth = 0f
    val s = token.text
    for (i in s.indices) {
        val cp = s[i].code
        textWidth +=
            when {
                cp in 0x2E80..0x9FFF || cp in 0xAC00..0xD7AF || cp in 0xF900..0xFAFF || cp >= 0xFF00 -> 13.0f
                s[i].isUpperCase() -> 8.2f
                else -> 7.4f
            }
        if (textWidth >= 340f) {
            textWidth = 340f
            break
        }
    }
    return (padding + accentBar + textWidth).coerceIn(24f, 384f)
}

/**
 * Thread-safe bounded LRU cache with in-flight request deduplication for Big Bang tokenization.
 * Usable both through the Koin-managed [InspectorAnalysisCache] and directly in standalone tests.
 */
class BigBangTokenCache(
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val tokenizer: (String, TokenizeOptions) -> List<BigBangToken> = ::tokenizeBigBangWithFallback,
    private val maxEntries: Int = MAX_TOKEN_CACHE_ENTRIES,
    private val maxTotalTokens: Int = MAX_CACHED_TOKENS,
) {

    companion object {
        const val INITIAL_WORD_CHAR_LIMIT = 4_000
        const val WORD_EXPAND_STEP = 4_000
        const val MAX_WORD_CHAR_LIMIT = 32_000

        const val INITIAL_CHAR_LIMIT = 800
        const val CHAR_EXPAND_STEP = 800
        const val MAX_CHAR_LIMIT = 6_400

        private const val MAX_TOKEN_CACHE_ENTRIES = 64
        private const val MAX_CACHED_TOKENS = 48_000
        private const val MAX_SYNC_PEEK_CHARS = 64_000
        private const val MAX_REF_DIGEST_ENTRIES = 32

        fun defaultCharLimit(granularity: TokenGranularity): Int =
            when (granularity) {
                TokenGranularity.WORD -> INITIAL_WORD_CHAR_LIMIT
                TokenGranularity.CHAR -> INITIAL_CHAR_LIMIT
            }

        fun expandCharLimit(
            currentLimit: Int,
            granularity: TokenGranularity,
        ): Int =
            when (granularity) {
                TokenGranularity.WORD -> (currentLimit + WORD_EXPAND_STEP).coerceAtMost(MAX_WORD_CHAR_LIMIT)
                TokenGranularity.CHAR -> (currentLimit + CHAR_EXPAND_STEP).coerceAtMost(MAX_CHAR_LIMIT)
            }

        fun maxCharLimit(granularity: TokenGranularity): Int =
            when (granularity) {
                TokenGranularity.WORD -> MAX_WORD_CHAR_LIMIT
                TokenGranularity.CHAR -> MAX_CHAR_LIMIT
            }
    }

    private data class Key(
        val digestHex: String,
        val totalLength: Int,
        val granularity: TokenGranularity,
        val subSplitIdentifiers: Boolean,
        val effectiveCharLimit: Int,
    )

    private val lock = Any()
    private val lru =
        object : LinkedHashMap<Key, BigBangTokenizedSnapshot>(maxEntries + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, BigBangTokenizedSnapshot>?): Boolean =
                size > maxEntries
        }
    private var cachedTokenCount = 0
    private val refDigests = ArrayDeque<Pair<WeakReference<String>, String>>(MAX_REF_DIGEST_ENTRIES + 1)
    private val inFlight = ConcurrentHashMap<Key, Deferred<BigBangTokenizedSnapshot>>()
    private val scope = CoroutineScope(SupervisorJob() + computeDispatcher + CoroutineName("BigBangTokenCache"))

    private fun findDigestByRefLocked(sourceText: String): String? {
        val iter = refDigests.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            val ref = entry.first.get()
            if (ref == null) {
                iter.remove()
            } else if (ref === sourceText) {
                return entry.second
            }
        }
        return null
    }

    private fun rememberDigestByRefLocked(
        sourceText: String,
        digestHex: String,
    ) {
        if (findDigestByRefLocked(sourceText) != null) return
        refDigests.addLast(WeakReference(sourceText) to digestHex)
        while (refDigests.size > MAX_REF_DIGEST_ENTRIES) {
            refDigests.removeFirst()
        }
    }

    private fun buildKeyWithDigest(
        digestHex: String,
        totalLength: Int,
        granularity: TokenGranularity,
        subSplitIdentifiers: Boolean,
        maxChars: Int,
    ): Key {
        val effectiveLimit = if (totalLength <= maxChars) Int.MAX_VALUE else maxChars
        return Key(
            digestHex = digestHex,
            totalLength = totalLength,
            granularity = granularity,
            subSplitIdentifiers = subSplitIdentifiers,
            effectiveCharLimit = effectiveLimit,
        )
    }

    fun peek(
        sourceText: String,
        granularity: TokenGranularity,
        subSplitIdentifiers: Boolean,
        maxChars: Int = defaultCharLimit(granularity),
    ): BigBangTokenizedSnapshot? {
        if (sourceText.isEmpty()) {
            return EMPTY_SNAPSHOT
        }
        synchronized(lock) {
            val refDigest = findDigestByRefLocked(sourceText)
            if (refDigest != null) {
                return lru[buildKeyWithDigest(refDigest, sourceText.length, granularity, subSplitIdentifiers, maxChars)]
            }
        }
        // Never hash multi-MB strings synchronously on the AWT EDT during composition;
        // let getOrTokenize hash and resolve the cache hit off-EDT on computeDispatcher.
        if (sourceText.length > MAX_SYNC_PEEK_CHARS) {
            return null
        }
        val digestHex = sha256PrefixHex(sourceText)
        val key = buildKeyWithDigest(digestHex, sourceText.length, granularity, subSplitIdentifiers, maxChars)
        synchronized(lock) {
            rememberDigestByRefLocked(sourceText, digestHex)
            return lru[key]
        }
    }

    suspend fun getOrTokenize(
        sourceText: String,
        granularity: TokenGranularity,
        subSplitIdentifiers: Boolean,
        maxChars: Int = defaultCharLimit(granularity),
    ): BigBangTokenizedSnapshot {
        if (sourceText.isEmpty()) {
            return EMPTY_SNAPSHOT
        }
        val fastRefDigest = synchronized(lock) { findDigestByRefLocked(sourceText) }
        val digestHex =
            fastRefDigest ?: withContext(computeDispatcher) {
                val computed = sha256PrefixHex(sourceText)
                synchronized(lock) {
                    rememberDigestByRefLocked(sourceText, computed)
                }
                computed
            }
        val key = buildKeyWithDigest(digestHex, sourceText.length, granularity, subSplitIdentifiers, maxChars)
        synchronized(lock) {
            lru[key]?.let { return it }
        }
        val deferred =
            inFlight.computeIfAbsent(key) {
                scope.async {
                    try {
                        val analyzedText = sliceTextAtCleanBoundary(sourceText, maxChars)
                        val tokens =
                            tokenizer(
                                analyzedText,
                                TokenizeOptions(
                                    granularity = granularity,
                                    subSplitIdentifiers = subSplitIdentifiers,
                                    hidePunctuation = false,
                                ),
                            )
                        val entityGroups = buildEntityGroups(tokens, hidePunctuation = false)
                        val entityGroupsNoPunct = buildEntityGroups(tokens, hidePunctuation = true)
                        val snapshot =
                            BigBangTokenizedSnapshot(
                                analyzedText = analyzedText,
                                tokens = tokens,
                                entityGroups = entityGroups,
                                entityGroupsNoPunct = entityGroupsNoPunct,
                                analyzedCharCount = analyzedText.length,
                                totalCharCount = sourceText.length,
                                isTruncated = analyzedText.length < sourceText.length,
                            )
                        put(key, snapshot)
                        snapshot
                    } finally {
                        inFlight.remove(key)
                    }
                }
            }
        return deferred.await()
    }

    fun seedFromPrecomputed(
        sourceText: String,
        granularity: TokenGranularity = TokenGranularity.WORD,
        subSplitIdentifiers: Boolean = false,
        maxChars: Int = defaultCharLimit(granularity),
        analyzedText: String,
        rustResult: BigBangResult,
    ) {
        if (sourceText.isEmpty() || analyzedText.isEmpty()) return
        val digestHex =
            synchronized(lock) { findDigestByRefLocked(sourceText) }
                ?: sha256PrefixHex(sourceText).also { computed ->
                    synchronized(lock) {
                        rememberDigestByRefLocked(sourceText, computed)
                    }
                }
        val key = buildKeyWithDigest(digestHex, sourceText.length, granularity, subSplitIdentifiers, maxChars)
        val tokens = rustResult.tokens
        val entityGroups = buildEntityGroups(tokens, hidePunctuation = false)
        val entityGroupsNoPunct = buildEntityGroups(tokens, hidePunctuation = true)
        val analyzedCharCount = analyzedText.length.coerceAtMost(sourceText.length)
        val snapshot =
            BigBangTokenizedSnapshot(
                analyzedText = analyzedText,
                tokens = tokens,
                entityGroups = entityGroups,
                entityGroupsNoPunct = entityGroupsNoPunct,
                analyzedCharCount = analyzedCharCount,
                totalCharCount = sourceText.length,
                isTruncated = analyzedCharCount < sourceText.length,
            )
        put(key, snapshot)
    }

    private fun put(
        key: Key,
        snapshot: BigBangTokenizedSnapshot,
    ) {
        synchronized(lock) {
            lru.remove(key)?.let { old -> cachedTokenCount -= old.tokens.size }
            lru[key] = snapshot
            cachedTokenCount += snapshot.tokens.size
            val iter = lru.entries.iterator()
            while (iter.hasNext() && (lru.size > maxEntries || (cachedTokenCount > maxTotalTokens && lru.size > 1))) {
                val eldest = iter.next()
                cachedTokenCount -= eldest.value.tokens.size
                iter.remove()
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            lru.clear()
            refDigests.clear()
            cachedTokenCount = 0
        }
    }

    private fun buildEntityGroups(
        tokens: List<BigBangToken>,
        hidePunctuation: Boolean,
    ): Map<EntityKind, List<Int>> {
        val grouped = LinkedHashMap<EntityKind, MutableList<Int>>()
        for (token in tokens) {
            if (hidePunctuation && token.isPunctuation) continue
            val kind = token.entityKind ?: continue
            grouped.getOrPut(kind) { ArrayList() }.add(token.index)
        }
        return grouped
    }

    private fun sha256PrefixHex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val chars = CharArray(32)
        val hex = "0123456789abcdef"
        for (i in 0 until 16) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = hex[v ushr 4]
            chars[i * 2 + 1] = hex[v and 0x0F]
        }
        return String(chars)
    }

    private val EMPTY_SNAPSHOT =
        BigBangTokenizedSnapshot(
            analyzedText = "",
            tokens = emptyList(),
            entityGroups = emptyMap(),
            entityGroupsNoPunct = emptyMap(),
            analyzedCharCount = 0,
            totalCharCount = 0,
            isTruncated = false,
        )
}

/**
 * Centralized background scheduler and shared LRU cache for the floating [com.destroyedteam.nemessixpaste.ui.BubbleWindow]
 * inspector. Eliminates synchronous AWT EDT parsing, deduplicates redundant extractions across
 * `SidePasteboardContentView`, `BubbleWindow`, `SubItemInspectorView`, and `BigBangContentView`,
 * and prefetches visible shelf cards quietly on background threads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class InspectorAnalysisCache(
    private val subItemExtractor: SubItemExtractorService,
    private val extractDispatcher: CoroutineDispatcher = ioDispatcher,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(2),
    val tokenCache: BigBangTokenCache = BigBangTokenCache(computeDispatcher = computeDispatcher),
) {

    companion object {
        private const val MAX_CARD_CACHE_ENTRIES = 96
        private const val MAX_PREFETCH_CARDS = 12

        val sharedFallbackTokenCache: BigBangTokenCache by lazy { BigBangTokenCache() }
    }

    private data class CardKey(
        val pasteId: Long,
        val hash: String,
    )

    private val logger = KotlinLogging.logger {}
    private val cardLock = Any()
    private val cardLru =
        object : LinkedHashMap<CardKey, InspectorCardSnapshot>(MAX_CARD_CACHE_ENTRIES + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CardKey, InspectorCardSnapshot>?): Boolean =
                size > MAX_CARD_CACHE_ENTRIES
        }
    private val inFlightCards = ConcurrentHashMap<CardKey, Deferred<InspectorCardSnapshot>>()
    private val schedulerScope =
        CoroutineScope(SupervisorJob() + computeDispatcher + CoroutineName("InspectorAnalysisCache"))
    private val warmedUp = AtomicBoolean(false)

    @Volatile
    private var prefetchJob: Job? = null

    /**
     * Quietly warms up the Rust Jieba dictionary and ICU4X segmenters on a background worker so the
     * very first Big Bang open never pays a cold-start spike.
     */
    fun warmUpAsync() {
        if (!warmedUp.compareAndSet(false, true)) return
        schedulerScope.launch {
            runCatching {
                if (NemessixCoreBridge.isAvailable) {
                    NemessixCoreBridge.tokenizeBigBang(
                        text = "预热 warmup https://example.com 123456",
                        options = TokenizeOptions(),
                    )
                }
            }.onFailure { e ->
                if (e is CancellationException) throw e
                logger.debug(e) { "Background tokenizer warm-up skipped" }
            }
        }
    }

    fun peekCard(
        pasteId: Long,
        hash: String,
    ): InspectorCardSnapshot? {
        if (pasteId <= 0L) return null
        val key = CardKey(pasteId, hash)
        synchronized(cardLock) {
            return cardLru[key]
        }
    }

    suspend fun getOrAnalyzeCard(pasteData: PasteData): InspectorCardSnapshot {
        val key = CardKey(pasteData.id, pasteData.hash)
        synchronized(cardLock) {
            cardLru[key]?.let { return it }
        }
        val deferred =
            inFlightCards.computeIfAbsent(key) {
                schedulerScope.async(extractDispatcher) {
                    try {
                        val analysis =
                            BubbleAutoPolicy.analyzeForBubbleWithPrefetch(
                                pasteData = pasteData,
                                extractor = subItemExtractor,
                                includeInitialBigBang = true,
                            )
                        val snapshot = analysis.snapshot
                        val bigBangText = snapshot.bigBangText
                        val prefetchedBigBang = analysis.prefetchedBigBang
                        val prefetchedAnalyzedText = analysis.prefetchedBigBangAnalyzedText
                        if (prefetchedBigBang != null &&
                            prefetchedAnalyzedText != null &&
                            !bigBangText.isNullOrBlank()
                        ) {
                            tokenCache.seedFromPrecomputed(
                                sourceText = bigBangText,
                                granularity = TokenGranularity.WORD,
                                subSplitIdentifiers = false,
                                maxChars = BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT,
                                analyzedText = prefetchedAnalyzedText,
                                rustResult = prefetchedBigBang,
                            )
                        }
                        synchronized(cardLock) {
                            cardLru[key] = snapshot
                        }
                        snapshot
                    } finally {
                        inFlightCards.remove(key)
                    }
                }
            }
        return deferred.await()
    }

    fun peekBigBang(
        sourceText: String,
        granularity: TokenGranularity,
        subSplitIdentifiers: Boolean,
        maxChars: Int = BigBangTokenCache.defaultCharLimit(granularity),
    ): BigBangTokenizedSnapshot? = tokenCache.peek(sourceText, granularity, subSplitIdentifiers, maxChars)

    suspend fun getOrTokenize(
        sourceText: String,
        granularity: TokenGranularity,
        subSplitIdentifiers: Boolean,
        maxChars: Int = BigBangTokenCache.defaultCharLimit(granularity),
    ): BigBangTokenizedSnapshot = tokenCache.getOrTokenize(sourceText, granularity, subSplitIdentifiers, maxChars)

    /**
     * Schedules low-priority background prefetch for visible/nearby shelf cards, cancelling any
     * superseded batch when the user scrolls or closes the shelf.
     */
    fun schedulePrefetch(cards: List<PasteData>) {
        warmUpAsync()
        val previous = prefetchJob
        val candidates =
            cards
                .asSequence()
                .filter { it.id > 0L && it.pasteState == PasteState.LOADED }
                .take(MAX_PREFETCH_CARDS)
                .toList()
        if (candidates.isEmpty()) {
            previous?.cancel()
            prefetchJob = null
            return
        }
        val nextJob =
            schedulerScope.launch {
                for (card in candidates) {
                    try {
                        val summary = getOrAnalyzeCard(card)
                        val text = summary.bigBangText
                        if (!text.isNullOrBlank()) {
                            tokenCache.getOrTokenize(
                                sourceText = text,
                                granularity = TokenGranularity.WORD,
                                subSplitIdentifiers = false,
                                maxChars = BigBangTokenCache.INITIAL_WORD_CHAR_LIMIT,
                            )
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (e: Exception) {
                        logger.debug(e) { "Background inspector prefetch skipped for pasteId=${card.id}" }
                    }
                }
            }
        prefetchJob = nextJob
        previous?.cancel()
    }

    fun cancelPrefetch() {
        prefetchJob?.cancel()
        prefetchJob = null
    }

    fun invalidate(pasteId: Long) {
        synchronized(cardLock) {
            cardLru.keys.removeIf { it.pasteId == pasteId }
        }
    }
}

internal fun tokenizeBigBangWithFallback(
    text: String,
    options: TokenizeOptions,
): List<BigBangToken> {
    if (NemessixCoreBridge.isAvailable) {
        val result = NemessixCoreBridge.tokenizeBigBang(text, options).getOrNull()
        if (result != null) return result.tokens
    }
    val tokens = mutableListOf<BigBangToken>()
    var idx = 0
    val regex = Regex("\\S+")
    for (match in regex.findAll(text)) {
        tokens.add(
            BigBangToken(
                index = idx++,
                text = match.value,
                byteStart = match.range.first,
                byteEnd = match.range.last + 1,
                utf16Start = match.range.first,
                utf16End = match.range.last + 1,
                category = ChipCategory.IDENTIFIER_EN,
                rawTag = "x",
            ),
        )
    }
    return tokens
}

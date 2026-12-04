package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.ui.unit.IntSize
import com.destroyedteam.nemessixpaste.core.nativecore.HtmlAnalyzeOptions
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.RtfAnalyzeOptions
import com.destroyedteam.nemessixpaste.image.ImageHandler
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.DefaultPasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.HtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.utils.FileUtils
import com.destroyedteam.nemessixpaste.utils.getHtmlUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.github.benmanes.caffeine.cache.Cache
import com.github.benmanes.caffeine.cache.Caffeine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okio.Path
import java.awt.image.BufferedImage
import java.util.concurrent.TimeUnit

private const val RICH_PREVIEW_CACHE_MAX_WEIGHT = 2 * 1024 * 1024L
private const val IMAGE_METADATA_CACHE_MAX_SIZE = 512L
private const val SIDE_PREVIEW_CACHE_EXPIRE_MINUTES = 5L
private const val RICH_PREVIEW_TEXT_LIMIT = 4096

internal data class RichTextPreview(
    val charCount: Int,
    val previewText: String,
)

internal data class RichTextPreviewResult(
    val key: RichTextPreviewCacheKey,
    val preview: RichTextPreview,
)

internal data class RichTextPreviewCacheKey(
    val type: PasteType,
    val hash: String,
    val size: Long,
)

internal data class ImagePreviewMetadata(
    val intSize: IntSize?,
    val fileSize: Long,
)

internal data class ImagePreviewMetadataResult(
    val requestKey: ImagePreviewMetadataRequestKey,
    val metadata: ImagePreviewMetadata,
)

internal data class ImagePreviewMetadataRequestKey(
    val imagePath: Path,
    val pasteHash: String,
    val pasteSize: Long,
)

internal data class ImagePreviewMetadataCacheKey(
    val path: String,
    val pasteHash: String,
    val pasteSize: Long,
    val fileSize: Long,
    val lastModifiedAtMillis: Long?,
)

internal fun richTextPreviewCacheKey(pasteItem: PasteItem): RichTextPreviewCacheKey =
    RichTextPreviewCacheKey(
        type = pasteItem.getPasteType(),
        hash = pasteItem.hash,
        size = pasteItem.size,
    )

internal fun richTextPreviewWeight(preview: RichTextPreview): Int =
    preview.previewText.length
        .coerceAtLeast(1)
        .coerceAtMost(Int.MAX_VALUE)

internal fun shouldPlayAnimatedPreview(
    isSearchWindowVisible: Boolean,
    isScrolling: Boolean,
    isCurrentItemVisible: Boolean,
    isSelected: Boolean = true,
    isReducedMotion: Boolean = false,
): Boolean =
    isSearchWindowVisible &&
        !isScrolling &&
        isCurrentItemVisible &&
        isSelected &&
        !isReducedMotion

internal fun shouldComposeAnimatedPreview(
    isSearchWindowVisible: Boolean,
    isCurrentItemVisible: Boolean,
): Boolean = isSearchWindowVisible && isCurrentItemVisible

internal fun shouldStartAnimatedDecoder(
    isSearchWindowVisible: Boolean,
    isScrolling: Boolean,
    isCurrentItemVisible: Boolean,
    isSelected: Boolean,
    isReducedMotion: Boolean,
): Boolean =
    isSelected &&
        !isReducedMotion &&
        !isScrolling &&
        shouldComposeAnimatedPreview(
            isSearchWindowVisible = isSearchWindowVisible,
            isCurrentItemVisible = isCurrentItemVisible,
        )

internal fun imagePreviewMetadataCacheKey(
    requestKey: ImagePreviewMetadataRequestKey,
    fileSize: Long,
    lastModifiedAtMillis: Long?,
): ImagePreviewMetadataCacheKey =
    ImagePreviewMetadataCacheKey(
        path = requestKey.imagePath.toString(),
        pasteHash = requestKey.pasteHash,
        pasteSize = requestKey.pasteSize,
        fileSize = fileSize,
        lastModifiedAtMillis = lastModifiedAtMillis,
    )

internal object SidePreviewCaches {

    private val previewWorkers = Semaphore(2)

    /** Compatibility preparation shares the exact same two permits as visible/prefetched previews. */
    internal suspend fun <T> withMacShelfPreparation(block: suspend () -> T): T =
        previewWorkers.withPermit { withContext(ioDispatcher) { block() } }

    /** Same permits as visible/prefetched rich previews; no extra pool or retained metadata cache. */
    suspend fun getMacShelfContentSummary(data: PasteData): MacShelfContentSummary =
        previewWorkers.withPermit {
            withContext(ioDispatcher) {
                val context = currentCoroutineContext()
                summarizeMacShelfContent(data) { context.ensureActive() }
            }
        }

    private val richTextPreviewCache: Cache<RichTextPreviewCacheKey, RichTextPreview> =
        Caffeine
            .newBuilder()
            .maximumWeight(RICH_PREVIEW_CACHE_MAX_WEIGHT)
            .weigher<RichTextPreviewCacheKey, RichTextPreview> { _, preview -> richTextPreviewWeight(preview) }
            .expireAfterWrite(SIDE_PREVIEW_CACHE_EXPIRE_MINUTES, TimeUnit.MINUTES)
            .build()

    private val imageMetadataCache: Cache<ImagePreviewMetadataCacheKey, ImagePreviewMetadata> =
        Caffeine
            .newBuilder()
            .maximumSize(IMAGE_METADATA_CACHE_MAX_SIZE)
            .expireAfterWrite(SIDE_PREVIEW_CACHE_EXPIRE_MINUTES, TimeUnit.MINUTES)
            .build()

    suspend fun getRichTextPreview(
        pasteItem: PasteItem,
        pasteItemReader: PasteItemReader,
    ): RichTextPreview =
        previewWorkers.withPermit {
            withContext(ioDispatcher) {
                richTextPreviewCache.get(richTextPreviewCacheKey(pasteItem)) {
                    // The search reader returns sanitized HTML, with entities still encoded.
                    // BasicText needs actual text nodes instead. Keep this conversion inside
                    // the bounded IO preview cache; never replace the stored HTML payload.
                    if (NemessixCoreBridge.isAvailable) {
                        when (pasteItem) {
                            is HtmlPasteItem -> {
                                NemessixCoreBridge
                                    .analyzeHtml(
                                        html = pasteItem.html,
                                        options = HtmlAnalyzeOptions(maxPlainChars = RICH_PREVIEW_TEXT_LIMIT),
                                    ).getOrNull()
                                    ?.let { analyzed ->
                                        return@get RichTextPreview(
                                            charCount = analyzed.totalPlainChars,
                                            previewText = analyzed.plainText,
                                        )
                                    }
                            }
                            is RtfPasteItem -> {
                                if (pasteItemReader is DefaultPasteItemReader) {
                                    val options = RtfAnalyzeOptions(maxPlainChars = RICH_PREVIEW_TEXT_LIMIT)
                                    val rtfdBytes = DesktopRtfTypePlugin.resolveRtfdBytes(pasteItem)
                                    if (rtfdBytes != null) {
                                        NemessixCoreBridge
                                            .analyzeFlatRtfd(
                                                rtfdBytes = rtfdBytes,
                                                options = options,
                                            ).getOrNull()
                                            ?.let { analyzed ->
                                                return@get RichTextPreview(
                                                    charCount = analyzed.totalPlainChars,
                                                    previewText = analyzed.plainText,
                                                )
                                            }
                                    } else {
                                        NemessixCoreBridge
                                            .analyzeRtf(
                                                rtfBytes = DesktopRtfTypePlugin.resolveTransportBytes(pasteItem),
                                                options = options,
                                            ).getOrNull()
                                            ?.let { analyzed ->
                                                return@get RichTextPreview(
                                                    charCount = analyzed.totalPlainChars,
                                                    previewText = analyzed.plainText,
                                                )
                                            }
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                    val text =
                        if (pasteItem is HtmlPasteItem) {
                            getHtmlUtils().getPlainTextForPaste(pasteItem.html)
                        } else {
                            pasteItemReader.getText(pasteItem)
                        }
                    RichTextPreview(
                        charCount = text.length,
                        previewText = text.take(RICH_PREVIEW_TEXT_LIMIT),
                    )
                }
            }
        }

    suspend fun getRichTextPreviewOrUnavailable(
        pasteItem: PasteItem,
        pasteItemReader: PasteItemReader,
    ): RichTextPreview =
        try {
            getRichTextPreview(pasteItem, pasteItemReader)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            RichTextPreview(0, "")
        }

    suspend fun getImageMetadata(
        requestKey: ImagePreviewMetadataRequestKey,
        imageHandler: ImageHandler<BufferedImage>,
        fileUtils: FileUtils,
    ): ImagePreviewMetadata =
        withContext(ioDispatcher) {
            val imagePath = requestKey.imagePath
            val fileMetadata = fileUtils.fileSystem.metadataOrNull(imagePath)
            val fileSize = fileMetadata?.size ?: 0L
            val key =
                imagePreviewMetadataCacheKey(
                    requestKey = requestKey,
                    fileSize = fileSize,
                    lastModifiedAtMillis = fileMetadata?.lastModifiedAtMillis,
                )
            imageMetadataCache.getIfPresent(key)?.let { return@withContext it }
            ImagePreviewMetadata(
                intSize = imageHandler.readSize(imagePath),
                fileSize = fileSize,
            ).also { metadata ->
                imageMetadataCache.put(key, metadata)
            }
        }
}

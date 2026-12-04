package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.request.ImageRequest
import coil3.size.Precision
import com.destroyedteam.nemessixpaste.app.UserAttentionService
import com.destroyedteam.nemessixpaste.image.ImageHandler
import com.destroyedteam.nemessixpaste.image.coil.ImageItem
import com.destroyedteam.nemessixpaste.image.coil.ImageLoaderQualifiers
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.HtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteFileCoordinate
import com.destroyedteam.nemessixpaste.paste.item.PasteImages
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.ui.LocalDesktopAppSizeValueState
import com.destroyedteam.nemessixpaste.ui.base.SmartImageDisplayStrategy
import com.destroyedteam.nemessixpaste.ui.paste.inspector.InspectorAnalysisCache
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.awt.image.BufferedImage

/** Visible items first, followed by a bounded adjacent page. Ten visible cards warm twenty. */
internal fun shelfPreviewPrefetchIndices(
    visibleIndices: List<Int>,
    resultCount: Int,
): List<Int> {
    val visible = visibleIndices.filter { it in 0 until resultCount }.distinct().sorted()
    if (visible.isEmpty()) return emptyList()
    val budget = (visible.size * 2).coerceAtLeast(8).coerceAtMost(40)
    return (
        visible + ((visible.last() + 1) until resultCount).take(budget) +
            (visible.first() - 1 downTo 0).take(budget)
    ).distinct().take(budget)
}

/**
 * The queue owns no UI payload. Cancellation on a new viewport/result set drops obsolete work.
 * The attention flow also cancels on hide while Compose's hidden window is paused. Work is
 * sequential and yields to the shared cache budget, not a coroutine per history row.
 */
@Composable
internal fun ShelfPreviewPrefetch(
    searchResult: List<PasteData>,
    listState: LazyListState,
) {
    val attention = koinInject<UserAttentionService>()
    val reader = koinInject<PasteItemReader>()
    val paths = koinInject<UserDataPathProvider>()
    val imageHandler = koinInject<ImageHandler<BufferedImage>>()
    val imageLoader = koinInject<ImageLoader>(qualifier = ImageLoaderQualifiers.USER_IMAGE)
    val context = koinInject<PlatformContext>()
    val inspectorCache = koinInject<InspectorAnalysisCache>()
    val uiSize = LocalDesktopAppSizeValueState.current.sidePasteContentSize
    val density = LocalDensity.current
    val target = with(density) { Size(uiSize.width.toPx(), uiSize.height.toPx()) }

    DisposableEffect(inspectorCache) {
        onDispose { inspectorCache.cancelPrefetch() }
    }

    LaunchedEffect(searchResult, listState, target) {
        combine(
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index } }.distinctUntilChanged(),
            attention.isSearchWindowVisible,
        ) { visible, shown -> if (shown) shelfPreviewPrefetchIndices(visible, searchResult.size) else emptyList() }
            .distinctUntilChanged()
            .collectLatest { indices ->
                if (indices.isEmpty()) {
                    inspectorCache.cancelPrefetch()
                } else {
                    inspectorCache.schedulePrefetch(indices.mapNotNull { searchResult.getOrNull(it) })
                }
                for (index in indices) {
                    val item = searchResult[index]
                    if (item.pasteState != PasteState.LOADED) continue
                    try {
                        withContext(ioDispatcher) {
                            when (item.getType()) {
                                PasteType.HTML_TYPE ->
                                    item.getPasteItem(HtmlPasteItem::class)?.let {
                                        SidePreviewCaches.getRichTextPreview(it, reader)
                                    }
                                PasteType.RTF_TYPE ->
                                    item.getPasteItem(RtfPasteItem::class)?.let {
                                        SidePreviewCaches.getRichTextPreview(it, reader)
                                    }
                                PasteType.IMAGE_TYPE ->
                                    item.getPasteItem(PasteImages::class)?.let { images ->
                                        val path = images.getFilePaths(paths).firstOrNull() ?: return@let
                                        val metadata =
                                            SidePreviewCaches.getImageMetadata(
                                                ImagePreviewMetadataRequestKey(path, item.hash, item.size),
                                                imageHandler,
                                                getFileUtils(),
                                            )
                                        val size =
                                            metadata.intSize?.let {
                                                SmartImageDisplayStrategy().computeRequestSize(
                                                    Size(it.width.toFloat(), it.height.toFloat()),
                                                    target,
                                                )
                                            } ?: target
                                        // Coil shares the same bounded thumbnail/memory cache as visible cards.
                                        // No animated frame loop or URL fetch is started by this queue.
                                        imageLoader.execute(
                                            ImageRequest
                                                .Builder(context)
                                                .data(
                                                    ImageItem(
                                                        PasteFileCoordinate(item.getPasteCoordinate(), path),
                                                        false,
                                                    ),
                                                ).size(
                                                    size.width.toInt().coerceAtLeast(1),
                                                    size.height.toInt().coerceAtLeast(1),
                                                ).precision(Precision.INEXACT)
                                                .build(),
                                        )
                                    }
                                else -> Unit
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // A corrupt/deleted item must not starve subsequent visible previews.
                    }
                }
            }
    }
}

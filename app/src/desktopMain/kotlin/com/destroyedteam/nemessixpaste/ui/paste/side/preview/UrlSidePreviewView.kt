package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import coil3.ImageLoader
import coil3.PlatformContext
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Link
import com.destroyedteam.nemessixpaste.image.coil.ImageLoaderQualifiers
import com.destroyedteam.nemessixpaste.paste.item.PasteFileCoordinate
import com.destroyedteam.nemessixpaste.paste.item.UrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.getRenderingFilePath
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.ui.LocalDesktopAppSizeValueState
import com.destroyedteam.nemessixpaste.ui.base.SmartImageDisplayStrategy
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.side.ReportSidePasteAccessiblePreview
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

internal fun shouldUseCachedUrlPreview(cachedFileExists: Boolean): Boolean = cachedFileExists

private data class UrlPreviewCacheResult(
    val requestKey: String,
    val path: okio.Path,
    val exists: Boolean,
)

/**
 * Shelf URL previews are cache-only. A history key press must never join the 30-second OpenGraph /
 * favicon generation path; generation remains a background ingestion concern. If the already
 * rendered file is absent we immediately show the local type glyph.
 */
@Composable
fun PasteDataScope.UrlSidePreviewView() {
    val platformContext = koinInject<PlatformContext>()
    val userDataPathProvider = koinInject<UserDataPathProvider>()
    val userImageLoader = koinInject<ImageLoader>(qualifier = ImageLoaderQualifiers.USER_IMAGE)
    val fileUtils = remember { getFileUtils() }
    val smartImageDisplayStrategy = remember { SmartImageDisplayStrategy() }

    val urlPasteItem = getPasteItem(UrlPasteItem::class)
    val visibleMetadata = normalizeSidePasteMetadata(listOfNotNull(urlPasteItem.getTitle(), urlPasteItem.url))
    ReportSidePasteAccessiblePreview(visibleMetadata.joinToString("\n"))
    val previewRequestKey = "${pasteData.id}:${urlPasteItem.hash}:${urlPasteItem.size}"
    val cacheResultState by produceState<UrlPreviewCacheResult?>(
        initialValue = null,
        key1 = previewRequestKey,
        key2 = userDataPathProvider,
        key3 = fileUtils,
    ) {
        value = null
        value =
            withContext(ioDispatcher) {
                // getRenderingFilePath performs content-addressed and legacy cache probes and may
                // create the local OpenGraph directory. Keep that entire operation off Compose,
                // not merely the final existence check.
                val path =
                    urlPasteItem.getRenderingFilePath(
                        pasteData.getPasteCoordinate(),
                        userDataPathProvider,
                    )
                UrlPreviewCacheResult(
                    requestKey = previewRequestKey,
                    path = path,
                    exists = fileUtils.existFile(path),
                )
            }
    }
    val cacheResult = cacheResultState?.takeIf { it.requestKey == previewRequestKey }

    val targetUiSize = LocalDesktopAppSizeValueState.current.sidePasteContentSize
    val density = LocalDensity.current
    val targetSizePx =
        with(density) {
            Size(
                targetUiSize.width.toPx().coerceAtLeast(1f),
                targetUiSize.height.toPx().coerceAtLeast(1f),
            )
        }

    SidePasteLayoutView(
        metadata = visibleMetadata,
    ) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (shouldUseCachedUrlPreview(cacheResult?.exists == true)) {
                val openGraphPath = checkNotNull(cacheResult).path
                val cachedPreviewCoordinate =
                    remember(openGraphPath, pasteData.id) {
                        PasteFileCoordinate(pasteData.getPasteCoordinate(), openGraphPath)
                    }
                StaticImageSidePreview(
                    imagePath = openGraphPath,
                    pasteFileCoordinate = cachedPreviewCoordinate,
                    intSize = null,
                    targetSizePx = targetSizePx,
                    smartImageDisplayStrategy = smartImageDisplayStrategy,
                    imageLoader = userImageLoader,
                    platformContext = platformContext,
                )
            } else {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Link,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(0.26f),
                    tint = AppUIColors.searchPrimary,
                )
            }
        }
    }
}

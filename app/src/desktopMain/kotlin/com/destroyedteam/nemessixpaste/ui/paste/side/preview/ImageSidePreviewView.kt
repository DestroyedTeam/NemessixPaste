package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import coil3.ImageLoader
import coil3.PlatformContext
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Image
import com.destroyedteam.nemessixpaste.app.UserAttentionService
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.image.ImageHandler
import com.destroyedteam.nemessixpaste.image.coil.ImageLoaderQualifiers
import com.destroyedteam.nemessixpaste.paste.item.PasteFileCoordinate
import com.destroyedteam.nemessixpaste.paste.item.PasteImages
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.paste.item.isInDownloads
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.ui.LocalDesktopAppSizeValueState
import com.destroyedteam.nemessixpaste.ui.base.SmartImageDisplayStrategy
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.side.LocalSidePasteCardSelected
import com.destroyedteam.nemessixpaste.ui.paste.side.ReportSidePasteAccessiblePreview
import com.destroyedteam.nemessixpaste.ui.paste.side.isCurrentSidePreviewRequest
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import com.destroyedteam.nemessixpaste.utils.extension
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.awt.image.BufferedImage

private data class ImagePreviewSource(
    val requestToken: Any,
    val paths: List<okio.Path>,
    val isInDownloads: Boolean,
)

@Composable
fun PasteDataScope.ImageSidePreviewView(
    isSearchWindowVisible: Boolean,
    isScrolling: Boolean,
    isCurrentItemVisible: Boolean,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val imageHandler = koinInject<ImageHandler<BufferedImage>>()
    val platformContext = koinInject<PlatformContext>()
    val userAttentionService = koinInject<UserAttentionService>()
    val userDataPathProvider = koinInject<UserDataPathProvider>()
    val userImageLoader = koinInject<ImageLoader>(qualifier = ImageLoaderQualifiers.USER_IMAGE)
    val fileUtils = remember { getFileUtils() }
    val smartImageDisplayStrategy = remember { SmartImageDisplayStrategy() }

    val imagePasteItem = getPasteItem(PasteImages::class)
    val imageCount = remember(pasteData.id) { imagePasteItem.getDirectChildrenCount() }
    val requestToken = remember(imagePasteItem, userDataPathProvider) { Any() }
    val imagePreviewSourceState by produceState<ImagePreviewSource?>(
        initialValue = null,
        key1 = requestToken,
    ) {
        value = null
        value =
            withContext(ioDispatcher) {
                // Resolving app-owned paths may create storage directories, and Linux resolves the
                // Downloads directory from disk. Neither belongs on the Compose render thread.
                ImagePreviewSource(
                    requestToken = requestToken,
                    paths = imagePasteItem.getFilePaths(userDataPathProvider),
                    isInDownloads = imagePasteItem.isInDownloads(),
                )
            }
    }
    val imagePreviewSource =
        imagePreviewSourceState?.takeIf {
            isCurrentSidePreviewRequest(
                requestToken,
                it.requestToken,
            )
        }
    if (imagePreviewSource == null) {
        ImagePreviewFallback()
        return
    }

    var index by remember(pasteData.id) { mutableStateOf(0) }

    val filePaths = imagePreviewSource.paths
    if (shouldRenderUnavailablePathFallback(filePaths.size)) {
        ImagePreviewFallback()
        return
    }

    val safeIndex = index.coerceIn(filePaths.indices)
    val imagePath = filePaths[safeIndex]
    val imageMetadataRequestKey =
        remember(imagePath, pasteData.hash, pasteData.size) {
            ImagePreviewMetadataRequestKey(
                imagePath = imagePath,
                pasteHash = pasteData.hash,
                pasteSize = pasteData.size,
            )
        }

    val pasteFileCoordinate =
        remember(pasteData.id, imagePath) {
            PasteFileCoordinate(pasteData.getPasteCoordinate(), imagePath)
        }

    val density = LocalDensity.current
    val targetUiSize = LocalDesktopAppSizeValueState.current.sidePasteContentSize
    val targetSizePx =
        with(density) {
            Size(targetUiSize.width.toPx(), targetUiSize.height.toPx())
        }

    val imageMetadataResult by produceState<ImagePreviewMetadataResult?>(
        initialValue = null,
        key1 = imageMetadataRequestKey,
        key2 = imageHandler,
        key3 = fileUtils,
    ) {
        value = null
        value =
            ImagePreviewMetadataResult(
                requestKey = imageMetadataRequestKey,
                metadata =
                    SidePreviewCaches.getImageMetadata(
                        requestKey = imageMetadataRequestKey,
                        imageHandler = imageHandler,
                        fileUtils = fileUtils,
                    ),
            )
    }

    val imageMetadata =
        imageMetadataResult
            ?.takeIf { it.requestKey == imageMetadataRequestKey }
            ?.metadata
    val intSize = imageMetadata?.intSize
    val fileSize = imageMetadata?.fileSize ?: 0L

    val fileFormat = remember(imagePath) { imagePath.extension }
    val imageProperties =
        listOfNotNull(
            fileFormat.takeIf(String::isNotBlank)?.uppercase(),
            intSize
                ?.takeIf { it.width > 0 && it.height > 0 }
                ?.let { "${it.width} × ${it.height}" },
            fileSize.takeIf { it > 0 }?.let(fileUtils::formatBytes),
        ).joinToString(" · ")
    val metadata =
        listOfNotNull(
            if (imagePreviewSource.isInDownloads) copywriter.getText("in_downloads") else null,
            imageProperties.takeIf(String::isNotEmpty),
        )

    val visibleMetadata = normalizeSidePasteMetadata(metadata)
    ReportSidePasteAccessiblePreview(visibleMetadata.joinToString("\n"))

    SidePasteLayoutView(
        metadata = visibleMetadata,
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center,
        ) {
            if (imagePath.isAnimatedImage() &&
                LocalSidePasteCardSelected.current &&
                !LocalSearchShelfReducedMotion.current &&
                !isScrolling
            ) {
                AnimatedImageSidePreview(
                    imagePath = imagePath,
                    pasteHash = pasteData.hash,
                    pasteSize = pasteData.size,
                    targetSizePx = targetSizePx,
                    smartImageDisplayStrategy = smartImageDisplayStrategy,
                    userAttentionService = userAttentionService,
                    isSearchWindowVisible = isSearchWindowVisible,
                    isScrolling = isScrolling,
                    isCurrentItemVisible = isCurrentItemVisible,
                )
            } else {
                StaticImageSidePreview(
                    imagePath = imagePath,
                    pasteFileCoordinate = pasteFileCoordinate,
                    intSize = intSize,
                    targetSizePx = targetSizePx,
                    smartImageDisplayStrategy = smartImageDisplayStrategy,
                    imageLoader = userImageLoader,
                    platformContext = platformContext,
                )
            }

            ImageCountBadge(imageCount)
        }
    }
}

@Composable
private fun PasteDataScope.ImagePreviewFallback() {
    ReportSidePasteAccessiblePreview("")
    SidePasteLayoutView {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Image,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(0.24f),
                tint = AppUIColors.searchSecondary,
            )
        }
    }
}

@Composable
private fun BoxScope.ImageCountBadge(imageCount: Long) {
    if (imageCount <= 1L) return
    val label = remember(imageCount) { if (imageCount > 99) "99+" else imageCount.toString() }
    Badge(
        modifier =
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = medium, end = medium),
    ) {
        Text(label)
    }
}

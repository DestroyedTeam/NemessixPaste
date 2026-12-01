package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Docs
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteFileCoordinate
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.paste.item.isInDownloads
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.ui.paste.FileDisplayInfo
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.getFileDisplayInfo
import com.destroyedteam.nemessixpaste.ui.paste.side.ReportSidePasteAccessiblePreview
import com.destroyedteam.nemessixpaste.ui.paste.side.isCurrentSidePreviewRequest
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.isVideoFile
import com.destroyedteam.nemessixpaste.utils.safeIsDirectory
import kotlinx.coroutines.withContext
import okio.Path
import org.koin.compose.koinInject

private data class FilesPreviewSource(
    val requestToken: Any,
    val filePaths: List<Path>,
    val isInDownloads: Boolean,
    val fileDisplayInfo: FileDisplayInfo?,
    val singleVideoPath: Path?,
)

@Composable
fun PasteDataScope.FilesSidePreviewView() {
    val copywriter = koinInject<GlobalCopywriter>()
    val userDataPathProvider = koinInject<UserDataPathProvider>()

    val filesPasteItem = getPasteItem(FilesPasteItem::class)

    val fileCount = remember(pasteData.id) { filesPasteItem.getDirectChildrenCount() }
    val requestToken = remember(filesPasteItem, userDataPathProvider, copywriter) { Any() }
    val previewSourceState by produceState<FilesPreviewSource?>(
        initialValue = null,
        key1 = requestToken,
    ) {
        value = null
        value =
            withContext(ioDispatcher) {
                val filePaths = filesPasteItem.getFilePaths(userDataPathProvider)
                FilesPreviewSource(
                    requestToken = requestToken,
                    filePaths = filePaths,
                    isInDownloads = filesPasteItem.isInDownloads(),
                    fileDisplayInfo = getFileDisplayInfo(filePaths, copywriter),
                    singleVideoPath = resolveSingleVideoPath(filePaths, fileCount),
                )
            }
    }
    val previewSource = previewSourceState?.takeIf { isCurrentSidePreviewRequest(requestToken, it.requestToken) }
    if (previewSource == null) {
        ReportSidePasteAccessiblePreview("")
        SidePasteLayoutView {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ShelfFileGlyph(size = AppUISize.massive)
            }
        }
        return
    }

    val filePaths = previewSource.filePaths
    if (shouldRenderUnavailablePathFallback(filePaths.size)) {
        ReportSidePasteAccessiblePreview("")
        FilesPreviewFallback()
        return
    }

    val subtitle =
        listOfNotNull(
            if (previewSource.isInDownloads) copywriter.getText("in_downloads") else null,
            previewSource.fileDisplayInfo?.subtitle?.takeIf { it.isNotEmpty() },
        ).joinToString(" · ")

    val visibleMetadata =
        normalizeSidePasteMetadata(
            listOfNotNull(previewSource.fileDisplayInfo?.title, subtitle.takeIf(String::isNotEmpty)),
        )
    ReportSidePasteAccessiblePreview(visibleMetadata.joinToString("\n"))

    SidePasteLayoutView(
        metadata = visibleMetadata,
    ) {
        FilesPreviewMainBox(
            fileCount = fileCount,
            singleVideoPath = previewSource.singleVideoPath,
        )
    }
}

internal fun shouldRenderUnavailablePathFallback(pathCount: Int): Boolean = pathCount <= 0

@Composable
private fun PasteDataScope.FilesPreviewFallback() {
    SidePasteLayoutView {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            ShelfFileGlyph(size = AppUISize.massive)
        }
    }
}

private fun resolveSingleVideoPath(
    filePaths: List<Path>,
    fileCount: Long,
): Path? {
    if (fileCount != 1L || filePaths.size != 1) return null
    val path = filePaths[0]
    // Called only from the IO-backed preview loader above: safeIsDirectory performs a file stat.
    return path.takeIf { it.isVideoFile && !it.safeIsDirectory }
}

@Composable
private fun PasteDataScope.FilesPreviewMainBox(
    fileCount: Long,
    singleVideoPath: Path?,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        if (singleVideoPath != null) {
            val pasteFileCoordinate =
                remember(pasteData.id, singleVideoPath) {
                    PasteFileCoordinate(pasteData.getPasteCoordinate(), singleVideoPath)
                }
            VideoFilePreviewContent(
                videoPath = singleVideoPath,
                pasteFileCoordinate = pasteFileCoordinate,
            )
        } else {
            // The shared file icon probes safeIsDirectory during composition. The recall shelf
            // uses a metadata-only glyph so a disconnected/network path cannot stall first paint.
            ShelfFileGlyph(size = AppUISize.massive)
        }

        if (fileCount > 1L) {
            val label = remember(fileCount) { if (fileCount > 99) "99+" else fileCount.toString() }
            Badge(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = medium, end = medium),
            ) {
                Text(label)
            }
        }
    }
}

@Composable
internal fun ShelfFileGlyph(size: Dp) {
    Icon(
        imageVector = MaterialSymbols.Rounded.Docs,
        contentDescription = null,
        modifier = Modifier.size(size),
        tint = AppUIColors.searchPrimary,
    )
}

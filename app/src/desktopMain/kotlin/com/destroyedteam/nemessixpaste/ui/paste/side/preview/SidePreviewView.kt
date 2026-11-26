package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Content_paste
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.side.LocalSidePasteCardSelected
import com.destroyedteam.nemessixpaste.ui.paste.side.ReportSidePasteAccessiblePreview
import com.destroyedteam.nemessixpaste.ui.search.side.LocalShelfRuntimeTarget
import com.destroyedteam.nemessixpaste.ui.search.side.shelfRuntimeTag
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.contrastAwareAlpha

private val EXPENSIVE_SIDE_PREVIEW_TYPES =
    setOf(
        PasteType.URL_TYPE,
        PasteType.HTML_TYPE,
        PasteType.RTF_TYPE,
        PasteType.IMAGE_TYPE,
        PasteType.FILE_TYPE,
    )

@Suppress("UNUSED_PARAMETER")
internal fun shouldComposeExpensiveSidePreview(
    pasteType: PasteType,
    isSearchWindowVisible: Boolean,
    isScrolling: Boolean,
    isCurrentItemVisible: Boolean,
    isSelected: Boolean,
): Boolean =
    pasteType !in EXPENSIVE_SIDE_PREVIEW_TYPES ||
        (isSearchWindowVisible && isCurrentItemVisible)

@Composable
fun PasteDataScope.SidePreviewView(
    showTop9: Boolean,
    index: Int,
    isSearchWindowVisible: Boolean,
    isScrolling: Boolean,
    isCurrentItemVisible: Boolean,
) {
    val runtimeTarget = LocalShelfRuntimeTarget.current
    val isSelected = LocalSidePasteCardSelected.current
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .testTag(shelfRuntimeTag("preview", runtimeTarget)),
    ) {
        if (pasteData.pasteState == PasteState.LOADING) {
            PreSidePreviewView()
        } else {
            val pasteType = pasteData.getType()
            val loadMacMetadata =
                shouldLoadMacShelfMetadata(
                    runtimeTarget,
                    pasteData.pasteState,
                    isSearchWindowVisible,
                    isCurrentItemVisible,
                    pasteType,
                )
            // This branch only schedules work. No paths, representations or file trees are walked in render.
            val macMetadata = if (loadMacMetadata) rememberMacShelfMetadata(pasteData) else null
            val macSummary = macMetadata?.summary
            if (
                !shouldComposeExpensiveSidePreview(
                    pasteType = pasteType,
                    isSearchWindowVisible = isSearchWindowVisible,
                    isScrolling = isScrolling,
                    isCurrentItemVisible = isCurrentItemVisible,
                    isSelected = isSelected,
                )
            ) {
                DeferredSidePreviewView()
            } else if (loadMacMetadata && macMetadata == null) {
                ReportSidePasteAccessiblePreview("")
                DeferredSidePreviewView()
            } else if (loadMacMetadata && macSummary == null) {
                MacShelfMetadataUnavailableView()
            } else if (macSummary != null && shouldUseMacShelfContentPreview(runtimeTarget, macSummary)) {
                MacShelfContentPreview(macSummary)
            } else {
                when (pasteType) {
                    PasteType.TEXT_TYPE -> TextSidePreviewView()
                    PasteType.COLOR_TYPE -> ColorSidePreviewView()
                    PasteType.URL_TYPE -> UrlSidePreviewView()
                    PasteType.HTML_TYPE -> HtmlSidePreviewView()
                    PasteType.RTF_TYPE -> RtfSidePreviewView()
                    PasteType.IMAGE_TYPE ->
                        ImageSidePreviewView(
                            isSearchWindowVisible = isSearchWindowVisible,
                            isScrolling = isScrolling,
                            isCurrentItemVisible = isCurrentItemVisible,
                        )
                    PasteType.FILE_TYPE -> FilesSidePreviewView()
                }
            }
        }

        if (showTop9) {
            Top9IndexView(index)
        }
    }
}

@Composable
private fun PasteDataScope.DeferredSidePreviewView() {
    SidePasteLayoutView {
        Box(
            modifier = Modifier.fillMaxSize().background(AppUIColors.searchFieldBackground),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Content_paste,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(0.22f),
                tint = contrastAwareAlpha(AppUIColors.searchSecondary, 0.55f, LocalSystemContrast.current),
            )
        }
    }
}

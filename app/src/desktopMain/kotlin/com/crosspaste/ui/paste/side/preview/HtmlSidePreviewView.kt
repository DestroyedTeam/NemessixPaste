package com.crosspaste.ui.paste.side.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import com.crosspaste.i18n.GlobalCopywriter
import com.crosspaste.paste.item.HtmlPasteItem
import com.crosspaste.paste.item.PasteItemReader
import com.crosspaste.ui.LocalThemeState
import com.crosspaste.ui.paste.PasteDataScope
import com.crosspaste.ui.theme.AppUIColors
import com.crosspaste.ui.theme.AppUISize.small2X
import com.crosspaste.utils.ColorAccessibility
import com.mohamedrejeb.richeditor.annotation.ExperimentalRichTextApi
import com.mohamedrejeb.richeditor.model.RichTextState
import com.mohamedrejeb.richeditor.ui.material3.RichText
import org.koin.compose.koinInject

@OptIn(ExperimentalRichTextApi::class)
@Composable
fun PasteDataScope.HtmlSidePreviewView() {
    val copywriter = koinInject<GlobalCopywriter>()
    val pasteItemReader = koinInject<PasteItemReader>()
    val htmlPasteItem = getPasteItem(HtmlPasteItem::class)

    // Background is metadata and is deliberately excluded from the content hash. Read it from
    // the current item on every recomposition so a same-content metadata edit is reflected.
    val backgroundColor = Color(htmlPasteItem.getBackgroundColor())

    val themeBackground = AppUIColors.searchCardBackground
    val htmlBackground =
        if (backgroundColor == Color.Transparent) {
            themeBackground
        } else {
            backgroundColor.compositeOver(themeBackground)
        }
    val isDark = ColorAccessibility.isDarkColor(htmlBackground)
    val richTextColor =
        if (isDark == LocalThemeState.current.isCurrentThemeDark) {
            MaterialTheme.colorScheme.onBackground
        } else {
            MaterialTheme.colorScheme.background
        }

    val previewKey =
        remember(htmlPasteItem.hash, htmlPasteItem.size) {
            richTextPreviewCacheKey(htmlPasteItem)
        }

    val richTextPreviewResult by produceState<RichTextPreviewResult?>(
        initialValue = null,
        key1 = previewKey,
        key2 = pasteItemReader,
    ) {
        value = null
        value =
            RichTextPreviewResult(
                key = previewKey,
                preview = SidePreviewCaches.getRichTextPreview(htmlPasteItem, pasteItemReader),
            )
    }

    val richTextPreview = richTextPreviewResult?.takeIf { it.key == previewKey }?.preview
    val charCount = richTextPreview?.charCount ?: 0

    SidePasteLayoutView(
        metadata = listOf(copywriter.getText("character_count", "$charCount")),
    ) {
        val state =
            remember(htmlPasteItem.hash, htmlPasteItem.size) {
                RichTextState()
            }

        LaunchedEffect(htmlPasteItem.hash, htmlPasteItem.size, richTextPreview?.previewHtml) {
            if (richTextPreview == null) {
                state.setHtml("")
                return@LaunchedEffect
            }
            state.setHtml(richTextPreview.previewHtml.orEmpty())
        }
        RichText(
            color = richTextColor,
            state = state,
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(htmlBackground)
                    .padding(small2X),
        )
    }
}

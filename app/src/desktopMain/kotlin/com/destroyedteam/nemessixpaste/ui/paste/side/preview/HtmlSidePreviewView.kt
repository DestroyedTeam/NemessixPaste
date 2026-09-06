package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.item.HtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small2X
import com.destroyedteam.nemessixpaste.utils.ColorAccessibility
import org.koin.compose.koinInject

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
                preview = SidePreviewCaches.getRichTextPreviewOrUnavailable(htmlPasteItem, pasteItemReader),
            )
    }

    val richTextPreview = richTextPreviewResult?.takeIf { it.key == previewKey }?.preview
    val charCount = richTextPreview?.charCount ?: 0

    SidePasteLayoutView(
        metadata =
            if (richTextPreview ==
                null
            ) {
                emptyList()
            } else {
                listOf(copywriter.getText("character_count", "$charCount"))
            },
    ) {
        // The recall shelf intentionally renders a plain, bounded excerpt. Building a RichTextState
        // calls the HTML parser synchronously and previously blocked the Compose thread for every
        // visible card. Full rich representations remain untouched for the actual paste payload.
        if (richTextPreview == null) {
            PreviewLoadingLines()
        } else {
            BasicText(
                text = AnnotatedString(richTextPreview.previewText.ifEmpty { copywriter.getText("unavailable") }),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(htmlBackground)
                        .padding(small2X),
                style = MaterialTheme.typography.bodySmall.copy(color = richTextColor),
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

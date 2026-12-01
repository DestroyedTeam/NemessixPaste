package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.side.ReportSidePasteAccessiblePreview
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUIFont.pasteTextStyle
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small2X
import org.koin.compose.koinInject

@Composable
fun PasteDataScope.TextSidePreviewView() {
    val pasteText = getPasteItem(PasteText::class)
    val previewText = pasteText.previewText()
    ReportSidePasteAccessiblePreview(previewText)
    val copywriter = koinInject<GlobalCopywriter>()
    val isCode = isCodeLikeText(pasteText.text, pasteData.pasteAppearItem?.getUserEditName())
    SidePasteLayoutView(
        metadata = listOf(copywriter.getText("character_count", "${pasteText.text.length}")),
    ) {
        Box(modifier = Modifier.fillMaxSize().padding(small2X)) {
            BasicText(
                modifier = Modifier.fillMaxSize(),
                text = AnnotatedString(previewText),
                maxLines = 4,
                softWrap = true,
                overflow = TextOverflow.Ellipsis,
                style =
                    pasteTextStyle.copy(
                        color = AppUIColors.searchOnSurface,
                        fontFamily = if (isCode) FontFamily.Monospace else FontFamily.SansSerif,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                    ),
            )
        }
    }
}

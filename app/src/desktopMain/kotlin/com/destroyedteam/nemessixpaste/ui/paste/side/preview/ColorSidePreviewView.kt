package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.destroyedteam.nemessixpaste.paste.item.PasteColor
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.side.ReportSidePasteAccessiblePreview
import com.destroyedteam.nemessixpaste.utils.ColorAccessibility.getBestTextColor

@Composable
fun PasteDataScope.ColorSidePreviewView() {
    getPasteItem(PasteColor::class).let { pasteColor ->
        ReportSidePasteAccessiblePreview(pasteColor.toHexString())
        SidePasteLayoutView(
            metadata = listOf(pasteColor.toHexString()),
        ) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(Color(pasteColor.color)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = pasteColor.toHexString(),
                    style =
                        MaterialTheme.typography.bodyMedium.copy(
                            color = Color(pasteColor.color).getBestTextColor(),
                        ),
                )
            }
        }
    }
}

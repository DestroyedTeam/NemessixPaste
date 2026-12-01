package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUIFont
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxLarge
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast

@Composable
fun BottomGradient(
    text: String,
    backgroundColor: Color = AppUIColors.searchCardBackground,
) {
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(xxxLarge)
                .background(
                    Brush.verticalGradient(
                        colors =
                            if (LocalSystemContrast.current != null) {
                                // An opaque metadata strip, never a gradient over the retained payload preview.
                                listOf(AppUIColors.searchCardBackground, AppUIColors.searchCardBackground)
                            } else {
                                listOf(
                                    backgroundColor.copy(alpha = 0.2f),
                                    backgroundColor.copy(alpha = 0.8f),
                                    backgroundColor.copy(alpha = 0.9f),
                                    backgroundColor,
                                    backgroundColor,
                                    backgroundColor,
                                )
                            },
                    ),
                ).padding(horizontal = medium),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style =
                AppUIFont.mediumBodyTextStyle.copy(
                    color = AppUIColors.searchSecondary,
                ),
            maxLines = 1,
            softWrap = false,
        )
    }
}

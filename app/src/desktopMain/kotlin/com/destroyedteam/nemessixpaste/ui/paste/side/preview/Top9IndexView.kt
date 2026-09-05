package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.large2X
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny4XRoundedCornerShape
import com.destroyedteam.nemessixpaste.ui.theme.DesktopAppUIFont.keyboardCharTextStyle

@Composable
fun Top9IndexView(index: Int) {
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(end = medium, bottom = tiny),
        contentAlignment = Alignment.BottomEnd,
    ) {
        Box(
            modifier =
                Modifier
                    .size(large2X, medium)
                    .clip(tiny4XRoundedCornerShape)
                    .background(AppUIColors.searchOnSurface),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "#${index + 1}",
                style = keyboardCharTextStyle,
                color = AppUIColors.searchCardBackground,
            )
        }
    }
}

package com.destroyedteam.nemessixpaste.ui.base

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.settings.LocalManagementPreferenceRows
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny3X
import org.koin.compose.koinInject

@Composable
fun SectionHeader(
    text: String,
    backgroundColor: Color = MaterialTheme.colorScheme.surface,
    topPadding: Dp = 0.dp,
    trailingContent: @Composable (() -> Unit)? = null,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val management = LocalManagementPreferenceRows.current
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = backgroundColor,
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = tiny, top = topPadding, bottom = tiny3X, end = tiny),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = copywriter.getText(text),
                style =
                    if (management) {
                        MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 20.sp)
                    } else {
                        MaterialTheme.typography.labelLarge
                    },
                color = if (management) colors.onSurfaceVariant else colors.primary,
                fontWeight = if (management) FontWeight.Normal else FontWeight.SemiBold,
                letterSpacing = TextUnit.Unspecified,
            )
            trailingContent?.invoke()
        }
    }
}

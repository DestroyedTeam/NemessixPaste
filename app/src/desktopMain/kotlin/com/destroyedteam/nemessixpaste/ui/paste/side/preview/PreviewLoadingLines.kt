package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.contrastAwareAlpha

/** No perpetual shimmer/frame loop, including when Reduce Motion is enabled. */
@Composable
internal fun PreviewLoadingLines() {
    Column(
        modifier = Modifier.fillMaxSize().padding(12.dp).semantics { contentDescription = "Loading preview" },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        listOf(0.9f, 1f, 0.72f, 0.84f).forEach { width ->
            Box(
                Modifier
                    .fillMaxWidth(width)
                    .height(8.dp)
                    .background(
                        contrastAwareAlpha(AppUIColors.searchSecondary, 0.14f, LocalSystemContrast.current),
                        RoundedCornerShape(4.dp),
                    ),
            )
        }
    }
}

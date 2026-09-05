package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.runtime.Composable
import com.destroyedteam.nemessixpaste.ui.theme.NemessixPasteTheme.Theme

@Composable
fun DesktopTheme(content: @Composable () -> Unit) {
    Theme {
        content()
    }
}

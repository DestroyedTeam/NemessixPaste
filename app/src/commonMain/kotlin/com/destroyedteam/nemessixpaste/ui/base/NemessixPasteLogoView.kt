package com.destroyedteam.nemessixpaste.ui.base

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp

@Composable
expect fun NemessixPasteLogoView(
    size: Dp,
    color: Color,
    modifier: Modifier = Modifier,
    enableDebugToggle: Boolean = false,
)

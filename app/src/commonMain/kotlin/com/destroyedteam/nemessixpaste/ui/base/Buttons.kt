package com.destroyedteam.nemessixpaste.ui.base

import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.large
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxLarge

@Composable
expect fun GeneralIconButton(
    imageVector: ImageVector,
    desc: String? = null,
    colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
    modifier: Modifier = Modifier,
    iconModifier: Modifier = Modifier,
    buttonSize: Dp = xxLarge,
    iconSize: Dp = large,
    shape: Shape = IconButtonDefaults.standardShape,
    onClick: () -> Unit,
)

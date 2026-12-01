package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.destroyedteam.nemessixpaste.ui.base.IconColor
import com.destroyedteam.nemessixpaste.ui.base.IconData
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A complete, immutable OS color snapshot. Null means contrast mode is off, not a read error. */
@Immutable
data class SystemContrastPalette(
    val window: Color,
    val windowText: Color,
    val highlight: Color,
    val highlightText: Color,
    val buttonFace: Color,
    val buttonText: Color,
    val grayText: Color,
    val hotlight: Color,
)

interface SystemContrastSource {
    val palette: StateFlow<SystemContrastPalette?>
}

/** Other platforms never instantiate a Windows reader or a native listener. */
object NoSystemContrastSource : SystemContrastSource {
    override val palette: StateFlow<SystemContrastPalette?> =
        MutableStateFlow<SystemContrastPalette?>(
            null,
        ).asStateFlow()
}

val LocalSystemContrast = staticCompositionLocalOf<SystemContrastPalette?> { null }

/** Contrast is an overlay, not a saved theme preference. Returning [normal] preserves restoration exactly. */
internal fun resolveContrastColorScheme(
    normal: ColorScheme,
    contrast: SystemContrastPalette?,
): ColorScheme {
    val colors = contrast ?: return normal
    return normal.copy(
        primary = colors.highlight,
        onPrimary = colors.highlightText,
        primaryContainer = colors.highlight,
        onPrimaryContainer = colors.highlightText,
        inversePrimary = colors.highlightText,
        secondary = colors.highlight,
        onSecondary = colors.highlightText,
        secondaryContainer = colors.highlight,
        onSecondaryContainer = colors.highlightText,
        tertiary = colors.highlight,
        onTertiary = colors.highlightText,
        tertiaryContainer = colors.highlight,
        onTertiaryContainer = colors.highlightText,
        background = colors.window,
        onBackground = colors.windowText,
        surface = colors.window,
        onSurface = colors.windowText,
        surfaceVariant = colors.window,
        onSurfaceVariant = colors.windowText,
        surfaceTint = Color.Transparent,
        inverseSurface = colors.windowText,
        inverseOnSurface = colors.window,
        error = colors.windowText,
        onError = colors.window,
        errorContainer = colors.window,
        onErrorContainer = colors.windowText,
        outline = colors.windowText,
        outlineVariant = colors.windowText,
        surfaceBright = colors.window,
        surfaceDim = colors.window,
        surfaceContainer = colors.window,
        surfaceContainerHigh = colors.window,
        surfaceContainerHighest = colors.window,
        surfaceContainerLow = colors.window,
        surfaceContainerLowest = colors.window,
    )
}

internal fun resolveContrastThemeExt(
    normal: ThemeExt,
    contrast: SystemContrastPalette?,
): ThemeExt {
    val colors = contrast ?: return normal
    val semantic = SemanticColorGroup(colors.windowText, colors.window, colors.window, colors.windowText, colors.window)
    val icon = IconColor(colors.window, colors.windowText)

    fun IconData.contrasted() = copy(bgColor = colors.window, color = colors.windowText)
    return normal.copy(
        success = semantic,
        info = semantic,
        neutral = semantic,
        warning = semantic,
        textTypeIconData = normal.textTypeIconData.contrasted(),
        imageTypeIconData = normal.imageTypeIconData.contrasted(),
        fileTypeIconData = normal.fileTypeIconData.contrasted(),
        urlTypeIconData = normal.urlTypeIconData.contrasted(),
        colorTypeIconData = normal.colorTypeIconData.contrasted(),
        htmlTypeIconData = normal.htmlTypeIconData.contrasted(),
        rtfTypeIconData = normal.rtfTypeIconData.contrasted(),
        amberIconColor = icon,
        blueIconColor = icon,
        cyanIconColor = icon,
        greenIconColor = icon,
        indigoIconColor = icon,
        purpleIconColor = icon,
        redIconColor = icon,
        roseIconColor = icon,
        violetIconColor = icon,
        yellowIconColor = icon,
        mutedText = colors.windowText,
    )
}

/** Only UI decoration uses this helper; original clipboard images/colors are never transformed. */
internal fun contrastAwareAlpha(
    color: Color,
    alpha: Float,
    contrast: SystemContrastPalette?,
): Color = if (contrast == null) color.copy(alpha = alpha) else color.copy(alpha = 1f)

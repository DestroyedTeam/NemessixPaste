package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import com.destroyedteam.nemessixpaste.ui.LocalThemeState

@Immutable
internal data class SearchShelfColors(
    val shelf: Color,
    val chrome: Color,
    val field: Color,
    val card: Color,
    val primary: Color,
    val onPrimary: Color,
    val onSurface: Color,
    val secondary: Color,
    val success: Color,
    val error: Color,
    val divider: Color,
)

internal object DirectionBSearchColors {
    // The frozen secondary token is 4.42:1 on the light search field. Text and placeholder
    // content rendered directly on that field use this accessibility-only override instead.
    val lightFieldSecondary = Color(0xFF626B7A)

    val light =
        SearchShelfColors(
            shelf = Color(0xFFF8FAFD),
            chrome = Color(0xFFF8FAFD),
            field = Color(0xFFEDF2F8),
            card = Color(0xFFFFFFFF),
            primary = Color(0xFF0A84FF),
            onPrimary = Color(0xFFFFFFFF),
            onSurface = Color(0xFF18202B),
            secondary = Color(0xFF667085),
            success = Color(0xFF248A3D),
            error = Color(0xFFD92D3A),
            divider = Color(0x18172033),
        )

    val dark =
        SearchShelfColors(
            shelf = Color(0xFF252830),
            chrome = Color(0xFF20232A),
            field = Color(0xFF20232A),
            card = Color(0xFF2B2F38),
            primary = Color(0xFF0A84FF),
            onPrimary = Color(0xFFFFFFFF),
            onSurface = Color(0xFFF4F6FA),
            secondary = Color(0xFFA9B0BC),
            success = Color(0xFF248A3D),
            error = Color(0xFFD92D3A),
            divider = Color(0x1AFFFFFF),
        )
}

internal fun resolveSearchShelfColors(
    dark: Boolean,
    contrast: SystemContrastPalette?,
): SearchShelfColors {
    val normal = if (dark) DirectionBSearchColors.dark else DirectionBSearchColors.light
    val colors = contrast ?: return normal
    return normal.copy(
        shelf = colors.window,
        chrome = colors.window,
        field = colors.window,
        card = colors.window,
        primary = colors.highlight,
        onPrimary = colors.highlightText,
        onSurface = colors.windowText,
        secondary = colors.windowText,
        success = colors.windowText,
        error = colors.windowText,
        divider = colors.windowText,
    )
}

object AppUIColors {
    private val searchShelfColors: SearchShelfColors
        @Composable @ReadOnlyComposable
        get() = resolveSearchShelfColors(LocalThemeState.current.isCurrentThemeDark, LocalSystemContrast.current)

    val appBackground: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.surface

    val generalBackground: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.surfaceContainerHighest

    val lightBorderColor: Color
        @Composable @ReadOnlyComposable
        get() = contrastAwareAlpha(MaterialTheme.colorScheme.outline, 0.1f, LocalSystemContrast.current)

    val importantColor: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.primary

    val menuBackground: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.surfaceBright

    val pasteBackground: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.background

    val pasteShimmerColor: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.secondaryContainer

    val selectedMenuBackground: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.primaryContainer

    val topBackground: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.surfaceContainerLowest
    val searchShelfBackground: Color
        @Composable @ReadOnlyComposable
        get() = searchShelfColors.shelf

    val searchChromeBackground: Color
        @Composable @ReadOnlyComposable
        get() = searchShelfColors.chrome

    val searchFieldBackground: Color
        @Composable @ReadOnlyComposable
        get() = searchShelfColors.field

    val searchCardBackground: Color
        @Composable @ReadOnlyComposable
        get() = searchShelfColors.card

    val searchPrimary: Color
        @Composable @ReadOnlyComposable
        get() = searchShelfColors.primary

    val searchOnPrimary: Color
        @Composable @ReadOnlyComposable
        get() = searchShelfColors.onPrimary

    val searchOnSurface: Color
        @Composable @ReadOnlyComposable
        get() = searchShelfColors.onSurface

    val searchSecondary: Color
        @Composable @ReadOnlyComposable
        get() = searchShelfColors.secondary

    val searchFieldSecondary: Color
        @Composable @ReadOnlyComposable
        get() =
            if (LocalSystemContrast.current != null) {
                searchShelfColors.secondary
            } else if (LocalThemeState.current.isCurrentThemeDark) {
                DirectionBSearchColors.dark.secondary
            } else {
                DirectionBSearchColors.lightFieldSecondary
            }

    val searchControlBackground: Color
        @Composable @ReadOnlyComposable
        get() = LocalSystemContrast.current?.buttonFace ?: searchFieldBackground

    val searchControlForeground: Color
        @Composable @ReadOnlyComposable
        get() = LocalSystemContrast.current?.buttonText ?: searchOnSurface

    val searchDisabledForeground: Color
        @Composable @ReadOnlyComposable
        get() = LocalSystemContrast.current?.grayText ?: searchSecondary

    val searchError: Color
        @Composable @ReadOnlyComposable
        get() = searchShelfColors.error

    val searchSuccess: Color
        @Composable @ReadOnlyComposable
        get() = searchShelfColors.success

    val searchDivider: Color
        @Composable @ReadOnlyComposable
        get() = searchShelfColors.divider

    val searchFocusRing: Color
        @Composable @ReadOnlyComposable
        get() = searchPrimary
}

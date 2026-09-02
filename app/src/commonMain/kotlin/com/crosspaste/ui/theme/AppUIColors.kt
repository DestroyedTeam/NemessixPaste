package com.crosspaste.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import com.crosspaste.ui.LocalThemeState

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

internal object DirectionASearchColors {
    val light =
        SearchShelfColors(
            shelf = Color(0xFFF8FAFC),
            chrome = Color(0xFFFFFFFF),
            field = Color(0xFFE8EDF4),
            card = Color(0xFFFFFFFF),
            primary = Color(0xFF496EF5),
            onPrimary = Color(0xFFFFFFFF),
            onSurface = Color(0xFF18202B),
            secondary = Color(0xFF5B6472),
            success = Color(0xFF0B6B57),
            error = Color(0xFFBA1A1A),
            divider = Color(0xFFD8DEE8),
        )

    val dark =
        SearchShelfColors(
            shelf = Color(0xFF171A20),
            chrome = Color(0xFF20242C),
            field = Color(0xFF2A303A),
            card = Color(0xFF242933),
            primary = Color(0xFFAFC6FF),
            onPrimary = Color(0xFF20242C),
            onSurface = Color(0xFFE7EAF0),
            secondary = Color(0xFFB9C0CC),
            success = Color(0xFF9FE7D0),
            error = Color(0xFFFFB4AB),
            divider = Color(0xFF353C48),
        )
}

object AppUIColors {
    private val searchShelfColors: SearchShelfColors
        @Composable @ReadOnlyComposable
        get() =
            if (LocalThemeState.current.isCurrentThemeDark) {
                DirectionASearchColors.dark
            } else {
                DirectionASearchColors.light
            }

    val appBackground: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.surface

    val generalBackground: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.surfaceContainerHighest

    val lightBorderColor: Color
        @Composable @ReadOnlyComposable
        get() = MaterialTheme.colorScheme.outline.copy(alpha = 0.1f)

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

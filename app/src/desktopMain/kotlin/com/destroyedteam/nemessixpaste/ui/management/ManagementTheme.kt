package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.SystemContrastPalette

/** D4 frozen semantic colors and per-target native profile, scoped to management only. */
data class ManagementPalette(
    val window: Color,
    val sidebar: Color,
    val card: Color,
    val text: Color,
    val secondary: Color,
    val action: Color,
    val link: Color,
    val border: Color,
    val danger: Color,
    val selection: Color,
    val controlBoundary: Color,
    val focus: Color,
    val groupRadius: Dp,
    val controlRadius: Dp,
    val onAction: Color = Color.White,
    val onSelection: Color = text,
    val buttonFace: Color = card,
    val buttonText: Color = text,
    val disabledText: Color = text.copy(alpha = 0.45f),
    val isHighContrast: Boolean = false,
)

fun managementPalette(
    target: String,
    dark: Boolean,
    contrast: SystemContrastPalette? = null,
): ManagementPalette =
    ManagementPalette(
        window = Color(if (dark) 0xFF252830 else 0xFFF8FAFD),
        sidebar = Color(if (dark) 0xFF20232A else 0xFFEDF2F8),
        card = Color(if (dark) 0xFF2B2F38 else 0xFFFFFFFF),
        text = Color(if (dark) 0xFFF4F6FA else 0xFF18202B),
        secondary = Color(if (dark) 0xFFA9B0BC else 0xFF5E687B),
        action =
            Color(
                when (target) {
                    "windows" -> 0xFF0067C0
                    "linux-generic" -> 0xFF1A67BB
                    else -> 0xFF0768CC
                },
            ),
        link =
            if (dark) {
                Color(0xFF8CC2FF)
            } else {
                Color(
                    when (target) {
                        "windows" -> 0xFF0067C0
                        "linux-generic" -> 0xFF1A67BB
                        else -> 0xFF0562C1
                    },
                )
            },
        border = if (dark) Color.White.copy(alpha = 0.101961f) else Color(0xFF172033).copy(alpha = 0.094118f),
        danger = Color(if (dark) 0xFFFF8D95 else 0xFFC92131),
        selection =
            Color(
                when (target) {
                    "windows" -> 0xFF0067C0
                    "linux-generic" -> 0xFF3584E4
                    else -> 0xFF0A84FF
                },
            ).copy(alpha = if (dark) 0.164706f else 0.105882f),
        controlBoundary = Color(if (dark) 0xFF728198 else 0xFF7B899C),
        focus =
            Color(
                when (target) {
                    "windows" -> 0xFF0067C0
                    "linux-generic" -> 0xFF3584E4
                    else -> 0xFF0A84FF
                },
            ),
        groupRadius =
            when (target) {
                "windows" -> 10.dp
                "linux-generic" -> 12.dp
                else -> 13.dp
            },
        controlRadius =
            when (target) {
                "windows" -> 6.dp
                "linux-generic" -> 9.dp
                else -> 10.dp
            },
    ).let { normal ->
        if (target != "windows" || contrast == null) {
            normal
        } else {
            normal.copy(
                window = contrast.window,
                sidebar = contrast.window,
                card = contrast.window,
                text = contrast.windowText,
                secondary = contrast.windowText,
                action = contrast.highlight,
                link = contrast.hotlight,
                border = contrast.windowText,
                danger = contrast.windowText,
                selection = contrast.highlight,
                controlBoundary = contrast.windowText,
                focus = contrast.highlight,
                onAction = contrast.highlightText,
                onSelection = contrast.highlightText,
                buttonFace = contrast.buttonFace,
                buttonText = contrast.buttonText,
                disabledText = contrast.grayText,
                isHighContrast = true,
            )
        }
    }

val LocalManagementPalette = staticCompositionLocalOf { managementPalette("macos", false) }
val LocalManagementPaneVisible = staticCompositionLocalOf { true }
val LocalManagementTarget = staticCompositionLocalOf { "macos" }

@Composable
fun ManagementTheme(
    target: String,
    content: @Composable () -> Unit,
) {
    val palette =
        managementPalette(target, MaterialTheme.colorScheme.surface.luminance() < 0.5f, LocalSystemContrast.current)
    CompositionLocalProvider(
        LocalManagementPalette provides palette,
        LocalManagementTarget provides target,
        // MaterialTheme does not provide LocalContentColor without a Surface. Embedded row slots must inherit it.
        LocalContentColor provides palette.text,
    ) {
        MaterialTheme(
            colorScheme =
                MaterialTheme.colorScheme.copy(
                    primary = palette.action,
                    onPrimary = palette.onAction,
                    primaryContainer = palette.selection,
                    onPrimaryContainer = palette.onSelection,
                    secondary = palette.action,
                    onSecondary = palette.onAction,
                    secondaryContainer = palette.selection,
                    onSecondaryContainer = palette.onSelection,
                    surface = palette.window,
                    background = palette.window,
                    surfaceContainer = palette.card,
                    surfaceContainerLow = palette.sidebar,
                    surfaceContainerLowest = palette.card,
                    surfaceContainerHigh = palette.card,
                    surfaceContainerHighest = palette.sidebar,
                    onSurface = palette.text,
                    onBackground = palette.text,
                    onSurfaceVariant = palette.secondary,
                    error = palette.danger,
                    outline = palette.controlBoundary,
                    outlineVariant = palette.border,
                ),
            typography =
                MaterialTheme.typography.run {
                    fun TextStyle.management(
                        size: Int,
                        line: Int,
                    ) = copy(fontSize = size.sp, lineHeight = line.sp, letterSpacing = 0.sp)
                    copy(
                        bodyLarge = bodyLarge.management(14, 20),
                        bodyMedium = bodyMedium.management(13, 20),
                        bodySmall = bodySmall.management(12, 18),
                        labelLarge = labelLarge.management(13, 20),
                        labelMedium = labelMedium.management(13, 20),
                        labelSmall = labelSmall.management(11, 16),
                        headlineMedium = headlineMedium.management(26, 40),
                        headlineSmall = headlineSmall.management(20, 28),
                        titleMedium = titleMedium.management(17, 24),
                    )
                },
            shapes =
                Shapes(
                    small = RoundedCornerShape(palette.controlRadius),
                    medium = RoundedCornerShape(palette.controlRadius),
                    large = RoundedCornerShape(palette.groupRadius),
                    extraLarge = RoundedCornerShape(palette.groupRadius),
                ),
            content = {
                CompositionLocalProvider(
                    LocalTextSelectionColors provides
                        (
                            if (palette.isHighContrast) {
                                TextSelectionColors(
                                    palette.selection,
                                    palette.selection,
                                )
                            } else {
                                LocalTextSelectionColors.current
                            }
                        ),
                    content = content,
                )
            },
        )
    }
}

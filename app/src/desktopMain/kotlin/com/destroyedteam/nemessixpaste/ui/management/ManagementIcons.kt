package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** Exact path data from the approved routine sprite (SHA-256 9a85416c0eaf71470616e7f41c2a20e0b78afc8cb18bc3f2f903c4857695ec7c).
 * No platform font or external artwork is redistributed. */
private val managementIconPaths =
    mapOf(
        "search" to (1.8f to listOf("M10.8 4.3a6.5 6.5 0 1 0 0 13 6.5 6.5 0 0 0 0-13Z", "m15.5 15.5 4.2 4.2")),
        "general" to (1.8f to listOf("M4 7h9", "M17 7h3", "M13 4v6", "M4 17h3", "M11 17h9", "M7 14v6")),
        "appearance" to (1.8f to listOf("M12 3.5a8.5 8.5 0 1 0 0 17Z", "M12 3.5v17", "M12 6.5a5.5 5.5 0 0 1 0 11")),
        "clipboard" to
            (
                1.8f to
                    listOf(
                        "M8 5.5H6.8A1.8 1.8 0 0 0 5 7.3v12.2h14V7.3a1.8 1.8 0 0 0-1.8-1.8H16",
                        "M9 3.5h6v4H9Z",
                        "M8.5 12h7",
                        "M8.5 16h5",
                    )
            ),
        "keyboard" to
            (
                1.8f to
                    listOf(
                        "M3.5 6.5h17v11h-17Z",
                        "M6.5 10h1",
                        "M10 10h1",
                        "M13.5 10h1",
                        "M17 10h1",
                        "M6.5 14h2",
                        "M10.5 14h7",
                    )
            ),
        "sync" to (1.8f to listOf("M5 8.5h11.5", "m14 5.5 3 3-3 3", "M19 15.5H7.5", "m10 12.5-3 3 3 3")),
        "privacy" to (1.8f to listOf("M12 3.5 19 6v5.2c0 4.4-2.7 7.6-7 9.3-4.3-1.7-7-4.9-7-9.3V6Z", "m9 12 2 2 4-4")),
        "integration" to
            (
                1.8f to
                    listOf(
                        "M8 4.5v4",
                        "M6 6.5h4",
                        "M16 15.5v4",
                        "M14 17.5h4",
                        "M15.5 5.5h3v3",
                        "M8.5 18.5h-3v-3",
                        "M9.5 14.5l5-5",
                    )
            ),
        "info" to (1.8f to listOf("M12 3.5a8.5 8.5 0 1 0 0 17 8.5 8.5 0 0 0 0-17Z", "M12 10.5v6", "M12 7.5h.01")),
        "previous" to (1.8f to listOf("m14.5 5.5-6.5 6.5 6.5 6.5")),
        "next" to (1.8f to listOf("m9.5 5.5 6.5 6.5-6.5 6.5")),
        "preview" to
            (
                1.8f to
                    listOf(
                        "M3.5 12s3.2-5.5 8.5-5.5 8.5 5.5 8.5 5.5-3.2 5.5-8.5 5.5S3.5 12 3.5 12Z",
                        "M12 9a3 3 0 1 0 0 6 3 3 0 0 0 0-6Z",
                    )
            ),
        "filter" to
            (
                1.8f to
                    listOf(
                        "M4 6h10",
                        "M18 6h2",
                        "M14 3v6",
                        "M4 12h3",
                        "M11 12h9",
                        "M7 9v6",
                        "M4 18h9",
                        "M17 18h3",
                        "M13 15v6",
                    )
            ),
        "close" to (1.8f to listOf("m6 6 12 12", "M18 6 6 18")),
        "minimize" to (1.8f to listOf("M6 12h12")),
        "maximize" to (1.8f to listOf("M6.5 6.5h11v11h-11Z")),
        "menu" to (1.8f to listOf("M5 7h14", "M5 12h14", "M5 17h14")),
        "code" to (1.8f to listOf("m9 7-5 5 5 5", "m15 7 5 5-5 5")),
        "rich-text" to (1.8f to listOf("M5 6h14", "M8 6v12", "M16 6v12", "M5 18h6", "M13 18h6")),
        "image" to (1.8f to listOf("M4 5h16v14H4Z", "m5 15 3.5-4 3 3 2.5-3 4 4", "M15.5 9h.01")),
        "files" to (1.8f to listOf("M7 4.5h8l3 3v12H7Z", "M15 4.5v3h3", "M4 7.5v12h10")),
        "link" to (1.8f to listOf("m9.5 14.5 5-5", "M8 16H6.5a4 4 0 0 1 0-8H10", "M14 8h3.5a4 4 0 0 1 0 8H14")),
        "check" to (1.8f to listOf("m5.5 12.5 4 4 9-9")),
        "paste" to (1.8f to listOf("M6 15.5v4h12v-4", "M12 4v11", "m8 11 4 4 4-4")),
        "clear" to (1.8f to listOf("M12 3.5a8.5 8.5 0 1 0 0 17 8.5 8.5 0 0 0 0-17Z", "m8.5 8.5 7 7", "m15.5 8.5-7 7")),
        "retry" to (1.8f to listOf("M18.5 8.5V4.7l-2 2A8 8 0 1 0 19 14", "M18.5 4.7h-3.8")),
        "devices" to (1.7f to listOf("M3 4h14v11H3Z M6 19h8 M10 15v4 M19 8h3v12h-7v-3")),
        "pairing" to (1.7f to listOf("M4 4h6v6H4Z M14 4h6v6h-6Z M4 14h6v6H4Z M14 14h2v2h-2Z M18 14h2v6h-6v-2")),
    )

@Composable
fun ManagementIcon(
    name: String,
    modifier: Modifier = Modifier,
    tint: Color = LocalManagementPalette.current.secondary,
) {
    val vector =
        remember(name) {
            val (width, paths) = requireNotNull(managementIconPaths[name]) { "Unknown approved icon: $name" }
            ImageVector
                .Builder(name, 24.dp, 24.dp, 24f, 24f)
                .apply {
                    paths.forEach { data ->
                        addPath(
                            pathData = PathParser().parsePathString(data).toNodes(),
                            stroke = SolidColor(Color.Black),
                            strokeLineWidth = width,
                            strokeLineCap = StrokeCap.Round,
                            strokeLineJoin = StrokeJoin.Round,
                        )
                    }
                }.build()
        }
    Icon(vector, contentDescription = null, modifier = modifier, tint = tint)
}

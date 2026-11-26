package com.destroyedteam.nemessixpaste.ui.base

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.AppName
import com.destroyedteam.nemessixpaste.app.generated.resources.Res
import com.destroyedteam.nemessixpaste.app.generated.resources.application_icon
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.SystemContrastPalette
import org.jetbrains.compose.resources.painterResource

internal val recallBrandImageResource = Res.drawable.application_icon
internal val recallBrandSlotSize = 32.dp
internal val recallBrandImageSize = 28.dp
internal const val RECALL_BRAND_FOCUSABLE = false

internal fun SemanticsPropertyReceiver.recallBrandImageSemantics() {
    role = Role.Image
    contentDescription = AppName
}

/** Exact geometry from branding/tray/tile-n-template.svg; no runtime file read or SVG parsing. */
internal object RecallTileNGeometry {
    const val viewport = 20f
    const val tileInset = 0.75f
    const val tileSize = 18.5f
    const val tileRadius = 5f
    const val cutoutTranslation = 2.8f
    const val cutoutScale = 0.72f
    const val sourceStrokeWidth = 2.9f
    val sourcePoints =
        listOf(
            Offset(4.25f, 15.75f),
            Offset(4.25f, 4.25f),
            Offset(15.75f, 15.75f),
            Offset(15.75f, 4.25f),
        )
    val cutoutPoints = sourcePoints.map { Offset(cutoutTranslation, cutoutTranslation) + it * cutoutScale }
    val cutoutStrokeWidth = sourceStrokeWidth * cutoutScale
    val cutoutCap = StrokeCap.Round
    val cutoutJoin = StrokeJoin.Round
}

internal data class RecallBrandColors(
    val tile: Color,
    val cutout: Color,
)

internal fun recallBrandColors(contrast: SystemContrastPalette): RecallBrandColors =
    RecallBrandColors(tile = contrast.windowText, cutout = contrast.window)

/** Named image in both renderers, without a keyboard focus target or interaction action. */
@Composable
internal fun RecallBrandMark(modifier: Modifier = Modifier) {
    val contrast = LocalSystemContrast.current
    val imageModifier =
        modifier
            .testTag("brand.n")
            .semantics { recallBrandImageSemantics() }
            .focusProperties { canFocus = RECALL_BRAND_FOCUSABLE }
    if (contrast == null) {
        Image(
            painter = painterResource(recallBrandImageResource),
            // The shared modifier above supplies exactly the same role/name as the HC Canvas.
            contentDescription = null,
            modifier = imageModifier,
        )
    } else {
        val colors = recallBrandColors(contrast)
        val cutoutPath =
            remember {
                Path().apply {
                    val points = RecallTileNGeometry.cutoutPoints
                    moveTo(points[0].x, points[0].y)
                    for (point in points.drop(1)) lineTo(point.x, point.y)
                }
            }
        Canvas(imageModifier) {
            // HC chrome is opaque WINDOW: painting its color through the N reproduces the SVG mask,
            // unlike tinting the whole raster (which would erase the negative-space letter).
            drawRect(colors.cutout)
            scale(
                scaleX = size.width / RecallTileNGeometry.viewport,
                scaleY = size.height / RecallTileNGeometry.viewport,
                pivot = Offset.Zero,
            ) {
                drawRoundRect(
                    color = colors.tile,
                    topLeft = Offset(RecallTileNGeometry.tileInset, RecallTileNGeometry.tileInset),
                    size = Size(RecallTileNGeometry.tileSize, RecallTileNGeometry.tileSize),
                    cornerRadius = CornerRadius(RecallTileNGeometry.tileRadius, RecallTileNGeometry.tileRadius),
                )
                drawPath(
                    path = cutoutPath,
                    color = colors.cutout,
                    style =
                        Stroke(
                            width = RecallTileNGeometry.cutoutStrokeWidth,
                            cap = RecallTileNGeometry.cutoutCap,
                            join = RecallTileNGeometry.cutoutJoin,
                        ),
                )
            }
        }
    }
}

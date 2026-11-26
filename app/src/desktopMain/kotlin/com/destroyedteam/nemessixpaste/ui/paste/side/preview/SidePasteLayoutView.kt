package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.contrastAwareAlpha

internal const val SIDE_PASTE_REFERENCE_CARD_SIZE_DP = 226f

internal data class SidePasteCardLayout(
    val horizontalPaddingDp: Float,
    val titleTopDp: Float,
    val kindHeightDp: Float,
    val kindTitleGapDp: Float,
    val titleHeightDp: Float,
    val previewTopDp: Float,
    val previewHeightDp: Float,
    val metadataTopDp: Float,
    val metadataHeightDp: Float,
    val footerTopDp: Float,
    val footerHeightDp: Float,
)

/** Frozen D9R2 card geometry, scaled only enough to remain usable at supported shelf heights. */
internal fun calculateSidePasteCardLayout(cardHeightDp: Float): SidePasteCardLayout {
    val height = cardHeightDp.coerceAtLeast(1f)
    val progress = ((height - 170f) / (SIDE_PASTE_REFERENCE_CARD_SIZE_DP - 170f)).coerceIn(0f, 1f)

    fun lerp(
        compact: Float,
        reference: Float,
    ): Float = compact + (reference - compact) * progress

    val horizontalPadding = lerp(10f, 12f)
    val headerHeight = lerp(50f, 56f)
    val bodyTop = headerHeight + lerp(6f, 8f)
    val metadataHeight = lerp(28f, 32f)
    val metadataTop = (height - metadataHeight - 6f).coerceAtLeast(bodyTop)
    val previewHeight = (metadataTop - bodyTop - 6f).coerceAtLeast(1f)

    return SidePasteCardLayout(
        horizontalPaddingDp = horizontalPadding,
        titleTopDp = 0f,
        kindHeightDp = 0f,
        kindTitleGapDp = 0f,
        titleHeightDp = headerHeight,
        previewTopDp = bodyTop,
        previewHeightDp = previewHeight,
        metadataTopDp = metadataTop,
        metadataHeightDp = metadataHeight,
        footerTopDp = height,
        footerHeightDp = 0f,
    )
}

internal fun normalizeSidePasteMetadata(lines: List<String>): List<String> =
    lines
        .flatMap { it.lineSequence().toList() }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .take(2)

/** Kept as a stable policy seam for tests and downstream cards; hints now live in the shelf footer. */
internal fun sidePasteFooterHintKey(selected: Boolean): String =
    if (selected) "paste_card_enter_hint" else "paste_card_arrow_hint"

internal fun sidePasteHorizontalPadding(
    basePaddingDp: Float,
    selected: Boolean,
): Float = basePaddingDp

@Composable
fun PasteDataScope.SidePasteLayoutView(
    metadata: List<String> = emptyList(),
    pasteContent: @Composable () -> Unit,
) {
    val visibleMetadata = normalizeSidePasteMetadata(metadata)

    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxSize()
                .clipToBounds(),
    ) {
        val layout = calculateSidePasteCardLayout(maxHeight.value)
        val horizontalPadding = layout.horizontalPaddingDp.dp
        val previewHeight =
            if (visibleMetadata.isEmpty()) {
                (maxHeight.value - layout.previewTopDp - 10f).coerceAtLeast(1f).dp
            } else {
                layout.previewHeightDp.dp
            }

        SidePasteTitleView(
            modifier = Modifier.fillMaxWidth().height(layout.titleHeightDp.dp),
            headerHeight = layout.titleHeightDp.dp,
        )

        HorizontalDivider(
            modifier = Modifier.fillMaxWidth().offset(y = layout.titleHeightDp.dp),
            thickness = 1.dp,
            color = contrastAwareAlpha(AppUIColors.searchDivider, 0.72f, LocalSystemContrast.current),
        )

        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .offset(y = layout.previewTopDp.dp)
                    .padding(horizontal = horizontalPadding)
                    .height(previewHeight)
                    .clip(RoundedCornerShape(10.dp))
                    .background(AppUIColors.searchFieldBackground)
                    .clipToBounds(),
            contentAlignment = Alignment.Center,
        ) {
            pasteContent()
        }

        if (visibleMetadata.isNotEmpty()) {
            Text(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .offset(y = layout.metadataTopDp.dp)
                        .padding(horizontal = horizontalPadding)
                        .height(layout.metadataHeightDp.dp),
                text = visibleMetadata.joinToString("\n"),
                color = AppUIColors.searchSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Normal,
                lineHeight = 15.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

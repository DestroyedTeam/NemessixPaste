package com.crosspaste.ui.paste.side.preview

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
import com.crosspaste.i18n.GlobalCopywriter
import com.crosspaste.ui.paste.PasteDataScope
import com.crosspaste.ui.paste.side.LocalSidePasteCardSelected
import com.crosspaste.ui.theme.AppUIColors
import org.koin.compose.koinInject

internal const val SIDE_PASTE_REFERENCE_CARD_SIZE_DP = 252f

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

/** Resolves the frozen 252dp card into non-overlapping regions at every supported shelf height. */
internal fun calculateSidePasteCardLayout(cardHeightDp: Float): SidePasteCardLayout {
    val height = cardHeightDp.coerceAtLeast(1f)
    val progress = ((height - 170f) / (SIDE_PASTE_REFERENCE_CARD_SIZE_DP - 170f)).coerceIn(0f, 1f)

    fun lerp(
        compact: Float,
        reference: Float,
    ): Float = compact + (reference - compact) * progress

    val horizontalPadding = lerp(10f, 14f)
    val titleTop = lerp(8f, 14f)
    val kindHeight = 14f
    val kindTitleGap = lerp(3f, 5f)
    val titleHeight = 20f
    val titlePreviewGap = lerp(7f, 19f)
    val previewTop = titleTop + kindHeight + kindTitleGap + titleHeight + titlePreviewGap
    val previewMetadataGap = lerp(4f, 10f)
    val metadataHeight = lerp(32f, 36f)
    val footerHeight = lerp(28f, 32f)
    val footerTop = (height - footerHeight).coerceAtLeast(previewTop)
    val maximumPreviewHeight =
        (footerTop - metadataHeight - previewMetadataGap - previewTop).coerceAtLeast(0f)
    val previewHeight = minOf(82f, maximumPreviewHeight)
    val metadataTop = previewTop + previewHeight + previewMetadataGap

    return SidePasteCardLayout(
        horizontalPaddingDp = horizontalPadding,
        titleTopDp = titleTop,
        kindHeightDp = kindHeight,
        kindTitleGapDp = kindTitleGap,
        titleHeightDp = titleHeight,
        previewTopDp = previewTop,
        previewHeightDp = previewHeight,
        metadataTopDp = metadataTop,
        metadataHeightDp = metadataHeight,
        footerTopDp = footerTop,
        footerHeightDp = footerHeight,
    )
}

internal fun normalizeSidePasteMetadata(lines: List<String>): List<String> =
    lines
        .flatMap { it.lineSequence().toList() }
        .map(String::trim)
        .filter(String::isNotEmpty)
        .take(2)

internal fun sidePasteFooterHintKey(selected: Boolean): String =
    if (selected) {
        "paste_card_enter_hint"
    } else {
        "paste_card_arrow_hint"
    }

internal fun sidePasteHorizontalPadding(
    basePaddingDp: Float,
    selected: Boolean,
): Float = basePaddingDp + if (selected) 0f else 2f

@Composable
fun PasteDataScope.SidePasteLayoutView(
    metadata: List<String> = emptyList(),
    pasteContent: @Composable () -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val visibleMetadata = normalizeSidePasteMetadata(metadata)
    val selected = LocalSidePasteCardSelected.current

    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxSize()
                .clipToBounds()
                .background(AppUIColors.searchCardBackground),
    ) {
        val layout = calculateSidePasteCardLayout(maxHeight.value)
        val horizontalPadding = sidePasteHorizontalPadding(layout.horizontalPaddingDp, selected).dp

        SidePasteTitleView(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .offset(y = layout.titleTopDp.dp)
                    .padding(horizontal = horizontalPadding),
            kindHeight = layout.kindHeightDp.dp,
            kindTitleGap = layout.kindTitleGapDp.dp,
            titleHeight = layout.titleHeightDp.dp,
        )

        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .offset(y = layout.previewTopDp.dp)
                    .padding(horizontal = horizontalPadding)
                    .height(layout.previewHeightDp.dp)
                    .clip(RoundedCornerShape(8.dp))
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
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        HorizontalDivider(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .offset(y = layout.footerTopDp.dp)
                    .padding(horizontal = horizontalPadding),
            thickness = 1.dp,
            color = if (selected) AppUIColors.searchFocusRing else AppUIColors.searchDivider,
        )

        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .offset(y = layout.footerTopDp.dp)
                    .padding(horizontal = horizontalPadding)
                    .height(layout.footerHeightDp.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                text = copywriter.getText(sidePasteFooterHintKey(selected)),
                color = AppUIColors.searchSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

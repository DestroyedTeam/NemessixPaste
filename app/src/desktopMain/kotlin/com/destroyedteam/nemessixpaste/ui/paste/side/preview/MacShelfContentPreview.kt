package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.i18n.Copywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.side.ReportSidePasteAccessiblePreview
import com.destroyedteam.nemessixpaste.ui.paste.side.SidePastePreviewIdentity
import com.destroyedteam.nemessixpaste.ui.paste.side.isCurrentSidePreviewRequest
import com.destroyedteam.nemessixpaste.ui.search.side.LocalShelfRuntimeTarget
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import kotlinx.coroutines.CancellationException
import org.koin.compose.koinInject
import kotlin.math.floor

internal data class MacShelfContentBodyLayout(
    val verticalInset: Float,
    val excerptHeight: Float,
    val visibleFiles: Int,
)

internal data class MacShelfMetadataResult(
    val requestToken: Any,
    val summary: MacShelfContentSummary?,
)

/** Called only in the visible Mac branch. Removal, hide and content replacement cancel its producer. */
@Composable
internal fun rememberMacShelfMetadata(data: PasteData): MacShelfMetadataResult? {
    if (LocalShelfRuntimeTarget.current != "macos") return null
    // Referential identity cannot traverse a file tree and invalidates even same-id/hash metadata replacements.
    val requestToken = remember(SidePastePreviewIdentity(data)) { Any() }
    val result by produceState<MacShelfMetadataResult?>(null, requestToken) {
        value = null
        val summary =
            try {
                SidePreviewCaches.getMacShelfContentSummary(data)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        value = MacShelfMetadataResult(requestToken, summary)
    }
    // produceState can retain the previous value during a key change; never expose that old result.
    return result?.takeIf { isCurrentSidePreviewRequest(requestToken, it.requestToken) }
}

@Composable
internal fun PasteDataScope.MacShelfMetadataUnavailableView() {
    if (LocalShelfRuntimeTarget.current != "macos") return
    val copywriter = koinInject<GlobalCopywriter>()
    val unknown = copywriter.getText("paste_card_mac_unknown_files")
    ReportSidePasteAccessiblePreview(unknown)
    SidePasteLayoutView(metadata = listOf(unknown)) {
        Text(
            copywriter.getText("unavailable"),
            Modifier.padding(10.dp),
            color = AppUIColors.searchFieldSecondary,
            fontSize = 12.sp,
        )
    }
}

/** Exact 118dp reference body; compact cards reduce visible rows and report the actual remainder. */
internal fun macShelfContentBodyLayout(
    height: Float,
    availableFiles: Int,
): MacShelfContentBodyLayout {
    val inset = ((height - 60f) / 2f).coerceIn(2f, 9f)
    val innerHeight = (height - 2f * inset).coerceAtLeast(0f)
    // 18dp minimum excerpt, 5dp gap, 1dp divider, 4dp strip inset, 13dp heading.
    val rows = floor((innerHeight - 18f - 23f) / 19f).toInt().coerceIn(0, minOf(2, availableFiles))
    return MacShelfContentBodyLayout(inset, (innerHeight - 23f - rows * 19f).coerceIn(0f, 36f), rows)
}

internal fun macShelfFileKindLabel(
    kind: MacShelfFileKind,
    copywriter: Copywriter,
): String =
    when (kind) {
        MacShelfFileKind.IMAGE -> copywriter.getText("paste_card_mac_image")
        MacShelfFileKind.PDF -> "PDF"
        MacShelfFileKind.FILE -> copywriter.getText("paste_card_mac_file")
        MacShelfFileKind.FOLDER -> copywriter.getText("paste_card_mac_folder")
    }

/** Mandatory counts/types precede excerpts so the existing 240-character speech bound retains them. */
internal fun macShelfAccessibleSummary(
    summary: MacShelfContentSummary,
    visibleFiles: Int,
    copywriter: Copywriter,
): String =
    buildList {
        if (summary.knownAttachmentCount > 0) {
            add(
                if (summary.isFileCountComplete) {
                    copywriter.getText(
                        "paste_card_mac_file_count_accessible",
                        summary.knownAttachmentCount,
                        visibleFiles,
                        (summary.knownAttachmentCount - visibleFiles).coerceAtLeast(0),
                    )
                } else {
                    copywriter.getText(
                        "paste_card_mac_partial_count_accessible",
                        summary.knownAttachmentCount,
                        visibleFiles,
                    )
                },
            )
        }
        if (summary.hasUnknownRichAttachments) add(copywriter.getText("paste_card_mac_rtfd_unknown"))
        if (summary.hasUnknownFileRepresentations) add(copywriter.getText("paste_card_mac_unknown_files"))
        summary.attachments.take(visibleFiles).forEach {
            // Speech gets a bounded display name, not an absolute path or the stored payload.
            val name =
                if (it.name.length > 32) {
                    it.name.take(32).dropLastWhile(Char::isHighSurrogate) + "…"
                } else {
                    it.name
                }
            add("${macShelfFileKindLabel(it.kind, copywriter)} $name")
        }
        if (summary.textFormats.isNotEmpty()) add(summary.textFormats.joinToString(" / "))
    }.joinToString(", ")

private data class MacShelfBodyPreviewResult(
    val requestToken: Any,
    val preview: RichTextPreview?,
)

internal suspend fun loadMacShelfTextPreview(
    summary: MacShelfContentSummary,
    reader: PasteItemReader,
): RichTextPreview? {
    val item = summary.textBody ?: return null
    return if (item is PasteText) {
        RichTextPreview(item.text.length, item.text.take(4096))
    } else {
        // Same two-worker, weighted/expiring 4096-character cache as visible/prefetched rich cards.
        SidePreviewCaches.getRichTextPreviewOrUnavailable(item, reader)
    }
}

@Composable
internal fun PasteDataScope.MacShelfContentPreview(summary: MacShelfContentSummary) {
    if (LocalShelfRuntimeTarget.current != "macos") return
    val copywriter = koinInject<GlobalCopywriter>()
    val reader = koinInject<PasteItemReader>()
    val requestToken = remember(summary.textBody, reader) { Any() }
    val result by produceState<MacShelfBodyPreviewResult?>(null, requestToken) {
        value = null
        value = MacShelfBodyPreviewResult(requestToken, loadMacShelfTextPreview(summary, reader))
    }
    val current = result?.takeIf { isCurrentSidePreviewRequest(requestToken, it.requestToken) }
    SidePasteLayoutView(
        metadata =
            listOf(
                summary.textFormats.joinToString(" / ").ifEmpty { copywriter.getText("paste_card_mac_files") },
                copywriter.getText(
                    when {
                        summary.hasUnknownRichAttachments -> "paste_card_mac_rtfd_unknown"
                        summary.hasUnknownFileRepresentations -> "paste_card_mac_unknown_files"
                        summary.knownAttachmentCount > 0 -> "paste_card_mac_relation_unknown"
                        else -> "paste_card_mac_original_preserved"
                    },
                ),
            ),
    ) {
        MacShelfContentPreviewBody(
            summary = summary,
            previewText = current?.preview?.previewText,
            isLoading = current == null && summary.hasTextBody,
            copywriter = copywriter,
        )
    }
}

/** Inert metadata, not a file-opening control. It never produces or edits a clipboard representation. */
@Composable
internal fun MacShelfContentPreviewBody(
    summary: MacShelfContentSummary,
    previewText: String?,
    isLoading: Boolean,
    copywriter: Copywriter,
) {
    if (LocalShelfRuntimeTarget.current != "macos") return
    val hasFileSummary = summary.knownAttachmentCount > 0 || !summary.isFileCountComplete
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val layout = macShelfContentBodyLayout(maxHeight.value, summary.attachments.size)
        val speech = macShelfAccessibleSummary(summary, if (hasFileSummary) layout.visibleFiles else 0, copywriter)
        ReportSidePasteAccessiblePreview(
            listOf(speech, previewText.orEmpty()).filter(String::isNotEmpty).joinToString(": "),
        )
        Column(
            Modifier.fillMaxSize().padding(
                horizontal = 10.dp,
                vertical = if (hasFileSummary) layout.verticalInset.dp else 12.dp,
            ),
        ) {
            Box(
                Modifier.fillMaxWidth().then(
                    if (hasFileSummary) Modifier.height(layout.excerptHeight.dp) else Modifier.weight(1f),
                ),
            ) {
                if (isLoading) {
                    PreviewLoadingLines()
                } else {
                    Text(
                        text =
                            previewText?.ifEmpty { copywriter.getText("unavailable") }
                                ?: copywriter.getText("unavailable"),
                        modifier = Modifier.fillMaxSize().testTag("uios.mac-content.body"),
                        color = AppUIColors.searchOnSurface,
                        fontSize = if (hasFileSummary) 12.sp else 13.sp,
                        lineHeight = if (hasFileSummary) 18.sp else 17.sp,
                        maxLines = if (hasFileSummary) 2 else 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (hasFileSummary) {
                Spacer(Modifier.height(5.dp))
                HorizontalDivider(thickness = 1.dp, color = AppUIColors.searchDivider)
                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.fillMaxWidth().height(13.dp).testTag("uios.mac-content.files"),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val heading =
                        when {
                            summary.knownAttachmentCount > 0 ->
                                copywriter.getText(
                                    if (summary.isFileCountComplete) {
                                        "paste_card_mac_file_count"
                                    } else {
                                        "paste_card_mac_partial_count"
                                    },
                                    summary.knownAttachmentCount,
                                )
                            summary.hasUnknownRichAttachments -> copywriter.getText("paste_card_mac_rtfd_unknown")
                            else -> copywriter.getText("paste_card_mac_unknown_files")
                        }
                    Text(
                        heading,
                        Modifier.weight(1f).testTag("uios.mac-content.file-heading"),
                        color = AppUIColors.searchFieldSecondary,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val remainder = (summary.knownAttachmentCount - layout.visibleFiles).coerceAtLeast(0)
                    if (summary.isFileCountComplete && remainder > 0) {
                        Text(
                            "+$remainder",
                            Modifier.padding(start = 4.dp).testTag("uios.mac-content.remainder"),
                            color = AppUIColors.searchOnSurface,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = 13.sp,
                        )
                    }
                }
                summary.attachments.take(layout.visibleFiles).forEachIndexed { index, file ->
                    Row(
                        Modifier.fillMaxWidth().height(19.dp).testTag("uios.mac-content.file-$index"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            macShelfFileKindLabel(file.kind, copywriter),
                            Modifier
                                .border(1.dp, AppUIColors.searchDivider, RoundedCornerShape(3.dp))
                                .padding(horizontal = 3.dp)
                                .testTag("uios.mac-content.file-type-$index"),
                            color = AppUIColors.searchFieldSecondary,
                            fontSize = 10.sp,
                            lineHeight = 14.sp,
                            maxLines = 1,
                        )
                        Text(
                            file.name,
                            Modifier.weight(1f).testTag("uios.mac-content.file-name-$index"),
                            color = AppUIColors.searchOnSurface,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

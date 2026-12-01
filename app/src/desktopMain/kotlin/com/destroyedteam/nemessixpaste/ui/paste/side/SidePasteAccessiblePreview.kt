package com.destroyedteam.nemessixpaste.ui.paste.side

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import com.destroyedteam.nemessixpaste.paste.PasteState

/** The card owns this state, keyed to its content identity; previews only report already-loaded text. */
internal val LocalSidePasteAccessiblePreview = staticCompositionLocalOf<MutableState<String>?> { null }

private const val ACCESSIBLE_PREVIEW_MAX_CHARS = 240
private const val ACCESSIBLE_PREVIEW_MAX_LINES = 4

/** Detect metadata-only item replacements without walking a potentially large file-info tree. */
internal class SidePastePreviewIdentity(
    private val item: Any?,
) {
    override fun equals(other: Any?): Boolean = other is SidePastePreviewIdentity && item === other.item

    override fun hashCode(): Int = System.identityHashCode(item)
}

internal fun shouldExposeSidePasteAccessiblePreview(
    isSearchWindowVisible: Boolean,
    isCurrentItemVisible: Boolean,
    pasteState: Int,
): Boolean = isSearchWindowVisible && isCurrentItemVisible && pasteState == PasteState.LOADED

internal fun isCurrentSidePreviewRequest(
    expectedToken: Any,
    resultToken: Any?,
): Boolean = expectedToken === resultToken

/** Bounded speech-only excerpt. Never used to produce, persist, or normalize clipboard payloads. */
internal fun boundedSidePasteAccessiblePreview(text: String): String {
    var end = minOf(text.length, ACCESSIBLE_PREVIEW_MAX_CHARS)
    var lines = 1
    for (index in 0 until end) {
        if (text[index] == '\n') {
            if (lines == ACCESSIBLE_PREVIEW_MAX_LINES) {
                end = index
                break
            }
            lines++
        }
    }
    if (end == text.length) return text
    // Reserve the ellipsis and never split a UTF-16 surrogate pair or a CRLF boundary.
    end = minOf(end, ACCESSIBLE_PREVIEW_MAX_CHARS - 1)
    if (end > 0 && (text[end - 1].isHighSurrogate() || text[end - 1] == '\r')) end--
    return text.substring(0, end) + "…"
}

internal fun sidePasteAccessibleTitle(
    displayTitle: String,
    excerpt: String,
): String {
    val title = boundedSidePasteAccessiblePreview(displayTitle)
    val preview = boundedSidePasteAccessiblePreview(excerpt)
    return when {
        preview.isBlank() || title == preview -> title
        title.isBlank() -> preview
        else -> "$title: $preview"
    }
}

/** No additional clipboard read, file stat, image decode, HTML parse, or history traversal. */
@Composable
internal fun ReportSidePasteAccessiblePreview(text: String) {
    val state = LocalSidePasteAccessiblePreview.current ?: return
    val preview = boundedSidePasteAccessiblePreview(text)
    SideEffect {
        if (state.value != preview) state.value = preview
    }
}

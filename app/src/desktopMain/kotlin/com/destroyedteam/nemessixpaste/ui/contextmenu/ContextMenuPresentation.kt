package com.destroyedteam.nemessixpaste.ui.contextmenu

import androidx.compose.runtime.staticCompositionLocalOf

internal data class ContextMenuPresentation(
    val window: String,
    val generation: Long,
    val visible: Boolean,
) {
    val identity: Pair<String, Long> get() = window to generation
}

internal val LocalContextMenuPresentation = staticCompositionLocalOf<ContextMenuPresentation?> { null }

internal fun contextMenuBelongsToPresentation(
    openedIn: Pair<String, Long>?,
    current: ContextMenuPresentation?,
): Boolean = current == null || (current.visible && openedIn == current.identity)

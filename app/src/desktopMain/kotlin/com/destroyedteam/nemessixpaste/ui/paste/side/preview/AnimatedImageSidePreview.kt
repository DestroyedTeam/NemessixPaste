package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Size
import com.destroyedteam.nemessixpaste.app.UserAttentionService
import com.destroyedteam.nemessixpaste.ui.base.SmartImageDisplayStrategy
import com.destroyedteam.nemessixpaste.ui.base.TransparentBackground
import com.destroyedteam.nemessixpaste.ui.paste.side.LocalSidePasteCardSelected
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import okio.Path

@Composable
fun BoxScope.AnimatedImageSidePreview(
    imagePath: Path,
    pasteHash: String,
    pasteSize: Long,
    targetSizePx: Size,
    smartImageDisplayStrategy: SmartImageDisplayStrategy,
    userAttentionService: UserAttentionService,
    isSearchWindowVisible: Boolean,
    isScrolling: Boolean,
    isCurrentItemVisible: Boolean,
) {
    val reducedMotion = LocalSearchShelfReducedMotion.current
    val isSelected = LocalSidePasteCardSelected.current
    // The side preview is mounted only inside the search window
    // (see SideSearchWindowContent), so we gate solely on that surface — the
    // main window's visibility is irrelevant here, and watching it would keep
    // the frame loop running while the GIF is not actually on screen.
    val isAttentive by userAttentionService.isSearchWindowVisible.collectAsState()
    val isSearchSurfaceVisible = isSearchWindowVisible && isAttentive
    val shouldCompose =
        isSelected &&
            !reducedMotion &&
            shouldComposeAnimatedPreview(isSearchSurfaceVisible, isCurrentItemVisible)
    val isPlaying =
        shouldPlayAnimatedPreview(
            isSearchWindowVisible = isSearchSurfaceVisible,
            isScrolling = isScrolling,
            isCurrentItemVisible = isCurrentItemVisible,
            isSelected = isSelected,
            isReducedMotion = reducedMotion,
        )
    val shouldStartDecoder =
        shouldStartAnimatedDecoder(
            isSearchWindowVisible = isSearchSurfaceVisible,
            isScrolling = isScrolling,
            isCurrentItemVisible = isCurrentItemVisible,
            isSelected = isSelected,
            isReducedMotion = reducedMotion,
        )

    TransparentBackground(modifier = Modifier.matchParentSize())

    if (!shouldCompose) {
        return
    }

    SkiaAnimatedImageView(
        path = imagePath,
        pasteHash = pasteHash,
        pasteSize = pasteSize,
        targetSizePx = targetSizePx,
        smartImageDisplayStrategy = smartImageDisplayStrategy,
        isPlaying = isPlaying,
        shouldStartDecoder = shouldStartDecoder,
        modifier = Modifier.fillMaxSize().clipToBounds(),
    )
}

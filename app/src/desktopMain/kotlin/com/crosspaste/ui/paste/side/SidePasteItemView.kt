package com.crosspaste.ui.paste.side

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropTransferAction
import androidx.compose.ui.draganddrop.DragAndDropTransferData
import androidx.compose.ui.draganddrop.DragAndDropTransferable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Check
import com.crosspaste.config.CommonConfigManager
import com.crosspaste.i18n.GlobalCopywriter
import com.crosspaste.paste.DesktopPasteMenuService
import com.crosspaste.paste.DesktopWriteTransferable
import com.crosspaste.paste.PasteData
import com.crosspaste.paste.TransferableProducer
import com.crosspaste.ui.LocalDesktopAppSizeValueState
import com.crosspaste.ui.base.PasteContextMenuView
import com.crosspaste.ui.paste.PasteDataScope
import com.crosspaste.ui.theme.AppUIColors
import com.crosspaste.ui.theme.AppUISize.highlightedCardElevation
import com.crosspaste.ui.theme.SearchShelfShapes
import com.crosspaste.ui.theme.SearchShelfStrokes
import kotlinx.coroutines.runBlocking
import org.koin.compose.koinInject

internal data class DragPreviewSnapshotKey(
    val pasteId: Long,
    val pasteHash: String,
    val pasteSize: Long,
    val pasteState: Int,
    val pasteSearchContent: String?,
    val index: Int,
    val selected: Boolean,
)

private class DragPreviewSnapshotState {
    var recordedKey: DragPreviewSnapshotKey? = null
}

internal fun shouldRecordDragPreview(isScrolling: Boolean): Boolean = !isScrolling

internal fun canDrawRecordedDragPreview(
    hasRecordedLayer: Boolean,
    recordedKey: DragPreviewSnapshotKey?,
    currentKey: DragPreviewSnapshotKey,
): Boolean = hasRecordedLayer && recordedKey == currentKey

/**
 * Space changes the focused card's selection. Enter deliberately bubbles to the shelf-level key
 * handler, which pastes the complete selection; consuming it here would collapse a multi-select
 * to this one card before pasting.
 */
internal fun shouldSelectSidePasteItem(
    eventType: KeyEventType,
    key: Key,
): Boolean = eventType == KeyEventType.KeyDown && key == Key.Spacebar

internal val LocalSidePasteCardSelected = staticCompositionLocalOf { false }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PasteDataScope.SidePasteItemView(
    index: Int,
    itemCount: Int,
    selected: Boolean,
    isScrolling: Boolean,
    requestFocus: Boolean,
    focusRequestEpoch: Int,
    onFocused: () -> Unit,
    onPress: () -> Unit,
    onDoubleTap: () -> Unit,
    pasteContent: @Composable PasteData.() -> Unit,
) {
    val configManager = koinInject<CommonConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val pasteMenuService = koinInject<DesktopPasteMenuService>()
    val pasteProducer = koinInject<TransferableProducer>()

    val appSizeValue = LocalDesktopAppSizeValueState.current

    val graphicsLayer = rememberGraphicsLayer()
    val dragPreviewSnapshotState = remember { DragPreviewSnapshotState() }
    val focusRequester = remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }
    val placeholderColor = AppUIColors.searchCardBackground
    val dragPreviewSnapshotKey =
        DragPreviewSnapshotKey(
            pasteId = pasteData.id,
            pasteHash = pasteData.hash,
            pasteSize = pasteData.size,
            pasteState = pasteData.pasteState,
            pasteSearchContent = pasteData.pasteSearchContent,
            index = index,
            selected = selected,
        )
    val localizedType = copywriter.getText(pasteData.getTypeName())
    val displayTitle =
        pasteData.pasteAppearItem
            ?.getUserEditName()
            ?.takeIf(String::isNotBlank) ?: localizedType
    val accessibleName =
        copywriter.getText(
            "clipboard_item_accessibility",
            localizedType,
            "${index + 1}",
            "$itemCount",
            displayTitle,
        )
    val fidelityTag =
        when (index) {
            0 -> "uios.paste-card-0"
            1 -> "uios.paste-card-1"
            2 -> "uios.paste-card-2"
            else -> null
        }

    LaunchedEffect(requestFocus, focusRequestEpoch) {
        if (requestFocus) focusRequester.requestFocus()
    }

    Row(
        modifier =
            Modifier
                .dragAndDropSource(
                    drawDragDecoration = {
                        // The graphics layer is empty until the first non-scrolling
                        // frame records it. If a drag starts before that, fall back
                        // to a blank tile sized to the source so the preview is
                        // still visible — the drag itself shouldn't be blocked by
                        // rendering state.
                        if (
                            canDrawRecordedDragPreview(
                                hasRecordedLayer = graphicsLayer.size != IntSize.Zero,
                                recordedKey = dragPreviewSnapshotState.recordedKey,
                                currentKey = dragPreviewSnapshotKey,
                            )
                        ) {
                            drawLayer(graphicsLayer)
                        } else {
                            drawRect(color = placeholderColor)
                        }
                    },
                ) { offset ->
                    DragAndDropTransferData(
                        transferable =
                            DragAndDropTransferable(
                                runBlocking {
                                    pasteProducer
                                        .produce(
                                            pasteData = pasteData,
                                            localOnly = true,
                                            primary = configManager.getCurrentConfig().pastePrimaryTypeOnly,
                                        )?.let {
                                            it as DesktopWriteTransferable
                                        } ?: DesktopWriteTransferable(LinkedHashMap())
                                },
                            ),
                        supportedActions =
                            listOf(
                                DragAndDropTransferAction.Copy,
                            ),
                        dragDecorationOffset = offset,
                        onTransferCompleted = {},
                    )
                }.size(appSizeValue.sidePasteSize)
                .clip(SearchShelfShapes.card)
                .then(
                    if (fidelityTag != null) {
                        Modifier.testTag(fidelityTag)
                    } else {
                        Modifier
                    },
                ).semantics(mergeDescendants = true) {
                    this.selected = selected
                    contentDescription = accessibleName
                    role = Role.Button
                    onClick(label = accessibleName) {
                        onPress()
                        true
                    }
                }.onKeyEvent { event ->
                    if (shouldSelectSidePasteItem(event.type, event.key)) {
                        onPress()
                        true
                    } else {
                        false
                    }
                }.focusRequester(focusRequester)
                .onFocusChanged { focusState ->
                    if (focusState.isFocused && !isFocused) onFocused()
                    isFocused = focusState.isFocused
                }.focusable()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onPress = {
                            onPress()
                            tryAwaitRelease()
                        },
                        onDoubleTap = {
                            onDoubleTap()
                        },
                    )
                }.border(
                    when {
                        isFocused -> SearchShelfStrokes.cardFocused
                        selected -> SearchShelfStrokes.cardSelected
                        else -> SearchShelfStrokes.cardDefault
                    },
                    // Highlight the selected item the same way whether the search input or the
                    // paste list holds focus: while typing, the first match is the candidate that
                    // Enter will paste, so it must read as clearly selected rather than a faint
                    // preview. Keyboard focus keeps the contract's 3dp ring and is additionally
                    // conveyed by semantics and the keyboard status pill.
                    if (selected || isFocused) {
                        AppUIColors.searchFocusRing
                    } else {
                        AppUIColors.searchDivider
                    },
                    SearchShelfShapes.card,
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        // Child invalidations (async rich previews, image loads and GIF frames)
                        // re-enter this draw block without changing the paste key. Refresh the
                        // drag layer on every such stable, non-scrolling draw so a later drag uses
                        // the pixels currently visible on screen. While scrolling, render live
                        // content directly and retain the last key-matched snapshot.
                        if (!shouldRecordDragPreview(isScrolling)) {
                            drawContent()
                        } else {
                            // Until this draw records successfully, the previous pixels are no
                            // longer authoritative for the same logical item: an async child may
                            // be exactly what invalidated us.
                            dragPreviewSnapshotState.recordedKey = null
                            try {
                                graphicsLayer.record {
                                    this@drawWithContent.drawContent()
                                }
                                dragPreviewSnapshotState.recordedKey = dragPreviewSnapshotKey
                                drawLayer(graphicsLayer)
                            } catch (_: IllegalStateException) {
                                // A freshly recycled text child can briefly lack its
                                // layout cache. Render directly; the next stable draw can
                                // refresh the drag layer instead of poisoning this item.
                                drawContent()
                            }
                        }
                    },
        ) {
            Card(
                modifier =
                    Modifier.fillMaxSize(),
                shape = SearchShelfShapes.card,
                elevation = highlightedCardElevation,
                colors =
                    CardDefaults.cardColors(
                        containerColor = AppUIColors.searchCardBackground,
                    ),
            ) {
                PasteContextMenuView(
                    items = pasteMenuService.sidePasteMenuItemsProvider(this@SidePasteItemView),
                ) {
                    CompositionLocalProvider(LocalSidePasteCardSelected provides selected) {
                        pasteData.pasteContent()
                    }
                }
            }

            if (selected) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .size(26.dp)
                            .background(
                                color = AppUIColors.searchPrimary,
                                shape =
                                    RoundedCornerShape(
                                        topStart = 0.dp,
                                        topEnd = 0.dp,
                                        bottomEnd = 0.dp,
                                        bottomStart = 8.dp,
                                    ),
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Check,
                        contentDescription = null,
                        tint = AppUIColors.searchOnPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

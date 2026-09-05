package com.destroyedteam.nemessixpaste.ui.paste.side

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.draganddrop.dragAndDropSource
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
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
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Check
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.DesktopPasteMenuService
import com.destroyedteam.nemessixpaste.paste.DesktopWriteTransferable
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.TransferableProducer
import com.destroyedteam.nemessixpaste.ui.LocalDesktopAppSizeValueState
import com.destroyedteam.nemessixpaste.ui.base.PasteContextMenuView
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.search.side.LocalShelfRuntimeTarget
import com.destroyedteam.nemessixpaste.ui.search.side.shelfRuntimeTag
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.SearchShelfShapes
import com.destroyedteam.nemessixpaste.ui.theme.SearchShelfStrokes
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

internal fun shouldPrepareDragTransferable(
    isHovered: Boolean,
    hasPreparedTransferable: Boolean,
): Boolean = isHovered && !hasPreparedTransferable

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
    val runtimeTarget = LocalShelfRuntimeTarget.current

    val dragInteractionSource = remember { MutableInteractionSource() }
    val isHovered by dragInteractionSource.collectIsHoveredAsState()
    var preparedDragTransferable by remember(pasteData.id, pasteData.hash, pasteData.size) {
        mutableStateOf<DesktopWriteTransferable?>(null)
    }
    val focusRequester = remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }
    val placeholderColor = AppUIColors.searchCardBackground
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

    LaunchedEffect(isHovered, pasteData.id, pasteData.hash, pasteData.size) {
        if (
            shouldPrepareDragTransferable(
                isHovered = isHovered,
                hasPreparedTransferable = preparedDragTransferable != null,
            )
        ) {
            val primaryOnly = configManager.getCurrentConfig().pastePrimaryTypeOnly
            preparedDragTransferable =
                withContext(ioDispatcher) {
                    runCatching {
                        pasteProducer.produce(
                            pasteData = pasteData,
                            localOnly = true,
                            primary = primaryOnly,
                        ) as? DesktopWriteTransferable
                    }.getOrNull()
                }
        }
    }

    val readyDragTransferable = preparedDragTransferable
    val dragSourceModifier =
        if (readyDragTransferable != null) {
            Modifier.dragAndDropSource(
                drawDragDecoration = {
                    // The live card is deliberately not captured into a GraphicsLayer. A compact
                    // local decoration keeps recall rendering free of offscreen recording and GIF /
                    // rich-preview invalidations while still giving immediate drag feedback.
                    drawRect(color = placeholderColor)
                },
            ) { offset ->
                DragAndDropTransferData(
                    transferable = DragAndDropTransferable(readyDragTransferable),
                    supportedActions = listOf(DragAndDropTransferAction.Copy),
                    dragDecorationOffset = offset,
                    onTransferCompleted = {},
                )
            }
        } else {
            // Transferable preparation starts only after hover and runs on IO. An immediate drag
            // before it is ready simply does not start instead of blocking the UI thread.
            Modifier
        }

    Row(
        modifier =
            Modifier
                .hoverable(dragInteractionSource)
                .then(dragSourceModifier)
                .size(appSizeValue.sidePasteSize)
                .clip(SearchShelfShapes.card)
                .testTag(shelfRuntimeTag("card", runtimeTarget))
                .semantics(mergeDescendants = true) {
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
                        selected -> 2.dp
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
            modifier = Modifier.fillMaxSize(),
        ) {
            Card(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .then(
                            if (fidelityTag != null) Modifier.testTag(fidelityTag) else Modifier,
                        ),
                shape = SearchShelfShapes.card,
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                colors =
                    CardDefaults.cardColors(
                        containerColor = AppUIColors.searchCardBackground,
                    ),
            ) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(
                                if (selected) {
                                    AppUIColors.searchPrimary.copy(alpha = 0.10f)
                                } else {
                                    Color.Transparent
                                },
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
            }

            if (selected) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .size(20.dp)
                            .background(
                                color = AppUIColors.searchPrimary,
                                shape = CircleShape,
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Check,
                        contentDescription = null,
                        tint = AppUIColors.searchOnPrimary,
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
        }
    }
}

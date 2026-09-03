package com.crosspaste.ui.search.side

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.crosspaste.app.DesktopAppWindowManager
import com.crosspaste.platform.Platform
import com.crosspaste.ui.LocalDesktopAppSizeValueState
import com.crosspaste.ui.LocalSearchWindowInfoState
import com.crosspaste.ui.model.FocusedElement
import com.crosspaste.ui.model.PasteSearchState
import com.crosspaste.ui.model.PasteSearchViewModel
import com.crosspaste.ui.model.PasteSelectionViewModel
import com.crosspaste.ui.paste.side.SidePasteboardContentView
import com.crosspaste.ui.theme.AppUIColors
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.awt.event.KeyEvent.VK_1
import java.awt.event.KeyEvent.VK_9

@Composable
fun SideSearchWindowContent() {
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val viewModel = koinInject<PasteSelectionViewModel>()
    val searchViewModel = koinInject<PasteSearchViewModel>()
    val platform = koinInject<Platform>()
    val isMacos = remember { platform.isMacos() }
    val appSizeValue = LocalDesktopAppSizeValueState.current
    val searchWindowInfo = LocalSearchWindowInfoState.current
    val scope = rememberCoroutineScope()
    val parentColorScheme = MaterialTheme.colorScheme
    val parentShapes = MaterialTheme.shapes
    val shelfTypography = remember { Typography() }
    var isPrimaryModifierPressed by remember { mutableStateOf(false) }
    var isShiftPressed by remember { mutableStateOf(false) }
    var interactionMode by remember { mutableStateOf(SearchShelfInteractionMode.RECALL) }

    LaunchedEffect(searchWindowInfo.show) {
        if (searchWindowInfo.show) {
            isPrimaryModifierPressed = false
            isShiftPressed = false
            interactionMode = SearchShelfInteractionMode.RECALL
        }
    }

    // Keep the recall shelf on the platform UI font. The user-selectable app font
    // remains available elsewhere, but a display/code font must not reshape every
    // command, filter and title in this compact keyboard-first surface.
    MaterialTheme(
        colorScheme = parentColorScheme,
        typography = shelfTypography,
        shapes = parentShapes,
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(AppUIColors.searchShelfBackground)
                    .testTag("uios.shelf-root")
                    .handleSideWindowQuickPaste(
                        isMacos = isMacos,
                        searchResultSize = { searchViewModel.searchResults.value.size },
                        pasteActionsEnabled = {
                            canPasteSearchResults(
                                searchState = searchViewModel.searchState.value,
                                resultCount = searchViewModel.searchResults.value.size,
                            )
                        },
                        onModifierStateChanged = { primaryModifierPressed, shiftPressed ->
                            isPrimaryModifierPressed = primaryModifierPressed
                            isShiftPressed = shiftPressed
                        },
                        onQuickPaste = { index ->
                            // Re-read both flows at activation time rather than using a composition
                            // snapshot. Search state changes synchronously when input changes, so a
                            // same-frame Ctrl+number cannot race recomposition and paste stale data.
                            if (
                                canPasteSearchResults(
                                    searchState = searchViewModel.searchState.value,
                                    resultCount = searchViewModel.searchResults.value.size,
                                )
                            ) {
                                searchViewModel.searchResults.value.getOrNull(index)?.let { pasteData ->
                                    scope.launch { viewModel.toPaste(pasteData) }
                                }
                            }
                        },
                    ).handleSideWindowKeys(
                        isMacos = isMacos,
                        viewModel = viewModel,
                        scope = scope,
                        interactionMode = { interactionMode },
                        onHistoryNavigation = {
                            interactionMode = SearchShelfInteractionMode.RECALL
                        },
                        pasteActionsEnabled = {
                            canPasteSearchResults(
                                searchState = searchViewModel.searchState.value,
                                resultCount = searchViewModel.searchResults.value.size,
                            )
                        },
                        onDismiss = appWindowManager::hideSearchWindowAndRestoreFocus,
                    ),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                SideSearchInputView(
                    isSearchInteractionMode = interactionMode == SearchShelfInteractionMode.SEARCH_INPUT,
                    onSearchInputEdited = {
                        interactionMode = SearchShelfInteractionMode.SEARCH_INPUT
                    },
                )
                SidePasteboardContentView(
                    isCtrlPressed = isPrimaryModifierPressed,
                    isShiftPressed = isShiftPressed,
                )
            }

            HorizontalDivider(
                modifier =
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(top = appSizeValue.sideSearchTopBarHeight),
                thickness = 1.dp,
                color = AppUIColors.searchDivider,
            )
        }
    }
}

internal fun quickPasteIndex(
    eventType: KeyEventType,
    nativeKeyCode: Int,
    isPrimaryModifierPressed: Boolean,
    searchResultSize: Int,
    pasteActionsEnabled: Boolean = true,
): Int? {
    if (!pasteActionsEnabled || eventType != KeyEventType.KeyDown || !isPrimaryModifierPressed) return null
    if (nativeKeyCode !in VK_1..VK_9) return null

    val index = nativeKeyCode - VK_1
    return index.takeIf { it < searchResultSize }
}

internal fun isPlatformPrimaryModifierPressed(
    isMacos: Boolean,
    isCtrlPressed: Boolean,
    isMetaPressed: Boolean,
): Boolean = if (isMacos) isMetaPressed else isCtrlPressed

internal fun canPasteSearchResults(
    searchState: PasteSearchState,
    resultCount: Int,
): Boolean =
    resultCount > 0 &&
        (searchState == PasteSearchState.READY || searchState == PasteSearchState.LOADING_MORE)

internal enum class SideWindowKeyAction {
    DISMISS,
    PASTE_SELECTION,
    SELECT_PREVIOUS,
    SELECT_NEXT,
}

internal enum class SearchShelfInteractionMode {
    RECALL,
    SEARCH_INPUT,
}

/**
 * Resolves the shelf's keyboard-first commands without consuming ordinary text input.
 *
 * The search field intentionally retains the real Compose focus so typing and IME input continue
 * to work immediately. Arrow keys are intercepted at the shelf root, however, so the already
 * selected first history item can be pasted with Enter or changed with the very first arrow press.
 */
internal fun sideWindowKeyAction(
    eventType: KeyEventType,
    key: Key,
    isPrimaryModifierPressed: Boolean,
    interactionMode: SearchShelfInteractionMode = SearchShelfInteractionMode.RECALL,
    focusedElement: FocusedElement = FocusedElement.SEARCH_INPUT,
): SideWindowKeyAction? {
    if (
        eventType != KeyEventType.KeyDown ||
        focusedElement == FocusedElement.COMMAND ||
        focusedElement == FocusedElement.INLINE_EDITOR
    ) {
        return null
    }

    return when {
        key == Key.Escape -> SideWindowKeyAction.DISMISS
        key == Key.Enter -> SideWindowKeyAction.PASTE_SELECTION
        key == Key.DirectionUp -> SideWindowKeyAction.SELECT_PREVIOUS
        key == Key.DirectionDown -> SideWindowKeyAction.SELECT_NEXT
        interactionMode == SearchShelfInteractionMode.RECALL && key == Key.DirectionLeft ->
            SideWindowKeyAction.SELECT_PREVIOUS
        interactionMode == SearchShelfInteractionMode.RECALL && key == Key.DirectionRight ->
            SideWindowKeyAction.SELECT_NEXT
        isPrimaryModifierPressed && key == Key.P -> SideWindowKeyAction.SELECT_PREVIOUS
        isPrimaryModifierPressed && key == Key.N -> SideWindowKeyAction.SELECT_NEXT
        else -> null
    }
}

/**
 * Tracks modifiers before the focused search field consumes the event and keeps Ctrl+1..9
 * quick paste available while the user is typing. The previous list-local handler could not
 * observe these keys once type-first focus moved to the search field.
 */
private fun Modifier.handleSideWindowQuickPaste(
    isMacos: Boolean,
    searchResultSize: () -> Int,
    pasteActionsEnabled: () -> Boolean,
    onModifierStateChanged: (ctrlPressed: Boolean, shiftPressed: Boolean) -> Unit,
    onQuickPaste: (index: Int) -> Unit,
): Modifier =
    onPreviewKeyEvent { event ->
        val primaryModifierPressed =
            isPlatformPrimaryModifierPressed(
                isMacos = isMacos,
                isCtrlPressed = event.isCtrlPressed,
                isMetaPressed = event.isMetaPressed,
            )
        onModifierStateChanged(primaryModifierPressed, event.isShiftPressed)

        val index =
            quickPasteIndex(
                eventType = event.type,
                nativeKeyCode = event.key.nativeKeyCode,
                isPrimaryModifierPressed = primaryModifierPressed,
                searchResultSize = searchResultSize(),
                pasteActionsEnabled = pasteActionsEnabled(),
            )
        if (index != null) {
            onQuickPaste(index)
            true
        } else {
            false
        }
    }

/**
 * Handles navigation before the focused search field sees the event. Printable keys deliberately
 * return false and continue into the field, while Up/Down (and Left/Right for the horizontal
 * shelf) always move the current history selection directly.
 */
private fun Modifier.handleSideWindowKeys(
    isMacos: Boolean,
    viewModel: PasteSelectionViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    interactionMode: () -> SearchShelfInteractionMode,
    onHistoryNavigation: () -> Unit,
    pasteActionsEnabled: () -> Boolean,
    onDismiss: suspend () -> Unit,
): Modifier =
    onPreviewKeyEvent { event ->
        when (
            sideWindowKeyAction(
                eventType = event.type,
                key = event.key,
                interactionMode = interactionMode(),
                focusedElement = viewModel.focusedElement.value,
                isPrimaryModifierPressed =
                    isPlatformPrimaryModifierPressed(
                        isMacos = isMacos,
                        isCtrlPressed = event.isCtrlPressed,
                        isMetaPressed = event.isMetaPressed,
                    ),
            )
        ) {
            SideWindowKeyAction.DISMISS -> {
                scope.launch { onDismiss() }
                true
            }
            SideWindowKeyAction.PASTE_SELECTION -> {
                if (pasteActionsEnabled()) {
                    scope.launch { viewModel.toPaste() }
                }
                true
            }
            SideWindowKeyAction.SELECT_PREVIOUS -> {
                onHistoryNavigation()
                viewModel.selectPrev()
                true
            }
            SideWindowKeyAction.SELECT_NEXT -> {
                onHistoryNavigation()
                viewModel.selectNext()
                true
            }
            null -> false
        }
    }

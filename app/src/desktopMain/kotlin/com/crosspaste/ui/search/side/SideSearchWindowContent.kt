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
import com.crosspaste.ui.LocalDesktopAppSizeValueState
import com.crosspaste.ui.LocalSearchWindowInfoState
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
    val appSizeValue = LocalDesktopAppSizeValueState.current
    val searchWindowInfo = LocalSearchWindowInfoState.current
    val scope = rememberCoroutineScope()
    val parentColorScheme = MaterialTheme.colorScheme
    val parentShapes = MaterialTheme.shapes
    val shelfTypography = remember { Typography() }
    var isCtrlPressed by remember { mutableStateOf(false) }
    var isShiftPressed by remember { mutableStateOf(false) }

    LaunchedEffect(searchWindowInfo.show) {
        if (searchWindowInfo.show) {
            isCtrlPressed = false
            isShiftPressed = false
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
                        searchResultSize = { searchViewModel.searchResults.value.size },
                        pasteActionsEnabled = {
                            canPasteSearchResults(
                                searchState = searchViewModel.searchState.value,
                                resultCount = searchViewModel.searchResults.value.size,
                            )
                        },
                        onModifierStateChanged = { ctrlPressed, shiftPressed ->
                            isCtrlPressed = ctrlPressed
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
                        viewModel = viewModel,
                        scope = scope,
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
                SideSearchInputView()
                SidePasteboardContentView(
                    isCtrlPressed = isCtrlPressed,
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
    isCtrlPressed: Boolean,
    searchResultSize: Int,
    pasteActionsEnabled: Boolean = true,
): Int? {
    if (!pasteActionsEnabled || eventType != KeyEventType.KeyDown || !isCtrlPressed) return null
    if (nativeKeyCode !in VK_1..VK_9) return null

    val index = nativeKeyCode - VK_1
    return index.takeIf { it < searchResultSize }
}

internal fun canPasteSearchResults(
    searchState: PasteSearchState,
    resultCount: Int,
): Boolean =
    resultCount > 0 &&
        (searchState == PasteSearchState.READY || searchState == PasteSearchState.LOADING_MORE)

/**
 * Tracks modifiers before the focused search field consumes the event and keeps Ctrl+1..9
 * quick paste available while the user is typing. The previous list-local handler could not
 * observe these keys once type-first focus moved to the search field.
 */
private fun Modifier.handleSideWindowQuickPaste(
    searchResultSize: () -> Int,
    pasteActionsEnabled: () -> Boolean,
    onModifierStateChanged: (ctrlPressed: Boolean, shiftPressed: Boolean) -> Unit,
    onQuickPaste: (index: Int) -> Unit,
): Modifier =
    onPreviewKeyEvent { event ->
        onModifierStateChanged(event.isCtrlPressed, event.isShiftPressed)

        val index =
            quickPasteIndex(
                eventType = event.type,
                nativeKeyCode = event.key.nativeKeyCode,
                isCtrlPressed = event.isCtrlPressed,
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
 * Extracts key event logic.
 * Note: 'onKeyEvent' is used here. If you need to intercept keys before the child
 * TextField consumes them, consider using 'onPreviewKeyEvent' instead.
 */
private fun Modifier.handleSideWindowKeys(
    viewModel: PasteSelectionViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    pasteActionsEnabled: () -> Boolean,
    onDismiss: suspend () -> Unit,
): Modifier =
    onKeyEvent { event ->
        // Only handle KeyDown events
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false

        when (event.key) {
            Key.Escape -> {
                scope.launch { onDismiss() }
                true
            }
            Key.Enter -> {
                if (pasteActionsEnabled()) {
                    scope.launch { viewModel.toPaste() }
                }
                true
            }
            Key.DirectionUp -> {
                viewModel.requestSearchInputFocus()
                true
            }
            Key.DirectionLeft -> {
                viewModel.selectPrev()
                true
            }
            Key.DirectionRight -> {
                viewModel.selectNext()
                true
            }
            Key.N -> {
                if (event.isCtrlPressed) {
                    viewModel.selectNext()
                    true
                } else {
                    false
                }
            }
            Key.P -> {
                if (event.isCtrlPressed) {
                    viewModel.selectPrev()
                    true
                } else {
                    false
                }
            }
            else -> false
        }
    }

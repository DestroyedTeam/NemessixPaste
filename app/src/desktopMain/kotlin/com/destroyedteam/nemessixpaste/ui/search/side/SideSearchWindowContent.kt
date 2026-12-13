package com.destroyedteam.nemessixpaste.ui.search.side

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isMetaPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.WindowTrigger
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.ui.LocalDesktopAppSizeValueState
import com.destroyedteam.nemessixpaste.ui.LocalSearchWindowInfoState
import com.destroyedteam.nemessixpaste.ui.isEnterOrNumpadEnterKey
import com.destroyedteam.nemessixpaste.ui.model.FocusedElement
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchState
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.PasteSelectionViewModel
import com.destroyedteam.nemessixpaste.ui.model.RequestPasteListFocus
import com.destroyedteam.nemessixpaste.ui.paste.side.SidePasteboardContentView
import com.destroyedteam.nemessixpaste.ui.paste.side.selectedFocusPasteId
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.SearchShelfShapes
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import java.awt.event.KeyEvent.VK_1
import java.awt.event.KeyEvent.VK_9
import java.util.concurrent.atomic.AtomicLong

internal val LocalShelfRuntimeTarget = staticCompositionLocalOf { "linux-generic" }

internal fun shelfRuntimeTag(
    semantic: String,
    target: String,
): String = "nemessix.shelf.$semantic.$target"

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun SideSearchWindowContent(
    sessionState: SearchShelfSessionState,
    openSessionId: Long,
    onDismiss: suspend () -> Unit,
    onHistoryNavigation: (SearchNavigationDirection) -> Unit,
) {
    val viewModel = koinInject<PasteSelectionViewModel>()
    val searchViewModel = koinInject<PasteSearchViewModel>()
    val platform = koinInject<Platform>()
    val isMacos = remember { platform.isMacos() }
    val runtimeTarget =
        remember {
            when {
                platform.isMacos() -> "macos"
                platform.isWindows() -> "windows"
                else -> "linux-generic"
            }
        }
    val appSizeValue = LocalDesktopAppSizeValueState.current
    val searchWindowInfo = LocalSearchWindowInfoState.current
    val scope = rememberCoroutineScope()
    val parentColorScheme = MaterialTheme.colorScheme
    val parentShapes = MaterialTheme.shapes
    val shelfTypography = remember { Typography() }
    var isPrimaryModifierPressed by remember { mutableStateOf(false) }
    var isShiftPressed by remember { mutableStateOf(false) }
    val windowInfo = LocalWindowInfo.current
    val recallFocusRequester = remember { FocusRequester() }
    val focusedElement by viewModel.focusedElement.collectAsState()

    LaunchedEffect(openSessionId) {
        viewModel.uiEvent.collect { event ->
            if (event == RequestPasteListFocus) {
                sessionState.recall(openSessionId)
                val visibleKeys =
                    viewModel.searchListState
                        ?.layoutInfo
                        ?.visibleItemsInfo
                        ?.map { it.key }
                        ?.toSet()
                        .orEmpty()
                if (
                    shouldFocusRecallContainerFallback(
                        searchResults = searchViewModel.searchResults.value,
                        selectedIndexes = viewModel.selectedIndexes.value,
                        visibleItemKeys = visibleKeys,
                    )
                ) {
                    recallFocusRequester.requestFocus()
                }
            }
        }
    }

    // A hidden Window pauses its content. The non-replaying UI event may have
    // arrived before this collector resumed, or before the Windows peer became
    // keyboard-focused. Reconcile from current state after a visible frame, not
    // from another fixed delay. Do not reclaim search, a command or an editor.
    LaunchedEffect(openSessionId, windowInfo.isWindowFocused, focusedElement) {
        if (platform.isWindows()) {
            withFrameNanos { }
            if (
                shouldRestoreWindowsRecallContentFocus(
                    isCurrentSession = sessionState.isCurrent(openSessionId),
                    isWindowFocused = windowInfo.isWindowFocused,
                    interactionMode = sessionState.interactionMode.value,
                    focusedElement = viewModel.focusedElement.value,
                )
            ) {
                viewModel.requestPasteListFocus()
            }
        }
    }

    LaunchedEffect(openSessionId, windowInfo.isWindowFocused) {
        isPrimaryModifierPressed = false
        isShiftPressed = false
    }

    val syncPointerModifiers: (androidx.compose.ui.input.pointer.PointerEvent) -> Unit = { event ->
        isPrimaryModifierPressed =
            isPlatformPrimaryModifierPressed(
                isMacos = isMacos,
                isCtrlPressed = event.keyboardModifiers.isCtrlPressed,
                isMetaPressed = event.keyboardModifiers.isMetaPressed,
            )
        isShiftPressed = event.keyboardModifiers.isShiftPressed
    }

    // Keep the recall shelf on the platform UI font. The user-selectable app font
    // remains available elsewhere, but a display/code font must not reshape every
    // command, filter and title in this compact keyboard-first surface.
    MaterialTheme(
        colorScheme = parentColorScheme,
        typography = shelfTypography,
        shapes = parentShapes,
    ) {
        val isWindows = runtimeTarget == "windows"
        val isHighContrast = LocalSystemContrast.current != null
        val windowShape = remember(runtimeTarget) { SearchShelfShapes.windowForTarget(runtimeTarget) }
        val windowsChromeShape =
            remember {
                RoundedCornerShape(SearchShelfShapes.windowCornerRadius("windows"))
            }
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    // Windows uses an opaque window clipped natively by DWM (DWMWCP_ROUND = 8dp);
                    // painting full-bleed avoids exposing unclipped AWT corner pixels, while DWM
                    // supplies the native 1px border in Light/Dark and Compose adds a matching 8dp
                    // border in Windows High Contrast mode.
                    .then(if (isWindows) Modifier else Modifier.clip(windowShape))
                    // macOS owns the single structural material layer in AppKit. Keeping the
                    // Compose foundation transparent lets that material (or its opaque Reduce
                    // Transparency fallback) remain visible without stacking a second blur.
                    .background(if (isMacos) Color.Transparent else AppUIColors.searchShelfBackground)
                    .then(
                        when {
                            isMacos -> Modifier
                            isWindows && isHighContrast ->
                                Modifier.border(1.dp, AppUIColors.searchDivider, windowsChromeShape)
                            isWindows -> Modifier
                            else -> Modifier.border(1.dp, AppUIColors.searchDivider, windowShape)
                        },
                    ).testTag(shelfRuntimeTag("surface", runtimeTarget))
                    .onPointerEvent(PointerEventType.Enter, PointerEventPass.Initial) { syncPointerModifiers(it) }
                    .onPointerEvent(PointerEventType.Move, PointerEventPass.Initial) { syncPointerModifiers(it) }
                    .onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) { syncPointerModifiers(it) }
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
                                    val pasteAction = viewModel.createPasteAction(pasteData)
                                    scope.launch { pasteAction() }
                                }
                            }
                        },
                    ).handleSideWindowKeys(
                        isMacos = isMacos,
                        isWindowFocused = { windowInfo.isWindowFocused },
                        viewModel = viewModel,
                        scope = scope,
                        interactionMode = { sessionState.interactionMode.value },
                        onSearchInputIntent = {
                            sessionState.arm(openSessionId)
                        },
                        onHistoryNavigation = onHistoryNavigation,
                        pasteActionsEnabled = {
                            canPasteSearchResults(
                                searchState = searchViewModel.searchState.value,
                                resultCount = searchViewModel.searchResults.value.size,
                            )
                        },
                        onDismiss = onDismiss,
                    ).focusRequester(recallFocusRequester)
                    .focusable(),
        ) {
            CompositionLocalProvider(LocalShelfRuntimeTarget provides runtimeTarget) {
                Column(modifier = Modifier.fillMaxSize()) {
                    SideSearchInputView(
                        isSearchInteractionMode =
                            sessionState.interactionMode.value == SearchShelfInteractionMode.SEARCH_INPUT,
                        isPreview = searchWindowInfo.trigger == WindowTrigger.PREVIEW,
                        onSearchInputPointerIntent = {
                            viewModel.setFocusedElement(FocusedElement.SEARCH_INPUT)
                            sessionState.arm(openSessionId)
                        },
                        onSearchInputChanged = { input ->
                            // BasicTextField can receive a trailing IME edit from the global shortcut
                            // after focus moves here. Without an in-window text KeyDown, keep recall
                            // mode and leave the query untouched.
                            if (
                                sessionState.shouldAcceptInputChange(
                                    expectedSessionId = openSessionId,
                                    isWindowFocused = windowInfo.isWindowFocused,
                                    focusedElement = viewModel.focusedElement.value,
                                )
                            ) {
                                searchViewModel.updateInputSearch(input)
                            }
                        },
                        onDismiss = onDismiss,
                    )
                    SidePasteboardContentView(
                        isCtrlPressed = isPrimaryModifierPressed,
                        isShiftPressed = isShiftPressed,
                        onFallbackContainerFocus = {
                            recallFocusRequester.requestFocus()
                        },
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
    FOCUS_SEARCH,
    PASTE_SELECTION,
    SELECT_PREVIOUS,
    SELECT_NEXT,
}

internal enum class SearchShelfInteractionMode {
    RECALL,
    SEARCH_INPUT,
}

internal fun shouldRestoreWindowsRecallContentFocus(
    isCurrentSession: Boolean,
    isWindowFocused: Boolean,
    interactionMode: SearchShelfInteractionMode,
    focusedElement: FocusedElement,
): Boolean =
    isCurrentSession &&
        isWindowFocused &&
        interactionMode == SearchShelfInteractionMode.RECALL &&
        focusedElement == FocusedElement.PASTE_LIST

/**
 * Only yank focus to the outer shelf container when the list is empty or the active selected card
 * is not currently composed/visible. When the selected card is already mounted and visible,
 * [SidePasteboardContentView] focuses that card directly without ping-ponging through the outer Box.
 */
internal fun shouldFocusRecallContainerFallback(
    searchResults: List<PasteData>,
    selectedIndexes: List<Int>,
    visibleItemKeys: Set<Any>,
): Boolean {
    if (searchResults.isEmpty()) return true
    val selectedId = selectedFocusPasteId(searchResults, selectedIndexes) ?: return true
    return selectedId !in visibleItemKeys
}

internal enum class SearchNavigationDirection {
    PREVIOUS,
    NEXT,
}

/** Session-bound input gate owned by SearchWindow, outside the pausable native window content. */
internal class SearchShelfSessionState {
    private val nextSessionId = AtomicLong(0)
    private val currentSessionId = AtomicLong(0)
    private val armedSessionId = AtomicLong(0)

    val interactionMode: MutableState<SearchShelfInteractionMode> =
        mutableStateOf(SearchShelfInteractionMode.RECALL)

    /** Allocate a candidate without mutating the active session during speculative composition. */
    fun reserveSession(interactive: Boolean): Long = if (interactive) nextSessionId.incrementAndGet() else 0L

    /** Commit only from Compose SideEffect, after the composition that owns this id succeeds. */
    fun commitSession(sessionId: Long) {
        if (currentSessionId.getAndSet(sessionId) == sessionId) return
        armedSessionId.set(0L)
        interactionMode.value = SearchShelfInteractionMode.RECALL
    }

    fun isCurrent(expectedSessionId: Long): Boolean =
        expectedSessionId > 0 && currentSessionId.get() == expectedSessionId

    fun currentSessionId(): Long = currentSessionId.get()

    fun arm(expectedSessionId: Long): Boolean {
        if (!isCurrent(expectedSessionId)) return false
        armedSessionId.set(expectedSessionId)
        interactionMode.value = SearchShelfInteractionMode.SEARCH_INPUT
        return true
    }

    fun recall(expectedSessionId: Long) {
        if (!isCurrent(expectedSessionId)) return
        armedSessionId.set(0L)
        interactionMode.value = SearchShelfInteractionMode.RECALL
    }

    fun shouldAcceptInputChange(
        expectedSessionId: Long,
        isWindowFocused: Boolean,
        focusedElement: FocusedElement,
    ): Boolean =
        shouldAcceptSearchInputChange(
            expectedSessionId = expectedSessionId,
            currentSessionId = currentSessionId.get(),
            armedSessionId = armedSessionId.get(),
            interactionMode = interactionMode.value,
            isWindowFocused = isWindowFocused,
            focusedElement = focusedElement,
        )
}

internal fun isPlainPasteShortcut(
    isMacos: Boolean,
    key: Key,
    isCtrlPressed: Boolean,
    isMetaPressed: Boolean,
    isShiftPressed: Boolean,
    isAltPressed: Boolean,
): Boolean {
    if (key != Key.V || isShiftPressed || isAltPressed) return false
    return if (isMacos) {
        isMetaPressed && !isCtrlPressed
    } else {
        isCtrlPressed && !isMetaPressed
    }
}

/**
 * Arms search only for an unmodified key-down that originates after this window owns focus.
 *
 * Shift is intentionally allowed for uppercase input. Ctrl/Command chords are not text intent:
 * in particular, the global shortcut that opened the shelf must not arm a trailing IME edit.
 * Standalone modifier presses are ignored, while dead keys and editing keys remain valid so IME
 * and composed input do not depend on a printable UTF-16 code point being available yet.
 */
internal fun shouldStartSearchInput(
    eventType: KeyEventType,
    key: Key,
    isMacos: Boolean,
    isCtrlPressed: Boolean,
    isMetaPressed: Boolean,
    isShiftPressed: Boolean,
    isAltPressed: Boolean,
    isWindowFocused: Boolean,
    focusedElement: FocusedElement,
): Boolean {
    val hasNoCommandModifier = !isCtrlPressed && !isMetaPressed
    val isPlainPaste =
        isPlainPasteShortcut(
            isMacos = isMacos,
            key = key,
            isCtrlPressed = isCtrlPressed,
            isMetaPressed = isMetaPressed,
            isShiftPressed = isShiftPressed,
            isAltPressed = isAltPressed,
        )
    return eventType == KeyEventType.KeyDown &&
        isWindowFocused &&
        focusedElement == FocusedElement.SEARCH_INPUT &&
        (hasNoCommandModifier || isPlainPaste) &&
        key != Key.ShiftLeft &&
        key != Key.ShiftRight &&
        key != Key.CtrlLeft &&
        key != Key.CtrlRight &&
        key != Key.MetaLeft &&
        key != Key.MetaRight &&
        key != Key.AltLeft &&
        key != Key.AltRight
}

internal fun shouldAcceptSearchInputChange(
    expectedSessionId: Long,
    currentSessionId: Long,
    armedSessionId: Long,
    interactionMode: SearchShelfInteractionMode,
    isWindowFocused: Boolean,
    focusedElement: FocusedElement,
): Boolean =
    expectedSessionId > 0 &&
        expectedSessionId == currentSessionId &&
        expectedSessionId == armedSessionId &&
        interactionMode == SearchShelfInteractionMode.SEARCH_INPUT &&
        isWindowFocused &&
        focusedElement == FocusedElement.SEARCH_INPUT

/**
 * Resolves the shelf's keyboard-first commands without consuming ordinary text input.
 *
 * Recall owns real Compose focus. Command/Ctrl+F or a pointer click explicitly enters the
 * search field, where native text/IME editing remains intact. The first arrow moves selection.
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
        isPrimaryModifierPressed && key == Key.F -> SideWindowKeyAction.FOCUS_SEARCH
        key == Key.Escape -> SideWindowKeyAction.DISMISS
        isEnterOrNumpadEnterKey(key) -> SideWindowKeyAction.PASTE_SELECTION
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
internal fun isPlatformPrimaryModifierKey(
    isMacos: Boolean,
    key: Key,
): Boolean =
    if (isMacos) {
        key == Key.MetaLeft || key == Key.MetaRight
    } else {
        key == Key.CtrlLeft || key == Key.CtrlRight
    }

internal fun resolveShelfModifierState(
    isMacos: Boolean,
    eventType: KeyEventType,
    key: Key,
    isCtrlPressed: Boolean,
    isMetaPressed: Boolean,
    isShiftPressed: Boolean,
): Pair<Boolean, Boolean> {
    val primaryPressed =
        if (eventType == KeyEventType.KeyUp && isPlatformPrimaryModifierKey(isMacos, key)) {
            false
        } else {
            isPlatformPrimaryModifierPressed(
                isMacos = isMacos,
                isCtrlPressed = isCtrlPressed,
                isMetaPressed = isMetaPressed,
            )
        }
    val shiftPressed =
        if (eventType == KeyEventType.KeyUp && (key == Key.ShiftLeft || key == Key.ShiftRight)) {
            false
        } else {
            isShiftPressed
        }
    return primaryPressed to shiftPressed
}

private fun Modifier.handleSideWindowQuickPaste(
    isMacos: Boolean,
    searchResultSize: () -> Int,
    pasteActionsEnabled: () -> Boolean,
    onModifierStateChanged: (ctrlPressed: Boolean, shiftPressed: Boolean) -> Unit,
    onQuickPaste: (index: Int) -> Unit,
): Modifier =
    onPreviewKeyEvent { event ->
        val (primaryModifierPressed, shiftPressed) =
            resolveShelfModifierState(
                isMacos = isMacos,
                eventType = event.type,
                key = event.key,
                isCtrlPressed = event.isCtrlPressed,
                isMetaPressed = event.isMetaPressed,
                isShiftPressed = event.isShiftPressed,
            )
        onModifierStateChanged(primaryModifierPressed, shiftPressed)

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
    isWindowFocused: () -> Boolean,
    viewModel: PasteSelectionViewModel,
    scope: kotlinx.coroutines.CoroutineScope,
    interactionMode: () -> SearchShelfInteractionMode,
    onSearchInputIntent: () -> Unit,
    onHistoryNavigation: (SearchNavigationDirection) -> Unit,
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
            SideWindowKeyAction.FOCUS_SEARCH -> {
                onSearchInputIntent()
                viewModel.requestSearchInputFocus()
                true
            }
            SideWindowKeyAction.PASTE_SELECTION -> {
                if (pasteActionsEnabled()) {
                    val pasteAction = viewModel.createPasteAction()
                    scope.launch { pasteAction() }
                }
                true
            }
            SideWindowKeyAction.SELECT_PREVIOUS -> {
                onHistoryNavigation(SearchNavigationDirection.PREVIOUS)
                true
            }
            SideWindowKeyAction.SELECT_NEXT -> {
                onHistoryNavigation(SearchNavigationDirection.NEXT)
                true
            }
            null -> {
                if (
                    shouldStartSearchInput(
                        eventType = event.type,
                        key = event.key,
                        isMacos = isMacos,
                        isCtrlPressed = event.isCtrlPressed,
                        isMetaPressed = event.isMetaPressed,
                        isShiftPressed = event.isShiftPressed,
                        isAltPressed = event.isAltPressed,
                        isWindowFocused = isWindowFocused(),
                        focusedElement = viewModel.focusedElement.value,
                    )
                ) {
                    // Do not consume the event: the focused BasicTextField and active IME must
                    // still receive the very first intentional character.
                    onSearchInputIntent()
                }
                false
            }
        }
    }

package com.destroyedteam.nemessixpaste.ui.paste.inspector

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Content_paste
import com.composables.icons.materialsymbols.rounded.Link
import com.composables.icons.materialsymbols.rounded.Save
import com.composables.icons.materialsymbols.rounded.Settings
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.core.nativecore.BigBangToken
import com.destroyedteam.nemessixpaste.core.nativecore.EntityKind
import com.destroyedteam.nemessixpaste.core.nativecore.RejoinMode
import com.destroyedteam.nemessixpaste.core.nativecore.TokenGranularity
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.DesktopPasteMenuService
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.isEnterOrNumpadEnterKey
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import org.koin.compose.koinInject

private val BigBangEaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

/**
 * Shared state for secondary Big Bang tokenization controls tucked into the compact header `⚙`
 * options popover (keeping the primary workspace serene and clutter-free).
 */
@Stable
class BigBangOptionsState(
    initialGranularity: TokenGranularity = TokenGranularity.WORD,
    initialSubSplitIdentifiers: Boolean = false,
    initialHidePunctuation: Boolean = false,
    initialRejoinMode: RejoinMode = RejoinMode.SMART,
) {
    var granularity by mutableStateOf(initialGranularity)
    var subSplitIdentifiers by mutableStateOf(initialSubSplitIdentifiers)
    var hidePunctuation by mutableStateOf(initialHidePunctuation)
    var rejoinMode by mutableStateOf(initialRejoinMode)

    fun cycleRejoinMode() {
        rejoinMode =
            when (rejoinMode) {
                RejoinMode.SMART -> RejoinMode.SPACE
                RejoinMode.SPACE -> RejoinMode.NEWLINE
                RejoinMode.NEWLINE -> RejoinMode.RAW
                RejoinMode.RAW -> RejoinMode.SMART
            }
    }
}

/**
 * Compact Apple-inspired popover menu housing the 4 secondary Big Bang power toggles so the main
 * inspector stays at 3 calm visual strata instead of 6 noisy pill rows.
 */
@Composable
fun BigBangOptionsMenu(
    expanded: Boolean,
    state: BigBangOptionsState,
    copywriter: GlobalCopywriter,
    onDismiss: () -> Unit,
) {
    val isDark = LocalThemeState.current.isCurrentThemeDark
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier =
            Modifier
                .width(236.dp)
                .background(AppUIColors.searchCardBackground),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Granularity segmented pair (Word / Char)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = copywriter.getText("split_words"),
                    fontSize = 12.sp,
                    color = AppUIColors.searchOnSurface,
                    fontWeight = FontWeight.Medium,
                )
                Box(
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(AppUIColors.searchFieldBackground)
                            .padding(2.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        MiniOptionSegment(
                            label = copywriter.getText("big_bang_word_mode"),
                            selected = state.granularity == TokenGranularity.WORD,
                            isDark = isDark,
                            testTag = "bigbang_mode_word",
                            onClick = { state.granularity = TokenGranularity.WORD },
                        )
                        MiniOptionSegment(
                            label = copywriter.getText("big_bang_char_mode"),
                            selected = state.granularity == TokenGranularity.CHAR,
                            isDark = isDark,
                            testTag = "bigbang_mode_char",
                            onClick = { state.granularity = TokenGranularity.CHAR },
                        )
                    }
                }
            }

            OptionToggleRow(
                label = copywriter.getText("big_bang_split_ids"),
                checked = state.subSplitIdentifiers,
                testTag = "bigbang_split_ids",
                onToggle = { state.subSplitIdentifiers = !state.subSplitIdentifiers },
            )

            OptionToggleRow(
                label = copywriter.getText("big_bang_hide_punct"),
                checked = state.hidePunctuation,
                testTag = "bigbang_hide_punct",
                onToggle = { state.hidePunctuation = !state.hidePunctuation },
            )

            HorizontalDivider(color = AppUIColors.searchDivider)

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("bigbang_rejoin_mode")
                        .clip(RoundedCornerShape(7.dp))
                        .clickable { state.cycleRejoinMode() }
                        .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = copywriter.getText("big_bang_join"),
                    fontSize = 12.sp,
                    color = AppUIColors.searchOnSurface,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "${rejoinModeLabel(state.rejoinMode, copywriter)} ▾",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = AppUIColors.searchPrimary,
                )
            }
        }
    }
}

@Composable
private fun MiniOptionSegment(
    label: String,
    selected: Boolean,
    isDark: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val bg =
        if (selected) {
            if (isDark) Color(0xFF363C4B) else AppUIColors.searchCardBackground
        } else {
            Color.Transparent
        }
    Box(
        modifier =
            Modifier
                .testTag(testTag)
                .clip(RoundedCornerShape(6.dp))
                .background(bg)
                .clickable(onClick = onClick)
                .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(
            text = label,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) AppUIColors.searchOnSurface else AppUIColors.searchSecondary,
        )
    }
}

@Composable
private fun OptionToggleRow(
    label: String,
    checked: Boolean,
    testTag: String,
    onToggle: () -> Unit,
) {
    val trackColor by animateColorAsState(
        targetValue = if (checked) AppUIColors.searchPrimary else AppUIColors.searchFieldBackground,
        animationSpec = tween(durationMillis = 120),
    )
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(testTag)
                .clip(RoundedCornerShape(7.dp))
                .clickable(onClick = onToggle)
                .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = AppUIColors.searchOnSurface,
            fontWeight = FontWeight.Medium,
        )
        Box(
            modifier =
                Modifier
                    .width(30.dp)
                    .height(17.dp)
                    .clip(CircleShape)
                    .background(trackColor)
                    .padding(2.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(13.dp)
                        .clip(CircleShape)
                        .background(Color.White),
            )
        }
    }
}

/**
 * Paste target chosen by a Big Bang footer action.
 *
 * [OriginalItem] means the whole card should be pasted through `quickPasteFromSearchWindow`, which
 * preserves the full rich/original representations. [PlainText] carries the text to paste through
 * `quickPastePlainText`.
 */
internal sealed interface BigBangPasteTarget {
    data object OriginalItem : BigBangPasteTarget

    data class PlainText(
        val text: String,
    ) : BigBangPasteTarget
}

/**
 * Resolves what a footer Paste press should paste.
 *
 * With zero chips selected and no overridden Big Bang text, `activeText` is the untouched source
 * text, so pasting the original item is both richer and semantically what the user asked for. Any
 * selection or override must paste exactly the text shown in the preview.
 */
internal fun resolveBigBangPasteTarget(
    activeText: String,
    hasSelection: Boolean,
    hasOverriddenText: Boolean,
    hasOriginalItem: Boolean,
): BigBangPasteTarget =
    if (!hasSelection && !hasOverriddenText && hasOriginalItem && activeText.isNotEmpty()) {
        BigBangPasteTarget.OriginalItem
    } else {
        BigBangPasteTarget.PlainText(activeText)
    }

@Composable
fun BigBangContentView(
    sourceText: String,
    optionsState: BigBangOptionsState = remember(sourceText) { BigBangOptionsState() },
    showInlineOptionsButton: Boolean = false,
    fromSearchWindow: Boolean = true,
    pasteData: PasteData? = null,
    hasOverriddenText: Boolean = false,
    requestInitialFocus: Boolean = true,
    focusRequestTrigger: Int = 0,
    onUserInteract: () -> Unit = {},
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val menuService = koinInject<DesktopPasteMenuService>()
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val inspectorCache = koinInject<InspectorAnalysisCache>()
    val platform = koinInject<Platform>()

    BigBangPanel(
        sourceText = sourceText,
        copywriter = copywriter,
        optionsState = optionsState,
        showInlineOptionsButton = showInlineOptionsButton,
        isMac = platform.isMacos(),
        tokenCache = inspectorCache.tokenCache,
        requestInitialFocus = requestInitialFocus,
        focusRequestTrigger = focusRequestTrigger,
        onUserInteract = onUserInteract,
        onPaste = {},
        onPasteWithSelectionState = { text, hasSelection ->
            // Invoke the paste BEFORE hiding the bubble. The search paste action asynchronously
            // claims its captured focus target, and ordering is load-bearing:
            //  * hide first -> `isBubbleWindowVisible()` turns false, and SearchWindow's windowLostFocus
            //    handler retires the captured search target before the paste can claim it (0-selection
            //    Enter silently pasting nothing);
            //  * hide first -> BubbleWindow's own windowLostFocus handler may cancel or reorder the
            //    bubble paste.
            // `pasteFromSearchSession` already hides the search window and the Bubble atomically
            // after freezing and claiming the focus generation.
            val target =
                resolveBigBangPasteTarget(
                    activeText = text,
                    hasSelection = hasSelection,
                    // An override replaces the source text with extracted/edited content, so pasting
                    // the original item would paste something the user is no longer looking at.
                    hasOverriddenText = hasOverriddenText,
                    hasOriginalItem = pasteData != null,
                )
            when (target) {
                is BigBangPasteTarget.OriginalItem -> {
                    val original = pasteData
                    if (original != null) {
                        if (fromSearchWindow) {
                            menuService.quickPasteFromSearchWindow(original)
                        } else {
                            menuService.quickPasteFromMainWindow(original)
                        }
                    } else {
                        menuService.quickPastePlainText(text, fromSearchWindow = fromSearchWindow)
                    }
                }
                is BigBangPasteTarget.PlainText -> {
                    menuService.quickPastePlainText(target.text, fromSearchWindow = fromSearchWindow)
                }
            }
            if (!fromSearchWindow) {
                // Main-window Big Bang owns no search focus transaction; dismissal stays local.
                appWindowManager.hideBubbleWindow()
            }
        },
        onCopy = { text ->
            menuService.copyPlainText(text)
        },
        onSaveAsClip = { text ->
            menuService.savePlainTextAsNewClip(text)
        },
        onOpenUrl = { url ->
            menuService.openUrlExternally(url)
        },
        onClose = {
            appWindowManager.hideBubbleWindow()
        },
    )
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalComposeUiApi::class)
@Composable
fun BigBangPanel(
    sourceText: String,
    copywriter: GlobalCopywriter,
    optionsState: BigBangOptionsState = remember(sourceText) { BigBangOptionsState() },
    showInlineOptionsButton: Boolean = true,
    isMac: Boolean = false,
    tokenCache: BigBangTokenCache = InspectorAnalysisCache.sharedFallbackTokenCache,
    onPaste: (String) -> Unit,
    onCopy: (String) -> Unit,
    onSaveAsClip: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onClose: () -> Unit,
    onPasteWithSelectionState: ((text: String, hasSelection: Boolean) -> Unit)? = null,
    requestInitialFocus: Boolean = true,
    focusRequestTrigger: Int = 0,
    onUserInteract: () -> Unit = {},
) {
    val isDark = LocalThemeState.current.isCurrentThemeDark
    val reducedMotion = LocalSearchShelfReducedMotion.current
    val panelFocusRequester = remember { FocusRequester() }
    val latestOnUserInteract by rememberUpdatedState(onUserInteract)
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(requestInitialFocus, windowFocused) {
        if (requestInitialFocus || windowFocused) {
            runCatching { panelFocusRequester.requestFocus() }
        }
    }
    LaunchedEffect(focusRequestTrigger) {
        if (focusRequestTrigger > 0) {
            runCatching { panelFocusRequester.requestFocus() }
        }
    }
    val granularity = optionsState.granularity
    val subSplitIdentifiers = optionsState.subSplitIdentifiers
    val hidePunctuation = optionsState.hidePunctuation
    val rejoinMode = optionsState.rejoinMode

    var selectedIndices by remember(sourceText) { mutableStateOf(emptySet<Int>()) }
    var lastAnchorIndex by remember(sourceText) { mutableStateOf<Int?>(null) }
    var shiftHeld by remember { mutableStateOf(false) }
    var inlineOptionsExpanded by remember { mutableStateOf(false) }

    var charLimit by remember(sourceText, granularity) {
        mutableStateOf(BigBangTokenCache.defaultCharLimit(granularity))
    }
    var tokenizedSnapshot by remember(sourceText, granularity, subSplitIdentifiers, tokenCache) {
        mutableStateOf(
            tokenCache.peek(
                sourceText = sourceText,
                granularity = granularity,
                subSplitIdentifiers = subSplitIdentifiers,
                maxChars = BigBangTokenCache.defaultCharLimit(granularity),
            ),
        )
    }
    var loadedCharLimit by remember(sourceText, granularity, subSplitIdentifiers, tokenCache) {
        mutableStateOf(if (tokenizedSnapshot != null) BigBangTokenCache.defaultCharLimit(granularity) else -1)
    }
    var isTokenizing by remember(sourceText, granularity, subSplitIdentifiers, tokenCache) {
        mutableStateOf(tokenizedSnapshot == null && sourceText.isNotEmpty())
    }
    var isLoadingMore by remember(sourceText, granularity, subSplitIdentifiers, tokenCache) {
        mutableStateOf(false)
    }

    LaunchedEffect(sourceText, granularity, subSplitIdentifiers, charLimit, tokenCache) {
        if (sourceText.isEmpty()) {
            tokenizedSnapshot = tokenCache.peek("", granularity, subSplitIdentifiers, charLimit)
            loadedCharLimit = charLimit
            isTokenizing = false
            isLoadingMore = false
            return@LaunchedEffect
        }
        if (tokenizedSnapshot != null && loadedCharLimit == charLimit) {
            isTokenizing = false
            isLoadingMore = false
            return@LaunchedEffect
        }
        val hadPrevious = tokenizedSnapshot != null
        isTokenizing = !hadPrevious
        isLoadingMore = hadPrevious
        tokenizedSnapshot =
            tokenCache.getOrTokenize(
                sourceText = sourceText,
                granularity = granularity,
                subSplitIdentifiers = subSplitIdentifiers,
                maxChars = charLimit,
            )
        loadedCharLimit = charLimit
        isTokenizing = false
        isLoadingMore = false
    }

    // Reset selection cleanly when tokenization parameters change
    LaunchedEffect(granularity, subSplitIdentifiers) {
        selectedIndices = emptySet()
        lastAnchorIndex = null
    }

    val tokens = tokenizedSnapshot?.tokens.orEmpty()
    val analyzedText = tokenizedSnapshot?.analyzedText.orEmpty()

    val visibleTokens =
        remember(tokens, hidePunctuation) {
            if (hidePunctuation) {
                tokens.filter { !it.isPunctuation }
            } else {
                tokens
            }
        }

    val entityGroups =
        if (hidePunctuation) {
            tokenizedSnapshot?.entityGroupsNoPunct.orEmpty()
        } else {
            tokenizedSnapshot?.entityGroups.orEmpty()
        }

    val joinedText =
        remember(analyzedText, tokens, selectedIndices, rejoinMode) {
            if (selectedIndices.isEmpty()) {
                ""
            } else {
                BigBangRejoiner.rejoin(analyzedText, tokens, selectedIndices, rejoinMode)
            }
        }

    // Keyboard Copy/Enter must match the footer buttons: with zero chips selected they act on the
    // full source text instead of no-oping because `joinedText` is empty.
    val activeText = joinedText.ifEmpty { sourceText }
    val hasSelection = selectedIndices.isNotEmpty()
    val invokePaste: () -> Unit = {
        if (activeText.isNotEmpty()) {
            val withSelection = onPasteWithSelectionState
            if (withSelection != null) {
                withSelection(activeText, hasSelection)
            } else {
                onPaste(activeText)
            }
        }
    }

    val isJoinedUrl =
        remember(joinedText) {
            val trimmed = joinedText.trim()
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
        }

    // Non-snapshot map of mounted chip LayoutCoordinates avoids recomposition churn on layout
    // and computes exact viewport-relative bounds lazily during hit testing (zero stale row offsets).
    val chipCoords = remember(visibleTokens) { HashMap<Int, LayoutCoordinates>() }
    var canvasCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var dragStartIndex by remember { mutableStateOf<Int?>(null) }
    var dragSelectMode by remember { mutableStateOf(true) }
    var dragBaseSelection by remember { mutableStateOf(emptySet<Int>()) }

    fun findTokenAt(offset: Offset): Int? {
        val parent = canvasCoords ?: return null
        if (!parent.isAttached) return null
        for ((idx, coords) in chipCoords) {
            if (coords.isAttached) {
                val rect = parent.localBoundingBoxOf(coords, clipBounds = false)
                if (rect.contains(offset)) return idx
            }
        }
        return null
    }

    fun rangeIndicesIn(
        lo: Int,
        hi: Int,
    ): Set<Int> {
        val result = HashSet<Int>((hi - lo + 1).coerceAtLeast(1))
        for (tok in visibleTokens) {
            if (tok.index > hi) break
            if (tok.index >= lo) {
                result.add(tok.index)
            }
        }
        return result
    }

    fun applySwipeRange(
        startIdx: Int,
        endIdx: Int,
    ) {
        val lo = minOf(startIdx, endIdx)
        val hi = maxOf(startIdx, endIdx)
        val rangeIndices = rangeIndicesIn(lo, hi)
        selectedIndices =
            if (dragSelectMode) {
                dragBaseSelection + rangeIndices
            } else {
                dragBaseSelection - rangeIndices
            }
    }

    fun onChipClick(
        tokenIndex: Int,
        isShift: Boolean,
    ) {
        val anchor = lastAnchorIndex
        if (isShift && anchor != null) {
            val lo = minOf(anchor, tokenIndex)
            val hi = maxOf(anchor, tokenIndex)
            selectedIndices = selectedIndices + rangeIndicesIn(lo, hi)
        } else {
            selectedIndices =
                if (tokenIndex in selectedIndices) {
                    selectedIndices - tokenIndex
                } else {
                    selectedIndices + tokenIndex
                }
            lastAnchorIndex = tokenIndex
        }
    }

    val canvasSurfaceColor =
        if (isDark) {
            Color(0xFF1A1D24).copy(alpha = 0.78f)
        } else {
            Color(0xFFF3F6FB)
        }

    val interactionFocusModifier =
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press) {
                        latestOnUserInteract()
                        runCatching { panelFocusRequester.requestFocus() }
                    }
                }
            }
        }

    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .then(interactionFocusModifier)
                .focusRequester(panelFocusRequester)
                .focusable()
                .onPreviewKeyEvent { event ->
                    shiftHeld = event.isShiftPressed
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val mod = if (isMac) event.isMetaPressed else event.isCtrlPressed
                    when {
                        event.key == Key.Escape -> {
                            onClose()
                            true
                        }
                        mod && event.key == Key.A -> {
                            selectedIndices = visibleTokens.map { it.index }.toSet()
                            true
                        }
                        mod && event.key == Key.C && activeText.isNotEmpty() -> {
                            onCopy(activeText)
                            true
                        }
                        isEnterOrNumpadEnterKey(event.key) && activeText.isNotEmpty() -> {
                            invokePaste()
                            true
                        }
                        else -> false
                    }
                },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Zone 2: Borderless Airy Token Canvas (subtle tonal well, zero nested hard frames)
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(canvasSurfaceColor)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            // Conditional compact 1-line inline entity micro-strip (ONLY when entities exist)
            if (entityGroups.isNotEmpty() || showInlineOptionsButton) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier =
                            Modifier
                                .weight(1f)
                                .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        entityGroups.forEach { (kind, indices) ->
                            val allSelected = indices.all { it in selectedIndices }
                            EntityMicroChip(
                                label =
                                    if (indices.size == 1 && kind == EntityKind.OTP_CODE) {
                                        val firstIdx = indices.first()
                                        val codeText =
                                            tokens
                                                .getOrNull(firstIdx)
                                                ?.takeIf { it.index == firstIdx }
                                                ?.text
                                                ?: visibleTokens.firstOrNull { it.index == firstIdx }?.text
                                        if (!codeText.isNullOrBlank()) {
                                            "${entityLabel(kind, copywriter)} $codeText"
                                        } else {
                                            entityLabel(kind, copywriter)
                                        }
                                    } else {
                                        "${entityLabel(kind, copywriter)} · ${indices.size}"
                                    },
                                selected = allSelected,
                                accentColor = entityAccentColor(kind, isDark),
                                selectedFillColor = entitySelectedFillColor(kind),
                                isDark = isDark,
                                reducedMotion = reducedMotion,
                                testTag = "bigbang_entity_${kind.name}",
                                onClick = {
                                    selectedIndices =
                                        if (allSelected) {
                                            selectedIndices - indices.toSet()
                                        } else {
                                            selectedIndices + indices
                                        }
                                },
                            )
                        }
                    }
                    if (showInlineOptionsButton) {
                        Box {
                            Box(
                                modifier =
                                    Modifier
                                        .testTag("bigbang_options_btn")
                                        .size(24.dp)
                                        .clip(RoundedCornerShape(7.dp))
                                        .clickable { inlineOptionsExpanded = !inlineOptionsExpanded },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Settings,
                                    contentDescription = copywriter.getText("settings"),
                                    tint = AppUIColors.searchSecondary,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                            BigBangOptionsMenu(
                                expanded = inlineOptionsExpanded,
                                state = optionsState,
                                copywriter = copywriter,
                                onDismiss = { inlineOptionsExpanded = false },
                            )
                        }
                    }
                }
                if (entityGroups.isNotEmpty()) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = AppUIColors.searchDivider.copy(alpha = 0.7f),
                    )
                }
            }

            // Virtualized LazyColumn Chip Canvas (click, Shift-range, multi-row drag-swipe).
            // Intercepting chip-initiated drags on PointerEventPass.Initial after touchSlop keeps
            // multi-row swipe selection working without LazyColumn stealing vertical drags, while
            // preserving single-chip clicks, wheel/trackpad scrolling, and whitespace drags.
            BoxWithConstraints(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag("bigbang_chip_canvas")
                        .onGloballyPositioned { canvasCoords = it }
                        .pointerInput(visibleTokens) {
                            val touchSlop = viewConfiguration.touchSlop
                            awaitEachGesture {
                                val down =
                                    awaitFirstDown(
                                        requireUnconsumed = false,
                                        pass = PointerEventPass.Initial,
                                    )
                                val startHit = findTokenAt(down.position) ?: return@awaitEachGesture
                                var dragging = false
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        if (dragging) {
                                            change.consume()
                                        }
                                        break
                                    }
                                    if (!dragging) {
                                        if ((change.position - down.position).getDistance() > touchSlop) {
                                            dragging = true
                                            dragStartIndex = startHit
                                            dragSelectMode = startHit !in selectedIndices
                                            dragBaseSelection = selectedIndices
                                            applySwipeRange(startHit, startHit)
                                            change.consume()
                                            findTokenAt(change.position)?.let { applySwipeRange(startHit, it) }
                                        }
                                    } else if (change.positionChanged()) {
                                        change.consume()
                                        findTokenAt(change.position)?.let { applySwipeRange(startHit, it) }
                                    }
                                }
                                dragStartIndex = null
                            }
                        },
            ) {
                val availableWidthDp = maxWidth.value
                val tokenRows =
                    remember(visibleTokens, availableWidthDp) {
                        packTokensIntoRows(visibleTokens, availableWidthDp)
                    }
                val lightweightChips = visibleTokens.size > 80

                if (isTokenizing && visibleTokens.isEmpty()) {
                    Row(
                        modifier = Modifier.align(Alignment.Center).testTag("bigbang_loading"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = AppUIColors.searchPrimary,
                        )
                        Text(
                            text = copywriter.getText("management_loading"),
                            style = MaterialTheme.typography.bodySmall,
                            color = AppUIColors.searchSecondary,
                        )
                    }
                } else if (visibleTokens.isEmpty()) {
                    Text(
                        text = copywriter.getText("empty"),
                        style = MaterialTheme.typography.bodySmall,
                        color = AppUIColors.searchSecondary,
                        modifier = Modifier.align(Alignment.Center),
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        items(tokenRows, key = { it.rowIndex }) { row ->
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                row.tokens.forEach { token ->
                                    key(token.index) {
                                        DisposableEffect(token.index) {
                                            onDispose { chipCoords.remove(token.index) }
                                        }
                                        val isSelected = token.index in selectedIndices
                                        BigBangTokenChip(
                                            token = token,
                                            selected = isSelected,
                                            isDark = isDark,
                                            reducedMotion = reducedMotion,
                                            lightweight = lightweightChips,
                                            onPositioned = { coords ->
                                                chipCoords[token.index] = coords
                                            },
                                            onClick = { pointerShift ->
                                                onChipClick(token.index, pointerShift || shiftHeld)
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val currentSnapshot = tokenizedSnapshot
            if (currentSnapshot != null && currentSnapshot.isTruncated) {
                val canLoadMore = charLimit < BigBangTokenCache.maxCharLimit(granularity)
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("bigbang_truncated_banner"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "${currentSnapshot.analyzedCharCount} / ${currentSnapshot.totalCharCount}",
                        fontSize = 11.sp,
                        color = AppUIColors.searchSecondary,
                    )
                    if (canLoadMore) {
                        Surface(
                            shape = RoundedCornerShape(7.dp),
                            color = AppUIColors.searchPrimary.copy(alpha = if (isDark) 0.18f else 0.11f),
                            modifier =
                                Modifier
                                    .testTag("bigbang_load_more_btn")
                                    .clip(RoundedCornerShape(7.dp))
                                    .clickable(enabled = !isLoadingMore) {
                                        charLimit = BigBangTokenCache.expandCharLimit(charLimit, granularity)
                                    },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                if (isLoadingMore) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(11.dp),
                                        strokeWidth = 1.5.dp,
                                        color = if (isDark) Color(0xFF7CC0FF) else AppUIColors.searchPrimary,
                                    )
                                }
                                Text(
                                    text = "${copywriter.getText("load")} ${copywriter.getText("management_more")}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isDark) Color(0xFF7CC0FF) else AppUIColors.searchPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Zone 3: Unified Smart Footer (replaces both old preview box and divider row)
        val actionShape = RoundedCornerShape(9.dp)

        Row(
            modifier = Modifier.fillMaxWidth().height(34.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: Live selection summary + inline preview OR quiet hint
            Box(modifier = Modifier.weight(1f)) {
                AnimatedContent(
                    targetState = hasSelection,
                    modifier = Modifier.fillMaxWidth(),
                    transitionSpec = {
                        if (reducedMotion) {
                            fadeIn(tween(60)) togetherWith fadeOut(tween(60))
                        } else {
                            fadeIn(tween(130, easing = BigBangEaseOut)) togetherWith fadeOut(tween(90))
                        }
                    },
                    label = "BigBangFooterPreview",
                ) { selected ->
                    if (selected) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = AppUIColors.searchPrimary.copy(alpha = if (isDark) 0.18f else 0.10f),
                            ) {
                                Text(
                                    text = "${selectedIndices.size}/${visibleTokens.size}",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isDark) Color(0xFF7CC0FF) else AppUIColors.searchPrimary,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = joinedText.replace('\n', ' '),
                                style =
                                    MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.5.sp,
                                    ),
                                color = AppUIColors.searchOnSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .testTag("bigbang_preview_text"),
                            )
                            Text(
                                text = copywriter.getText("clear"),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = AppUIColors.searchSecondary,
                                maxLines = 1,
                                modifier =
                                    Modifier
                                        .testTag("bigbang_clear_btn")
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            selectedIndices = emptySet()
                                            lastAnchorIndex = null
                                        }.padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = copywriter.getText("big_bang_hint"),
                                fontSize = 11.5.sp,
                                color = AppUIColors.searchSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .testTag("bigbang_preview_text"),
                            )
                            Text(
                                text = copywriter.getText("select_all"),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = AppUIColors.searchPrimary,
                                maxLines = 1,
                                modifier =
                                    Modifier
                                        .testTag("bigbang_select_all_btn")
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable {
                                            selectedIndices = visibleTokens.map { it.index }.toSet()
                                        }.padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            // Right: Compact secondary icon actions + tonal Copy + primary Paste
            if (isJoinedUrl) {
                TactileIconButton(
                    icon = MaterialSymbols.Rounded.Link,
                    contentDescription = copywriter.getText("open"),
                    isDark = isDark,
                    reducedMotion = reducedMotion,
                    onClick = { onOpenUrl(joinedText.trim()) },
                )
            }
            TactileIconButton(
                icon = MaterialSymbols.Rounded.Save,
                contentDescription = copywriter.getText("big_bang_save_clip"),
                isDark = isDark,
                reducedMotion = reducedMotion,
                testTag = "bigbang_save_clip",
                enabled = activeText.isNotEmpty(),
                onClick = { onSaveAsClip(activeText) },
            )
            TactileActionButton(
                testTag = "bigbang_copy_btn",
                reducedMotion = reducedMotion,
            ) { scaleMod ->
                FilledTonalButton(
                    onClick = { onCopy(activeText) },
                    enabled = activeText.isNotEmpty(),
                    shape = actionShape,
                    colors =
                        ButtonDefaults.filledTonalButtonColors(
                            containerColor =
                                if (isDark) Color.White.copy(alpha = 0.08f) else AppUIColors.searchFieldBackground,
                            contentColor = AppUIColors.searchOnSurface,
                        ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = scaleMod.height(32.dp),
                ) {
                    Text(copywriter.getText("copy"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            TactileActionButton(
                testTag = "bigbang_paste_btn",
                reducedMotion = reducedMotion,
            ) { scaleMod ->
                Button(
                    onClick = invokePaste,
                    enabled = activeText.isNotEmpty(),
                    shape = actionShape,
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = AppUIColors.searchPrimary,
                            contentColor = AppUIColors.searchOnPrimary,
                        ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    modifier = scaleMod.height(32.dp),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Content_paste,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(copywriter.getText("paste"), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
private fun TactileIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    isDark: Boolean,
    reducedMotion: Boolean,
    testTag: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reducedMotion && enabled) 0.94f else 1f,
        animationSpec = tween(durationMillis = 80),
    )
    val bg =
        when {
            !enabled -> Color.Transparent
            hovered -> if (isDark) Color.White.copy(alpha = 0.11f) else Color(0xFF0F172A).copy(alpha = 0.08f)
            else -> if (isDark) Color.White.copy(alpha = 0.06f) else Color(0xFF0F172A).copy(alpha = 0.045f)
        }

    Box(
        modifier =
            Modifier
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .size(32.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    alpha = if (enabled) 1f else 0.4f
                }.clip(RoundedCornerShape(9.dp))
                .background(bg)
                .hoverable(interaction)
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    onClick = onClick,
                ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = AppUIColors.searchOnSurface.copy(alpha = 0.78f),
            modifier = Modifier.size(15.dp),
        )
    }
}

@Composable
private fun TactileActionButton(
    testTag: String,
    reducedMotion: Boolean,
    content: @Composable (Modifier) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reducedMotion) 0.965f else 1f,
        animationSpec = tween(durationMillis = 80),
    )
    content(
        Modifier
            .testTag(testTag)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
    )
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun BigBangTokenChip(
    token: BigBangToken,
    selected: Boolean,
    isDark: Boolean,
    reducedMotion: Boolean,
    lightweight: Boolean = false,
    onPositioned: (LayoutCoordinates) -> Unit,
    onClick: (shiftPressed: Boolean) -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val accent = token.entityKind?.let { entityAccentColor(it, isDark) }
    val unselectedBg =
        when {
            isDark && hovered -> Color(0xFF3A404E)
            isDark -> Color(0xFF2E3340)
            hovered -> Color(0xFFFFFFFF)
            token.isPunctuation -> Color.White.copy(alpha = 0.72f)
            else -> AppUIColors.searchCardBackground
        }
    val targetBg = if (selected) AppUIColors.searchPrimary else unselectedBg
    val targetFg =
        when {
            selected -> AppUIColors.searchOnPrimary
            token.isPunctuation -> AppUIColors.searchSecondary
            else -> AppUIColors.searchOnSurface
        }
    val resolvedBg: Color
    val resolvedFg: Color
    val scaleModifier: Modifier
    if (lightweight) {
        resolvedBg = targetBg
        resolvedFg = targetFg
        scaleModifier = Modifier
    } else {
        val pressed by interaction.collectIsPressedAsState()
        val animatedBg by animateColorAsState(
            targetValue = targetBg,
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 130, easing = BigBangEaseOut),
        )
        val animatedFg by animateColorAsState(
            targetValue = targetFg,
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 120),
        )
        val pressScale by animateFloatAsState(
            targetValue = if (pressed && !reducedMotion) 0.965f else 1f,
            animationSpec = tween(durationMillis = 75),
        )
        resolvedBg = animatedBg
        resolvedFg = animatedFg
        scaleModifier =
            Modifier.graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
    }
    var lastPointerShift by remember { mutableStateOf(false) }
    val chipShape = RoundedCornerShape(9.dp)

    Box(
        modifier =
            Modifier
                .testTag("bigbang_token_${token.index}")
                .onGloballyPositioned(onPositioned)
                .then(scaleModifier)
                .then(
                    if (!lightweight && !isDark && !token.isPunctuation) {
                        Modifier.shadow(
                            elevation = if (selected) 3.dp else 1.dp,
                            shape = chipShape,
                            clip = false,
                        )
                    } else {
                        Modifier
                    },
                ).clip(chipShape)
                .background(resolvedBg)
                .hoverable(interaction)
                .onPointerEvent(PointerEventType.Press) { event ->
                    lastPointerShift = event.keyboardModifiers.isShiftPressed
                }.clickable(interactionSource = interaction, indication = null) {
                    onClick(lastPointerShift)
                },
    ) {
        Row(
            modifier =
                Modifier.padding(
                    horizontal = if (token.isPunctuation) 8.dp else 10.5.dp,
                    vertical = 6.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (accent != null && !selected) {
                Box(
                    modifier =
                        Modifier
                            .width(3.dp)
                            .height(12.dp)
                            .clip(CircleShape)
                            .background(accent),
                )
            }
            Text(
                text = token.text,
                style =
                    MaterialTheme.typography.bodySmall.copy(
                        fontSize = 12.5.sp,
                        fontWeight = if (selected || accent != null) FontWeight.Medium else FontWeight.Normal,
                        fontFamily =
                            if (token.entityKind == EntityKind.CODE_IDENTIFIER ||
                                token.entityKind == EntityKind.OTP_CODE ||
                                token.entityKind == EntityKind.FILE_PATH
                            ) {
                                FontFamily.Monospace
                            } else {
                                FontFamily.Default
                            },
                    ),
                color = resolvedFg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 360.dp),
            )
        }
    }
}

@Composable
private fun EntityMicroChip(
    label: String,
    selected: Boolean,
    accentColor: Color,
    selectedFillColor: Color,
    isDark: Boolean,
    reducedMotion: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val animDuration = if (reducedMotion) 0 else 120
    val bg by animateColorAsState(
        targetValue =
            if (selected) {
                selectedFillColor
            } else {
                accentColor.copy(alpha = if (isDark) 0.16f else 0.11f)
            },
        animationSpec = tween(durationMillis = animDuration),
    )
    val fg by animateColorAsState(
        targetValue = if (selected) Color.White else accentColor,
        animationSpec = tween(durationMillis = animDuration),
    )

    Box(
        modifier =
            Modifier
                .testTag(testTag)
                .clip(CircleShape)
                .background(bg)
                .clickable(onClick = onClick)
                .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .size(5.dp)
                        .clip(CircleShape)
                        .background(fg),
            )
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = fg,
            )
        }
    }
}

private fun entitySelectedFillColor(kind: EntityKind): Color =
    when (kind) {
        EntityKind.URL -> Color(0xFF0A84FF)
        EntityKind.EMAIL -> Color(0xFFB45309)
        EntityKind.OTP_CODE, EntityKind.TRACKING_NUMBER -> Color(0xFF047857)
        EntityKind.PHONE_NUMBER -> Color(0xFFC2410C)
        EntityKind.FILE_PATH, EntityKind.CODE_IDENTIFIER, EntityKind.GIT_SHA, EntityKind.UUID -> Color(0xFF6D28D9)
        EntityKind.IP_ADDRESS, EntityKind.MAC_ADDRESS, EntityKind.SEM_VER -> Color(0xFF0E7490)
        EntityKind.ISO_DATE_TIME -> Color(0xFF0369A1)
        EntityKind.CURRENCY, EntityKind.HEX_COLOR, EntityKind.MENTION, EntityKind.HASHTAG -> Color(0xFFBE185D)
    }

private fun entityAccentColor(
    kind: EntityKind,
    isDark: Boolean,
): Color =
    when (kind) {
        EntityKind.URL -> if (isDark) Color(0xFF60A5FA) else Color(0xFF0066CC)
        EntityKind.EMAIL -> if (isDark) Color(0xFFFBBF24) else Color(0xFFB45309)
        EntityKind.OTP_CODE, EntityKind.TRACKING_NUMBER -> if (isDark) Color(0xFF34D399) else Color(0xFF047857)
        EntityKind.PHONE_NUMBER -> if (isDark) Color(0xFFFB923C) else Color(0xFFC2410C)
        EntityKind.FILE_PATH -> if (isDark) Color(0xFFA78BFA) else Color(0xFF6D28D9)
        EntityKind.CODE_IDENTIFIER, EntityKind.GIT_SHA, EntityKind.UUID ->
            if (isDark) Color(0xFFC084FC) else Color(0xFF6D28D9)
        EntityKind.IP_ADDRESS, EntityKind.MAC_ADDRESS, EntityKind.SEM_VER ->
            if (isDark) Color(0xFF22D3EE) else Color(0xFF0E7490)
        EntityKind.ISO_DATE_TIME -> if (isDark) Color(0xFF38BDF8) else Color(0xFF0369A1)
        EntityKind.CURRENCY, EntityKind.HEX_COLOR, EntityKind.MENTION, EntityKind.HASHTAG ->
            if (isDark) Color(0xFFF472B6) else Color(0xFFBE185D)
    }

private fun entityLabel(
    kind: EntityKind,
    copywriter: GlobalCopywriter,
): String =
    when (kind) {
        EntityKind.URL -> copywriter.getText("entity_url")
        EntityKind.EMAIL -> copywriter.getText("entity_email")
        EntityKind.OTP_CODE -> copywriter.getText("entity_otp")
        EntityKind.PHONE_NUMBER -> copywriter.getText("entity_phone")
        EntityKind.FILE_PATH -> copywriter.getText("entity_path")
        EntityKind.CODE_IDENTIFIER -> copywriter.getText("entity_code")
        EntityKind.ISO_DATE_TIME -> copywriter.getText("entity_datetime")
        EntityKind.TRACKING_NUMBER, EntityKind.CURRENCY, EntityKind.SEM_VER -> copywriter.getText("entity_number")
        EntityKind.IP_ADDRESS, EntityKind.MAC_ADDRESS, EntityKind.UUID, EntityKind.GIT_SHA ->
            copywriter.getText("entity_code")
        EntityKind.HEX_COLOR, EntityKind.MENTION, EntityKind.HASHTAG -> kind.name.lowercase()
    }

private fun rejoinModeLabel(
    mode: RejoinMode,
    copywriter: GlobalCopywriter,
): String =
    when (mode) {
        RejoinMode.SMART -> copywriter.getText("big_bang_join_smart")
        RejoinMode.SPACE -> copywriter.getText("big_bang_join_space")
        RejoinMode.NEWLINE -> copywriter.getText("big_bang_join_newline")
        RejoinMode.RAW -> copywriter.getText("big_bang_join_raw")
    }

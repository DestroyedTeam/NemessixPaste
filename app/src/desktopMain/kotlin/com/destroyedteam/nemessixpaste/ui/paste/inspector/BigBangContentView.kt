package com.destroyedteam.nemessixpaste.ui.paste.inspector

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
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
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.core.nativecore.BigBangToken
import com.destroyedteam.nemessixpaste.core.nativecore.ChipCategory
import com.destroyedteam.nemessixpaste.core.nativecore.EntityKind
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.RejoinMode
import com.destroyedteam.nemessixpaste.core.nativecore.TokenGranularity
import com.destroyedteam.nemessixpaste.core.nativecore.TokenizeOptions
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.DesktopPasteMenuService
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import org.koin.compose.koinInject

@Composable
fun BigBangContentView(
    sourceText: String,
    fromSearchWindow: Boolean = true,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val menuService = koinInject<DesktopPasteMenuService>()
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val platform = koinInject<Platform>()

    BigBangPanel(
        sourceText = sourceText,
        copywriter = copywriter,
        isMac = platform.isMacos(),
        onPaste = { text ->
            appWindowManager.hideBubbleWindow()
            menuService.quickPastePlainText(text, fromSearchWindow = fromSearchWindow)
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
    isMac: Boolean = false,
    onPaste: (String) -> Unit,
    onCopy: (String) -> Unit,
    onSaveAsClip: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onClose: () -> Unit,
) {
    var granularity by remember(sourceText) { mutableStateOf(TokenGranularity.WORD) }
    var subSplitIdentifiers by remember(sourceText) { mutableStateOf(false) }
    var hidePunctuation by remember(sourceText) { mutableStateOf(false) }
    var rejoinMode by remember(sourceText) { mutableStateOf(RejoinMode.SMART) }
    var selectedIndices by remember(sourceText) { mutableStateOf(emptySet<Int>()) }
    var lastAnchorIndex by remember(sourceText) { mutableStateOf<Int?>(null) }
    var shiftHeld by remember { mutableStateOf(false) }

    val tokens: List<BigBangToken> =
        remember(sourceText, granularity, subSplitIdentifiers) {
            tokenizeWithFallback(
                text = sourceText,
                options =
                    TokenizeOptions(
                        granularity = granularity,
                        subSplitIdentifiers = subSplitIdentifiers,
                        hidePunctuation = false,
                    ),
            )
        }

    // Reset selection cleanly when tokenization parameters change
    LaunchedEffect(granularity, subSplitIdentifiers) {
        selectedIndices = emptySet()
        lastAnchorIndex = null
    }

    val visibleTokens =
        remember(tokens, hidePunctuation) {
            if (hidePunctuation) {
                tokens.filter { !it.isPunctuation }
            } else {
                tokens
            }
        }

    val entityGroups =
        remember(visibleTokens) {
            visibleTokens
                .mapNotNull { token -> token.entityKind?.let { it to token.index } }
                .groupBy({ it.first }, { it.second })
        }

    val joinedText =
        remember(sourceText, tokens, selectedIndices, rejoinMode) {
            if (selectedIndices.isEmpty()) {
                ""
            } else {
                rejoinWithFallback(sourceText, tokens, selectedIndices.sorted(), rejoinMode)
            }
        }

    val isJoinedUrl =
        remember(joinedText) {
            val trimmed = joinedText.trim()
            trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
        }

    // Track chip bounds relative to the FlowRow container for smooth drag-swipe selection
    val chipBounds = remember(visibleTokens) { mutableStateMapOf<Int, Rect>() }
    var canvasCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var dragStartIndex by remember { mutableStateOf<Int?>(null) }
    var dragSelectMode by remember { mutableStateOf(true) }
    var dragBaseSelection by remember { mutableStateOf(emptySet<Int>()) }

    fun findTokenAt(offset: Offset): Int? {
        for ((idx, rect) in chipBounds) {
            if (rect.contains(offset)) return idx
        }
        return null
    }

    fun applySwipeRange(
        startIdx: Int,
        endIdx: Int,
    ) {
        val lo = minOf(startIdx, endIdx)
        val hi = maxOf(startIdx, endIdx)
        val rangeIndices = visibleTokens.map { it.index }.filter { it in lo..hi }.toSet()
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
            val range = visibleTokens.map { it.index }.filter { it in lo..hi }.toSet()
            selectedIndices = selectedIndices + range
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

    Column(
        modifier =
            Modifier
                .fillMaxSize()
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
                        mod && event.key == Key.C && joinedText.isNotEmpty() -> {
                            onCopy(joinedText)
                            true
                        }
                        event.key == Key.Enter && joinedText.isNotEmpty() -> {
                            onPaste(joinedText)
                            true
                        }
                        else -> false
                    }
                },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Row 1: Compact Segmentation Controls
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompactTogglePill(
                label = copywriter.getText("big_bang_word_mode"),
                selected = granularity == TokenGranularity.WORD,
                testTag = "bigbang_mode_word",
                onClick = { granularity = TokenGranularity.WORD },
            )
            CompactTogglePill(
                label = copywriter.getText("big_bang_char_mode"),
                selected = granularity == TokenGranularity.CHAR,
                testTag = "bigbang_mode_char",
                onClick = { granularity = TokenGranularity.CHAR },
            )
            CompactTogglePill(
                label = copywriter.getText("big_bang_split_ids"),
                selected = subSplitIdentifiers,
                testTag = "bigbang_split_ids",
                onClick = { subSplitIdentifiers = !subSplitIdentifiers },
            )
            CompactTogglePill(
                label = copywriter.getText("big_bang_hide_punct"),
                selected = hidePunctuation,
                testTag = "bigbang_hide_punct",
                onClick = { hidePunctuation = !hidePunctuation },
            )
            Spacer(modifier = Modifier.width(2.dp))
            CompactTogglePill(
                label = "${copywriter.getText("big_bang_join")}: ${rejoinModeLabel(rejoinMode, copywriter)}",
                selected = rejoinMode != RejoinMode.SMART,
                testTag = "bigbang_rejoin_mode",
                onClick = {
                    rejoinMode =
                        when (rejoinMode) {
                            RejoinMode.SMART -> RejoinMode.SPACE
                            RejoinMode.SPACE -> RejoinMode.NEWLINE
                            RejoinMode.NEWLINE -> RejoinMode.RAW
                            RejoinMode.RAW -> RejoinMode.SMART
                        }
                },
            )
        }

        // Row 2: Entity quick-select pills (shown only when entities are detected)
        if (entityGroups.isNotEmpty()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                entityGroups.forEach { (kind, indices) ->
                    val allSelected = indices.all { it in selectedIndices }
                    CompactTogglePill(
                        label = "${entityLabel(kind, copywriter)} (${indices.size})",
                        selected = allSelected,
                        accentColor = entityAccentColor(kind),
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
        }

        // Row 3: Interactive FlowRow Chip Canvas (click, Shift-range, drag-swipe)
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AppUIColors.searchFieldBackground)
                    .border(
                        width = 1.dp,
                        color = AppUIColors.searchDivider,
                        shape = RoundedCornerShape(14.dp),
                    ).verticalScroll(rememberScrollState())
                    .padding(12.dp),
        ) {
            if (visibleTokens.isEmpty()) {
                Text(
                    text = copywriter.getText("empty"),
                    style = MaterialTheme.typography.bodySmall,
                    color = AppUIColors.searchSecondary,
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                FlowRow(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("bigbang_chip_canvas")
                            .onGloballyPositioned { canvasCoords = it }
                            .pointerInput(visibleTokens) {
                                detectDragGestures(
                                    onDragStart = { startOffset ->
                                        val hit = findTokenAt(startOffset)
                                        if (hit != null) {
                                            dragStartIndex = hit
                                            dragSelectMode = hit !in selectedIndices
                                            dragBaseSelection = selectedIndices
                                            applySwipeRange(hit, hit)
                                        }
                                    },
                                    onDragEnd = { dragStartIndex = null },
                                    onDragCancel = { dragStartIndex = null },
                                    onDrag = { change, _ ->
                                        val start = dragStartIndex ?: return@detectDragGestures
                                        val hit = findTokenAt(change.position) ?: return@detectDragGestures
                                        applySwipeRange(start, hit)
                                    },
                                )
                            },
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    visibleTokens.forEach { token ->
                        val isSelected = token.index in selectedIndices
                        BigBangTokenChip(
                            token = token,
                            selected = isSelected,
                            onPositioned = { coords ->
                                val parent = canvasCoords
                                if (parent != null && coords.isAttached && parent.isAttached) {
                                    chipBounds[token.index] = parent.localBoundingBoxOf(coords, clipBounds = false)
                                } else {
                                    chipBounds[token.index] = coords.boundsInParent()
                                }
                            },
                            onClick = { pointerShift ->
                                onChipClick(token.index, pointerShift || shiftHeld)
                            },
                        )
                    }
                }
            }
        }

        // Row 4: Live Rejoin Preview
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = AppUIColors.searchFieldBackground,
            border = BorderStroke(1.dp, AppUIColors.searchDivider),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text =
                        if (joinedText.isNotEmpty()) {
                            joinedText
                        } else {
                            copywriter.getText("big_bang_hint")
                        },
                    style =
                        MaterialTheme.typography.bodySmall.copy(
                            fontFamily = if (joinedText.isNotEmpty()) FontFamily.Monospace else FontFamily.Default,
                        ),
                    color =
                        if (joinedText.isNotEmpty()) {
                            AppUIColors.searchOnSurface
                        } else {
                            AppUIColors.searchSecondary
                        },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag("bigbang_preview_text"),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    TextButton(
                        onClick = { selectedIndices = visibleTokens.map { it.index }.toSet() },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        colors = ButtonDefaults.textButtonColors(contentColor = AppUIColors.searchPrimary),
                    ) {
                        Text(copywriter.getText("select_all"), fontSize = 11.5.sp)
                    }
                    if (selectedIndices.isNotEmpty()) {
                        TextButton(
                            onClick = {
                                selectedIndices = emptySet()
                                lastAnchorIndex = null
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            colors = ButtonDefaults.textButtonColors(contentColor = AppUIColors.searchSecondary),
                        ) {
                            Text(copywriter.getText("clear"), fontSize = 11.5.sp)
                        }
                    }
                }
            }
        }

        HorizontalDivider(color = AppUIColors.searchDivider)

        // Row 5: Action Footer (matching shelf primary button geometry)
        val actionShape = RoundedCornerShape(10.dp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val activeText = joinedText.ifEmpty { sourceText }
            val hasSelection = joinedText.isNotEmpty()
            Text(
                text =
                    if (hasSelection) {
                        "${selectedIndices.size}/${visibleTokens.size}"
                    } else {
                        "${visibleTokens.size}"
                    },
                style = MaterialTheme.typography.labelSmall,
                color = AppUIColors.searchSecondary,
            )
            Spacer(modifier = Modifier.weight(1f))
            if (isJoinedUrl) {
                OutlinedButton(
                    onClick = { onOpenUrl(joinedText.trim()) },
                    shape = actionShape,
                    border = BorderStroke(1.dp, AppUIColors.searchDivider),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = AppUIColors.searchOnSurface),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(MaterialSymbols.Rounded.Link, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(copywriter.getText("open"), fontSize = 12.sp)
                }
            }
            OutlinedButton(
                onClick = { onSaveAsClip(activeText) },
                enabled = activeText.isNotEmpty(),
                shape = actionShape,
                border = BorderStroke(1.dp, AppUIColors.searchDivider),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = AppUIColors.searchOnSurface),
                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 6.dp),
                modifier = Modifier.testTag("bigbang_save_clip"),
            ) {
                Icon(MaterialSymbols.Rounded.Save, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(copywriter.getText("big_bang_save_clip"), fontSize = 12.sp)
            }
            FilledTonalButton(
                onClick = { onCopy(activeText) },
                enabled = activeText.isNotEmpty(),
                shape = actionShape,
                colors =
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = AppUIColors.searchFieldBackground,
                        contentColor = AppUIColors.searchOnSurface,
                    ),
                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp),
                modifier = Modifier.testTag("bigbang_copy_btn"),
            ) {
                Text(copywriter.getText("copy"), fontSize = 12.sp)
            }
            Button(
                onClick = { onPaste(activeText) },
                enabled = activeText.isNotEmpty(),
                shape = actionShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = AppUIColors.searchPrimary,
                        contentColor = AppUIColors.searchOnPrimary,
                    ),
                contentPadding = PaddingValues(horizontal = 15.dp, vertical = 6.dp),
                modifier = Modifier.testTag("bigbang_paste_btn"),
            ) {
                Icon(MaterialSymbols.Rounded.Content_paste, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(copywriter.getText("paste"), fontSize = 12.sp)
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun BigBangTokenChip(
    token: BigBangToken,
    selected: Boolean,
    onPositioned: (LayoutCoordinates) -> Unit,
    onClick: (shiftPressed: Boolean) -> Unit,
) {
    val accent = token.entityKind?.let { entityAccentColor(it) }
    val bgColor =
        if (selected) {
            AppUIColors.searchPrimary
        } else {
            AppUIColors.searchCardBackground
        }
    val borderColor =
        when {
            selected -> AppUIColors.searchPrimary
            accent != null -> accent.copy(alpha = 0.42f)
            else -> AppUIColors.searchDivider
        }
    val textColor =
        if (selected) {
            AppUIColors.searchOnPrimary
        } else {
            AppUIColors.searchOnSurface
        }
    var lastPointerShift by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        modifier =
            Modifier
                .testTag("bigbang_token_${token.index}")
                .onGloballyPositioned(onPositioned)
                .onPointerEvent(PointerEventType.Press) { event ->
                    lastPointerShift = event.keyboardModifiers.isShiftPressed
                }.clickable { onClick(lastPointerShift) },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (accent != null) {
                Box(
                    modifier =
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(if (selected) AppUIColors.searchOnPrimary else accent),
                )
            }
            Text(
                text = token.text,
                style =
                    MaterialTheme.typography.bodySmall.copy(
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
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CompactTogglePill(
    label: String,
    selected: Boolean,
    accentColor: Color? = null,
    testTag: String? = null,
    onClick: () -> Unit,
) {
    val activeAccent = accentColor ?: AppUIColors.searchPrimary
    val bg =
        if (selected) {
            activeAccent.copy(alpha = 0.14f)
        } else {
            AppUIColors.searchFieldBackground
        }
    val border =
        if (selected) {
            activeAccent.copy(alpha = 0.45f)
        } else {
            AppUIColors.searchDivider
        }
    val fg =
        if (selected) {
            activeAccent
        } else {
            AppUIColors.searchSecondary
        }

    Surface(
        shape = CircleShape,
        color = bg,
        border = BorderStroke(1.dp, border),
        modifier =
            Modifier
                .then(if (testTag != null) Modifier.testTag(testTag) else Modifier)
                .clip(CircleShape)
                .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (accentColor != null) {
                Box(
                    modifier =
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(accentColor),
                )
            }
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = fg,
            )
        }
    }
}

private fun entityAccentColor(kind: EntityKind): Color =
    when (kind) {
        EntityKind.URL -> Color(0xFF2563EB)
        EntityKind.EMAIL -> Color(0xFFD97706)
        EntityKind.OTP_CODE, EntityKind.TRACKING_NUMBER -> Color(0xFF059669)
        EntityKind.PHONE_NUMBER -> Color(0xFFEA580C)
        EntityKind.FILE_PATH -> Color(0xFF7C3AED)
        EntityKind.CODE_IDENTIFIER, EntityKind.GIT_SHA, EntityKind.UUID -> Color(0xFF9333EA)
        EntityKind.IP_ADDRESS, EntityKind.MAC_ADDRESS, EntityKind.SEM_VER -> Color(0xFF0891B2)
        EntityKind.ISO_DATE_TIME -> Color(0xFF0284C7)
        EntityKind.CURRENCY, EntityKind.HEX_COLOR, EntityKind.MENTION, EntityKind.HASHTAG -> Color(0xFFDB2777)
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

private fun tokenizeWithFallback(
    text: String,
    options: TokenizeOptions,
): List<BigBangToken> {
    if (NemessixCoreBridge.isAvailable) {
        val result = NemessixCoreBridge.tokenizeBigBang(text, options).getOrNull()
        if (result != null) return result.tokens
    }
    // Pure Kotlin fallback if native library is unavailable on an unsupported arch
    val tokens = mutableListOf<BigBangToken>()
    var idx = 0
    val regex = Regex("\\S+")
    for (match in regex.findAll(text)) {
        tokens.add(
            BigBangToken(
                index = idx++,
                text = match.value,
                byteStart = match.range.first,
                byteEnd = match.range.last + 1,
                utf16Start = match.range.first,
                utf16End = match.range.last + 1,
                category = ChipCategory.IDENTIFIER_EN,
                rawTag = "x",
            ),
        )
    }
    return tokens
}

private fun rejoinWithFallback(
    sourceText: String,
    tokens: List<BigBangToken>,
    selectedIndices: List<Int>,
    mode: RejoinMode,
): String {
    if (NemessixCoreBridge.isAvailable) {
        val result = NemessixCoreBridge.rejoinTokens(sourceText, tokens, selectedIndices, mode).getOrNull()
        if (result != null) return result
    }
    val byIndex = tokens.associateBy { it.index }
    val picked = selectedIndices.mapNotNull { byIndex[it]?.text }
    return when (mode) {
        RejoinMode.NEWLINE -> picked.joinToString("\n")
        RejoinMode.RAW -> picked.joinToString("")
        RejoinMode.SPACE, RejoinMode.SMART -> picked.joinToString(" ")
    }
}

package com.destroyedteam.nemessixpaste.ui.paste.side

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isShiftPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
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
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import com.destroyedteam.nemessixpaste.ui.theme.LocalSystemContrast
import com.destroyedteam.nemessixpaste.ui.theme.SearchShelfShapes
import com.destroyedteam.nemessixpaste.ui.theme.SearchShelfStrokes
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.awt.event.MouseEvent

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

internal fun resolveSidePasteCardBorderWidth(
    selected: Boolean,
    isFocused: Boolean,
    suppressSelectionBorder: Boolean = false,
): Dp =
    when {
        suppressSelectionBorder -> SearchShelfStrokes.cardDefault
        isFocused -> SearchShelfStrokes.cardFocused
        selected -> SearchShelfStrokes.cardSelected
        else -> SearchShelfStrokes.cardDefault
    }

internal fun resolveSidePasteCardBorderColor(
    selected: Boolean,
    isFocused: Boolean,
    suppressSelectionBorder: Boolean,
    focusRingColor: Color,
    defaultDividerColor: Color,
): Color =
    if ((selected || isFocused) && !suppressSelectionBorder) {
        focusRingColor
    } else {
        defaultDividerColor
    }

private const val NATIVE_DOUBLE_CLICK_MAX_SLOP_PX = 24f

private class SidePastePointerGestureState {
    var lastPressShiftPressed: Boolean = false
    var pendingNativeDoubleClick: Boolean = false
    var nativeDoubleClickPressPosition: Offset? = null
    var lastReleaseUptimeMillis: Long? = null
    var nativeDoubleTapHandledUptimeMillis: Long? = null
}

/**
 * A stable card keeps its recognizer across selection recompositions, but its callbacks must not
 * retain the recall chord's old Shift state or a previous render's action. Keying on the callbacks
 * would cancel a double tap when its first press selects the card; update their State instead.
 *
 * Shift state for mouse clicks is read directly from the live [PointerEvent.keyboardModifiers] so
 * a residual Shift from the global recall shortcut (e.g. Shift+Cmd+V) can never wedge clicks into
 * multi-select or silently suppress double-click paste. On desktop AWT, native primary-button
 * `clickCount == 2` is also honored (deduplicated against Compose's 40..300ms recognizer) so OS
 * double-click speeds outside Compose's narrow Android window work reliably.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun Modifier.sidePasteItemGestures(
    itemKey: Long,
    onPress: (shiftPressed: Boolean) -> Unit,
    onDoubleTap: (shiftPressed: Boolean) -> Unit,
    trace: ShelfGestureTraceRecorder? = ShelfGestureDiagnostics.recorder,
): Modifier {
    val currentOnPress by rememberUpdatedState(onPress)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val traceToken = remember(itemKey, trace) { trace?.nextCardToken() ?: 0L }
    val gestureState = remember(itemKey, trace) { SidePastePointerGestureState() }
    val observed =
        onPointerEvent(PointerEventType.Press, PointerEventPass.Initial) { event ->
            val shiftPressed = event.keyboardModifiers.isShiftPressed
            gestureState.lastPressShiftPressed = shiftPressed
            gestureState.nativeDoubleTapHandledUptimeMillis = null
            val native = event.nativeEvent as? MouseEvent
            if (
                native != null &&
                native.button == MouseEvent.BUTTON1 &&
                native.clickCount == 2 &&
                !shiftPressed
            ) {
                gestureState.pendingNativeDoubleClick = true
                gestureState.nativeDoubleClickPressPosition = event.changes.firstOrNull()?.position
            } else {
                gestureState.pendingNativeDoubleClick = false
                gestureState.nativeDoubleClickPressPosition = null
            }
            trace?.recordPointer(ShelfGestureStage.POINTER_PRESS, traceToken, event)
        }.onPointerEvent(PointerEventType.Release, PointerEventPass.Initial) { event ->
            val releaseUptime = event.changes.maxOfOrNull { it.uptimeMillis }
            gestureState.lastReleaseUptimeMillis = releaseUptime
            trace?.recordPointer(ShelfGestureStage.POINTER_RELEASE, traceToken, event)
            if (gestureState.pendingNativeDoubleClick) {
                val pressPos = gestureState.nativeDoubleClickPressPosition
                val releasePos = event.changes.firstOrNull()?.position
                gestureState.pendingNativeDoubleClick = false
                gestureState.nativeDoubleClickPressPosition = null
                val withinSlop =
                    pressPos == null ||
                        releasePos == null ||
                        (releasePos - pressPos).getDistance() <= NATIVE_DOUBLE_CLICK_MAX_SLOP_PX
                if (withinSlop && !event.keyboardModifiers.isShiftPressed) {
                    gestureState.nativeDoubleTapHandledUptimeMillis = releaseUptime ?: Long.MIN_VALUE
                    trace?.recordStage(ShelfGestureStage.DOUBLE_TAP, traceToken)
                    currentOnDoubleTap(false)
                }
            }
        }
    return observed.pointerInput(itemKey, trace) {
        trace?.record(
            ShelfGestureTraceSample(
                stage = ShelfGestureStage.CONFIG,
                cardToken = traceToken,
                effectiveDoubleTapMinMillis = viewConfiguration.doubleTapMinTimeMillis,
                effectiveDoubleTapTimeoutMillis = viewConfiguration.doubleTapTimeoutMillis,
            ),
        )
        try {
            detectTapGestures(
                onPress = {
                    trace?.recordStage(ShelfGestureStage.GESTURE_PRESS, traceToken)
                    currentOnPress(gestureState.lastPressShiftPressed)
                    val released = tryAwaitRelease()
                    trace?.recordStage(
                        if (released) ShelfGestureStage.PRESS_RELEASED else ShelfGestureStage.PRESS_CANCELLED,
                        traceToken,
                    )
                },
                onDoubleTap = {
                    val handledUptime = gestureState.nativeDoubleTapHandledUptimeMillis
                    val alreadyHandledByNative =
                        handledUptime != null &&
                            (
                                handledUptime == Long.MIN_VALUE ||
                                    handledUptime == gestureState.lastReleaseUptimeMillis
                            )
                    gestureState.nativeDoubleTapHandledUptimeMillis = null
                    if (!alreadyHandledByNative) {
                        trace?.recordStage(ShelfGestureStage.DOUBLE_TAP, traceToken)
                        currentOnDoubleTap(gestureState.lastPressShiftPressed)
                    }
                },
                onTap =
                    if (trace != null) {
                        { trace.recordStage(ShelfGestureStage.SINGLE_TAP, traceToken) }
                    } else {
                        null
                    },
            )
        } catch (cancelled: CancellationException) {
            trace?.recordStage(ShelfGestureStage.RECOGNIZER_CANCELLED, traceToken)
            throw cancelled
        }
    }
}

internal val LocalSidePasteCardSelected = staticCompositionLocalOf { false }

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PasteDataScope.SidePasteItemView(
    index: Int,
    itemCount: Int,
    selected: Boolean,
    isSearchWindowVisible: Boolean,
    isCurrentItemVisible: Boolean,
    requestFocus: Boolean,
    focusRequestEpoch: Int,
    onFocused: () -> Unit,
    onPress: (shiftPressed: Boolean) -> Unit,
    onDoubleTap: (shiftPressed: Boolean) -> Unit,
    suppressSelectionBorder: Boolean = false,
    pasteContent: @Composable PasteData.() -> Unit,
) {
    val configManager = koinInject<CommonConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val pasteMenuService = koinInject<DesktopPasteMenuService>()
    val pasteProducer = koinInject<TransferableProducer>()

    val appSizeValue = LocalDesktopAppSizeValueState.current
    val runtimeTarget = LocalShelfRuntimeTarget.current
    val macDecision = LocalMacShelfPasteDecisionController.current
    var macDecisionAnchor by remember(pasteData.id) { mutableStateOf<Rect?>(null) }

    if (runtimeTarget == "macos" && macDecision != null) {
        DisposableEffect(macDecision, SidePastePreviewIdentity(pasteData)) {
            onDispose { macDecision.cardDisposed(pasteData) }
        }
    }

    val dragInteractionSource = remember { MutableInteractionSource() }
    val isHovered by dragInteractionSource.collectIsHoveredAsState()
    var preparedDragTransferable by remember(pasteData.id, pasteData.hash, pasteData.size) {
        mutableStateOf<DesktopWriteTransferable?>(null)
    }
    val focusRequester = remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }
    var lastHandledFocusEpoch by remember { mutableIntStateOf(-1) }
    val contrast = LocalSystemContrast.current
    val reducedMotion = LocalSearchShelfReducedMotion.current
    val previewIdentity = SidePastePreviewIdentity(pasteData.pasteAppearItem)
    val exposePreview =
        shouldExposeSidePasteAccessiblePreview(isSearchWindowVisible, isCurrentItemVisible, pasteData.pasteState)
    val accessiblePreview =
        remember(
            pasteData.id,
            pasteData.hash,
            pasteData.size,
            pasteData.pasteAppearItem?.hash,
            pasteData.pasteAppearItem?.size,
            previewIdentity,
            exposePreview,
        ) {
            mutableStateOf("")
        }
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
            sidePasteAccessibleTitle(displayTitle, if (exposePreview) accessiblePreview.value else ""),
        )
    val fidelityTag =
        when (index) {
            0 -> "uios.paste-card-0"
            1 -> "uios.paste-card-1"
            2 -> "uios.paste-card-2"
            else -> null
        }

    LaunchedEffect(requestFocus, isCurrentItemVisible, focusRequestEpoch) {
        if (requestFocus && isCurrentItemVisible) {
            if (!isFocused || focusRequestEpoch != lastHandledFocusEpoch) {
                lastHandledFocusEpoch = focusRequestEpoch
                focusRequester.requestFocus()
            }
        }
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

    val targetBorderWidth =
        resolveSidePasteCardBorderWidth(
            selected = selected,
            isFocused = isFocused,
            suppressSelectionBorder = suppressSelectionBorder,
        )
    val animatedBorderWidth by animateDpAsState(
        targetValue = targetBorderWidth,
        animationSpec =
            if (reducedMotion) {
                snap()
            } else {
                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 520f)
            },
    )
    val targetBorderColor =
        resolveSidePasteCardBorderColor(
            selected = selected,
            isFocused = isFocused,
            suppressSelectionBorder = suppressSelectionBorder,
            focusRingColor = AppUIColors.searchFocusRing,
            defaultDividerColor = AppUIColors.searchDivider,
        )
    val animatedBorderColor by animateColorAsState(
        targetValue = targetBorderColor,
        animationSpec =
            if (reducedMotion) {
                snap()
            } else {
                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 520f)
            },
    )
    val selectionTintAlpha by animateFloatAsState(
        targetValue = if (selected && contrast == null) 0.10f else 0f,
        animationSpec =
            if (reducedMotion) {
                snap()
            } else {
                spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 520f)
            },
    )

    Row(
        modifier =
            Modifier
                .then(
                    if (runtimeTarget == "macos" && macDecision != null) {
                        Modifier.onGloballyPositioned { macDecisionAnchor = it.boundsInWindow() }
                    } else {
                        Modifier
                    },
                ).hoverable(dragInteractionSource)
                .size(appSizeValue.sidePasteSize)
                .clip(SearchShelfShapes.card)
                .testTag(shelfRuntimeTag("card", runtimeTarget))
                .semantics(mergeDescendants = true) {
                    this.selected = selected
                    contentDescription = accessibleName
                    role = Role.Button
                    onClick(label = accessibleName) {
                        onPress(false)
                        true
                    }
                }.onKeyEvent { event ->
                    if (shouldSelectSidePasteItem(event.type, event.key)) {
                        onPress(event.isShiftPressed)
                        true
                    } else {
                        false
                    }
                }.focusRequester(focusRequester)
                .onFocusChanged { focusState ->
                    if (focusState.isFocused && !isFocused) onFocused()
                    isFocused = focusState.isFocused
                }.focusable()
                // Keep tap/double-tap recognition upstream of the asynchronously attached
                // dragAndDropSource so hover-time transferable preparation cannot detach or
                // cancel an in-flight double click between tap 1 and tap 2.
                .sidePasteItemGestures(pasteData.id, onPress, onDoubleTap)
                .then(dragSourceModifier)
                .border(
                    width = animatedBorderWidth,
                    // Highlight the selected item the same way whether the search input or the
                    // paste list holds focus: while typing, the first match is the candidate that
                    // Enter will paste, so it must read as clearly selected rather than a faint
                    // preview. Keyboard focus and selection both honor SearchShelfStrokes.cardSelected
                    // (3dp), and when the shelf-level sliding selection overlay is active for single
                    // select it owns the gliding 3dp frame cleanly without double-border ghosting.
                    color = animatedBorderColor,
                    shape = SearchShelfShapes.card,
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
                                if (selectionTintAlpha > 0.001f) {
                                    AppUIColors.searchPrimary.copy(alpha = selectionTintAlpha)
                                } else {
                                    Color.Transparent
                                },
                            ),
                ) {
                    PasteContextMenuView(
                        items = pasteMenuService.sidePasteMenuItemsProvider(this@SidePasteItemView),
                    ) {
                        CompositionLocalProvider(
                            LocalSidePasteCardSelected provides selected,
                            LocalSidePasteAccessiblePreview provides accessiblePreview.takeIf { exposePreview },
                        ) {
                            key(pasteData.id, pasteData.hash, pasteData.size, previewIdentity) {
                                pasteData.pasteContent()
                            }
                        }
                    }
                }
            }

            // Top-edge focus beacon pill highlighting the active card on the recall shelf.
            val beaconProgress by animateFloatAsState(
                targetValue = if (selected) 1f else 0f,
                animationSpec =
                    if (reducedMotion) {
                        snap()
                    } else {
                        spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = 520f)
                    },
            )
            if (beaconProgress > 0.01f) {
                Box(
                    modifier =
                        Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 1.dp)
                            .width(42.dp)
                            .height(3.dp)
                            .graphicsLayer {
                                alpha = beaconProgress
                                scaleX = 0.5f + 0.5f * beaconProgress
                            }.background(
                                color = AppUIColors.searchFocusRing,
                                shape = CircleShape,
                            ),
                )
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
    if (runtimeTarget == "macos" && macDecision != null) {
        MacShelfDecisionPopupForCard(pasteData, macDecisionAnchor) { focusRequester.requestFocus() }
    }
}

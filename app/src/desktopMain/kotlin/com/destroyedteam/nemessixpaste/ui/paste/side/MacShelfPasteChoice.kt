package com.destroyedteam.nemessixpaste.ui.paste.side

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.destroyedteam.nemessixpaste.i18n.Copywriter
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.MacShelfChoiceReason
import com.destroyedteam.nemessixpaste.paste.MacShelfPasteChoiceState
import com.destroyedteam.nemessixpaste.paste.MacShelfPasteDecisionController
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.ui.paste.side.preview.macShelfAccessibleSummary
import com.destroyedteam.nemessixpaste.ui.search.side.LocalShelfRuntimeTarget
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import org.koin.compose.koinInject
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.HierarchyEvent
import javax.swing.JPanel
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

internal val LocalMacShelfPasteDecisionController = staticCompositionLocalOf<MacShelfPasteDecisionController?> { null }

internal data class MacShelfPopupGeometry(
    val card: IntRect,
    val workArea: IntRect,
    val shelfTop: Int = 0,
)

internal data class MacShelfPopupPlacement(
    val offset: IntOffset,
    val arrowCenter: Int,
)

/** Actual operated card, not index zero. All coordinates share the parent content's pixel space. */
internal fun macShelfPopupPlacement(
    geometry: MacShelfPopupGeometry,
    popupSize: IntSize,
    gap: Int,
    arrowHeight: Int,
    margin: Int,
): MacShelfPopupPlacement {
    val minX = geometry.workArea.left + margin
    val maxX = (geometry.workArea.right - margin - popupSize.width).coerceAtLeast(minX)
    val x = geometry.card.left.coerceIn(minX, maxX)
    val minY = geometry.workArea.top + margin
    val maxY = (geometry.workArea.bottom - margin - popupSize.height).coerceAtLeast(minY)
    val y = (geometry.shelfTop - gap - popupSize.height + arrowHeight).coerceIn(minY, maxY)
    val arrow = (geometry.card.center.x - x).coerceIn(margin, (popupSize.width - margin).coerceAtLeast(margin))
    return MacShelfPopupPlacement(IntOffset(x, y), arrow)
}

/** Called on layout/window move/resize, not by a render predicate or a polling loop. */
private fun popupGeometry(
    owner: Window?,
    card: Rect,
    density: Float,
    fallback: IntSize,
): MacShelfPopupGeometry {
    val bounds = owner?.graphicsConfiguration?.bounds
    val area =
        if (owner != null && bounds != null) {
            val insets = Toolkit.getDefaultToolkit().getScreenInsets(owner.graphicsConfiguration)
            IntRect(
                ((bounds.x + insets.left - owner.x) * density).roundToInt(),
                ((bounds.y + insets.top - owner.y) * density).roundToInt(),
                ((bounds.x + bounds.width - insets.right - owner.x) * density).roundToInt(),
                ((bounds.y + bounds.height - insets.bottom - owner.y) * density).roundToInt(),
            )
        } else {
            IntRect(0, 0, fallback.width, fallback.height)
        }
    return MacShelfPopupGeometry(
        IntRect(card.left.roundToInt(), card.top.roundToInt(), card.right.roundToInt(), card.bottom.roundToInt()),
        area,
    )
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun MacShelfDecisionPopupForCard(
    data: PasteData,
    card: Rect?,
    restoreCardFocus: () -> Unit,
) {
    if (LocalShelfRuntimeTarget.current != "macos") return
    val controller = LocalMacShelfPasteDecisionController.current ?: return
    val state by controller.state.collectAsState()
    val active = state?.takeIf { it.entryId == data.id && controller.showsChoice(it, data) } ?: return
    if (card == null) return
    val copywriter = koinInject<GlobalCopywriter>()
    val owner = LocalAwtWindow.current
    val density = LocalDensity.current.density
    val fallback = LocalWindowInfo.current.containerSize
    var geometry by remember(active.requestId) { mutableStateOf<MacShelfPopupGeometry?>(null) }
    DisposableEffect(owner, card, density, fallback, active.requestId) {
        fun update() {
            geometry = popupGeometry(owner, card, density, fallback)
        }
        update()
        val listener =
            object : ComponentAdapter() {
                override fun componentMoved(e: ComponentEvent) = update()

                override fun componentResized(e: ComponentEvent) = update()
            }
        owner?.addComponentListener(listener)
        onDispose { owner?.removeComponentListener(listener) }
    }
    DisposableEffect(active.requestId) {
        onDispose { controller.cancel(active.requestId) } // COMMITTING explicitly ignores Popup disposal.
    }
    val currentGeometry = geometry ?: return
    var arrowCenter by remember(active.requestId) { mutableIntStateOf(113) }
    val position =
        remember(currentGeometry, density) {
            object : PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: IntRect,
                    windowSize: IntSize,
                    layoutDirection: LayoutDirection,
                    popupContentSize: IntSize,
                ): IntOffset {
                    val placement =
                        macShelfPopupPlacement(
                            currentGeometry,
                            popupContentSize,
                            (12 * density).roundToInt(),
                            (
                                7 *
                                    density
                            ).roundToInt(),
                            (12 * density).roundToInt(),
                        )
                    arrowCenter = placement.arrowCenter
                    return placement.offset
                }
            }
        }
    Popup(
        popupPositionProvider = position,
        onDismissRequest = { controller.cancel(active.requestId) },
        properties =
            PopupProperties(
                focusable = true,
                dismissOnBackPress = false,
                dismissOnClickOutside = true,
                clippingEnabled = false,
                usePlatformDefaultWidth = false,
                usePlatformInsets = false,
                consumePointerInputOutside = false,
            ),
    ) {
        Column {
            if (owner != null) {
                // No window enumeration or title/type guessing. The actual content's native
                // ancestor identifies THIS Popup; a same-window layer needs no passive-loss guard.
                SwingPanel(
                    factory = {
                        JPanel().apply {
                            isOpaque = false

                            fun register() {
                                val popup = SwingUtilities.getWindowAncestor(this) ?: return
                                controller.registerOwnedPopup(active.requestId, owner, popup)
                            }
                            addHierarchyListener { event ->
                                if (event.changeFlags and
                                    (HierarchyEvent.PARENT_CHANGED or HierarchyEvent.SHOWING_CHANGED).toLong() !=
                                    0L
                                ) {
                                    register()
                                }
                            }
                            register()
                        }
                    },
                    modifier = Modifier.size(0.dp),
                )
            }
            MacShelfPasteChoiceBody(active, copywriter, onCancel = { restore ->
                if (controller.cancel(active.requestId) && restore) restoreCardFocus()
            }, onConfirm = { controller.confirm(active.requestId) })
            val color = AppUIColors.searchCardBackground
            Canvas(Modifier.width(470.dp).height(7.dp)) {
                val path =
                    Path().apply {
                        moveTo(arrowCenter - 6.dp.toPx(), 0f)
                        lineTo(arrowCenter.toFloat(), size.height)
                        lineTo(
                            arrowCenter + 6.dp.toPx(),
                            0f,
                        )
                        close()
                    }
                drawPath(path, color)
            }
        }
    }
}

internal data class MacShelfChoiceCopy(
    val title: String,
    val description: String,
    val warning: String,
    val confirm: String,
)

internal fun macShelfChoiceCopy(
    state: MacShelfPasteChoiceState,
    copywriter: Copywriter,
): MacShelfChoiceCopy {
    val suffix =
        when (state.reason) {
            MacShelfChoiceReason.EXPLICIT_PLAIN -> "explicit"
            MacShelfChoiceReason.VERIFIED_RISK -> if (state.receiverIsPlainOnly) "risk" else "explicit"
            MacShelfChoiceReason.NO_PLAIN -> "no_plain"
            MacShelfChoiceReason.NO_COMPATIBLE -> "no_compatible"
            MacShelfChoiceReason.PREPARATION_FAILED -> "unavailable"
            MacShelfChoiceReason.STALE_TARGET -> "stale"
        }
    return MacShelfChoiceCopy(
        copywriter.getText("paste_choice_mac_${suffix}_title"),
        copywriter.getText("paste_choice_mac_${suffix}_description"),
        copywriter.getText(
            if (state.reason ==
                MacShelfChoiceReason.VERIFIED_RISK
            ) {
                "paste_choice_mac_evidence"
            } else {
                "paste_choice_mac_once"
            },
        ),
        copywriter.getText(
            when (state.reason) {
                MacShelfChoiceReason.NO_PLAIN -> "paste_choice_mac_no_text"
                MacShelfChoiceReason.NO_COMPATIBLE -> "paste_choice_mac_no_way"
                else -> "paste_choice_mac_confirm"
            },
        ),
    )
}

/** Actual production content, also rendered/key-tested by ImageComposeScene without native windows. */
@Composable
internal fun MacShelfPasteChoiceBody(
    state: MacShelfPasteChoiceState,
    copywriter: Copywriter,
    onCancel: (Boolean) -> Unit,
    onConfirm: () -> Unit,
) {
    if (LocalShelfRuntimeTarget.current != "macos") return
    val copy = macShelfChoiceCopy(state, copywriter)
    val cancelFocus = remember(state.requestId) { FocusRequester() }
    val confirmFocus = remember(state.requestId) { FocusRequester() }
    var confirmFocused by remember(state.requestId) { mutableStateOf(false) }
    LaunchedEffect(state.requestId, state.canConfirm) { if (!state.committing) cancelFocus.requestFocus() }
    val summary = state.summary?.let { macShelfAccessibleSummary(it, it.attachments.size, copywriter) }.orEmpty()
    Surface(
        modifier =
            Modifier
                .width(470.dp)
                .heightIn(min = 178.dp)
                .testTag("uios.mac-compatibility.dialog")
                .semantics {
                    paneTitle = copy.title
                    stateDescription = summary
                }.onPreviewKeyEvent { event ->
                    val controlKey =
                        event.key in
                            listOf(
                                Key.Escape,
                                Key.Enter,
                                Key.NumPadEnter,
                                Key.Tab,
                                Key.DirectionLeft,
                                Key.DirectionRight,
                                Key.DirectionUp,
                                Key.DirectionDown,
                            )
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent controlKey
                    when (event.key) {
                        Key.Escape -> {
                            if (!state.committing) onCancel(true)
                            true
                        }
                        Key.Enter, Key.NumPadEnter -> {
                            if (!state.committing) {
                                if (confirmFocused &&
                                    state.canConfirm
                                ) {
                                    onConfirm()
                                } else {
                                    onCancel(true)
                                }
                            }
                            true
                        }
                        Key.Tab -> {
                            if (!state.committing) {
                                if (state.canConfirm &&
                                    !confirmFocused
                                ) {
                                    confirmFocus.requestFocus()
                                } else {
                                    cancelFocus.requestFocus()
                                }
                            }
                            true
                        }
                        Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown -> true
                        else -> false
                    }
                },
        shape = RoundedCornerShape(12.dp),
        color = AppUIColors.searchCardBackground,
        contentColor = AppUIColors.searchOnSurface,
        border = BorderStroke(1.dp, AppUIColors.searchDivider),
        shadowElevation = 10.dp,
    ) {
        Column(Modifier.padding(18.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Surface(
                    Modifier.size(34.dp),
                    shape = RoundedCornerShape(9.dp),
                    color = AppUIColors.searchFieldBackground,
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                    ) { Text("↳", color = AppUIColors.searchSecondary, fontSize = 22.sp) }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        copy.title,
                        Modifier.testTag("uios.mac-compatibility.title").semantics {
                            heading()
                        },
                        color = AppUIColors.searchOnSurface,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.height(5.dp))
                    Text(
                        copy.description,
                        Modifier.testTag("uios.mac-compatibility.description"),
                        color = AppUIColors.searchSecondary,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                copy.warning,
                Modifier.testTag("uios.mac-compatibility.warning"),
                color = AppUIColors.searchSecondary,
                fontSize = 11.sp,
                lineHeight = 18.sp,
            )
            Spacer(Modifier.height(17.dp))
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    OutlinedButton(
                        onClick = { onCancel(true) },
                        enabled = !state.committing,
                        modifier =
                            Modifier
                                .width(
                                    78.dp,
                                ).heightIn(
                                    min = 34.dp,
                                ).testTag("uios.mac-compatibility.cancel")
                                .focusRequester(cancelFocus)
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        confirmFocused =
                                            false
                                    }
                                },
                        shape = RoundedCornerShape(7.dp),
                        border = BorderStroke(1.dp, AppUIColors.searchDivider),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                containerColor = AppUIColors.searchCardBackground,
                                contentColor = AppUIColors.searchOnSurface,
                            ),
                        contentPadding =
                            androidx.compose.foundation.layout
                                .PaddingValues(0.dp),
                    ) {
                        Text(
                            copywriter.getText("cancel"),
                            Modifier.widthIn(max = 76.dp),
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            textAlign = TextAlign.Center,
                        )
                    }
                    OutlinedButton(
                        onClick = onConfirm,
                        enabled = state.canConfirm && !state.committing,
                        modifier =
                            Modifier
                                .width(
                                    110.dp,
                                ).heightIn(
                                    min = 34.dp,
                                ).testTag("uios.mac-compatibility.confirm")
                                .focusRequester(confirmFocus)
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        confirmFocused =
                                            true
                                    }
                                },
                        shape = RoundedCornerShape(7.dp),
                        border = BorderStroke(2.dp, AppUIColors.searchPrimary),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                containerColor = AppUIColors.searchCardBackground,
                                contentColor = AppUIColors.searchOnSurface,
                            ),
                        contentPadding =
                            androidx.compose.foundation.layout
                                .PaddingValues(0.dp),
                    ) {
                        Text(
                            copy.confirm,
                            Modifier.widthIn(max = 106.dp).testTag("uios.mac-compatibility.confirm-label"),
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                            textAlign = TextAlign.Center,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

package com.destroyedteam.nemessixpaste.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Auto_awesome
import com.composables.icons.materialsymbols.rounded.Close
import com.composables.icons.materialsymbols.rounded.Edit
import com.composables.icons.materialsymbols.rounded.Stacks
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager.BubbleWindowTab
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.platform.windows.applyWindowsDwmWindowChrome
import com.destroyedteam.nemessixpaste.ui.DesktopContext.BubbleWindowContext
import com.destroyedteam.nemessixpaste.ui.model.PasteSearchViewModel
import com.destroyedteam.nemessixpaste.ui.model.PasteSelectionViewModel
import com.destroyedteam.nemessixpaste.ui.paste.PasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.createPasteDataScope
import com.destroyedteam.nemessixpaste.ui.paste.edit.PasteHtmlEditContentView
import com.destroyedteam.nemessixpaste.ui.paste.edit.PasteTextEditContentView
import com.destroyedteam.nemessixpaste.ui.paste.inspector.BigBangContentView
import com.destroyedteam.nemessixpaste.ui.paste.inspector.SubItemInspectorView
import com.destroyedteam.nemessixpaste.utils.getPlatformUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

/**
 * A bubble shape: rounded rectangle body with a triangular tail at the bottom,
 * pointing downward toward the search window.
 *
 * @param tailCenterFraction horizontal position of the tail center as a fraction of
 *   the bubble width (0.0 = left edge, 1.0 = right edge, 0.5 = centered).
 *   Clamped internally so the tail never overlaps the rounded corners.
 */
private class BubbleShape(
    private val cornerRadiusDp: Dp,
    private val tailWidthDp: Dp,
    private val tailHeightDp: Dp,
    private val tailCenterFraction: Float = 0.5f,
) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val cr = with(density) { cornerRadiusDp.toPx() }
        val tw = with(density) { tailWidthDp.toPx() }
        val th = with(density) { tailHeightDp.toPx() }
        val bodyBottom = size.height - th
        val w = size.width
        val halfTail = tw / 2f
        // Clamp tail center so it never overlaps the rounded corners
        val cx = (w * tailCenterFraction).coerceIn(cr + halfTail, w - cr - halfTail)

        val path =
            Path().apply {
                // Top-left corner
                moveTo(cr, 0f)
                lineTo(w - cr, 0f)
                // Top-right corner
                arcTo(Rect(w - 2 * cr, 0f, w, 2 * cr), 270f, 90f, false)
                // Right edge down
                lineTo(w, bodyBottom - cr)
                // Bottom-right corner
                arcTo(Rect(w - 2 * cr, bodyBottom - 2 * cr, w, bodyBottom), 0f, 90f, false)
                // Bottom edge, right of tail
                lineTo(cx + halfTail, bodyBottom)
                // Tail: right side → tip → left side
                lineTo(cx, size.height)
                lineTo(cx - halfTail, bodyBottom)
                // Bottom edge, left of tail
                lineTo(cr, bodyBottom)
                // Bottom-left corner
                arcTo(Rect(0f, bodyBottom - 2 * cr, 2 * cr, bodyBottom), 90f, 90f, false)
                // Left edge up
                lineTo(0f, cr)
                // Top-left corner
                arcTo(Rect(0f, 0f, 2 * cr, 2 * cr), 180f, 90f, false)
                close()
            }

        return Outline.Generic(path)
    }
}

@Composable
fun BubbleWindow(windowIcon: Painter?) {
    val appWindowManager = koinInject<DesktopAppWindowManager>()
    val pasteDao = koinInject<PasteDao>()
    val pasteSearchViewModel = koinInject<PasteSearchViewModel>()
    val pasteSelectionViewModel = koinInject<PasteSelectionViewModel>()
    val platform = getPlatformUtils().platform
    val appSizeValue = LocalDesktopAppSizeValueState.current
    val density = LocalDensity.current

    val bubbleWindowInfo by appWindowManager.bubbleWindowInfo.collectAsState()
    val searchWindowInfo by appWindowManager.searchWindowInfo.collectAsState()
    val searchResults by pasteSearchViewModel.searchResults.collectAsState()

    val isMac = remember { platform.isMacos() }
    val isWindows = remember { platform.isWindows() }
    val isCurrentThemeDark = LocalThemeState.current.isCurrentThemeDark

    val bubbleBodySize =
        if (bubbleWindowInfo.initialTab == BubbleWindowTab.EDIT) {
            appSizeValue.bubbleBodySize
        } else {
            DpSize(
                width = maxOf(appSizeValue.bubbleBodySize.width, 580.dp),
                height = maxOf(appSizeValue.bubbleBodySize.height, 440.dp),
            )
        }
    val bubbleTailHeight = if (isWindows) 0.dp else appSizeValue.bubbleTailHeight
    val windowSize = DpSize(bubbleBodySize.width, bubbleBodySize.height + bubbleTailHeight)
    val gap = 4.dp

    val logger = remember { KotlinLogging.logger("BubbleWindow") }
    val ignoreFocusLoss = remember { AtomicBoolean(true) }

    // Reactively track the target item's center-X in SearchWindow coordinates (Dp).
    // Reads LazyListState.layoutInfo which is snapshot state → recomposes on scroll.
    val itemCenterXInSearchWindow: Dp? by remember(bubbleWindowInfo.pasteId) {
        derivedStateOf {
            if (!bubbleWindowInfo.show) return@derivedStateOf null
            val listState = pasteSelectionViewModel.searchListState ?: return@derivedStateOf null

            val index = searchResults.indexOfFirst { it.id == bubbleWindowInfo.pasteId }
            if (index < 0) return@derivedStateOf null

            val itemInfo =
                listState.layoutInfo.visibleItemsInfo.find { it.index == index }
                    ?: return@derivedStateOf null

            // Each LazyRow slot = [Spacer(sideSearchPaddingSize)] [Card(sidePasteSize)]
            // Card center = slot offset + paddingSize + cardWidth / 2
            with(density) {
                itemInfo.offset.toDp() +
                    appSizeValue.sideSearchPaddingSize +
                    appSizeValue.sidePasteSize.width / 2
            }
        }
    }

    // Tail center fraction: 0.5 = centered, shifts when bubble is clamped to screen edges
    var tailCenterFraction by remember { mutableStateOf(0.5f) }

    // Compute bubble position synchronously so the window starts at the correct location.
    // Also updates tailCenterFraction so the tail still points at the target item.
    fun computeBubblePosition(): WindowPosition {
        val searchPos = searchWindowInfo.state.position
        val searchWidth = searchWindowInfo.state.size.width
        val centerX = itemCenterXInSearchWindow
        val idealBubbleX =
            if (centerX != null) {
                searchPos.x + centerX - windowSize.width / 2
            } else {
                searchPos.x + (searchWidth - windowSize.width) / 2
            }
        // Clamp bubble X within the search window bounds
        val minX = searchPos.x
        val maxX = searchPos.x + searchWidth - windowSize.width
        val clampedBubbleX = idealBubbleX.coerceIn(minX, maxX)

        // Compute tail fraction: where should the tail point within the bubble?
        tailCenterFraction =
            if (centerX != null) {
                val itemScreenX = searchPos.x + centerX
                ((itemScreenX - clampedBubbleX) / windowSize.width).coerceIn(0.1f, 0.9f)
            } else {
                0.5f
            }

        val bubbleY =
            computeBubbleWindowY(
                searchWindowY = searchPos.y,
                bubbleWindowHeight = windowSize.height,
                gap = gap,
                sideSearchTopBarHeight = appSizeValue.sideSearchTopBarHeight,
                isLinux = platform.isLinux(),
            )
        return WindowPosition(x = clampedBubbleX, y = bubbleY)
    }

    val windowState =
        remember {
            WindowState(
                size = windowSize,
                position = computeBubblePosition(),
            )
        }

    // Auto-hide when the target item scrolls out of view
    LaunchedEffect(itemCenterXInSearchWindow, bubbleWindowInfo.show) {
        if (bubbleWindowInfo.show && itemCenterXInSearchWindow == null) {
            // Small delay to avoid flicker during fast scroll
            delay(100.milliseconds)
            if (pasteSelectionViewModel.searchListState
                    ?.layoutInfo
                    ?.visibleItemsInfo
                    ?.none { it.index == searchResults.indexOfFirst { r -> r.id == bubbleWindowInfo.pasteId } } == true
            ) {
                appWindowManager.hideBubbleWindow()
            }
        }
    }

    // Reactively update position when item scrolls horizontally
    LaunchedEffect(searchWindowInfo, bubbleWindowInfo.show, itemCenterXInSearchWindow) {
        if (bubbleWindowInfo.show) {
            windowState.position = computeBubblePosition()
            windowState.size = windowSize
        }
    }

    LaunchedEffect(bubbleWindowInfo.show) {
        if (bubbleWindowInfo.show) {
            ignoreFocusLoss.set(true)
            appWindowManager.focusBubbleWindow()
            delay(1000.milliseconds)
        }
        ignoreFocusLoss.set(false)
    }

    Window(
        onCloseRequest = {
            appWindowManager.hideBubbleWindow()
        },
        visible = bubbleWindowInfo.show,
        state = windowState,
        title = appWindowManager.bubbleWindowTitle,
        icon = windowIcon,
        alwaysOnTop = true,
        undecorated = true,
        transparent = !isWindows,
        resizable = false,
    ) {
        if (isMac) {
            MacAcrylicEffect(window = this.window)
        } else if (isWindows) {
            LaunchedEffect(window, isCurrentThemeDark, bubbleWindowInfo.show) {
                applyWindowsDwmWindowChrome(window, isDark = isCurrentThemeDark)
            }
        }

        DisposableEffect(Unit) {
            appWindowManager.bubbleComposeWindow = window

            val windowListener =
                object : WindowAdapter() {
                    override fun windowGainedFocus(e: WindowEvent) {
                        logger.info { "Bubble window gained focus" }
                    }

                    override fun windowLostFocus(e: WindowEvent) {
                        if (ignoreFocusLoss.get()) {
                            logger.info { "Ignored focus loss during startup grace period" }
                            return
                        }

                        logger.info { "Bubble window lost focus" }
                        val oppositeWindow = e.oppositeWindow
                        val isSearchWindow = oppositeWindow == appWindowManager.searchComposeWindow
                        val isMainWindow = oppositeWindow == appWindowManager.mainComposeWindow
                        if (!isSearchWindow && !isMainWindow) {
                            appWindowManager.hideBubbleWindow()
                        }
                    }
                }

            window.addWindowFocusListener(windowListener)

            onDispose {
                window.removeWindowFocusListener(windowListener)
                appWindowManager.bubbleComposeWindow = null
            }
        }

        BubbleWindowContext {
            BubbleWindowContent(
                pasteId = bubbleWindowInfo.pasteId,
                initialTab = bubbleWindowInfo.initialTab,
                overrideText = bubbleWindowInfo.overrideText,
                pasteDao = pasteDao,
                onEscape = { appWindowManager.hideBubbleWindow() },
                tailCenterFraction = tailCenterFraction,
                isWindows = isWindows,
            )
        }
    }
}

@Composable
private fun BubbleWindowContent(
    pasteId: Long,
    initialTab: BubbleWindowTab,
    overrideText: String?,
    pasteDao: PasteDao,
    onEscape: () -> Unit,
    tailCenterFraction: Float,
    isWindows: Boolean,
) {
    val appSizeValue = LocalDesktopAppSizeValueState.current
    val copywriter = koinInject<GlobalCopywriter>()
    val extractor = koinInject<SubItemExtractorService>()

    var pasteData by remember(pasteId) { mutableStateOf<PasteData?>(null) }
    var loading by remember(pasteId) { mutableStateOf(true) }
    var activeTab by remember(pasteId, initialTab, overrideText) { mutableStateOf(initialTab) }
    var dynamicBigBangText by remember(pasteId, overrideText) { mutableStateOf(overrideText) }

    LaunchedEffect(pasteId) {
        if (pasteId > 0) {
            pasteData = pasteDao.getNoDeletePasteData(pasteId)
        }
        loading = false
    }

    val cornerRadius = appSizeValue.bubbleCornerRadius
    val tailHeight = if (isWindows) 0.dp else appSizeValue.bubbleTailHeight
    val shape: Shape =
        remember(tailCenterFraction) {
            BubbleShape(cornerRadius, appSizeValue.bubbleTailWidth, tailHeight, tailCenterFraction)
        }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.key == Key.Escape && keyEvent.type == KeyEventType.KeyDown) {
                        onEscape()
                        true
                    } else {
                        false
                    }
                }.then(if (isWindows) Modifier else Modifier.clip(shape))
                .background(MaterialTheme.colorScheme.surface),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(bottom = tailHeight)
                    .padding(10.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (loading) {
                CircularProgressIndicator()
            } else {
                val data = pasteData
                if (data != null) {
                    val pasteType = data.getType()
                    val canEdit = pasteType.isText() || pasteType.isHtml()
                    val bigBangText =
                        remember(data.id, data.hash, dynamicBigBangText) {
                            dynamicBigBangText?.takeIf(String::isNotBlank) ?: extractor.extractTextForBigBang(data)
                        }
                    val canBigBang = !bigBangText.isNullOrBlank()
                    val subItemCount =
                        remember(data.id, data.hash) {
                            extractor.extractAll(data).size
                        }
                    val canInspect = subItemCount > 0

                    val resolvedTab =
                        when (activeTab) {
                            BubbleWindowTab.EDIT ->
                                when {
                                    canEdit -> BubbleWindowTab.EDIT
                                    canBigBang -> BubbleWindowTab.BIG_BANG
                                    else -> BubbleWindowTab.SUB_ITEMS
                                }
                            BubbleWindowTab.BIG_BANG ->
                                when {
                                    canBigBang -> BubbleWindowTab.BIG_BANG
                                    canInspect -> BubbleWindowTab.SUB_ITEMS
                                    else -> BubbleWindowTab.EDIT
                                }
                            BubbleWindowTab.SUB_ITEMS ->
                                when {
                                    canInspect -> BubbleWindowTab.SUB_ITEMS
                                    canBigBang -> BubbleWindowTab.BIG_BANG
                                    else -> BubbleWindowTab.EDIT
                                }
                        }

                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        // Unified top mode bar: switch effortlessly between Edit / Split Words / Extract
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (canEdit) {
                                BubbleModeTabPill(
                                    label = copywriter.getText("edit"),
                                    icon = MaterialSymbols.Rounded.Edit,
                                    selected = resolvedTab == BubbleWindowTab.EDIT,
                                    onClick = { activeTab = BubbleWindowTab.EDIT },
                                )
                            }
                            if (canBigBang) {
                                BubbleModeTabPill(
                                    label = copywriter.getText("split_words"),
                                    icon = MaterialSymbols.Rounded.Auto_awesome,
                                    selected = resolvedTab == BubbleWindowTab.BIG_BANG,
                                    onClick = { activeTab = BubbleWindowTab.BIG_BANG },
                                )
                            }
                            if (canInspect) {
                                BubbleModeTabPill(
                                    label = "${copywriter.getText("inspect_and_extract")} ($subItemCount)",
                                    icon = MaterialSymbols.Rounded.Stacks,
                                    selected = resolvedTab == BubbleWindowTab.SUB_ITEMS,
                                    onClick = { activeTab = BubbleWindowTab.SUB_ITEMS },
                                )
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            IconButton(
                                onClick = onEscape,
                                modifier = Modifier.size(26.dp),
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Close,
                                    contentDescription = copywriter.getText("cancel"),
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }

                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            when (resolvedTab) {
                                BubbleWindowTab.EDIT -> {
                                    val scope: PasteDataScope? = createPasteDataScope(data)
                                    if (scope != null) {
                                        when {
                                            pasteType.isText() -> scope.PasteTextEditContentView()
                                            pasteType.isHtml() -> scope.PasteHtmlEditContentView()
                                        }
                                    }
                                }
                                BubbleWindowTab.BIG_BANG -> {
                                    BigBangContentView(
                                        sourceText = bigBangText.orEmpty(),
                                        fromSearchWindow = true,
                                    )
                                }
                                BubbleWindowTab.SUB_ITEMS -> {
                                    SubItemInspectorView(
                                        pasteData = data,
                                        onOpenBigBangWithText = { extractedText ->
                                            dynamicBigBangText = extractedText
                                            activeTab = BubbleWindowTab.BIG_BANG
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BubbleModeTabPill(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color =
            if (selected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
            },
        border =
            BorderStroke(
                1.dp,
                if (selected) {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                },
            ),
        modifier =
            Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint =
                    if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                fontSize = 11.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color =
                    if (selected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
            )
        }
    }
}

/**
 * Computes the vertical screen position of [BubbleWindow] above `SearchWindow`.
 *
 * On Linux (XWayland / GNOME Mutter), two `alwaysOnTop` windows stack by active
 * focus; overlapping `SearchWindow`'s top bar allows `SearchWindow` to obscure
 * the editor's bottom `Cancel` / `Save` controls. Place the bubble cleanly
 * above `SearchWindow` on Linux while preserving macOS/Windows overlap.
 */
internal fun computeBubbleWindowY(
    searchWindowY: Dp,
    bubbleWindowHeight: Dp,
    gap: Dp,
    sideSearchTopBarHeight: Dp,
    isLinux: Boolean,
): Dp {
    val overlap = if (isLinux) 0.dp else sideSearchTopBarHeight
    return (searchWindowY - bubbleWindowHeight - gap + overlap).coerceAtLeast(0.dp)
}

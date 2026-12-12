package com.destroyedteam.nemessixpaste.ui.paste.inspector

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Archive
import com.composables.icons.materialsymbols.rounded.Article
import com.composables.icons.materialsymbols.rounded.Auto_awesome
import com.composables.icons.materialsymbols.rounded.Check
import com.composables.icons.materialsymbols.rounded.Code
import com.composables.icons.materialsymbols.rounded.Content_paste
import com.composables.icons.materialsymbols.rounded.Docs
import com.composables.icons.materialsymbols.rounded.Document_scanner
import com.composables.icons.materialsymbols.rounded.Download
import com.composables.icons.materialsymbols.rounded.Exit_to_app
import com.composables.icons.materialsymbols.rounded.Image
import com.composables.icons.materialsymbols.rounded.Link
import com.composables.icons.materialsymbols.rounded.Title
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.DesktopPasteMenuService
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.extract.ExtractedSubItem
import com.destroyedteam.nemessixpaste.paste.extract.SubItemKind
import com.destroyedteam.nemessixpaste.paste.extract.SubItemPayload
import com.destroyedteam.nemessixpaste.ui.LocalThemeState
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

private val SubItemEaseOut = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

private enum class SubItemFilter {
    ALL,
    IMAGES,
    FILES,
    TEXT,
    LINKS,
}

@Composable
fun SubItemInspectorView(
    pasteData: PasteData,
    onOpenBigBangWithText: (String) -> Unit,
    fromSearchWindow: Boolean = false,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val inspectorCache = koinInject<InspectorAnalysisCache>()
    val menuService = koinInject<DesktopPasteMenuService>()
    val appWindowManager = koinInject<DesktopAppWindowManager>()

    val cachedSubItems =
        remember(pasteData.id, pasteData.hash) {
            inspectorCache.peekCard(pasteData.id, pasteData.hash)?.subItems
        }
    val subItems by produceState(initialValue = cachedSubItems.orEmpty(), pasteData.id, pasteData.hash) {
        if (cachedSubItems == null) {
            value = inspectorCache.getOrAnalyzeCard(pasteData).subItems
        }
    }

    SubItemInspectorPanel(
        subItems = subItems,
        copywriter = copywriter,
        onCopySubItems = { picked -> menuService.copyExtractedSubItems(picked) },
        // Never leave the SUB_ITEMS tab without a Paste affordance: paste the picked sub-items, or
        // the whole original item when nothing is picked (mirrors Big Bang's 0-selection behavior).
        onPasteSubItems = { picked ->
            if (picked.isNotEmpty()) {
                menuService.pasteExtractedSubItems(picked, fromSearchWindow = fromSearchWindow)
            } else if (fromSearchWindow) {
                menuService.quickPasteFromSearchWindow(pasteData)
            } else {
                menuService.quickPasteFromMainWindow(pasteData)
            }
            if (!fromSearchWindow) {
                appWindowManager.hideBubbleWindow()
            }
        },
        onPasteWholeItem = {
            if (fromSearchWindow) {
                menuService.quickPasteFromSearchWindow(pasteData)
            } else {
                menuService.quickPasteFromMainWindow(pasteData)
            }
            if (!fromSearchWindow) {
                appWindowManager.hideBubbleWindow()
            }
        },
        onSaveSubItemAs = { item -> menuService.saveSubItemAs(item) },
        onSaveSubItemsToFolder = { picked -> menuService.saveSubItemsToFolder(picked) },
        onOpenSubItem = { item -> menuService.openExtractedSubItem(item) },
        onSplitWordsText = onOpenBigBangWithText,
        onOcrAndSplitWords = { item ->
            menuService.ocrSubItemForBigBang(item, onResult = onOpenBigBangWithText)
        },
    )
}

@Composable
fun SubItemInspectorPanel(
    subItems: List<ExtractedSubItem>,
    copywriter: GlobalCopywriter,
    onCopySubItems: (List<ExtractedSubItem>) -> Unit,
    onPasteSubItems: (List<ExtractedSubItem>) -> Unit = {},
    onPasteWholeItem: (() -> Unit)? = null,
    onSaveSubItemAs: (ExtractedSubItem) -> Unit,
    onSaveSubItemsToFolder: (List<ExtractedSubItem>) -> Unit,
    onOpenSubItem: (ExtractedSubItem) -> Unit,
    onSplitWordsText: (String) -> Unit,
    onOcrAndSplitWords: (ExtractedSubItem) -> Unit,
) {
    val isDark = LocalThemeState.current.isCurrentThemeDark
    val reducedMotion = LocalSearchShelfReducedMotion.current
    var activeFilter by remember(subItems) { mutableStateOf(SubItemFilter.ALL) }
    var selectedIds by remember(subItems) { mutableStateOf(emptySet<String>()) }

    val filteredItems =
        remember(subItems, activeFilter) {
            when (activeFilter) {
                SubItemFilter.ALL -> subItems
                SubItemFilter.IMAGES -> subItems.filter { it.kind == SubItemKind.IMAGE }
                SubItemFilter.FILES ->
                    subItems.filter {
                        it.kind == SubItemKind.FILE || it.kind == SubItemKind.DIRECTORY
                    }
                SubItemFilter.TEXT ->
                    subItems.filter {
                        it.kind == SubItemKind.TEXT || it.kind == SubItemKind.HTML || it.kind == SubItemKind.RTF
                    }
                SubItemFilter.LINKS -> subItems.filter { it.kind == SubItemKind.LINK }
            }
        }

    val counts =
        remember(subItems) {
            mapOf(
                SubItemFilter.ALL to subItems.size,
                SubItemFilter.IMAGES to subItems.count { it.kind == SubItemKind.IMAGE },
                SubItemFilter.FILES to
                    subItems.count { it.kind == SubItemKind.FILE || it.kind == SubItemKind.DIRECTORY },
                SubItemFilter.TEXT to
                    subItems.count {
                        it.kind == SubItemKind.TEXT || it.kind == SubItemKind.HTML || it.kind == SubItemKind.RTF
                    },
                SubItemFilter.LINKS to subItems.count { it.kind == SubItemKind.LINK },
            )
        }

    // Hide redundant category filter pills when all items share a single category (e.g. 5 pure files)
    val distinctCategoryCount =
        remember(counts) {
            listOf(
                SubItemFilter.IMAGES,
                SubItemFilter.FILES,
                SubItemFilter.TEXT,
                SubItemFilter.LINKS,
            ).count { (counts[it] ?: 0) > 0 }
        }

    val effectiveTargetItems =
        remember(subItems, filteredItems, selectedIds) {
            if (selectedIds.isEmpty()) {
                filteredItems
            } else {
                subItems.filter { it.id in selectedIds }
            }
        }

    val listSurfaceColor =
        if (isDark) {
            Color(0xFF1A1D24).copy(alpha = 0.78f)
        } else {
            Color(0xFFF3F6FB)
        }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        // Minimal Filter + Select All bar (only show category filters when >= 2 categories exist)
        if (distinctCategoryCount >= 2 || subItems.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier =
                        Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (distinctCategoryCount >= 2) {
                        SubItemFilter.entries.forEach { filter ->
                            val count = counts[filter] ?: 0
                            if (filter == SubItemFilter.ALL || count > 0) {
                                val isSelected = activeFilter == filter
                                val pillBg by animateColorAsState(
                                    targetValue =
                                        if (isSelected) {
                                            AppUIColors.searchPrimary.copy(alpha = if (isDark) 0.18f else 0.11f)
                                        } else {
                                            Color.Transparent
                                        },
                                    animationSpec = tween(durationMillis = 120),
                                )
                                Box(
                                    modifier =
                                        Modifier
                                            .testTag("subitem_filter_${filter.name}")
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(pillBg)
                                            .clickable { activeFilter = filter }
                                            .padding(horizontal = 9.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = "${filterLabel(filter, copywriter)} $count",
                                        fontSize = 11.5.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                        color =
                                            if (isSelected) {
                                                if (isDark) Color(0xFF7CC0FF) else AppUIColors.searchPrimary
                                            } else {
                                                AppUIColors.searchSecondary
                                            },
                                    )
                                }
                            }
                        }
                    }
                }
                Text(
                    text = copywriter.getText("select_all"),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isDark) Color(0xFF60A5FA) else AppUIColors.searchPrimary,
                    modifier =
                        Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable {
                                val visibleIds = filteredItems.map { it.id }.toSet()
                                selectedIds =
                                    if (visibleIds.isNotEmpty() && visibleIds.all { it in selectedIds }) {
                                        selectedIds - visibleIds
                                    } else {
                                        selectedIds + visibleIds
                                    }
                            }.padding(horizontal = 6.dp, vertical = 3.dp),
                )
            }
        }

        // Clean Borderless List Canvas (zero box-in-box nesting)
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(listSurfaceColor),
        ) {
            if (filteredItems.isEmpty()) {
                Text(
                    text = copywriter.getText("empty"),
                    style = MaterialTheme.typography.bodySmall,
                    color = AppUIColors.searchSecondary,
                    modifier = Modifier.align(Alignment.Center),
                )
            } else {
                LazyColumn(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("subitem_list"),
                    contentPadding = PaddingValues(6.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    items(filteredItems, key = { it.id }) { item ->
                        SubItemRow(
                            item = item,
                            checked = item.id in selectedIds,
                            isDark = isDark,
                            reducedMotion = reducedMotion,
                            copywriter = copywriter,
                            onToggle = {
                                selectedIds =
                                    if (item.id in selectedIds) {
                                        selectedIds - item.id
                                    } else {
                                        selectedIds + item.id
                                    }
                            },
                            onCopy = { onCopySubItems(listOf(item)) },
                            onSaveAs = { onSaveSubItemAs(item) },
                            onOpen = { onOpenSubItem(item) },
                            onSplitWords = {
                                val text =
                                    when (val p = item.payload) {
                                        is SubItemPayload.TextContent -> p.text
                                        is SubItemPayload.RemoteUrl -> p.url
                                        else -> null
                                    }
                                if (!text.isNullOrBlank()) {
                                    onSplitWordsText(text)
                                }
                            },
                            onOcrAndSplit = { onOcrAndSplitWords(item) },
                        )
                    }
                }
            }
        }

        // Unified Clean Footer (no heavy divider line)
        val actionShape = RoundedCornerShape(9.dp)
        Row(
            modifier = Modifier.fillMaxWidth().height(34.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Text(
                text =
                    if (selectedIds.isEmpty()) {
                        "${copywriter.getText("all")} · ${filteredItems.size}"
                    } else {
                        "${selectedIds.size} / ${subItems.size}"
                    },
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
                color = AppUIColors.searchSecondary,
            )
            Spacer(modifier = Modifier.weight(1f))
            FilledTonalButton(
                onClick = { onCopySubItems(effectiveTargetItems) },
                enabled = effectiveTargetItems.isNotEmpty(),
                shape = actionShape,
                colors =
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor =
                            if (isDark) Color.White.copy(alpha = 0.08f) else AppUIColors.searchFieldBackground,
                        contentColor = AppUIColors.searchOnSurface,
                    ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp).testTag("subitem_copy_selected"),
            ) {
                Icon(MaterialSymbols.Rounded.Content_paste, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text =
                        if (selectedIds.isEmpty()) {
                            copywriter.getText("copy")
                        } else {
                            copywriter.getText("copy_selected")
                        },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            val pasteWholeOriginal =
                selectedIds.isEmpty() && activeFilter == SubItemFilter.ALL && onPasteWholeItem != null
            FilledTonalButton(
                onClick = {
                    if (pasteWholeOriginal) {
                        onPasteWholeItem.invoke()
                    } else if (effectiveTargetItems.isNotEmpty()) {
                        onPasteSubItems(effectiveTargetItems)
                    } else {
                        onPasteWholeItem?.invoke()
                    }
                },
                enabled = effectiveTargetItems.isNotEmpty() || onPasteWholeItem != null,
                shape = actionShape,
                colors =
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = AppUIColors.searchPrimary.copy(alpha = if (isDark) 0.22f else 0.14f),
                        contentColor = AppUIColors.searchOnSurface,
                    ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp).testTag("subitem_paste_selected"),
            ) {
                Icon(MaterialSymbols.Rounded.Content_paste, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = copywriter.getText("paste"),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Button(
                onClick = {
                    if (effectiveTargetItems.size == 1 && effectiveTargetItems.first().kind != SubItemKind.DIRECTORY) {
                        onSaveSubItemAs(effectiveTargetItems.first())
                    } else {
                        onSaveSubItemsToFolder(effectiveTargetItems)
                    }
                },
                enabled = effectiveTargetItems.isNotEmpty(),
                shape = actionShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = AppUIColors.searchPrimary,
                        contentColor = AppUIColors.searchOnPrimary,
                    ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                modifier = Modifier.height(32.dp).testTag("subitem_save_selected"),
            ) {
                Icon(MaterialSymbols.Rounded.Download, contentDescription = null, modifier = Modifier.size(14.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text =
                        if (selectedIds.isEmpty()) {
                            copywriter.getText("save_all_to_folder")
                        } else {
                            copywriter.getText("save_selected_to_folder")
                        },
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun SubItemRow(
    item: ExtractedSubItem,
    checked: Boolean,
    isDark: Boolean,
    reducedMotion: Boolean,
    copywriter: GlobalCopywriter,
    onToggle: () -> Unit,
    onCopy: () -> Unit,
    onSaveAs: () -> Unit,
    onOpen: () -> Unit,
    onSplitWords: () -> Unit,
    onOcrAndSplit: () -> Unit,
) {
    val thumb by produceState<ImageBitmap?>(initialValue = null, item.id) {
        if (item.kind != SubItemKind.IMAGE || item.extension == "svg") return@produceState
        value =
            withContext(Dispatchers.IO) {
                runCatching {
                    val buffered =
                        when (val p = item.payload) {
                            is SubItemPayload.LocalPath -> ImageIO.read(p.path.toFile())
                            is SubItemPayload.InMemoryBytes -> ImageIO.read(ByteArrayInputStream(p.bytes))
                            else -> null
                        }
                    buffered?.toComposeImageBitmap()
                }.getOrNull()
            }
    }

    val rowInteraction = remember { MutableInteractionSource() }
    val hovered by rowInteraction.collectIsHoveredAsState()
    val focused by rowInteraction.collectIsFocusedAsState()
    val revealActions = hovered || focused || checked

    val rowBg by animateColorAsState(
        targetValue =
            when {
                checked -> AppUIColors.searchPrimary.copy(alpha = if (isDark) 0.14f else 0.09f)
                hovered -> if (isDark) Color.White.copy(alpha = 0.065f) else Color.White.copy(alpha = 0.85f)
                else -> Color.Transparent
            },
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 120),
    )

    // Smoothly reveal per-row actions on hover/focus/check while keeping all semantics nodes mounted
    val actionsReveal by animateFloatAsState(
        targetValue = if (revealActions) 1f else 0f,
        animationSpec =
            if (reducedMotion) {
                snap()
            } else {
                tween(durationMillis = 135, easing = SubItemEaseOut)
            },
    )
    val checkScale by animateFloatAsState(
        targetValue = if (checked) 1f else 0.88f,
        animationSpec =
            if (reducedMotion) {
                snap()
            } else {
                spring(dampingRatio = 0.72f, stiffness = 520f)
            },
    )

    val rowShape = RoundedCornerShape(10.dp)
    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("subitem_row_${item.id}")
                .clip(rowShape)
                .background(rowBg)
                .hoverable(rowInteraction)
                .clickable(interactionSource = rowInteraction, indication = null, onClick = onToggle)
                .padding(horizontal = 9.dp, vertical = 7.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Custom circular selection dot (replaces bulky Material square Checkbox)
            Box(
                modifier =
                    Modifier
                        .size(18.dp)
                        .graphicsLayer {
                            scaleX = checkScale
                            scaleY = checkScale
                        }.clip(CircleShape)
                        .background(if (checked) AppUIColors.searchPrimary else Color.Transparent)
                        .border(
                            width = 1.5.dp,
                            color =
                                if (checked) {
                                    AppUIColors.searchPrimary
                                } else if (isDark) {
                                    Color.White.copy(alpha = 0.28f)
                                } else {
                                    Color(0xFF64748B).copy(alpha = 0.36f)
                                },
                            shape = CircleShape,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                if (checked) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Check,
                        contentDescription = null,
                        tint = AppUIColors.searchOnPrimary,
                        modifier = Modifier.size(12.dp),
                    )
                }
            }

            // Uniform 34dp rounded squircle thumbnail / category-tinted monochrome glyph tile
            val tileTint = subItemTileTint(item.kind, isDark)
            Box(
                modifier =
                    Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(tileTint.copy(alpha = if (isDark) 0.16f else 0.11f)),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = thumb
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = item.displayName,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = subItemIcon(item.kind),
                        contentDescription = null,
                        tint = tileTint,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.displayName,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = AppUIColors.searchOnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle =
                    buildList {
                        item.extension?.uppercase()?.let { add(it) }
                        add(item.sourceLabel)
                    }.joinToString(" · ")
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    color = AppUIColors.searchSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Right slot: crossfade between quiet size label at rest and hover-revealed actions
            Box(contentAlignment = Alignment.CenterEnd) {
                val quietMeta = item.sizeBytes?.let(::formatByteSize) ?: item.extension?.uppercase().orEmpty()
                if (quietMeta.isNotEmpty() && actionsReveal < 0.9f) {
                    Text(
                        text = quietMeta,
                        fontSize = 11.sp,
                        color = AppUIColors.searchSecondary.copy(alpha = 0.78f),
                        modifier =
                            Modifier
                                .graphicsLayer { alpha = (1f - actionsReveal).coerceIn(0f, 1f) }
                                .padding(end = 2.dp),
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier =
                        Modifier.graphicsLayer {
                            alpha = actionsReveal
                            translationX = if (reducedMotion) 0f else (1f - actionsReveal) * 8f
                        },
                ) {
                    if (item.kind == SubItemKind.IMAGE && item.extension != "svg") {
                        RowMiniActionIcon(
                            icon = MaterialSymbols.Rounded.Document_scanner,
                            contentDescription = copywriter.getText("ocr_and_split_words"),
                            accented = true,
                            isDark = isDark,
                            reducedMotion = reducedMotion,
                            testTag = "subitem_ocr_${item.id}",
                            onClick = onOcrAndSplit,
                        )
                    } else if (item.payload is SubItemPayload.TextContent || item.payload is SubItemPayload.RemoteUrl) {
                        RowMiniActionIcon(
                            icon = MaterialSymbols.Rounded.Auto_awesome,
                            contentDescription = copywriter.getText("split_words"),
                            accented = true,
                            isDark = isDark,
                            reducedMotion = reducedMotion,
                            testTag = "subitem_split_${item.id}",
                            onClick = onSplitWords,
                        )
                    }
                    RowMiniActionIcon(
                        icon = MaterialSymbols.Rounded.Content_paste,
                        contentDescription = copywriter.getText("copy"),
                        accented = false,
                        isDark = isDark,
                        reducedMotion = reducedMotion,
                        testTag = "subitem_copy_${item.id}",
                        onClick = onCopy,
                    )
                    if (item.kind != SubItemKind.LINK) {
                        RowMiniActionIcon(
                            icon = MaterialSymbols.Rounded.Download,
                            contentDescription = copywriter.getText("save_as"),
                            accented = false,
                            isDark = isDark,
                            reducedMotion = reducedMotion,
                            testTag = "subitem_save_${item.id}",
                            onClick = onSaveAs,
                        )
                    }
                    if (item.payload is SubItemPayload.LocalPath || item.payload is SubItemPayload.RemoteUrl) {
                        RowMiniActionIcon(
                            icon = MaterialSymbols.Rounded.Exit_to_app,
                            contentDescription = copywriter.getText("open"),
                            accented = false,
                            isDark = isDark,
                            reducedMotion = reducedMotion,
                            testTag = "subitem_open_${item.id}",
                            onClick = onOpen,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RowMiniActionIcon(
    icon: ImageVector,
    contentDescription: String,
    accented: Boolean,
    isDark: Boolean,
    reducedMotion: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reducedMotion) 0.92f else 1f,
        animationSpec = tween(durationMillis = 75),
    )
    val bg =
        when {
            accented -> AppUIColors.searchPrimary.copy(alpha = if (hovered) 0.24f else 0.16f)
            hovered -> if (isDark) Color.White.copy(alpha = 0.14f) else Color(0xFF0F172A).copy(alpha = 0.09f)
            else -> if (isDark) Color.White.copy(alpha = 0.08f) else Color(0xFF0F172A).copy(alpha = 0.05f)
        }
    val tint =
        if (accented) {
            if (isDark) Color(0xFF93C5FD) else AppUIColors.searchPrimary
        } else {
            AppUIColors.searchOnSurface.copy(alpha = 0.85f)
        }

    Box(
        modifier =
            Modifier
                .size(26.dp)
                .testTag(testTag)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }.clip(RoundedCornerShape(7.dp))
                .background(bg)
                .hoverable(interaction)
                .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.size(14.5.dp),
        )
    }
}

private fun subItemIcon(kind: SubItemKind) =
    when (kind) {
        SubItemKind.IMAGE -> MaterialSymbols.Rounded.Image
        SubItemKind.FILE -> MaterialSymbols.Rounded.Docs
        SubItemKind.DIRECTORY -> MaterialSymbols.Rounded.Archive
        SubItemKind.TEXT -> MaterialSymbols.Rounded.Title
        SubItemKind.HTML -> MaterialSymbols.Rounded.Code
        SubItemKind.RTF -> MaterialSymbols.Rounded.Article
        SubItemKind.LINK -> MaterialSymbols.Rounded.Link
    }

private fun subItemTileTint(
    kind: SubItemKind,
    isDark: Boolean,
): Color =
    when (kind) {
        SubItemKind.IMAGE -> if (isDark) Color(0xFFF472B6) else Color(0xFFBE185D)
        SubItemKind.FILE -> if (isDark) Color(0xFF60A5FA) else Color(0xFF0A84FF)
        SubItemKind.DIRECTORY -> if (isDark) Color(0xFFFBBF24) else Color(0xFFB45309)
        SubItemKind.TEXT -> if (isDark) Color(0xFF38BDF8) else Color(0xFF0369A1)
        SubItemKind.HTML -> if (isDark) Color(0xFFFB923C) else Color(0xFFC2410C)
        SubItemKind.RTF -> if (isDark) Color(0xFF34D399) else Color(0xFF047857)
        SubItemKind.LINK -> if (isDark) Color(0xFFC4B5FD) else Color(0xFF6D28D9)
    }

private fun filterLabel(
    filter: SubItemFilter,
    copywriter: GlobalCopywriter,
): String =
    when (filter) {
        SubItemFilter.ALL -> copywriter.getText("all")
        SubItemFilter.IMAGES -> copywriter.getText("image")
        SubItemFilter.FILES -> copywriter.getText("file")
        SubItemFilter.TEXT -> copywriter.getText("text")
        SubItemFilter.LINKS -> copywriter.getText("url")
    }

private fun formatByteSize(bytes: Long): String =
    when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format("%.1f KB", bytes / 1024.0)
        else -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
    }

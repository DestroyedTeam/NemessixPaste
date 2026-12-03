package com.destroyedteam.nemessixpaste.ui.paste.inspector

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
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
import com.composables.icons.materialsymbols.rounded.Code
import com.composables.icons.materialsymbols.rounded.Content_paste
import com.composables.icons.materialsymbols.rounded.Docs
import com.composables.icons.materialsymbols.rounded.Document_scanner
import com.composables.icons.materialsymbols.rounded.Download
import com.composables.icons.materialsymbols.rounded.Exit_to_app
import com.composables.icons.materialsymbols.rounded.Image
import com.composables.icons.materialsymbols.rounded.Link
import com.composables.icons.materialsymbols.rounded.Title
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.DesktopPasteMenuService
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.extract.ExtractedSubItem
import com.destroyedteam.nemessixpaste.paste.extract.SubItemExtractorService
import com.destroyedteam.nemessixpaste.paste.extract.SubItemKind
import com.destroyedteam.nemessixpaste.paste.extract.SubItemPayload
import com.destroyedteam.nemessixpaste.ui.theme.AppUIColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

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
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val extractor = koinInject<SubItemExtractorService>()
    val menuService = koinInject<DesktopPasteMenuService>()

    val subItems by produceState(initialValue = emptyList(), pasteData.id, pasteData.hash) {
        value = withContext(Dispatchers.IO) { extractor.extractAll(pasteData) }
    }

    SubItemInspectorPanel(
        subItems = subItems,
        copywriter = copywriter,
        onCopySubItems = { picked -> menuService.copyExtractedSubItems(picked) },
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
    onSaveSubItemAs: (ExtractedSubItem) -> Unit,
    onSaveSubItemsToFolder: (List<ExtractedSubItem>) -> Unit,
    onOpenSubItem: (ExtractedSubItem) -> Unit,
    onSplitWordsText: (String) -> Unit,
    onOcrAndSplitWords: (ExtractedSubItem) -> Unit,
) {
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

    val effectiveTargetItems =
        remember(subItems, filteredItems, selectedIds) {
            if (selectedIds.isEmpty()) {
                filteredItems
            } else {
                subItems.filter { it.id in selectedIds }
            }
        }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Filter + Select All bar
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
            ) {
                SubItemFilter.entries.forEach { filter ->
                    val count = counts[filter] ?: 0
                    if (filter == SubItemFilter.ALL || count > 0) {
                        val isSelected = activeFilter == filter
                        Surface(
                            shape = CircleShape,
                            color =
                                if (isSelected) {
                                    AppUIColors.searchPrimary.copy(alpha = 0.14f)
                                } else {
                                    AppUIColors.searchFieldBackground
                                },
                            border =
                                BorderStroke(
                                    1.dp,
                                    if (isSelected) {
                                        AppUIColors.searchPrimary.copy(alpha = 0.45f)
                                    } else {
                                        AppUIColors.searchDivider
                                    },
                                ),
                            modifier =
                                Modifier
                                    .testTag("subitem_filter_${filter.name}")
                                    .clip(CircleShape)
                                    .clickable { activeFilter = filter },
                        ) {
                            Text(
                                text = "${filterLabel(filter, copywriter)} ($count)",
                                fontSize = 11.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                color =
                                    if (isSelected) {
                                        AppUIColors.searchPrimary
                                    } else {
                                        AppUIColors.searchSecondary
                                    },
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }
            TextButton(
                onClick = {
                    val visibleIds = filteredItems.map { it.id }.toSet()
                    selectedIds =
                        if (visibleIds.isNotEmpty() && visibleIds.all { it in selectedIds }) {
                            selectedIds - visibleIds
                        } else {
                            selectedIds + visibleIds
                        }
                },
                colors = ButtonDefaults.textButtonColors(contentColor = AppUIColors.searchPrimary),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(copywriter.getText("select_all"), fontSize = 11.5.sp)
            }
        }

        // Sub-item list
        Box(
            modifier =
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AppUIColors.searchFieldBackground)
                    .border(1.dp, AppUIColors.searchDivider, RoundedCornerShape(14.dp)),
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
                    contentPadding = PaddingValues(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(filteredItems, key = { it.id }) { item ->
                        SubItemRow(
                            item = item,
                            checked = item.id in selectedIds,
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

        HorizontalDivider(color = AppUIColors.searchDivider)

        // Footer batch actions (matching bottom shelf button style)
        val actionShape = RoundedCornerShape(10.dp)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text =
                    if (selectedIds.isEmpty()) {
                        "${filteredItems.size}"
                    } else {
                        "${selectedIds.size}/${subItems.size}"
                    },
                style = MaterialTheme.typography.labelSmall,
                color = AppUIColors.searchSecondary,
            )
            Spacer(modifier = Modifier.weight(1f))
            FilledTonalButton(
                onClick = { onCopySubItems(effectiveTargetItems) },
                enabled = effectiveTargetItems.isNotEmpty(),
                shape = actionShape,
                colors =
                    ButtonDefaults.filledTonalButtonColors(
                        containerColor = AppUIColors.searchFieldBackground,
                        contentColor = AppUIColors.searchOnSurface,
                    ),
                contentPadding = PaddingValues(horizontal = 13.dp, vertical = 6.dp),
                modifier = Modifier.testTag("subitem_copy_selected"),
            ) {
                Icon(MaterialSymbols.Rounded.Content_paste, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text =
                        if (selectedIds.isEmpty()) {
                            copywriter.getText("copy")
                        } else {
                            copywriter.getText("copy_selected")
                        },
                    fontSize = 12.sp,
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
                contentPadding = PaddingValues(horizontal = 15.dp, vertical = 6.dp),
                modifier = Modifier.testTag("subitem_save_selected"),
            ) {
                Icon(MaterialSymbols.Rounded.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text =
                        if (selectedIds.isEmpty()) {
                            copywriter.getText("save_all_to_folder")
                        } else {
                            copywriter.getText("save_selected_to_folder")
                        },
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun SubItemRow(
    item: ExtractedSubItem,
    checked: Boolean,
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

    Surface(
        shape = RoundedCornerShape(11.dp),
        color =
            if (checked) {
                AppUIColors.searchPrimary.copy(alpha = 0.12f)
            } else {
                AppUIColors.searchCardBackground
            },
        border =
            BorderStroke(
                1.dp,
                if (checked) {
                    AppUIColors.searchPrimary.copy(alpha = 0.55f)
                } else {
                    AppUIColors.searchDivider
                },
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("subitem_row_${item.id}")
                .clip(RoundedCornerShape(11.dp))
                .clickable(onClick = onToggle),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = { onToggle() },
                colors =
                    CheckboxDefaults.colors(
                        checkedColor = AppUIColors.searchPrimary,
                        checkmarkColor = AppUIColors.searchOnPrimary,
                        uncheckedColor = AppUIColors.searchSecondary,
                    ),
                modifier = Modifier.size(20.dp),
            )
            Box(
                modifier =
                    Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(AppUIColors.searchFieldBackground),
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
                        tint = AppUIColors.searchSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item.displayName,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = AppUIColors.searchOnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle =
                    buildList {
                        item.extension?.uppercase()?.let { add(it) }
                        item.sizeBytes?.let { add(formatByteSize(it)) }
                        add(item.sourceLabel)
                    }.joinToString(" · ")
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = AppUIColors.searchSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // Per-row quick actions
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.kind == SubItemKind.IMAGE && item.extension != "svg") {
                    IconButton(
                        onClick = onOcrAndSplit,
                        modifier = Modifier.size(28.dp).testTag("subitem_ocr_${item.id}"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Document_scanner,
                            contentDescription = copywriter.getText("ocr_and_split_words"),
                            tint = AppUIColors.searchSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                } else if (item.payload is SubItemPayload.TextContent || item.payload is SubItemPayload.RemoteUrl) {
                    IconButton(
                        onClick = onSplitWords,
                        modifier = Modifier.size(28.dp).testTag("subitem_split_${item.id}"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Auto_awesome,
                            contentDescription = copywriter.getText("split_words"),
                            tint = AppUIColors.searchSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                IconButton(
                    onClick = onCopy,
                    modifier = Modifier.size(28.dp).testTag("subitem_copy_${item.id}"),
                ) {
                    Icon(
                        imageVector = MaterialSymbols.Rounded.Content_paste,
                        contentDescription = copywriter.getText("copy"),
                        tint = AppUIColors.searchSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                if (item.kind != SubItemKind.LINK) {
                    IconButton(
                        onClick = onSaveAs,
                        modifier = Modifier.size(28.dp).testTag("subitem_save_${item.id}"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Download,
                            contentDescription = copywriter.getText("save_as"),
                            tint = AppUIColors.searchSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                if (item.payload is SubItemPayload.LocalPath || item.payload is SubItemPayload.RemoteUrl) {
                    IconButton(
                        onClick = onOpen,
                        modifier = Modifier.size(28.dp).testTag("subitem_open_${item.id}"),
                    ) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Exit_to_app,
                            contentDescription = copywriter.getText("open"),
                            tint = AppUIColors.searchSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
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

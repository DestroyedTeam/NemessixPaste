package com.destroyedteam.nemessixpaste.ui.settings

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults.buttonColors
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Delete
import com.composables.icons.materialsymbols.rounded.Tag
import com.destroyedteam.nemessixpaste.db.paste.PasteDeleteSnapshotResult
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.base.AnimatedSegmentedControl
import com.destroyedteam.nemessixpaste.ui.base.IconData
import com.destroyedteam.nemessixpaste.ui.base.SectionHeader
import com.destroyedteam.nemessixpaste.ui.base.measureTextWidth
import com.destroyedteam.nemessixpaste.ui.settings.SettingsDivider
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.large2X
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.massive
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small2X
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xLarge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxLarge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxLarge
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xxxxLarge
import com.destroyedteam.nemessixpaste.utils.Quadruple
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun StorageStatisticsScope.StorageStatisticsHeader() {
    val copywriter = koinInject<GlobalCopywriter>()

    SectionHeader("storage_statistics") {
        val all = copywriter.getText("all")
        val tagged = copywriter.getText("tagged")
        val selectedItem =
            if (allOrTagged) {
                all
            } else {
                tagged
            }

        AnimatedSegmentedControl(
            items = listOf(all, tagged),
            selectedItem = selectedItem,
            onItemSelected = {
                scope.launch {
                    allOrTagged = it == all
                    refresh()
                }
            },
        )
    }
}

@Composable
fun StorageStatisticsScope.StorageStatisticsContentView(target: String = "linux-generic") {
    val copywriter = koinInject<GlobalCopywriter>()
    val themeExt = LocalThemeExtState.current
    val uiScope = rememberCoroutineScope()
    val clearInvokerFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    var confirmationVisible by remember { mutableStateOf(false) }
    var clearResultKey by remember { mutableStateOf<String?>(null) }
    var clearCandidateIds by remember { mutableStateOf<List<Long>?>(null) }
    var clearCountFailed by remember { mutableStateOf(false) }
    var clearSnapshotChanged by remember { mutableStateOf(false) }
    var clearCountRequest by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        while (true) {
            refresh()
            delay(5000.milliseconds)
        }
    }

    var nameMaxWidth by remember { mutableStateOf(massive) }

    val pasteboard = IconData(MaterialSymbols.Rounded.Tag, themeExt.blueIconColor)

    val pasteTypes: Array<Quadruple<String, IconData, Long?, String?>> =
        arrayOf(
            Quadruple("pasteboard", pasteboard, pasteCount, pasteFormatSize),
            Quadruple("text", themeExt.textTypeIconData, textCount, textFormatSize),
            Quadruple("color", themeExt.colorTypeIconData, colorCount, colorFormatSize),
            Quadruple("link", themeExt.urlTypeIconData, urlCount, urlFormatSize),
            Quadruple("html", themeExt.htmlTypeIconData, htmlCount, htmlFormatSize),
            Quadruple("rtf", themeExt.rtfTypeIconData, rtfCount, rtfFormatSize),
            Quadruple("image", themeExt.imageTypeIconData, imageCount, imageFormatSize),
            Quadruple("file", themeExt.fileTypeIconData, fileCount, fileFormatSize),
        )

    val typeTextStyle =
        MaterialTheme.typography.bodyMedium.copy(
            fontWeight = FontWeight.Medium,
        )

    for (property in pasteTypes) {
        nameMaxWidth =
            maxOf(
                nameMaxWidth,
                measureTextWidth(copywriter.getText(property.first), typeTextStyle),
            )
    }

    SettingSectionCard(
        modifier =
            Modifier
                .settingsFocusTarget("settings.row.storage_statistics")
                .focusable(),
    ) {
        Column {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = xxxxLarge)
                        .padding(horizontal = medium),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier =
                        Modifier
                            .widthIn(min = nameMaxWidth + xLarge + medium)
                            .wrapContentHeight(),
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        copywriter.getText("type"),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                    )
                }

                Row(
                    modifier = Modifier.weight(0.2f),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Text(
                        copywriter.getText("count"),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                    )
                }

                Row(
                    modifier = Modifier.weight(0.3f),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Text(
                        copywriter.getText("size"),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }

            SettingsDivider()

            pasteTypes.forEachIndexed { index, quadruple ->
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = xxxxLarge)
                            .padding(horizontal = medium),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        modifier = Modifier.size(large2X),
                        imageVector = quadruple.second.imageVector,
                        contentDescription = null,
                        tint = quadruple.second.color,
                    )

                    Spacer(modifier = Modifier.width(xLarge))

                    Text(
                        text = copywriter.getText(quadruple.first),
                        modifier = Modifier.width(nameMaxWidth),
                        style = typeTextStyle,
                        color = MaterialTheme.colorScheme.onSurface,
                    )

                    Row(
                        modifier = Modifier.weight(0.2f),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        if (quadruple.third != null) {
                            Text(
                                text = quadruple.third.toString(),
                                style =
                                    MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            CircularProgressIndicator(modifier = Modifier.size(xLarge))
                        }
                    }

                    Row(
                        modifier = Modifier.weight(0.3f),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        if (quadruple.fourth != null) {
                            Text(
                                text = quadruple.fourth,
                                style =
                                    MaterialTheme.typography.bodyMedium.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            CircularProgressIndicator(modifier = Modifier.size(xLarge))
                        }
                    }
                }

                if (index != pasteTypes.size - 1) {
                    SettingsDivider(modifier = Modifier.padding(start = xxxLarge))
                }
            }

            SettingsDivider()

            SettingListItem(
                title = "settings_clear_history",
                subtitle = "settings_clear_history_desc",
                icon = IconData(MaterialSymbols.Rounded.Delete, themeExt.redIconColor),
                semanticId = "settings.row.settings_clear_history",
                trailingContent = {
                    Button(
                        onClick = {
                            clearResultKey = null
                            clearCandidateIds = null
                            clearCountFailed = false
                            clearSnapshotChanged = false
                            clearCountRequest += 1
                            confirmationVisible = true
                        },
                        enabled = !cleaning,
                        modifier =
                            Modifier
                                .heightIn(min = xxLarge)
                                .settingsFocusTarget("settings.clear-history-invoker", clearInvokerFocus)
                                .testTag("nemessix.settings.clear-history-invoker.$target"),
                        contentPadding = PaddingValues(horizontal = small2X),
                        colors =
                            buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                    ) {
                        Text(
                            copywriter.getText("settings_clear_history"),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                },
            )
        }
    }

    if (confirmationVisible) {
        LaunchedEffect(clearCountRequest) {
            clearCandidateIds = null
            clearCountFailed = false
            clearSnapshotChanged = false
            try {
                clearCandidateIds =
                    withContext(ioDispatcher) {
                        pasteDao.getAllDeleteExceptTaggedIds()
                    }
            } catch (cancellationException: CancellationException) {
                throw cancellationException
            } catch (_: Exception) {
                clearCountFailed = true
            }
        }
        LaunchedEffect(Unit) { cancelFocus.requestFocus() }
        Surface(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = tiny)
                    .testTag("nemessix.settings.destructive.$target")
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                            confirmationVisible = false
                            clearInvokerFocus.requestFocus()
                            true
                        } else {
                            false
                        }
                    },
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.46f),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = copywriter.getText("settings_clear_history_title"),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text =
                        when {
                            clearCountFailed -> copywriter.getText("settings_clear_history_count_failed")
                            clearCandidateIds == null -> copywriter.getText("settings_clear_history_count_loading")
                            else -> copywriter.getText("settings_clear_history_scope", clearCandidateIds?.size ?: 0)
                        },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = copywriter.getText("settings_clear_history_irreversible"),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
                if (clearSnapshotChanged) {
                    Text(
                        text = copywriter.getText("settings_clear_history_scope_changed"),
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        modifier =
                            Modifier
                                .focusRequester(cancelFocus)
                                .testTag("nemessix.settings.destructive.cancel.$target"),
                        enabled = !cleaning,
                        onClick = {
                            confirmationVisible = false
                            clearInvokerFocus.requestFocus()
                        },
                    ) {
                        Text(copywriter.getText("cancel"))
                    }
                    if (clearCountFailed) {
                        OutlinedButton(
                            modifier = Modifier.testTag("nemessix.settings.destructive.retry-count.$target"),
                            enabled = !cleaning,
                            onClick = { clearCountRequest += 1 },
                        ) {
                            Text(copywriter.getText("settings_clear_history_count_retry"))
                        }
                    } else {
                        Button(
                            modifier = Modifier.testTag("nemessix.settings.destructive.confirm.$target"),
                            enabled = !cleaning && clearCandidateIds.orEmpty().isNotEmpty(),
                            colors =
                                buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                            onClick = {
                                val candidateIds = clearCandidateIds.orEmpty()
                                cleaning = true
                                uiScope.launch {
                                    val result =
                                        withContext(ioDispatcher) {
                                            pasteDao.markDeleteSnapshot(candidateIds)
                                        }
                                    cleaning = false
                                    when (val outcome = result.getOrNull()) {
                                        is PasteDeleteSnapshotResult.Changed -> {
                                            clearCandidateIds = outcome.candidateIds
                                            clearSnapshotChanged = true
                                        }
                                        is PasteDeleteSnapshotResult.Marked -> {
                                            refresh()
                                            confirmationVisible = false
                                            clearResultKey = "settings_clear_history_success"
                                            clearInvokerFocus.requestFocus()
                                        }
                                        null -> {
                                            refresh()
                                            confirmationVisible = false
                                            clearResultKey = "settings_clear_history_failed"
                                            clearInvokerFocus.requestFocus()
                                        }
                                    }
                                }
                            },
                        ) {
                            if (cleaning) {
                                CircularProgressIndicator(modifier = Modifier.size(xLarge))
                            } else {
                                Text(copywriter.getText("settings_clear_history_confirm"))
                            }
                        }
                    }
                }
            }
        }
    }

    clearResultKey?.let { resultKey ->
        Text(
            text = copywriter.getText(resultKey),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = tiny, start = medium, end = medium)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            color =
                if (resultKey == "settings_clear_history_success") {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

package com.destroyedteam.nemessixpaste.ui.paste

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.destroyedteam.nemessixpaste.app.AppFileChooser
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.PasteExportParamFactory
import com.destroyedteam.nemessixpaste.paste.PasteExportService
import com.destroyedteam.nemessixpaste.paste.PasteType.Companion.COLOR_TYPE
import com.destroyedteam.nemessixpaste.paste.PasteType.Companion.FILE_TYPE
import com.destroyedteam.nemessixpaste.paste.PasteType.Companion.HTML_TYPE
import com.destroyedteam.nemessixpaste.paste.PasteType.Companion.IMAGE_TYPE
import com.destroyedteam.nemessixpaste.paste.PasteType.Companion.RTF_TYPE
import com.destroyedteam.nemessixpaste.paste.PasteType.Companion.TEXT_TYPE
import com.destroyedteam.nemessixpaste.paste.PasteType.Companion.URL_TYPE
import com.destroyedteam.nemessixpaste.ui.LocalThemeExtState
import com.destroyedteam.nemessixpaste.ui.base.Counter
import com.destroyedteam.nemessixpaste.ui.settings.SettingListActionItem
import com.destroyedteam.nemessixpaste.ui.settings.SettingListCheckboxItem
import com.destroyedteam.nemessixpaste.ui.settings.SettingListItem
import com.destroyedteam.nemessixpaste.ui.settings.SettingListSwitchItem
import com.destroyedteam.nemessixpaste.ui.settings.SettingSectionCard
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.utils.FileUtils
import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope.mainCoroutineDispatcher
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
fun PasteExportContentView() {
    val appFileChooser = koinInject<AppFileChooser>()
    val configManager = koinInject<CommonConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val pasteExportService = koinInject<PasteExportService>()
    val pasteExportParamFactory = koinInject<PasteExportParamFactory<Any>>()
    val fileUtils = getFileUtils()

    // State for type filters
    var textTypeSelected by remember { mutableStateOf(true) }
    var urlTypeSelected by remember { mutableStateOf(true) }
    var htmlTypeSelected by remember { mutableStateOf(true) }
    var fileTypeSelected by remember { mutableStateOf(true) }
    var imageTypeSelected by remember { mutableStateOf(true) }
    var rtfTypeSelected by remember { mutableStateOf(true) }
    var colorTypeSelected by remember { mutableStateOf(true) }

    // State for additional filters
    var taggedSelected by remember { mutableStateOf(false) }
    var sizeFilterSelected by remember { mutableStateOf(false) }

    val config by configManager.config.collectAsState()

    var maxFileSize by remember { mutableStateOf(config.maxSyncFileSize) }

    // Export progress state
    var progressing by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    var resultKey by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf(0f) }

    val themeExt = LocalThemeExtState.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(tiny),
    ) {
        item {
            SettingSectionCard {
                SettingListCheckboxItem(
                    title = "text",
                    icon = themeExt.textTypeIconData,
                    checked = textTypeSelected,
                    onCheckedChange = { textTypeSelected = it },
                )
                SettingListCheckboxItem(
                    title = "link",
                    icon = themeExt.urlTypeIconData,
                    checked = urlTypeSelected,
                    onCheckedChange = { urlTypeSelected = it },
                )
                SettingListCheckboxItem(
                    title = "html",
                    icon = themeExt.htmlTypeIconData,
                    checked = htmlTypeSelected,
                    onCheckedChange = { htmlTypeSelected = it },
                )
                SettingListCheckboxItem(
                    title = "file",
                    icon = themeExt.fileTypeIconData,
                    checked = fileTypeSelected,
                    onCheckedChange = { fileTypeSelected = it },
                )
                SettingListCheckboxItem(
                    title = "image",
                    icon = themeExt.imageTypeIconData,
                    checked = imageTypeSelected,
                    onCheckedChange = { imageTypeSelected = it },
                )
                SettingListCheckboxItem(
                    title = "rtf",
                    icon = themeExt.rtfTypeIconData,
                    checked = rtfTypeSelected,
                    onCheckedChange = { rtfTypeSelected = it },
                )
                SettingListCheckboxItem(
                    title = "color",
                    icon = themeExt.colorTypeIconData,
                    checked = colorTypeSelected,
                    onCheckedChange = { colorTypeSelected = it },
                )
            }
        }
        item {
            SettingSectionCard {
                SettingListSwitchItem("export_tagged_only", checked = taggedSelected, onCheckedChange = {
                    taggedSelected =
                        it
                })
                SettingListSwitchItem("max_back_up_file_size", checked = sizeFilterSelected, onCheckedChange = {
                    sizeFilterSelected =
                        it
                })
                if (sizeFilterSelected) {
                    SettingListItem(
                        title = "max_back_up_file_size",
                        semanticId = "settings.counter.max_back_up_file_size",
                        trailingContent = {
                            Counter(defaultValue = maxFileSize, unit = "MB", rule = { it >= 0 }) { maxFileSize = it }
                        },
                    )
                }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(tiny)) {
                SettingListActionItem(
                    title = "export",
                    semanticId = "control.export.115",
                    enabled =
                        !progressing &&
                            !choosing &&
                            collectSelectedTypes(
                                textTypeSelected,
                                urlTypeSelected,
                                htmlTypeSelected,
                                fileTypeSelected,
                                imageTypeSelected,
                                rtfTypeSelected,
                                colorTypeSelected,
                            ).isNotEmpty(),
                    onClick = {
                        choosing = true
                        resultKey = null
                        handleExportClick(
                            appFileChooser = appFileChooser,
                            types =
                                collectSelectedTypes(
                                    textTypeSelected,
                                    urlTypeSelected,
                                    htmlTypeSelected,
                                    fileTypeSelected,
                                    imageTypeSelected,
                                    rtfTypeSelected,
                                    colorTypeSelected,
                                ),
                            taggedSelected = taggedSelected,
                            sizeFilterSelected = sizeFilterSelected,
                            maxFileSize = maxFileSize,
                            fileUtils = fileUtils,
                            pasteExportService = pasteExportService,
                            pasteExportParamFactory = pasteExportParamFactory,
                            onChooserClosed = { choosing = false },
                            onChooserFailed = { resultKey = "management_file_dialog_failed" },
                            onProgressChange = {
                                progress = it
                                // 1f includes empty or partial exports; never assert success here.
                                // < 0f means export failed
                                if (progress == 1f || progress < 0f) {
                                    progressing = false
                                    resultKey = if (progress < 0f) "export_fail" else "management_transfer_finished"
                                    progress = 0f
                                }
                            },
                            onExportStart = {
                                progress = 0f
                                progressing = true
                            },
                        )
                    },
                )
                if (progressing) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                resultKey?.let { Text(copywriter.getText(it), Modifier.testTag("export.result")) }
            }
        }
    }
}

/**
 * Handle export button click and directory selection
 */
private fun handleExportClick(
    appFileChooser: AppFileChooser,
    types: Set<Long>,
    taggedSelected: Boolean,
    sizeFilterSelected: Boolean,
    maxFileSize: Long,
    fileUtils: FileUtils,
    pasteExportService: PasteExportService,
    pasteExportParamFactory: PasteExportParamFactory<Any>,
    onChooserClosed: () -> Unit,
    onChooserFailed: () -> Unit,
    onProgressChange: (Float) -> Unit,
    onExportStart: () -> Unit,
) {
    try {
        appFileChooser.openFileChooserToExport(cancel = onChooserClosed) { path ->
            onChooserClosed()
            try {
                val pasteExportParam =
                    pasteExportParamFactory.createPasteExportParam(
                        types = types,
                        onlyTagged = taggedSelected,
                        maxFileSize =
                            if (sizeFilterSelected) {
                                fileUtils.bytesSize(maxFileSize)
                            } else {
                                null
                            },
                        exportPath = path,
                    )

                onExportStart()

                pasteExportService.export(pasteExportParam) { progress ->
                    mainCoroutineDispatcher.launch {
                        onProgressChange(progress)
                    }
                }
            } catch (_: Exception) {
                onProgressChange(-1f)
            }
        }
    } catch (_: Exception) {
        onChooserClosed()
        onChooserFailed()
    }
}

/**
 * Collect all selected paste types
 */
private fun collectSelectedTypes(
    textTypeSelected: Boolean,
    urlTypeSelected: Boolean,
    htmlTypeSelected: Boolean,
    fileTypeSelected: Boolean,
    imageTypeSelected: Boolean,
    rtfTypeSelected: Boolean,
    colorTypeSelected: Boolean,
): MutableSet<Long> {
    val types = mutableSetOf<Long>()

    if (textTypeSelected) {
        types.add(TEXT_TYPE.type.toLong())
    }
    if (urlTypeSelected) {
        types.add(URL_TYPE.type.toLong())
    }
    if (htmlTypeSelected) {
        types.add(HTML_TYPE.type.toLong())
    }
    if (fileTypeSelected) {
        types.add(FILE_TYPE.type.toLong())
    }
    if (imageTypeSelected) {
        types.add(IMAGE_TYPE.type.toLong())
    }
    if (rtfTypeSelected) {
        types.add(RTF_TYPE.type.toLong())
    }
    if (colorTypeSelected) {
        types.add(COLOR_TYPE.type.toLong())
    }

    return types
}

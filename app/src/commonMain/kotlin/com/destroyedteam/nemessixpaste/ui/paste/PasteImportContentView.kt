package com.destroyedteam.nemessixpaste.ui.paste

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.app.AppFileChooser
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.paste.PasteImportParamFactory
import com.destroyedteam.nemessixpaste.paste.PasteImportService
import com.destroyedteam.nemessixpaste.ui.settings.SettingListActionItem
import com.destroyedteam.nemessixpaste.ui.settings.SettingListItem
import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope.mainCoroutineDispatcher
import kotlinx.coroutines.launch
import okio.Path
import org.koin.compose.koinInject

/** Same import service and lossless archive format, embedded in the management preference rows. */
@Composable
fun PasteImportContentView() {
    val chooser = koinInject<AppFileChooser>()
    val copywriter = koinInject<GlobalCopywriter>()
    val factory = koinInject<PasteImportParamFactory<Any>>()
    val service = koinInject<PasteImportService>()
    var path by remember { mutableStateOf<Path?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var progressing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var resultKey by remember { mutableStateOf<String?>(null) }
    val busy = choosing || progressing

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SettingListItem(
                title = "browse_files",
                subtitleContent = { Text(path?.toString() ?: copywriter.getText("select_import_file")) },
                onClick =
                    if (busy) {
                        null
                    } else {
                        {
                            choosing = true
                            try {
                                chooser.openFileChooserToImport(cancel = { choosing = false }) { selected ->
                                    path = selected as? Path
                                    choosing = false
                                    resultKey = null
                                }
                            } catch (_: Exception) {
                                choosing = false
                                resultKey = "management_file_dialog_failed"
                            }
                        }
                    },
            )
            Text(copywriter.getText("import_data_merge_notice"), style = MaterialTheme.typography.bodySmall)
        }
        if (progressing) {
            LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
        }
        resultKey?.let {
            Text(
                copywriter.getText(it),
                Modifier.testTag("import.result").semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall,
            )
        }
        SettingListActionItem(
            title = "import",
            semanticId = "control.import.105",
            enabled = path != null && !busy,
            onClick = {
                val selected = path
                if (selected != null && !busy) {
                    progressing = true
                    progress = 0f
                    resultKey = null
                    try {
                        service.import(factory.createPasteImportParam(selected)) { current ->
                            mainCoroutineDispatcher.launch {
                                progress = current
                                if (current >= 1f || current < 0f) {
                                    progressing = false
                                    // Completion can be partial; the service owns the authoritative result notification.
                                    resultKey = if (current < 0f) "import_fail" else "management_transfer_finished"
                                }
                            }
                        }
                    } catch (_: Exception) {
                        progressing = false
                        resultKey = "import_fail"
                    }
                }
            },
        )
    }
}

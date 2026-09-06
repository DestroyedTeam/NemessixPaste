package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.i18n.Language
import com.destroyedteam.nemessixpaste.ui.settings.rememberSettingsLazyListState
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/** Real service-bound pane. It never starts clipboard, window, pairing or network services. */
@Composable
internal fun ManagementGeneralPane(target: String) {
    val configManager = koinInject<DesktopConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val config by configManager.config.collectAsState()
    val scope = rememberCoroutineScope()
    var savingStartup by remember { mutableStateOf(false) }
    var savingLanguage by remember { mutableStateOf(false) }
    var languageMenu by remember { mutableStateOf(false) }
    val paneVisible = LocalManagementPaneVisible.current
    LaunchedEffect(paneVisible) { if (!paneVisible) languageMenu = false }
    // Enumerating all translations can read resources; do not put it on the render thread.
    val languages by produceState<List<Language>?>(null, languageMenu) {
        if (languageMenu) value = withContext(ioDispatcher) { copywriter.getAllLanguages() }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("nemessix.settings.group.general.$target"),
        state = rememberSettingsLazyListState(),
    ) {
        // Both search registry entries retain their top-level lazy item (0).
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ManagementPreferenceRow(
                    id = "control.general.012",
                    label = copywriter.getText("language"),
                    focusId = "settings.row.language",
                    role = Role.DropdownList,
                    enabled = !savingLanguage,
                    modifier = Modifier.semantics { stateDescription = copywriter.getText("current_language") },
                    onClick = { languageMenu = true },
                ) {
                    ManagementPreferenceValue(copywriter.getText("current_language"))
                    DropdownMenu(expanded = languageMenu, onDismissRequest = { languageMenu = false }) {
                        if (languages == null) {
                            DropdownMenuItem(
                                text = { Text("…") },
                                enabled = false,
                                onClick = {},
                            )
                        }
                        languages?.forEach { language ->
                            DropdownMenuItem(
                                text = { Text(language.name) },
                                modifier = Modifier.testTag("management.language.${language.abridge}"),
                                onClick = {
                                    languageMenu = false
                                    savingLanguage = true
                                    scope.launch {
                                        try {
                                            withContext(ioDispatcher) { copywriter.switchLanguage(language.abridge) }
                                        } finally {
                                            savingLanguage = false
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
                ManagementPreferenceSwitch(
                    id = "control.general.013",
                    label = copywriter.getText("launch_at_startup"),
                    focusId = "settings.row.launch_at_startup",
                    checked = config.enableAutoStartUp,
                    enabled = !savingStartup,
                    stateLabel =
                        copywriter.getText(
                            if (config.enableAutoStartUp) "settings_state_on" else "settings_state_off",
                        ),
                ) { enabled ->
                    savingStartup = true
                    scope.launch {
                        try {
                            // ConfigManager owns persistence and rollback; do not show an invented saved state.
                            withContext(ioDispatcher) { configManager.updateConfig("enableAutoStartUp", enabled) }
                        } finally {
                            savingStartup = false
                        }
                    }
                }
            }
        }
    }
}

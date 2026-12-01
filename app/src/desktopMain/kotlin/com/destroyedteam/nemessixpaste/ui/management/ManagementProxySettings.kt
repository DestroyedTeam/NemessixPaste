package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import com.destroyedteam.nemessixpaste.config.DesktopAppConfig
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.ui.base.PortTextField
import com.destroyedteam.nemessixpaste.ui.extension.ProxyType
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

internal data class ManagementProxyDraft(
    val manual: Boolean,
    val type: String,
    val host: String,
    val port: String,
) {
    // Zero was accepted by the existing port editor; do not silently narrow its range.
    val valid: Boolean get() =
        !manual ||
            (type in listOf(ProxyType.HTTP, ProxyType.SOCKS) && host.isNotBlank() && port.toIntOrNull() in 0..65535)

    companion object {
        fun from(config: DesktopAppConfig) =
            ManagementProxyDraft(config.useManualProxy, config.proxyType, config.proxyHost, config.proxyPort)
    }
}

/** Persist through the existing transactional config API, then verify its rollback-aware state. */
internal fun saveManagementProxy(
    configManager: DesktopConfigManager,
    draft: ManagementProxyDraft,
): Boolean {
    if (!draft.valid) return false
    configManager.updateConfig(
        listOf("useManualProxy", "proxyType", "proxyHost", "proxyPort"),
        listOf(draft.manual, draft.type, draft.host, draft.port),
    )
    return ManagementProxyDraft.from(configManager.config.value) == draft
}

@Composable
internal fun ManagementProxySettings() {
    val manager = koinInject<DesktopConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val config by manager.config.collectAsState()
    val persisted = ManagementProxyDraft.from(config)
    var baseline by remember { mutableStateOf(persisted) }
    var draft by remember { mutableStateOf(persisted) }
    var expanded by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }
    var typeMenu by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val palette = LocalManagementPalette.current
    val paneVisible = LocalManagementPaneVisible.current
    LaunchedEffect(paneVisible) { if (!paneVisible) typeMenu = false }

    // Follow an external settings update only while pristine. Never erase an in-progress draft.
    LaunchedEffect(persisted) {
        if (draft == baseline) draft = persisted
        baseline = persisted
    }

    fun edit(next: ManagementProxyDraft) {
        draft = next
        feedback = null
    }

    ManagementPreferenceRow(
        "control.extension.081",
        copywriter.getText("proxy"),
        focusId = "settings.row.extension",
        modifier =
            Modifier.semantics {
                stateDescription =
                    copywriter.getText(if (expanded) "management_expanded" else "management_collapsed")
            },
        onClick = {
            expanded = !expanded
            typeMenu = false
        },
    ) { ManagementPreferenceValue(if (expanded) "⌄" else "›") }
    if (expanded) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(false, true).forEach { manual ->
                ManagementPreferenceRow(
                    id = if (manual) "control.extension.083" else "control.extension.082",
                    label = copywriter.getText(if (manual) "manual_proxy_configuration" else "no_proxy"),
                    enabled = !saving,
                    action =
                        Modifier.selectable(
                            selected = draft.manual == manual,
                            enabled = !saving,
                            role = Role.RadioButton,
                        ) {
                            edit(draft.copy(manual = manual))
                        },
                ) {
                    Box(
                        Modifier
                            .size(20.dp)
                            .background(
                                if (draft.manual ==
                                    manual
                                ) {
                                    palette.focus
                                } else {
                                    palette.card
                                },
                                CircleShape,
                            ).border(1.dp, palette.controlBoundary, CircleShape),
                    ) {
                        if (draft.manual ==
                            manual
                        ) {
                            Text(
                                "✓",
                                Modifier.padding(start = 3.dp),
                                color =
                                    palette.onSelection.takeIf { palette.isHighContrast }
                                        ?: androidx.compose.ui.graphics.Color.White,
                            )
                        }
                    }
                }
            }
        }
        if (draft.manual) {
            ManagementPreferenceRow(
                "control.extension.084",
                copywriter.getText("management_proxy_type"),
                enabled = !saving,
                role = Role.DropdownList,
                modifier = Modifier.semantics { stateDescription = draft.type },
                onClick = { typeMenu = true },
            ) {
                ManagementPreferenceValue(draft.type)
                DropdownMenu(typeMenu, onDismissRequest = { typeMenu = false }) {
                    listOf(ProxyType.HTTP, ProxyType.SOCKS).forEach { type ->
                        DropdownMenuItem(text = { Text(type) }, onClick = {
                            edit(draft.copy(type = type))
                            typeMenu =
                                false
                        })
                    }
                }
            }
            ManagementPreferenceRow("control.extension.085", copywriter.getText("management_proxy_host")) {
                BasicTextField(
                    value = draft.host,
                    onValueChange = { edit(draft.copy(host = it)) },
                    enabled = !saving,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(color = palette.text),
                    cursorBrush = SolidColor(palette.focus),
                    modifier =
                        Modifier
                            .width(172.dp)
                            .testTag("management.proxy.host.input")
                            .semantics { contentDescription = copywriter.getText("management_proxy_host") }
                            .border(1.dp, palette.controlBoundary, RoundedCornerShape(palette.controlRadius))
                            .padding(8.dp),
                )
            }
            ManagementPreferenceRow("control.extension.086", copywriter.getText("port")) {
                PortTextField(
                    value = draft.port,
                    onValueChange = { edit(draft.copy(port = it)) },
                    enabled = !saving,
                    label = copywriter.getText("port"),
                    modifier = Modifier.width(172.dp).testTag("management.proxy.port.input"),
                    shape = RoundedCornerShape(palette.controlRadius),
                )
            }
        }
        // Also present in direct/no-proxy mode: previously this mode could never be saved.
        ManagementPreferenceRow(
            "control.extension.087",
            copywriter.getText("save_proxy_settings"),
            enabled = !saving && draft.valid,
            onClick = {
                val submitted = draft
                saving = true
                scope.launch {
                    try {
                        val saved = withContext(ioDispatcher) { saveManagementProxy(manager, submitted) }
                        feedback = if (saved) "management_settings_saved" else "failed_to_save_config"
                    } finally {
                        saving = false
                    }
                }
            },
        ) {
            ManagementPreferenceValue(
                copywriter.getText(if (saving) "management_settings_saving" else "save_proxy_settings"),
            )
        }
        feedback?.let {
            Text(
                copywriter.getText(it),
                Modifier.testTag("management.proxy.feedback").semantics {
                    liveRegion =
                        LiveRegionMode.Polite
                },
                color =
                    if (it ==
                        "failed_to_save_config"
                    ) {
                        palette.danger
                    } else {
                        palette.secondary
                    },
            )
        }
    }
}

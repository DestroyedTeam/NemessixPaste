package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.secure.SecureStorageStatusRegistry
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupStatusSnapshot
import com.destroyedteam.nemessixpaste.ui.settings.LocalManagementControlIds
import com.destroyedteam.nemessixpaste.ui.settings.LocalManagementPreferenceRows
import com.destroyedteam.nemessixpaste.ui.settings.SyncNetworkSettingsPane
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.compose.currentKoinScope
import org.koin.compose.koinInject

@Composable
fun ManagementNetworkAdvancedDialog(onDismiss: () -> Unit) {
    val copywriter = koinInject<GlobalCopywriter>()
    val palette = LocalManagementPalette.current
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(min = 520.dp, max = 660.dp).heightIn(max = 680.dp),
            shape = RoundedCornerShape(16.dp),
            color = palette.card,
            border = androidx.compose.foundation.BorderStroke(1.dp, palette.border),
            shadowElevation = 12.dp,
        ) {
            Column(Modifier.fillMaxWidth().heightIn(max = 680.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 22.dp, end = 10.dp, top = 16.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        copywriter.getText("network_advanced_title"),
                        Modifier.weight(1f).testTag("network-advanced.title"),
                        color = palette.text,
                        fontSize = 18.sp,
                    )
                    Box(
                        Modifier.size(34.dp).testTag("network-advanced.close").clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        ManagementIcon("close", Modifier.size(20.dp), palette.secondary)
                    }
                }
                ManagementNetworkAdvancedContent(onDismiss = onDismiss, modifier = Modifier.fillMaxWidth().weight(1f))
            }
        }
    }
}

@Composable
fun ManagementNetworkAdvancedContent(
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    androidx.compose.runtime.CompositionLocalProvider(
        LocalManagementPreferenceRows provides true,
        LocalManagementControlIds provides managementControlIds("sync-network"),
    ) {
        NetworkAdvancedBody(modifier)
    }
}

@Composable
private fun NetworkAdvancedBody(modifier: Modifier) {
    val copywriter = koinInject<GlobalCopywriter>()
    val palette = LocalManagementPalette.current
    val scope = currentKoinScope()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Column(
        modifier.fillMaxSize().testTag("management.network-advanced.dialog"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AdvancedTabs(tab, copywriter) { tab = it }
        if (tab == 0) {
            Box(Modifier.fillMaxWidth().weight(1f)) {
                SyncNetworkSettingsPane(target = LocalManagementTarget.current)
            }
        } else {
            val configManager = scope.getOrNull<CommonConfigManager>()
            val config = configManager?.config?.collectAsState()?.value
            val syncGroupService = remember(scope) { scope.getOrNull<SyncGroupService>() }
            val emptyStatus = remember { MutableStateFlow<SyncGroupStatusSnapshot?>(null) }
            val status by (syncGroupService?.status ?: emptyStatus).collectAsState()
            val secureNotice by SecureStorageStatusRegistry.notice.collectAsState()
            Column(
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .testTag("network.remote-pairing.section")
                        .background(palette.sidebar, RoundedCornerShape(12.dp))
                        .border(1.dp, palette.border, RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            copywriter.getText("allow_remote_show_pairing_code"),
                            color = palette.text,
                            fontSize = 14.sp,
                        )
                        Text(
                            copywriter.getText("management_pairing_remote_description"),
                            color = palette.secondary,
                            fontSize = 12.sp,
                        )
                    }
                    if (configManager != null && config != null) {
                        Switch(
                            checked = config.enableRemoteShowPairingCode,
                            onCheckedChange = { configManager.updateConfig("enableRemoteShowPairingCode", it) },
                            modifier = Modifier.testTag("network.remote-pairing.toggle"),
                        )
                    }
                }
                Column(
                    Modifier.fillMaxWidth().testTag("network.proxy.section"),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(copywriter.getText("network_advanced_proxy_section"), color = palette.text, fontSize = 14.sp)
                    if (scope.getOrNull<com.destroyedteam.nemessixpaste.config.DesktopConfigManager>() != null) {
                        ManagementProxySettings()
                    }
                }
                DiagnosticsSection(status, secureNotice?.mode?.name.orEmpty(), copywriter)
            }
        }
    }
}

@Composable
private fun AdvancedTabs(
    active: Int,
    copywriter: GlobalCopywriter,
    onSelect: (Int) -> Unit,
) {
    val palette = LocalManagementPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp)
            .background(palette.sidebar, RoundedCornerShape(12.dp))
            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf("network_advanced_tab_network", "network_advanced_tab_proxy_diagnostics").forEachIndexed { index, key ->
            val isSelected = active == index
            Box(
                Modifier
                    .weight(1f)
                    .testTag(
                        if (index ==
                            0
                        ) {
                            "network-advanced.tab.network"
                        } else {
                            "network-advanced.tab.proxy-diagnostics"
                        },
                    ).clip(RoundedCornerShape(9.dp))
                    .background(if (isSelected) palette.card else Color.Transparent, RoundedCornerShape(9.dp))
                    .border(
                        width = if (isSelected) 1.dp else 0.dp,
                        color = if (isSelected) palette.border else Color.Transparent,
                        shape = RoundedCornerShape(9.dp),
                    ).semantics { selected = isSelected }
                    .clickable(role = Role.Tab, onClick = { onSelect(index) })
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = copywriter.getText(key),
                    color = if (isSelected) palette.text else palette.secondary,
                    fontSize = 13.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun DiagnosticsSection(
    status: SyncGroupStatusSnapshot?,
    storageMode: String,
    copywriter: GlobalCopywriter,
) {
    val palette = LocalManagementPalette.current
    val expanded = rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("network.diagnostics.section")
            .background(
                palette.sidebar,
                RoundedCornerShape(12.dp),
            ).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ManagementAction(
            "network-advanced.diagnostics-toggle",
            copywriter.getText("network_advanced_diagnostics_toggle") + if (expanded.value) " ⌃" else " ⌄",
            onClick = { expanded.value = !expanded.value },
            modifier = Modifier.fillMaxWidth(),
        )
        if (expanded.value) {
            DiagnosticRow(copywriter.getText("network_advanced_diag_group"), status?.groupName.orEmpty())
            DiagnosticRow(
                copywriter.getText("network_advanced_diag_epoch"),
                status?.let { "${it.epoch} / ${it.activeKeyEpoch}" }.orEmpty(),
            )
            DiagnosticRow(copywriter.getText("network_advanced_diag_role"), status?.localRole.orEmpty())
            DiagnosticRow(copywriter.getText("network_advanced_diag_storage"), storageMode)
            DiagnosticRow(
                copywriter.getText("network_advanced_diag_route"),
                status
                    ?.activeChannels
                    ?.size
                    ?.toString()
                    .orEmpty(),
            )
            status?.activeChannels?.values?.forEach { channel ->
                DiagnosticRow(channel.tier.name, channel.endpoint)
                channel.rttMs?.let { DiagnosticRow(copywriter.getText("network_advanced_diag_rtt"), it.toString()) }
            }
        }
    }
}

@Composable
private fun DiagnosticRow(
    label: String,
    value: String,
) {
    val palette = LocalManagementPalette.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, Modifier.weight(1f), color = palette.secondary, fontSize = 12.sp)
        Text(value, color = palette.text, fontSize = 12.sp)
    }
}

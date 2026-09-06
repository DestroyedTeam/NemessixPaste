package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfo
import com.destroyedteam.nemessixpaste.db.sync.SyncState
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.net.PasteBonjourService
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.sync.NearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.ui.DeviceDetail
import com.destroyedteam.nemessixpaste.ui.NearbyDeviceDetail
import com.destroyedteam.nemessixpaste.ui.PairingCode
import com.destroyedteam.nemessixpaste.ui.ScreenProvider
import com.destroyedteam.nemessixpaste.ui.devices.AddDeviceDialog
import com.destroyedteam.nemessixpaste.ui.devices.CurrentDeviceDialog
import com.destroyedteam.nemessixpaste.ui.devices.rememberDeviceGroups
import com.destroyedteam.nemessixpaste.utils.DeviceUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

/** Live device data only. The management host owns the single trust-dialog presenter. */
@Composable
fun ManagementDevicePane(modifier: Modifier = Modifier) {
    val screens = koinInject<ScreenProvider>()
    val copywriter = koinInject<GlobalCopywriter>()
    val syncManager = koinInject<SyncManager>()
    val nearbyManager = koinInject<NearbyDeviceManager>()
    val bonjour = koinInject<PasteBonjourService>()
    val deviceUtils = koinInject<DeviceUtils>()
    val platform = koinInject<Platform>()
    val palette = LocalManagementPalette.current
    val groups = rememberDeviceGroups()
    val nearby by nearbyManager.nearbySyncInfos.collectAsState()
    val searching by nearbyManager.searching.collectAsState()
    val scope = rememberCoroutineScope()
    var offlineExpanded by rememberSaveable { mutableStateOf(false) }
    var showManual by rememberSaveable { mutableStateOf(false) }
    var showCurrent by rememberSaveable { mutableStateOf(false) }
    var requestFailed by remember { mutableStateOf(false) }
    // Device name lookup is a platform operation; do not execute it in composition.
    var currentName by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(deviceUtils) {
        try {
            currentName = withContext(Dispatchers.IO) { deviceUtils.getDeviceName() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // The real local-device dialog remains reachable if the name lookup fails.
        }
    }
    LaunchedEffect(syncManager) {
        // refresh schedules probes; its completion callback is NOT a connection result.
        try {
            withContext(Dispatchers.Default) { syncManager.refresh() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            requestFailed = true
        }
    }

    fun requestRefresh(
        ids: List<String> = emptyList(),
        discovery: Boolean = false,
    ) {
        scope.launch {
            requestFailed = false
            try {
                withContext(Dispatchers.Default) {
                    if (discovery) bonjour.refreshAll()
                    syncManager.refresh(ids)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                requestFailed = true
            }
        }
    }

    if (showManual) AddDeviceDialog { showManual = false }
    if (showCurrent) CurrentDeviceDialog { showCurrent = false }

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("management.devices"),
        contentPadding = PaddingValues(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("header") {
            ManagementPageHeader(copywriter.getText("devices"), copywriter.getText("management_devices_description")) {
                ManagementAction("devices.add", copywriter.getText("management_devices_pair"), primary = true) {
                    screens.navigate(PairingCode)
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        item("current") {
            ManagementCardRow(
                id = "devices.current",
                title = currentName ?: copywriter.getText("current_device"),
                subtitle = "${platform.name} · ${copywriter.getText("current_device")}",
                trailingText = copywriter.getText("management_devices_local"),
                icon = "devices",
                onClick = { showCurrent = true },
            )
        }
        item("paired-heading") {
            Spacer(Modifier.height(18.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(copywriter.getText("management_devices_paired"), color = palette.secondary, fontSize = 13.sp)
                if (groups.offline.isNotEmpty()) {
                    ManagementAction(
                        "devices.offline-toggle",
                        copywriter.getText(
                            if (offlineExpanded) {
                                "management_devices_hide_offline"
                            } else {
                                "management_devices_show_offline"
                            },
                            groups.offline.size,
                        ),
                    ) { offlineExpanded = !offlineExpanded }
                }
            }
        }
        if (!groups.hasDevices) {
            item("paired-empty") {
                ManagementCardRow(
                    "devices.empty",
                    copywriter.getText("management_devices_empty"),
                    copywriter.getText("management_devices_empty_description"),
                    icon = "devices",
                )
            }
            item("start-pairing") {
                ManagementAction(
                    "devices.start-pairing",
                    copywriter.getText("management_pairing_start"),
                    primary = true,
                ) {
                    screens.navigate(PairingCode)
                }
            }
        }
        items(groups.online, key = { "paired-${it.appInstanceId}" }) { device ->
            ManagementLiveDeviceRow(device) { screens.navigate(DeviceDetail(device.appInstanceId)) }
        }
        if (offlineExpanded) {
            items(groups.offline, key = { "offline-${it.appInstanceId}" }) { device ->
                ManagementLiveDeviceRow(device) { screens.navigate(DeviceDetail(device.appInstanceId)) }
                Spacer(Modifier.height(12.dp))
                ManagementAction(
                    "devices.retry.${device.appInstanceId}",
                    copywriter.getText("management_devices_reconnect"),
                ) {
                    requestRefresh(listOf(device.appInstanceId))
                }
            }
        }
        if (requestFailed) {
            item("request-error") {
                Text(
                    copywriter.getText("management_devices_refresh_failed"),
                    color = palette.danger,
                    fontSize = 13.sp,
                    modifier = Modifier.testTag("devices.error"),
                )
            }
        }
        item("nearby-heading") {
            Spacer(Modifier.height(18.dp))
            Text(copywriter.getText("nearby_devices"), color = palette.secondary, fontSize = 13.sp)
        }
        if (searching) {
            item("discovering") {
                ManagementCardRow(
                    "devices.discovering",
                    copywriter.getText("management_devices_discovering"),
                    copywriter.getText("management_devices_discovering_description"),
                    icon = "sync",
                )
            }
        }
        // A background discovery must not hide previously discovered usable rows.
        items(nearby, key = { "nearby-${it.appInfo.appInstanceId}" }) { device ->
            ManagementCardRow(
                id = "devices.nearby.${device.appInfo.appInstanceId}",
                title = device.endpointInfo.deviceName,
                subtitle = "${device.endpointInfo.platform.name} · ${copywriter.getText("nearby_devices")}",
                trailingText = copywriter.getText("management_devices_details"),
                icon = "devices",
                onClick = { screens.navigate(NearbyDeviceDetail(device.appInfo.appInstanceId)) },
            )
        }
        if (!searching && nearby.isEmpty()) {
            item("nearby-empty") {
                ManagementCardRow(
                    "devices.nearby",
                    copywriter.getText("management_devices_nearby_empty"),
                    copywriter.getText("management_devices_nearby_description"),
                    icon = "sync",
                )
            }
        }
        item("nearby-actions") {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                ManagementAction("devices.manual", copywriter.getText("add_device_manually")) { showManual = true }
                ManagementAction("devices.refresh", copywriter.getText("refresh")) { requestRefresh(discovery = true) }
            }
        }
        item("trust-note") {
            Spacer(Modifier.height(18.dp))
            Text(
                copywriter.getText("management_devices_trust_note"),
                color = palette.secondary,
                fontSize = 13.sp,
                modifier = Modifier.testTag("devices.trust-note"),
            )
        }
    }
}

@Composable
private fun ManagementLiveDeviceRow(
    device: SyncRuntimeInfo,
    onClick: () -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val row = managementDeviceRow(device, copywriter::getText)
    ManagementCardRow(
        id = "devices.paired.${row.id}",
        title = row.title,
        subtitle = row.subtitle,
        trailingText = "${row.status} ›",
        icon = "devices",
        onClick = onClick,
    )
}

internal data class ManagementDeviceRowData(
    val id: String,
    val title: String,
    val subtitle: String,
    val status: String,
)

/** Never infer trust, connection success, or a fictitious last-seen time from a callback. */
internal fun managementDeviceRow(
    device: SyncRuntimeInfo,
    text: (String) -> String,
): ManagementDeviceRowData {
    val status =
        when (device.connectState) {
            SyncState.CONNECTED ->
                when {
                    device.allowSend && device.allowReceive -> text("sync_status_synced")
                    device.allowSend -> text("sync_status_outgoing_only")
                    device.allowReceive -> text("sync_status_incoming_only")
                    else -> text("sync_status_paused")
                }
            SyncState.CONNECTING -> text("sync_status_connecting")
            SyncState.DISCONNECTED -> text("sync_status_disconnected")
            SyncState.UNMATCHED -> text("sync_status_unmatched")
            SyncState.UNVERIFIED -> text("sync_status_unverified")
            SyncState.INCOMPATIBLE -> text("sync_status_incompatible")
            else -> text("management_device_status_unknown")
        }
    return ManagementDeviceRowData(
        id = device.appInstanceId,
        title = device.getDeviceDisplayName(),
        subtitle = "${device.platform.name} · $status",
        status = status,
    )
}

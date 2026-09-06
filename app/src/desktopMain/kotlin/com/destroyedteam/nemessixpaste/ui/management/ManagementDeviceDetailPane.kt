package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfo
import com.destroyedteam.nemessixpaste.db.sync.SyncState
import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.ui.Devices
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.devices.*
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject

@Composable
internal fun DeviceScope.ManagementDeviceDetailPane() {
    val sync = koinInject<SyncManager>()
    val navigation = koinInject<NavigationManager>()
    val appControl = koinInject<AppControl>()
    val copywriter = koinInject<GlobalCopywriter>()
    val visible = LocalManagementPaneVisible.current
    var edit by remember(syncRuntimeInfo.appInstanceId) { mutableStateOf(false) }
    var remove by remember(syncRuntimeInfo.appInstanceId) { mutableStateOf(false) }
    var removing by remember(syncRuntimeInfo.appInstanceId) { mutableStateOf(false) }
    var removeUnconfirmed by remember(syncRuntimeInfo.appInstanceId) { mutableStateOf(false) }
    LaunchedEffect(removing) {
        if (removing) {
            delay(30_000)
            removeUnconfirmed = true
        }
    }
    val editFocus = remember { FocusRequester() }
    val removeFocus = remember { FocusRequester() }
    val id = syncRuntimeInfo.appInstanceId
    var resumeDirections by remember(id) { mutableStateOf(syncRuntimeInfo.allowSend to syncRuntimeInfo.allowReceive) }
    var restoreFocus by remember { mutableStateOf<FocusRequester?>(null) }
    LaunchedEffect(edit, remove, visible) {
        if (!edit && !remove && visible) {
            restoreFocus?.requestFocus()
            restoreFocus = null
        }
    }
    LaunchedEffect(visible) {
        if (!visible) {
            edit = false
            remove = false
        }
    }
    if (edit) {
        EditNoteDialog {
            edit = false
            if (visible) restoreFocus = editFocus
        }
    }
    if (remove) {
        ManagementRemoveDeviceDialog(syncRuntimeInfo.getDeviceDisplayName(), onCancel = {
            remove = false
            if (visible) restoreFocus = removeFocus
        }) {
            remove = false
            removing = true
            // Dispatch is not success. The provider returns only when the observed device disappears.
            sync.removeSyncHandler(id)
        }
    }
    ManagementDeviceDetailContent(
        device = syncRuntimeInfo,
        text = copywriter::getText,
        onBack = { navigation.navigateAndClearStack(Devices) },
        onRefresh = { sync.refresh(listOf(id)) },
        onVerify = { sync.toVerify(id) },
        onToggleSync = {
            if (appControl.isSyncControlEnabled(true)) {
                if (syncRuntimeInfo.allowSend || syncRuntimeInfo.allowReceive) {
                    resumeDirections = syncRuntimeInfo.allowSend to syncRuntimeInfo.allowReceive
                    sync.updateAllowSend(id, false)
                    sync.updateAllowReceive(id, false)
                } else {
                    val (send, receive) = resumeDirections.takeIf { it.first || it.second } ?: (true to true)
                    sync.updateAllowSend(id, send)
                    sync.updateAllowReceive(id, receive)
                }
            }
        },
        onEdit = { edit = true },
        onRemove = { remove = true },
        removing = removing,
        removeUnconfirmed = removeUnconfirmed,
        editModifier = Modifier.focusRequester(editFocus),
        removeModifier = Modifier.focusRequester(removeFocus),
        details = {
            // Preserve independent push/pull and complete metadata instead of replacing them with a demo toggle.
            IncompatibleSection()
            SyncControlSection()
            DeviceInfoSection()
        },
    )
}

@Composable
internal fun ManagementDeviceDetailContent(
    device: SyncRuntimeInfo,
    text: (String) -> String,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onVerify: () -> Unit,
    onToggleSync: () -> Unit,
    onEdit: () -> Unit,
    onRemove: () -> Unit,
    removing: Boolean = false,
    removeUnconfirmed: Boolean = false,
    editModifier: Modifier = Modifier,
    removeModifier: Modifier = Modifier,
    details: @Composable () -> Unit = {},
) {
    val palette = LocalManagementPalette.current
    val row = managementDeviceRow(device, text)
    LazyColumn(
        Modifier.fillMaxSize().testTag("management.device-detail"),
        contentPadding = PaddingValues(start = 32.dp, end = 32.dp, top = 29.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("header") {
            ManagementPageHeader(row.title, text("management_device_description")) {
                ManagementAction("management.back", text("management_back_devices"), onClick = onBack)
            }
            Spacer(Modifier.height(15.dp))
        }
        item("identity") {
            ManagementCardRow(
                "device.identity",
                row.title,
                "${text("device_id")} · ${device.deviceId}",
                trailingText = row.status,
                icon = "devices",
            )
        }
        item("connection") {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                ManagementDetailHeading("group.a5574109f0", text("management_connection"))
                ManagementCardRow(
                    "device.connection",
                    row.status,
                    text("management_device_trust_description"),
                    icon = "sync",
                )
            }
        }
        if (device.connectState == SyncState.UNVERIFIED || device.connectState == SyncState.UNMATCHED) {
            item("verify") {
                ManagementAction(
                    "device.connect",
                    text("management_connect_verify"),
                    primary = true,
                    onClick = onVerify,
                )
            }
        } else if (device.connectState == SyncState.DISCONNECTED || device.connectState == SyncState.CONNECTING) {
            item("retry") {
                ManagementAction(
                    "device.retry",
                    text("settings_retry_connection"),
                    enabled = device.connectState != SyncState.CONNECTING,
                    onClick = onRefresh,
                )
            }
        }
        item("sync") {
            ManagementCardRow(
                "device.sync",
                text("management_sync_content"),
                text("management_sync_content_types"),
                trailingText =
                    text(
                        if (device.allowSend ||
                            device.allowReceive
                        ) {
                            "settings_state_on"
                        } else {
                            "settings_state_off"
                        },
                    ),
                icon = "clipboard",
                onClick = onToggleSync,
            )
        }
        item("name") {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                ManagementDetailHeading("group.7e708dd49f", text("management_device_management"))
                ManagementCardRow(
                    "device.name",
                    text("device_name"),
                    row.title,
                    trailingText = "${text("edit")} ›",
                    icon = "devices",
                    onClick = onEdit,
                    modifier = editModifier,
                )
            }
        }
        item("remove") {
            ManagementAction(
                "device.remove",
                text("remove_device"),
                enabled = !removing,
                modifier = removeModifier,
                onClick = onRemove,
            )
            if (removing) {
                Text(
                    text(
                        if (removeUnconfirmed) "management_device_remove_unconfirmed" else "management_device_removing",
                    ),
                    Modifier
                        .padding(
                            top = 8.dp,
                        ).testTag("device.removing")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    color = palette.secondary,
                    fontSize = 12.sp,
                )
            }
        }
        item("retained-controls") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = { details() })
        }
    }
}

@Composable
internal fun ManagementRemoveDeviceDialog(
    name: String,
    onCancel: () -> Unit,
    onRemove: () -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val cancelFocus = remember { FocusRequester() }
    AlertDialog(
        modifier = Modifier.testTag("management.dialog"),
        onDismissRequest = onCancel,
        title = { Text(copywriter.getText("management_remove_title", name), Modifier.testTag("dialog.title")) },
        text = { Text(copywriter.getText("management_remove_description"), Modifier.testTag("dialog.remove-body")) },
        confirmButton = { ManagementAction("dialog.remove", copywriter.getText("remove_device"), onClick = onRemove) },
        dismissButton = {
            ManagementAction(
                "dialog.cancel",
                copywriter.getText("cancel"),
                modifier = Modifier.focusRequester(cancelFocus),
                onClick = onCancel,
            )
            LaunchedEffect(Unit) { cancelFocus.requestFocus() }
        },
    )
}

@Composable
internal fun ManagementDetailHeading(
    id: String,
    label: String,
) {
    Text(
        label,
        Modifier.testTag(id).semantics { heading() },
        color = LocalManagementPalette.current.secondary,
        fontSize = 12.sp,
        lineHeight = 20.sp,
    )
}

@Composable
internal fun SyncScope.ManagementNearbyDetailPane() {
    val navigation = koinInject<NavigationManager>()
    val sync = koinInject<SyncManager>()
    val config = koinInject<CommonConfigManager>()
    val control = koinInject<AppControl>()
    val copywriter = koinInject<GlobalCopywriter>()
    val scope = rememberCoroutineScope()
    var requestFailed by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var blocking by remember { mutableStateOf(false) }
    val id = syncInfo.appInfo.appInstanceId
    LaunchedEffect(connecting) {
        if (connecting) {
            delay(30_000)
            connecting = false
            requestFailed = true
        }
    }
    LazyColumn(
        Modifier.fillMaxSize().testTag("management.nearby-detail"),
        contentPadding = PaddingValues(32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("header") {
            ManagementPageHeader(
                copywriter.getText("nearby_devices"),
                copywriter.getText("management_device_description"),
            ) {
                ManagementAction("management.back", copywriter.getText("management_back_devices")) {
                    navigation.navigateAndClearStack(Devices)
                }
            }
            Spacer(Modifier.height(15.dp))
        }
        item("identity") {
            ManagementCardRow(
                "device.identity",
                getDeviceDisplayName(),
                "${copywriter.getText("device_id")} · $id",
                icon = "devices",
            )
        }
        item("connection") {
            ManagementCardRow(
                "device.connection",
                copywriter.getText("management_nearby_available"),
                copywriter.getText("management_device_trust_description"),
                icon = "sync",
            )
        }
        item("connect") {
            ManagementAction(
                "device.connect",
                copywriter.getText("management_connect_verify"),
                primary = true,
                enabled = !connecting,
            ) {
                if (control.isDeviceConnectionEnabled(sync.getSyncHandlers().size + 1)) {
                    requestFailed = false
                    connecting = true
                    try {
                        sync.updateSyncInfo(syncInfo)
                    } catch (_: Exception) {
                        connecting = false
                        requestFailed = true
                    } finally {
                        blocking = false
                    }
                }
            }
        }
        item("name") {
            ManagementCardRow(
                "device.name",
                copywriter.getText("device_name"),
                getDeviceDisplayName(),
                icon = "devices",
            )
        }
        item("retained-metadata") { NearbyDeviceInfoSection() }
        item("block") {
            ManagementAction("device.block", copywriter.getText("block"), enabled = !blocking) {
                blocking = true
                requestFailed = false
                scope.launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val json = getJsonUtils().JSON
                            val old = json.decodeFromString<List<SyncInfo>>(config.config.value.blacklist)
                            if (old.none { it.appInfo.appInstanceId == id }) {
                                config.updateConfig("blacklist", json.encodeToString(old + syncInfo))
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        requestFailed = true
                    } finally {
                        blocking = false
                    }
                }
            }
            if (requestFailed) {
                Text(
                    copywriter.getText("management_device_action_failed"),
                    color = LocalManagementPalette.current.danger,
                )
            }
        }
    }
}

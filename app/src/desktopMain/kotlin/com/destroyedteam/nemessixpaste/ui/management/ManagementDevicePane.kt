package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Edit
import com.composables.icons.materialsymbols.rounded.More_vert
import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.config.AppConfig
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfo
import com.destroyedteam.nemessixpaste.db.sync.SyncState
import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupDao
import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import com.destroyedteam.nemessixpaste.formatHostPort
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.net.PasteBonjourService
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.secure.SecureStorageMode
import com.destroyedteam.nemessixpaste.secure.SecureStorageNotice
import com.destroyedteam.nemessixpaste.secure.SecureStorageStatusRegistry
import com.destroyedteam.nemessixpaste.sync.NearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.syncv4.discovery.MdnsPairingV4BeaconRegistry
import com.destroyedteam.nemessixpaste.syncv4.group.LegacyBridgePeerView
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupConflictInfo
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupStatusSnapshot
import com.destroyedteam.nemessixpaste.ui.DeviceDetail
import com.destroyedteam.nemessixpaste.ui.NearbyDeviceDetail
import com.destroyedteam.nemessixpaste.ui.ScreenProvider
import com.destroyedteam.nemessixpaste.ui.devices.CurrentDeviceDialog
import com.destroyedteam.nemessixpaste.ui.devices.rememberDeviceGroups
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize
import com.destroyedteam.nemessixpaste.utils.DeviceUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.currentKoinScope
import org.koin.compose.koinInject

private val DEVICE_PANE_NARROW_BREAKPOINT = 576.dp
private val SYNC_ONLINE_GREEN = Color(0xFF22C55E)
private const val COMPILE_STATUS_CONFLICT_USER_RESOLVE = "CONFLICT_USER_RESOLVE"
private const val LEGACY_UPGRADE_APPROVAL_REQUIRED = "LEGACY_UPGRADE_APPROVAL_REQUIRED"

enum class ConnectionsModal {
    NONE,
    ADD_DEVICE,
    NETWORK_ADVANCED,
}

private data class DeviceRenameTarget(
    val id: String,
    val currentName: String,
)

private data class DeviceRemoveTarget(
    val id: String,
    val displayName: String,
    val memberDeviceId: String?,
)

private enum class DeviceStatusDotTone {
    ONLINE,
    WARNING,
    MUTED,
}

/** Unified Sync & Devices workspace pane. Hosts Add Device & Network Advanced modals inline. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ManagementDevicePane(
    modifier: Modifier = Modifier,
    initialModal: ConnectionsModal = ConnectionsModal.NONE,
    onModalDismissed: (() -> Unit)? = null,
    mdnsBeaconRegistry: MdnsPairingV4BeaconRegistry? = null,
    syncGroupDao: SyncGroupDao? = null,
) {
    val screens = koinInject<ScreenProvider>()
    val copywriter = koinInject<GlobalCopywriter>()
    val syncManager = koinInject<SyncManager>()
    val nearbyManager = koinInject<NearbyDeviceManager>()
    val bonjour = koinInject<PasteBonjourService>()
    val deviceUtils = koinInject<DeviceUtils>()
    val platform = koinInject<Platform>()
    val koinScope = currentKoinScope()
    val syncGroupService = remember(koinScope) { koinScope.getOrNull<SyncGroupService>() }
    val appControl = remember(koinScope) { koinScope.getOrNull<AppControl>() }
    val configManager = remember(koinScope) { koinScope.getOrNull<CommonConfigManager>() }
    val resolvedBeaconRegistry =
        mdnsBeaconRegistry ?: remember(koinScope) { koinScope.getOrNull<MdnsPairingV4BeaconRegistry>() }
    val resolvedSyncGroupDao =
        syncGroupDao ?: remember(koinScope) { koinScope.getOrNull<SyncGroupDao>() }
    val palette = LocalManagementPalette.current
    val groups = rememberDeviceGroups()
    val nearby by nearbyManager.nearbySyncInfos.collectAsState()
    val emptyGroupFlow = remember { MutableStateFlow<SyncGroupStatusSnapshot?>(null) }
    val syncGroupStatus by (syncGroupService?.status ?: emptyGroupFlow).collectAsState()
    val emptyAppInstanceV4IdsFlow = remember { MutableStateFlow<Map<String, String>>(emptyMap()) }
    val appInstanceV4IdsFlow = resolvedBeaconRegistry?.appInstanceV4Ids ?: emptyAppInstanceV4IdsFlow
    val appInstanceV4Ids by appInstanceV4IdsFlow.collectAsState()
    val emptyKnownPeerEndpointsFlow = remember { MutableStateFlow<Map<String, Set<String>>>(emptyMap()) }
    val knownPeerEndpointsFlow = resolvedBeaconRegistry?.knownPeerEndpoints ?: emptyKnownPeerEndpointsFlow
    val knownPeerEndpoints by knownPeerEndpointsFlow.collectAsState()
    var persistedPeerEndpoints by remember { mutableStateOf<Map<String, Set<String>>>(emptyMap()) }
    val emptyConfigFlow = remember { MutableStateFlow<AppConfig?>(null) }
    val configSnapshot by (configManager?.config ?: emptyConfigFlow).collectAsState()
    val syncEnabled = configSnapshot?.enableSync ?: true
    val secureStorageNotice by SecureStorageStatusRegistry.notice.collectAsState()
    val scope = rememberCoroutineScope()

    var activeModal by remember(initialModal) { mutableStateOf(initialModal) }
    var addDeviceInitialTab by remember { mutableIntStateOf(0) }
    var addDeviceTargetEndpoint by remember { mutableStateOf<String?>(null) }
    var offlineExpanded by rememberSaveable { mutableStateOf(false) }
    var showCurrent by rememberSaveable { mutableStateOf(false) }
    var showRenameDialog by rememberSaveable { mutableStateOf(false) }
    var renameDraft by rememberSaveable { mutableStateOf("") }
    var renamingGroup by remember { mutableStateOf(false) }
    var renameGroupError by remember { mutableStateOf<String?>(null) }
    var renameDeviceTarget by remember { mutableStateOf<DeviceRenameTarget?>(null) }
    var removeDeviceTarget by remember { mutableStateOf<DeviceRemoveTarget?>(null) }
    var removingDevice by remember { mutableStateOf(false) }
    var removeDeviceError by remember { mutableStateOf<String?>(null) }
    var resolvingConflict by remember { mutableStateOf(false) }
    var upgradingPeerId by remember { mutableStateOf<String?>(null) }
    var waitingUpgradePeerIds by remember { mutableStateOf(emptySet<String>()) }
    var connectingNearbyId by remember { mutableStateOf<String?>(null) }
    var requestFailed by remember { mutableStateOf(false) }
    var requestErrorMessage by remember { mutableStateOf<String?>(null) }
    // Device name lookup is a platform operation; do not execute it in composition.
    var currentName by remember { mutableStateOf<String?>(null) }

    fun openAddDevice(
        tab: Int = 0,
        targetEndpoint: String? = null,
    ) {
        addDeviceInitialTab = tab
        addDeviceTargetEndpoint = targetEndpoint
        activeModal = ConnectionsModal.ADD_DEVICE
    }

    fun dismissModal() {
        activeModal = ConnectionsModal.NONE
        addDeviceTargetEndpoint = null
        onModalDismissed?.invoke()
    }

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
            requestErrorMessage = null
            requestFailed = true
        }
    }
    LaunchedEffect(syncGroupService) {
        syncGroupService?.let { service ->
            try {
                withContext(Dispatchers.IO) { service.refreshStatusSnapshot() }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Keep any already-published snapshot visible if refresh fails.
            }
        }
    }
    LaunchedEffect(resolvedSyncGroupDao, syncGroupStatus?.members) {
        val dao = resolvedSyncGroupDao
        val activeMembers =
            syncGroupStatus
                ?.members
                .orEmpty()
                .filter { it.state != GroupMemberRecord.STATE_REVOKED }
        if (dao == null || activeMembers.isEmpty()) {
            persistedPeerEndpoints = emptyMap()
            return@LaunchedEffect
        }
        try {
            persistedPeerEndpoints =
                withContext(Dispatchers.IO) {
                    buildMap {
                        for (member in activeMembers) {
                            val endpoints =
                                dao
                                    .getEndpointsByDeviceId(member.deviceId)
                                    .mapNotNull { record ->
                                        record.endpoint
                                            .trim()
                                            .lowercase()
                                            .takeIf { it.isNotEmpty() }
                                    }.toSet()
                            if (endpoints.isNotEmpty()) {
                                put(member.deviceId, endpoints)
                            }
                        }
                    }
                }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Keep any previously loaded persisted endpoints if DB lookup fails.
        }
    }

    fun requestRefresh(
        ids: List<String> = emptyList(),
        discovery: Boolean = false,
    ) {
        scope.launch {
            requestFailed = false
            requestErrorMessage = null
            try {
                withContext(Dispatchers.Default) {
                    if (discovery) bonjour.refreshAll()
                    syncManager.refresh(ids)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                requestErrorMessage = null
                requestFailed = true
            }
        }
    }

    fun connectNearbyInline(device: SyncInfo) {
        val instanceId = device.appInfo.appInstanceId
        if (connectingNearbyId != null) return
        val allowed =
            appControl?.isDeviceConnectionEnabled(syncManager.getSyncHandlers().size + 1) ?: true
        if (!allowed) return
        connectingNearbyId = instanceId
        requestFailed = false
        requestErrorMessage = null
        scope.launch {
            try {
                withContext(Dispatchers.Default) {
                    syncManager.updateSyncInfo(device)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                requestErrorMessage = null
                requestFailed = true
            } finally {
                if (connectingNearbyId == instanceId) {
                    connectingNearbyId = null
                }
            }
        }
    }

    if (showCurrent) {
        CurrentDeviceDialog { showCurrent = false }
    }
    if (showRenameDialog && syncGroupService != null) {
        SyncGroupRenameDialog(
            value = renameDraft,
            onValueChange = {
                renameDraft = it
                renameGroupError = null
            },
            busy = renamingGroup,
            errorMessage = renameGroupError,
            copywriter = copywriter,
            onDismiss = {
                if (!renamingGroup) {
                    showRenameDialog = false
                    renameGroupError = null
                }
            },
            onConfirm = {
                val trimmed = renameDraft.trim()
                if (trimmed.isNotEmpty() && !renamingGroup) {
                    renamingGroup = true
                    renameGroupError = null
                    requestFailed = false
                    requestErrorMessage = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                syncGroupService.renameGroup(trimmed)
                            }.onSuccess {
                                showRenameDialog = false
                                renameGroupError = null
                            }.onFailure { err ->
                                val message =
                                    err.message?.takeIf { it.isNotBlank() }
                                        ?: copywriter.getText("management_device_action_failed")
                                renameGroupError = message
                                requestErrorMessage = message
                                requestFailed = true
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (err: Exception) {
                            val message =
                                err.message?.takeIf { it.isNotBlank() }
                                    ?: copywriter.getText("management_device_action_failed")
                            renameGroupError = message
                            requestErrorMessage = message
                            requestFailed = true
                        } finally {
                            renamingGroup = false
                        }
                    }
                }
            },
        )
    }
    renameDeviceTarget?.let { target ->
        DeviceNoteRenameDialog(
            initialName = target.currentName,
            copywriter = copywriter,
            onDismiss = { renameDeviceTarget = null },
            onConfirm = { trimmed ->
                syncManager.updateNoteName(target.id, trimmed)
                renameDeviceTarget = null
            },
        )
    }
    removeDeviceTarget?.let { target ->
        ManagementRemoveDeviceDialog(
            name = target.displayName,
            busy = removingDevice,
            errorMessage = removeDeviceError,
            onCancel = {
                if (!removingDevice) {
                    removeDeviceTarget = null
                    removeDeviceError = null
                }
            },
            onRemove = {
                if (removingDevice) return@ManagementRemoveDeviceDialog
                val memberDeviceId = target.memberDeviceId
                if (memberDeviceId != null && syncGroupService != null) {
                    removingDevice = true
                    removeDeviceError = null
                    requestFailed = false
                    requestErrorMessage = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                syncGroupService.revokeMember(memberDeviceId, "user_removed")
                            }.onSuccess {
                                syncManager.removeSyncHandler(target.id)
                                removeDeviceTarget = null
                                removeDeviceError = null
                            }.onFailure { err ->
                                val message =
                                    err.message?.takeIf { it.isNotBlank() }
                                        ?: copywriter.getText("management_device_action_failed")
                                removeDeviceError = message
                                requestErrorMessage = message
                                requestFailed = true
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (err: Exception) {
                            val message =
                                err.message?.takeIf { it.isNotBlank() }
                                    ?: copywriter.getText("management_device_action_failed")
                            removeDeviceError = message
                            requestErrorMessage = message
                            requestFailed = true
                        } finally {
                            removingDevice = false
                        }
                    }
                } else {
                    removeDeviceTarget = null
                    removeDeviceError = null
                    syncManager.removeSyncHandler(target.id)
                }
            },
        )
    }

    when (activeModal) {
        ConnectionsModal.ADD_DEVICE -> {
            ManagementAddDeviceDialog(
                initialTab = addDeviceInitialTab,
                initialTargetEndpoint = addDeviceTargetEndpoint,
                onDismiss = { dismissModal() },
            )
        }
        ConnectionsModal.NETWORK_ADVANCED -> {
            ManagementNetworkAdvancedDialog(
                onDismiss = { dismissModal() },
            )
        }
        ConnectionsModal.NONE -> Unit
    }

    val runtimeDeviceIds =
        remember(groups.online, groups.offline) {
            (groups.online + groups.offline).flatMap { listOf(it.appInstanceId, it.deviceId) }.toSet()
        }
    val extraV4Members =
        remember(syncGroupStatus, runtimeDeviceIds) {
            syncGroupStatus
                ?.members
                .orEmpty()
                .filter { member ->
                    member.deviceId != syncGroupStatus?.localDeviceId &&
                        member.state != GroupMemberRecord.STATE_REVOKED &&
                        member.deviceId !in runtimeDeviceIds &&
                        (member.legacyAppInstanceId == null || member.legacyAppInstanceId !in runtimeDeviceIds)
                }
        }
    val coveredLegacyIds =
        remember(runtimeDeviceIds, extraV4Members) {
            runtimeDeviceIds + extraV4Members.mapNotNull { it.legacyAppInstanceId }
        }
    val extraLegacyPeers =
        remember(syncGroupStatus, coveredLegacyIds) {
            syncGroupStatus
                ?.legacyPeers
                .orEmpty()
                .filter { peer -> !peer.migratedToV4 && peer.appInstanceId !in coveredLegacyIds }
        }
    val filteredNearby =
        remember(nearby, syncGroupStatus, appInstanceV4Ids, knownPeerEndpoints, persistedPeerEndpoints) {
            val pairedV4Ids =
                buildSet {
                    syncGroupStatus?.localDeviceId?.let(::add)
                    for (member in syncGroupStatus?.members.orEmpty()) {
                        if (member.state == GroupMemberRecord.STATE_REVOKED) continue
                        add(member.deviceId)
                        member.legacyAppInstanceId?.takeIf(String::isNotBlank)?.let(::add)
                    }
                }
            val knownPairedEndpoints =
                buildSet {
                    syncGroupStatus?.activeChannels?.values?.forEach { channel ->
                        val ep = channel.endpoint.trim().lowercase()
                        if (ep.isNotEmpty()) add(ep)
                    }
                    for (deviceId in pairedV4Ids) {
                        knownPeerEndpoints[deviceId]?.forEach { ep ->
                            val normalized = ep.trim().lowercase()
                            if (normalized.isNotEmpty()) add(normalized)
                        }
                        persistedPeerEndpoints[deviceId]?.forEach { ep ->
                            val normalized = ep.trim().lowercase()
                            if (normalized.isNotEmpty()) add(normalized)
                        }
                    }
                }
            nearby.filterNot { info ->
                val endpoint = info.endpointInfo
                val mappedV4Id = appInstanceV4Ids[info.appInfo.appInstanceId]
                info.appInfo.appInstanceId in pairedV4Ids ||
                    (mappedV4Id != null && mappedV4Id in pairedV4Ids) ||
                    endpoint.deviceId in pairedV4Ids ||
                    endpoint.hostInfoList.any { host ->
                        val cleanedHost =
                            host.hostAddress
                                .trim()
                                .removeSurrounding("[", "]")
                                .substringBefore('%')
                        formatHostPort(cleanedHost, endpoint.port).lowercase() in knownPairedEndpoints
                    }
            }
        }
    val totalSyncedDevices =
        groups.online.size + groups.offline.size + extraV4Members.size + extraLegacyPeers.size
    val hasAnyPairedDevices = totalSyncedDevices > 0

    BoxWithConstraints(modifier.fillMaxSize()) {
        val isNarrow = maxWidth < DEVICE_PANE_NARROW_BREAKPOINT
        val contentPadding = if (isNarrow) AppUISize.medium else AppUISize.xxLarge

        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("management.devices"),
            contentPadding = PaddingValues(contentPadding),
            verticalArrangement = Arrangement.spacedBy(AppUISize.small2X),
        ) {
            item("header") {
                SyncDevicesStatusHeader(
                    syncEnabled = syncEnabled,
                    syncToggleEnabled = configManager != null,
                    totalSyncedDevices = totalSyncedDevices,
                    syncGroupStatus = syncGroupStatus,
                    isNarrow = isNarrow,
                    copywriter = copywriter,
                    onToggleSync = { enabled ->
                        configManager?.updateConfig("enableSync", enabled)
                    },
                    onAddDevice = { openAddDevice(tab = 0) },
                    onOpenNetworkAdvanced = { activeModal = ConnectionsModal.NETWORK_ADVANCED },
                    onRenameGroup = {
                        renameDraft = syncGroupStatus?.groupName.orEmpty()
                        renameGroupError = null
                        showRenameDialog = true
                    },
                )
                Spacer(Modifier.height(AppUISize.small3X))
            }

            secureStorageNotice?.let { notice ->
                if (notice.requiresRecoveryPrompt ||
                    notice.corruptBackupPath != null ||
                    notice.mode == SecureStorageMode.LINUX_FILE_0600_FALLBACK
                ) {
                    item("secure-storage-banner") {
                        SecureStorageNoticeCard(
                            notice = notice,
                            copywriter = copywriter,
                            onRepair = { openAddDevice(tab = 0) },
                        )
                    }
                }
            }

            syncGroupStatus?.let { status ->
                if (status.compileStatus == COMPILE_STATUS_CONFLICT_USER_RESOLVE && status.conflict != null) {
                    item("syncgroup-conflict") {
                        SyncGroupConflictBanner(
                            status = status,
                            conflict = status.conflict,
                            busy = resolvingConflict,
                            copywriter = copywriter,
                            onKeepAdmin = { keepDeviceId ->
                                if (resolvingConflict || syncGroupService == null) return@SyncGroupConflictBanner
                                resolvingConflict = true
                                scope.launch {
                                    try {
                                        syncGroupService.resolveTwoAdminConflict(keepDeviceId)
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (_: Exception) {
                                        requestFailed = true
                                    } finally {
                                        resolvingConflict = false
                                    }
                                }
                            },
                        )
                    }
                }

                val upgradablePeers = status.legacyPeers.filter { it.supportsV4Upgrade && !it.migratedToV4 }
                items(upgradablePeers, key = { "upgrade-${it.appInstanceId}" }) { legacyPeer ->
                    LegacyV2UpgradeCard(
                        peer = legacyPeer,
                        busy = upgradingPeerId != null,
                        waitingForPeer = legacyPeer.appInstanceId in waitingUpgradePeerIds,
                        copywriter = copywriter,
                        onConfirmUpgrade = {
                            if (upgradingPeerId != null || syncGroupService == null) return@LegacyV2UpgradeCard
                            upgradingPeerId = legacyPeer.appInstanceId
                            scope.launch {
                                try {
                                    if (legacyPeer.awaitingLocalConfirmation) {
                                        legacyPeer.upgradeVerificationCode
                                            ?.replace(" ", "")
                                            ?.trim()
                                            ?.takeIf { it.length == 6 && it.all(Char::isDigit) }
                                            ?.let { code ->
                                                syncGroupService.approveLegacyV2ToV4Upgrade(
                                                    legacyAppInstanceId = legacyPeer.appInstanceId,
                                                    verificationCode = code,
                                                )
                                            }
                                    }
                                    val result =
                                        syncGroupService.initiateLegacyV2ToV4Upgrade(
                                            legacyAppInstanceId = legacyPeer.appInstanceId,
                                        )
                                    if (result.isSuccess) {
                                        waitingUpgradePeerIds = waitingUpgradePeerIds - legacyPeer.appInstanceId
                                    } else {
                                        val errMsg = result.exceptionOrNull()?.message.orEmpty()
                                        if (errMsg.contains(LEGACY_UPGRADE_APPROVAL_REQUIRED)) {
                                            waitingUpgradePeerIds = waitingUpgradePeerIds + legacyPeer.appInstanceId
                                        } else {
                                            openAddDevice(tab = 0)
                                        }
                                    }
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    requestFailed = true
                                } finally {
                                    upgradingPeerId = null
                                }
                            }
                        },
                    )
                }
            }

            item("my-devices-heading") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = copywriter.getText("management_sync_devices_my_devices"),
                        color = palette.secondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(AppUISize.small3X),
                        verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
                    ) {
                        if (groups.offline.isNotEmpty()) {
                            ManagementAction(
                                id = "devices.offline-toggle",
                                label =
                                    copywriter.getText(
                                        if (offlineExpanded) {
                                            "management_devices_hide_offline"
                                        } else {
                                            "management_devices_show_offline"
                                        },
                                        groups.offline.size.toString(),
                                    ),
                            ) {
                                offlineExpanded = !offlineExpanded
                            }
                        }
                        ManagementAction(
                            id = "devices.refresh",
                            label = copywriter.getText("refresh"),
                        ) {
                            requestRefresh(discovery = true)
                        }
                    }
                }
            }

            item("current") {
                CurrentDeviceRow(
                    title = currentName ?: copywriter.getText("current_device"),
                    platformName = formatDisplayPlatformName(platform.name),
                    localBadge = copywriter.getText("management_devices_local"),
                    onClick = { showCurrent = true },
                )
            }

            if (!hasAnyPairedDevices) {
                item("paired-empty") {
                    EmptyDevicesCard(
                        title = copywriter.getText("management_sync_devices_empty_title"),
                        description = copywriter.getText("management_sync_devices_empty_desc"),
                        actionLabel = copywriter.getText("management_sync_devices_add"),
                        onAddDevice = { openAddDevice(tab = 0) },
                    )
                }
            }

            items(groups.online, key = { "paired-${it.appInstanceId}" }) { device ->
                LiveSyncedDeviceRow(
                    device = device,
                    syncEnabled = syncEnabled,
                    syncGroupStatus = syncGroupStatus,
                    copywriter = copywriter,
                    showReconnect = false,
                    onOpenDetails = { screens.navigate(DeviceDetail(device.appInstanceId)) },
                    onRename = { id, displayName ->
                        renameDeviceTarget = DeviceRenameTarget(id = id, currentName = displayName)
                    },
                    onReconnect = null,
                    onRemove = { id, displayName, memberDeviceId ->
                        removeDeviceError = null
                        removeDeviceTarget =
                            DeviceRemoveTarget(
                                id = id,
                                displayName = displayName,
                                memberDeviceId = memberDeviceId,
                            )
                    },
                )
            }

            items(extraV4Members, key = { "v4member-${it.deviceId}" }) { member ->
                val targetId = member.legacyAppInstanceId ?: member.deviceId
                val title = member.effectiveDisplayName()
                val isOnline = syncGroupStatus?.activeChannels?.get(member.deviceId) != null
                val isQuarantined = member.state == GroupMemberRecord.STATE_QUARANTINED
                val isLegacy = member.legacyAppInstanceId != null && !member.migratedToV4
                val (statusLabel, dotTone) =
                    when {
                        isQuarantined ->
                            copywriter.getText("syncgroup_quarantined_badge") to DeviceStatusDotTone.WARNING
                        isLegacy ->
                            copywriter.getText("management_sync_devices_needs_upgrade") to DeviceStatusDotTone.WARNING
                        isOnline && syncEnabled ->
                            copywriter.getText("management_sync_devices_online") to DeviceStatusDotTone.ONLINE
                        else ->
                            copywriter.getText("sync_status_disconnected") to DeviceStatusDotTone.MUTED
                    }
                SyncedDeviceRow(
                    rowId = "devices.v4.${member.deviceId}",
                    menuOwnerId = member.deviceId,
                    title = title,
                    statusLabel = statusLabel,
                    dotTone = dotTone,
                    copywriter = copywriter,
                    onOpenDetails = { screens.navigate(DeviceDetail(targetId)) },
                    onRename = {
                        renameDeviceTarget = DeviceRenameTarget(id = targetId, currentName = title)
                    },
                    onReconnect = if (!isOnline) ({ requestRefresh(listOf(targetId)) }) else null,
                    onRemove = {
                        removeDeviceError = null
                        removeDeviceTarget =
                            DeviceRemoveTarget(
                                id = targetId,
                                displayName = title,
                                memberDeviceId = member.deviceId,
                            )
                    },
                )
            }

            items(extraLegacyPeers, key = { "legacy-peer-${it.appInstanceId}" }) { legacyPeer ->
                SyncedDeviceRow(
                    rowId = "devices.legacy.${legacyPeer.appInstanceId}",
                    menuOwnerId = legacyPeer.appInstanceId,
                    title = legacyPeer.deviceName,
                    statusLabel = copywriter.getText("management_sync_devices_needs_upgrade"),
                    dotTone = DeviceStatusDotTone.WARNING,
                    copywriter = copywriter,
                    onOpenDetails = { screens.navigate(DeviceDetail(legacyPeer.appInstanceId)) },
                    onRename = {
                        renameDeviceTarget =
                            DeviceRenameTarget(
                                id = legacyPeer.appInstanceId,
                                currentName = legacyPeer.deviceName,
                            )
                    },
                    onReconnect = null,
                    onRemove = {
                        removeDeviceError = null
                        removeDeviceTarget =
                            DeviceRemoveTarget(
                                id = legacyPeer.appInstanceId,
                                displayName = legacyPeer.deviceName,
                                memberDeviceId = null,
                            )
                    },
                )
            }

            if (offlineExpanded) {
                items(groups.offline, key = { "offline-${it.appInstanceId}" }) { device ->
                    LiveSyncedDeviceRow(
                        device = device,
                        syncEnabled = syncEnabled,
                        syncGroupStatus = syncGroupStatus,
                        copywriter = copywriter,
                        showReconnect = true,
                        onOpenDetails = { screens.navigate(DeviceDetail(device.appInstanceId)) },
                        onRename = { id, displayName ->
                            renameDeviceTarget = DeviceRenameTarget(id = id, currentName = displayName)
                        },
                        onReconnect = { requestRefresh(listOf(device.appInstanceId)) },
                        onRemove = { id, displayName, memberDeviceId ->
                            removeDeviceTarget =
                                DeviceRemoveTarget(
                                    id = id,
                                    displayName = displayName,
                                    memberDeviceId = memberDeviceId,
                                )
                        },
                    )
                }
            }

            if (requestFailed) {
                item("request-error") {
                    Text(
                        text = requestErrorMessage ?: copywriter.getText("management_devices_refresh_failed"),
                        color = palette.danger,
                        fontSize = 13.sp,
                        modifier = Modifier.testTag("devices.error"),
                    )
                }
            }

            if (filteredNearby.isNotEmpty()) {
                item("nearby-heading") {
                    Spacer(Modifier.height(AppUISize.medium))
                    Text(
                        text = copywriter.getText("nearby_devices"),
                        color = palette.secondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                items(filteredNearby, key = { "nearby-${it.appInfo.appInstanceId}" }) { device ->
                    NearbyDeviceInlineRow(
                        device = device,
                        connecting = connectingNearbyId == device.appInfo.appInstanceId,
                        copywriter = copywriter,
                        onOpenDetails = { screens.navigate(NearbyDeviceDetail(device.appInfo.appInstanceId)) },
                        onConnect = { connectNearbyInline(device) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncDevicesStatusHeader(
    syncEnabled: Boolean,
    syncToggleEnabled: Boolean,
    totalSyncedDevices: Int,
    syncGroupStatus: SyncGroupStatusSnapshot?,
    isNarrow: Boolean,
    copywriter: GlobalCopywriter,
    onToggleSync: (Boolean) -> Unit,
    onAddDevice: () -> Unit,
    onOpenNetworkAdvanced: () -> Unit,
    onRenameGroup: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val statusDotColor =
        when {
            !syncEnabled -> palette.secondary
            totalSyncedDevices > 0 -> if (palette.isHighContrast) palette.action else SYNC_ONLINE_GREEN
            else -> palette.link
        }
    val statusText =
        when {
            !syncEnabled -> copywriter.getText("management_sync_devices_status_paused")
            totalSyncedDevices > 0 ->
                copywriter.getText(
                    "management_sync_devices_status_synced",
                    (totalSyncedDevices + 1).toString(),
                )
            else -> copywriter.getText("management_sync_devices_status_ready")
        }

    val titleBlock: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(AppUISize.tiny)) {
            Text(
                text = copywriter.getText("management_sync_devices"),
                modifier = Modifier.testTag("management.title").semantics { heading() },
                color = palette.text,
                fontSize = 22.sp,
                lineHeight = 30.sp,
                fontWeight = FontWeight.SemiBold,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppUISize.tiny),
                verticalArrangement = Arrangement.spacedBy(AppUISize.tiny3X),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppUISize.tiny),
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusDotColor),
                    )
                    Text(
                        text = statusText,
                        modifier = Modifier.testTag("management.syncgroup.member-count"),
                        color = palette.secondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                }
                syncGroupStatus?.let { status ->
                    Text(
                        text = "·",
                        color = palette.secondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                    Row(
                        modifier =
                            Modifier
                                .testTag("management.syncgroup.rename")
                                .clip(RoundedCornerShape(palette.controlRadius))
                                .clickable(role = Role.Button, onClick = onRenameGroup)
                                .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = status.groupName.ifBlank { copywriter.getText("syncgroup_rename_action") },
                            modifier = Modifier.testTag("management.syncgroup.name"),
                            color = palette.link,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Edit,
                            contentDescription = null,
                            modifier = Modifier.size(13.dp),
                            tint = palette.secondary,
                        )
                    }
                }
            }
        }
    }

    val controlsBlock: @Composable () -> Unit = {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppUISize.small3X),
            verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Switch(
                checked = syncEnabled,
                onCheckedChange = onToggleSync,
                enabled = syncToggleEnabled,
                modifier =
                    Modifier
                        .testTag("devices.sync-toggle")
                        .semantics {
                            contentDescription = copywriter.getText("management_sync_devices_master_switch")
                        },
            )
            ManagementAction(
                id = "devices.add",
                label = copywriter.getText("management_sync_devices_add"),
                primary = true,
                onClick = onAddDevice,
            )
            ManagementAction(
                id = "devices.network-advanced",
                label = copywriter.getText("management_sync_devices_network_advanced"),
                primary = false,
                onClick = onOpenNetworkAdvanced,
            )
        }
    }

    if (isNarrow) {
        Column(
            modifier = Modifier.fillMaxWidth().testTag("management.syncgroup.header"),
            verticalArrangement = Arrangement.spacedBy(AppUISize.small2X),
        ) {
            titleBlock()
            controlsBlock()
        }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth().testTag("management.syncgroup.header"),
            horizontalArrangement = Arrangement.spacedBy(AppUISize.medium),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                titleBlock()
            }
            controlsBlock()
        }
    }
}

@Composable
private fun CurrentDeviceRow(
    title: String,
    platformName: String,
    localBadge: String,
    onClick: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)
    val pillShape = RoundedCornerShape(palette.controlRadius)
    var focused by remember { mutableStateOf(false) }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("devices.current")
                .onFocusChanged { focused = it.hasFocus }
                .clip(shape)
                .background(palette.card, shape)
                .border(
                    if (focused) AppUISize.tiny4X else AppUISize.tiny5X,
                    if (focused) palette.focus else palette.border,
                    shape,
                ).clickable(role = Role.Button, onClick = onClick)
                .heightIn(min = 66.dp)
                .padding(horizontal = AppUISize.large, vertical = AppUISize.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppUISize.medium),
    ) {
        Box(
            modifier =
                Modifier
                    .size(38.dp)
                    .background(palette.sidebar, RoundedCornerShape(AppUISize.small3X)),
            contentAlignment = Alignment.Center,
        ) {
            ManagementIcon("devices", Modifier.size(AppUISize.xLarge), palette.action)
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(AppUISize.tiny3X),
        ) {
            Text(
                text = title,
                modifier = Modifier.testTag("devices.current.title"),
                color = palette.text,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = platformName,
                modifier = Modifier.testTag("devices.current.subtitle"),
                color = palette.secondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier =
                Modifier
                    .background(palette.sidebar, pillShape)
                    .border(AppUISize.tiny5X, palette.border, pillShape)
                    .padding(horizontal = AppUISize.small3X, vertical = AppUISize.tiny3X),
        ) {
            Text(
                text = localBadge,
                color = palette.secondary,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun EmptyDevicesCard(
    title: String,
    description: String,
    actionLabel: String,
    onAddDevice: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("devices.empty")
                .background(palette.card, shape)
                .border(AppUISize.tiny5X, palette.border, shape)
                .padding(horizontal = AppUISize.large, vertical = AppUISize.xLarge),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppUISize.small3X),
    ) {
        Box(
            modifier =
                Modifier
                    .size(42.dp)
                    .background(palette.sidebar, RoundedCornerShape(AppUISize.small3X)),
            contentAlignment = Alignment.Center,
        ) {
            ManagementIcon("sync", Modifier.size(AppUISize.xLarge), palette.action)
        }
        Text(
            text = title,
            modifier = Modifier.testTag("devices.empty.title"),
            color = palette.text,
            fontSize = 15.sp,
            lineHeight = 21.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = description,
            modifier = Modifier.testTag("devices.empty.subtitle"),
            color = palette.secondary,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        Spacer(Modifier.height(AppUISize.tiny2X))
        ManagementAction(
            id = "devices.start-pairing",
            label = actionLabel,
            primary = true,
            onClick = onAddDevice,
        )
    }
}

@Composable
private fun LiveSyncedDeviceRow(
    device: SyncRuntimeInfo,
    syncEnabled: Boolean,
    syncGroupStatus: SyncGroupStatusSnapshot?,
    copywriter: GlobalCopywriter,
    showReconnect: Boolean,
    onOpenDetails: () -> Unit,
    onRename: (id: String, displayName: String) -> Unit,
    onReconnect: (() -> Unit)?,
    onRemove: (id: String, displayName: String, memberDeviceId: String?) -> Unit,
) {
    val row = managementDeviceRow(device, copywriter::getText)
    val member =
        syncGroupStatus?.members?.firstOrNull {
            it.deviceId == device.deviceId ||
                it.deviceId == device.appInstanceId ||
                it.legacyAppInstanceId == device.appInstanceId
        }
    val legacyPeer =
        syncGroupStatus?.legacyPeers?.firstOrNull {
            it.appInstanceId == device.appInstanceId && !it.migratedToV4
        }
    val isQuarantined = member?.state == GroupMemberRecord.STATE_QUARANTINED
    val isLegacyUnupgraded =
        legacyPeer != null || (member != null && member.legacyAppInstanceId != null && !member.migratedToV4)

    val (statusLabel, dotTone) =
        when {
            isQuarantined ->
                copywriter.getText("syncgroup_quarantined_badge") to DeviceStatusDotTone.WARNING
            isLegacyUnupgraded ->
                copywriter.getText("management_sync_devices_needs_upgrade") to DeviceStatusDotTone.WARNING
            else -> {
                val tone =
                    when (device.connectState) {
                        SyncState.CONNECTED ->
                            if (syncEnabled && (device.allowSend || device.allowReceive)) {
                                DeviceStatusDotTone.ONLINE
                            } else {
                                DeviceStatusDotTone.MUTED
                            }
                        SyncState.CONNECTING,
                        SyncState.UNVERIFIED,
                        SyncState.UNMATCHED,
                        SyncState.INCOMPATIBLE,
                        -> DeviceStatusDotTone.WARNING
                        else -> DeviceStatusDotTone.MUTED
                    }
                row.status to tone
            }
        }

    SyncedDeviceRow(
        rowId = "devices.paired.${row.id}",
        menuOwnerId = row.id,
        title = row.title,
        statusLabel = statusLabel,
        dotTone = dotTone,
        copywriter = copywriter,
        onOpenDetails = onOpenDetails,
        onRename = { onRename(row.id, row.title) },
        onReconnect = if (showReconnect) onReconnect else null,
        onRemove = { onRemove(row.id, row.title, member?.deviceId) },
    )
}

@Composable
private fun SyncedDeviceRow(
    rowId: String,
    menuOwnerId: String,
    title: String,
    statusLabel: String,
    dotTone: DeviceStatusDotTone,
    copywriter: GlobalCopywriter,
    onOpenDetails: () -> Unit,
    onRename: () -> Unit,
    onReconnect: (() -> Unit)?,
    onRemove: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val dark = palette.window.luminance() < 0.5f
    val shape = RoundedCornerShape(palette.groupRadius)
    var focused by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }

    val dotColor =
        when (dotTone) {
            DeviceStatusDotTone.ONLINE -> if (palette.isHighContrast) palette.action else SYNC_ONLINE_GREEN
            DeviceStatusDotTone.WARNING -> if (palette.isHighContrast) palette.text else amberBorderColor(dark)
            DeviceStatusDotTone.MUTED -> palette.secondary
        }
    val statusTextColor =
        if (dotTone == DeviceStatusDotTone.WARNING && !palette.isHighContrast) {
            amberTextColor(dark)
        } else {
            palette.secondary
        }

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(rowId)
                .onFocusChanged { focused = it.hasFocus }
                .clip(shape)
                .background(palette.card, shape)
                .border(
                    if (focused) AppUISize.tiny4X else AppUISize.tiny5X,
                    if (focused) palette.focus else palette.border,
                    shape,
                ).clickable(role = Role.Button, onClick = onOpenDetails)
                .heightIn(min = 66.dp)
                .padding(horizontal = AppUISize.large, vertical = AppUISize.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppUISize.medium),
    ) {
        Box(
            modifier =
                Modifier
                    .size(38.dp)
                    .background(palette.sidebar, RoundedCornerShape(AppUISize.small3X)),
            contentAlignment = Alignment.Center,
        ) {
            ManagementIcon("devices", Modifier.size(AppUISize.xLarge), palette.action)
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(AppUISize.tiny3X),
        ) {
            Text(
                text = title,
                modifier = Modifier.testTag("$rowId.title"),
                color = palette.text,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                )
                Text(
                    text = statusLabel,
                    modifier = Modifier.testTag("$rowId.subtitle"),
                    color = statusTextColor,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(modifier = Modifier.wrapContentSize(Alignment.TopEnd)) {
            Box(
                modifier =
                    Modifier
                        .size(32.dp)
                        .testTag("devices.menu.$menuOwnerId")
                        .clip(RoundedCornerShape(palette.controlRadius))
                        .clickable(role = Role.Button, onClick = { menuExpanded = true }),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.More_vert,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = palette.secondary,
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                modifier = Modifier.background(palette.card),
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = copywriter.getText("management_sync_devices_menu_rename"),
                            color = palette.text,
                            fontSize = 13.sp,
                        )
                    },
                    modifier = Modifier.testTag("devices.menu.$menuOwnerId.rename"),
                    onClick = {
                        menuExpanded = false
                        onRename()
                    },
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = copywriter.getText("management_sync_devices_menu_details"),
                            color = palette.text,
                            fontSize = 13.sp,
                        )
                    },
                    modifier = Modifier.testTag("devices.menu.$menuOwnerId.details"),
                    onClick = {
                        menuExpanded = false
                        onOpenDetails()
                    },
                )
                if (onReconnect != null) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = copywriter.getText("management_devices_reconnect"),
                                color = palette.text,
                                fontSize = 13.sp,
                            )
                        },
                        modifier = Modifier.testTag("devices.menu.$menuOwnerId.reconnect"),
                        onClick = {
                            menuExpanded = false
                            onReconnect()
                        },
                    )
                }
                DropdownMenuItem(
                    text = {
                        Text(
                            text = copywriter.getText("management_sync_devices_menu_remove"),
                            color = palette.danger,
                            fontSize = 13.sp,
                        )
                    },
                    modifier = Modifier.testTag("devices.menu.$menuOwnerId.remove"),
                    onClick = {
                        menuExpanded = false
                        onRemove()
                    },
                )
            }
        }
    }
}

@Composable
private fun DeviceNoteRenameDialog(
    initialName: String,
    copywriter: GlobalCopywriter,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var note by remember(initialName) { mutableStateOf(initialName) }
    val trimmed = note.trim()
    val palette = LocalManagementPalette.current

    AlertDialog(
        modifier = Modifier.testTag("management.device.rename-dialog"),
        onDismissRequest = onDismiss,
        title = { Text(copywriter.getText("input_note_name")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppUISize.small3X)) {
                Text(
                    text = copywriter.getText("edit_note_desc"),
                    color = palette.secondary,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text(copywriter.getText("note")) },
                    modifier = Modifier.fillMaxWidth().testTag("management.device.rename-input"),
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            ManagementAction(
                id = "management.device.rename-confirm",
                label = copywriter.getText("confirm"),
                primary = true,
                enabled = trimmed.isNotEmpty(),
                onClick = { onConfirm(trimmed) },
            )
        },
        dismissButton = {
            ManagementAction(
                id = "management.device.rename-cancel",
                label = copywriter.getText("cancel"),
                onClick = onDismiss,
            )
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncGroupConflictBanner(
    status: SyncGroupStatusSnapshot,
    conflict: SyncGroupConflictInfo,
    busy: Boolean,
    copywriter: GlobalCopywriter,
    onKeepAdmin: (String) -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)
    val adminAName =
        status.members.firstOrNull { it.deviceId == conflict.adminADeviceId }?.effectiveDisplayName()
            ?: conflict.adminADeviceId
    val adminBName =
        status.members.firstOrNull { it.deviceId == conflict.adminBDeviceId }?.effectiveDisplayName()
            ?: conflict.adminBDeviceId
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("management.syncgroup.conflict-banner")
            .background(
                if (palette.isHighContrast) palette.card else palette.danger.copy(alpha = 0.08f),
                shape,
            ).border(AppUISize.tiny5X, palette.danger, shape)
            .padding(AppUISize.medium),
        verticalArrangement = Arrangement.spacedBy(AppUISize.small3X),
    ) {
        Text(
            text = copywriter.getText("syncgroup_conflict_banner_title"),
            modifier = Modifier.fillMaxWidth(),
            color = palette.danger,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = copywriter.getText("syncgroup_conflict_banner_body"),
            modifier = Modifier.fillMaxWidth(),
            color = palette.text,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppUISize.small3X),
            verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
        ) {
            ManagementAction(
                id = "management.syncgroup.conflict.keep.${conflict.adminADeviceId}",
                label = copywriter.getText("syncgroup_conflict_keep_action", adminAName),
                primary = true,
                enabled = !busy,
                onClick = { onKeepAdmin(conflict.adminADeviceId) },
            )
            ManagementAction(
                id = "management.syncgroup.conflict.keep.${conflict.adminBDeviceId}",
                label = copywriter.getText("syncgroup_conflict_keep_action", adminBName),
                enabled = !busy,
                onClick = { onKeepAdmin(conflict.adminBDeviceId) },
            )
        }
    }
}

@Composable
private fun LegacyV2UpgradeCard(
    peer: LegacyBridgePeerView,
    busy: Boolean,
    waitingForPeer: Boolean = false,
    copywriter: GlobalCopywriter,
    onConfirmUpgrade: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)
    val dark = palette.window.luminance() < 0.5f
    val incoming = peer.awaitingLocalConfirmation
    val borderColor =
        when {
            palette.isHighContrast -> palette.controlBoundary
            incoming -> palette.action
            else -> amberBorderColor(dark)
        }
    val bgColor =
        when {
            palette.isHighContrast -> palette.card
            incoming -> palette.selection
            else -> amberBackgroundColor(dark)
        }
    val displayCode = peer.upgradeVerificationCode?.takeIf { it.isNotBlank() } ?: "------"
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("management.syncgroup.upgrade.${peer.appInstanceId}")
            .background(bgColor, shape)
            .border(AppUISize.tiny5X, borderColor, shape)
            .padding(AppUISize.medium),
        verticalArrangement = Arrangement.spacedBy(AppUISize.small3X),
    ) {
        Text(
            text =
                if (incoming) {
                    copywriter.getText("syncgroup_upgrade_v2_incoming_title", peer.deviceName)
                } else {
                    copywriter.getText("syncgroup_upgrade_v2_title", peer.deviceName)
                },
            modifier =
                if (incoming) {
                    Modifier.fillMaxWidth().testTag("management.syncgroup.upgrade.incoming.${peer.appInstanceId}")
                } else {
                    Modifier.fillMaxWidth()
                },
            color = if (incoming && !palette.isHighContrast) palette.link else palette.text,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = copywriter.getText("syncgroup_upgrade_v2_body", displayCode),
            modifier = Modifier.fillMaxWidth(),
            color = palette.secondary,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
        if (waitingForPeer && !incoming) {
            Text(
                text = copywriter.getText("syncgroup_upgrade_v2_waiting_peer", peer.deviceName, displayCode),
                modifier =
                    Modifier.fillMaxWidth().testTag("management.syncgroup.upgrade.waiting.${peer.appInstanceId}"),
                color = if (palette.isHighContrast) palette.text else amberTextColor(dark),
                fontSize = 12.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        ManagementAction(
            id = "management.syncgroup.upgrade.action.${peer.appInstanceId}",
            label =
                copywriter.getText(
                    if (incoming) {
                        "syncgroup_upgrade_v2_incoming_action"
                    } else {
                        "syncgroup_upgrade_v2_action"
                    },
                ),
            primary = true,
            enabled = !busy,
            onClick = onConfirmUpgrade,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SecureStorageNoticeCard(
    notice: SecureStorageNotice,
    copywriter: GlobalCopywriter,
    onRepair: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)
    val isCorrupt = notice.requiresRecoveryPrompt || notice.corruptBackupPath != null
    val dark = palette.window.luminance() < 0.5f
    val borderColor =
        when {
            palette.isHighContrast -> palette.controlBoundary
            isCorrupt -> palette.danger
            else -> amberBorderColor(dark)
        }
    val bgColor =
        when {
            palette.isHighContrast -> palette.card
            isCorrupt -> palette.danger.copy(alpha = 0.08f)
            else -> amberBackgroundColor(dark)
        }
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(
                if (isCorrupt) {
                    "management.secure-storage.corrupt-banner"
                } else {
                    "management.secure-storage.linux-fallback-banner"
                },
            ).background(bgColor, shape)
            .border(AppUISize.tiny5X, borderColor, shape)
            .padding(AppUISize.medium),
        verticalArrangement = Arrangement.spacedBy(AppUISize.small3X),
    ) {
        Text(
            text =
                copywriter.getText(
                    if (isCorrupt) {
                        "syncgroup_secure_storage_corrupt_banner"
                    } else {
                        "syncgroup_linux_fallback_banner"
                    },
                ),
            modifier = Modifier.fillMaxWidth(),
            color = if (isCorrupt) palette.danger else palette.text,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        if (isCorrupt) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppUISize.small3X),
                verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
            ) {
                ManagementAction(
                    id = "devices.secure-storage.repair",
                    label = copywriter.getText("management_devices_pair"),
                    primary = true,
                    onClick = onRepair,
                )
            }
        }
    }
}

@Composable
private fun SyncGroupRenameDialog(
    value: String,
    onValueChange: (String) -> Unit,
    busy: Boolean,
    errorMessage: String?,
    copywriter: GlobalCopywriter,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    AlertDialog(
        modifier = Modifier.testTag("management.syncgroup.rename-dialog"),
        onDismissRequest = onDismiss,
        title = { Text(copywriter.getText("syncgroup_rename_action")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppUISize.small3X)) {
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.fillMaxWidth().testTag("management.syncgroup.rename-input"),
                    singleLine = true,
                    enabled = !busy,
                    isError = errorMessage != null,
                )
                if (errorMessage != null) {
                    Text(
                        text = errorMessage,
                        modifier = Modifier.testTag("management.syncgroup.rename-error"),
                        color = palette.danger,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
            }
        },
        confirmButton = {
            ManagementAction(
                id = "management.syncgroup.rename-confirm",
                label = copywriter.getText("confirm"),
                primary = true,
                enabled = !busy && value.isNotBlank(),
                onClick = onConfirm,
            )
        },
        dismissButton = {
            ManagementAction(
                id = "management.syncgroup.rename-cancel",
                label = copywriter.getText("cancel"),
                enabled = !busy,
                onClick = onDismiss,
            )
        },
    )
}

@Composable
private fun NearbyDeviceInlineRow(
    device: SyncInfo,
    connecting: Boolean,
    copywriter: GlobalCopywriter,
    onOpenDetails: () -> Unit,
    onConnect: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)
    val instanceId = device.appInfo.appInstanceId
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("devices.nearby.$instanceId")
            .onFocusChanged { focused = it.hasFocus }
            .clip(shape)
            .background(palette.card, shape)
            .border(
                if (focused) AppUISize.tiny4X else AppUISize.tiny5X,
                if (focused) palette.focus else palette.border,
                shape,
            ).clickable(role = Role.Button, onClick = onOpenDetails)
            .heightIn(min = 66.dp)
            .padding(horizontal = AppUISize.large, vertical = AppUISize.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppUISize.small2X),
    ) {
        Box(
            Modifier
                .size(38.dp)
                .background(palette.sidebar, RoundedCornerShape(AppUISize.small3X)),
            contentAlignment = Alignment.Center,
        ) {
            ManagementIcon("devices", Modifier.size(AppUISize.xLarge), palette.action)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppUISize.tiny3X)) {
            Text(
                text = device.endpointInfo.deviceName,
                modifier = Modifier.testTag("devices.nearby.$instanceId.title"),
                color = palette.text,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${device.endpointInfo.platform.name} · ${copywriter.getText("nearby_devices")}",
                modifier = Modifier.testTag("devices.nearby.$instanceId.subtitle"),
                color = palette.secondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        ManagementAction(
            id = "management.nearby.connect.$instanceId",
            label = copywriter.getText("syncgroup_nearby_connect"),
            primary = true,
            enabled = !connecting,
            onClick = onConnect,
        )
    }
}

private fun amberTextColor(dark: Boolean): Color = Color(if (dark) 0xFFFBBF24 else 0xFF92400E)

private fun amberBorderColor(dark: Boolean): Color = Color(if (dark) 0xFFF59E0B else 0xFFD97706)

private fun amberBackgroundColor(dark: Boolean): Color = Color(0xFFF59E0B).copy(alpha = if (dark) 0.16f else 0.14f)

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

private fun formatDisplayPlatformName(raw: String): String =
    when (raw.trim().uppercase()) {
        "MACOS", "DARWIN" -> "macOS"
        "WINDOWS", "WIN32", "WIN64" -> "Windows"
        "LINUX" -> "Linux"
        "IOS" -> "iOS"
        "ANDROID" -> "Android"
        else -> raw
    }

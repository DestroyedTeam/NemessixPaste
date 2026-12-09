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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfo
import com.destroyedteam.nemessixpaste.db.sync.SyncState
import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.net.PasteBonjourService
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.secure.SecureStorageMode
import com.destroyedteam.nemessixpaste.secure.SecureStorageNotice
import com.destroyedteam.nemessixpaste.secure.SecureStorageStatusRegistry
import com.destroyedteam.nemessixpaste.sync.NearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.syncv4.group.LegacyBridgePeerView
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupConflictInfo
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupStatusSnapshot
import com.destroyedteam.nemessixpaste.syncv4.routing.ActivePeerChannel
import com.destroyedteam.nemessixpaste.syncv4.routing.LocalRouteTier
import com.destroyedteam.nemessixpaste.ui.DeviceDetail
import com.destroyedteam.nemessixpaste.ui.NearbyDeviceDetail
import com.destroyedteam.nemessixpaste.ui.PairingCode
import com.destroyedteam.nemessixpaste.ui.ScreenProvider
import com.destroyedteam.nemessixpaste.ui.devices.AddDeviceDialog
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
private const val COMPILE_STATUS_CONFLICT_USER_RESOLVE = "CONFLICT_USER_RESOLVE"
private const val LEGACY_UPGRADE_APPROVAL_REQUIRED = "LEGACY_UPGRADE_APPROVAL_REQUIRED"

/** Live device data only. The management host owns the single trust-dialog presenter. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ManagementDevicePane(modifier: Modifier = Modifier) {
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
    val palette = LocalManagementPalette.current
    val groups = rememberDeviceGroups()
    val nearby by nearbyManager.nearbySyncInfos.collectAsState()
    val searching by nearbyManager.searching.collectAsState()
    val emptyGroupFlow = remember { MutableStateFlow<SyncGroupStatusSnapshot?>(null) }
    val syncGroupStatus by (syncGroupService?.status ?: emptyGroupFlow).collectAsState()
    val secureStorageNotice by SecureStorageStatusRegistry.notice.collectAsState()
    val scope = rememberCoroutineScope()

    var offlineExpanded by rememberSaveable { mutableStateOf(false) }
    var showManual by rememberSaveable { mutableStateOf(false) }
    var showCurrent by rememberSaveable { mutableStateOf(false) }
    var showRenameDialog by rememberSaveable { mutableStateOf(false) }
    var renameDraft by rememberSaveable { mutableStateOf("") }
    var renamingGroup by remember { mutableStateOf(false) }
    var resolvingConflict by remember { mutableStateOf(false) }
    var upgradingPeerId by remember { mutableStateOf<String?>(null) }
    var waitingUpgradePeerIds by remember { mutableStateOf(emptySet<String>()) }
    var connectingNearbyId by remember { mutableStateOf<String?>(null) }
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

    fun connectNearbyInline(device: SyncInfo) {
        val instanceId = device.appInfo.appInstanceId
        if (connectingNearbyId != null) return
        val allowed =
            appControl?.isDeviceConnectionEnabled(syncManager.getSyncHandlers().size + 1) ?: true
        if (!allowed) return
        connectingNearbyId = instanceId
        requestFailed = false
        scope.launch {
            try {
                withContext(Dispatchers.Default) {
                    syncManager.updateSyncInfo(device)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                requestFailed = true
            } finally {
                if (connectingNearbyId == instanceId) {
                    connectingNearbyId = null
                }
            }
        }
    }

    if (showManual) AddDeviceDialog { showManual = false }
    if (showCurrent) CurrentDeviceDialog { showCurrent = false }
    if (showRenameDialog && syncGroupService != null) {
        SyncGroupRenameDialog(
            value = renameDraft,
            onValueChange = { renameDraft = it },
            busy = renamingGroup,
            copywriter = copywriter,
            onDismiss = {
                if (!renamingGroup) showRenameDialog = false
            },
            onConfirm = {
                val trimmed = renameDraft.trim()
                if (trimmed.isNotEmpty() && !renamingGroup) {
                    renamingGroup = true
                    scope.launch {
                        try {
                            syncGroupService.renameGroup(trimmed)
                            showRenameDialog = false
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            requestFailed = true
                        } finally {
                            renamingGroup = false
                        }
                    }
                }
            },
        )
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
    val hasAnyPairedDevices = groups.hasDevices || extraV4Members.isNotEmpty() || extraLegacyPeers.isNotEmpty()

    BoxWithConstraints(modifier.fillMaxSize()) {
        val isNarrow = maxWidth < DEVICE_PANE_NARROW_BREAKPOINT
        val contentPadding = if (isNarrow) AppUISize.medium else AppUISize.xxLarge

        LazyColumn(
            modifier = Modifier.fillMaxSize().testTag("management.devices"),
            contentPadding = PaddingValues(contentPadding),
            verticalArrangement = Arrangement.spacedBy(AppUISize.small2X),
        ) {
            item("header") {
                ManagementPageHeader(
                    copywriter.getText("devices"),
                    copywriter.getText("management_devices_description"),
                ) {
                    ManagementAction("devices.add", copywriter.getText("management_devices_pair"), primary = true) {
                        screens.navigate(PairingCode)
                    }
                }
                Spacer(Modifier.height(AppUISize.small2X))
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
                            onRepair = { screens.navigate(PairingCode) },
                        )
                    }
                }
            }

            syncGroupStatus?.let { status ->
                item("syncgroup-header") {
                    SyncGroupHeaderCard(
                        status = status,
                        copywriter = copywriter,
                        compact = isNarrow,
                        onRenameClick = {
                            renameDraft = status.groupName
                            showRenameDialog = true
                        },
                    )
                }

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
                                            screens.navigate(PairingCode)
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
                Spacer(Modifier.height(AppUISize.large))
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
                                groups.offline.size.toString(),
                            ),
                        ) { offlineExpanded = !offlineExpanded }
                    }
                }
            }

            if (!hasAnyPairedDevices) {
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
                ManagementLiveDeviceRow(
                    device = device,
                    syncGroupStatus = syncGroupStatus,
                    onClick = { screens.navigate(DeviceDetail(device.appInstanceId)) },
                )
            }

            items(extraV4Members, key = { "v4member-${it.deviceId}" }) { member ->
                SyncGroupMemberRow(
                    member = member,
                    channel = syncGroupStatus?.activeChannels?.get(member.deviceId),
                    copywriter = copywriter,
                    onClick = { screens.navigate(DeviceDetail(member.legacyAppInstanceId ?: member.deviceId)) },
                )
            }

            items(extraLegacyPeers, key = { "legacy-peer-${it.appInstanceId}" }) { legacyPeer ->
                LegacyBridgePeerRow(
                    peer = legacyPeer,
                    copywriter = copywriter,
                    onClick = { screens.navigate(DeviceDetail(legacyPeer.appInstanceId)) },
                )
            }

            if (offlineExpanded) {
                items(groups.offline, key = { "offline-${it.appInstanceId}" }) { device ->
                    ManagementLiveDeviceRow(
                        device = device,
                        syncGroupStatus = syncGroupStatus,
                        onClick = { screens.navigate(DeviceDetail(device.appInstanceId)) },
                    )
                    Spacer(Modifier.height(AppUISize.small2X))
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
                Spacer(Modifier.height(AppUISize.large))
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
                NearbyDeviceInlineRow(
                    device = device,
                    connecting = connectingNearbyId == device.appInfo.appInstanceId,
                    copywriter = copywriter,
                    onOpenDetails = { screens.navigate(NearbyDeviceDetail(device.appInfo.appInstanceId)) },
                    onConnect = { connectNearbyInline(device) },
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
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AppUISize.small3X, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
                ) {
                    ManagementAction("devices.manual", copywriter.getText("add_device_manually")) { showManual = true }
                    ManagementAction("devices.refresh", copywriter.getText("refresh")) {
                        requestRefresh(discovery = true)
                    }
                }
            }

            item("trust-note") {
                Spacer(Modifier.height(AppUISize.large))
                Text(
                    copywriter.getText("management_devices_trust_note"),
                    color = palette.secondary,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    modifier = Modifier.testTag("devices.trust-note"),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncGroupHeaderCard(
    status: SyncGroupStatusSnapshot,
    copywriter: GlobalCopywriter,
    compact: Boolean,
    onRenameClick: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)
    val activeMemberCount = status.members.count { it.state != GroupMemberRecord.STATE_REVOKED }.coerceAtLeast(1)
    val localRoleText =
        if (status.localRole.equals(GroupMemberRecord.ROLE_MEMBER, ignoreCase = true)) {
            copywriter.getText("syncgroup_role_member")
        } else {
            copywriter.getText("syncgroup_role_admin")
        }
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("management.syncgroup.header")
            .background(palette.card, shape)
            .border(AppUISize.tiny5X, palette.border, shape)
            .padding(if (compact) AppUISize.medium else AppUISize.large),
        verticalArrangement = Arrangement.spacedBy(AppUISize.small3X),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(AppUISize.small2X),
            verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(AppUISize.tiny3X)) {
                Text(
                    text = copywriter.getText("syncgroup_title"),
                    color = palette.secondary,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = status.groupName.ifBlank { copywriter.getText("syncgroup_title") },
                    modifier = Modifier.testTag("management.syncgroup.name"),
                    color = palette.text,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            ManagementAction(
                id = "management.syncgroup.rename",
                label = copywriter.getText("syncgroup_rename_action"),
                onClick = onRenameClick,
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppUISize.tiny),
            verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
        ) {
            DeviceStatusPill(
                tag = "management.syncgroup.member-count",
                label = copywriter.getText("syncgroup_member_count", activeMemberCount.toString()),
                tone = DeviceBadgeTone.NEUTRAL,
            )
            DeviceStatusPill(
                tag = "management.syncgroup.local-role",
                label = localRoleText,
                tone = DeviceBadgeTone.ACCENT,
            )
        }
    }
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
    copywriter: GlobalCopywriter,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        modifier = Modifier.testTag("management.syncgroup.rename-dialog"),
        onDismissRequest = onDismiss,
        title = { Text(copywriter.getText("syncgroup_rename_action")) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth().testTag("management.syncgroup.rename-input"),
                singleLine = true,
                enabled = !busy,
            )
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ManagementLiveDeviceRow(
    device: SyncRuntimeInfo,
    syncGroupStatus: SyncGroupStatusSnapshot?,
    onClick: () -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val row = managementDeviceRow(device, copywriter::getText)
    val member =
        syncGroupStatus?.members?.firstOrNull {
            it.deviceId == device.deviceId ||
                it.deviceId == device.appInstanceId ||
                it.legacyAppInstanceId == device.appInstanceId
        }
    val channel =
        syncGroupStatus?.activeChannels?.get(member?.deviceId)
            ?: syncGroupStatus?.activeChannels?.get(device.deviceId)
            ?: syncGroupStatus?.activeChannels?.get(device.appInstanceId)
    val legacyPeer =
        syncGroupStatus?.legacyPeers?.firstOrNull {
            it.appInstanceId == device.appInstanceId && !it.migratedToV4
        }
    val isLegacyUnupgraded =
        legacyPeer != null || (member != null && member.legacyAppInstanceId != null && !member.migratedToV4)

    DeviceCardWithBadges(
        id = "devices.paired.${row.id}",
        title = row.title,
        subtitle = row.subtitle,
        trailingText = "${row.status} ›",
        badgeOwnerId = row.id,
        channel = channel,
        role = member?.role,
        quarantined = member?.state == GroupMemberRecord.STATE_QUARANTINED,
        legacyUnupgraded = isLegacyUnupgraded,
        copywriter = copywriter,
        onClick = onClick,
    )
}

@Composable
private fun SyncGroupMemberRow(
    member: GroupMemberRecord,
    channel: ActivePeerChannel?,
    copywriter: GlobalCopywriter,
    onClick: () -> Unit,
) {
    val statusText =
        if (channel != null) {
            copywriter.getText("sync_status_synced")
        } else {
            copywriter.getText("sync_status_disconnected")
        }
    val isLegacy = member.legacyAppInstanceId != null && !member.migratedToV4
    DeviceCardWithBadges(
        id = "devices.v4.${member.deviceId}",
        title = member.effectiveDisplayName(),
        subtitle = "${member.platform} · $statusText",
        trailingText = "$statusText ›",
        badgeOwnerId = member.deviceId,
        channel = channel,
        role = member.role,
        quarantined = member.state == GroupMemberRecord.STATE_QUARANTINED,
        legacyUnupgraded = isLegacy,
        copywriter = copywriter,
        onClick = onClick,
    )
}

@Composable
private fun LegacyBridgePeerRow(
    peer: LegacyBridgePeerView,
    copywriter: GlobalCopywriter,
    onClick: () -> Unit,
) {
    DeviceCardWithBadges(
        id = "devices.legacy.${peer.appInstanceId}",
        title = peer.deviceName,
        subtitle = "${peer.platform} · ${copywriter.getText("syncgroup_legacy_badge")}",
        trailingText = "›",
        badgeOwnerId = peer.appInstanceId,
        channel = null,
        role = null,
        quarantined = false,
        legacyUnupgraded = !peer.migratedToV4,
        copywriter = copywriter,
        onClick = onClick,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DeviceCardWithBadges(
    id: String,
    title: String,
    subtitle: String,
    trailingText: String,
    badgeOwnerId: String,
    channel: ActivePeerChannel?,
    role: String?,
    quarantined: Boolean,
    legacyUnupgraded: Boolean,
    copywriter: GlobalCopywriter,
    onClick: () -> Unit,
) {
    val hasBadges = channel != null || role != null || quarantined || legacyUnupgraded
    if (!hasBadges) {
        ManagementCardRow(
            id = id,
            title = title,
            subtitle = subtitle,
            trailingText = trailingText,
            icon = "devices",
            onClick = onClick,
        )
        return
    }
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)
    var focused by remember { mutableStateOf(false) }
    Row(
        Modifier
            .fillMaxWidth()
            .testTag(id)
            .onFocusChanged { focused = it.hasFocus }
            .clip(shape)
            .background(palette.card, shape)
            .border(
                if (focused) AppUISize.tiny4X else AppUISize.tiny5X,
                if (focused) palette.focus else palette.border,
                shape,
            ).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 76.dp)
            .padding(horizontal = AppUISize.large, vertical = AppUISize.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppUISize.medium),
    ) {
        Box(
            Modifier
                .size(38.dp)
                .background(palette.sidebar, RoundedCornerShape(AppUISize.small3X)),
            contentAlignment = Alignment.Center,
        ) {
            ManagementIcon("devices", Modifier.size(AppUISize.xLarge), palette.action)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppUISize.tiny2X)) {
            Text(
                text = title,
                modifier = Modifier.testTag("$id.title"),
                color = palette.text,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = subtitle,
                modifier = Modifier.testTag("$id.subtitle"),
                color = palette.secondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(AppUISize.tiny2X),
                verticalArrangement = Arrangement.spacedBy(AppUISize.tiny3X),
            ) {
                channel?.let { ch ->
                    channelBadgeLabel(ch.tier, copywriter)?.let { label ->
                        DeviceStatusPill(
                            tag = "devices.badge.channel.$badgeOwnerId",
                            label = label,
                            tone = DeviceBadgeTone.ACCENT,
                        )
                    }
                }
                role?.let { r ->
                    val roleLabel =
                        if (r.equals(GroupMemberRecord.ROLE_MEMBER, ignoreCase = true)) {
                            copywriter.getText("syncgroup_role_member")
                        } else {
                            copywriter.getText("syncgroup_role_admin")
                        }
                    DeviceStatusPill(
                        tag = "devices.badge.role.$badgeOwnerId",
                        label = roleLabel,
                        tone = DeviceBadgeTone.NEUTRAL,
                    )
                }
                if (quarantined) {
                    DeviceStatusPill(
                        tag = "devices.badge.quarantined.$badgeOwnerId",
                        label = copywriter.getText("syncgroup_quarantined_badge"),
                        tone = DeviceBadgeTone.DANGER,
                    )
                }
                if (legacyUnupgraded) {
                    DeviceStatusPill(
                        tag = "devices.badge.legacy.$badgeOwnerId",
                        label = copywriter.getText("syncgroup_legacy_short_badge"),
                        tone = DeviceBadgeTone.WARNING,
                    )
                }
            }
        }
        Text(
            text = trailingText,
            color = palette.link,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
    }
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
            .heightIn(min = 76.dp)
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
            )
            Text(
                text = "${device.endpointInfo.platform.name} · ${copywriter.getText("nearby_devices")}",
                modifier = Modifier.testTag("devices.nearby.$instanceId.subtitle"),
                color = palette.secondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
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

private enum class DeviceBadgeTone {
    NEUTRAL,
    ACCENT,
    WARNING,
    DANGER,
}

@Composable
private fun DeviceStatusPill(
    tag: String,
    label: String,
    tone: DeviceBadgeTone,
) {
    val palette = LocalManagementPalette.current
    val dark = palette.window.luminance() < 0.5f
    val shape = RoundedCornerShape(palette.controlRadius)
    val bgColor =
        when {
            palette.isHighContrast -> palette.card
            tone == DeviceBadgeTone.ACCENT -> palette.selection
            tone == DeviceBadgeTone.WARNING -> amberBackgroundColor(dark)
            tone == DeviceBadgeTone.DANGER -> palette.danger.copy(alpha = 0.12f)
            else -> palette.sidebar
        }
    val borderColor =
        when {
            palette.isHighContrast -> palette.controlBoundary
            tone == DeviceBadgeTone.ACCENT -> palette.action.copy(alpha = 0.45f)
            tone == DeviceBadgeTone.WARNING -> amberBorderColor(dark)
            tone == DeviceBadgeTone.DANGER -> palette.danger
            else -> palette.border
        }
    val textColor =
        when {
            palette.isHighContrast -> palette.text
            tone == DeviceBadgeTone.ACCENT -> palette.link
            tone == DeviceBadgeTone.WARNING -> amberTextColor(dark)
            tone == DeviceBadgeTone.DANGER -> palette.danger
            else -> palette.secondary
        }
    Box(
        Modifier
            .testTag(tag)
            .background(bgColor, shape)
            .border(AppUISize.tiny5X, borderColor, shape)
            .padding(horizontal = AppUISize.tiny, vertical = AppUISize.tiny4X),
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 11.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

private fun channelBadgeLabel(
    tier: LocalRouteTier,
    copywriter: GlobalCopywriter,
): String? =
    when (tier) {
        LocalRouteTier.TIER_1A, LocalRouteTier.TIER_1B -> copywriter.getText("syncgroup_channel_lan")
        LocalRouteTier.TIER_2 -> copywriter.getText("syncgroup_channel_vpn")
        LocalRouteTier.TIER_3 -> copywriter.getText("syncgroup_channel_relay")
        LocalRouteTier.EXCLUDED -> null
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

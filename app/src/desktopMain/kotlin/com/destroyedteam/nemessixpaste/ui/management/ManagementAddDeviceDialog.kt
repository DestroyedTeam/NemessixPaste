package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.destroyedteam.nemessixpaste.app.AppTokenApi
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.image.DesktopQRCodeImage
import com.destroyedteam.nemessixpaste.pairing.v3.PairingSessionState
import com.destroyedteam.nemessixpaste.pairing.v3.PairingSessionUiState
import com.destroyedteam.nemessixpaste.pairing.v3.PakeRole
import com.destroyedteam.nemessixpaste.sync.QRCodeGenerator
import com.destroyedteam.nemessixpaste.sync.V3Pin
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4JoinOutcome
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4PendingApproval
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4PendingMergePrompt
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4WorkbenchState
import com.destroyedteam.nemessixpaste.ui.LocalMainWindowInfoState
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiController
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiError
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiResult
import com.destroyedteam.nemessixpaste.ui.devices.copyKey
import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.currentKoinScope
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@Composable
fun ManagementAddDeviceDialog(
    initialTab: Int = 0,
    initialTargetEndpoint: String? = null,
    onDismiss: () -> Unit,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val palette = LocalManagementPalette.current
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.widthIn(min = 420.dp, max = 520.dp).heightIn(max = 680.dp),
            shape = RoundedCornerShape(16.dp),
            color = palette.card,
            border = BorderStroke(1.dp, palette.border),
            shadowElevation = 12.dp,
        ) {
            Column(Modifier.fillMaxWidth().heightIn(max = 680.dp)) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 22.dp, end = 10.dp, top = 16.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        copywriter.getText("add_device_modal_title"),
                        Modifier.weight(1f),
                        color = palette.text,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Box(
                        Modifier.size(34.dp).testTag("add-device.close").clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        ManagementIcon("close", Modifier.size(20.dp), palette.secondary)
                    }
                }
                ManagementAddDeviceContent(
                    initialTab = initialTab,
                    initialTargetEndpoint = initialTargetEndpoint,
                    onDismiss = onDismiss,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }
        }
    }
}

@Composable
fun ManagementAddDeviceContent(
    initialTab: Int = 0,
    initialTargetEndpoint: String? = null,
    onDismiss: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val scope = currentKoinScope()
    val coordinator = remember(scope) { scope.getOrNull<PairingV4Coordinator>() }
    if (coordinator == null) {
        ManagementPairingV3Fallback(modifier)
    } else {
        ManagementPairingV4Content(
            coordinator = coordinator,
            initialTab = initialTab,
            initialTargetEndpoint = initialTargetEndpoint,
            modifier = modifier,
        )
    }
}

@Composable
private fun ManagementPairingV4Content(
    coordinator: PairingV4Coordinator,
    initialTab: Int,
    initialTargetEndpoint: String?,
    modifier: Modifier,
) {
    val copywriter = koinInject<GlobalCopywriter>()
    val palette = LocalManagementPalette.current
    val state by coordinator.state.collectAsState()
    val scope = rememberCoroutineScope()
    val visible = rememberManagementPaneVisibility()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var activeTab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, 1)) }
    var showMoreInvite by rememberSaveable { mutableStateOf(false) }
    var showManual by rememberSaveable { mutableStateOf(initialTargetEndpoint != null) }
    var qrBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var qrFailed by remember { mutableStateOf(false) }
    var qrAttempt by remember { mutableLongStateOf(0L) }
    var inviteCopied by remember { mutableStateOf(false) }
    var selectedBeaconId by rememberSaveable { mutableStateOf<String?>(null) }
    var pinInput by rememberSaveable { mutableStateOf("") }
    var manualInput by rememberSaveable { mutableStateOf(initialTargetEndpoint.orEmpty()) }
    var joinOutcome by remember { mutableStateOf<PairingV4JoinOutcome?>(null) }
    var joining by remember { mutableStateOf(false) }
    var resolvingApproval by remember { mutableStateOf(false) }
    var resolvingMerge by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) {
            val current = coordinator.state.value
            runCatching {
                when {
                    current.inBackgroundGrace -> coordinator.resumeForeground()
                    !current.windowOpen && !current.windowLocked ->
                        coordinator.openWorkbench(
                            role = "ADMIN",
                            unattended = false,
                        )
                }
            }
            while (visible) {
                now = System.currentTimeMillis()
                delay(250.milliseconds)
            }
        } else {
            val current = coordinator.state.value
            if (current.windowOpen && !current.inBackgroundGrace) {
                runCatching { coordinator.enterBackgroundGrace() }
            }
        }
    }
    DisposableEffect(coordinator) {
        onDispose {
            val current = coordinator.state.value
            if (current.windowOpen && !current.inBackgroundGrace) {
                GlobalCoroutineScope.ioCoroutineDispatcher.launch {
                    runCatching { coordinator.enterBackgroundGrace() }
                }
            }
        }
    }
    LaunchedEffect(state.inviteUri, qrAttempt, showMoreInvite) {
        qrBitmap = null
        qrFailed = false
        val uri = state.inviteUri
        if (showMoreInvite && !uri.isNullOrBlank()) {
            try {
                qrBitmap =
                    withContext(ioDispatcher) {
                        DesktopQRCodeImage(uri.encodeToByteArray()).toImage(512, 512) as ImageBitmap
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                qrFailed = true
            }
        }
    }
    LaunchedEffect(inviteCopied) {
        if (inviteCopied) {
            delay(2.seconds)
            inviteCopied = false
        }
    }

    fun launchJoin(
        pin: String? = null,
        inviteUri: String? = null,
        endpoint: String? = null,
    ) {
        if (joining || state.isSubmitting) return
        joining = true
        joinOutcome = null
        scope.launch {
            try {
                val outcome = coordinator.joinPeer(pin = pin, inviteUri = inviteUri, targetEndpoint = endpoint)
                joinOutcome = outcome
                if (outcome.paired) {
                    pinInput = ""
                    manualInput = ""
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                joinOutcome =
                    PairingV4JoinOutcome(
                        false,
                        errorCode = "NETWORK_FAILURE",
                        message = error.message.orEmpty(),
                    )
            } finally {
                joining = false
            }
        }
    }

    fun submitJoin() {
        val pin = pinInput.trim()
        val manual = manualInput.trim()
        if (pin.startsWith("npp4://", ignoreCase = true)) {
            launchJoin(inviteUri = pin)
            return
        }
        if (manual.startsWith("npp4://", ignoreCase = true)) {
            launchJoin(inviteUri = manual)
            return
        }
        val beacon = resolveSelectedBeacon(state.discoveredBeacons, selectedBeaconId)
        val endpoint = normalizeManualEndpoint(manual).ifBlank { beacon?.endpoints?.firstOrNull() }
        launchJoin(pin = pin.filter(Char::isDigit).takeIf { it.length == 6 }, endpoint = endpoint)
    }

    Column(
        modifier.fillMaxSize().padding(horizontal = 22.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (state.pendingApproval != null) {
            PairingApprovalCard(
                approval = state.pendingApproval!!,
                copywriter = copywriter,
                busy = resolvingApproval,
                onResolve = { approved, replacement ->
                    if (!resolvingApproval) {
                        resolvingApproval = true
                        scope.launch {
                            try {
                                coordinator.resolvePendingApproval(
                                    state.pendingApproval!!.sessionId,
                                    approved,
                                    replacement,
                                )
                            } finally {
                                resolvingApproval = false
                            }
                        }
                    }
                },
            )
        } else if (state.pendingMerge != null) {
            PairingMergeCard(
                merge = state.pendingMerge!!,
                copywriter = copywriter,
                busy = resolvingMerge,
                onChoose = { groupId ->
                    if (!resolvingMerge) {
                        resolvingMerge = true
                        scope.launch {
                            try {
                                coordinator.resolvePendingMerge(state.pendingMerge!!.sessionId, groupId)
                            } finally {
                                resolvingMerge = false
                            }
                        }
                    }
                },
            )
        } else {
            PairingTabs(activeTab, copywriter) { activeTab = it }
            if (activeTab == 0) {
                InviteDeviceContent(
                    state = state,
                    now = now,
                    copywriter = copywriter,
                    qrBitmap = qrBitmap,
                    qrFailed = qrFailed,
                    showMoreInvite = showMoreInvite,
                    inviteCopied = inviteCopied,
                    onRefresh = { scope.launch { runCatching { coordinator.refreshCode() } } },
                    onUnlock = { scope.launch { runCatching { coordinator.unlockWindow() } } },
                    onToggleMore = { showMoreInvite = !showMoreInvite },
                    onRetryQr = { qrAttempt++ },
                    onCopy = { uri ->
                        copyTextToDesktopClipboard(uri)
                        inviteCopied = true
                    },
                )
            } else {
                JoinDeviceContent(
                    state = state,
                    copywriter = copywriter,
                    pinInput = pinInput,
                    manualInput = manualInput,
                    selectedBeaconId = selectedBeaconId,
                    showManual = showManual,
                    joining = joining || state.isSubmitting,
                    joinOutcome = joinOutcome,
                    onPinChange = { value ->
                        val trimmed = value.trim()
                        if (trimmed.startsWith("npp4://", ignoreCase = true)) {
                            pinInput = trimmed
                            launchJoin(inviteUri = trimmed)
                        } else {
                            pinInput = value.filter { it.isDigit() }.take(6)
                        }
                    },
                    onManualChange = { manualInput = it },
                    onSelectBeacon = { selectedBeaconId = it },
                    onToggleManual = { showManual = !showManual },
                    onJoin = ::submitJoin,
                )
            }
        }
    }
}

@Composable
private fun rememberManagementPaneVisibility(): Boolean {
    val window = LocalMainWindowInfoState.current
    return managementPaneVisible(window.show, window.state.isMinimized, LocalManagementPaneVisible.current)
}

@Composable
private fun PairingTabs(
    activeTab: Int,
    copywriter: GlobalCopywriter,
    onSelect: (Int) -> Unit,
) {
    val palette = LocalManagementPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("pairing.v4.tabs")
            .background(palette.sidebar, RoundedCornerShape(12.dp))
            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        listOf("add_device_tab_invite", "add_device_tab_join").forEachIndexed { index, key ->
            val isSelected = index == activeTab
            Box(
                Modifier
                    .weight(1f)
                    .testTag(if (index == 0) "pairing.v4.tab.show" else "pairing.v4.tab.enter")
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (isSelected) palette.card else Color.Transparent, RoundedCornerShape(9.dp))
                    .border(
                        width = if (isSelected) 1.dp else 0.dp,
                        color = if (isSelected) palette.border else Color.Transparent,
                        shape = RoundedCornerShape(9.dp),
                    ).semantics { selected = isSelected }
                    .clickable(role = Role.Tab, onClick = { onSelect(index) })
                    .padding(horizontal = 12.dp, vertical = 9.dp),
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
private fun InviteDeviceContent(
    state: PairingV4WorkbenchState,
    now: Long,
    copywriter: GlobalCopywriter,
    qrBitmap: ImageBitmap?,
    qrFailed: Boolean,
    showMoreInvite: Boolean,
    inviteCopied: Boolean,
    onRefresh: () -> Unit,
    onUnlock: () -> Unit,
    onToggleMore: () -> Unit,
    onRetryQr: () -> Unit,
    onCopy: (String) -> Unit,
) {
    val palette = LocalManagementPalette.current
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("pairing.v4.invite"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(copywriter.getText("add_device_invite_hint"), color = palette.secondary, fontSize = 13.sp)
        if (state.windowLocked) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .testTag("pairing.v4.locked")
                    .background(palette.danger.copy(alpha = .10f), RoundedCornerShape(12.dp))
                    .border(1.dp, palette.danger, RoundedCornerShape(12.dp))
                    .padding(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(copywriter.getText("pairing_v4_error_window_locked"), color = palette.danger)
                    ManagementAction(
                        "pairing.v4.unlock",
                        copywriter.getText("pairing_v4_unlock_new_code"),
                        primary = true,
                        onClick = onUnlock,
                    )
                }
            }
        } else {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(palette.sidebar, RoundedCornerShape(14.dp))
                    .border(
                        1.dp,
                        palette.border,
                        RoundedCornerShape(14.dp),
                    ).padding(vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    formatPairingPin(state.pin),
                    Modifier.testTag("pairing.v4.pin"),
                    color = palette.text,
                    fontSize = 36.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 5.sp,
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    copywriter.getText("pairing_v4_valid_for", formatPairingCountdown(state.expiresAtMs - now)),
                    color = palette.secondary,
                    fontSize = 12.sp,
                )
                ManagementAction(
                    "pairing.v4.refresh",
                    copywriter.getText("pairing_v4_refresh_code"),
                    onClick = onRefresh,
                )
            }
        }
        if (state.inBackgroundGrace && state.graceEndsAtMs != null) {
            Text(
                copywriter.getText("pairing_v4_grace_banner", formatPairingCountdown(state.graceEndsAtMs - now)),
                Modifier.fillMaxWidth().testTag("pairing.v4.grace-banner"),
                color = palette.secondary,
                fontSize = 12.sp,
            )
        }
        ManagementAction(
            "pairing.v4.more-invite-toggle",
            copywriter.getText("add_device_more_invite_toggle") + if (showMoreInvite) " ⌃" else " ⌄",
            onClick = onToggleMore,
            modifier = Modifier.fillMaxWidth(),
        )
        if (showMoreInvite) {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    qrBitmap != null ->
                        Image(
                            qrBitmap,
                            copywriter.getText("management_pairing_qr_accessibility"),
                            Modifier
                                .size(148.dp)
                                .background(Color.White)
                                .padding(6.dp)
                                .testTag("pairing.v4.qr"),
                        )
                    qrFailed ->
                        ManagementAction(
                            "pairing.v4.qr.retry",
                            copywriter.getText("retry"),
                            onClick = onRetryQr,
                        )
                    else -> Text(copywriter.getText("management_pairing_qr_loading"), color = palette.secondary)
                }
                state.inviteUri?.let { uri ->
                    ManagementAction(
                        "pairing.v4.copy-invite",
                        if (inviteCopied) {
                            copywriter.getText("add_device_invite_copied")
                        } else {
                            copywriter.getText("add_device_copy_invite_action")
                        },
                        onClick = { onCopy(uri) },
                    )
                }
                if (state.localEndpoints.isNotEmpty()) {
                    Text(
                        copywriter.getText("pairing_v4_lan_address", state.localEndpoints.joinToString()),
                        color = palette.secondary,
                        fontSize = 12.sp,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun JoinDeviceContent(
    state: PairingV4WorkbenchState,
    copywriter: GlobalCopywriter,
    pinInput: String,
    manualInput: String,
    selectedBeaconId: String?,
    showManual: Boolean,
    joining: Boolean,
    joinOutcome: PairingV4JoinOutcome?,
    onPinChange: (String) -> Unit,
    onManualChange: (String) -> Unit,
    onSelectBeacon: (String) -> Unit,
    onToggleManual: () -> Unit,
    onJoin: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val error = resolvePairingV4ErrorText(state, joinOutcome, copywriter)
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("pairing.v4.join"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(copywriter.getText("add_device_join_hint"), color = palette.secondary, fontSize = 13.sp)
        when {
            state.discoveredBeacons.size == 1 -> {
                val beacon = state.discoveredBeacons.first()
                Box(
                    Modifier
                        .fillMaxWidth()
                        .testTag("pairing.v4.auto-locked")
                        .background(palette.selection, RoundedCornerShape(10.dp))
                        .border(1.dp, palette.border, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    Text(
                        copywriter.getText(
                            "pairing_v4_auto_locked",
                            beacon.deviceName,
                            beacon.endpoints.firstOrNull().orEmpty(),
                        ),
                        color = palette.link,
                        fontSize = 13.sp,
                    )
                }
            }
            state.discoveredBeacons.size > 1 ->
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    state.discoveredBeacons.forEach { beacon ->
                        ManagementAction(
                            "pairing.v4.beacon.${beacon.deviceId}",
                            beacon.deviceName,
                            primary = beacon.deviceId == selectedBeaconId,
                            onClick = { onSelectBeacon(beacon.deviceId) },
                        )
                    }
                }
        }
        OutlinedTextField(
            value = pinInput,
            onValueChange = onPinChange,
            modifier = Modifier.fillMaxWidth().testTag("pairing.v4.pin-input"),
            singleLine = true,
            placeholder = {
                Text(
                    text = "000 000",
                    modifier = Modifier.fillMaxWidth(),
                    color = palette.secondary.copy(alpha = 0.65f),
                    fontSize = 20.sp,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 4.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                )
            },
            textStyle =
                androidx.compose.ui.text.TextStyle(
                    fontSize = 20.sp,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 4.sp,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                ),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            colors = managementTextFieldColors(palette),
        )
        ManagementAction(
            "pairing.v4.join-btn",
            copywriter.getText("add_device_join_action"),
            primary = true,
            enabled = !joining && (pinInput.filter(Char::isDigit).length == 6 || manualInput.isNotBlank()),
            modifier = Modifier.fillMaxWidth(),
            onClick = onJoin,
        )
        error?.let { Text(it, Modifier.testTag("pairing.v4.error"), color = palette.danger, fontSize = 13.sp) }
        if (joinOutcome?.paired == true || state.lastPairedPeerName != null) {
            Text(
                copywriter.getText(
                    "pairing_v4_success_banner",
                    joinOutcome?.peerDeviceName ?: state.lastPairedPeerName.orEmpty(),
                ),
                Modifier.fillMaxWidth().testTag("pairing.v4.success-banner"),
                color = palette.action,
            )
        }
        ManagementAction(
            "pairing.v4.manual-toggle",
            copywriter.getText("add_device_manual_toggle") + if (showManual) " ⌃" else " ⌄",
            onClick = onToggleManual,
            modifier = Modifier.fillMaxWidth(),
        )
        if (showManual) {
            OutlinedTextField(
                value = manualInput,
                onValueChange = onManualChange,
                modifier = Modifier.fillMaxWidth().testTag("pairing.v4.manual-input"),
                placeholder = { Text(copywriter.getText("pairing_v4_manual_placeholder")) },
                singleLine = true,
                colors = managementTextFieldColors(palette),
            )
            Text(copywriter.getText("pairing_v4_multicast_hint"), color = palette.secondary, fontSize = 12.sp)
        }
    }
}

@Composable
private fun PairingApprovalCard(
    approval: PairingV4PendingApproval,
    copywriter: GlobalCopywriter,
    busy: Boolean,
    onResolve: (Boolean, String?) -> Unit,
) {
    val palette = LocalManagementPalette.current
    val reinstall = approval.matchedExistingDeviceId != null && !approval.matchedExistingOnline
    val clone = approval.matchedExistingDeviceId != null && approval.matchedExistingOnline
    val titleKey =
        when {
            reinstall -> "pairing_v4_reinstall_title"
            clone -> "pairing_v4_clone_vm_title"
            else -> "pairing_v4_approval_title"
        }
    val body =
        when {
            reinstall ->
                copywriter.getText(
                    "add_device_reinstall_body_simple",
                    approval.candidateDeviceName,
                    approval.matchedExistingDeviceName.orEmpty(),
                )
            clone -> copywriter.getText("add_device_clone_body_simple", approval.matchedExistingDeviceName.orEmpty())
            else -> copywriter.getText("add_device_approval_body_simple", approval.candidateDeviceName)
        }
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("pairing.v4.approval-card")
            .background(
                palette.sidebar,
                RoundedCornerShape(12.dp),
            ).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(copywriter.getText(titleKey), color = palette.text, fontWeight = FontWeight.SemiBold)
        Text(body, color = palette.secondary, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                reinstall -> {
                    ManagementAction(
                        "pairing.v4.approval.replace",
                        copywriter.getText("add_device_reinstall_replace_simple"),
                        primary = true,
                        enabled = !busy,
                    ) {
                        onResolve(true, approval.matchedExistingDeviceId)
                    }
                    ManagementAction(
                        "pairing.v4.approval.add-new",
                        copywriter.getText("add_device_reinstall_keep_both"),
                        enabled = !busy,
                    ) { onResolve(true, null) }
                }
                clone -> {
                    ManagementAction(
                        "pairing.v4.approval.add-new",
                        copywriter.getText("add_device_reinstall_keep_both"),
                        primary = true,
                        enabled = !busy,
                    ) { onResolve(true, null) }
                    ManagementAction(
                        "pairing.v4.approval.replace",
                        copywriter.getText("add_device_reinstall_replace_simple"),
                        enabled = !busy,
                    ) {
                        onResolve(true, approval.matchedExistingDeviceId)
                    }
                }
                else ->
                    ManagementAction(
                        "pairing.v4.approval.approve",
                        copywriter.getText("add_device_approve_allow"),
                        primary = true,
                        enabled = !busy,
                    ) { onResolve(true, null) }
            }
            ManagementAction(
                "pairing.v4.approval.reject",
                copywriter.getText("add_device_approve_decline"),
                enabled = !busy,
            ) { onResolve(false, null) }
        }
    }
}

@Composable
private fun PairingMergeCard(
    merge: PairingV4PendingMergePrompt,
    copywriter: GlobalCopywriter,
    busy: Boolean,
    onChoose: (String) -> Unit,
) {
    val palette = LocalManagementPalette.current
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("pairing.v4.merge-card")
            .background(
                palette.sidebar,
                RoundedCornerShape(12.dp),
            ).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            copywriter.getText("add_device_merge_title_simple"),
            color = palette.text,
            fontWeight = FontWeight.SemiBold,
        )
        Text(copywriter.getText("add_device_merge_body_simple"), color = palette.secondary, fontSize = 13.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ManagementAction(
                "pairing.v4.merge.keep-local",
                copywriter.getText("add_device_merge_keep_local_simple", merge.localGroupName),
                enabled = !busy,
            ) {
                onChoose(merge.localGroupId)
            }
            ManagementAction(
                "pairing.v4.merge.keep-remote",
                copywriter.getText("add_device_merge_keep_remote_simple", merge.remoteGroupName),
                primary = true,
                enabled = !busy,
            ) {
                onChoose(merge.remoteGroupId)
            }
        }
    }
}

@Composable
private fun managementTextFieldColors(palette: ManagementPalette) =
    OutlinedTextFieldDefaults.colors(
        focusedBorderColor = palette.focus,
        unfocusedBorderColor = palette.controlBoundary,
        focusedTextColor = palette.text,
        unfocusedTextColor = palette.text,
        cursorColor = palette.action,
        focusedContainerColor = palette.card,
        unfocusedContainerColor = palette.card,
    )

@Composable
private fun ManagementPairingV3Fallback(modifier: Modifier) {
    val controller = koinInject<PairingV3UiController>()
    val tokenApi = koinInject<AppTokenApi>()
    val qrGenerator = koinInject<QRCodeGenerator>()
    val copywriter = koinInject<GlobalCopywriter>()
    val visible = rememberManagementPaneVisibility()
    val palette = LocalManagementPalette.current
    val sessions by controller.sessions.collectAsState()
    val until by controller.acceptanceOpenUntil.collectAsState()
    val locked by controller.acceptanceLocked.collectAsState()
    val token by tokenApi.token.collectAsState()
    val refreshProgress by tokenApi.refreshProgress.collectAsState()
    val lifecycle = remember(controller, tokenApi) { ManagementPairingLifecycle(controller, tokenApi) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var qr by remember { mutableStateOf<ImageBitmap?>(null) }
    var qrFailed by remember { mutableStateOf(false) }
    var qrAttempt by remember { mutableLongStateOf(0L) }
    val active = visible && !locked && until > now

    LaunchedEffect(visible) {
        while (visible) {
            now = System.currentTimeMillis()
            delay(250.milliseconds)
        }
    }
    LaunchedEffect(visible, until, locked, now) { lifecycle.synchronize(visible, now) }
    DisposableEffect(lifecycle, visible) {
        if (!visible) lifecycle.close()
        onDispose { lifecycle.close() }
    }
    LaunchedEffect(active, token, qrAttempt) {
        qr = null
        qrFailed = false
        if (active) {
            val snapshot = token.copyOf()
            try {
                qr = withContext(ioDispatcher) { qrGenerator.generateQRCode(snapshot).toImage(512, 512) as ImageBitmap }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                qrFailed = true
            } finally {
                snapshot.fill('\u0000')
            }
        }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            copywriter.getText("management_pairing"),
            color = palette.text,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(copywriter.getText("management_pairing_description"), color = palette.secondary, fontSize = 13.sp)
        if (locked) {
            Text(copywriter.getText("management_pairing_locked"), color = palette.danger, fontSize = 13.sp)
            ManagementAction(
                "pairing.locked.action",
                copywriter.getText("management_pairing_reopen"),
                enabled = visible,
            ) { lifecycle.reopen(visible) }
        } else if (sessions.isEmpty() && active) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(
                        palette.sidebar,
                        RoundedCornerShape(12.dp),
                    ).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    copywriter.getText("management_pairing_accepting"),
                    color = palette.text,
                    fontWeight = FontWeight.SemiBold,
                )
                when {
                    qr != null ->
                        Image(
                            qr!!,
                            copywriter.getText("management_pairing_qr_accessibility"),
                            Modifier.size(148.dp).background(Color.White).padding(6.dp),
                        )
                    qrFailed ->
                        ManagementAction(
                            "pairing.qr.retry",
                            copywriter.getText("retry"),
                            onClick = { qrAttempt++ },
                        )
                    else -> Text(copywriter.getText("management_pairing_qr_loading"), color = palette.secondary)
                }
                Text(
                    copywriter.getText(
                        "management_pairing_countdown",
                        (((until - now).coerceAtLeast(0) + 999) / 1000).toString(),
                        ((1f - refreshProgress).coerceIn(0f, 1f) * 30).toInt().toString(),
                    ),
                    color = palette.secondary,
                    fontSize = 12.sp,
                )
            }
        } else if (sessions.isEmpty()) {
            Text(
                copywriter.getText("management_pairing_ready"),
                color = palette.text,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            ManagementAction(
                "pairing.start",
                copywriter.getText("management_pairing_start"),
                primary = true,
                enabled = visible,
            ) { lifecycle.start(visible) }
        }
        sessions.forEach { session -> V3SessionCard(session, controller, now, copywriter) }
    }
}

@Composable
private fun V3SessionCard(
    session: PairingSessionUiState,
    controller: PairingV3UiController,
    now: Long,
    copywriter: GlobalCopywriter,
) {
    val palette = LocalManagementPalette.current
    val scope = rememberCoroutineScope()
    var pin by remember(session.sessionId, session.tokenGeneration) { mutableStateOf("") }
    var busy by remember(session.sessionId) { mutableStateOf(false) }
    var result by remember(session.sessionId, session.tokenGeneration) { mutableStateOf<PairingV3UiResult?>(null) }
    val initiator = session.role == PakeRole.INITIATOR
    val pinAvailable = session.state == PairingSessionState.PIN_AVAILABLE && session.pinExpiresAt > now
    val prefix = "pairing.session.${session.sessionId}"
    Column(
        Modifier.fillMaxWidth().background(palette.sidebar, RoundedCornerShape(12.dp)).padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(session.peerDisplayName, color = palette.text, fontWeight = FontWeight.SemiBold)
        Text(copywriter.getText(session.state.copyKey()), Modifier.testTag("$prefix.state"), color = palette.secondary)
        if (pinAvailable && !initiator && session.pin != null) {
            Text(
                session.pin.chunked(3).joinToString(" "),
                Modifier.testTag("$prefix.pin"),
                color = palette.text,
                fontSize = 30.sp,
                fontFamily = FontFamily.Monospace,
            )
            Text(copywriter.getText("management_pairing_waiting_peer"), color = palette.secondary, fontSize = 12.sp)
        } else if (session.state == PairingSessionState.PIN_AVAILABLE && !pinAvailable) {
            Text(copywriter.getText("management_pairing_pin_expired"), color = palette.danger, fontSize = 12.sp)
        }
        if (initiator && pinAvailable) {
            OutlinedTextField(
                pin,
                { value -> if (value.length <= 6 && value.all(Char::isDigit)) pin = value },
                Modifier.fillMaxWidth().testTag("$prefix.pin-input"),
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            )
            ManagementAction(
                "$prefix.submit",
                copywriter.getText("management_pairing_verify"),
                primary = true,
                enabled = !busy && pin.length == 6,
            ) {
                busy = true
                scope.launch {
                    result =
                        runCatching {
                            controller.submitPin(
                                session.sessionId,
                                V3Pin(pin),
                            )
                        }.getOrElse { PairingV3UiResult.Error(PairingV3UiError.NETWORK_FAILURE) }
                    busy = false
                }
            }
        }
        (result as? PairingV3UiResult.Error)?.let {
            Text(
                copywriter.getText(it.reason.copyKey()),
                color = palette.danger,
                fontSize = 13.sp,
            )
        }
        ManagementAction(
            "$prefix.close",
            copywriter.getText(
                if (session.state.isTerminal) {
                    "close"
                } else if (initiator) {
                    "management_pairing_cancel"
                } else {
                    "management_pairing_reject"
                },
            ),
            enabled = !busy,
        ) {
            scope.launch {
                busy = true
                if (session.state.isTerminal) {
                    controller.dismiss(session.sessionId)
                } else if (initiator) {
                    controller.cancel(session.sessionId)
                } else {
                    controller.reject(session.sessionId)
                }
                busy = false
            }
        }
    }
}

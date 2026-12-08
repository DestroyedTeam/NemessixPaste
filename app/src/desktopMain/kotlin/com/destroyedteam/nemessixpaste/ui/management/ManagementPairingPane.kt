package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.app.AppTokenApi
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.image.DesktopQRCodeImage
import com.destroyedteam.nemessixpaste.pairing.v3.PairingSessionState
import com.destroyedteam.nemessixpaste.pairing.v3.PairingSessionUiState
import com.destroyedteam.nemessixpaste.pairing.v3.PakeRole
import com.destroyedteam.nemessixpaste.sync.QRCodeGenerator
import com.destroyedteam.nemessixpaste.sync.V3Pin
import com.destroyedteam.nemessixpaste.syncv4.contracts.PairingV4Beacon
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4JoinOutcome
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4PendingApproval
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4PendingMergePrompt
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4WorkbenchState
import com.destroyedteam.nemessixpaste.ui.LocalMainWindowInfoState
import com.destroyedteam.nemessixpaste.ui.NavigationManager
import com.destroyedteam.nemessixpaste.ui.ServerPlan
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3Recovery
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiController
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiError
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiResult
import com.destroyedteam.nemessixpaste.ui.devices.copyKey
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize
import com.destroyedteam.nemessixpaste.ui.theme.LocalSearchShelfReducedMotion
import com.destroyedteam.nemessixpaste.utils.GlobalCoroutineScope
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.currentKoinScope
import org.koin.compose.koinInject
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val PAIRING_V4_NARROW_BREAKPOINT = 576.dp
private val PAIRING_V4_QR_SIZE = 160.dp

private enum class PairingV4Tab {
    SHOW,
    ENTER,
}

@Composable
fun ManagementPairingPane(modifier: Modifier = Modifier) {
    val koinScope = currentKoinScope()
    val v4Coordinator = remember(koinScope) { koinScope.getOrNull<PairingV4Coordinator>() }
    if (v4Coordinator != null) {
        ManagementPairingV4Workbench(v4Coordinator, modifier)
    } else {
        ManagementPairingV3Fallback(modifier)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ManagementPairingV4Workbench(
    coordinator: PairingV4Coordinator,
    modifier: Modifier = Modifier,
) {
    val navigation = koinInject<NavigationManager>()
    val configManager = koinInject<CommonConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val config by configManager.config.collectAsState()
    val window = LocalMainWindowInfoState.current
    val visible = managementPaneVisible(window.show, window.state.isMinimized, LocalManagementPaneVisible.current)
    val palette = LocalManagementPalette.current
    val reducedMotion = LocalSearchShelfReducedMotion.current
    val state by coordinator.state.collectAsState()
    val scope = rememberCoroutineScope()

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var activeTab by rememberSaveable { mutableStateOf(PairingV4Tab.SHOW) }
    var qrBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var qrFailed by remember { mutableStateOf(false) }
    var qrAttempt by remember { mutableLongStateOf(0L) }
    var inviteCopied by remember { mutableStateOf(false) }
    var selectedBeaconId by rememberSaveable { mutableStateOf<String?>(null) }
    var pinInput by rememberSaveable { mutableStateOf("") }
    var manualInput by rememberSaveable { mutableStateOf("") }
    var joinOutcome by remember { mutableStateOf<PairingV4JoinOutcome?>(null) }
    var isJoining by remember { mutableStateOf(false) }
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
                            role = current.inviteRole,
                            unattended = current.unattendedEnabled,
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

    LaunchedEffect(inviteCopied) {
        if (inviteCopied) {
            delay(2.seconds)
            inviteCopied = false
        }
    }

    LaunchedEffect(state.inviteUri, qrAttempt) {
        qrBitmap = null
        qrFailed = false
        val uri = state.inviteUri
        if (!uri.isNullOrBlank()) {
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

    fun launchJoin(
        pin: String? = null,
        inviteUri: String? = null,
        targetEndpoint: String? = null,
    ) {
        if (isJoining || state.isSubmitting) return
        isJoining = true
        joinOutcome = null
        scope.launch {
            try {
                val outcome =
                    coordinator.joinPeer(
                        pin = pin,
                        inviteUri = inviteUri,
                        targetEndpoint = targetEndpoint,
                    )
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
                        paired = false,
                        errorCode = "NETWORK_FAILURE",
                        message = error.message.orEmpty(),
                    )
            } finally {
                isJoining = false
            }
        }
    }

    fun submitJoinFromInputs() {
        val trimmedPin = pinInput.trim()
        val trimmedManual = manualInput.trim()
        if (trimmedPin.startsWith("npp4://", ignoreCase = true)) {
            launchJoin(inviteUri = trimmedPin)
            return
        }
        if (trimmedManual.startsWith("npp4://", ignoreCase = true)) {
            launchJoin(inviteUri = trimmedManual)
            return
        }
        val digits = trimmedPin.filter { it.isDigit() }
        val effectiveBeacon = resolveSelectedBeacon(state.discoveredBeacons, selectedBeaconId)
        val normalizedManual = normalizeManualEndpoint(trimmedManual)
        val endpoint = normalizedManual.ifBlank { effectiveBeacon?.endpoints?.firstOrNull() }
        launchJoin(
            pin = digits.takeIf { it.length == 6 },
            targetEndpoint = endpoint,
        )
    }

    BoxWithConstraints(modifier.fillMaxWidth()) {
        val isNarrow = maxWidth < PAIRING_V4_NARROW_BREAKPOINT
        val outerPadding = if (isNarrow) AppUISize.medium else AppUISize.xxLarge
        val sectionGap = if (isNarrow) AppUISize.medium else AppUISize.xLarge

        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(outerPadding)
                .testTag("pairing.v4.workbench"),
            verticalArrangement = Arrangement.spacedBy(sectionGap),
        ) {
            val headerSubtitle =
                if (state.groupName.isNotBlank()) {
                    copywriter.getText(
                        "pairing_v4_header_subtitle",
                        state.groupName,
                        state.groupMemberCount.toString(),
                    )
                } else {
                    copywriter.getText("management_pairing_description")
                }

            ManagementPageHeader(
                title = copywriter.getText("management_pairing"),
                subtitle = headerSubtitle,
            ) {
                if (state.windowOpen || state.windowLocked) {
                    ManagementAction(
                        id = "pairing.stop",
                        label = copywriter.getText("management_pairing_stop"),
                    ) {
                        scope.launch { runCatching { coordinator.closeWorkbench() } }
                    }
                }
            }

            state.lastPairedPeerName?.takeIf { it.isNotBlank() }?.let { peerName ->
                PairingV4NoticeBanner(
                    id = "pairing.v4.success",
                    text = copywriter.getText("pairing_v4_success_banner", peerName),
                    borderColor = palette.action,
                    backgroundColor = palette.selection,
                    textColor = if (palette.isHighContrast) palette.onSelection else palette.text,
                )
            }

            if (state.inBackgroundGrace) {
                val graceRemainingMs = ((state.graceEndsAtMs ?: now) - now).coerceAtLeast(0L)
                PairingV4NoticeBanner(
                    id = "pairing.v4.grace-banner",
                    text = copywriter.getText("pairing_v4_grace_banner", formatPairingCountdown(graceRemainingMs)),
                    borderColor = palette.action,
                    backgroundColor = palette.selection,
                    textColor = if (palette.isHighContrast) palette.onSelection else palette.text,
                )
            }

            if (state.windowLocked) {
                PairingV4LockedCard(
                    state = state,
                    copywriter = copywriter,
                    onUnlock = {
                        scope.launch { runCatching { coordinator.unlockWindow() } }
                    },
                    onBypassInvite = { uri ->
                        copyTextToDesktopClipboard(uri)
                        inviteCopied = true
                    },
                )
            }

            state.pendingApproval?.let { approval ->
                PairingV4ApprovalCard(
                    approval = approval,
                    copywriter = copywriter,
                    busy = resolvingApproval,
                    onResolve = { approve, replaceId ->
                        if (resolvingApproval) return@PairingV4ApprovalCard
                        resolvingApproval = true
                        scope.launch {
                            try {
                                coordinator.resolvePendingApproval(
                                    sessionId = approval.sessionId,
                                    approve = approve,
                                    replaceExistingDeviceId = replaceId,
                                )
                            } finally {
                                resolvingApproval = false
                            }
                        }
                    },
                )
            }

            state.pendingMerge?.let { merge ->
                PairingV4MergeCard(
                    merge = merge,
                    copywriter = copywriter,
                    busy = resolvingMerge,
                    onChooseWinner = { winnerGroupId ->
                        if (resolvingMerge) return@PairingV4MergeCard
                        resolvingMerge = true
                        scope.launch {
                            try {
                                coordinator.resolvePendingMerge(merge.sessionId, winnerGroupId)
                            } finally {
                                resolvingMerge = false
                            }
                        }
                    },
                )
            }

            val way1: @Composable () -> Unit = {
                PairingV4Way1Card(
                    state = state,
                    now = now,
                    qrBitmap = qrBitmap,
                    qrFailed = qrFailed,
                    inviteCopied = inviteCopied,
                    isNarrow = isNarrow,
                    copywriter = copywriter,
                    onRetryQr = { qrAttempt++ },
                    onRefreshCode = {
                        scope.launch { runCatching { coordinator.refreshCode() } }
                    },
                    onCopyInvite = { uri ->
                        copyTextToDesktopClipboard(uri)
                        inviteCopied = true
                    },
                    onToggleMemberRole = { checked ->
                        scope.launch {
                            runCatching {
                                coordinator.refreshCode(role = if (checked) "MEMBER" else "ADMIN")
                            }
                        }
                    },
                    onToggleUnattended = { checked ->
                        scope.launch {
                            runCatching {
                                coordinator.refreshCode(unattended = checked)
                            }
                        }
                    },
                )
            }

            val way2: @Composable () -> Unit = {
                PairingV4Way2Card(
                    state = state,
                    selectedBeaconId = selectedBeaconId,
                    onSelectBeacon = { selectedBeaconId = it },
                    pinInput = pinInput,
                    onPinInputChange = { newValue ->
                        val trimmed = newValue.trim()
                        if (trimmed.startsWith("npp4://", ignoreCase = true)) {
                            pinInput = trimmed
                            launchJoin(inviteUri = trimmed)
                        } else {
                            pinInput = newValue
                        }
                    },
                    manualInput = manualInput,
                    onManualInputChange = { manualInput = it },
                    joinOutcome = joinOutcome,
                    isJoining = isJoining || state.isSubmitting,
                    isNarrow = isNarrow,
                    copywriter = copywriter,
                    onJoin = { submitJoinFromInputs() },
                )
            }

            if (isNarrow) {
                PairingV4SegmentedTabs(
                    activeTab = activeTab,
                    reducedMotion = reducedMotion,
                    copywriter = copywriter,
                    onSelect = { activeTab = it },
                )
                if (activeTab == PairingV4Tab.SHOW) {
                    way1()
                } else {
                    way2()
                }
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(AppUISize.large2X),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(Modifier.weight(1f)) { way1() }
                    Box(Modifier.weight(1f)) { way2() }
                }
            }

            ManagementCardRow(
                id = "pairing.scope",
                title = copywriter.getText("management_pairing_scope"),
                subtitle = copywriter.getText("management_pairing_scope_description"),
                trailingText = copywriter.getText("management_pairing_plan"),
                icon = "sync",
                onClick = { navigation.navigate(ServerPlan) },
            )

            PairingGroup("pairing.settings", compact = isNarrow) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(AppUISize.medium),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppUISize.tiny2X)) {
                        Text(
                            copywriter.getText("allow_remote_show_pairing_code"),
                            color = palette.text,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                        )
                        Text(
                            copywriter.getText("management_pairing_remote_description"),
                            color = palette.secondary,
                            fontSize = 12.sp,
                            lineHeight = 18.sp,
                        )
                    }
                    Switch(
                        checked = config.enableRemoteShowPairingCode,
                        onCheckedChange = { configManager.updateConfig("enableRemoteShowPairingCode", it) },
                        modifier =
                            Modifier.testTag("pairing.allow-remote-show-pairing-code").semantics {
                                contentDescription = copywriter.getText("allow_remote_show_pairing_code")
                            },
                        colors = managementSwitchColors(palette),
                    )
                }
            }
        }
    }
}

@Composable
private fun PairingV4SegmentedTabs(
    activeTab: PairingV4Tab,
    reducedMotion: Boolean,
    copywriter: GlobalCopywriter,
    onSelect: (PairingV4Tab) -> Unit,
) {
    val palette = LocalManagementPalette.current
    val outerShape = RoundedCornerShape(palette.controlRadius)
    Row(
        Modifier
            .fillMaxWidth()
            .testTag("pairing.v4.tabs")
            .clip(outerShape)
            .background(palette.sidebar, outerShape)
            .border(AppUISize.tiny5X, palette.border, outerShape)
            .padding(AppUISize.tiny3X),
        horizontalArrangement = Arrangement.spacedBy(AppUISize.tiny3X),
    ) {
        PairingV4TabButton(
            tag = "pairing.v4.tab.show",
            label = copywriter.getText("pairing_v4_tab_show"),
            isSelected = activeTab == PairingV4Tab.SHOW,
            reducedMotion = reducedMotion,
            modifier = Modifier.weight(1f),
            onClick = { onSelect(PairingV4Tab.SHOW) },
        )
        PairingV4TabButton(
            tag = "pairing.v4.tab.enter",
            label = copywriter.getText("pairing_v4_tab_enter"),
            isSelected = activeTab == PairingV4Tab.ENTER,
            reducedMotion = reducedMotion,
            modifier = Modifier.weight(1f),
            onClick = { onSelect(PairingV4Tab.ENTER) },
        )
    }
}

@Composable
private fun PairingV4TabButton(
    tag: String,
    label: String,
    isSelected: Boolean,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.controlRadius)
    val bgColor by animateColorAsState(
        targetValue = if (isSelected) palette.action else Color.Transparent,
        animationSpec = if (reducedMotion) snap() else tween(150),
        label = "pairing-v4-tab-bg",
    )
    val textColor by animateColorAsState(
        targetValue = if (isSelected) palette.onAction else palette.text,
        animationSpec = if (reducedMotion) snap() else tween(150),
        label = "pairing-v4-tab-text",
    )
    Box(
        modifier
            .testTag(tag)
            .clip(shape)
            .background(bgColor, shape)
            .semantics { selected = isSelected }
            .clickable(role = Role.Tab, onClick = onClick)
            .heightIn(min = AppUISize.xxxLarge)
            .padding(horizontal = AppUISize.small2X, vertical = AppUISize.tiny),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PairingV4Way1Card(
    state: PairingV4WorkbenchState,
    now: Long,
    qrBitmap: ImageBitmap?,
    qrFailed: Boolean,
    inviteCopied: Boolean,
    isNarrow: Boolean,
    copywriter: GlobalCopywriter,
    onRetryQr: () -> Unit,
    onRefreshCode: () -> Unit,
    onCopyInvite: (String) -> Unit,
    onToggleMemberRole: (Boolean) -> Unit,
    onToggleUnattended: (Boolean) -> Unit,
) {
    val palette = LocalManagementPalette.current
    val remainingMs = (state.expiresAtMs - now).coerceAtLeast(0L)
    val formattedPin = formatSixDigitPin(state.pin)

    PairingGroup("pairing.v4.way1", compact = isNarrow) {
        Text(
            text = copywriter.getText("pairing_v4_way1_title"),
            modifier = Modifier.fillMaxWidth(),
            color = palette.text,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.SemiBold,
        )

        Column(verticalArrangement = Arrangement.spacedBy(AppUISize.tiny2X)) {
            Text(
                text = formattedPin,
                modifier = Modifier.testTag("pairing.v4.pin"),
                color = palette.text,
                fontSize = 32.sp,
                lineHeight = 40.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = copywriter.getText("pairing_v4_valid_for", formatPairingCountdown(remainingMs)),
                modifier = Modifier.testTag("pairing.v4.expiry"),
                color = palette.secondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
            )
        }

        PairingV4QrBox(
            qrBitmap = qrBitmap,
            failed = qrFailed,
            copywriter = copywriter,
            onRetry = onRetryQr,
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppUISize.small3X),
            verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
        ) {
            ManagementAction(
                id = "pairing.v4.refresh",
                label = copywriter.getText("pairing_v4_refresh_code"),
                enabled = !state.windowLocked,
                onClick = onRefreshCode,
            )
            ManagementAction(
                id = "pairing.v4.copy-invite",
                label =
                    if (inviteCopied) {
                        copywriter.getText("pairing_v4_invite_copied")
                    } else {
                        copywriter.getText("pairing_v4_copy_invite")
                    },
                primary = true,
                enabled = !state.inviteUri.isNullOrBlank(),
                onClick = { state.inviteUri?.let(onCopyInvite) },
            )
        }

        state.localEndpoints.firstOrNull()?.takeIf { it.isNotBlank() }?.let { endpoint ->
            val pillShape = RoundedCornerShape(palette.controlRadius)
            Box(
                Modifier
                    .testTag("pairing.v4.lan-address")
                    .background(palette.sidebar, pillShape)
                    .border(AppUISize.tiny5X, palette.border, pillShape)
                    .padding(horizontal = AppUISize.small2X, vertical = AppUISize.tiny2X),
            ) {
                Text(
                    text = copywriter.getText("pairing_v4_lan_address", endpoint),
                    color = palette.secondary,
                    fontSize = 12.sp,
                    lineHeight = 18.sp,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(AppUISize.small3X)) {
            PairingV4CheckboxRow(
                tag = "pairing.v4.role-member",
                checked = state.inviteRole == "MEMBER",
                label = copywriter.getText("pairing_v4_role_member_checkbox"),
                enabled = !state.windowLocked,
                onCheckedChange = onToggleMemberRole,
            )
            PairingV4CheckboxRow(
                tag = "pairing.v4.unattended",
                checked = state.unattendedEnabled,
                label = copywriter.getText("pairing_v4_unattended_checkbox"),
                enabled = !state.windowLocked,
                onCheckedChange = onToggleUnattended,
            )
            if (state.unattendedEnabled) {
                PairingV4NoticeBanner(
                    id = "pairing.v4.unattended-warning",
                    text = copywriter.getText("pairing_v4_unattended_warning"),
                    borderColor = palette.danger,
                    backgroundColor =
                        if (palette.isHighContrast) {
                            palette.card
                        } else {
                            palette.danger.copy(alpha = 0.10f)
                        },
                    textColor = palette.danger,
                )
            }
        }

        Text(
            text = copywriter.getText("pairing_v4_group_hint", state.groupMemberCount.toString()),
            color = palette.secondary,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PairingV4Way2Card(
    state: PairingV4WorkbenchState,
    selectedBeaconId: String?,
    onSelectBeacon: (String) -> Unit,
    pinInput: String,
    onPinInputChange: (String) -> Unit,
    manualInput: String,
    onManualInputChange: (String) -> Unit,
    joinOutcome: PairingV4JoinOutcome?,
    isJoining: Boolean,
    isNarrow: Boolean,
    copywriter: GlobalCopywriter,
    onJoin: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val beacons = state.discoveredBeacons
    val selectedBeacon = resolveSelectedBeacon(beacons, selectedBeaconId)
    val pinTrimmed = pinInput.trim()
    val manualTrimmed = manualInput.trim()
    val pinDigits = pinTrimmed.filter { it.isDigit() }
    val hasInviteUri =
        pinTrimmed.startsWith("npp4://", ignoreCase = true) ||
            manualTrimmed.startsWith("npp4://", ignoreCase = true)
    val canJoin =
        !isJoining &&
            (hasInviteUri || (pinDigits.length == 6 && (selectedBeacon != null || manualTrimmed.isNotEmpty())))

    PairingGroup("pairing.v4.way2", compact = isNarrow) {
        Text(
            text = copywriter.getText("pairing_v4_way2_title"),
            modifier = Modifier.fillMaxWidth(),
            color = palette.text,
            fontSize = 16.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.SemiBold,
        )

        Column(verticalArrangement = Arrangement.spacedBy(AppUISize.tiny)) {
            Text(
                text = copywriter.getText("pairing_v4_discovered_label"),
                color = palette.secondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
            )
            when {
                beacons.size == 1 -> {
                    val only = beacons.first()
                    val shape = RoundedCornerShape(palette.controlRadius)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .testTag("pairing.v4.auto-locked")
                            .background(palette.selection, shape)
                            .border(AppUISize.tiny5X, palette.action, shape)
                            .padding(horizontal = AppUISize.small2X, vertical = AppUISize.tiny),
                    ) {
                        Text(
                            text =
                                copywriter.getText(
                                    "pairing_v4_auto_locked",
                                    only.deviceName,
                                    only.signPubFingerprint,
                                ),
                            color = if (palette.isHighContrast) palette.onSelection else palette.text,
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                beacons.size > 1 -> {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(AppUISize.tiny),
                        verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
                    ) {
                        beacons.forEach { beacon ->
                            val isSelected = selectedBeacon?.deviceId == beacon.deviceId
                            val pillShape = RoundedCornerShape(palette.controlRadius)
                            Box(
                                Modifier
                                    .testTag("pairing.v4.beacon.${beacon.deviceId}")
                                    .clip(pillShape)
                                    .background(if (isSelected) palette.selection else palette.sidebar, pillShape)
                                    .border(
                                        AppUISize.tiny5X,
                                        if (isSelected) palette.action else palette.border,
                                        pillShape,
                                    ).semantics { selected = isSelected }
                                    .clickable(role = Role.RadioButton) { onSelectBeacon(beacon.deviceId) }
                                    .padding(horizontal = AppUISize.small2X, vertical = AppUISize.tiny),
                            ) {
                                Text(
                                    text = "${beacon.deviceName} · ${beacon.signPubFingerprint}",
                                    color =
                                        if (isSelected && palette.isHighContrast) {
                                            palette.onSelection
                                        } else {
                                            palette.text
                                        },
                                    fontSize = 12.sp,
                                    lineHeight = 18.sp,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                )
                            }
                        }
                    }
                }
                else -> {
                    Text(
                        text = copywriter.getText("pairing_v4_no_discovered"),
                        modifier = Modifier.testTag("pairing.v4.no-discovered"),
                        color = palette.secondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(AppUISize.tiny2X)) {
            val pinLabel = copywriter.getText("pairing_v4_pin_label")
            Text(
                text = pinLabel,
                color = palette.text,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
            )
            OutlinedTextField(
                value = pinInput,
                onValueChange = onPinInputChange,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("pairing.v4.pin-input")
                        .semantics { contentDescription = pinLabel },
                singleLine = true,
                enabled = !isJoining,
                placeholder = {
                    Text(
                        text = "000 000",
                        color = palette.secondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
                colors = managementTextFieldColors(palette),
            )
        }

        ManagementAction(
            id = "pairing.v4.join-btn",
            label = copywriter.getText("pairing_v4_join_action"),
            primary = true,
            enabled = canJoin,
            modifier = Modifier.fillMaxWidth(),
            onClick = onJoin,
        )

        val errorMessage = resolvePairingV4ErrorText(state, joinOutcome, copywriter)
        if (errorMessage != null) {
            Text(
                text = errorMessage,
                modifier =
                    Modifier
                        .testTag("pairing.v4.error")
                        .semantics { liveRegion = LiveRegionMode.Polite },
                color = palette.danger,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(AppUISize.tiny2X)) {
            val manualLabel = copywriter.getText("pairing_v4_manual_label")
            Text(
                text = manualLabel,
                color = palette.text,
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
            )
            OutlinedTextField(
                value = manualInput,
                onValueChange = onManualInputChange,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("pairing.v4.manual-input")
                        .semantics { contentDescription = manualLabel },
                singleLine = true,
                enabled = !isJoining,
                placeholder = {
                    Text(
                        text = copywriter.getText("pairing_v4_manual_placeholder"),
                        color = palette.secondary,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                colors = managementTextFieldColors(palette),
            )
        }

        if (beacons.isEmpty()) {
            Text(
                text = copywriter.getText("pairing_v4_multicast_hint"),
                modifier = Modifier.testTag("pairing.v4.multicast-hint"),
                color = palette.secondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PairingV4LockedCard(
    state: PairingV4WorkbenchState,
    copywriter: GlobalCopywriter,
    onUnlock: () -> Unit,
    onBypassInvite: (String) -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("pairing.v4.locked")
            .background(
                if (palette.isHighContrast) palette.card else palette.danger.copy(alpha = 0.08f),
                shape,
            ).border(AppUISize.tiny5X, palette.danger, shape)
            .padding(AppUISize.large2X),
        verticalArrangement = Arrangement.spacedBy(AppUISize.small2X),
    ) {
        Text(
            text = copywriter.getText("pairing_v4_error_window_locked"),
            color = palette.danger,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppUISize.small3X),
            verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
        ) {
            ManagementAction(
                id = "pairing.v4.unlock",
                label = copywriter.getText("pairing_v4_unlock_new_code"),
                primary = true,
                onClick = onUnlock,
            )
            state.inviteUri?.takeIf { it.isNotBlank() }?.let { uri ->
                ManagementAction(
                    id = "pairing.v4.bypass-invite",
                    label = copywriter.getText("pairing_v4_bypass_with_invite"),
                    onClick = { onBypassInvite(uri) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PairingV4ApprovalCard(
    approval: PairingV4PendingApproval,
    copywriter: GlobalCopywriter,
    busy: Boolean,
    onResolve: (approve: Boolean, replaceExistingDeviceId: String?) -> Unit,
) {
    val palette = LocalManagementPalette.current
    val isCloneVm = approval.matchedExistingDeviceId != null && approval.matchedExistingOnline
    val isReinstall = approval.matchedExistingDeviceId != null && !approval.matchedExistingOnline
    val borderColor = if (isCloneVm) palette.danger else palette.action
    val bgColor =
        when {
            palette.isHighContrast -> palette.card
            isCloneVm -> palette.danger.copy(alpha = 0.09f)
            else -> palette.selection
        }
    val shape = RoundedCornerShape(palette.groupRadius)

    Column(
        Modifier
            .fillMaxWidth()
            .testTag("pairing.v4.approval-card")
            .background(bgColor, shape)
            .border(AppUISize.tiny5X, borderColor, shape)
            .padding(AppUISize.large2X),
        verticalArrangement = Arrangement.spacedBy(AppUISize.small2X),
    ) {
        val title =
            when {
                isCloneVm -> copywriter.getText("pairing_v4_clone_vm_title")
                isReinstall -> copywriter.getText("pairing_v4_reinstall_title")
                else -> copywriter.getText("pairing_v4_approval_title")
            }
        val existingName = approval.matchedExistingDeviceName ?: approval.matchedExistingDeviceId.orEmpty()
        val body =
            when {
                isCloneVm -> copywriter.getText("pairing_v4_clone_vm_body", existingName)
                isReinstall ->
                    copywriter.getText(
                        "pairing_v4_reinstall_body",
                        approval.candidateDeviceName,
                        existingName,
                    )
                else ->
                    copywriter.getText(
                        "pairing_v4_approval_body",
                        approval.candidateDeviceName,
                        approval.candidateFingerprint,
                        roleCopyText(approval.requestedRole, copywriter),
                    )
            }

        Text(
            text = title,
            color = if (isCloneVm) palette.danger else palette.text,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = body,
            color = palette.text,
            fontSize = 13.sp,
            lineHeight = 20.sp,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppUISize.small3X),
            verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
        ) {
            when {
                isCloneVm -> {
                    ManagementAction(
                        id = "pairing.v4.approval.add-new",
                        label = copywriter.getText("pairing_v4_reinstall_add_new"),
                        primary = true,
                        enabled = !busy,
                        onClick = { onResolve(true, null) },
                    )
                    ManagementAction(
                        id = "pairing.v4.approval.replace",
                        label = copywriter.getText("pairing_v4_reinstall_replace"),
                        primary = false,
                        enabled = !busy,
                        onClick = { onResolve(true, approval.matchedExistingDeviceId) },
                    )
                    ManagementAction(
                        id = "pairing.v4.approval.reject",
                        label = copywriter.getText("pairing_v4_reject_action"),
                        enabled = !busy,
                        onClick = { onResolve(false, null) },
                    )
                }
                isReinstall -> {
                    ManagementAction(
                        id = "pairing.v4.approval.replace",
                        label = copywriter.getText("pairing_v4_reinstall_replace"),
                        primary = true,
                        enabled = !busy,
                        onClick = { onResolve(true, approval.matchedExistingDeviceId) },
                    )
                    ManagementAction(
                        id = "pairing.v4.approval.add-new",
                        label = copywriter.getText("pairing_v4_reinstall_add_new"),
                        primary = false,
                        enabled = !busy,
                        onClick = { onResolve(true, null) },
                    )
                    ManagementAction(
                        id = "pairing.v4.approval.reject",
                        label = copywriter.getText("pairing_v4_reject_action"),
                        enabled = !busy,
                        onClick = { onResolve(false, null) },
                    )
                }
                else -> {
                    ManagementAction(
                        id = "pairing.v4.approval.approve",
                        label = copywriter.getText("pairing_v4_approve_action"),
                        primary = true,
                        enabled = !busy,
                        onClick = { onResolve(true, null) },
                    )
                    ManagementAction(
                        id = "pairing.v4.approval.reject",
                        label = copywriter.getText("pairing_v4_reject_action"),
                        enabled = !busy,
                        onClick = { onResolve(false, null) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PairingV4MergeCard(
    merge: PairingV4PendingMergePrompt,
    copywriter: GlobalCopywriter,
    busy: Boolean,
    onChooseWinner: (String) -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)
    Column(
        Modifier
            .fillMaxWidth()
            .testTag("pairing.v4.merge-card")
            .background(if (palette.isHighContrast) palette.card else palette.selection, shape)
            .border(AppUISize.tiny5X, palette.action, shape)
            .padding(AppUISize.large2X),
        verticalArrangement = Arrangement.spacedBy(AppUISize.small2X),
    ) {
        Text(
            text = copywriter.getText("pairing_v4_merge_title"),
            color = palette.text,
            fontSize = 15.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = copywriter.getText("pairing_v4_merge_body"),
            color = palette.text,
            fontSize = 13.sp,
            lineHeight = 20.sp,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(AppUISize.small3X),
            verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
        ) {
            ManagementAction(
                id = "pairing.v4.merge.keep-local",
                label = copywriter.getText("pairing_v4_merge_keep_local", merge.localGroupName),
                primary = true,
                enabled = !busy,
                onClick = { onChooseWinner(merge.localGroupId) },
            )
            ManagementAction(
                id = "pairing.v4.merge.keep-remote",
                label = copywriter.getText("pairing_v4_merge_keep_remote", merge.remoteGroupName),
                enabled = !busy,
                onClick = { onChooseWinner(merge.remoteGroupId) },
            )
        }
    }
}

@Composable
private fun PairingV4QrBox(
    qrBitmap: ImageBitmap?,
    failed: Boolean,
    copywriter: GlobalCopywriter,
    onRetry: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.controlRadius)
    Box(
        Modifier
            .size(PAIRING_V4_QR_SIZE)
            .clip(shape)
            .background(Color.White, shape)
            .border(BorderStroke(AppUISize.tiny5X, palette.border), shape)
            .padding(AppUISize.small3X),
        contentAlignment = Alignment.Center,
    ) {
        when {
            qrBitmap != null ->
                Image(
                    bitmap = qrBitmap,
                    contentDescription = copywriter.getText("management_pairing_qr_accessibility"),
                    modifier = Modifier.size(PAIRING_V4_QR_SIZE - AppUISize.large2X).testTag("pairing.v4.qr"),
                )
            failed -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(AppUISize.tiny),
                ) {
                    Text(
                        copywriter.getText("management_pairing_qr_failed"),
                        color = palette.danger,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                    )
                    ManagementAction("pairing.v4.qr.retry", copywriter.getText("retry"), onClick = onRetry)
                }
            }
            else ->
                Text(
                    copywriter.getText("management_pairing_qr_loading"),
                    modifier = Modifier.testTag("pairing.v4.qr.loading"),
                    color = palette.secondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                )
        }
    }
}

@Composable
private fun PairingV4CheckboxRow(
    tag: String,
    checked: Boolean,
    label: String,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val palette = LocalManagementPalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .testTag(tag)
            .clip(RoundedCornerShape(palette.controlRadius))
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = onCheckedChange,
            ).padding(vertical = AppUISize.tiny3X),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(AppUISize.small3X),
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.clearAndSetSemantics {},
            colors =
                CheckboxDefaults.colors(
                    checkedColor = palette.action,
                    uncheckedColor = palette.controlBoundary,
                    checkmarkColor = palette.onAction,
                ),
        )
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            color = if (enabled) palette.text else palette.disabledText,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
    }
}

@Composable
private fun PairingV4NoticeBanner(
    id: String,
    text: String,
    borderColor: Color,
    backgroundColor: Color,
    textColor: Color,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.controlRadius)
    Box(
        Modifier
            .fillMaxWidth()
            .testTag(id)
            .background(backgroundColor, shape)
            .border(AppUISize.tiny5X, borderColor, shape)
            .padding(horizontal = AppUISize.small, vertical = AppUISize.small3X),
    ) {
        Text(
            text = text,
            color = textColor,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
    }
}

@Composable
private fun ManagementPairingV3Fallback(modifier: Modifier = Modifier) {
    val navigation = koinInject<NavigationManager>()
    val controller = koinInject<PairingV3UiController>()
    val tokenApi = koinInject<AppTokenApi>()
    val qrGenerator = koinInject<QRCodeGenerator>()
    val configManager = koinInject<CommonConfigManager>()
    val copywriter = koinInject<GlobalCopywriter>()
    val config by configManager.config.collectAsState()
    val window = LocalMainWindowInfoState.current
    val visible = managementPaneVisible(window.show, window.state.isMinimized, LocalManagementPaneVisible.current)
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
    var qrAttempt by remember { mutableLongStateOf(0) }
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
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(AppUISize.xxLarge),
        verticalArrangement = Arrangement.spacedBy(AppUISize.xLarge),
    ) {
        ManagementPageHeader(
            copywriter.getText("management_pairing"),
            copywriter.getText("management_pairing_description"),
        ) {
            if (until > now || locked) {
                ManagementAction(
                    "pairing.stop",
                    copywriter.getText("management_pairing_stop"),
                ) { lifecycle.close() }
            }
        }
        if (locked) {
            ManagementCardRow(
                "pairing.locked",
                copywriter.getText("management_pairing_locked"),
                copywriter.getText("management_pairing_locked_description"),
                icon = "privacy",
            )
            ManagementAction(
                "pairing.locked.action",
                copywriter.getText("management_pairing_reopen"),
                enabled = visible,
            ) {
                lifecycle.reopen(visible)
            }
        }
        if (sessions.isEmpty() && !locked) {
            if (active) {
                PairingGroup("pairing.acceptance") {
                    Text(
                        copywriter.getText("management_pairing_accepting"),
                        color = palette.text,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val narrow = maxWidth < 540.dp
                        if (narrow) {
                            Column(verticalArrangement = Arrangement.spacedBy(AppUISize.large2X)) {
                                PairingQr(qr, qrFailed) { qrAttempt++ }
                                PairingQrCopy(refreshProgress, until, now)
                            }
                        } else {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(30.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PairingQr(qr, qrFailed) { qrAttempt++ }
                                Column(Modifier.weight(1f)) { PairingQrCopy(refreshProgress, until, now) }
                            }
                        }
                    }
                }
            } else {
                PairingGroup("pairing.idle") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = AppUISize.medium),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(AppUISize.xLarge),
                    ) {
                        ManagementIcon("pairing", Modifier.size(AppUISize.xxxLarge), palette.action)
                        Text(
                            if (locked) {
                                copywriter.getText("management_pairing_locked")
                            } else {
                                copywriter.getText("management_pairing_ready")
                            },
                            color = palette.text,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (locked) {
                                copywriter.getText("management_pairing_paused_description")
                            } else {
                                copywriter.getText("management_pairing_idle_description")
                            },
                            color = palette.secondary,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                        )
                        ManagementAction(
                            "pairing.start",
                            copywriter.getText("management_pairing_start"),
                            primary = true,
                            enabled = visible && !locked,
                        ) {
                            lifecycle.start(visible)
                        }
                    }
                }
            }
        }
        sessions.forEach { session ->
            key(session.sessionId) { ManagementPairingSession(session, controller, now) }
        }
        ManagementCardRow(
            "pairing.scope",
            copywriter.getText("management_pairing_scope"),
            copywriter.getText("management_pairing_scope_description"),
            trailingText = copywriter.getText("management_pairing_plan"),
            icon = "sync",
            onClick = { navigation.navigate(ServerPlan) },
        )
        PairingGroup("pairing.settings") {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppUISize.medium),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(AppUISize.tiny2X)) {
                    Text(copywriter.getText("allow_remote_show_pairing_code"), color = palette.text, fontSize = 14.sp)
                    Text(
                        copywriter.getText("management_pairing_remote_description"),
                        color = palette.secondary,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
                Switch(
                    checked = config.enableRemoteShowPairingCode,
                    onCheckedChange = { configManager.updateConfig("enableRemoteShowPairingCode", it) },
                    modifier =
                        Modifier.testTag("pairing.allow-remote-show-pairing-code").semantics {
                            contentDescription = copywriter.getText("allow_remote_show_pairing_code")
                        },
                    colors = managementSwitchColors(palette),
                )
            }
        }
        Text(
            copywriter.getText("management_pairing_lifecycle"),
            Modifier.testTag("pairing.lifecycle"),
            color = palette.secondary,
            fontSize = 12.sp,
            lineHeight = 20.sp,
        )
    }
}

@Composable
private fun PairingGroup(
    id: String,
    compact: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)
    val pad = if (compact) AppUISize.medium else AppUISize.large2X
    val gap = if (compact) AppUISize.small else AppUISize.medium
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(id)
            .background(palette.card, shape)
            .border(AppUISize.tiny5X, palette.border, shape)
            .padding(pad),
        verticalArrangement = Arrangement.spacedBy(gap),
        content = content,
    )
}

@Composable
private fun PairingQr(
    qr: ImageBitmap?,
    failed: Boolean,
    retry: () -> Unit,
) {
    val palette = LocalManagementPalette.current
    val copywriter = koinInject<GlobalCopywriter>()
    Column(Modifier.size(176.dp), verticalArrangement = Arrangement.spacedBy(AppUISize.small2X)) {
        when {
            qr != null ->
                Image(
                    qr,
                    copywriter.getText("management_pairing_qr_accessibility"),
                    Modifier
                        .size(176.dp)
                        .background(Color.White)
                        .padding(AppUISize.small2X)
                        .testTag("pairing.qr"),
                )
            failed -> {
                Text(copywriter.getText("management_pairing_qr_failed"), color = palette.danger)
                ManagementAction("pairing.qr.retry", copywriter.getText("retry")) { retry() }
            }
            else ->
                Text(
                    copywriter.getText("management_pairing_qr_loading"),
                    Modifier.testTag("pairing.qr.loading"),
                    color = palette.secondary,
                )
        }
    }
}

@Composable
private fun PairingQrCopy(
    progress: Float,
    until: Long,
    now: Long,
) {
    val palette = LocalManagementPalette.current
    val copywriter = koinInject<GlobalCopywriter>()
    Column(verticalArrangement = Arrangement.spacedBy(AppUISize.large2X)) {
        Text(copywriter.getText("management_pairing_scan"), color = palette.text, fontWeight = FontWeight.SemiBold)
        Text(
            copywriter.getText("management_pairing_token_description"),
            color = palette.secondary,
            fontSize = 13.sp,
            lineHeight = 20.sp,
        )
        Text(
            copywriter.getText(
                "management_pairing_countdown",
                (((until - now).coerceAtLeast(0) + 999) / 1000).toString(),
                ((1f - progress).coerceIn(0f, 1f) * 30).toInt().toString(),
            ),
            color = palette.secondary,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun ManagementPairingSession(
    session: PairingSessionUiState,
    controller: PairingV3UiController,
    now: Long,
) {
    val palette = LocalManagementPalette.current
    val copywriter = koinInject<GlobalCopywriter>()
    val scope = rememberCoroutineScope()
    var busy by remember(session.sessionId) { mutableStateOf(false) }
    var pin by remember(session.sessionId, session.tokenGeneration) { mutableStateOf("") }
    var result by remember(session.sessionId, session.tokenGeneration) { mutableStateOf<PairingV3UiResult?>(null) }
    val error = result as? PairingV3UiResult.Error
    val initiator = session.role == PakeRole.INITIATOR
    val pinAvailable = session.state == PairingSessionState.PIN_AVAILABLE && session.pinExpiresAt > now
    val prefix = "pairing.session.${session.sessionId}"

    suspend fun operation(block: suspend () -> PairingV3UiResult?) {
        if (busy) return
        busy = true
        try {
            result = block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            result = PairingV3UiResult.Error(PairingV3UiError.NETWORK_FAILURE)
        } finally {
            busy = false
        }
    }
    ManagementCardRow(
        "$prefix.peer",
        session.peerDisplayName,
        copywriter.getText("management_pairing_fingerprint", session.peerKeyFingerprintDisplay),
        icon = "devices",
    )
    PairingGroup(prefix) {
        Text(
            when {
                pinAvailable && !initiator -> copywriter.getText("management_pairing_waiting_peer")
                session.state == PairingSessionState.PIN_AVAILABLE && !pinAvailable ->
                    copywriter.getText("management_pairing_pin_expired")
                else -> copywriter.getText(session.state.copyKey())
            },
            Modifier.testTag("$prefix.state"),
            color = palette.text,
            fontWeight = FontWeight.SemiBold,
        )
        if (pinAvailable && !initiator && session.pin != null) {
            Text(
                session.pin.chunked(3).joinToString(" "),
                Modifier.testTag("$prefix.pin"),
                color = palette.text,
                fontSize = 34.sp,
                fontFamily = FontFamily.Monospace,
            )
        }
        if (pinAvailable) {
            Text(
                copywriter.getText(
                    "management_pairing_pin_countdown",
                    (((session.pinExpiresAt - now).coerceAtLeast(0) + 999) / 1000).toString(),
                ),
                color = palette.secondary,
                fontSize = 12.sp,
            )
        }
        if (initiator && pinAvailable) {
            OutlinedTextField(
                value = pin,
                onValueChange = { value ->
                    if (value.length <= 6 && value.all { it in '0'..'9' }) pin = value
                },
                modifier = Modifier.fillMaxWidth().testTag("$prefix.pin-input"),
                singleLine = true,
                label = { Text(copywriter.getText("management_pairing_pin_label")) },
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            )
            ManagementAction(
                "$prefix.submit",
                copywriter.getText("management_pairing_verify"),
                primary = true,
                enabled = !busy && pin.length == 6,
            ) {
                val submitted = pin
                pin = ""
                scope.launch { operation { controller.submitPin(session.sessionId, V3Pin(submitted)) } }
            }
        }
        error?.let { Text(copywriter.getText(it.reason.copyKey()), color = palette.danger, fontSize = 13.sp) }
        Row(horizontalArrangement = Arrangement.spacedBy(AppUISize.small2X)) {
            if (initiator &&
                !session.state.isTerminal &&
                (
                    session.state == PairingSessionState.COMMITTING ||
                        !pinAvailable ||
                        error?.recovery == PairingV3Recovery.REFRESH_OFFER
                )
            ) {
                ManagementAction(
                    "$prefix.recover",
                    if (session.state == PairingSessionState.COMMITTING) {
                        copywriter.getText("management_pairing_retry_commit")
                    } else {
                        copywriter.getText("management_pairing_refresh_pin")
                    },
                    enabled =
                        !busy &&
                            session.state != PairingSessionState.PAKE_NEGOTIATING &&
                            session.state != PairingSessionState.PEER_CONFIRMED,
                ) {
                    scope.launch { operation { controller.recover(session.sessionId) } }
                }
            }
            ManagementAction(
                "$prefix.close",
                when {
                    session.state.isTerminal -> copywriter.getText("close")
                    initiator -> copywriter.getText("management_pairing_cancel")
                    else -> copywriter.getText("management_pairing_reject")
                },
                enabled = !busy,
            ) {
                scope.launch {
                    operation {
                        val changed =
                            when {
                                session.state.isTerminal -> controller.dismiss(session.sessionId)
                                initiator -> controller.cancel(session.sessionId)
                                else -> controller.reject(session.sessionId)
                            }
                        if (changed) {
                            null
                        } else {
                            PairingV3UiResult.Error(PairingV3UiError.FAILED)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun managementSwitchColors(palette: ManagementPalette) =
    if (palette.isHighContrast) {
        SwitchDefaults.colors(
            checkedTrackColor = palette.action,
            checkedThumbColor = palette.onSelection,
            checkedBorderColor = palette.controlBoundary,
            uncheckedTrackColor = palette.buttonFace,
            uncheckedThumbColor = palette.buttonText,
            uncheckedBorderColor = palette.controlBoundary,
        )
    } else {
        SwitchDefaults.colors(
            checkedTrackColor = palette.action,
            checkedThumbColor = Color.White,
        )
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

private fun resolveSelectedBeacon(
    beacons: List<PairingV4Beacon>,
    selectedId: String?,
): PairingV4Beacon? {
    if (beacons.isEmpty()) return null
    if (beacons.size == 1) return beacons.first()
    return beacons.firstOrNull { it.deviceId == selectedId } ?: beacons.first()
}

private fun formatSixDigitPin(pin: String?): String {
    val digits = pin?.filter { it.isDigit() }.orEmpty()
    return if (digits.length == 6) {
        digits.chunked(3).joinToString(" ")
    } else {
        "--- ---"
    }
}

private fun normalizeManualEndpoint(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("npp4://", ignoreCase = true)
    ) {
        return trimmed
    }
    // Wrap bare IPv6 literals (multiple colons, not already bracketed) in brackets (M1B-G-14).
    if (!trimmed.startsWith("[") && trimmed.count { it == ':' } >= 2) {
        return "[$trimmed]"
    }
    return trimmed
}

private fun formatPairingCountdown(remainingMs: Long): String {
    val totalSeconds = ((remainingMs.coerceAtLeast(0L) + 999L) / 1000L).toInt()
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    val padded = seconds.toString().padStart(2, '0')
    return "$minutes:$padded"
}

private fun roleCopyText(
    role: String,
    copywriter: GlobalCopywriter,
): String =
    if (role.equals("MEMBER", ignoreCase = true)) {
        copywriter.getText("syncgroup_role_member")
    } else {
        copywriter.getText("syncgroup_role_admin")
    }

private fun resolvePairingV4ErrorText(
    state: PairingV4WorkbenchState,
    joinOutcome: PairingV4JoinOutcome?,
    copywriter: GlobalCopywriter,
): String? {
    val code = joinOutcome?.takeIf { !it.paired }?.errorCode ?: state.lastErrorCode
    val fallbackMessage = joinOutcome?.takeIf { !it.paired }?.message ?: state.lastErrorMessage
    if (code == null && fallbackMessage.isNullOrBlank()) return null
    return when (code?.uppercase()) {
        "INVALID_PIN", "PAIRING_INVALID_PIN" ->
            copywriter.getText("pairing_v4_error_invalid_pin", state.remainingPinAttempts.toString())
        "PIN_ROTATED", "PAIRING_PIN_ROTATED" ->
            copywriter.getText("pairing_v4_error_pin_rotated")
        "RATE_LIMITED", "PAIRING_RATE_LIMITED" ->
            copywriter.getText("pairing_v4_error_rate_limited")
        "WINDOW_LOCKED", "PAIRING_WINDOW_LOCKED" ->
            copywriter.getText("pairing_v4_error_window_locked")
        "INVALID_INVITE", "PAIRING_INVALID_INVITE" ->
            copywriter.getText("pairing_v4_error_invalid_invite")
        "INVITE_CONSUMED", "PAIRING_INVITE_CONSUMED" ->
            copywriter.getText("pairing_v4_error_invite_consumed")
        "APPROVAL_BUSY", "PAIRING_APPROVAL_BUSY" ->
            copywriter.getText("pairing_v4_error_approval_busy")
        else -> fallbackMessage?.takeIf { it.isNotBlank() }
    }
}

private fun copyTextToDesktopClipboard(text: String): Boolean =
    runCatching {
        if (!GraphicsEnvironment.isHeadless()) {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
            true
        } else {
            false
        }
    }.getOrDefault(false)

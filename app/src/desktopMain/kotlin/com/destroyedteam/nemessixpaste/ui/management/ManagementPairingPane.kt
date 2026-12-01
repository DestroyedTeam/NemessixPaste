package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.destroyedteam.nemessixpaste.app.AppTokenApi
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.pairing.v3.PairingSessionState
import com.destroyedteam.nemessixpaste.pairing.v3.PairingSessionUiState
import com.destroyedteam.nemessixpaste.pairing.v3.PakeRole
import com.destroyedteam.nemessixpaste.sync.QRCodeGenerator
import com.destroyedteam.nemessixpaste.sync.V3Pin
import com.destroyedteam.nemessixpaste.ui.LocalMainWindowInfoState
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3Recovery
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiController
import com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiResult
import com.destroyedteam.nemessixpaste.ui.devices.copyKey
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun ManagementPairingPane(modifier: Modifier = Modifier) {
    val navigation = koinInject<com.destroyedteam.nemessixpaste.ui.NavigationManager>()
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
        modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        ManagementPageHeader(
            copywriter.getText("management_pairing"),
            copywriter.getText("management_pairing_description"),
        ) {
            if (until > now ||
                locked
            ) {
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
                            Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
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
                        Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(24.dp),
                    ) {
                        ManagementIcon("pairing", Modifier.size(36.dp), palette.action)
                        Text(
                            if (locked) {
                                copywriter.getText(
                                    "management_pairing_locked",
                                )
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
                            enabled =
                                visible && !locked,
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
            onClick = { navigation.navigate(com.destroyedteam.nemessixpaste.ui.ServerPlan) },
        )
        PairingGroup("pairing.settings") {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                    colors =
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
                        },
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
    content: @Composable ColumnScope.() -> Unit,
) {
    val palette = LocalManagementPalette.current
    val shape = RoundedCornerShape(palette.groupRadius)
    Column(
        Modifier
            .fillMaxWidth()
            .testTag(
                id,
            ).background(palette.card, shape)
            .border(1.dp, palette.border, shape)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(24.dp),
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
    Column(Modifier.size(176.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            qr != null ->
                Image(
                    qr,
                    copywriter.getText("management_pairing_qr_accessibility"),
                    Modifier
                        .size(176.dp)
                        .background(Color.White)
                        .padding(12.dp)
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
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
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
                ((until - now).coerceAtLeast(0) + 999) / 1000,
                ((1f - progress).coerceIn(0f, 1f) * 30).toInt(),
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
            result =
                PairingV3UiResult.Error(com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiError.NETWORK_FAILURE)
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
                    copywriter.getText(
                        "management_pairing_pin_expired",
                    )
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
                    ((session.pinExpiresAt - now).coerceAtLeast(0) + 999) / 1000,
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
                enabled =
                    !busy && pin.length == 6,
            ) {
                val submitted = pin
                pin = ""
                scope.launch { operation { controller.submitPin(session.sessionId, V3Pin(submitted)) } }
            }
        }
        error?.let { Text(copywriter.getText(it.reason.copyKey()), color = palette.danger, fontSize = 13.sp) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
                    if (session.state ==
                        PairingSessionState.COMMITTING
                    ) {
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
                            PairingV3UiResult.Error(com.destroyedteam.nemessixpaste.ui.devices.PairingV3UiError.FAILED)
                        }
                    }
                }
            }
        }
    }
}

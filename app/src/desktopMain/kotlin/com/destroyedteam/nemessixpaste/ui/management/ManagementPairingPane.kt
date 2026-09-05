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

@Composable
fun ManagementPairingPane(modifier: Modifier = Modifier) {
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
    var showPlan by remember { mutableStateOf(false) }
    val active = visible && !locked && until > now

    LaunchedEffect(visible) {
        while (visible) {
            now = System.currentTimeMillis()
            delay(250)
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
        ManagementPageHeader("配对", "手动开启临时接受窗口，通过真实 PIN 验证建立设备信任。") {
            if (until > now || locked) ManagementAction("pairing.stop", "结束接受") { lifecycle.close() }
        }
        if (locked) {
            ManagementCardRow("pairing.locked", "配对接受已锁定", "失败验证次数过多。只有本机明确重新开启才能清除锁定。", icon = "privacy")
            ManagementAction("pairing.locked.action", "重新开启配对", enabled = visible) { lifecycle.reopen(visible) }
        }
        if (sessions.isEmpty() && !locked) {
            if (active) {
                PairingGroup("pairing.acceptance") {
                    Text("临时接受窗口已开启", color = palette.text, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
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
                            if (locked) "配对接受已锁定" else "准备连接另一台设备",
                            color = palette.text,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            if (locked) {
                                "失败次数过多，新的配对请求已暂停。现有会话可单独处理。"
                            } else {
                                "开始后仅在此窗口开启临时配对接受。重新打开页面不会自动开启。"
                            },
                            color = palette.secondary,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                        )
                        ManagementAction("pairing.start", "开始配对", primary = true, enabled = visible && !locked) {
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
            "当前：局域网配对",
            "公网自托管服务尚未实现。",
            trailingText = "了解规划 ›",
            icon = "sync",
            onClick = { showPlan = !showPlan },
        )
        if (showPlan) {
            PairingGroup("pairing.server-plan") {
                Text("公网自托管", color = palette.text, fontWeight = FontWeight.SemiBold)
                Text(
                    "当前尚无公网配对服务或中继服务。这里不会发起服务器连接；现有配对继续使用局域网发现与真实设备身份验证。",
                    color = palette.secondary,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
                ManagementAction("pairing.server-plan.back", "返回配对") { showPlan = false }
            }
        }
        PairingGroup("pairing.settings") {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(copywriter.getText("allow_remote_show_pairing_code"), color = palette.text, fontSize = 14.sp)
                    Text(
                        "允许请求显示配对页面；不会自动开启新的配对接受窗口。",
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
                        SwitchDefaults.colors(
                            checkedTrackColor = palette.action,
                            checkedThumbColor = Color.White,
                        ),
                )
            }
        }
        Text(
            "接受窗口有效期为 5 分钟。离开或隐藏时关闭接受；结束接受不会取消其他会话。",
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
    Column(Modifier.size(176.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            qr != null ->
                Image(
                    qr,
                    "此设备的实时连接二维码",
                    Modifier
                        .size(176.dp)
                        .background(Color.White)
                        .padding(12.dp)
                        .testTag("pairing.qr"),
                )
            failed -> {
                Text("二维码生成失败", color = palette.danger)
                ManagementAction("pairing.qr.retry", "重试") { retry() }
            }
            else -> Text("正在生成二维码…", Modifier.testTag("pairing.qr.loading"), color = palette.secondary)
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
    Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
        Text("在另一台设备扫描二维码", color = palette.text, fontWeight = FontWeight.SemiBold)
        Text(
            "旧版连接令牌每 30 秒自动更新。新版配对使用每个会话独立的 PIN 和有效期。",
            color = palette.secondary,
            fontSize = 13.sp,
            lineHeight = 20.sp,
        )
        Text(
            "接受剩余 ${(
                (until - now).coerceAtLeast(
                    0,
                ) + 999
            ) / 1000} 秒 · 令牌刷新 ${((1f - progress).coerceIn(0f, 1f) * 30).toInt()} 秒",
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
        "设备身份指纹 · ${session.peerKeyFingerprintDisplay}",
        icon = "devices",
    )
    PairingGroup(prefix) {
        Text(
            when {
                pinAvailable && !initiator -> "等待另一台设备输入 PIN"
                session.state == PairingSessionState.PIN_AVAILABLE && !pinAvailable -> "PIN 已过期，请刷新配对请求"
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
                "此 PIN 还剩 ${((session.pinExpiresAt - now).coerceAtLeast(0) + 999) / 1000} 秒 · 按会话有效期更新",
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
                label = { Text("另一台设备显示的六位 PIN") },
                enabled = !busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            )
            ManagementAction("$prefix.submit", "验证 PIN", primary = true, enabled = !busy && pin.length == 6) {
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
                        "重试提交"
                    } else {
                        "刷新 PIN"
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
                    session.state.isTerminal -> "关闭"
                    initiator -> "取消配对"
                    else -> "拒绝请求"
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

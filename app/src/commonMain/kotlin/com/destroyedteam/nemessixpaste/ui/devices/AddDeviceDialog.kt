package com.destroyedteam.nemessixpaste.ui.devices

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.DialogProperties
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Add
import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.net.clientapi.SuccessResult
import com.destroyedteam.nemessixpaste.net.clientapi.SyncClientApi
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.sync.SyncManager
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4Coordinator
import com.destroyedteam.nemessixpaste.ui.LocalAppSizeValueState
import com.destroyedteam.nemessixpaste.ui.base.DialogActionButton
import com.destroyedteam.nemessixpaste.ui.base.DialogButtonType
import com.destroyedteam.nemessixpaste.ui.base.PortTextField
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.medium
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.small2XRoundedCornerShape
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.tiny2X
import com.destroyedteam.nemessixpaste.ui.theme.AppUISize.xLarge
import com.destroyedteam.nemessixpaste.utils.HostAndPort
import com.destroyedteam.nemessixpaste.utils.NetUtils
import com.destroyedteam.nemessixpaste.utils.buildUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.currentKoinScope
import org.koin.compose.koinInject

internal sealed interface ManualDeviceTarget {
    data class SignedInviteUri(
        val uri: String,
    ) : ManualDeviceTarget

    data class HostEndpoint(
        val host: String,
        val port: Int,
        val explicitPort: Boolean,
    ) : ManualDeviceTarget {
        fun urlHost(): String = if (host.contains(':') && !host.startsWith('[')) "[$host]" else host
    }
}

private val HOSTNAME_PATTERN = Regex("^[A-Za-z0-9](?:[A-Za-z0-9._-]{0,253}[A-Za-z0-9])?$")
private val IPV6_BODY_PATTERN = Regex("^[0-9A-Fa-f:.]+(?:%[A-Za-z0-9._-]+)?$")
private const val FIREWALL_BLOCKING_KEY = "check_if_there_is_a_firewall_or_antivirus_software_blocking_the_connection"

internal fun parseManualDeviceInput(
    rawAddress: String,
    fallbackPort: String,
): ManualDeviceTarget? {
    val trimmed = rawAddress.trim()
    if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null

    if (trimmed.startsWith("npp4://", ignoreCase = true)) {
        val body = trimmed.substring("npp4://".length)
        return if (body.isNotBlank()) ManualDeviceTarget.SignedInviteUri(trimmed) else null
    }

    // Reject arbitrary URL schemes or paths so only raw host/IP/IPv6/port inputs match.
    if (trimmed.contains("://") || trimmed.contains('/')) return null

    if (trimmed.startsWith('[')) {
        val closeIndex = trimmed.indexOf(']')
        if (closeIndex <= 1) return null
        val ipv6Body = trimmed.substring(1, closeIndex)
        if (!ipv6Body.contains(':') || !IPV6_BODY_PATTERN.matches(ipv6Body)) return null
        val remainder = trimmed.substring(closeIndex + 1)
        return when {
            remainder.isEmpty() -> {
                if (!NetUtils.isValidPort(fallbackPort)) return null
                ManualDeviceTarget.HostEndpoint(ipv6Body, fallbackPort.toInt(), explicitPort = false)
            }
            remainder.startsWith(':') -> {
                val portStr = remainder.substring(1)
                if (!NetUtils.isValidPort(portStr)) return null
                ManualDeviceTarget.HostEndpoint(ipv6Body, portStr.toInt(), explicitPort = true)
            }
            else -> null
        }
    }

    val colonCount = trimmed.count { it == ':' }
    if (colonCount > 1) {
        if (!IPV6_BODY_PATTERN.matches(trimmed)) return null
        if (!NetUtils.isValidPort(fallbackPort)) return null
        return ManualDeviceTarget.HostEndpoint(trimmed, fallbackPort.toInt(), explicitPort = false)
    }

    if (colonCount == 1) {
        val hostPart = trimmed.substringBefore(':')
        val portPart = trimmed.substringAfter(':')
        if (hostPart.isEmpty() || !isValidHostOrIp(hostPart) || !NetUtils.isValidPort(portPart)) return null
        return ManualDeviceTarget.HostEndpoint(hostPart, portPart.toInt(), explicitPort = true)
    }

    if (!isValidHostOrIp(trimmed) || !NetUtils.isValidPort(fallbackPort)) return null
    return ManualDeviceTarget.HostEndpoint(trimmed, fallbackPort.toInt(), explicitPort = false)
}

private fun isValidHostOrIp(host: String): Boolean = NetUtils.isValidIp(host) || HOSTNAME_PATTERN.matches(host)

private fun inputHasEmbeddedPortOrUri(rawAddress: String): Boolean {
    val trimmed = rawAddress.trim()
    if (trimmed.startsWith("npp4://", ignoreCase = true)) return true
    if (trimmed.startsWith('[')) {
        val closeIndex = trimmed.indexOf(']')
        return closeIndex > 1 && trimmed.length > closeIndex + 1 && trimmed[closeIndex + 1] == ':'
    }
    return trimmed.count { it == ':' } == 1
}

@Composable
fun AddDeviceDialog(onDismiss: () -> Unit) {
    val copywriter = koinInject<GlobalCopywriter>()
    val notificationManager = koinInject<NotificationManager>()
    val syncClientApi = koinInject<SyncClientApi>()
    val syncManager = koinInject<SyncManager>()
    val koinScope = currentKoinScope()
    val pairingV4Coordinator = remember(koinScope) { koinScope.getOrNull<PairingV4Coordinator>() }

    val appSizeValue = LocalAppSizeValueState.current
    val coroutineScope = rememberCoroutineScope()

    var addressInput by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("13129") }
    var isLoading by remember { mutableStateOf(false) }

    val isDiscoveryBlocked = rememberNetworkDiscoveryBlocked()

    val parsedTarget =
        remember(addressInput, port) {
            parseManualDeviceInput(addressInput, port)
        }
    val showPortField =
        remember(addressInput) {
            !inputHasEmbeddedPortOrUri(addressInput)
        }
    val isInputValid = parsedTarget != null

    AlertDialog(
        modifier = Modifier.width(appSizeValue.dialogWidth),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = tiny),
            ) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Add,
                    contentDescription = null,
                    modifier = Modifier.size(xLarge),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(modifier = Modifier.width(medium))
                Text(
                    text = copywriter.getText("add_device_manually"),
                    style = MaterialTheme.typography.headlineSmall,
                )
            }
        },
        text = {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = tiny),
                verticalArrangement = Arrangement.spacedBy(xLarge),
            ) {
                Text(
                    text = copywriter.getText("add_device_manually_desc"),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = MaterialTheme.typography.bodyMedium.lineHeight * 1.2f,
                )

                NetworkDiscoveryBlockedNotice()

                Column(verticalArrangement = Arrangement.spacedBy(medium)) {
                    Column(verticalArrangement = Arrangement.spacedBy(tiny2X)) {
                        Text(
                            text = copywriter.getText("pairing_v4_manual_label"),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        OutlinedTextField(
                            value = addressInput,
                            onValueChange = { addressInput = it },
                            placeholder = { Text(copywriter.getText("pairing_v4_manual_placeholder")) },
                            modifier = Modifier.fillMaxWidth().testTag("add-device.address"),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            shape = small2XRoundedCornerShape,
                        )
                    }

                    if (showPortField) {
                        PortTextField(
                            value = port,
                            onValueChange = { newValue -> port = newValue },
                            label = copywriter.getText("port"),
                            modifier = Modifier.fillMaxWidth().testTag("add-device.port"),
                        )
                    }
                }
            }
        },
        confirmButton = {
            DialogActionButton(
                text = copywriter.getText("confirm"),
                type = DialogButtonType.FILLED,
                enabled = isInputValid,
                isLoading = isLoading,
            ) {
                val target = parsedTarget ?: return@DialogActionButton
                isLoading = true
                coroutineScope.launch {
                    try {
                        when (target) {
                            is ManualDeviceTarget.SignedInviteUri -> {
                                if (pairingV4Coordinator != null) {
                                    val outcome = pairingV4Coordinator.joinPeer(inviteUri = target.uri)
                                    if (outcome.paired ||
                                        outcome.pendingApproval ||
                                        outcome.requiresMergeConfirmation
                                    ) {
                                        onDismiss()
                                    } else {
                                        isLoading = false
                                        notificationManager.sendNotification(
                                            title = { it.getText("addition_failed") },
                                            message = { cw ->
                                                outcome.message.takeIf { it.isNotBlank() }
                                                    ?: cw.getText("pairing_v4_error_invalid_invite")
                                            },
                                            messageType = MessageType.Error,
                                        )
                                    }
                                } else {
                                    isLoading = false
                                    notificationManager.sendNotification(
                                        title = { it.getText("addition_failed") },
                                        message = { it.getText("pairing_v4_error_invalid_invite") },
                                        messageType = MessageType.Error,
                                    )
                                }
                            }
                            is ManualDeviceTarget.HostEndpoint -> {
                                val hostAndPort = HostAndPort(target.urlHost(), target.port)
                                val result = syncClientApi.syncInfo { buildUrl(hostAndPort) }

                                if (result is SuccessResult) {
                                    val syncInfo = result.getResult<SyncInfo>()
                                    syncManager.updateSyncInfo(syncInfo)
                                    onDismiss()
                                } else {
                                    isLoading = false
                                    if (!isDiscoveryBlocked.value) {
                                        notificationManager.sendNotification(
                                            title = { it.getText("addition_failed") },
                                            message = { cw ->
                                                val line1 = cw.getText("please_check_if_the_ip_and_port_are_correct")
                                                val line2 = cw.getText(FIREWALL_BLOCKING_KEY)
                                                "1. $line1\n2. $line2"
                                            },
                                            messageType = MessageType.Error,
                                        )
                                    }
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        isLoading = false
                        notificationManager.sendNotification(
                            title = { it.getText("addition_failed") },
                            message = { it.getText("please_check_if_the_ip_and_port_are_correct") },
                            messageType = MessageType.Error,
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(copywriter.getText("cancel"))
            }
        },
    )
}

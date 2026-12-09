package com.destroyedteam.nemessixpaste.ui.management

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.syncv4.contracts.PairingV4Beacon
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4JoinOutcome
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4WorkbenchState
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

/** Compatibility entry point retained for existing management navigation and tests. */
@Composable
fun ManagementPairingPane(modifier: Modifier = Modifier) {
    ManagementAddDeviceContent(modifier = modifier)
}

internal fun resolveSelectedBeacon(
    beacons: List<PairingV4Beacon>,
    selectedId: String?,
): PairingV4Beacon? =
    when {
        beacons.isEmpty() -> null
        beacons.size == 1 -> beacons.first()
        else -> beacons.firstOrNull { it.deviceId == selectedId } ?: beacons.first()
    }

internal fun formatPairingPin(pin: String?): String {
    val digits = pin?.filter(Char::isDigit).orEmpty()
    return if (digits.length == 6) digits.chunked(3).joinToString(" ") else "--- ---"
}

internal fun formatSixDigitPin(pin: String?): String = formatPairingPin(pin)

internal fun normalizeManualEndpoint(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("npp4://", ignoreCase = true)
    ) {
        return trimmed
    }
    return if (!trimmed.startsWith("[") && trimmed.count { it == ':' } >= 2) "[$trimmed]" else trimmed
}

internal fun formatPairingCountdown(remainingMs: Long): String {
    val totalSeconds = ((remainingMs.coerceAtLeast(0L) + 999L) / 1000L).toInt()
    return "${totalSeconds / 60}:${(totalSeconds % 60).toString().padStart(2, '0')}"
}

internal fun resolvePairingV4ErrorText(
    state: PairingV4WorkbenchState,
    joinOutcome: PairingV4JoinOutcome?,
    copywriter: GlobalCopywriter,
): String? {
    val code = joinOutcome?.takeIf { !it.paired }?.errorCode ?: state.lastErrorCode
    val fallback = joinOutcome?.takeIf { !it.paired }?.message ?: state.lastErrorMessage
    if (code == null && fallback.isNullOrBlank()) return null
    return when (code?.uppercase()) {
        "INVALID_PIN", "PAIRING_INVALID_PIN" ->
            copywriter.getText("pairing_v4_error_invalid_pin", state.remainingPinAttempts.toString())
        "PIN_ROTATED", "PAIRING_PIN_ROTATED" -> copywriter.getText("pairing_v4_error_pin_rotated")
        "RATE_LIMITED", "PAIRING_RATE_LIMITED" -> copywriter.getText("pairing_v4_error_rate_limited")
        "WINDOW_LOCKED", "PAIRING_WINDOW_LOCKED" -> copywriter.getText("pairing_v4_error_window_locked")
        "INVALID_INVITE", "PAIRING_INVALID_INVITE" -> copywriter.getText("pairing_v4_error_invalid_invite")
        "INVITE_CONSUMED", "PAIRING_INVITE_CONSUMED" -> copywriter.getText("pairing_v4_error_invite_consumed")
        "APPROVAL_BUSY", "PAIRING_APPROVAL_BUSY" -> copywriter.getText("pairing_v4_error_approval_busy")
        else -> fallback?.takeIf(String::isNotBlank)
    }
}

internal fun copyTextToDesktopClipboard(text: String): Boolean =
    runCatching {
        if (!GraphicsEnvironment.isHeadless()) {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
            true
        } else {
            false
        }
    }.getOrDefault(false)

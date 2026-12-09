package com.destroyedteam.nemessixpaste.secure

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class SecureStorageMode {
    OS_KEYCHAIN,
    WINDOWS_DPAPI,
    LINUX_SECRET_SERVICE,
    LINUX_FILE_0600_FALLBACK,
}

data class SecureStorageNotice(
    val mode: SecureStorageMode,
    val corruptBackupPath: String? = null,
    val requiresRecoveryPrompt: Boolean = false,
    val detail: String? = null,
)

/**
 * Tracks OS secure-storage posture and corruption-backup recovery notices (RFC-004 §2.1 / F2).
 *
 * When a persisted `secure.data` (or v4 key store) fails decryption/decoding, factories must
 * NEVER silently delete the file — they preserve `*.corrupt.<ts>.bak` and report it here so
 * the UI/CLI surfaces a recovery & re-pair banner.
 */
object SecureStorageStatusRegistry {
    private val _notice = MutableStateFlow<SecureStorageNotice?>(null)
    val notice: StateFlow<SecureStorageNotice?> = _notice.asStateFlow()

    fun report(notice: SecureStorageNotice) {
        _notice.value = notice
    }

    fun clear() {
        _notice.value = null
    }

    fun corruptBackupFileName(
        baseName: String,
        timestampMs: Long,
    ): String = "$baseName.corrupt.$timestampMs.bak"
}

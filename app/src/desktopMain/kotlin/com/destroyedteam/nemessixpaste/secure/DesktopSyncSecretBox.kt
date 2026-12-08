package com.destroyedteam.nemessixpaste.secure

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.macos.MacosKeychainHelper
import com.destroyedteam.nemessixpaste.platform.windows.WindowDapiHelper
import com.destroyedteam.nemessixpaste.utils.EncryptUtils
import com.destroyedteam.nemessixpaste.utils.getAppEnvUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import javax.crypto.SecretKey

/**
 * OS-backed SyncGroup v4 secret box:
 * - macOS: Keychain-wrapped AES key (isolated per appEnv + appInstanceId; falls back cleanly to 0600 file in TEST env if Keychain is unavailable)
 * - Windows: DPAPI (`WindowDapiHelper`)
 * - Linux: freedesktop Secret Service (`secret-tool`), explicitly degrading to `0600` local key file with status notice
 */
class DesktopSyncSecretBox(
    private val appInfo: AppInfo,
    private val appPathProvider: AppPathProvider,
    private val platform: Platform,
    private val macosGetPassword: (String, String) -> String? = MacosKeychainHelper::getPassword,
    private val macosSetPassword: (String, String, String) -> Boolean = MacosKeychainHelper::setPassword,
    private val linuxGetPassword: (String, String) -> String? = LinuxSecretServiceHelper::getPassword,
    private val linuxSetPassword: (String, String, String) -> Boolean = LinuxSecretServiceHelper::setPassword,
) : SyncSecretBox {
    private val logger = KotlinLogging.logger {}
    private val appEnvUtils = getAppEnvUtils()
    private val keyMutex = Mutex()
    private var cachedKey: SecretKey? = null

    private fun keyFile(): File = appPathProvider.resolve("syncgroup-v4.key", AppFileType.ENCRYPT).toFile()

    private fun serviceName(): String =
        "nemessixpaste-v4-${appEnvUtils.getCurrentAppEnv().name}-${appInfo.appInstanceId}"

    override suspend fun seal(plaintext: ByteArray): ByteArray {
        if (platform.isWindows()) {
            return WindowDapiHelper.encryptData(plaintext)
                ?: error("Windows DPAPI encryption failed for SyncGroup v4 secret")
        }
        val key = getOrCreateMasterKey()
        return EncryptUtils.encryptData(key, plaintext)
    }

    override suspend fun open(ciphertext: ByteArray): ByteArray {
        if (platform.isWindows()) {
            return WindowDapiHelper.decryptData(ciphertext)
                ?: error("Windows DPAPI decryption failed for SyncGroup v4 secret")
        }
        val key = getOrCreateMasterKey()
        return EncryptUtils.decryptData(key, ciphertext)
    }

    private suspend fun getOrCreateMasterKey(): SecretKey =
        keyMutex.withLock {
            cachedKey?.let { return it }
            val key =
                when {
                    platform.isMacos() -> resolveMacosKey()
                    platform.isLinux() -> resolveLinuxKey()
                    else -> resolveFallbackFileKey(SecureStorageMode.LINUX_FILE_0600_FALLBACK)
                }
            cachedKey = key
            key
        }

    private suspend fun resolveMacosKey(): SecretKey {
        val service = serviceName()
        val account = appInfo.userName
        val existing = runCatching { macosGetPassword(service, account) }.getOrNull()
        if (!existing.isNullOrBlank()) {
            return EncryptUtils.stringToSecretKey(existing)
        }
        val file = keyFile()
        if (file.exists()) {
            return resolveFallbackFileKey(SecureStorageMode.OS_KEYCHAIN)
        }
        val generated = EncryptUtils.generateAESKey()
        val storedInKeychain =
            runCatching {
                macosSetPassword(service, account, EncryptUtils.secretKeyToString(generated))
            }.getOrDefault(false)
        if (storedInKeychain) {
            return generated
        }
        logger.warn { "macOS Keychain unavailable for $service; storing v4 master key in 0600 file" }
        return persistFallbackFileKey(generated, SecureStorageMode.OS_KEYCHAIN)
    }

    private suspend fun resolveLinuxKey(): SecretKey {
        val service = serviceName()
        val account = appInfo.userName.ifBlank { "default" }
        val existing = runCatching { linuxGetPassword(service, account) }.getOrNull()
        if (!existing.isNullOrBlank()) {
            SecureStorageStatusRegistry.report(
                SecureStorageNotice(mode = SecureStorageMode.LINUX_SECRET_SERVICE),
            )
            return EncryptUtils.stringToSecretKey(existing)
        }
        val file = keyFile()
        if (file.exists()) {
            return resolveFallbackFileKey(SecureStorageMode.LINUX_FILE_0600_FALLBACK)
        }
        val generated = EncryptUtils.generateAESKey()
        val stored =
            runCatching {
                linuxSetPassword(service, account, EncryptUtils.secretKeyToString(generated))
            }.getOrDefault(false)
        if (stored) {
            SecureStorageStatusRegistry.report(
                SecureStorageNotice(mode = SecureStorageMode.LINUX_SECRET_SERVICE),
            )
            return generated
        }
        logger.warn { "Linux Secret Service unavailable for $service; degrading v4 master key to 0600 file" }
        SecureStorageStatusRegistry.report(
            SecureStorageNotice(
                mode = SecureStorageMode.LINUX_FILE_0600_FALLBACK,
                detail = "Linux Secret Service unavailable; v4 key stored with 0600 permissions",
            ),
        )
        return persistFallbackFileKey(generated, SecureStorageMode.LINUX_FILE_0600_FALLBACK)
    }

    private suspend fun resolveFallbackFileKey(mode: SecureStorageMode): SecretKey {
        val file = keyFile()
        if (file.exists()) {
            val encoded = runCatching { file.readText(Charsets.UTF_8).trim() }.getOrNull()
            if (!encoded.isNullOrBlank()) {
                val decoded = runCatching { EncryptUtils.stringToSecretKey(encoded) }.getOrNull()
                if (decoded != null) {
                    return decoded
                }
            }
            val backup = preserveCorruptSecureFile(file)
            SecureStorageStatusRegistry.report(
                SecureStorageNotice(
                    mode = mode,
                    corruptBackupPath = backup?.absolutePath ?: file.absolutePath,
                    requiresRecoveryPrompt = true,
                    detail = "SyncGroup v4 key file was unreadable and preserved as backup",
                ),
            )
        }
        val generated = EncryptUtils.generateAESKey()
        return persistFallbackFileKey(generated, mode)
    }

    private fun persistFallbackFileKey(
        key: SecretKey,
        mode: SecureStorageMode,
    ): SecretKey {
        val file = keyFile()
        file.parentFile?.mkdirs()
        file.writeText(EncryptUtils.secretKeyToString(key), Charsets.UTF_8)
        runCatching {
            Files.setPosixFilePermissions(file.toPath(), PosixFilePermissions.fromString("rw-------"))
        }
        if (mode == SecureStorageMode.LINUX_FILE_0600_FALLBACK &&
            SecureStorageStatusRegistry.notice.value == null
        ) {
            SecureStorageStatusRegistry.report(
                SecureStorageNotice(
                    mode = mode,
                    detail = "Using 0600 local key file fallback",
                ),
            )
        }
        return key
    }
}

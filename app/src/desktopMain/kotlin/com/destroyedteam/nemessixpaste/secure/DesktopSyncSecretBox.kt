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
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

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
    private val secureRandom = SecureRandom()
    private val logger = KotlinLogging.logger {}
    private val appEnvUtils = getAppEnvUtils()
    private val keyMutex = Mutex()
    private var cachedKey: SecretKey? = null

    private fun keyFile(): File = appPathProvider.resolve("syncgroup-v4.key", AppFileType.ENCRYPT).toFile()

    private fun serviceName(): String =
        "nemessixpaste-v4-${appEnvUtils.getCurrentAppEnv().name}-${appInfo.appInstanceId}"

    private fun associatedData(): ByteArray =
        "nemessixpaste-v4-secret-box|${serviceName()}|${appInfo.userName}".encodeToByteArray()

    override suspend fun seal(plaintext: ByteArray): ByteArray {
        if (platform.isWindows()) {
            return WindowDapiHelper.encryptData(plaintext)
                ?: error("Windows DPAPI encryption failed for SyncGroup v4 secret")
        }
        val key = getOrCreateMasterKey()
        validateAes256Key(key)
        val iv = ByteArray(GCM_IV_BYTES).also(secureRandom::nextBytes)
        val cipher = Cipher.getInstance(GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(associatedData())
        val encrypted = cipher.doFinal(plaintext)
        return SYNC_SECRET_BOX_MAGIC + iv + encrypted
    }

    override suspend fun open(ciphertext: ByteArray): ByteArray {
        if (platform.isWindows()) {
            return WindowDapiHelper.decryptData(ciphertext)
                ?: error("Windows DPAPI decryption failed for SyncGroup v4 secret")
        }
        val key = getOrCreateMasterKey()
        validateAes256Key(key)
        require(ciphertext.size >= ENVELOPE_OVERHEAD) { "SyncGroup v4 secret box envelope is truncated" }
        require(ciphertext.copyOfRange(0, SYNC_SECRET_BOX_MAGIC.size).contentEquals(SYNC_SECRET_BOX_MAGIC)) {
            "SyncGroup v4 secret box envelope has an invalid magic/version"
        }
        val ivOffset = SYNC_SECRET_BOX_MAGIC.size
        val iv = ciphertext.copyOfRange(ivOffset, ivOffset + GCM_IV_BYTES)
        val encrypted = ciphertext.copyOfRange(ivOffset + GCM_IV_BYTES, ciphertext.size)
        val cipher = Cipher.getInstance(GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(associatedData())
        return cipher.doFinal(encrypted)
    }

    override suspend fun resetCorruptKeyAfterUserConfirmation() {
        keyMutex.withLock {
            cachedKey = null
            val freshKey = EncryptUtils.generateAESKey()
            val encoded = EncryptUtils.secretKeyToString(freshKey)
            val storedMode =
                when {
                    platform.isMacos() &&
                        runCatching {
                            macosSetPassword(serviceName(), appInfo.userName, encoded)
                        }.getOrDefault(false) -> SecureStorageMode.OS_KEYCHAIN
                    platform.isLinux() &&
                        runCatching {
                            linuxSetPassword(
                                serviceName(),
                                appInfo.userName.ifBlank { "default" },
                                encoded,
                            )
                        }.getOrDefault(false) -> SecureStorageMode.LINUX_SECRET_SERVICE
                    else -> {
                        persistFallbackFileKey(freshKey, SecureStorageMode.LINUX_FILE_0600_FALLBACK)
                        SecureStorageMode.LINUX_FILE_0600_FALLBACK
                    }
                }
            cachedKey = freshKey
            SecureStorageStatusRegistry.clear()
            logger.info { "Reset corrupt SyncGroup v4 secure storage using $storedMode" }
        }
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
            return runCatching { decodeAes256Key(existing) }.getOrElse { error ->
                throwCorruptKey(
                    keyFile(),
                    SecureStorageMode.OS_KEYCHAIN,
                    "macOS Keychain credential was malformed; recovery required",
                    error,
                )
            }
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
            return runCatching { decodeAes256Key(existing) }.getOrElse { error ->
                throwCorruptKey(
                    keyFile(),
                    SecureStorageMode.LINUX_SECRET_SERVICE,
                    "Linux Secret Service credential was malformed; recovery required",
                    error,
                )
            }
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
            val decoded =
                runCatching {
                    val encoded = file.readText(Charsets.UTF_8).trim()
                    require(encoded.isNotBlank()) { "empty key file" }
                    decodeAes256Key(encoded)
                }
            decoded.getOrNull()?.let { return it }
            throwCorruptKey(
                file,
                mode,
                "SyncGroup v4 key file was unreadable and preserved as backup",
                decoded.exceptionOrNull(),
            )
        }
        val generated = EncryptUtils.generateAESKey()
        return persistFallbackFileKey(generated, mode)
    }

    private fun decodeAes256Key(encoded: String): SecretKey {
        val key = EncryptUtils.stringToSecretKey(encoded)
        validateAes256Key(key)
        return key
    }

    private fun validateAes256Key(key: SecretKey) {
        require(key.algorithm.equals("AES", ignoreCase = true)) { "SyncGroup v4 key is not AES" }
        require(key.encoded.size == AES_256_BYTES) { "SyncGroup v4 key is not AES-256" }
    }

    private fun throwCorruptKey(
        file: File,
        mode: SecureStorageMode,
        detail: String,
        cause: Throwable?,
    ): Nothing {
        val backup = preserveCorruptSecureFile(file)
        val backupPath = backup?.absolutePath ?: file.absolutePath
        SecureStorageStatusRegistry.report(
            SecureStorageNotice(
                mode = mode,
                corruptBackupPath = backupPath,
                requiresRecoveryPrompt = true,
                detail = detail,
            ),
        )
        throw CorruptSecureStorageException(backupPath, detail, cause)
    }

    private fun persistFallbackFileKey(
        key: SecretKey,
        mode: SecureStorageMode,
    ): SecretKey {
        val file = keyFile()
        writeSecretFileAtomic0600(
            file.toPath(),
            EncryptUtils.secretKeyToString(key).encodeToByteArray(),
        )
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

    private companion object {
        const val AES_256_BYTES = 32
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128
        const val GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        val SYNC_SECRET_BOX_MAGIC =
            byteArrayOf('N'.code.toByte(), 'P'.code.toByte(), 'G'.code.toByte(), 'M'.code.toByte(), 1)
        const val ENVELOPE_OVERHEAD = 5 + GCM_IV_BYTES + 16
    }
}

internal fun writeSecretFileAtomic0600(
    target: Path,
    bytes: ByteArray,
) {
    val parent = requireNotNull(target.parent) { "Secret file target must have a parent directory" }
    Files.createDirectories(parent)
    val posixAttribute =
        if (Files.getFileAttributeView(parent, PosixFileAttributeView::class.java) != null) {
            PosixFilePermissions.asFileAttribute(
                PosixFilePermissions.fromString("rw-------"),
            )
        } else {
            null
        }
    val temporary =
        if (posixAttribute != null) {
            Files.createTempFile(parent, ".np-sec-", ".tmp", posixAttribute)
        } else {
            Files.createTempFile(parent, ".np-sec-", ".tmp")
        }
    try {
        Files.write(temporary, bytes)
        try {
            Files.move(
                temporary,
                target,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
        }
    } finally {
        Files.deleteIfExists(temporary)
    }
}

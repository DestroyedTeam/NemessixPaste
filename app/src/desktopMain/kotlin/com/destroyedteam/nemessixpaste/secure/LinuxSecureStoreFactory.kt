package com.destroyedteam.nemessixpaste.secure

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.db.secure.SecureIO
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.presist.FilePersist
import com.destroyedteam.nemessixpaste.utils.CryptographyUtils
import com.destroyedteam.nemessixpaste.utils.EncryptUtils
import com.destroyedteam.nemessixpaste.utils.getAppEnvUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private val LINUX_SECRET_SERVICE_MAGIC_V1 =
    byteArrayOf('N'.code.toByte(), 'P'.code.toByte(), 'S'.code.toByte(), 'S'.code.toByte(), 1)
private val LINUX_SECRET_SERVICE_MAGIC_V2 =
    byteArrayOf('N'.code.toByte(), 'P'.code.toByte(), 'S'.code.toByte(), 'S'.code.toByte(), 2)

class LinuxSecureStoreFactory(
    appPathProvider: AppPathProvider,
    private val secureKeyPairSerializer: SecureKeyPairSerializer,
    private val secureIO: SecureIO,
    private val secretServiceGet: (String, String) -> String? = LinuxSecretServiceHelper::getPassword,
    private val secretServiceSet: (String, String, String) -> Boolean = LinuxSecretServiceHelper::setPassword,
) : SecureStoreFactory {

    private val logger = KotlinLogging.logger {}
    private val appEnvUtils = getAppEnvUtils()
    private val secureDataDirectory: Path =
        requireNotNull(appPathProvider.resolve("secure.data", AppFileType.ENCRYPT).parent)
            .toNioPath()
            .toAbsolutePath()
            .normalize()
    private val profileHash =
        MessageDigest
            .getInstance("SHA-256")
            .digest(secureDataDirectory.toString().encodeToByteArray())
            .take(PROFILE_HASH_BYTES / 2)
            .joinToString("") { "%02x".format(it) }

    private val filePersist =
        FilePersist.createOneFilePersist(
            appPathProvider.resolve("secure.data", AppFileType.ENCRYPT),
        )

    private fun secretServiceName(): String = "nemessixpaste-linux-${appEnvUtils.getCurrentAppEnv().name}-$profileHash"

    private fun secretAccountName(): String = System.getProperty("user.name").orEmpty().ifBlank { "default" }

    override fun createSecureStore(): SecureStore =
        runBlocking {
            val file = filePersist.path.toFile()
            val service = secretServiceName()
            val account = secretAccountName()

            if (file.exists()) {
                logger.info { "Found secureKeyPair encrypt file" }
                filePersist.readBytes()?.let { rawBytes ->
                    val decoded = decodeExistingBytes(rawBytes, service, account)
                    if (decoded != null) {
                        return@runBlocking GeneralSecureStore(decoded.first, secureKeyPairSerializer, secureIO).also {
                            SecureStorageStatusRegistry.report(
                                SecureStorageNotice(
                                    mode = decoded.second,
                                    detail =
                                        if (decoded.second == SecureStorageMode.LINUX_FILE_0600_FALLBACK) {
                                            "Linux Secret Service unavailable; using 0600 file permissions"
                                        } else {
                                            null
                                        },
                                ),
                            )
                        }
                    }
                }
                val backup = preserveCorruptSecureFile(file)
                logger.warn {
                    "Preserved unreadable Linux secure.data at ${backup?.absolutePath ?: file.absolutePath} " +
                        "instead of deleting; recovery/re-pair prompt required"
                }
                SecureStorageStatusRegistry.report(
                    SecureStorageNotice(
                        mode = SecureStorageMode.LINUX_FILE_0600_FALLBACK,
                        corruptBackupPath = backup?.absolutePath ?: file.absolutePath,
                        requiresRecoveryPrompt = true,
                        detail = "Linux secure.data could not be decoded; original preserved as backup",
                    ),
                )
                return@runBlocking ephemeralRecoveryStore()
            } else {
                logger.info { "Not found secureKeyPair encrypt file" }
            }

            logger.info { "Generate secureKeyPair" }
            val secureKeyPair = CryptographyUtils.generateSecureKeyPair()
            val data = secureKeyPairSerializer.encodeSecureKeyPair(secureKeyPair)
            val persistedWithSecretService = persistWithSecretService(data, service, account)
            if (!persistedWithSecretService) {
                writeSecretFileAtomic0600(filePersist.path.toNioPath(), data)
                SecureStorageStatusRegistry.report(
                    SecureStorageNotice(
                        mode = SecureStorageMode.LINUX_FILE_0600_FALLBACK,
                        requiresRecoveryPrompt =
                            SecureStorageStatusRegistry.notice.value?.requiresRecoveryPrompt == true,
                        corruptBackupPath = SecureStorageStatusRegistry.notice.value?.corruptBackupPath,
                        detail = "Linux Secret Service daemon unavailable; degraded to 0600 file permissions",
                    ),
                )
            } else {
                val prev = SecureStorageStatusRegistry.notice.value
                SecureStorageStatusRegistry.report(
                    SecureStorageNotice(
                        mode = SecureStorageMode.LINUX_SECRET_SERVICE,
                        corruptBackupPath = prev?.corruptBackupPath,
                        requiresRecoveryPrompt = prev?.requiresRecoveryPrompt == true,
                    ),
                )
            }
            GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
        }

    fun resetCorruptStoreAfterUserConfirmation(): SecureStore =
        runBlocking {
            val service = secretServiceName()
            val account = secretAccountName()
            val secureKeyPair = CryptographyUtils.generateSecureKeyPair()
            val data = secureKeyPairSerializer.encodeSecureKeyPair(secureKeyPair)
            val secretKey = EncryptUtils.generateAESKey()
            val encodedKey = EncryptUtils.secretKeyToString(secretKey)
            val storedInSecretService =
                runCatching { secretServiceSet(service, account, encodedKey) }.getOrDefault(false)
            val mode =
                if (storedInSecretService) {
                    val encrypted = encryptSecretServiceV2(secretKey, data, service, account)
                    val wrapped = ByteArray(LINUX_SECRET_SERVICE_MAGIC_V2.size + encrypted.size)
                    LINUX_SECRET_SERVICE_MAGIC_V2.copyInto(wrapped, 0)
                    encrypted.copyInto(wrapped, LINUX_SECRET_SERVICE_MAGIC_V2.size)
                    writeSecretFileAtomic0600(filePersist.path.toNioPath(), wrapped)
                    SecureStorageMode.LINUX_SECRET_SERVICE
                } else {
                    writeSecretFileAtomic0600(filePersist.path.toNioPath(), data)
                    SecureStorageMode.LINUX_FILE_0600_FALLBACK
                }
            SecureStorageStatusRegistry.clear()
            SecureStorageStatusRegistry.report(SecureStorageNotice(mode = mode))
            GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
        }

    private suspend fun decodeExistingBytes(
        rawBytes: ByteArray,
        service: String,
        account: String,
    ): Pair<SecureKeyPair, SecureStorageMode>? {
        val isV1 = hasMagic(rawBytes, LINUX_SECRET_SERVICE_MAGIC_V1)
        val isV2 = hasMagic(rawBytes, LINUX_SECRET_SERVICE_MAGIC_V2)
        return if (isV1 || isV2) {
            runCatching {
                val password = secretServiceGet(service, account) ?: return null
                val secretKey = decodeAes256Key(password)
                val decrypted =
                    if (isV2) {
                        decryptSecretServiceV2(secretKey, rawBytes, service, account)
                    } else {
                        val ciphertext = rawBytes.copyOfRange(LINUX_SECRET_SERVICE_MAGIC_V1.size, rawBytes.size)
                        EncryptUtils.decryptData(secretKey, ciphertext)
                    }
                secureKeyPairSerializer.decodeSecureKeyPair(decrypted) to SecureStorageMode.LINUX_SECRET_SERVICE
            }.onFailure { e ->
                logger.error(e) { "Failed to decrypt Linux Secret Service wrapped secureKeyPair" }
            }.getOrNull()
        } else {
            runCatching {
                secureKeyPairSerializer.decodeSecureKeyPair(rawBytes) to SecureStorageMode.LINUX_FILE_0600_FALLBACK
            }.onFailure { e ->
                logger.error(e) { "Failed to read Linux 0600 secureKeyPair" }
            }.getOrNull()
        }
    }

    private suspend fun ephemeralRecoveryStore(): SecureStore {
        val secureKeyPair = CryptographyUtils.generateSecureKeyPair()
        return GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
    }

    private suspend fun persistWithSecretService(
        plaintext: ByteArray,
        service: String,
        account: String,
    ): Boolean =
        runCatching {
            val existing = secretServiceGet(service, account)
            val secretKey =
                existing?.let { decodeAes256Key(it) } ?: run {
                    val generated = EncryptUtils.generateAESKey()
                    if (!secretServiceSet(service, account, EncryptUtils.secretKeyToString(generated))) {
                        return false
                    }
                    generated
                }
            val encrypted = encryptSecretServiceV2(secretKey, plaintext, service, account)
            val wrapped = ByteArray(LINUX_SECRET_SERVICE_MAGIC_V2.size + encrypted.size)
            LINUX_SECRET_SERVICE_MAGIC_V2.copyInto(wrapped, 0)
            encrypted.copyInto(wrapped, LINUX_SECRET_SERVICE_MAGIC_V2.size)
            writeSecretFileAtomic0600(filePersist.path.toNioPath(), wrapped)
            true
        }.getOrDefault(false)

    private fun decodeAes256Key(encoded: String): SecretKey {
        val key = EncryptUtils.stringToSecretKey(encoded)
        require(key.algorithm.equals("AES", ignoreCase = true)) { "Linux secure-store key is not AES" }
        require(key.encoded.size == AES_256_BYTES) { "Linux secure-store key is not AES-256" }
        return key
    }

    private fun hasMagic(
        bytes: ByteArray,
        magic: ByteArray,
    ): Boolean = bytes.size >= magic.size && magic.indices.all { bytes[it] == magic[it] }

    private fun secretServiceAad(
        service: String,
        account: String,
    ): ByteArray = "nemessixpaste-linux-secure-store|$service|$account".encodeToByteArray()

    private fun encryptSecretServiceV2(
        key: SecretKey,
        plaintext: ByteArray,
        service: String,
        account: String,
    ): ByteArray {
        val iv = ByteArray(GCM_IV_BYTES).also { java.security.SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance(GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(secretServiceAad(service, account))
        return iv + cipher.doFinal(plaintext)
    }

    private fun decryptSecretServiceV2(
        key: SecretKey,
        wrapped: ByteArray,
        service: String,
        account: String,
    ): ByteArray {
        val payloadOffset = LINUX_SECRET_SERVICE_MAGIC_V2.size
        require(wrapped.size >= payloadOffset + GCM_IV_BYTES + GCM_TAG_BYTES) {
            "Linux Secret Service secure.data envelope is truncated"
        }
        val iv = wrapped.copyOfRange(payloadOffset, payloadOffset + GCM_IV_BYTES)
        val ciphertext = wrapped.copyOfRange(payloadOffset + GCM_IV_BYTES, wrapped.size)
        val cipher = Cipher.getInstance(GCM_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(secretServiceAad(service, account))
        return cipher.doFinal(ciphertext)
    }

    private companion object {
        const val AES_256_BYTES = 32
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128
        const val GCM_TAG_BYTES = GCM_TAG_BITS / 8
        const val GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        const val PROFILE_HASH_BYTES = 16
    }
}

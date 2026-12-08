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
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

private val LINUX_SECRET_SERVICE_MAGIC =
    byteArrayOf('N'.code.toByte(), 'P'.code.toByte(), 'S'.code.toByte(), 'S'.code.toByte(), 1)

class LinuxSecureStoreFactory(
    appPathProvider: AppPathProvider,
    private val secureKeyPairSerializer: SecureKeyPairSerializer,
    private val secureIO: SecureIO,
    private val secretServiceGet: (String, String) -> String? = LinuxSecretServiceHelper::getPassword,
    private val secretServiceSet: (String, String, String) -> Boolean = LinuxSecretServiceHelper::setPassword,
) : SecureStoreFactory {

    private val logger = KotlinLogging.logger {}
    private val appEnvUtils = getAppEnvUtils()

    private val filePersist =
        FilePersist.createOneFilePersist(
            appPathProvider.resolve("secure.data", AppFileType.ENCRYPT),
        )

    private fun secretServiceName(): String = "nemessixpaste-linux-${appEnvUtils.getCurrentAppEnv().name}"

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
            } else {
                logger.info { "Not found secureKeyPair encrypt file" }
            }

            logger.info { "Generate secureKeyPair" }
            val secureKeyPair = CryptographyUtils.generateSecureKeyPair()
            val data = secureKeyPairSerializer.encodeSecureKeyPair(secureKeyPair)
            val persistedWithSecretService = persistWithSecretService(data, service, account)
            if (!persistedWithSecretService) {
                filePersist.saveBytes(data)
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
            val permissions = PosixFilePermissions.fromString("rw-------")
            runCatching {
                Files.setPosixFilePermissions(filePersist.path.toNioPath(), permissions)
            }
            GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
        }

    private suspend fun decodeExistingBytes(
        rawBytes: ByteArray,
        service: String,
        account: String,
    ): Pair<SecureKeyPair, SecureStorageMode>? {
        val isWrapped =
            rawBytes.size > LINUX_SECRET_SERVICE_MAGIC.size &&
                LINUX_SECRET_SERVICE_MAGIC.indices.all { rawBytes[it] == LINUX_SECRET_SERVICE_MAGIC[it] }
        return if (isWrapped) {
            runCatching {
                val password = secretServiceGet(service, account) ?: return null
                val secretKey = EncryptUtils.stringToSecretKey(password)
                val ciphertext = rawBytes.copyOfRange(LINUX_SECRET_SERVICE_MAGIC.size, rawBytes.size)
                val decrypted = EncryptUtils.decryptData(secretKey, ciphertext)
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

    private suspend fun persistWithSecretService(
        plaintext: ByteArray,
        service: String,
        account: String,
    ): Boolean =
        runCatching {
            val existing = secretServiceGet(service, account)
            val secretKey =
                existing?.let { EncryptUtils.stringToSecretKey(it) } ?: run {
                    val generated = EncryptUtils.generateAESKey()
                    if (!secretServiceSet(service, account, EncryptUtils.secretKeyToString(generated))) {
                        return false
                    }
                    generated
                }
            val encrypted = EncryptUtils.encryptData(secretKey, plaintext)
            val wrapped = ByteArray(LINUX_SECRET_SERVICE_MAGIC.size + encrypted.size)
            LINUX_SECRET_SERVICE_MAGIC.copyInto(wrapped, 0)
            encrypted.copyInto(wrapped, LINUX_SECRET_SERVICE_MAGIC.size)
            filePersist.saveBytes(wrapped)
            true
        }.getOrDefault(false)
}

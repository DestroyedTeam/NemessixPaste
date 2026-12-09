package com.destroyedteam.nemessixpaste.secure

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.db.secure.SecureIO
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.platform.windows.WindowDapiHelper
import com.destroyedteam.nemessixpaste.presist.FilePersist
import com.destroyedteam.nemessixpaste.utils.CryptographyUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.runBlocking

class WindowsSecureStoreFactory(
    appPathProvider: AppPathProvider,
    private val secureKeyPairSerializer: SecureKeyPairSerializer,
    private val secureIO: SecureIO,
    private val encryptData: (ByteArray) -> ByteArray? = { WindowDapiHelper.encryptData(it) },
    private val decryptData: (ByteArray) -> ByteArray? = { WindowDapiHelper.decryptData(it) },
) : SecureStoreFactory {
    private val logger = KotlinLogging.logger {}

    private val filePersist =
        FilePersist.createOneFilePersist(
            appPathProvider.resolve("secure.data", AppFileType.ENCRYPT),
        )

    override fun createSecureStore(): SecureStore =
        runBlocking {
            val file = filePersist.path.toFile()
            if (file.exists()) {
                logger.info { "Found secureKeyPair encrypt file" }
                val resolved =
                    runCatching {
                        val rawBytes = filePersist.readBytes()
                        val decrypted = rawBytes?.let(decryptData)
                        decrypted?.let { byteArray ->
                            val secureKeyPair = secureKeyPairSerializer.decodeSecureKeyPair(byteArray)
                            GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
                        }
                    }.onFailure { e ->
                        logger.error(e) { "Failed to decrypt secureKeyPair" }
                    }.getOrNull()

                if (resolved != null) {
                    SecureStorageStatusRegistry.report(
                        SecureStorageNotice(mode = SecureStorageMode.WINDOWS_DPAPI),
                    )
                    return@runBlocking resolved
                }

                val backup = preserveCorruptSecureFile(file)
                logger.warn {
                    "Preserved unreadable Windows secure.data at ${backup?.absolutePath ?: file.absolutePath} " +
                        "instead of deleting; user recovery/re-pair prompt required"
                }
                SecureStorageStatusRegistry.report(
                    SecureStorageNotice(
                        mode = SecureStorageMode.WINDOWS_DPAPI,
                        corruptBackupPath = backup?.absolutePath ?: file.absolutePath,
                        requiresRecoveryPrompt = true,
                        detail = "Windows DPAPI secure.data could not be decrypted; original preserved as backup",
                    ),
                )
                return@runBlocking ephemeralRecoveryStore()
            } else {
                logger.info { "Not found secureKeyPair encrypt file" }
            }

            logger.info { "Generate secureKeyPair" }
            persistFreshStore()
        }

    fun resetCorruptStoreAfterUserConfirmation(): SecureStore =
        runBlocking {
            val file = filePersist.path.toFile()
            if (file.exists()) {
                preserveCorruptSecureFile(file)
            }
            logger.info { "Resetting Windows secureKeyPair after user confirmation" }
            persistFreshStore()
        }

    private suspend fun persistFreshStore(): SecureStore {
        val secureKeyPair = CryptographyUtils.generateSecureKeyPair()
        val data = secureKeyPairSerializer.encodeSecureKeyPair(secureKeyPair)
        val encrypted =
            encryptData(data)
                ?: throw IllegalStateException("DPAPI encryption failed — cannot persist secure key pair")
        filePersist.saveBytes(encrypted)
        SecureStorageStatusRegistry.clear()
        SecureStorageStatusRegistry.report(
            SecureStorageNotice(mode = SecureStorageMode.WINDOWS_DPAPI),
        )
        return GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
    }

    private suspend fun ephemeralRecoveryStore(): SecureStore {
        val secureKeyPair = CryptographyUtils.generateSecureKeyPair()
        return GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
    }
}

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
                filePersist.readBytes()?.let {
                    runCatching {
                        val decryptData = WindowDapiHelper.decryptData(it)
                        decryptData?.let { byteArray ->
                            val secureKeyPair = secureKeyPairSerializer.decodeSecureKeyPair(byteArray)
                            return@runBlocking GeneralSecureStore(
                                secureKeyPair,
                                secureKeyPairSerializer,
                                secureIO,
                            )
                        }
                    }.onFailure { e ->
                        logger.error(e) { "Failed to decrypt secureKeyPair" }
                    }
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
            } else {
                logger.info { "Not found secureKeyPair encrypt file" }
                SecureStorageStatusRegistry.report(
                    SecureStorageNotice(mode = SecureStorageMode.WINDOWS_DPAPI),
                )
            }

            logger.info { "Generate secureKeyPair" }
            val secureKeyPair = CryptographyUtils.generateSecureKeyPair()
            val data = secureKeyPairSerializer.encodeSecureKeyPair(secureKeyPair)
            val encryptData =
                WindowDapiHelper.encryptData(data)
                    ?: throw IllegalStateException("DPAPI encryption failed — cannot persist secure key pair")
            filePersist.saveBytes(encryptData)
            GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
        }
}

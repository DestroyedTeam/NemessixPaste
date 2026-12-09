package com.destroyedteam.nemessixpaste.secure

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.db.secure.SecureIO
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import com.destroyedteam.nemessixpaste.platform.macos.MacosKeychainHelper
import com.destroyedteam.nemessixpaste.presist.FilePersist
import com.destroyedteam.nemessixpaste.utils.CryptographyUtils
import com.destroyedteam.nemessixpaste.utils.EncryptUtils
import com.destroyedteam.nemessixpaste.utils.getAppEnvUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal const val NEMESSIXPASTE_KEYCHAIN_SERVICE_PREFIX = "nemessixpaste-"

internal fun resolveKeychainPassword(
    service: String,
    account: String,
    getPassword: (String, String) -> String?,
): String? = getPassword(service, account)

internal suspend fun <T> resolveKeychainValue(
    service: String,
    account: String,
    getPassword: (String, String) -> String?,
    resolvePassword: suspend (String, String) -> T?,
): Triple<String, String, T>? {
    val password = getPassword(service, account) ?: return null
    val value = resolvePassword(service, password) ?: return null
    return Triple(service, password, value)
}

class MacosSecureStoreFactory(
    private val appInfo: AppInfo,
    appPathProvider: AppPathProvider,
    private val secureKeyPairSerializer: SecureKeyPairSerializer,
    private val secureIO: SecureIO,
    private val macosGetPassword: (String, String) -> String? = MacosKeychainHelper::getPassword,
    private val macosSetPassword: (String, String, String) -> Boolean = MacosKeychainHelper::setPassword,
) : SecureStoreFactory {

    private val logger = KotlinLogging.logger {}

    private val appEnvUtils = getAppEnvUtils()

    private val filePersist =
        FilePersist.createOneFilePersist(
            appPathProvider.resolve("secure.data", AppFileType.ENCRYPT),
        )

    private fun serviceName(): String {
        val serviceSuffix = "${appEnvUtils.getCurrentAppEnv().name}-${appInfo.appInstanceId}"
        return "$NEMESSIXPASTE_KEYCHAIN_SERVICE_PREFIX$serviceSuffix"
    }

    override fun createSecureStore(): SecureStore =
        runBlocking {
            val service = serviceName()
            val file = filePersist.path.toFile()
            val keychainPassword = runCatching { macosGetPassword(service, appInfo.userName) }.getOrNull()
            if (file.exists()) {
                logger.info { "Found secureKeyPair encrypt file" }
                val resolved =
                    runCatching {
                        val bytes = file.readBytes()
                        val password = requireNotNull(keychainPassword) { "macOS Keychain credential is missing" }
                        val secretKey = EncryptUtils.stringToSecretKey(password)
                        val decryptData = EncryptUtils.decryptData(secretKey, bytes)
                        val secureKeyPair = secureKeyPairSerializer.decodeSecureKeyPair(decryptData)
                        GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
                    }.onFailure { e ->
                        logger.warn(e) { "Existing macOS secure identity could not be unlocked" }
                    }.getOrNull()

                if (resolved != null) {
                    logger.info { "Unlocked the NemessixPaste secure identity" }
                    SecureStorageStatusRegistry.report(
                        SecureStorageNotice(mode = SecureStorageMode.OS_KEYCHAIN),
                    )
                    return@runBlocking resolved
                }

                return@runBlocking enterRecoveryMode(
                    file,
                    "macOS Keychain could not unlock secure.data; original and backup preserved",
                )
            } else {
                logger.info { "Not found secureKeyPair encrypt file" }
            }

            val secretKey =
                if (keychainPassword != null) {
                    logger.info { "Found NemessixPaste credential in keychain" }
                    runCatching {
                        EncryptUtils.stringToSecretKey(keychainPassword).also { key ->
                            check(key.encoded.size == 32) { "macOS Keychain credential is not AES-256" }
                        }
                    }.getOrElse { error ->
                        return@runBlocking enterRecoveryMode(
                            file = null,
                            detail = "macOS Keychain credential malformed; recovery required",
                            cause = error,
                        )
                    }
                } else {
                    logger.info { "NemessixPaste credential not found; creating it" }
                    val secretKey = EncryptUtils.generateAESKey()
                    val stored =
                        runCatching {
                            macosSetPassword(
                                service,
                                appInfo.userName,
                                EncryptUtils.secretKeyToString(secretKey),
                            )
                        }.getOrDefault(false)
                    if (!stored) {
                        SecureStorageStatusRegistry.report(
                            SecureStorageNotice(
                                mode = SecureStorageMode.OS_KEYCHAIN,
                                requiresRecoveryPrompt = true,
                                detail = "macOS Keychain credential could not be stored; recovery required",
                            ),
                        )
                    }
                    secretKey
                }

            persistStore(secretKey)
        }

    fun resetCorruptStoreAfterUserConfirmation(): SecureStore =
        runBlocking {
            val service = serviceName()
            val secureKeyPair = CryptographyUtils.generateSecureKeyPair()
            val secretKey = EncryptUtils.generateAESKey()
            val stored =
                runCatching {
                    macosSetPassword(
                        service,
                        appInfo.userName,
                        EncryptUtils.secretKeyToString(secretKey),
                    )
                }.getOrDefault(false)
            check(stored) { "macOS Keychain credential could not be stored during confirmed reset" }
            val data = secureKeyPairSerializer.encodeSecureKeyPair(secureKeyPair)
            filePersist.saveBytes(EncryptUtils.encryptData(secretKey, data))
            SecureStorageStatusRegistry.clear()
            GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
        }

    private suspend fun persistStore(secretKey: javax.crypto.SecretKey): SecureStore {
        val secureKeyPair = CryptographyUtils.generateSecureKeyPair()
        val data = secureKeyPairSerializer.encodeSecureKeyPair(secureKeyPair)
        filePersist.saveBytes(EncryptUtils.encryptData(secretKey, data))
        if (SecureStorageStatusRegistry.notice.value?.requiresRecoveryPrompt != true) {
            SecureStorageStatusRegistry.report(SecureStorageNotice(mode = SecureStorageMode.OS_KEYCHAIN))
        }
        return GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
    }

    private suspend fun enterRecoveryMode(
        file: File?,
        detail: String,
        cause: Throwable? = null,
    ): SecureStore {
        val backup = file?.let(::preserveCorruptFile)
        if (cause != null) {
            logger.warn(cause) { "Existing macOS secure storage is malformed; recovery required" }
        } else {
            logger.warn { "Existing macOS secure storage is malformed; recovery required" }
        }
        SecureStorageStatusRegistry.report(
            SecureStorageNotice(
                mode = SecureStorageMode.OS_KEYCHAIN,
                corruptBackupPath = backup?.absolutePath ?: file?.absolutePath,
                requiresRecoveryPrompt = true,
                detail = detail,
            ),
        )
        val ephemeralKeyPair = CryptographyUtils.generateSecureKeyPair()
        return GeneralSecureStore(ephemeralKeyPair, secureKeyPairSerializer, secureIO)
    }

    private fun preserveCorruptFile(file: File): File? {
        val backup =
            File(
                file.parentFile,
                SecureStorageStatusRegistry.corruptBackupFileName(file.name, System.currentTimeMillis()),
            )
        return runCatching {
            Files.copy(file.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
            backup
        }.getOrNull()
    }
}

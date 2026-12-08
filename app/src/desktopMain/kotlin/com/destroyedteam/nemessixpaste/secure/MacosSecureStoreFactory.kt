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

    override fun createSecureStore(): SecureStore =
        runBlocking {
            val serviceSuffix = "${appEnvUtils.getCurrentAppEnv().name}-${appInfo.appInstanceId}"
            val service = "$NEMESSIXPASTE_KEYCHAIN_SERVICE_PREFIX$serviceSuffix"
            val file = filePersist.path.toFile()
            val keychainPassword = runCatching { macosGetPassword(service, appInfo.userName) }.getOrNull()
            if (file.exists()) {
                logger.info { "Found secureKeyPair encrypt file" }
                val bytes = file.readBytes()
                val resolved =
                    resolveKeychainValue(
                        service = service,
                        account = appInfo.userName,
                        getPassword = { _, _ -> keychainPassword },
                    ) { candidateService, password ->
                        runCatching {
                            val secretKey = EncryptUtils.stringToSecretKey(password)
                            val decryptData = EncryptUtils.decryptData(secretKey, bytes)
                            val secureKeyPair = secureKeyPairSerializer.decodeSecureKeyPair(decryptData)
                            GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
                        }.onFailure { e ->
                            logger.warn(e) {
                                "Keychain credential from $candidateService could not decrypt the secure identity"
                            }
                        }.getOrNull()
                    }

                if (resolved != null) {
                    logger.info { "Unlocked the NemessixPaste secure identity" }
                    SecureStorageStatusRegistry.report(
                        SecureStorageNotice(mode = SecureStorageMode.OS_KEYCHAIN),
                    )
                    return@runBlocking resolved.third
                }

                val backup =
                    runCatching {
                        val bak =
                            java.io.File(
                                file.parentFile,
                                SecureStorageStatusRegistry.corruptBackupFileName(
                                    file.name,
                                    System.currentTimeMillis(),
                                ),
                            )
                        java.nio.file.Files.copy(
                            file.toPath(),
                            bak.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        )
                        bak
                    }.getOrNull()
                SecureStorageStatusRegistry.report(
                    SecureStorageNotice(
                        mode = SecureStorageMode.OS_KEYCHAIN,
                        corruptBackupPath = backup?.absolutePath ?: file.absolutePath,
                        requiresRecoveryPrompt = true,
                        detail = "macOS Keychain could not unlock secure.data; original and backup preserved",
                    ),
                )
                val malformedKeychain =
                    !keychainPassword.isNullOrBlank() &&
                        runCatching {
                            val key = EncryptUtils.stringToSecretKey(keychainPassword)
                            require(key.encoded.size == 32) { "macOS Keychain credential is not AES-256" }
                        }.isFailure
                if (!malformedKeychain) {
                    error(
                        "NemessixPaste could not unlock the existing secure identity; " +
                            "the encrypted file and keychain items were preserved",
                    )
                }
                reportMalformedKeychainCredential(
                    IllegalArgumentException("macOS Keychain credential is malformed"),
                )
            } else {
                logger.info { "Not found secureKeyPair encrypt file" }
            }

            logger.info { "Generate secureKeyPair" }
            val secureKeyPair = CryptographyUtils.generateSecureKeyPair()
            val data = secureKeyPairSerializer.encodeSecureKeyPair(secureKeyPair)
            val password =
                resolveKeychainPassword(
                    service = service,
                    account = appInfo.userName,
                    getPassword = macosGetPassword,
                )

            val secretKey =
                password?.let {
                    logger.info { "Found NemessixPaste credential in keychain" }
                    runCatching {
                        EncryptUtils.stringToSecretKey(it).also { key ->
                            check(key.encoded.size == 32) { "macOS Keychain credential is not AES-256" }
                        }
                    }.getOrElse { error ->
                        reportMalformedKeychainCredential(error)
                        null
                    }
                } ?: run {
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
            val encryptData = EncryptUtils.encryptData(secretKey, data)
            filePersist.saveBytes(encryptData)
            GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
        }

    private fun reportMalformedKeychainCredential(cause: Throwable) {
        logger.warn(cause) { "macOS Keychain credential malformed; recovery required" }
        SecureStorageStatusRegistry.report(
            SecureStorageNotice(
                mode = SecureStorageMode.OS_KEYCHAIN,
                requiresRecoveryPrompt = true,
                detail = "macOS Keychain credential malformed; recovery required",
            ),
        )
    }
}

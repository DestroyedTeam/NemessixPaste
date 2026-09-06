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
internal const val LEGACY_UPSTREAM_KEYCHAIN_SERVICE_PREFIX = "crosspaste-"

/**
 * Resolve the NemessixPaste credential, importing the legacy CrossPaste value
 * when this is the first launch after the product/data-directory migration.
 *
 * The legacy item is deliberately retained here. It is safe to remove only
 * after the new item has been read back and the encrypted identity has been
 * decrypted successfully; local cleanup performs that final step after a
 * verified launch.
 */
internal fun resolvePasswordWithLegacyMigration(
    primaryService: String,
    legacyService: String,
    account: String,
    getPassword: (String, String) -> String?,
    setPassword: (String, String, String) -> Boolean,
): String? {
    getPassword(primaryService, account)?.let { return it }

    val legacyPassword = getPassword(legacyService, account) ?: return null
    if (setPassword(primaryService, account, legacyPassword)) {
        val importedPassword = getPassword(primaryService, account)
        if (importedPassword == legacyPassword) return importedPassword
    }

    // Keep the current launch working even if importing the credential failed.
    // The legacy item remains intact, so a later launch can retry safely.
    return legacyPassword
}

internal suspend fun <T> resolveKeychainValueWithLegacyFallback(
    primaryService: String,
    legacyService: String,
    account: String,
    getPassword: (String, String) -> String?,
    resolvePassword: suspend (String, String) -> T?,
): Triple<String, String, T>? {
    getPassword(primaryService, account)?.let { password ->
        resolvePassword(primaryService, password)?.let { return Triple(primaryService, password, it) }
    }
    getPassword(legacyService, account)?.let { password ->
        resolvePassword(legacyService, password)?.let { return Triple(legacyService, password, it) }
    }
    return null
}

class MacosSecureStoreFactory(
    private val appInfo: AppInfo,
    appPathProvider: AppPathProvider,
    private val secureKeyPairSerializer: SecureKeyPairSerializer,
    private val secureIO: SecureIO,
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
            val legacyService = "$LEGACY_UPSTREAM_KEYCHAIN_SERVICE_PREFIX$serviceSuffix"
            val file = filePersist.path.toFile()
            if (file.exists()) {
                logger.info { "Found secureKeyPair encrypt file" }
                val bytes = file.readBytes()
                val resolved =
                    resolveKeychainValueWithLegacyFallback(
                        primaryService = service,
                        legacyService = legacyService,
                        account = appInfo.userName,
                        getPassword = MacosKeychainHelper::getPassword,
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
                    val (candidateService, candidatePassword, secureStore) = resolved
                    if (candidateService == legacyService) {
                        val imported =
                            MacosKeychainHelper.setPassword(service, appInfo.userName, candidatePassword) &&
                                MacosKeychainHelper.getPassword(service, appInfo.userName) == candidatePassword
                        if (imported) {
                            logger.info { "Migrated legacy credential to NemessixPaste keychain service" }
                        } else {
                            logger.warn {
                                "Could not persist migrated NemessixPaste credential; legacy item retained"
                            }
                        }
                    }
                    logger.info { "Unlocked the NemessixPaste secure identity" }
                    return@runBlocking secureStore
                }

                error(
                    "NemessixPaste could not unlock the existing secure identity; " +
                        "the encrypted file and keychain items were preserved",
                )
            } else {
                logger.info { "Not found secureKeyPair encrypt file" }
            }

            logger.info { "Generate secureKeyPair" }
            val secureKeyPair = CryptographyUtils.generateSecureKeyPair()
            val data = secureKeyPairSerializer.encodeSecureKeyPair(secureKeyPair)
            val password =
                resolvePasswordWithLegacyMigration(
                    primaryService = service,
                    legacyService = legacyService,
                    account = appInfo.userName,
                    getPassword = MacosKeychainHelper::getPassword,
                    setPassword = MacosKeychainHelper::setPassword,
                )

            val secretKey =
                password?.let {
                    logger.info { "Found NemessixPaste credential in keychain" }
                    EncryptUtils.stringToSecretKey(it)
                } ?: run {
                    logger.info { "NemessixPaste credential not found; creating it" }
                    val secretKey = EncryptUtils.generateAESKey()
                    check(
                        MacosKeychainHelper.setPassword(
                            service,
                            appInfo.userName,
                            EncryptUtils.secretKeyToString(secretKey),
                        ),
                    ) { "Failed to store NemessixPaste credential in the macOS Keychain" }
                    secretKey
                }
            val encryptData = EncryptUtils.encryptData(secretKey, data)
            filePersist.saveBytes(encryptData)
            GeneralSecureStore(secureKeyPair, secureKeyPairSerializer, secureIO)
        }
}

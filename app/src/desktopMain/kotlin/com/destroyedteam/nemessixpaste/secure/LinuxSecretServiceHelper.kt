package com.destroyedteam.nemessixpaste.secure

import io.github.oshai.kotlinlogging.KotlinLogging
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

/**
 * Bounded non-blocking wrapper over Linux Secret Service (`secret-tool`, freedesktop.org
 * `org.freedesktop.secrets`). Returns `null` / `false` cleanly when no keyring daemon or
 * `secret-tool` binary is available so callers can explicitly degrade to `0600` file storage.
 */
object LinuxSecretServiceHelper {
    private val logger = KotlinLogging.logger {}
    private const val COMMAND_TIMEOUT_SECONDS = 2L

    fun getPassword(
        service: String,
        account: String,
    ): String? =
        runCatching {
            val process =
                ProcessBuilder(
                    "secret-tool",
                    "lookup",
                    "application",
                    "nemessixpaste",
                    "service",
                    service,
                    "account",
                    account,
                ).redirectErrorStream(false)
                    .start()
            val finished = process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                logger.warn { "Linux Secret Service lookup timed out for $service" }
                return null
            }
            if (process.exitValue() != 0) {
                return null
            }
            process.inputStream
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
                .trim()
                .ifEmpty { null }
        }.onFailure { e ->
            logger.debug(e) { "Linux Secret Service unavailable for lookup ($service)" }
        }.getOrNull()

    fun setPassword(
        service: String,
        account: String,
        password: String,
    ): Boolean =
        runCatching {
            val process =
                ProcessBuilder(
                    "secret-tool",
                    "store",
                    "--label=NemessixPaste ($service)",
                    "application",
                    "nemessixpaste",
                    "service",
                    service,
                    "account",
                    account,
                ).redirectErrorStream(true)
                    .start()
            process.outputStream.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write(password)
                writer.flush()
            }
            val finished = process.waitFor(COMMAND_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                logger.warn { "Linux Secret Service store timed out for $service" }
                return false
            }
            process.exitValue() == 0
        }.onFailure { e ->
            logger.debug(e) { "Linux Secret Service unavailable for store ($service)" }
        }.getOrDefault(false)
}

/**
 * Preserves an unreadable/corrupt secure file as `<name>.corrupt.<ts>.bak` instead of deleting it.
 */
internal fun preserveCorruptSecureFile(
    file: File,
    timestampMs: Long = System.currentTimeMillis(),
): File? {
    if (!file.exists()) return null
    val backupName = SecureStorageStatusRegistry.corruptBackupFileName(file.name, timestampMs)
    val backupFile = File(file.parentFile, backupName)
    return runCatching {
        Files.move(
            file.toPath(),
            backupFile.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
        )
        backupFile
    }.getOrElse {
        runCatching {
            Files.copy(
                file.toPath(),
                backupFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            backupFile
        }.getOrNull()
    }
}

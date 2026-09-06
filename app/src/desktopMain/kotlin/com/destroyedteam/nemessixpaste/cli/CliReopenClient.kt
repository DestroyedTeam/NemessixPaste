package com.destroyedteam.nemessixpaste.cli

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.unixSocket
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import kotlin.time.Duration.Companion.milliseconds

internal const val CLI_REOPEN_INSTANCE_HEADER = "X-NemessixPaste-Instance"
internal const val CLI_REOPEN_PID_HEADER = "X-NemessixPaste-Pid"

@Serializable
internal data class CliReopenResponse(
    val appInstanceId: String,
    val status: String = "queued",
)

/** A lock-conflict client only: never creates directories, listeners, services or endpoint files. */
internal class CliReopenClient(
    private val timeoutMillis: Long = 2_000,
    private val trustDiagnostic: (String) -> Unit = {},
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun request(
        endpointPath: Path,
        lockPidPath: Path,
    ): Boolean =
        withTimeoutOrNull(timeoutMillis) {
            val client = HttpClient(CIO) { engine { requestTimeout = 400 } }
            try {
                // The lock owner may still be starting its existing CLI server / GUI callback.
                repeat(8) {
                    val endpoint = readTrustedEndpoint(endpointPath)
                    if (endpoint != null &&
                        matchesLockOwner(lockPidPath, endpoint.pid) &&
                        send(client, endpoint)
                    ) {
                        return@withTimeoutOrNull true
                    }
                    delay(150.milliseconds)
                }
                false
            } finally {
                client.close()
            }
        } ?: false

    private suspend fun send(
        client: HttpClient,
        endpoint: CliEndpoint,
    ): Boolean =
        try {
            val response =
                client.post("http://localhost/cli/ui/reopen") {
                    unixSocket(endpoint.socketPath)
                    header(CLI_REOPEN_INSTANCE_HEADER, endpoint.appInstanceId)
                    header(CLI_REOPEN_PID_HEADER, endpoint.pid.toString())
                }
            response.status == HttpStatusCode.Accepted &&
                json.decodeFromString<CliReopenResponse>(response.bodyAsText()).let {
                    it.appInstanceId == endpoint.appInstanceId && it.status == "queued"
                }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }

    internal fun readTrustedEndpoint(path: Path): CliEndpoint? =
        runCatching {
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || Files.size(path) > 8_192) return null
            if (!ownerOnly(path, requirePrivate = true) || !ownerOnly(path.parent, requirePrivate = false)) return null
            val endpoint = json.decodeFromString<CliEndpoint>(Files.readString(path))
            if (endpoint.apiVersion != CLI_API_VERSION ||
                endpoint.appInstanceId.isBlank() ||
                endpoint.pid <= 0
            ) {
                return null
            }
            if (!ProcessHandle.of(endpoint.pid).map { it.isAlive }.orElse(false)) return null
            val socket = Path.of(endpoint.socketPath)
            if (!socket.isAbsolute || Files.isSymbolicLink(socket) || !Files.exists(socket, NOFOLLOW_LINKS)) return null
            if (!ownerOnly(socket.parent, requirePrivate = true) ||
                !ownerOnly(socket, requirePrivate = true)
            ) {
                return null
            }
            endpoint
        }.onFailure { trustDiagnostic("${it.javaClass.simpleName}: ${it.message}") }.getOrNull()

    private fun matchesLockOwner(
        path: Path,
        pid: Long,
    ): Boolean =
        runCatching {
            Files.isRegularFile(path, NOFOLLOW_LINKS) &&
                Files.size(path) <= 32 &&
                ownerOnly(path, requirePrivate = false) &&
                Files.readString(path).trim().toLongOrNull() == pid
        }.getOrDefault(false)

    private fun ownerOnly(
        path: Path,
        requirePrivate: Boolean,
    ): Boolean {
        if (Files.isSymbolicLink(path)) return false
        if (path.fileSystem.supportedFileAttributeViews().contains("acl")) {
            return trustedWindowsCliPath(path, requirePrivate).also {
                if (!it) trustDiagnostic("Untrusted Windows ACL for ${path.fileName}")
            }
        }
        val currentOwner = Files.getOwner(Path.of(System.getProperty("user.home")))
        val actualOwner = Files.getOwner(path, NOFOLLOW_LINKS)
        if (actualOwner != currentOwner) {
            trustDiagnostic("Owner mismatch for ${path.fileName}: expected=$currentOwner actual=$actualOwner")
            return false
        }
        if (!path.fileSystem.supportedFileAttributeViews().contains("posix")) {
            return false
        }
        val forbidden =
            setOf(
                PosixFilePermission.GROUP_READ,
                PosixFilePermission.GROUP_WRITE,
                PosixFilePermission.GROUP_EXECUTE,
                PosixFilePermission.OTHERS_READ,
                PosixFilePermission.OTHERS_WRITE,
                PosixFilePermission.OTHERS_EXECUTE,
            )
        val denied =
            if (requirePrivate) {
                forbidden
            } else {
                setOf(
                    PosixFilePermission.GROUP_WRITE,
                    PosixFilePermission.OTHERS_WRITE,
                )
            }
        return Files.getPosixFilePermissions(path, NOFOLLOW_LINKS).intersect(denied).isEmpty()
    }
}

package com.destroyedteam.nemessixpaste.cli.commands

import com.destroyedteam.nemessixpaste.cli.CliContext
import com.destroyedteam.nemessixpaste.cli.api.CliClient
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.optional
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable

private const val OPEN_TIMEOUT_MILLIS = 10_000L
private const val JOIN_TIMEOUT_MILLIS = 60_000L
private const val APPROVE_TIMEOUT_MILLIS = 30_000L

@Serializable
internal data class PairV4OpenRequest(
    val role: String = "ADMIN",
    val unattended: Boolean = false,
)

@Serializable
internal data class PairV4OpenResponse(
    val sessionId: String,
    val pin: String,
    val inviteUri: String,
    val asciiQr: String,
    val deviceId: String,
    val groupId: String,
    val joinMode: String,
    val role: String,
    val endpoints: List<String>,
    val expiresAtMs: Long,
)

@Serializable
internal data class PairV4JoinRequest(
    val pin: String? = null,
    val inviteUri: String? = null,
    val target: String? = null,
    val role: String = "ADMIN",
)

@Serializable
internal data class PairV4JoinResponse(
    val paired: Boolean,
    val groupId: String? = null,
    val deviceId: String? = null,
    val peerDeviceId: String? = null,
    val peerDeviceName: String? = null,
    val pendingApproval: Boolean = false,
    val requiresMergeConfirmation: Boolean = false,
    val errorCode: String? = null,
    val message: String,
)

@Serializable
internal data class PairV4ApproveRequest(
    val sessionId: String,
    val approve: Boolean = true,
    val replaceExistingDeviceId: String? = null,
)

@Serializable
internal data class PairV4BeaconSummary(
    val p4Tag: String,
    val deviceName: String,
    val deviceId: String,
    val signPubFingerprint: String,
    val endpoints: List<String>,
)

@Serializable
internal data class PairV4PendingApprovalSummary(
    val sessionId: String,
    val candidateDeviceId: String,
    val candidateDeviceName: String,
    val candidateFingerprint: String,
    val requestedRole: String,
    val matchedExistingDeviceId: String? = null,
    val matchedExistingOnline: Boolean = false,
)

@Serializable
internal data class PairV4PendingMergeSummary(
    val sessionId: String,
    val localGroupId: String,
    val localGroupName: String,
    val localMemberCount: Int,
    val remoteGroupId: String,
    val remoteGroupName: String,
    val remoteMemberCount: Int,
    val peerDeviceId: String,
)

@Serializable
internal data class PairV4StatusResponse(
    val windowOpen: Boolean,
    val windowLocked: Boolean,
    val sessionId: String? = null,
    val pin: String? = null,
    val inviteUri: String? = null,
    val expiresAtMs: Long? = null,
    val graceEndsAtMs: Long? = null,
    val discoveredPeers: List<PairV4BeaconSummary> = emptyList(),
    val pendingApproval: PairV4PendingApprovalSummary? = null,
    val pendingMerge: PairV4PendingMergeSummary? = null,
)

@Serializable
internal data class PairCancelRequest(
    val sessionId: String,
)

/** Transport boundary kept injectable so parsing and rendering can be tested without a daemon. */
internal interface PairTransport {
    suspend fun open(request: PairV4OpenRequest): PairV4OpenResponse

    suspend fun join(request: PairV4JoinRequest): PairV4JoinResponse

    suspend fun approve(request: PairV4ApproveRequest): MessageResponse

    suspend fun status(): PairV4StatusResponse

    suspend fun cancel(request: PairCancelRequest): MessageResponse
}

private class CliPairTransport(
    private val client: CliClient,
) : PairTransport {
    override suspend fun open(request: PairV4OpenRequest): PairV4OpenResponse =
        client.postBody(
            "/cli/pair/v4/open",
            cliJson.encodeToString(PairV4OpenRequest.serializer(), request),
            PairV4OpenResponse.serializer(),
            timeoutMillis = OPEN_TIMEOUT_MILLIS,
        )

    override suspend fun join(request: PairV4JoinRequest): PairV4JoinResponse =
        client.postBody(
            "/cli/pair/v4/join",
            cliJson.encodeToString(PairV4JoinRequest.serializer(), request),
            PairV4JoinResponse.serializer(),
            timeoutMillis = JOIN_TIMEOUT_MILLIS,
        )

    override suspend fun approve(request: PairV4ApproveRequest): MessageResponse =
        client.postBody(
            "/cli/pair/v4/approve",
            cliJson.encodeToString(PairV4ApproveRequest.serializer(), request),
            MessageResponse.serializer(),
            timeoutMillis = APPROVE_TIMEOUT_MILLIS,
        )

    override suspend fun status(): PairV4StatusResponse =
        client.getBody("/cli/pair/v4/status", PairV4StatusResponse.serializer())

    override suspend fun cancel(request: PairCancelRequest): MessageResponse =
        client.postBody(
            "/cli/pair/v4/cancel",
            cliJson.encodeToString(PairCancelRequest.serializer(), request),
            MessageResponse.serializer(),
        )
}

internal class PairCommand(
    /** Optional fake transport for native unit tests; production uses [runCli]. */
    private val transport: PairTransport? = null,
) : CliktCommand(name = "pair") {

    companion object {
        private const val INVITE_PREFIX = "npp4://v4/"
        private val SIX_DIGITS = Regex("\\d{6}")
        private val VALID_ROLES = setOf("ADMIN", "MEMBER")
    }

    override fun help(context: Context): String = "Open or join a v4 pairing session"

    private val ctx: CliContext
        get() = currentContext.findObject<CliContext>() ?: CliContext()

    private val code by argument(help = "6-digit PIN or npp4://v4 invite URI").optional()
    private val invite by option("--invite", help = "Signed npp4://v4 invite URI")
    private val target by option("--target", help = "Target host:port for PIN joining")
    private val role by option("--role", help = "Pairing role: admin or member").default("admin")
    private val unattended by option("--unattended", help = "Create a one-time unattended invite").flag()
    private val localJson by option("--json", help = "Output in JSON format").flag()
    private val approve by option("--approve", help = "Approve a pending session by ID")
    private val reject by option("--reject", help = "Reject a pending session by ID")

    override fun run() {
        val normalizedRole = normalizeRole(role)
        val json = ctx.json || localJson
        val runner: suspend (PairTransport) -> Unit = {
            execute(it, normalizedRole, json)
        }
        val configuredTransport = transport
        if (configuredTransport != null) {
            try {
                runBlocking { runner(configuredTransport) }
            } catch (e: ProgramResult) {
                throw e
            } catch (e: UsageError) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                echo("Error: ${e.message ?: "Pairing request failed."}", err = true)
                throw ProgramResult(1)
            }
        } else {
            runCli { client -> runner(CliPairTransport(client)) }
        }
    }

    private suspend fun execute(
        client: PairTransport,
        normalizedRole: String,
        json: Boolean,
    ) {
        val approvalSession = approve
        val rejectionSession = reject
        if (approvalSession != null || rejectionSession != null) {
            if (approvalSession != null && rejectionSession != null) {
                throw usageError("--approve and --reject cannot be used together")
            }
            if (code != null || invite != null || target != null || unattended) {
                throw usageError("approval cannot be combined with pairing options")
            }
            val response =
                client.approve(
                    PairV4ApproveRequest(
                        sessionId = approvalSession ?: rejectionSession!!,
                        approve = approvalSession != null,
                    ),
                )
            if (json) echo(cliJson.encodeToString(MessageResponse.serializer(), response)) else echo(response.message)
            return
        }

        if (invite != null && code != null) {
            throw usageError("provide either a positional code or --invite, not both")
        }
        if (unattended && (code != null || invite != null || target != null)) {
            throw usageError("--unattended is only valid when opening a pairing window")
        }

        val positional = code
        val explicitInvite = invite
        when {
            explicitInvite != null ->
                join(
                    client,
                    PairV4JoinRequest(inviteUri = validateInvite(explicitInvite), role = normalizedRole),
                    json,
                )
            positional != null && positional.startsWith("npp4://") ->
                join(client, PairV4JoinRequest(inviteUri = validateInvite(positional), role = normalizedRole), json)
            positional != null -> {
                if (!SIX_DIGITS.matches(positional)) {
                    throw usageError("pairing code must be exactly 6 digits")
                }
                join(client, PairV4JoinRequest(pin = positional, target = target, role = normalizedRole), json)
            }
            target != null -> throw usageError("--target requires a 6-digit PIN")
            else -> open(client, PairV4OpenRequest(role = normalizedRole, unattended = unattended), json)
        }
    }

    private suspend fun open(
        client: PairTransport,
        request: PairV4OpenRequest,
        json: Boolean,
    ) {
        val response = client.open(request)
        if (json) {
            echo(cliJson.encodeToString(PairV4OpenResponse.serializer(), response))
            return
        }
        if (request.unattended) {
            echo(
                "Security warning: this invite acts as a 3-minute one-time password. " +
                    "Share it only with the intended device.",
                err = true,
            )
        }
        echo("PIN: ${formatPin(response.pin)}")
        echo(response.asciiQr)
        echo("Invite URI: ${response.inviteUri}")
        echo("Endpoints: ${response.endpoints.joinToString(", ").ifEmpty { "-" }}")
        echo("Expires at: ${response.expiresAtMs} (epoch ms)")
    }

    private suspend fun join(
        client: PairTransport,
        request: PairV4JoinRequest,
        json: Boolean,
    ) {
        val response = client.join(request)
        val failed = !response.paired && !response.pendingApproval && !response.requiresMergeConfirmation
        if (json) {
            echo(cliJson.encodeToString(PairV4JoinResponse.serializer(), response))
            if (failed) {
                throw ProgramResult(1)
            }
            return
        }
        if (failed) {
            val detail =
                buildString {
                    append("Pairing failed")
                    response.errorCode?.takeIf { it.isNotBlank() }?.let { append(" [").append(it).append(']') }
                    response.message.takeIf { it.isNotBlank() }?.let { append(": ").append(it) }
                }
            echo(detail, err = true)
            throw ProgramResult(1)
        }
        echo(response.message)
        if (response.pendingApproval) echo("Pending approval.")
        if (response.requiresMergeConfirmation) echo("Merge confirmation is required.")
    }

    private fun normalizeRole(value: String): String {
        val normalized = value.uppercase()
        if (normalized !in VALID_ROLES) {
            throw usageError("invalid role '$value'; expected admin or member")
        }
        return normalized
    }

    private fun validateInvite(value: String): String {
        if (!value.startsWith(INVITE_PREFIX)) {
            throw usageError("invalid invite URI: npp4://v4/<REDACTED>")
        }
        return value
    }

    private fun formatPin(value: String): String =
        if (SIX_DIGITS.matches(value)) value.chunked(3).joinToString(" ") else value
}

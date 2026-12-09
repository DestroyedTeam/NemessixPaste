package com.destroyedteam.nemessixpaste.cli.commands

import com.destroyedteam.nemessixpaste.cli.CliContext
import com.destroyedteam.nemessixpaste.cli.api.CliClient
import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
internal data class GroupStatusResponse(
    val groupId: String,
    val groupName: String,
    val localDeviceId: String,
    val compileStatus: String,
    val epoch: Long,
    val activeKeyEpoch: Long,
    val activeKeyEventId: String,
    val headHashes: List<String>,
    val members: List<GroupMemberSummary>,
    val quarantined: List<GroupMemberSummary> = emptyList(),
    val revoked: List<GroupRevokedSummary> = emptyList(),
    val legacyPeers: List<LegacyPeerSummary> = emptyList(),
)

@Serializable
internal data class GroupMemberSummary(
    val deviceId: String,
    val displayName: String,
    val platform: String,
    val role: String,
    val state: String,
    val isLocal: Boolean = false,
    val online: Boolean = false,
    val endorsementCount: Int = 0,
    val activeChannel: ActiveChannelSummary? = null,
)

@Serializable
internal data class ActiveChannelSummary(
    val tier: String,
    val endpoint: String,
    val rttMs: Double? = null,
    val channelGeneration: Long,
)

@Serializable
internal data class GroupRevokedSummary(
    val deviceId: String,
    val revokeEventId: String,
    val reason: String,
    val replacementDeviceId: String? = null,
)

@Serializable
internal data class LegacyPeerSummary(
    val appInstanceId: String,
    val deviceName: String,
    val migratedToV4: Boolean,
    val upgradeCode: String? = null,
)

@Serializable
internal data class GroupRevokeRequest(
    val deviceId: String,
    val reason: String = "USER_REMOVED",
)

@Serializable
internal data class GroupMergeRequest(
    val peerDeviceId: String? = null,
    val target: String? = null,
    val winnerGroupId: String? = null,
)

@Serializable
internal data class GroupRenameRequest(
    val name: String,
)

@Serializable
internal data class GroupMergeResponse(
    val merged: Boolean,
    val winnerGroupId: String,
    val loserGroupId: String? = null,
    val message: String,
)

internal interface GroupTransport {
    suspend fun status(): GroupStatusResponse

    suspend fun members(): List<GroupMemberSummary>

    suspend fun revoke(request: GroupRevokeRequest): MessageResponse

    suspend fun merge(request: GroupMergeRequest): GroupMergeResponse

    suspend fun rename(request: GroupRenameRequest): MessageResponse
}

private class CliGroupTransport(
    private val client: CliClient,
) : GroupTransport {
    override suspend fun status(): GroupStatusResponse =
        client.getBody("/cli/group/status", GroupStatusResponse.serializer())

    override suspend fun members(): List<GroupMemberSummary> =
        client.getBody("/cli/group/members", ListSerializer(GroupMemberSummary.serializer()))

    override suspend fun revoke(request: GroupRevokeRequest): MessageResponse =
        client.postBody(
            "/cli/group/revoke",
            cliJson.encodeToString(GroupRevokeRequest.serializer(), request),
            MessageResponse.serializer(),
        )

    override suspend fun merge(request: GroupMergeRequest): GroupMergeResponse =
        client.postBody(
            "/cli/group/merge",
            cliJson.encodeToString(GroupMergeRequest.serializer(), request),
            GroupMergeResponse.serializer(),
        )

    override suspend fun rename(request: GroupRenameRequest): MessageResponse =
        client.postBody(
            "/cli/group/rename",
            cliJson.encodeToString(GroupRenameRequest.serializer(), request),
            MessageResponse.serializer(),
        )
}

internal class GroupCommand(
    private val transport: GroupTransport? = null,
) : CliktCommand(name = "group") {

    override val invokeWithoutSubcommand: Boolean get() = true

    private val commandContext: CliContext
        get() = currentContext.findObject<CliContext>() ?: CliContext()

    override fun help(context: Context): String = "Inspect and manage the local v4 sync group"

    init {
        subcommands(
            GroupStatusCommand(transport),
            GroupMembersCommand(transport),
            GroupRevokeCommand(transport),
            GroupMergeCommand(transport),
            GroupRenameCommand(transport),
        )
    }

    override fun run() {
        if (currentContext.invokedSubcommand != null) return
        throw usageError("missing group subcommand (status, members, revoke, merge, rename)")
    }

    internal fun jsonEnabled(localJson: Boolean): Boolean = commandContext.json || localJson
}

private abstract class GroupSubcommand(
    name: String,
    protected val transport: GroupTransport?,
) : CliktCommand(name = name) {
    protected val rootContext: CliContext
        get() = currentContext.findObject<CliContext>() ?: CliContext()

    protected fun execute(block: suspend (GroupTransport) -> Unit) {
        val configuredTransport = transport
        if (configuredTransport != null) {
            runBlocking { block(configuredTransport) }
        } else {
            runCli { client -> block(CliGroupTransport(client)) }
        }
    }

    protected fun jsonEnabled(localJson: Boolean): Boolean = rootContext.json || localJson
}

private class GroupStatusCommand(
    transport: GroupTransport?,
) : GroupSubcommand("status", transport) {
    private val localJson by option("--json", help = "Output in JSON format").flag()

    override fun help(context: Context): String = "Show group state and active channels"

    override fun run() =
        execute { client ->
            val response = client.status()
            if (jsonEnabled(localJson)) {
                echo(cliJson.encodeToString(GroupStatusResponse.serializer(), response))
            } else {
                printGroupStatus(response)
            }
        }
}

private class GroupMembersCommand(
    transport: GroupTransport?,
) : GroupSubcommand("members", transport) {
    private val localJson by option("--json", help = "Output in JSON format").flag()

    override fun help(context: Context): String = "List group members"

    override fun run() =
        execute { client ->
            val response = client.members()
            if (jsonEnabled(localJson)) {
                echo(cliJson.encodeToString(ListSerializer(GroupMemberSummary.serializer()), response))
            } else {
                printMembers(response)
            }
        }
}

private class GroupRevokeCommand(
    transport: GroupTransport?,
) : GroupSubcommand("revoke", transport) {
    private val deviceId by argument(help = "Device ID to revoke")
    private val reason by option("--reason", help = "user_removed, compromised, or replaced_reinstall")
        .default("user_removed")
    private val localJson by option("--json", help = "Output in JSON format").flag()

    override fun help(context: Context): String = "Revoke a group member"

    override fun run() {
        val normalizedReason = reason.uppercase()
        if (normalizedReason !in VALID_REASONS) {
            throw usageError("invalid revoke reason '$reason'")
        }
        execute { client ->
            val response = client.revoke(GroupRevokeRequest(deviceId, normalizedReason))
            if (jsonEnabled(
                    localJson,
                )
            ) {
                echo(cliJson.encodeToString(MessageResponse.serializer(), response))
            } else {
                echo(response.message)
            }
        }
    }
}

private class GroupMergeCommand(
    transport: GroupTransport?,
) : GroupSubcommand("merge", transport) {
    private val peer by option("--peer", help = "Peer device ID")
    private val target by option("--target", help = "Target host:port")
    private val winner by option("--winner", help = "Winning group ID")
    private val localJson by option("--json", help = "Output in JSON format").flag()

    override fun help(context: Context): String = "Merge this group with a peer group"

    override fun run() =
        execute { client ->
            val response = client.merge(GroupMergeRequest(peer, target, winner))
            if (jsonEnabled(localJson)) {
                echo(cliJson.encodeToString(GroupMergeResponse.serializer(), response))
            } else {
                echo(response.message)
            }
        }
}

private class GroupRenameCommand(
    transport: GroupTransport?,
) : GroupSubcommand("rename", transport) {
    private val name by argument(help = "New group name")
    private val localJson by option("--json", help = "Output in JSON format").flag()

    override fun help(context: Context): String = "Rename the local group"

    override fun run() =
        execute { client ->
            val response = client.rename(GroupRenameRequest(name))
            if (jsonEnabled(
                    localJson,
                )
            ) {
                echo(cliJson.encodeToString(MessageResponse.serializer(), response))
            } else {
                echo(response.message)
            }
        }
}

private val VALID_REASONS = setOf("USER_REMOVED", "COMPROMISED", "REPLACED_REINSTALL")

private fun CliktCommand.printGroupStatus(response: GroupStatusResponse) {
    echo("Group: ${response.groupName} (${response.groupId})")
    echo("Local device: ${response.localDeviceId}")
    echo("Compile status: ${response.compileStatus}")
    echo("Epoch: ${response.epoch}")
    echo("Active key epoch: ${response.activeKeyEpoch}")
    echo("Active key event: ${response.activeKeyEventId}")
    echo("Head hashes: ${response.headHashes.joinToString(", ").ifEmpty { "-" }}")
    echo("")
    echo("Members (${response.members.size}):")
    printMembers(response.members)
    if (response.quarantined.isNotEmpty()) {
        echo("Quarantined (${response.quarantined.size}):")
        printMembers(response.quarantined)
    }
    if (response.revoked.isNotEmpty()) echo("Revoked: ${response.revoked.size}")
    if (response.legacyPeers.isNotEmpty()) echo("Legacy peers: ${response.legacyPeers.size}")
}

private fun CliktCommand.printMembers(members: List<GroupMemberSummary>) {
    if (members.isEmpty()) {
        echo("  (none)")
        return
    }
    members.forEach { member ->
        val local = if (member.isLocal) " (local)" else ""
        val online = if (member.online) "online" else "offline"
        val channel =
            member.activeChannel?.let {
                " channel=${it.tier}/${it.endpoint} gen=${it.channelGeneration}" +
                    (it.rttMs?.let { rtt -> " rtt=${rtt}ms" } ?: "")
            } ?: ""
        echo("  ${member.displayName} [${member.deviceId}]$local ${member.role}/${member.state} $online$channel")
    }
}

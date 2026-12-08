package com.destroyedteam.nemessixpaste.cli.commands

import com.destroyedteam.nemessixpaste.cli.NemessixPasteCommand
import com.github.ajalt.clikt.testing.test
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

class GroupCommandTest {
    @Test
    fun statusJsonIncludesActiveChannelAndSupportsLocalJson() {
        val fake = FakeGroupTransport()
        val result = root(fake).test("group status --json")

        assertEquals(0, result.statusCode)
        assertContains(result.output, "\"groupId\": \"group-1\"")
        assertContains(result.output, "\"compileStatus\": \"COMPILED\"")
        assertContains(result.output, "\"activeKeyEpoch\": 7")
        assertContains(result.output, "\"tier\": \"LAN\"")
        assertContains(result.output, "\"channelGeneration\": 3")
    }

    @Test
    fun globalJsonWorksForMembers() {
        val fake = FakeGroupTransport()
        val command = root(fake)
        val result = command.test("--json group members")

        assertEquals(0, result.statusCode)
        assertContains(result.output, "\"deviceId\": \"device-1\"")
        assertContains(result.output, "\"online\": true")
    }

    @Test
    fun humanStatusRendersSummaryTable() {
        val result = root(FakeGroupTransport()).test("group status")

        assertEquals(0, result.statusCode)
        assertContains(result.output, "Group: Main group (group-1)")
        assertContains(result.output, "Compile status: COMPILED")
        assertContains(result.output, "Alice [device-1]")
        assertContains(result.output, "channel=LAN/192.0.2.1:9000")
    }

    @Test
    fun revokeNormalizesReasonAndUsesDeviceId() {
        val fake = FakeGroupTransport()
        val result = root(fake).test("group revoke device-9 --reason replaced_reinstall --json")

        assertEquals(0, result.statusCode)
        assertEquals(GroupRevokeRequest("device-9", "REPLACED_REINSTALL"), fake.revokeRequest)
        assertContains(result.output, "revoked")
    }

    @Test
    fun mergeAndRenameForwardAllArguments() {
        val fake = FakeGroupTransport()
        val mergeResult =
            root(fake).test("group merge --peer peer-1 --target 192.0.2.2:9000 --winner group-2")
        assertEquals(0, mergeResult.statusCode)
        assertEquals(
            GroupMergeRequest("peer-1", "192.0.2.2:9000", "group-2"),
            fake.mergeRequest,
        )

        val renameResult = root(fake).test("group rename NewGroup --json")
        assertEquals(0, renameResult.statusCode)
        assertEquals(GroupRenameRequest("NewGroup"), fake.renameRequest)
        assertContains(renameResult.output, "renamed")
    }

    @Test
    fun invalidRevokeReasonIsAUsageError() {
        val result = root(FakeGroupTransport()).test("group revoke device-1 --reason unknown")

        assertEquals(1, result.statusCode)
        assertContains(result.stderr, "invalid revoke reason")
    }

    private fun root(transport: GroupTransport): NemessixPasteCommand =
        NemessixPasteCommand(groupCommandFactory = { GroupCommand(transport) })

    private class FakeGroupTransport : GroupTransport {
        var revokeRequest: GroupRevokeRequest? = null
        var mergeRequest: GroupMergeRequest? = null
        var renameRequest: GroupRenameRequest? = null

        override suspend fun status(): GroupStatusResponse =
            GroupStatusResponse(
                groupId = "group-1",
                groupName = "Main group",
                localDeviceId = "device-local",
                compileStatus = "COMPILED",
                epoch = 8,
                activeKeyEpoch = 7,
                activeKeyEventId = "event-7",
                headHashes = listOf("hash-1"),
                members = listOf(member),
            )

        override suspend fun members(): List<GroupMemberSummary> = listOf(member)

        override suspend fun revoke(request: GroupRevokeRequest): MessageResponse {
            revokeRequest = request
            return MessageResponse("revoked")
        }

        override suspend fun merge(request: GroupMergeRequest): GroupMergeResponse {
            mergeRequest = request
            return GroupMergeResponse(true, "group-2", "group-1", "merged")
        }

        override suspend fun rename(request: GroupRenameRequest): MessageResponse {
            renameRequest = request
            return MessageResponse("renamed")
        }

        private val member =
            GroupMemberSummary(
                deviceId = "device-1",
                displayName = "Alice",
                platform = "macOS",
                role = "ADMIN",
                state = "ACTIVE",
                isLocal = true,
                online = true,
                endorsementCount = 2,
                activeChannel = ActiveChannelSummary("LAN", "192.0.2.1:9000", 1.5, 3),
            )
    }
}

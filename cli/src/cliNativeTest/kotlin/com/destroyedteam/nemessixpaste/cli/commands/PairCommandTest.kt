package com.destroyedteam.nemessixpaste.cli.commands

import com.destroyedteam.nemessixpaste.cli.NemessixPasteCommand
import com.github.ajalt.clikt.testing.test
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class PairCommandTest {
    @Test
    fun opensAndFormatsHumanReadableInvite() {
        val fake = FakePairTransport()
        val result = PairCommand(fake).test("")

        assertEquals(0, result.statusCode)
        assertContains(result.output, "PIN: 482 917")
        assertContains(result.output, "ASCII QR")
        assertContains(result.output, "npp4://v4/signed")
        assertContains(result.output, "Endpoints: lan:1234, relay:443")
        assertContains(result.output, "Expires at: 123456789 (epoch ms)")
        assertEquals(PairV4OpenRequest(), fake.openRequest)
    }

    @Test
    fun localJsonAndRoleAndUnattendedAreAcceptedAfterCommand() {
        val fake = FakePairTransport()
        val result = PairCommand(fake).test("--json --role member --unattended")

        assertEquals(0, result.statusCode)
        assertContains(result.output, "\"sessionId\": \"session-1\"")
        assertEquals(PairV4OpenRequest(role = "MEMBER", unattended = true), fake.openRequest)
    }

    @Test
    fun globalJsonWorksForPinJoinAndPreservesTarget() {
        val fake = FakePairTransport()
        val command = NemessixPasteCommand(pairCommandFactory = { PairCommand(fake) })
        val result = command.test("--json pair --target 192.0.2.1:9000 482917")

        assertEquals(0, result.statusCode)
        assertContains(result.output, "\"paired\": true")
        assertEquals(
            PairV4JoinRequest(pin = "482917", target = "192.0.2.1:9000", role = "ADMIN"),
            fake.joinRequest,
        )
    }

    @Test
    fun positionalInviteIsSentAsInviteUri() {
        val fake = FakePairTransport()
        val result = PairCommand(fake).test("npp4://v4/signed-token")

        assertEquals(0, result.statusCode)
        assertEquals(
            PairV4JoinRequest(inviteUri = "npp4://v4/signed-token", role = "ADMIN"),
            fake.joinRequest,
        )
    }

    @Test
    fun malformedInviteIsRedactedInUsageError() {
        val fake = FakePairTransport()
        val result = PairCommand(fake).test("--invite npp4://v3/secret-token")

        assertEquals(1, result.statusCode)
        assertContains(result.stderr, "npp4://v4/<REDACTED>")
        assertFalse(result.stderr.contains("secret-token"))
        assertNull(fake.joinRequest)
    }

    @Test
    fun invalidRoleAndPinAreUsageErrors() {
        val invalidRole = PairCommand(FakePairTransport()).test("--role owner")
        val invalidPin = PairCommand(FakePairTransport()).test("12345")

        assertEquals(1, invalidRole.statusCode)
        assertContains(invalidRole.stderr, "expected admin or member")
        assertEquals(1, invalidPin.statusCode)
        assertContains(invalidPin.stderr, "exactly 6 digits")
    }

    @Test
    fun approvalAndRejectionUseV4EndpointPayload() {
        val approved = FakePairTransport()
        val approveResult = PairCommand(approved).test("--approve session-1 --json")
        assertEquals(0, approveResult.statusCode)
        assertEquals(PairV4ApproveRequest("session-1", approve = true), approved.approveRequest)

        val rejected = FakePairTransport()
        val rejectResult = PairCommand(rejected).test("--reject session-2")
        assertEquals(0, rejectResult.statusCode)
        assertEquals(PairV4ApproveRequest("session-2", approve = false), rejected.approveRequest)
        assertContains(rejectResult.output, "approved")
    }

    private class FakePairTransport : PairTransport {
        var openRequest: PairV4OpenRequest? = null
        var joinRequest: PairV4JoinRequest? = null
        var approveRequest: PairV4ApproveRequest? = null

        override suspend fun open(request: PairV4OpenRequest): PairV4OpenResponse {
            openRequest = request
            return PairV4OpenResponse(
                sessionId = "session-1",
                pin = "482917",
                inviteUri = "npp4://v4/signed",
                asciiQr = "ASCII QR",
                deviceId = "device-local",
                groupId = "group-1",
                joinMode = "PIN_OR_INVITE",
                role = request.role,
                endpoints = listOf("lan:1234", "relay:443"),
                expiresAtMs = 123456789,
            )
        }

        override suspend fun join(request: PairV4JoinRequest): PairV4JoinResponse {
            joinRequest = request
            return PairV4JoinResponse(
                paired = true,
                groupId = "group-1",
                deviceId = "device-local",
                peerDeviceId = "device-peer",
                peerDeviceName = "Peer",
                message = "paired",
            )
        }

        override suspend fun approve(request: PairV4ApproveRequest): MessageResponse {
            approveRequest = request
            return MessageResponse("approved")
        }

        override suspend fun status(): PairV4StatusResponse = PairV4StatusResponse(false, false)

        override suspend fun cancel(request: PairCancelRequest): MessageResponse = MessageResponse("cancelled")
    }
}

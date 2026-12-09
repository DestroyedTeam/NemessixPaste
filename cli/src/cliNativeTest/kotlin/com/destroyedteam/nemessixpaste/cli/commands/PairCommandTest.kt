package com.destroyedteam.nemessixpaste.cli.commands

import com.destroyedteam.nemessixpaste.cli.NemessixPasteCommand
import com.destroyedteam.nemessixpaste.cli.api.CliClientException
import com.github.ajalt.clikt.testing.test
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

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

    @Test
    fun joinFailureExitsNonZeroInHumanAndJsonModes() {
        val failure =
            PairV4JoinResponse(
                paired = false,
                errorCode = "INVALID_PIN",
                message = "PIN did not match",
            )
        val humanTransport = FakePairTransport(joinResponse = failure)
        val humanResult = PairCommand(humanTransport).test("482917")
        assertEquals(1, humanResult.statusCode)
        assertContains(humanResult.stderr, "Pairing failed [INVALID_PIN]: PIN did not match")

        val jsonTransport = FakePairTransport(joinResponse = failure)
        val jsonResult = PairCommand(jsonTransport).test("--json 482917")
        assertEquals(1, jsonResult.statusCode)
        assertContains(jsonResult.stdout, "\"paired\": false")
        assertContains(jsonResult.stdout, "\"errorCode\": \"INVALID_PIN\"")
        assertContains(jsonResult.stdout, "\"message\": \"PIN did not match\"")
    }

    @Test
    fun joinPendingApprovalAndMergeConfirmationExitZero() {
        val pendingTransport =
            FakePairTransport(
                joinResponse =
                    PairV4JoinResponse(
                        paired = false,
                        pendingApproval = true,
                        message = "Waiting for peer admin approval.",
                    ),
            )
        val pendingResult = PairCommand(pendingTransport).test("482917")
        assertEquals(0, pendingResult.statusCode)
        assertContains(pendingResult.output, "Pending approval.")

        val mergeTransport =
            FakePairTransport(
                joinResponse =
                    PairV4JoinResponse(
                        paired = false,
                        requiresMergeConfirmation = true,
                        message = "Choose a winning SyncGroup.",
                    ),
            )
        val mergeResult = PairCommand(mergeTransport).test("482917")
        assertEquals(0, mergeResult.statusCode)
        assertContains(mergeResult.output, "Merge confirmation is required.")
    }

    @Test
    fun approveAndRejectFailureExitNonZero() {
        val failingApprove =
            FakePairTransport(
                approveError = CliClientException("Unknown pairing session.", statusCode = 400),
            )
        val approveResult = PairCommand(failingApprove).test("--approve sess-missing")
        assertEquals(1, approveResult.statusCode)
        assertContains(approveResult.stderr, "Error: Unknown pairing session.")

        val failingReject =
            FakePairTransport(
                approveError = CliClientException("Session already closed.", statusCode = 400),
            )
        val rejectResult = PairCommand(failingReject).test("--reject sess-closed")
        assertEquals(1, rejectResult.statusCode)
        assertContains(rejectResult.stderr, "Error: Session already closed.")
    }

    @Test
    fun pairV4StatusJsonContractMatchesServerWireFormatBidirectionally() {
        val strictJson =
            Json {
                ignoreUnknownKeys = false
                encodeDefaults = true
            }
        // Exact wire JSON emitted by CliRouting GET /cli/pair/v4/status (CliPairV4StatusResponse).
        val serverRawJson =
            """
            {
              "windowOpen": true,
              "windowLocked": false,
              "sessionId": "sess_status_1",
              "pin": "482917",
              "inviteUri": "npp4://v4/signed_status",
              "expiresAtMs": 9999999,
              "graceEndsAtMs": 10059999,
              "discoveredPeers": [
                {
                  "p4Tag": "a1b2c3d4",
                  "deviceName": "Win11 Desktop",
                  "deviceId": "npd_win11",
                  "signPubFingerprint": "AA:BB:CC:DD",
                  "endpoints": ["10.200.0.3:13129", "192.168.1.50:13129"]
                }
              ],
              "pendingApproval": {
                "sessionId": "sess_status_1",
                "candidateDeviceId": "npd_linux",
                "candidateDeviceName": "Ubuntu Workstation",
                "candidateFingerprint": "11:22:33:44",
                "requestedRole": "MEMBER",
                "matchedExistingDeviceId": "npd_linux_old",
                "matchedExistingOnline": true
              },
              "pendingMerge": {
                "sessionId": "sess_merge_1",
                "localGroupId": "npg_local",
                "localGroupName": "Studio Local",
                "localMemberCount": 2,
                "remoteGroupId": "npg_remote",
                "remoteGroupName": "Office Remote",
                "remoteMemberCount": 3,
                "peerDeviceId": "npd_win11"
              }
            }
            """.trimIndent()

        val decoded = strictJson.decodeFromString(PairV4StatusResponse.serializer(), serverRawJson)
        assertTrue(decoded.windowOpen)
        assertFalse(decoded.windowLocked)
        assertEquals("sess_status_1", decoded.sessionId)
        assertEquals("482917", decoded.pin)
        assertEquals("npp4://v4/signed_status", decoded.inviteUri)
        assertEquals(9_999_999L, decoded.expiresAtMs)
        assertEquals(10_059_999L, decoded.graceEndsAtMs)

        assertEquals(1, decoded.discoveredPeers.size)
        val beacon = decoded.discoveredPeers.single()
        assertEquals("a1b2c3d4", beacon.p4Tag)
        assertEquals("Win11 Desktop", beacon.deviceName)
        assertEquals("npd_win11", beacon.deviceId)
        assertEquals("AA:BB:CC:DD", beacon.signPubFingerprint)
        assertEquals(listOf("10.200.0.3:13129", "192.168.1.50:13129"), beacon.endpoints)

        val approval = decoded.pendingApproval!!
        assertEquals("sess_status_1", approval.sessionId)
        assertEquals("npd_linux", approval.candidateDeviceId)
        assertEquals("Ubuntu Workstation", approval.candidateDeviceName)
        assertEquals("11:22:33:44", approval.candidateFingerprint)
        assertEquals("MEMBER", approval.requestedRole)
        assertEquals("npd_linux_old", approval.matchedExistingDeviceId)
        assertTrue(approval.matchedExistingOnline)

        val merge = decoded.pendingMerge!!
        assertEquals("sess_merge_1", merge.sessionId)
        assertEquals("npg_local", merge.localGroupId)
        assertEquals("Studio Local", merge.localGroupName)
        assertEquals(2, merge.localMemberCount)
        assertEquals("npg_remote", merge.remoteGroupId)
        assertEquals("Office Remote", merge.remoteGroupName)
        assertEquals(3, merge.remoteMemberCount)
        assertEquals("npd_win11", merge.peerDeviceId)

        val reEncoded = strictJson.encodeToString(PairV4StatusResponse.serializer(), decoded)
        assertEquals(
            strictJson.parseToJsonElement(serverRawJson),
            strictJson.parseToJsonElement(reEncoded),
        )
        val reEncodedObj = strictJson.parseToJsonElement(reEncoded).jsonObject
        assertEquals(
            setOf(
                "windowOpen",
                "windowLocked",
                "sessionId",
                "pin",
                "inviteUri",
                "expiresAtMs",
                "graceEndsAtMs",
                "discoveredPeers",
                "pendingApproval",
                "pendingMerge",
            ),
            reEncodedObj.keys,
        )
        assertEquals(
            setOf("p4Tag", "deviceName", "deviceId", "signPubFingerprint", "endpoints"),
            reEncodedObj["discoveredPeers"]!!
                .jsonArray
                .single()
                .jsonObject.keys,
        )
        assertEquals(
            setOf(
                "sessionId",
                "candidateDeviceId",
                "candidateDeviceName",
                "candidateFingerprint",
                "requestedRole",
                "matchedExistingDeviceId",
                "matchedExistingOnline",
            ),
            reEncodedObj["pendingApproval"]!!.jsonObject.keys,
        )
        assertEquals(
            setOf(
                "sessionId",
                "localGroupId",
                "localGroupName",
                "localMemberCount",
                "remoteGroupId",
                "remoteGroupName",
                "remoteMemberCount",
                "peerDeviceId",
            ),
            reEncodedObj["pendingMerge"]!!.jsonObject.keys,
        )

        val minimal =
            strictJson.decodeFromString(
                PairV4StatusResponse.serializer(),
                """{"windowOpen":false,"windowLocked":false}""",
            )
        assertEquals(PairV4StatusResponse(windowOpen = false, windowLocked = false), minimal)
    }

    @Test
    fun pairV4RequestAndResponseDtosMatchServerJsonContract() {
        val strictJson =
            Json {
                ignoreUnknownKeys = false
                encodeDefaults = true
            }
        val openReq = PairV4OpenRequest(role = "MEMBER", unattended = true)
        val openReqJson = strictJson.encodeToString(PairV4OpenRequest.serializer(), openReq)
        assertEquals(setOf("role", "unattended"), strictJson.parseToJsonElement(openReqJson).jsonObject.keys)
        assertEquals(openReq, strictJson.decodeFromString(PairV4OpenRequest.serializer(), openReqJson))

        val joinReq = PairV4JoinRequest(pin = "482917", inviteUri = null, target = "10.0.0.2:13129", role = "ADMIN")
        val joinReqJson = strictJson.encodeToString(PairV4JoinRequest.serializer(), joinReq)
        assertEquals(
            setOf("pin", "inviteUri", "target", "role"),
            strictJson.parseToJsonElement(joinReqJson).jsonObject.keys,
        )
        assertEquals(joinReq, strictJson.decodeFromString(PairV4JoinRequest.serializer(), joinReqJson))

        val joinResp =
            PairV4JoinResponse(
                paired = false,
                groupId = "npg_1",
                deviceId = "npd_1",
                peerDeviceId = "npd_2",
                peerDeviceName = "Peer",
                pendingApproval = false,
                requiresMergeConfirmation = true,
                errorCode = null,
                message = "Merge confirmation needed",
            )
        val joinRespJson = strictJson.encodeToString(PairV4JoinResponse.serializer(), joinResp)
        assertEquals(
            setOf(
                "paired",
                "groupId",
                "deviceId",
                "peerDeviceId",
                "peerDeviceName",
                "pendingApproval",
                "requiresMergeConfirmation",
                "errorCode",
                "message",
            ),
            strictJson.parseToJsonElement(joinRespJson).jsonObject.keys,
        )
        assertEquals(joinResp, strictJson.decodeFromString(PairV4JoinResponse.serializer(), joinRespJson))

        val approveReq = PairV4ApproveRequest(sessionId = "sess_1", approve = true, replaceExistingDeviceId = "npd_old")
        val approveReqJson = strictJson.encodeToString(PairV4ApproveRequest.serializer(), approveReq)
        assertEquals(
            setOf("sessionId", "approve", "replaceExistingDeviceId"),
            strictJson.parseToJsonElement(approveReqJson).jsonObject.keys,
        )
        assertEquals(approveReq, strictJson.decodeFromString(PairV4ApproveRequest.serializer(), approveReqJson))
    }

    private class FakePairTransport(
        private val joinResponse: PairV4JoinResponse =
            PairV4JoinResponse(
                paired = true,
                groupId = "group-1",
                deviceId = "device-local",
                peerDeviceId = "device-peer",
                peerDeviceName = "Peer",
                message = "paired",
            ),
        private val approveError: Exception? = null,
    ) : PairTransport {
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
            return joinResponse
        }

        override suspend fun approve(request: PairV4ApproveRequest): MessageResponse {
            approveRequest = request
            approveError?.let { throw it }
            return MessageResponse("approved")
        }

        override suspend fun status(): PairV4StatusResponse = PairV4StatusResponse(false, false)

        override suspend fun cancel(request: PairCancelRequest): MessageResponse = MessageResponse("cancelled")
    }
}

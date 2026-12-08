package com.destroyedteam.nemessixpaste.cli

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.paste.PasteTagDao
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfoDao
import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupRecord
import com.destroyedteam.nemessixpaste.paste.PasteContentEditor
import com.destroyedteam.nemessixpaste.paste.PasteDataHelper
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.paste.SearchContentService
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.syncv4.contracts.PairingV4Beacon
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupStatusSnapshot
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4JoinOutcome
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4PendingApproval
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4PendingMergePrompt
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4WorkbenchState
import com.destroyedteam.nemessixpaste.syncv4.routing.ActivePeerChannel
import com.destroyedteam.nemessixpaste.syncv4.routing.LocalRouteTier
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelState
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CliSyncGroupV4RoutingTest {

    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    @Test
    fun `cli pair v4 and group status json expose full Gate G6 assertion fields`() =
        testApplication {
            val memberLocal =
                GroupMemberRecord(
                    groupId = "npg_testgroup",
                    deviceId = "npd_macbook",
                    legacyAppInstanceId = null,
                    migratedToV4 = true,
                    displayName = "MacBook Pro",
                    noteName = null,
                    platform = "MACOS",
                    role = GroupMemberRecord.ROLE_ADMIN,
                    state = GroupMemberRecord.STATE_ACTIVE,
                    signPublicKey = ByteArray(32) { 1 },
                    kxPublicKey = ByteArray(32) { 2 },
                    machineHint = "0102030405060708",
                    addEventId = "ev_genesis",
                    endorsementsJson = "[]",
                    allowSend = true,
                    allowReceive = true,
                    updatedAt = 1_000L,
                )
            val memberWin =
                memberLocal.copy(
                    deviceId = "npd_win11",
                    displayName = "Win11 Desktop",
                    platform = "WINDOWS",
                    addEventId = "ev_add_win",
                )
            val channelWin =
                ActivePeerChannel(
                    deviceId = "npd_win11",
                    state = PeerChannelState.ACTIVE_T1,
                    tier = LocalRouteTier.TIER_1A,
                    endpoint = "10.200.0.3:13129",
                    rttMs = 1.2,
                    channelGeneration = 3L,
                    promotedAtMs = 1_000L,
                )
            val statusSnap =
                SyncGroupStatusSnapshot(
                    groupId = "npg_testgroup",
                    groupName = "Studio SyncGroup",
                    localDeviceId = "npd_macbook",
                    localRole = GroupMemberRecord.ROLE_ADMIN,
                    compileStatus = SyncGroupRecord.STATUS_CONVERGED,
                    epoch = 4L,
                    activeKeyEpoch = 2L,
                    activeKeyEventId = "ev_rot_2",
                    headHashes = listOf("ev_rot_2"),
                    members = listOf(memberLocal, memberWin),
                    activeChannels = mapOf("npd_win11" to channelWin),
                )
            val syncGroupService =
                mockk<SyncGroupService>(relaxed = true) {
                    every { status } returns MutableStateFlow(statusSnap)
                    coEvery { renameGroup("Renamed Group") } returns Result.success(Unit)
                }
            val pairingCoordinator =
                mockk<PairingV4Coordinator>(relaxed = true) {
                    coEvery { openWorkbench(role = "MEMBER", unattended = true) } returns
                        PairingV4WorkbenchState(
                            windowOpen = true,
                            sessionId = "sess_1",
                            pin = "482917",
                            inviteUri = "npp4://v4/signed_test_payload",
                            localDeviceId = "npd_macbook",
                            groupId = "npg_testgroup",
                            joinMode = "ONE_TIME_TOKEN_UNATTENDED",
                            inviteRole = "MEMBER",
                            unattendedEnabled = true,
                            localEndpoints = listOf("10.200.0.1:13129"),
                            expiresAtMs = 9_999_999L,
                        )
                    coEvery {
                        joinPeer(
                            pin = "482917",
                            inviteUri = null,
                            targetEndpoint = "10.200.0.3:13129",
                            requestedRole = "ADMIN",
                        )
                    } returns
                        PairingV4JoinOutcome(
                            paired = true,
                            groupId = "npg_testgroup",
                            localDeviceId = "npd_macbook",
                            peerDeviceId = "npd_win11",
                            peerDeviceName = "Win11 Desktop",
                            message = "Paired successfully",
                        )
                }
            val cliV4 = CliSyncGroupV4Service(syncGroupService, pairingCoordinator)

            application {
                install(ContentNegotiation) { json(json) }
                routing {
                    cliRouting(
                        appInfo = AppInfo("local-app", "0.3.0", "m1b", "tester"),
                        cliPairingService = mockk(relaxed = true),
                        configManager = mockk<DesktopConfigManager>(relaxed = true),
                        pasteContentEditor = mockk<PasteContentEditor>(relaxed = true),
                        taskSubmitter = mockk<TaskSubmitter>(relaxed = true),
                        supportsPasteCopy = true,
                        pasteboardService = mockk<PasteboardService>(relaxed = true),
                        pasteDao = mockk<PasteDao>(relaxed = true),
                        pasteDataHelper = mockk<PasteDataHelper>(relaxed = true),
                        pasteItemReader = mockk<PasteItemReader>(relaxed = true),
                        pasteReleaseService = mockk<PasteReleaseService>(relaxed = true),
                        pasteTagDao = mockk<PasteTagDao>(relaxed = true),
                        searchContentService = mockk<SearchContentService>(relaxed = true),
                        syncRuntimeInfoDao = mockk<SyncRuntimeInfoDao>(relaxed = true),
                        userDataPathProvider = mockk<UserDataPathProvider>(relaxed = true),
                        cliSyncGroupV4Service = cliV4,
                    )
                }
            }

            // 1. GET /cli/group/status
            val statusResp = client.get("/cli/group/status")
            assertEquals(HttpStatusCode.OK, statusResp.status)
            val obj = json.parseToJsonElement(statusResp.bodyAsText()).jsonObject
            assertEquals("npg_testgroup", obj["groupId"]?.jsonPrimitive?.content)
            assertEquals("CONVERGED", obj["compileStatus"]?.jsonPrimitive?.content)
            assertEquals("2", obj["activeKeyEpoch"]?.jsonPrimitive?.content)
            assertEquals(
                "ev_rot_2",
                obj["headHashes"]
                    ?.jsonArray
                    ?.first()
                    ?.jsonPrimitive
                    ?.content,
            )
            val winMember =
                obj["members"]!!
                    .jsonArray
                    .first {
                        it.jsonObject["deviceId"]?.jsonPrimitive?.content ==
                            "npd_win11"
                    }.jsonObject
            val winChannel = winMember["activeChannel"]!!.jsonObject
            assertEquals("TIER_1A", winChannel["tier"]?.jsonPrimitive?.content)
            assertEquals("10.200.0.3:13129", winChannel["endpoint"]?.jsonPrimitive?.content)
            assertEquals("3", winChannel["channelGeneration"]?.jsonPrimitive?.content)

            // 2. POST /cli/pair/v4/open
            val openResp =
                client.post("/cli/pair/v4/open") {
                    contentType(ContentType.Application.Json)
                    setBody("""{"role":"member","unattended":true}""")
                }
            assertEquals(HttpStatusCode.OK, openResp.status)
            val openObj = json.parseToJsonElement(openResp.bodyAsText()).jsonObject
            assertEquals("482917", openObj["pin"]?.jsonPrimitive?.content)
            assertEquals("MEMBER", openObj["role"]?.jsonPrimitive?.content)
            assertTrue(openObj["asciiQr"]!!.jsonPrimitive.content.isNotBlank())

            // 3. POST /cli/pair/v4/join
            val joinResp =
                client.post("/cli/pair/v4/join") {
                    contentType(ContentType.Application.Json)
                    setBody("""{"pin":"482917","target":"10.200.0.3:13129"}""")
                }
            assertEquals(HttpStatusCode.OK, joinResp.status)
            assertTrue(joinResp.bodyAsText().contains("\"paired\":true"))

            // 4. POST /cli/group/rename
            val renameResp =
                client.post("/cli/group/rename") {
                    contentType(ContentType.Application.Json)
                    setBody("""{"name":"Renamed Group"}""")
                }
            assertEquals(HttpStatusCode.OK, renameResp.status)
        }

    @Test
    fun `cli pair v4 status emits exact aligned JSON contract with beacons approval and pending merge`() =
        testApplication {
            val strictJson =
                Json {
                    ignoreUnknownKeys = false
                    encodeDefaults = true
                }
            val workbenchState =
                PairingV4WorkbenchState(
                    windowOpen = true,
                    windowLocked = false,
                    sessionId = "sess_status_1",
                    pin = "482917",
                    inviteUri = "npp4://v4/signed_status",
                    expiresAtMs = 9_999_999L,
                    graceEndsAtMs = 10_059_999L,
                    discoveredBeacons =
                        listOf(
                            PairingV4Beacon(
                                p4Tag = "a1b2c3d4",
                                deviceName = "Win11 Desktop",
                                deviceId = "npd_win11",
                                signPubFingerprint = "AA:BB:CC:DD",
                                endpoints = listOf("10.200.0.3:13129", "192.168.1.50:13129"),
                                port = 13129,
                                observedAtMs = 5_000L,
                            ),
                        ),
                    pendingApproval =
                        PairingV4PendingApproval(
                            sessionId = "sess_status_1",
                            candidateDeviceId = "npd_linux",
                            candidateDeviceName = "Ubuntu Workstation",
                            candidatePlatform = "LINUX",
                            candidateFingerprint = "11:22:33:44",
                            requestedRole = "MEMBER",
                            matchedExistingDeviceId = "npd_linux_old",
                            matchedExistingOnline = true,
                            createdAtMs = 5_000L,
                            deadlineMs = 65_000L,
                        ),
                    pendingMerge =
                        PairingV4PendingMergePrompt(
                            sessionId = "sess_merge_1",
                            localGroupId = "npg_local",
                            localGroupName = "Studio Local",
                            localMemberCount = 2,
                            remoteGroupId = "npg_remote",
                            remoteGroupName = "Office Remote",
                            remoteMemberCount = 3,
                            peerDeviceId = "npd_win11",
                        ),
                )
            val pairingCoordinator =
                mockk<PairingV4Coordinator>(relaxed = true) {
                    every { state } returns MutableStateFlow(workbenchState)
                }
            val cliV4 = CliSyncGroupV4Service(mockk(relaxed = true), pairingCoordinator)

            application {
                install(ContentNegotiation) { json(json) }
                routing {
                    cliRouting(
                        appInfo = AppInfo("local-app", "0.3.0", "m1b", "tester"),
                        cliPairingService = mockk(relaxed = true),
                        configManager = mockk<DesktopConfigManager>(relaxed = true),
                        pasteContentEditor = mockk<PasteContentEditor>(relaxed = true),
                        taskSubmitter = mockk<TaskSubmitter>(relaxed = true),
                        supportsPasteCopy = true,
                        pasteboardService = mockk<PasteboardService>(relaxed = true),
                        pasteDao = mockk<PasteDao>(relaxed = true),
                        pasteDataHelper = mockk<PasteDataHelper>(relaxed = true),
                        pasteItemReader = mockk<PasteItemReader>(relaxed = true),
                        pasteReleaseService = mockk<PasteReleaseService>(relaxed = true),
                        pasteTagDao = mockk<PasteTagDao>(relaxed = true),
                        searchContentService = mockk<SearchContentService>(relaxed = true),
                        syncRuntimeInfoDao = mockk<SyncRuntimeInfoDao>(relaxed = true),
                        userDataPathProvider = mockk<UserDataPathProvider>(relaxed = true),
                        cliSyncGroupV4Service = cliV4,
                    )
                }
            }

            val resp = client.get("/cli/pair/v4/status")
            assertEquals(HttpStatusCode.OK, resp.status)
            val body = resp.bodyAsText()
            val obj = strictJson.parseToJsonElement(body).jsonObject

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
                obj.keys,
            )
            assertTrue(obj["windowOpen"]!!.jsonPrimitive.boolean)
            assertFalse(obj["windowLocked"]!!.jsonPrimitive.boolean)
            assertEquals("sess_status_1", obj["sessionId"]!!.jsonPrimitive.content)
            assertEquals("482917", obj["pin"]!!.jsonPrimitive.content)
            assertEquals("npp4://v4/signed_status", obj["inviteUri"]!!.jsonPrimitive.content)
            assertEquals(9_999_999L, obj["expiresAtMs"]!!.jsonPrimitive.long)
            assertEquals(10_059_999L, obj["graceEndsAtMs"]!!.jsonPrimitive.long)

            val beaconObj = obj["discoveredPeers"]!!.jsonArray.single().jsonObject
            assertEquals(
                setOf("p4Tag", "deviceName", "deviceId", "signPubFingerprint", "endpoints"),
                beaconObj.keys,
            )
            assertEquals("a1b2c3d4", beaconObj["p4Tag"]!!.jsonPrimitive.content)
            assertEquals("Win11 Desktop", beaconObj["deviceName"]!!.jsonPrimitive.content)
            assertEquals("npd_win11", beaconObj["deviceId"]!!.jsonPrimitive.content)
            assertEquals("AA:BB:CC:DD", beaconObj["signPubFingerprint"]!!.jsonPrimitive.content)
            assertEquals(
                listOf("10.200.0.3:13129", "192.168.1.50:13129"),
                beaconObj["endpoints"]!!.jsonArray.map { it.jsonPrimitive.content },
            )

            val approvalObj = obj["pendingApproval"]!!.jsonObject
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
                approvalObj.keys,
            )
            assertEquals("npd_linux", approvalObj["candidateDeviceId"]!!.jsonPrimitive.content)
            assertEquals("Ubuntu Workstation", approvalObj["candidateDeviceName"]!!.jsonPrimitive.content)
            assertEquals("11:22:33:44", approvalObj["candidateFingerprint"]!!.jsonPrimitive.content)
            assertEquals("MEMBER", approvalObj["requestedRole"]!!.jsonPrimitive.content)
            assertEquals("npd_linux_old", approvalObj["matchedExistingDeviceId"]!!.jsonPrimitive.content)
            assertTrue(approvalObj["matchedExistingOnline"]!!.jsonPrimitive.boolean)

            val mergeObj = obj["pendingMerge"]!!.jsonObject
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
                mergeObj.keys,
            )
            assertEquals("sess_merge_1", mergeObj["sessionId"]!!.jsonPrimitive.content)
            assertEquals("npg_local", mergeObj["localGroupId"]!!.jsonPrimitive.content)
            assertEquals(2, mergeObj["localMemberCount"]!!.jsonPrimitive.int)
            assertEquals("npg_remote", mergeObj["remoteGroupId"]!!.jsonPrimitive.content)
            assertEquals(3, mergeObj["remoteMemberCount"]!!.jsonPrimitive.int)

            // Strict round-trip deserialization confirms zero unknown/missing wire fields.
            val decoded = strictJson.decodeFromString(CliPairV4StatusResponse.serializer(), body)
            assertEquals(
                strictJson.parseToJsonElement(body),
                strictJson.parseToJsonElement(
                    strictJson.encodeToString(CliPairV4StatusResponse.serializer(), decoded),
                ),
            )
        }

    @Test
    fun `malformed json returns http 400 on cli v4 post routes instead of 500`() =
        testApplication {
            val cliV4 = CliSyncGroupV4Service(mockk(relaxed = true), mockk(relaxed = true))

            application {
                install(ContentNegotiation) { json(json) }
                install(StatusPages) {
                    exception<Throwable> { call, cause ->
                        call.respond(
                            HttpStatusCode.InternalServerError,
                            CliMessageDto(cause.message ?: "Internal error"),
                        )
                    }
                }
                routing {
                    cliRouting(
                        appInfo = AppInfo("local-app", "0.3.0", "m1b", "tester"),
                        cliPairingService = mockk(relaxed = true),
                        configManager = mockk<DesktopConfigManager>(relaxed = true),
                        pasteContentEditor = mockk<PasteContentEditor>(relaxed = true),
                        taskSubmitter = mockk<TaskSubmitter>(relaxed = true),
                        supportsPasteCopy = true,
                        pasteboardService = mockk<PasteboardService>(relaxed = true),
                        pasteDao = mockk<PasteDao>(relaxed = true),
                        pasteDataHelper = mockk<PasteDataHelper>(relaxed = true),
                        pasteItemReader = mockk<PasteItemReader>(relaxed = true),
                        pasteReleaseService = mockk<PasteReleaseService>(relaxed = true),
                        pasteTagDao = mockk<PasteTagDao>(relaxed = true),
                        searchContentService = mockk<SearchContentService>(relaxed = true),
                        syncRuntimeInfoDao = mockk<SyncRuntimeInfoDao>(relaxed = true),
                        userDataPathProvider = mockk<UserDataPathProvider>(relaxed = true),
                        cliSyncGroupV4Service = cliV4,
                    )
                }
            }

            val routes =
                listOf(
                    "/cli/pair/v4/open",
                    "/cli/pair/v4/join",
                    "/cli/pair/v4/approve",
                    "/cli/group/revoke",
                    "/cli/group/merge",
                    "/cli/group/rename",
                )
            for (route in routes) {
                val resp =
                    client.post(route) {
                        contentType(ContentType.Application.Json)
                        setBody("{bad json")
                    }
                assertEquals(HttpStatusCode.BadRequest, resp.status, "Expected 400 for malformed JSON on $route")
                val msg = json.decodeFromString(CliMessageDto.serializer(), resp.bodyAsText())
                assertEquals("Invalid request body.", msg.message)
            }
        }

    @Test
    fun `cli group merge supports live target initiation peer resolution and errors when neither exists`() =
        testApplication {
            var initiatedTarget: String? = null
            var initiatedWinner: String? = null
            val syncGroupService =
                mockk<SyncGroupService>(relaxed = true) {
                    every { status } returns
                        MutableStateFlow(
                            SyncGroupStatusSnapshot(
                                groupId = "npg_local",
                                groupName = "Local",
                                localDeviceId = "npd_local",
                                localRole = GroupMemberRecord.ROLE_ADMIN,
                                compileStatus = SyncGroupRecord.STATUS_CONVERGED,
                                epoch = 1L,
                                activeKeyEpoch = 1L,
                                activeKeyEventId = "ev_1",
                                headHashes = listOf("ev_1"),
                                members = emptyList(),
                                activeChannels =
                                    mapOf(
                                        "npd_peer_chan" to
                                            ActivePeerChannel(
                                                deviceId = "npd_peer_chan",
                                                state = PeerChannelState.ACTIVE_T1,
                                                tier = LocalRouteTier.TIER_1A,
                                                endpoint = "10.200.0.9:13129",
                                                rttMs = 1.0,
                                                channelGeneration = 1L,
                                                promotedAtMs = 1_000L,
                                            ),
                                    ),
                            ),
                        )
                }
            val pairingCoordinator =
                mockk<PairingV4Coordinator>(relaxed = true) {
                    every { state } returns MutableStateFlow(PairingV4WorkbenchState())
                }
            val cliV4 =
                CliSyncGroupV4Service(
                    syncGroupService = syncGroupService,
                    pairingV4Coordinator = pairingCoordinator,
                    onInitiateGroupMerge = { targetEndpoint, winnerGroupId ->
                        initiatedTarget = targetEndpoint
                        initiatedWinner = winnerGroupId
                        Result.success(CliMessageDto("Initiated merge with $targetEndpoint."))
                    },
                )

            application {
                install(ContentNegotiation) { json(json) }
                routing {
                    cliRouting(
                        appInfo = AppInfo("local-app", "0.3.0", "m1b", "tester"),
                        cliPairingService = mockk(relaxed = true),
                        configManager = mockk<DesktopConfigManager>(relaxed = true),
                        pasteContentEditor = mockk<PasteContentEditor>(relaxed = true),
                        taskSubmitter = mockk<TaskSubmitter>(relaxed = true),
                        supportsPasteCopy = true,
                        pasteboardService = mockk<PasteboardService>(relaxed = true),
                        pasteDao = mockk<PasteDao>(relaxed = true),
                        pasteDataHelper = mockk<PasteDataHelper>(relaxed = true),
                        pasteItemReader = mockk<PasteItemReader>(relaxed = true),
                        pasteReleaseService = mockk<PasteReleaseService>(relaxed = true),
                        pasteTagDao = mockk<PasteTagDao>(relaxed = true),
                        searchContentService = mockk<SearchContentService>(relaxed = true),
                        syncRuntimeInfoDao = mockk<SyncRuntimeInfoDao>(relaxed = true),
                        userDataPathProvider = mockk<UserDataPathProvider>(relaxed = true),
                        cliSyncGroupV4Service = cliV4,
                    )
                }
            }

            // 1. Explicit --target invokes onInitiateGroupMerge.
            val targetResp =
                client.post("/cli/group/merge") {
                    contentType(ContentType.Application.Json)
                    setBody("""{"target":"10.200.0.3:13129","winnerGroupId":"npg_winner"}""")
                }
            assertEquals(HttpStatusCode.OK, targetResp.status)
            assertEquals("10.200.0.3:13129", initiatedTarget)
            assertEquals("npg_winner", initiatedWinner)
            val targetMerge = json.decodeFromString(CliGroupMergeResponse.serializer(), targetResp.bodyAsText())
            assertTrue(targetMerge.merged)
            assertEquals("npg_winner", targetMerge.winnerGroupId)
            assertEquals("npg_local", targetMerge.loserGroupId)
            assertEquals("Initiated merge with 10.200.0.3:13129.", targetMerge.message)

            // 2. Explicit --peer resolves endpoint from activeChannels and invokes onInitiateGroupMerge.
            val peerResp =
                client.post("/cli/group/merge") {
                    contentType(ContentType.Application.Json)
                    setBody("""{"peerDeviceId":"npd_peer_chan"}""")
                }
            assertEquals(HttpStatusCode.OK, peerResp.status)
            assertEquals("10.200.0.9:13129", initiatedTarget)
            assertEquals(null, initiatedWinner)

            // 3. No pending merge and no target/peer returns HTTP 400 with clear error.
            val emptyResp =
                client.post("/cli/group/merge") {
                    contentType(ContentType.Application.Json)
                    setBody("""{}""")
                }
            assertEquals(HttpStatusCode.BadRequest, emptyResp.status)
            val errMsg = json.decodeFromString(CliMessageDto.serializer(), emptyResp.bodyAsText())
            assertTrue(errMsg.message.contains("No pending multi-group merge"))
        }
}

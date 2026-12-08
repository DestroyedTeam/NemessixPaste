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
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupStatusSnapshot
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4JoinOutcome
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
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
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
}

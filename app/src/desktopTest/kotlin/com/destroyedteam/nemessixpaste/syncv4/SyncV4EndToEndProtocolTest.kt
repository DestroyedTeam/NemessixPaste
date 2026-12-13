package com.destroyedteam.nemessixpaste.syncv4

import com.destroyedteam.nemessixpaste.core.nativecore.DesktopSyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.db.TestDriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SqlSyncGroupDao
import com.destroyedteam.nemessixpaste.net.routing.syncV4Routing
import com.destroyedteam.nemessixpaste.net.ws.WsV4ActiveConnections
import com.destroyedteam.nemessixpaste.net.ws.WsV4ClientConnector
import com.destroyedteam.nemessixpaste.net.ws.WsV4FrameType
import com.destroyedteam.nemessixpaste.net.ws.sendEncryptedWsV4Frame
import com.destroyedteam.nemessixpaste.net.ws.wsV4Routing
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.secure.SyncSecretBox
import com.destroyedteam.nemessixpaste.syncv4.dedup.SyncEventDedupGate
import com.destroyedteam.nemessixpaste.syncv4.dedup.WatermarkAdvanceOutcome
import com.destroyedteam.nemessixpaste.syncv4.group.DefaultSyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.l1.L1HttpHeaders
import com.destroyedteam.nemessixpaste.syncv4.l1.L1HttpTransportException
import com.destroyedteam.nemessixpaste.syncv4.l1.L1SessionRegistry
import com.destroyedteam.nemessixpaste.syncv4.l1.SyncV4HttpClient
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.syncv4.model.UuidV7
import com.destroyedteam.nemessixpaste.syncv4.pairing.DefaultPairingV4Coordinator
import com.destroyedteam.nemessixpaste.syncv4.pairing.PairingV4RateLimiter
import com.destroyedteam.nemessixpaste.syncv4.routing.LocalRouteTier
import com.destroyedteam.nemessixpaste.syncv4.routing.PeerChannelArbiterService
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import io.ktor.client.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.server.websocket.WebSockets as ServerWebSockets

/**
 * End-to-end M1B protocol verification backed by the REAL Rust `nemessix-core` cdylib
 * ([DesktopSyncV4CryptoGateway]), REAL SQLDelight v5 database ([TestDriverFactory]),
 * and REAL Ktor HTTP + WebSocket routing (`syncV4Routing` + `wsV4Routing`).
 */
class SyncV4EndToEndProtocolTest {

    private val crypto = DesktopSyncV4CryptoGateway()
    private val codecs = getCodecsUtils()
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    private class InMemorySecretBox : SyncSecretBox {
        override suspend fun seal(plaintext: ByteArray): ByteArray = plaintext.copyOf()

        override suspend fun open(ciphertext: ByteArray): ByteArray = ciphertext.copyOf()
    }

    private data class PeerNode(
        val name: String,
        val dao: SqlSyncGroupDao,
        val groupService: DefaultSyncGroupService,
        val sessionRegistry: L1SessionRegistry,
        val dedupGate: SyncEventDedupGate,
        val arbiter: PeerChannelArbiterService,
        val rateLimiter: PairingV4RateLimiter,
        val activeWs: WsV4ActiveConnections,
        val receivedEnvelopes: CopyOnWriteArrayList<SyncEventEnvelope>,
    )

    private fun createNode(
        name: String,
        platform: String = "macOS",
        hardwareUuid: String? = null,
        clockMs: () -> Long = { System.currentTimeMillis() },
    ): PeerNode {
        val db = createDatabase(TestDriverFactory())
        val dao = SqlSyncGroupDao(db)
        val activeWs = WsV4ActiveConnections()
        val sessionRegistry =
            L1SessionRegistry(
                crypto = crypto,
                nowMs = clockMs,
                onPeerSessionsEvicted = { peerId, _ -> activeWs.closePeerConnections(peerId, "L1 session evicted") },
            )
        val groupService =
            DefaultSyncGroupService(
                crypto = crypto,
                syncGroupDao = dao,
                secretBox = InMemorySecretBox(),
                localDeviceNameProvider = { name },
                localPlatformProvider = { platform },
                localHardwareUuidProvider = { hardwareUuid?.encodeToByteArray() },
                onMemberRevoked = { revokedId ->
                    activeWs.closePeerConnectionsForRevocation(revokedId)
                    sessionRegistry.evictPeer(revokedId)
                },
                nowMs = clockMs,
            )
        val dedupGate =
            SyncEventDedupGate(
                syncGroupDao = dao,
                advanceWatermarkFn = { groupId, originDeviceId, highSeq, seenBitmapB64, originSeq ->
                    crypto
                        .advanceWatermark(
                            buildJsonObject {
                                put("groupId", groupId)
                                put("originDeviceId", originDeviceId)
                                put("highSeq", highSeq)
                                if (!seenBitmapB64.isNullOrBlank()) {
                                    put("seenBitmapB64", seenBitmapB64)
                                }
                                put("originSeq", originSeq)
                            }.toString(),
                        ).map { resp ->
                            WatermarkAdvanceOutcome(
                                verdict = resp["verdict"]!!.jsonPrimitive.content,
                                highSeq = resp["highSeq"]!!.jsonPrimitive.long,
                                seenBitmapB64 = resp["seenBitmapB64"]!!.jsonPrimitive.content,
                            )
                        }
                },
                nowMs = clockMs,
            )
        val arbiter =
            PeerChannelArbiterService(
                localDeviceId = name,
                probeFn = { _, _, _ -> Result.failure(IllegalStateException("unused")) },
                nowMs = clockMs,
                localDeviceIdProvider = { groupService.status.value?.localDeviceId ?: name },
            )
        return PeerNode(
            name = name,
            dao = dao,
            groupService = groupService,
            sessionRegistry = sessionRegistry,
            dedupGate = dedupGate,
            arbiter = arbiter,
            rateLimiter = PairingV4RateLimiter(nowMs = clockMs),
            activeWs = activeWs,
            receivedEnvelopes = CopyOnWriteArrayList(),
        )
    }

    private fun Application.mountNodeRoutes(
        node: PeerNode,
        pairingCoordinator: DefaultPairingV4Coordinator,
        clockMs: () -> Long = { System.currentTimeMillis() },
    ) {
        install(ServerWebSockets)
        routing {
            syncV4Routing(
                crypto = crypto,
                syncGroupService = node.groupService,
                sessionRegistry = node.sessionRegistry,
                pairingCoordinator = pairingCoordinator,
                dedupGate = node.dedupGate,
                channelArbiter = node.arbiter,
                onReceivePasteEnvelope = { _, env ->
                    node.receivedEnvelopes.add(env)
                    com.destroyedteam.nemessixpaste.net.routing
                        .SyncV4PasteReceiveOutcome()
                },
                onPullPasteBatch = { _, _, _ -> """[{"id":1,"text":"hello-v4"}]""".encodeToByteArray() },
                onPullIcon = { _, source, _ ->
                    if (source == "com.apple.Terminal") byteArrayOf(1, 2, 3, 4) else null
                },
                nowMs = clockMs,
            )
            wsV4Routing(
                crypto = crypto,
                syncGroupService = node.groupService,
                sessionRegistry = node.sessionRegistry,
                dedupGate = node.dedupGate,
                channelArbiter = node.arbiter,
                activeConnections = node.activeWs,
                onReceivePasteEnvelope = { _, env ->
                    node.receivedEnvelopes.add(env)
                    com.destroyedteam.nemessixpaste.net.routing
                        .SyncV4PasteReceiveOutcome()
                },
                nowMs = clockMs,
            )
        }
    }

    @Test
    fun `2-RTT SPAKE2 PIN pairing converges groupId, members, and GSK without leaking raw hardware UUID`() =
        testApplication {
            assertTrue(crypto.isAvailable, "nemessix-core native cdylib must be loaded for M1B tests")
            val rawHwUuidB = "HW-UUID-SECRET-NEVER-PERSIST-99887766"
            val nodeA = createNode("MacBook-A", hardwareUuid = "HW-UUID-NODE-A-112233")
            val nodeB = createNode("Windows-B", platform = "Windows", hardwareUuid = rawHwUuidB)
            nodeA.groupService.ensureInitialized()
            nodeB.groupService.ensureInitialized()

            lateinit var coordA: DefaultPairingV4Coordinator
            application {
                coordA =
                    DefaultPairingV4Coordinator(
                        crypto = crypto,
                        syncGroupService = nodeA.groupService,
                        localDeviceNameProvider = { nodeA.name },
                        localPlatformProvider = { "macOS" },
                        localEndpointsProvider = { listOf("http://localhost") },
                        localHardwareUuidProvider = { "HW-UUID-NODE-A-112233".encodeToByteArray() },
                        rateLimiter = nodeA.rateLimiter,
                    )
                mountNodeRoutes(nodeA, coordA)
            }
            startApplication()

            val wb = coordA.openWorkbench(role = "ADMIN", unattended = true)
            assertTrue(wb.windowOpen)
            val pin = assertNotNull(wb.pin)
            assertEquals(6, pin.length)
            assertTrue(wb.inviteUri!!.startsWith("npp4://v4/"))

            val coordB =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = nodeB.groupService,
                    localDeviceNameProvider = { nodeB.name },
                    localPlatformProvider = { "Windows" },
                    localEndpointsProvider = { listOf("http://localhost") },
                    localHardwareUuidProvider = { rawHwUuidB.encodeToByteArray() },
                    httpClient = client,
                )

            val outcome =
                coordB.joinPeer(
                    pin = wb.pin,
                    targetEndpoint = "http://localhost",
                    requestedRole = "ADMIN",
                )
            assertTrue(
                outcome.paired,
                "Expected SPAKE2 PIN pairing to succeed: ${outcome.errorCode} ${outcome.message}",
            )

            val groupA = nodeA.groupService.getActiveGroup()
            val groupB = nodeB.groupService.getActiveGroup()
            assertEquals(groupA.groupId, groupB.groupId)
            assertEquals(2, nodeA.groupService.getActiveMembers().size)
            assertEquals(2, nodeB.groupService.getActiveMembers().size)
            assertEquals(nodeA.groupService.getCurrentActiveGskB64(), nodeB.groupService.getCurrentActiveGskB64())

            // Hard Red Line: Raw osHardwareUuid must NEVER appear in DB members or roster events!
            val allEventsA = nodeA.groupService.getAllRosterEventsJson().joinToString("\n")
            val allEventsB = nodeB.groupService.getAllRosterEventsJson().joinToString("\n")
            assertFalse(rawHwUuidB in allEventsA, "Raw hardware UUID must never appear in roster events")
            assertFalse(rawHwUuidB in allEventsB, "Raw hardware UUID must never appear in roster events")
            val memberBOnA =
                nodeA.groupService.getActiveMembers().first { it.deviceId == groupB.localDeviceId }
            assertNotNull(memberBOnA.machineHint, "Salted machineHint should be stored for reinstall detection")
            assertFalse(rawHwUuidB in memberBOnA.machineHint!!)
            assertEquals(16, memberBOnA.machineHint!!.length)
        }

    @Test
    fun `tampered npp4 URI rejected before dialing and valid one-time token rejects replay with 410`() =
        testApplication {
            assertTrue(crypto.isAvailable)
            val nodeA = createNode("Mac-Acceptor")
            val nodeB = createNode("Linux-Joiner", platform = "Linux")
            val nodeC = createNode("Win-Replay", platform = "Windows")
            nodeA.groupService.ensureInitialized()
            nodeB.groupService.ensureInitialized()
            nodeC.groupService.ensureInitialized()

            lateinit var coordA: DefaultPairingV4Coordinator
            application {
                coordA =
                    DefaultPairingV4Coordinator(
                        crypto = crypto,
                        syncGroupService = nodeA.groupService,
                        localDeviceNameProvider = { nodeA.name },
                        localPlatformProvider = { "macOS" },
                        localEndpointsProvider = { listOf("http://localhost") },
                        rateLimiter = nodeA.rateLimiter,
                    )
                mountNodeRoutes(nodeA, coordA)
            }
            startApplication()

            val wb = coordA.openWorkbench(role = "MEMBER", unattended = true)
            val validUri = assertNotNull(wb.inviteUri)
            // Tamper the signed base64url payload/signature (flip a character in the middle of the token)
            val flipIdx = validUri.length - 4
            val flippedChar = if (validUri[flipIdx] == 'A') 'B' else 'A'
            val tamperedUri = validUri.substring(0, flipIdx) + flippedChar + validUri.substring(flipIdx + 1)
            assertNotEquals(validUri, tamperedUri)

            val coordB =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = nodeB.groupService,
                    localDeviceNameProvider = { nodeB.name },
                    localPlatformProvider = { "Linux" },
                    localEndpointsProvider = { listOf("http://localhost") },
                    httpClient = client,
                )

            // 1. Tampered URI must fail signature verification locally (never dialing)
            val tamperedOutcome = coordB.joinPeer(inviteUri = tamperedUri)
            assertFalse(tamperedOutcome.paired)
            assertEquals("PAIRING_INVITE_INVALID", tamperedOutcome.errorCode)

            // 2. Valid signed npp4:// succeeds and assigns MEMBER role
            val validOutcome = coordB.joinPeer(inviteUri = validUri, requestedRole = "MEMBER")
            assertTrue(validOutcome.paired, "Valid npp4:// failed: ${validOutcome.errorCode} ${validOutcome.message}")
            val bMember =
                nodeA.groupService.getActiveMembers().first {
                    it.deviceId == nodeB.groupService.getLocalIdentity().deviceId
                }
            assertEquals(GroupMemberRecord.ROLE_MEMBER, bMember.role)

            // 3. Replaying the same one-time npp4:// token by Device C must be rejected (410 TOKEN_ALREADY_CONSUMED)
            val coordC =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = nodeC.groupService,
                    localDeviceNameProvider = { nodeC.name },
                    localPlatformProvider = { "Windows" },
                    localEndpointsProvider = { listOf("http://localhost") },
                    httpClient = client,
                )
            val replayOutcome = coordC.joinPeer(inviteUri = validUri)
            assertFalse(replayOutcome.paired)
            assertEquals("PAIRING_INVITE_CONSUMED", replayOutcome.errorCode)
        }

    @Test
    fun `reinstall triggers REPLACE_MEMBER when offline and Clone VM protection keeps online peer intact`() =
        testApplication {
            assertTrue(crypto.isAvailable)
            val sharedHwUuid = "SHARED-VM-IMAGE-UUID-55443322"
            val nodeA = createNode("Host-Mac")
            val nodeB1 = createNode("Guest-VM-1", platform = "Windows", hardwareUuid = sharedHwUuid)
            val nodeB2Clone = createNode("Guest-VM-Clone", platform = "Windows", hardwareUuid = sharedHwUuid)
            val nodeB3Reinstall = createNode("Guest-VM-Reinstall", platform = "Windows", hardwareUuid = sharedHwUuid)
            nodeA.groupService.ensureInitialized()
            nodeB1.groupService.ensureInitialized()
            nodeB2Clone.groupService.ensureInitialized()
            nodeB3Reinstall.groupService.ensureInitialized()

            var onlinePeers = mutableSetOf<String>()
            lateinit var coordA: DefaultPairingV4Coordinator
            application {
                coordA =
                    DefaultPairingV4Coordinator(
                        crypto = crypto,
                        syncGroupService = nodeA.groupService,
                        localDeviceNameProvider = { nodeA.name },
                        localPlatformProvider = { "macOS" },
                        localEndpointsProvider = { listOf("http://localhost") },
                        rateLimiter = nodeA.rateLimiter,
                        isPeerOnline = { id -> id in onlinePeers },
                    )
                mountNodeRoutes(nodeA, coordA)
            }
            startApplication()

            // Pair original Guest-VM-1
            val wb1 = coordA.openWorkbench(unattended = true)
            val coordB1 =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = nodeB1.groupService,
                    localDeviceNameProvider = { nodeB1.name },
                    localPlatformProvider = { "Windows" },
                    localEndpointsProvider = { listOf("http://localhost") },
                    localHardwareUuidProvider = { sharedHwUuid.encodeToByteArray() },
                    httpClient = client,
                )
            assertTrue(coordB1.joinPeer(pin = wb1.pin, targetEndpoint = "http://localhost").paired)
            val b1Id = nodeB1.groupService.getLocalIdentity().deviceId

            // Case 1: Guest-VM-1 is ONLINE -> Guest-VM-Clone with identical hardware UUID triggers Clone VM protection!
            onlinePeers.add(b1Id)
            val wb2 = coordA.openWorkbench(unattended = false)
            val coordB2 =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = nodeB2Clone.groupService,
                    localDeviceNameProvider = { nodeB2Clone.name },
                    localPlatformProvider = { "Windows" },
                    localEndpointsProvider = { listOf("http://localhost") },
                    localHardwareUuidProvider = { sharedHwUuid.encodeToByteArray() },
                    httpClient = client,
                )
            val cloneOutcome =
                coroutineScope {
                    val joinCloneDeferred =
                        async {
                            coordB2.joinPeer(pin = wb2.pin, targetEndpoint = "http://localhost")
                        }
                    var pendingClone = coordA.state.value.pendingApproval
                    var tries = 0
                    while (pendingClone == null && tries < 50) {
                        delay(20.milliseconds)
                        pendingClone = coordA.state.value.pendingApproval
                        tries++
                    }
                    assertNotNull(pendingClone, "Clone VM must trigger explicit approval prompt")
                    assertEquals(b1Id, pendingClone.matchedExistingDeviceId)
                    assertTrue(
                        pendingClone.matchedExistingOnline,
                        "Matched existing device must be marked online (Clone VM)",
                    )
                    coordA.resolvePendingApproval(
                        pendingClone.sessionId,
                        approve = true,
                        replaceExistingDeviceId = null,
                    )
                    joinCloneDeferred.await()
                }
            assertTrue(cloneOutcome.paired)
            val membersAfterClone = nodeA.groupService.getActiveMembers()
            assertEquals(3, membersAfterClone.size, "Both original VM and clone must remain active")
            val cloneRecord =
                membersAfterClone.first {
                    it.deviceId ==
                        nodeB2Clone.groupService.getLocalIdentity().deviceId
                }
            assertNull(cloneRecord.machineHint, "Clone VM must have machineHint=null to prevent false replacement")

            // Case 2: Guest-VM-1 is OFFLINE -> Reinstall with same hardware UUID offers REPLACE_MEMBER
            onlinePeers.clear()
            val wb3 = coordA.openWorkbench(unattended = false)
            val coordB3 =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = nodeB3Reinstall.groupService,
                    localDeviceNameProvider = { nodeB3Reinstall.name },
                    localPlatformProvider = { "Windows" },
                    localEndpointsProvider = { listOf("http://localhost") },
                    localHardwareUuidProvider = { sharedHwUuid.encodeToByteArray() },
                    httpClient = client,
                )
            val reinstallOutcome =
                coroutineScope {
                    val joinReinstallDeferred =
                        async {
                            coordB3.joinPeer(pin = wb3.pin, targetEndpoint = "http://localhost")
                        }
                    var pendingReinstall = coordA.state.value.pendingApproval
                    var tries = 0
                    while (pendingReinstall == null && tries < 50) {
                        delay(20.milliseconds)
                        pendingReinstall = coordA.state.value.pendingApproval
                        tries++
                    }
                    assertNotNull(pendingReinstall)
                    assertEquals(b1Id, pendingReinstall.matchedExistingDeviceId)
                    assertFalse(
                        pendingReinstall.matchedExistingOnline,
                        "Offline reinstall must show matchedExistingOnline=false",
                    )
                    coordA.resolvePendingApproval(
                        pendingReinstall.sessionId,
                        approve = true,
                        replaceExistingDeviceId = b1Id,
                    )
                    joinReinstallDeferred.await()
                }
            assertTrue(reinstallOutcome.paired)
            val activeIdsAfterReplace =
                nodeA.groupService
                    .getActiveMembers()
                    .map { it.deviceId }
                    .toSet()
            assertFalse(b1Id in activeIdsAfterReplace, "Old reinstalled device ID must be atomically replaced")
            assertTrue(nodeB3Reinstall.groupService.getLocalIdentity().deviceId in activeIdsAfterReplace)
        }

    @Test
    fun `same machineHint joining via unattended invite URI prompts approval without PAIRING_INVALID_MODE`() =
        testApplication {
            assertTrue(crypto.isAvailable)
            val sharedHwUuid = "SHARED-HOST-UNATTENDED-UUID-9988"
            val nodeA = createNode("Host-Mac-Unattended")
            val nodeB1 = createNode("Profile-1", platform = "macOS", hardwareUuid = sharedHwUuid)
            val nodeB2 = createNode("Profile-2", platform = "macOS", hardwareUuid = sharedHwUuid)
            val nodeB3 = createNode("Profile-3", platform = "macOS", hardwareUuid = sharedHwUuid)
            val onlinePeers = mutableSetOf<String>()

            lateinit var coordA: DefaultPairingV4Coordinator
            application {
                coordA =
                    DefaultPairingV4Coordinator(
                        crypto = crypto,
                        syncGroupService = nodeA.groupService,
                        localDeviceNameProvider = { nodeA.name },
                        localPlatformProvider = { "macOS" },
                        localEndpointsProvider = { listOf("http://localhost") },
                        isPeerOnline = { it in onlinePeers },
                    )
                mountNodeRoutes(nodeA, coordA)
            }
            startApplication()

            // 1. Pair Profile-1 normally via unattended invite URI
            val wb1 = coordA.openWorkbench(role = "ADMIN", unattended = true)
            val coordB1 =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = nodeB1.groupService,
                    localDeviceNameProvider = { nodeB1.name },
                    localPlatformProvider = { "macOS" },
                    localEndpointsProvider = { listOf("http://localhost") },
                    localHardwareUuidProvider = { sharedHwUuid.encodeToByteArray() },
                    httpClient = client,
                )
            val firstOutcome = coordB1.joinPeer(inviteUri = wb1.inviteUri, targetEndpoint = "http://localhost")
            assertTrue(firstOutcome.paired, "Initial unattended invite join failed: ${firstOutcome.message}")
            val b1Id = nodeB1.groupService.getLocalIdentity().deviceId
            onlinePeers.add(b1Id)

            // 2. Profile-2 with identical hardware UUID joins via ONE_TIME_TOKEN_UNATTENDED invite URI (G6-P1-01):
            //    MUST pop pendingApproval (NOT fail with 400 PAIRING_INVALID_MODE!) and succeed on approval.
            val wb2 = coordA.openWorkbench(role = "ADMIN", unattended = true)
            val unattendedInviteUri = assertNotNull(wb2.inviteUri)
            val coordB2 =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = nodeB2.groupService,
                    localDeviceNameProvider = { nodeB2.name },
                    localPlatformProvider = { "macOS" },
                    localEndpointsProvider = { listOf("http://localhost") },
                    localHardwareUuidProvider = { sharedHwUuid.encodeToByteArray() },
                    httpClient = client,
                )
            val cloneOutcome =
                coroutineScope {
                    val joinDeferred =
                        async {
                            coordB2.joinPeer(inviteUri = unattendedInviteUri, targetEndpoint = "http://localhost")
                        }
                    var pending = coordA.state.value.pendingApproval
                    var tries = 0
                    while (pending == null && tries < 50) {
                        delay(20.milliseconds)
                        pending = coordA.state.value.pendingApproval
                        tries++
                    }
                    assertNotNull(
                        pending,
                        "Matching machineHint on unattended invite must pop interactive approval prompt",
                    )
                    assertEquals(b1Id, pending.matchedExistingDeviceId)
                    assertTrue(pending.matchedExistingOnline)
                    coordA.resolvePendingApproval(
                        pending.sessionId,
                        approve = true,
                        replaceExistingDeviceId = null,
                    )
                    joinDeferred.await()
                }
            assertTrue(
                cloneOutcome.paired,
                "Approving matching machineHint via unattended invite failed: " +
                    "${cloneOutcome.errorCode} ${cloneOutcome.message}",
            )
            val membersAfter = nodeA.groupService.getActiveMembers()
            assertEquals(3, membersAfter.size)
            val b2Record = membersAfter.first { it.deviceId == nodeB2.groupService.getLocalIdentity().deviceId }
            assertNull(b2Record.machineHint, "Approved online clone must clear machineHint")

            // 3. Replaying the now-consumed unattended invite URI must return PAIRING_INVITE_CONSUMED
            val coordB3 =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = nodeB3.groupService,
                    localDeviceNameProvider = { nodeB3.name },
                    localPlatformProvider = { "macOS" },
                    localEndpointsProvider = { listOf("http://localhost") },
                    localHardwareUuidProvider = { sharedHwUuid.encodeToByteArray() },
                    httpClient = client,
                )
            val replayOutcome =
                coordB3.joinPeer(inviteUri = unattendedInviteUri, targetEndpoint = "http://localhost")
            assertFalse(replayOutcome.paired)
            assertEquals("PAIRING_INVITE_CONSUMED", replayOutcome.errorCode)
        }

    @Test
    fun `L1 Noise_XX HTTP enforces AEAD encryption, replay rejection, stale gen 409, and probe`() =
        testApplication {
            assertTrue(crypto.isAvailable)
            val nodeA = createNode("Server-A")
            val nodeB = createNode("Client-B")
            nodeA.groupService.ensureInitialized()
            nodeB.groupService.ensureInitialized()

            lateinit var coordA: DefaultPairingV4Coordinator
            application {
                coordA =
                    DefaultPairingV4Coordinator(
                        crypto = crypto,
                        syncGroupService = nodeA.groupService,
                        localDeviceNameProvider = { nodeA.name },
                        localPlatformProvider = { "macOS" },
                        localEndpointsProvider = { listOf("http://localhost") },
                        rateLimiter = nodeA.rateLimiter,
                    )
                mountNodeRoutes(nodeA, coordA)
            }
            startApplication()

            // Pair A and B first
            val wb = coordA.openWorkbench(unattended = true)
            val coordB =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = nodeB.groupService,
                    localDeviceNameProvider = { nodeB.name },
                    localPlatformProvider = { "macOS" },
                    localEndpointsProvider = { listOf("http://localhost") },
                    httpClient = client,
                )
            assertTrue(coordB.joinPeer(pin = wb.pin, targetEndpoint = "http://localhost").paired)

            val peerAId = nodeA.groupService.getLocalIdentity().deviceId
            val peerBId = nodeB.groupService.getLocalIdentity().deviceId
            val group = nodeB.groupService.getActiveGroup()

            val httpClientB =
                SyncV4HttpClient(
                    crypto = crypto,
                    syncGroupService = nodeB.groupService,
                    sessionRegistry = nodeB.sessionRegistry,
                    httpClient = client,
                )

            // 1. Unauthenticated /sync/v4/paste MUST fail closed with 401 L1_SESSION_UNKNOWN
            val unauthResp = client.post("http://localhost/sync/v4/paste") { setBody("{}") }
            assertEquals(HttpStatusCode.Unauthorized, unauthResp.status)
            assertEquals("L1_SESSION_UNKNOWN", unauthResp.headers[L1HttpHeaders.ERROR_CODE])

            // 2. Stateless Ed25519 challenge-response probe succeeds
            val probe = httpClientB.probeEndpoint(peerAId, "http://localhost", 2_000L).getOrThrow()
            assertTrue(probe.authenticated)
            assertTrue(probe.rttMs >= 0.0)

            // 3. Handshake + mandatory L1 AEAD POST /sync/v4/paste + Dedup Gate
            val env1 =
                SyncEventEnvelope(
                    groupId = group.groupId,
                    keyEpoch = group.activeKeyEpoch,
                    keyEventId = group.activeKeyEventId,
                    eventId = UuidV7.generate(),
                    originDeviceId = peerBId,
                    originSeq = 1L,
                    originTimestampMs = 1_770_000_001_000L,
                    contentHash = "a".repeat(64),
                    pasteType = PasteType.TEXT_TYPE.type,
                    totalSize = 12L,
                    payloadCiphertext = codecs.base64Encode("hello-sync-v4".encodeToByteArray()),
                )
            val ack1 =
                httpClientB
                    .sendEnvelope(
                        peerDeviceId = peerAId,
                        endpoint = "http://localhost",
                        channelGeneration = 1L,
                        envelopeJson = json.encodeToString(env1),
                    ).getOrThrow()
            assertTrue(ack1.accepted)
            assertFalse(ack1.duplicate)
            assertEquals(1, nodeA.receivedEnvelopes.size)

            // Sending identical eventId again over L1 returns DUPLICATE_ACK and does NOT re-invoke onReceivePasteEnvelope
            val ackDup =
                httpClientB
                    .sendEnvelope(
                        peerDeviceId = peerAId,
                        endpoint = "http://localhost",
                        channelGeneration = 1L,
                        envelopeJson = json.encodeToString(env1),
                    ).getOrThrow()
            assertTrue(ackDup.accepted)
            assertTrue(ackDup.duplicate)
            assertEquals(1, nodeA.receivedEnvelopes.size)

            // 4. Mandatory L1 AEAD GET /sync/v4/pull/pasteBatch & /sync/v4/pull/icon/{source}
            val batchResp =
                httpClientB
                    .sendEncryptedRequest(
                        peerDeviceId = peerAId,
                        endpoint = "http://localhost",
                        method = "GET",
                        path = "/sync/v4/pull/pasteBatch",
                        query = "limit=10",
                        channelGeneration = 1L,
                    ).getOrThrow()
            assertEquals(200, batchResp.statusCode)
            assertTrue("hello-v4" in batchResp.bodyAsText())

            val iconResp =
                httpClientB
                    .sendEncryptedRequest(
                        peerDeviceId = peerAId,
                        endpoint = "http://localhost",
                        method = "GET",
                        path = "/sync/v4/pull/icon/com.apple.Terminal",
                        channelGeneration = 1L,
                    ).getOrThrow()
            assertEquals(200, iconResp.statusCode)
            assertEquals(4, iconResp.bodyBytes.size)

            // 5. Raw HTTP Replay attack (re-sending an already-seen reqSeq/reqSalt/reqMac) MUST be rejected with 401 L1_REPLAY_DUPLICATE
            val activeSession = assertNotNull(nodeB.sessionRegistry.getActiveForPeer(peerAId))
            val reqHdrSha =
                com.destroyedteam.nemessixpaste.syncv4.l1.L1HttpCryptoHelper.computeRequestHeaderSha256B64(
                    crypto,
                    "application/json",
                    0,
                )
            val sealedReq =
                crypto
                    .l1HttpSealRequest(
                        buildJsonObject {
                            put("sessionHandle", activeSession.handle)
                            put("method", "GET")
                            put("path", "/sync/v4/pull/pasteBatch")
                            put("query", "limit=5")
                            put("headerSha256B64", reqHdrSha)
                            put("chunkIndex", 0)
                            put("plaintextB64", "")
                        }.toString(),
                    ).getOrThrow()
            val rawCall: suspend () -> HttpResponse = {
                client.get("http://localhost/sync/v4/pull/pasteBatch?limit=5") {
                    header(L1HttpHeaders.SESSION_ID, sealedReq["sessionIdB64"]!!.jsonPrimitive.content)
                    header(L1HttpHeaders.CHANNEL_GEN, sealedReq["channelGeneration"]!!.jsonPrimitive.long.toString())
                    header(L1HttpHeaders.REQ_SEQ, sealedReq["reqSeq"]!!.jsonPrimitive.long.toString())
                    header(L1HttpHeaders.REQ_SALT, sealedReq["reqSaltB64"]!!.jsonPrimitive.content)
                    header(L1HttpHeaders.REQ_MAC, sealedReq["reqMacB64"]!!.jsonPrimitive.content)
                    header(L1HttpHeaders.HEADER_SHA256, reqHdrSha)
                    header(L1HttpHeaders.CHUNK_INDEX, "0")
                    header(
                        L1HttpHeaders.GET_FRAMED_BODY_B64,
                        sealedReq["blocksB64"]!!
                            .jsonArray
                            .first()
                            .jsonPrimitive.content,
                    )
                }
            }
            assertEquals(HttpStatusCode.OK, rawCall().status)
            val replayResp = rawCall()
            assertEquals(HttpStatusCode.Unauthorized, replayResp.status)
            assertEquals("L1_REPLAY_DUPLICATE", replayResp.headers[L1HttpHeaders.ERROR_CODE])

            // 6. Stale channelGeneration after promotion MUST be rejected with 409 L1_STALE_CHANNEL_GEN
            nodeA.arbiter.acceptOwnerPromotion(
                peerDeviceId = peerBId,
                endpoint = "10.200.0.2:18990",
                localTier = LocalRouteTier.TIER_1A,
                newGen = 2L,
            )
            val staleErr =
                assertFailsWith<L1HttpTransportException> {
                    httpClientB
                        .sendEnvelope(
                            peerDeviceId = peerAId,
                            endpoint = "http://localhost",
                            channelGeneration = 1L,
                            envelopeJson = json.encodeToString(env1.copy(eventId = UuidV7.generate(), originSeq = 2L)),
                        ).getOrThrow()
                }
            assertEquals(409, staleErr.statusCode)
            assertEquals("L1_STALE_CHANNEL_GEN", staleErr.errorCode)
        }

    private fun pairNodesViaHttp(
        acceptor: PeerNode,
        joiner: PeerNode,
        role: String = GroupMemberRecord.ROLE_ADMIN,
    ) {
        testApplication {
            lateinit var coordAcceptor: DefaultPairingV4Coordinator
            application {
                coordAcceptor =
                    DefaultPairingV4Coordinator(
                        crypto = crypto,
                        syncGroupService = acceptor.groupService,
                        localDeviceNameProvider = { acceptor.name },
                        localPlatformProvider = { "macOS" },
                        localEndpointsProvider = { listOf("http://localhost") },
                        rateLimiter = acceptor.rateLimiter,
                    )
                mountNodeRoutes(acceptor, coordAcceptor)
            }
            startApplication()

            val wb = coordAcceptor.openWorkbench(role = role, unattended = true)
            val coordJoiner =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = joiner.groupService,
                    localDeviceNameProvider = { joiner.name },
                    localPlatformProvider = { "macOS" },
                    localEndpointsProvider = { listOf("http://localhost") },
                    httpClient = client,
                )
            val outcome =
                coordJoiner.joinPeer(
                    pin = wb.pin,
                    targetEndpoint = "http://localhost",
                    requestedRole = role,
                )
            assertTrue(
                outcome.paired,
                "Expected pairing ${acceptor.name}<->${joiner.name} to succeed: ${outcome.errorCode} ${outcome.message}",
            )
        }
    }

    @Test
    fun `3-device Gossip auto-trusts A-C, revokes peer immediately, resolves 2-admin conflict, and merges groups`() =
        runTest {
            assertTrue(crypto.isAvailable)
            val nodeA = createNode("Admin-A")
            val nodeB = createNode("Admin-B")
            val nodeC = createNode("Admin-C")
            nodeA.groupService.ensureInitialized()
            nodeB.groupService.ensureInitialized()
            nodeC.groupService.ensureInitialized()

            val idA = nodeA.groupService.getLocalIdentity()
            val idB = nodeB.groupService.getLocalIdentity()
            val idC = nodeC.groupService.getLocalIdentity()

            // A <-> B via real 2-RTT SPAKE2 Pairing v4
            pairNodesViaHttp(nodeA, nodeB)

            // B <-> C via real 2-RTT SPAKE2 Pairing v4 (A never directly paired with C!)
            pairNodesViaHttp(nodeB, nodeC)

            // Gossip B -> A: A now automatically trusts C without re-pairing!
            nodeA.groupService.ingestRemoteRosterEvents(nodeB.groupService.getAllRosterEventsJson()).getOrThrow()
            val activeIdsOnA =
                nodeA.groupService
                    .getActiveMembers()
                    .map { it.deviceId }
                    .toSet()
            assertEquals(setOf(idA.deviceId, idB.deviceId, idC.deviceId), activeIdsOnA)

            // A endorses C upon first direct contact -> ENDORSE_MEMBER emitted
            assertTrue(nodeA.groupService.endorseMemberIfNeeded(idC.deviceId).getOrThrow())
            // Calling again is idempotent (already endorsed)
            assertFalse(nodeA.groupService.endorseMemberIfNeeded(idC.deviceId).getOrThrow())

            // Revoke C from A -> GSK epoch advances & C is removed from active members
            val epochBeforeRevoke = nodeA.groupService.getActiveGroup().activeKeyEpoch
            nodeA.groupService.revokeMember(idC.deviceId, reason = "USER_REMOVED").getOrThrow()
            assertTrue(nodeA.groupService.getActiveGroup().activeKeyEpoch > epochBeforeRevoke)
            assertFalse(nodeA.groupService.getActiveMembers().any { it.deviceId == idC.deviceId })

            // Sync revocation to B so A & B are aligned as a 2-admin group {A, B}
            nodeB.groupService.ingestRemoteRosterEvents(nodeA.groupService.getAllRosterEventsJson()).getOrThrow()
            assertEquals(
                setOf(idA.deviceId, idB.deviceId),
                nodeB.groupService
                    .getActiveMembers()
                    .map { it.deviceId }
                    .toSet(),
            )

            // Concurrent 2-Admin Mutual Revocation -> CONFLICT_USER_RESOLVE!
            nodeA.groupService.revokeMember(idB.deviceId, reason = "MUTUAL_TEST").getOrThrow()
            nodeB.groupService.revokeMember(idA.deviceId, reason = "MUTUAL_TEST").getOrThrow()
            val eventsFromB = nodeB.groupService.getAllRosterEventsJson()
            nodeA.groupService.ingestRemoteRosterEvents(eventsFromB).getOrThrow()
            assertEquals(
                "CONFLICT_USER_RESOLVE",
                nodeA.groupService.getActiveGroup().compileStatus,
                "Mutual 2-admin revocation must enter CONFLICT_USER_RESOLVE",
            )
            // User resolves conflict keeping A (revoking B permanently)
            nodeA.groupService.resolveTwoAdminConflict(keepDeviceId = idA.deviceId).getOrThrow()
            assertEquals("CONVERGED", nodeA.groupService.getActiveGroup().compileStatus)
            assertEquals(
                setOf(idA.deviceId),
                nodeA.groupService
                    .getActiveMembers()
                    .map { it.deviceId }
                    .toSet(),
            )

            // Explicit Dual-Admin GROUP_MERGE with an independent Group D (and ensure revoked tombstone B stays revoked!)
            val nodeD = createNode("Admin-D")
            nodeD.groupService.ensureInitialized()
            val idD = nodeD.groupService.getLocalIdentity()
            val groupA = nodeA.groupService.getActiveGroup()
            val groupD = nodeD.groupService.getActiveGroup()
            val aHeads = json.decodeFromString<List<String>>(groupA.headHashesJson)
            val dHeads = json.decodeFromString<List<String>>(groupD.headHashesJson)

            val dEventsJson = nodeD.groupService.getAllRosterEventsJson()
            val dCompiled =
                crypto
                    .compileRoster(
                        buildJsonObject {
                            put(
                                "events",
                                buildJsonArray {
                                    dEventsJson.forEach { add(json.parseToJsonElement(it)) }
                                },
                            )
                        }.toString(),
                    ).getOrThrow()
            val dMembersArray = dCompiled["members"]!!.jsonArray

            val cosigResp =
                crypto
                    .signGroupMergeCosig(
                        buildJsonObject {
                            put("coSignerSignSecretB64", idD.signSecretKeyB64)
                            put("winnerGroupId", groupA.groupId)
                            put("loserGroupId", groupD.groupId)
                            put("winnerHeadHashes", buildJsonArray { aHeads.forEach { add(it) } })
                            put("loserHeadHashes", buildJsonArray { dHeads.forEach { add(it) } })
                            put("importedMembers", dMembersArray)
                            put("importedRevokedIds", buildJsonArray {})
                            put(
                                "winnerSelection",
                                buildJsonObject {
                                    put("mode", "EXPLICIT_DUAL_ADMIN_CHOICE")
                                    put("winnerGroupId", groupA.groupId)
                                },
                            )
                        }.toString(),
                    ).getOrThrow()

            val merged =
                nodeA.groupService
                    .executeGroupMerge(
                        remoteGroupId = groupD.groupId,
                        remoteEventsJson = nodeD.groupService.getAllRosterEventsJson(),
                        remoteCoSignerDeviceId = idD.deviceId,
                        remoteCoSignerSignPubB64 = idD.signPublicKeyB64,
                        remoteCoSignatureB64 = cosigResp["coSignatureB64"]!!.jsonPrimitive.content,
                        winnerGroupId = groupA.groupId,
                    ).getOrThrow()
            assertEquals(groupA.groupId, merged.groupId)
            val mergedActiveIds =
                nodeA.groupService
                    .getActiveMembers()
                    .map { it.deviceId }
                    .toSet()
            assertEquals(setOf(idA.deviceId, idD.deviceId), mergedActiveIds)
            assertFalse(idB.deviceId in mergedActiveIds, "Revoked tombstone must never be resurrected by GROUP_MERGE")
            assertFalse(idC.deviceId in mergedActiveIds, "Revoked tombstone must never be resurrected by GROUP_MERGE")
            assertNotEquals(groupD.groupId, merged.groupId)
        }

    @Test
    fun `ws v4 performs Noise_XX handshake, delivers encrypted PASTE_EVENT, and upgrades channelGeneration`() =
        testApplication {
            assertTrue(crypto.isAvailable)
            val nodeA = createNode("WS-Server-A")
            val nodeB = createNode("WS-Client-B")
            nodeA.groupService.ensureInitialized()
            nodeB.groupService.ensureInitialized()

            lateinit var coordA: DefaultPairingV4Coordinator
            application {
                coordA =
                    DefaultPairingV4Coordinator(
                        crypto = crypto,
                        syncGroupService = nodeA.groupService,
                        localDeviceNameProvider = { nodeA.name },
                        localPlatformProvider = { "macOS" },
                        localEndpointsProvider = { listOf("http://localhost") },
                        rateLimiter = nodeA.rateLimiter,
                    )
                mountNodeRoutes(nodeA, coordA)
            }
            startApplication()

            val wb = coordA.openWorkbench(unattended = true)
            val coordB =
                DefaultPairingV4Coordinator(
                    crypto = crypto,
                    syncGroupService = nodeB.groupService,
                    localDeviceNameProvider = { nodeB.name },
                    localPlatformProvider = { "macOS" },
                    localEndpointsProvider = { listOf("http://localhost") },
                    httpClient = client,
                )
            assertTrue(coordB.joinPeer(pin = wb.pin, targetEndpoint = "http://localhost").paired)

            val wsClient = createClient { install(ClientWebSockets) }
            val connector =
                WsV4ClientConnector(
                    crypto = crypto,
                    syncGroupService = nodeB.groupService,
                    sessionRegistry = nodeB.sessionRegistry,
                    httpClient = wsClient,
                )

            val group = nodeB.groupService.getActiveGroup()
            val env =
                SyncEventEnvelope(
                    groupId = group.groupId,
                    keyEpoch = group.activeKeyEpoch,
                    keyEventId = group.activeKeyEventId,
                    eventId = UuidV7.generate(),
                    originDeviceId = group.localDeviceId,
                    originSeq = 1L,
                    originTimestampMs = 1_770_000_009_000L,
                    contentHash = "b".repeat(64),
                    pasteType = PasteType.TEXT_TYPE.type,
                    totalSize = 9L,
                    payloadCiphertext = codecs.base64Encode("ws-v4-msg".encodeToByteArray()),
                )

            coroutineScope {
                val job =
                    launch {
                        connector.connectAndRun(
                            host = "localhost",
                            port = 80,
                            channelGeneration = 1L,
                            onConnected = { session, wsSession ->
                                val conn =
                                    WsV4ActiveConnections.LiveWsV4Connection(
                                        sessionIdB64 = session.sessionIdB64,
                                        peerDeviceId = session.peerDeviceId,
                                        channelGeneration = session.channelGeneration,
                                        wsSession = wsSession,
                                    )
                                sendEncryptedWsV4Frame(
                                    crypto = crypto,
                                    sessionRegistry = nodeB.sessionRegistry,
                                    conn = conn,
                                    sessionHandle = session.handle,
                                    frameType = WsV4FrameType.PASTE_ENVELOPE,
                                    plaintext = json.encodeToString(env).encodeToByteArray(),
                                ).getOrThrow()
                                delay(200.milliseconds)
                            },
                        )
                    }

                var waited = 0
                while (nodeA.receivedEnvelopes.isEmpty() && waited < 60) {
                    delay(20.milliseconds)
                    waited++
                }
                job.cancel()
            }
            assertEquals(1, nodeA.receivedEnvelopes.size, "Server must decrypt and deliver WS v4 PASTE_EVENT")
            assertEquals(env.eventId, nodeA.receivedEnvelopes.first().eventId)
        }
}

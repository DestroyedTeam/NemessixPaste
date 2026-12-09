package com.destroyedteam.nemessixpaste.net.routing

import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.exception.PasteException
import com.destroyedteam.nemessixpaste.exception.StandardErrorCode
import com.destroyedteam.nemessixpaste.net.ws.WsMessageHandler
import com.destroyedteam.nemessixpaste.net.ws.WsSessionManager
import com.destroyedteam.nemessixpaste.paste.CacheManager
import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.secure.SecureStore
import com.destroyedteam.nemessixpaste.sync.PastePullService
import com.destroyedteam.nemessixpaste.sync.PushSessionManager
import com.destroyedteam.nemessixpaste.sync.SyncHandler
import com.destroyedteam.nemessixpaste.sync.SyncTestFixtures.createConnectedSyncRuntimeInfo
import com.destroyedteam.nemessixpaste.utils.HEADER_APP_INSTANCE_ID
import com.destroyedteam.nemessixpaste.utils.HEADER_TARGET_APP_INSTANCE_ID
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.ktor.websocket.CloseReason
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.server.websocket.WebSockets as ServerWebSockets

class F4SecurityAndLegacyBridgeTest {

    private val jsonUtils = getJsonUtils()
    private val localAppInfo =
        AppInfo(
            appInstanceId = "local-v4-instance",
            appVersion = "0.3.0",
            appRevision = "m1b",
            userName = "tester",
        )

    @Test
    fun `legacy pull icon rejects unauthenticated caller without appInstanceId and target headers`() =
        testApplication {
            val syncRoutingApi = mockk<SyncRoutingApi>(relaxed = true)
            application {
                install(ContentNegotiation) { json(jsonUtils.JSON) }
                routing {
                    pullRouting(
                        appInfo = localAppInfo,
                        cacheManager = mockk<CacheManager>(relaxed = true),
                        pasteDao = mockk<PasteDao>(relaxed = true),
                        syncRoutingApi = syncRoutingApi,
                        userDataPathProvider = mockk<UserDataPathProvider>(relaxed = true),
                    )
                }
            }

            // Unauthenticated curl to /pull/icon/safari MUST fail (F4 fix)
            val unauth = client.get("/pull/icon/safari")
            assertEquals(HttpStatusCode.BadRequest, unauth.status)

            // Spoofed unknown peer MUST fail
            every { syncRoutingApi.getSyncHandler("spoofed-peer") } returns null
            val spoofed =
                client.get("/pull/icon/safari") {
                    header(HEADER_APP_INSTANCE_ID, "spoofed-peer")
                    header(HEADER_TARGET_APP_INSTANCE_ID, localAppInfo.appInstanceId)
                }
            assertEquals(HttpStatusCode.BadRequest, spoofed.status)
        }

    @Test
    fun `legacy bridge blocks pull pasteBatch with 403 and migrated peer gets 426 UPGRADE_REQUIRED`() =
        testApplication {
            val legacyHandler =
                mockk<SyncHandler> {
                    every { currentSyncRuntimeInfo } returns
                        createConnectedSyncRuntimeInfo(appInstanceId = "legacy-v02-peer")
                }
            val migratedHandler =
                mockk<SyncHandler> {
                    every { currentSyncRuntimeInfo } returns
                        createConnectedSyncRuntimeInfo(appInstanceId = "migrated-peer")
                }
            val syncRoutingApi =
                mockk<SyncRoutingApi> {
                    every { getSyncHandler("legacy-v02-peer") } returns legacyHandler
                    every { getSyncHandler("migrated-peer") } returns migratedHandler
                }
            val appControl =
                mockk<AppControl>(relaxed = true) {
                    coEvery { isReceiveEnabled() } returns true
                }
            application {
                install(ContentNegotiation) { json(jsonUtils.JSON) }
                routing {
                    pullRouting(
                        appInfo = localAppInfo,
                        cacheManager = mockk<CacheManager>(relaxed = true),
                        pasteDao = mockk<PasteDao>(relaxed = true),
                        syncRoutingApi = syncRoutingApi,
                        userDataPathProvider = mockk<UserDataPathProvider>(relaxed = true),
                        isLegacyMigratedToV4 = { it == "migrated-peer" },
                        isLegacyBridgePeer = { it == "legacy-v02-peer" },
                    )
                    pasteRouting(
                        appControl = appControl,
                        appInfo = localAppInfo,
                        pasteboardService = mockk<PasteboardService>(relaxed = true),
                        pasteReleaseService = mockk<PasteReleaseService>(relaxed = true),
                        pastePullService = mockk<PastePullService>(relaxed = true),
                        pasteRoutingScope = CoroutineScope(Dispatchers.Unconfined),
                        pushSessionManager = mockk<PushSessionManager>(relaxed = true),
                        syncRoutingApi = syncRoutingApi,
                        isLegacyMigratedToV4 = { it == "migrated-peer" },
                    )
                }
            }

            // Unupgraded v0.2.x peer in LegacyBridge MUST be blocked from /pull/pasteBatch (403)
            val batchResp =
                client.get("/pull/pasteBatch") {
                    header(HEADER_APP_INSTANCE_ID, "legacy-v02-peer")
                    header(HEADER_TARGET_APP_INSTANCE_ID, localAppInfo.appInstanceId)
                }
            assertEquals(HttpStatusCode.Forbidden, batchResp.status)

            // Already-migrated peer attempting downgrade to /sync/paste MUST receive 426 UPGRADE_REQUIRED
            val downgradePaste =
                client.post("/sync/paste") {
                    header(HEADER_APP_INSTANCE_ID, "migrated-peer")
                    header(HEADER_TARGET_APP_INSTANCE_ID, localAppInfo.appInstanceId)
                    contentType(ContentType.Application.Json)
                    setBody(
                        jsonUtils.JSON.encodeToString(
                            PasteData(
                                appInstanceId = "migrated-peer",
                                pasteCollection = PasteCollection(emptyList()),
                                pasteType = PasteType.TEXT_TYPE.type,
                                size = 4,
                                hash = "hash",
                            ),
                        ),
                    )
                }
            assertEquals(HttpStatusCode.UpgradeRequired, downgradePaste.status)
        }

    @Test
    fun `legacy ws sync rejects unauthenticated loopback connections without authVersion`() =
        testApplication {
            val secureStore =
                mockk<SecureStore> {
                    coEvery { existCryptPublicKey("paired-peer") } returns true
                }
            application {
                install(ServerWebSockets)
                routing {
                    wsRouting(
                        appInfo = localAppInfo,
                        secureStore = secureStore,
                        wsSessionManager = WsSessionManager(),
                        wsMessageHandler = mockk<WsMessageHandler>(relaxed = true),
                    )
                }
            }
            val wsClient = createClient { install(ClientWebSockets) }
            wsClient.webSocket("/ws/sync?appInstanceId=paired-peer&targetAppInstanceId=${localAppInfo.appInstanceId}") {
                val reason = closeReason.await()
                assertEquals(CloseReason.Codes.VIOLATED_POLICY.code, reason?.code)
            }
        }

    @Test
    fun `hasDecryptFailInCauseChain detects wrapped DECRYPT_FAIL PasteException`() {
        val inner = PasteException(StandardErrorCode.DECRYPT_FAIL.toErrorCode(), "bad key")
        val wrapped = IllegalStateException("channel closed", RuntimeException("decode failed", inner))
        assertTrue(hasDecryptFailInCauseChain(wrapped))
        assertFalse(hasDecryptFailInCauseChain(IllegalArgumentException("unrelated")))
    }
}

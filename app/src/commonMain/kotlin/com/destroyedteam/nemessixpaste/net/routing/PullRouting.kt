package com.destroyedteam.nemessixpaste.net.routing

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.dto.pull.PullFileRequest
import com.destroyedteam.nemessixpaste.exception.StandardErrorCode
import com.destroyedteam.nemessixpaste.paste.CacheManager
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.utils.failResponse
import com.destroyedteam.nemessixpaste.utils.getAppInstanceId
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.requireSyncHandler
import com.destroyedteam.nemessixpaste.utils.requireTargetAppInstance
import com.destroyedteam.nemessixpaste.utils.successResponse
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.http.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.*

fun Routing.pullRouting(
    appInfo: AppInfo,
    cacheManager: CacheManager,
    pasteDao: PasteDao,
    syncRoutingApi: SyncRoutingApi,
    userDataPathProvider: UserDataPathProvider,
    isLegacyMigratedToV4: (suspend (String) -> Boolean)? = null,
    isLegacyBridgePeer: (suspend (String) -> Boolean)? = null,
) {
    val logger = KotlinLogging.logger {}

    val fileUtils = getFileUtils()

    post("/pull/file") {
        getAppInstanceId(call)?.let { fromAppInstanceId ->
            if (!requireTargetAppInstance(call, appInfo)) return@let
            if (isLegacyMigratedToV4?.invoke(fromAppInstanceId) == true) {
                call.respond(HttpStatusCode.UpgradeRequired, "UPGRADE_REQUIRED")
                return@let
            }
            val pullFileRequest: PullFileRequest = call.receive()

            val syncHandler = requireSyncHandler(call, syncRoutingApi, fromAppInstanceId) ?: return@let

            if (!syncHandler.currentSyncRuntimeInfo.allowSend) {
                logger.debug { "sync handler ($fromAppInstanceId) not allow send" }
                failResponse(call, StandardErrorCode.SYNC_NOT_ALLOW_SEND_BY_USER.toErrorCode())
                return@let
            }

            val filesIndex =
                cacheManager.getFilesIndex(pullFileRequest.id) ?: run {
                    logger.error { "$fromAppInstanceId get ${appInfo.appInstanceId} filesIndex not found" }
                    failResponse(call, StandardErrorCode.NOT_FOUND_FILES_INDEX.toErrorCode())
                    return@let
                }

            val chunk =
                filesIndex.getChunk(pullFileRequest.chunkIndex) ?: run {
                    logger.error {
                        "$fromAppInstanceId get ${appInfo.appInstanceId} chunk out range: " +
                            "${pullFileRequest.chunkIndex}"
                    }
                    failResponse(
                        call,
                        StandardErrorCode.OUT_RANGE_CHUNK_INDEX.toErrorCode(),
                        "out range chunk index ${pullFileRequest.chunkIndex}",
                    )
                    return@let
                }

            logger.debug { "filesIndex ${pullFileRequest.chunkIndex} $chunk" }
            val producer: suspend ByteWriteChannel.() -> Unit = {
                fileUtils.readFilesChunk(chunk, this)
            }
            successResponse(call, producer)
        }
    }

    get("/pull/icon/{source}") {
        // F4 fix (RFC-004 §0.2 & §6.1): Require peer authentication & authorization on /pull/icon/{source}.
        getAppInstanceId(call)?.let { fromAppInstanceId ->
            if (!requireTargetAppInstance(call, appInfo)) return@let
            if (isLegacyMigratedToV4?.invoke(fromAppInstanceId) == true) {
                call.respond(HttpStatusCode.UpgradeRequired, "UPGRADE_REQUIRED")
                return@let
            }

            val syncHandler = requireSyncHandler(call, syncRoutingApi, fromAppInstanceId) ?: return@let

            if (!syncHandler.currentSyncRuntimeInfo.allowSend) {
                logger.debug { "sync handler ($fromAppInstanceId) not allow send icon" }
                failResponse(call, StandardErrorCode.SYNC_NOT_ALLOW_SEND_BY_USER.toErrorCode())
                return@let
            }

            val source =
                call.parameters["source"] ?: run {
                    logger.error { "source is null" }
                    failResponse(call, StandardErrorCode.NOT_FOUND_SOURCE.toErrorCode())
                    return@let
                }

            val iconPath =
                runCatching {
                    userDataPathProvider.resolveIconPath(appInfo.appInstanceId, source)
                }.getOrElse {
                    logger.warn { "icon source contains invalid characters: $source" }
                    failResponse(call, StandardErrorCode.NOT_FOUND_SOURCE.toErrorCode())
                    return@let
                }

            if (!fileUtils.existFile(iconPath)) {
                logger.error { "icon not found: $source" }
                failResponse(call, StandardErrorCode.NOT_FOUND_ICON.toErrorCode())
                return@let
            }

            val producer: suspend ByteWriteChannel.() -> Unit = {
                fileUtils.readFile(iconPath, this)
            }
            successResponse(call, producer)
        }
    }

    get("/pull/pasteBatch") {
        getAppInstanceId(call)?.let { fromAppInstanceId ->
            if (!requireTargetAppInstance(call, appInfo)) return@let
            if (isLegacyMigratedToV4?.invoke(fromAppInstanceId) == true) {
                call.respond(HttpStatusCode.UpgradeRequired, "UPGRADE_REQUIRED")
                return@let
            }
            // RFC-004 §6.1: Unupgraded v0.2.x peers in LegacyBridge have zero /pull/pasteBatch history access.
            if (isLegacyBridgePeer?.invoke(fromAppInstanceId) == true) {
                logger.warn { "Blocked /pull/pasteBatch for LegacyBridge peer $fromAppInstanceId" }
                call.respond(HttpStatusCode.Forbidden, "LEGACY_BRIDGE_RESTRICTED")
                return@let
            }

            val syncHandler = requireSyncHandler(call, syncRoutingApi, fromAppInstanceId) ?: return@let

            if (!syncHandler.currentSyncRuntimeInfo.allowSend) {
                logger.debug { "sync handler ($fromAppInstanceId) not allow send" }
                failResponse(call, StandardErrorCode.SYNC_NOT_ALLOW_SEND_BY_USER.toErrorCode())
                return@let
            }

            val createTime = call.request.queryParameters["createTime"]?.toLongOrNull()
            val limit = (call.request.queryParameters["limit"]?.toLongOrNull() ?: 10L).coerceAtMost(50L)

            val pasteDataList =
                if (createTime != null) {
                    pasteDao.getRecentPasteDataAfterCreateTime(createTime, limit)
                } else {
                    pasteDao.getRecentPasteDataByAppInstanceId(limit)
                }

            logger.debug { "pull pasteBatch by ($fromAppInstanceId): ${pasteDataList.size} items" }
            successResponse(call, pasteDataList)
        }
    }

    get("/pull/paste") {
        getAppInstanceId(call)?.let { fromAppInstanceId ->
            if (!requireTargetAppInstance(call, appInfo)) return@let
            if (isLegacyMigratedToV4?.invoke(fromAppInstanceId) == true) {
                call.respond(HttpStatusCode.UpgradeRequired, "UPGRADE_REQUIRED")
                return@let
            }

            val syncHandler = requireSyncHandler(call, syncRoutingApi, fromAppInstanceId) ?: return@let

            if (!syncHandler.currentSyncRuntimeInfo.allowSend) {
                logger.debug { "sync handler ($fromAppInstanceId) not allow send" }
                failResponse(call, StandardErrorCode.SYNC_NOT_ALLOW_SEND_BY_USER.toErrorCode())
                return@let
            }

            val pasteData =
                pasteDao.getRecentPasteDataByAppInstanceId(1).firstOrNull() ?: run {
                    logger.debug { "no paste data available for $fromAppInstanceId" }
                    failResponse(call, StandardErrorCode.SYNC_PASTE_NOT_FOUND_DATA.toErrorCode())
                    return@let
                }

            logger.debug { "pull paste by ($fromAppInstanceId): ${pasteData.id}" }
            successResponse(call, pasteData)
        }
    }
}

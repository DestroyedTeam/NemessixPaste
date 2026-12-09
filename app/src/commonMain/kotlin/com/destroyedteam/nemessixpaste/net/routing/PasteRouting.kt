package com.destroyedteam.nemessixpaste.net.routing

import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.dto.push.PushHeaders
import com.destroyedteam.nemessixpaste.dto.push.PushPrepareResponse
import com.destroyedteam.nemessixpaste.exception.PasteException
import com.destroyedteam.nemessixpaste.exception.StandardErrorCode
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.sync.PastePullService
import com.destroyedteam.nemessixpaste.sync.PushSessionManager
import com.destroyedteam.nemessixpaste.utils.failResponse
import com.destroyedteam.nemessixpaste.utils.getAppInstanceId
import com.destroyedteam.nemessixpaste.utils.requireSyncHandler
import com.destroyedteam.nemessixpaste.utils.requireTargetAppInstance
import com.destroyedteam.nemessixpaste.utils.successResponse
import io.github.oshai.kotlinlogging.KLogger
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private val logger: KLogger = KotlinLogging.logger("PasteRouting")

fun Routing.pasteRouting(
    appControl: AppControl,
    appInfo: AppInfo,
    pasteboardService: PasteboardService,
    pasteReleaseService: PasteReleaseService,
    pastePullService: PastePullService,
    pasteRoutingScope: CoroutineScope,
    pushSessionManager: PushSessionManager,
    syncRoutingApi: SyncRoutingApi,
    isLegacyMigratedToV4: (suspend (String) -> Boolean)? = null,
) {
    post("/sync/paste") {
        handleSyncPaste(
            call,
            appControl,
            appInfo,
            pasteboardService,
            pasteReleaseService,
            pastePullService,
            pasteRoutingScope,
            pushSessionManager,
            syncRoutingApi,
            isLegacyMigratedToV4,
        )
    }
}

private suspend fun handleSyncPaste(
    call: ApplicationCall,
    appControl: AppControl,
    appInfo: AppInfo,
    pasteboardService: PasteboardService,
    pasteReleaseService: PasteReleaseService,
    pastePullService: PastePullService,
    pasteRoutingScope: CoroutineScope,
    pushSessionManager: PushSessionManager,
    syncRoutingApi: SyncRoutingApi,
    isLegacyMigratedToV4: (suspend (String) -> Boolean)? = null,
) {
    val appInstanceId = getAppInstanceId(call) ?: return

    // Reject pastes addressed to a different identity. A sender pushing through a
    // stale SyncRuntimeInfo row (peer reinstalled and changed appInstanceId, same
    // address — #4894) targets the old id; storing it would duplicate every paste
    // once per stale row.
    if (!requireTargetAppInstance(call, appInfo)) return

    if (isLegacyMigratedToV4?.invoke(appInstanceId) == true) {
        logger.warn {
            "Legacy /sync/paste downgrade rejected for v4-migrated peer $appInstanceId (426 UPGRADE_REQUIRED)"
        }
        call.respond(HttpStatusCode.UpgradeRequired, "UPGRADE_REQUIRED")
        return
    }

    val syncHandler = requireSyncHandler(call, syncRoutingApi, appInstanceId) ?: return

    if (!syncHandler.currentSyncRuntimeInfo.allowReceive) {
        logger.debug { "sync handler ($appInstanceId), user not allow receive" }
        failResponse(call, StandardErrorCode.SYNC_NOT_ALLOW_RECEIVE_BY_USER.toErrorCode())
        return
    }
    if (!appControl.isReceiveEnabled()) {
        logger.debug { "sync handler ($appInstanceId), app not allow receive" }
        failResponse(call, StandardErrorCode.SYNC_NOT_ALLOW_RECEIVE_BY_APP.toErrorCode())
        return
    }

    val mode = call.request.headers[PushHeaders.SYNC_MODE]
    val pasteData = receiveRemotePasteData(call, appInstanceId) ?: return

    if (mode == PushHeaders.SYNC_MODE_PUSH) {
        handlePushPrepare(
            call,
            appInstanceId,
            pasteData,
            appControl,
            pasteReleaseService,
            pastePullService,
            pushSessionManager,
        )
    } else {
        handlePullSync(
            call,
            appInstanceId,
            pasteData,
            appControl,
            pasteboardService,
            pastePullService,
            pasteRoutingScope,
        )
    }
}

private suspend fun receiveRemotePasteData(
    call: ApplicationCall,
    appInstanceId: String,
): PasteData? =
    runCatching {
        call.receive<PasteData>().let { pasteData ->
            if (pasteData.appInstanceId != appInstanceId) {
                logger.warn { "Ignoring mismatched PasteData identity from authenticated peer $appInstanceId" }
            }
            pasteData.bindAuthenticatedRemoteIdentity(appInstanceId)
        }
    }.onFailure { e ->
        logger.error(e) { "sync handler ($appInstanceId) receive pasteData error" }
        val code =
            if (hasDecryptFailInCauseChain(e)) {
                StandardErrorCode.DECRYPT_FAIL
            } else {
                StandardErrorCode.UNKNOWN_ERROR
            }
        failResponse(call, code.toErrorCode())
    }.getOrNull()

internal fun hasDecryptFailInCauseChain(throwable: Throwable): Boolean {
    var current: Throwable? = throwable
    val visited = HashSet<Throwable>()
    while (current != null && visited.add(current)) {
        if (current is PasteException && current.match(StandardErrorCode.DECRYPT_FAIL)) {
            return true
        }
        current = current.cause
    }
    return false
}

internal fun PasteData.bindAuthenticatedRemoteIdentity(appInstanceId: String): PasteData =
    copy(
        appInstanceId = appInstanceId,
        remote = true,
    )

/**
 * Permission gating policy: the caller ([handleSyncPaste]) already ran
 * `appControl.isReceiveEnabled()` + `syncHandler.allowReceive`. The push
 * flow's subsequent /sync/file/push and /sync/paste/push/complete trust the
 * session token issued here — toggling permissions mid-session does NOT
 * abort in-flight uploads. The sender learns our decision from this response
 * (200 = go, 4xx = stop).
 */
private suspend fun handlePushPrepare(
    call: ApplicationCall,
    appInstanceId: String,
    pasteData: PasteData,
    appControl: AppControl,
    pasteReleaseService: PasteReleaseService,
    pastePullService: PastePullService,
    pushSessionManager: PushSessionManager,
) {
    if (!pasteData.isFileType()) {
        logger.warn { "push sync: paste from $appInstanceId is not file/image type, rejecting" }
        failResponse(call, StandardErrorCode.PUSH_NOT_FILE_TYPE.toErrorCode())
        return
    }

    // Reserve before the release step creates a LOADING row and preallocates
    // file slots. This bounds both in-flight preparation and active sessions.
    val reservation = pushSessionManager.tryReserve()
    if (reservation == null) {
        logger.warn { "push sync: rejected from $appInstanceId (capacity)" }
        failResponse(call, StandardErrorCode.PUSH_SESSION_REJECTED.toErrorCode())
        return
    }

    try {
        val prepared = pasteReleaseService.releaseRemotePasteDataForPush(pasteData)
        if (prepared == null) {
            failResponse(call, StandardErrorCode.PUSH_SESSION_REJECTED.toErrorCode())
            return
        }

        val session =
            pushSessionManager.create(
                reservation = reservation,
                pasteId = prepared.pasteId,
                fromAppInstanceId = appInstanceId,
                filesIndex = prepared.filesIndex,
            )
        if (session == null) {
            logger.warn { "push sync: rejected pasteId=${prepared.pasteId} (session creation)" }
            pasteReleaseService.discardPushPrepared(prepared.pasteId).onFailure { error ->
                logger.error(error) { "push sync: rollback failed for pasteId=${prepared.pasteId}" }
            }
            failResponse(call, StandardErrorCode.PUSH_SESSION_REJECTED.toErrorCode())
            return
        }

        pastePullService.updateMaxCreateTime(appInstanceId, pasteData.createTime)
        appControl.completeReceiveOperation()
        logger.debug {
            "sync handler ($appInstanceId) push prepare ok: pasteId=${prepared.pasteId} " +
                "chunkCount=${prepared.chunkCount}"
        }
        successResponse(
            call,
            PushPrepareResponse(
                pasteId = prepared.pasteId,
                chunkCount = prepared.chunkCount,
                chunkSize = prepared.chunkSize,
                sessionToken = session.token,
                needIcon = prepared.needIcon,
            ),
        )
    } finally {
        reservation.release()
    }
}

private suspend fun handlePullSync(
    call: ApplicationCall,
    appInstanceId: String,
    pasteData: PasteData,
    appControl: AppControl,
    pasteboardService: PasteboardService,
    pastePullService: PastePullService,
    pasteRoutingScope: CoroutineScope,
) {
    pasteRoutingScope.launch {
        pasteboardService
            .tryWriteRemotePasteboard(pasteData)
            .onSuccess {
                pastePullService.updateMaxCreateTime(appInstanceId, pasteData.createTime)
            }
    }
    logger.debug { "sync handler ($appInstanceId) receive pasteData: $pasteData" }
    appControl.completeReceiveOperation()
    successResponse(call)
}

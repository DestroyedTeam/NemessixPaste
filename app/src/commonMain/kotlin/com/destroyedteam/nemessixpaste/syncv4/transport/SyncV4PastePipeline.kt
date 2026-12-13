package com.destroyedteam.nemessixpaste.syncv4.transport

import com.destroyedteam.nemessixpaste.app.AppControl
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.PasteEventIndexRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupDao
import com.destroyedteam.nemessixpaste.dto.pull.PullFileRequest
import com.destroyedteam.nemessixpaste.exception.StandardErrorCode
import com.destroyedteam.nemessixpaste.net.clientapi.ClientApiResult
import com.destroyedteam.nemessixpaste.net.clientapi.FailureResult
import com.destroyedteam.nemessixpaste.net.clientapi.SuccessResult
import com.destroyedteam.nemessixpaste.net.clientapi.createFailureResult
import com.destroyedteam.nemessixpaste.net.routing.SyncV4PasteReceiveOutcome
import com.destroyedteam.nemessixpaste.net.routing.bindAuthenticatedRemoteIdentity
import com.destroyedteam.nemessixpaste.net.ws.WsV4CatchupPage
import com.destroyedteam.nemessixpaste.net.ws.WsV4OriginWatermarkEntry
import com.destroyedteam.nemessixpaste.net.ws.WsV4PasteCatchupReqPayload
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteReleaseService
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.PasteboardService
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.getAppFileType
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.DirFileInfoTree
import com.destroyedteam.nemessixpaste.presist.FileInfoTree
import com.destroyedteam.nemessixpaste.presist.FilesIndexBuilder
import com.destroyedteam.nemessixpaste.sync.FilePullResult
import com.destroyedteam.nemessixpaste.sync.FilePullService
import com.destroyedteam.nemessixpaste.sync.PastePullService
import com.destroyedteam.nemessixpaste.syncv4.contracts.ChannelSendAck
import com.destroyedteam.nemessixpaste.syncv4.crypto.SyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.syncv4.dedup.CausalEchoGuard
import com.destroyedteam.nemessixpaste.syncv4.group.SyncGroupService
import com.destroyedteam.nemessixpaste.syncv4.l1.SyncV4HttpClient
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.syncv4.model.TransferMode
import com.destroyedteam.nemessixpaste.syncv4.model.UuidV7
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getDateUtils
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import dev.whyoleg.cryptography.random.CryptographyRandom
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okio.Buffer
import okio.HashingSink
import okio.Path
import okio.Path.Companion.toPath
import okio.blackholeSink
import okio.buffer
import okio.use

/**
 * Unified SyncGroup v4 clipboard data-plane pipeline (`M1B-G-01`, `M1B-G-05`).
 *
 * Encapsulates:
 * 1. Outbound local paste dispatch to active SyncGroup v4 members (L2 CEK wrapped under GSK +
 *    manifest chunk AEAD + monotonic persistent `originSeq`, dispatched concurrently with zero
 *    fallback to legacy unencrypted routes).
 * 2. Inbound v4 envelope unwrap + synchronous local-row-first persistence so
 *    `SyncEventDedupGate.commitProcessed` always records the true local `PasteDataEntity.id`
 *    (never the remote id) without creating duplicate rows.
 * 3. Encrypted `/sync/v4/pull/file` chunk pull with whole-file SHA-256 verification against
 *    `PasteEventIndexRecord.manifestJson`, and encrypted `/sync/v4/pull/icon` pull — strictly
 *    over L1 Noise_XX AEAD with zero fallback to legacy routes.
 */
class SyncV4PastePipeline(
    private val crypto: SyncV4CryptoGateway,
    private val syncGroupService: SyncGroupService,
    internal val syncGroupDao: SyncGroupDao,
    private val httpClient: SyncV4HttpClient,
    private val pasteDao: PasteDao,
    private val pasteReleaseService: PasteReleaseService,
    private val pasteboardService: PasteboardService,
    private val appControl: AppControl,
    private val pastePullService: PastePullService,
    private val userDataPathProvider: UserDataPathProvider,
    private val causalEchoGuard: CausalEchoGuard,
    private val resolvePeerChannel: suspend (peerDeviceId: String) -> Pair<String, Long>?,
    private val sendEnvelopeFn: suspend (peerDeviceId: String, envelope: SyncEventEnvelope) -> Result<ChannelSendAck>,
    private val nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
    private val pullFileChunkViaWsFn: (
        suspend (peerDeviceId: String, chunkIndex: Int, requestJson: String) -> Result<ByteArray?>
    )? = null,
    private val pullIconViaWsFn: (
        suspend (peerDeviceId: String, source: String, originDeviceId: String?) -> Result<ByteArray?>
    )? = null,
    private val isClipboardRelayEnabled: () -> Boolean = {
        runCatching { pasteboardService.configManager.getCurrentConfig().enableClipboardRelay }.getOrDefault(false)
    },
) {

    private val logger = KotlinLogging.logger {}
    private val codecs = getCodecsUtils()
    private val dateUtils = getDateUtils()
    private val fileUtils = getFileUtils()
    private val jsonUtils = getJsonUtils()
    private val localOutboundEventMutex = Mutex()
    private val pendingFileEventMetaMutex = Mutex()
    private val pendingFileEventMeta = LinkedHashMap<Long, PendingFileEventMeta>()
    private val pendingLazyRelaysMutex = Mutex()
    private val pendingLazyRelays = LinkedHashMap<Long, Pair<String, SyncEventEnvelope>>()

    private data class PendingFileEventMeta(
        val originDeviceId: String,
        val originSeq: Long,
        val eventId: String,
        val manifestJson: String?,
    )

    private data class ManifestFileEntry(
        val relativePath: String,
        val size: Long,
        val hash: String,
        val sha256: String?,
    )

    private data class SealedPasteEnvelope(
        val envelope: SyncEventEnvelope,
        val chunkSha256: String,
        val canonicalImageSha256: String?,
        val fileEntries: List<ManifestFileEntry>,
    )

    /**
     * Returns true when [legacyAppInstanceId] has already migrated to SyncGroup v4 (or is already
     * a self-certifying `npd_` v4 identity) and must NEVER receive legacy unencrypted pastes.
     */
    suspend fun isLegacyMigratedToV4(legacyAppInstanceId: String): Boolean {
        if (legacyAppInstanceId.startsWith(V4_DEVICE_ID_PREFIX)) {
            return true
        }
        return runCatching { syncGroupService.isLegacyMigratedToV4(legacyAppInstanceId) }
            .getOrDefault(false)
    }

    /**
     * Returns true when [peerId] belongs to the SyncGroup v4 transport plane and must strictly use
     * encrypted `/sync/v4/...` routes (never falling back to legacy `/pull/file` or `/pull/icon`).
     */
    suspend fun isV4Peer(peerId: String): Boolean {
        if (peerId.startsWith(V4_DEVICE_ID_PREFIX)) {
            return true
        }
        return runCatching {
            syncGroupService.getActiveMembers().any { it.deviceId == peerId }
        }.getOrDefault(false)
    }

    /**
     * Builds, L2-seals, and concurrently dispatches a local [pasteData] to all eligible ACTIVE
     * SyncGroup v4 members. Never falls back to legacy unencrypted HTTP/WS routes.
     */
    suspend fun dispatchLocalPasteToV4Group(
        pasteData: PasteData,
        targetDeviceIds: Set<String>? = null,
    ): Map<String, ClientApiResult> {
        val group = runCatching { syncGroupService.getActiveGroup() }.getOrNull() ?: return emptyMap()
        val activeMembers = runCatching { syncGroupService.getActiveMembers() }.getOrDefault(emptyList())
        val eligibleMembers =
            activeMembers.filter { member ->
                member.deviceId != group.localDeviceId &&
                    member.allowSend &&
                    member.state == GroupMemberRecord.STATE_ACTIVE &&
                    (targetDeviceIds == null || member.deviceId in targetDeviceIds)
            }
        if (eligibleMembers.isEmpty()) {
            return emptyMap()
        }

        if (!appControl.isSendEnabled()) {
            return eligibleMembers.associate { member ->
                member.deviceId to
                    createFailureResult(
                        StandardErrorCode.SYNC_NOT_ALLOW_SEND_BY_APP,
                        "Failed to send v4 paste to ${member.deviceId}: sending disabled by app",
                    )
            }
        }

        val now = nowMs()
        val localPasteId = pasteData.id.takeIf { it > 0L }
        val envelope =
            localOutboundEventMutex.withLock {
                val existingRecord =
                    localPasteId
                        ?.let {
                            syncGroupDao.getLocalOriginPasteEventByPasteDataId(
                                groupId = group.groupId,
                                originDeviceId = group.localDeviceId,
                                pasteDataId = it,
                            )
                        }?.takeIf {
                            it.groupId == group.groupId &&
                                it.originDeviceId == group.localDeviceId &&
                                it.originSeq > 0L &&
                                it.eventId.isNotBlank()
                        }
                val originSeq =
                    existingRecord?.originSeq
                        ?: syncGroupDao.allocateNextOriginSeq(group.groupId, group.localDeviceId, now)
                val eventId = existingRecord?.eventId ?: UuidV7.generate(now)
                val originTimestampMs = existingRecord?.createdAt?.takeIf { it > 0L } ?: now
                val gskB64 = syncGroupService.getCurrentActiveGskB64()
                val sealed =
                    sealPasteEnvelope(
                        groupId = group.groupId,
                        keyEpoch = group.activeKeyEpoch,
                        keyEventId = group.activeKeyEventId,
                        gskB64 = gskB64,
                        eventId = eventId,
                        originDeviceId = group.localDeviceId,
                        originSeq = originSeq,
                        originTimestampMs = originTimestampMs,
                        hopPath = listOf(group.localDeviceId),
                        pasteData = pasteData,
                        canonicalImageSha256Override = existingRecord?.canonicalImageSha256,
                    )
                if (existingRecord == null) {
                    val manifestJson =
                        if (pasteData.isFileType()) {
                            buildFileManifestJson(pasteData.id, pasteData.size, sealed.fileEntries)
                        } else {
                            null
                        }
                    syncGroupDao.upsertPasteEventIndex(
                        PasteEventIndexRecord(
                            groupId = group.groupId,
                            originDeviceId = group.localDeviceId,
                            eventId = eventId,
                            originSeq = originSeq,
                            contentSha256 = sealed.chunkSha256,
                            canonicalImageSha256 = sealed.canonicalImageSha256,
                            pasteDataId = localPasteId,
                            transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                            manifestJson = manifestJson,
                            createdAt = originTimestampMs,
                        ),
                    )
                }
                sealed.envelope
            }

        return coroutineScope {
            eligibleMembers
                .map { member ->
                    async {
                        val result =
                            runCatching {
                                sendEnvelopeFn(member.deviceId, envelope).fold(
                                    onSuccess = { ack ->
                                        if (ack.accepted) {
                                            appControl.completeSendOperation()
                                            SuccessResult()
                                        } else {
                                            val errCode =
                                                when (ack.errorCode) {
                                                    "SYNC_NOT_ALLOW_RECEIVE",
                                                    "SYNC_NOT_ALLOW_RECEIVE_BY_APP",
                                                    -> StandardErrorCode.SYNC_NOT_ALLOW_RECEIVE_BY_APP
                                                    else -> StandardErrorCode.SYNC_PASTE_ERROR
                                                }
                                            createFailureResult(
                                                errCode,
                                                "SyncGroup v4 peer ${member.deviceId} rejected paste " +
                                                    "(${ack.errorCode ?: ack.statusCode})",
                                            )
                                        }
                                    },
                                    onFailure = { err ->
                                        createFailureResult(
                                            StandardErrorCode.SYNC_PASTE_ERROR,
                                            "Failed to send v4 paste to ${member.deviceId}: ${err.message}",
                                        )
                                    },
                                )
                            }.getOrElse { err ->
                                logger.warn(err) { "Unexpected error sending v4 paste to ${member.deviceId}" }
                                createFailureResult(
                                    StandardErrorCode.SYNC_PASTE_ERROR,
                                    "Failed to send v4 paste to ${member.deviceId}: ${err.message}",
                                )
                            }
                        member.deviceId to result
                    }
                }.awaitAll()
                .toMap()
        }
    }

    /**
     * Builds a `PASTE_CATCHUP_REQ` payload advertising our current `(originDeviceId, highSeq, seenBitmap)`
     * watermarks so reconnecting peers can immediately replay missed paste events.
     */
    suspend fun buildCatchupRequestPayload(): WsV4PasteCatchupReqPayload? {
        val group = runCatching { syncGroupService.getActiveGroup() }.getOrNull() ?: return null
        val watermarks = syncGroupDao.getAllWatermarksByGroupId(group.groupId)
        val entries =
            watermarks.map { wm ->
                WsV4OriginWatermarkEntry(
                    originDeviceId = wm.originDeviceId,
                    highSeq = wm.highSeq,
                    seenBitmapB64 = codecs.base64Encode(wm.seenBitmap),
                )
            }
        return WsV4PasteCatchupReqPayload(
            groupId = group.groupId,
            watermarks = entries,
            maxEvents = MAX_CATCHUP_EVENTS,
        )
    }

    /**
     * Re-seals and returns missed [SyncEventEnvelope]s for [peerDeviceId] based on its advertised
     * per-origin watermarks, preserving original `(groupId, eventId, originDeviceId, originSeq, createdAt)`.
     * When [isClipboardRelayEnabled] is true, also serves missed events from other active members.
     */
    suspend fun buildCatchupEnvelopesForPeer(
        peerDeviceId: String,
        request: WsV4PasteCatchupReqPayload,
    ): List<SyncEventEnvelope> = buildCatchupPageForPeer(peerDeviceId, request).envelopes

    /**
     * Paginated variant of catch-up replay with SQL pushdown (`createdAt >= memberJoinedAtMs`,
     * `pasteDataId IS NOT NULL`, `pasteState == LOADED`), strict fail-closed backward secrecy,
     * and accurate `hasMore` detection across all served origins.
     */
    suspend fun buildCatchupPageForPeer(
        peerDeviceId: String,
        request: WsV4PasteCatchupReqPayload,
    ): WsV4CatchupPage {
        val group =
            runCatching { syncGroupService.getActiveGroup() }.getOrNull()
                ?: return WsV4CatchupPage(emptyList(), hasMore = false)
        if (peerDeviceId == group.localDeviceId) return WsV4CatchupPage(emptyList(), hasMore = false)
        if (request.groupId != group.groupId || !appControl.isSendEnabled()) {
            return WsV4CatchupPage(emptyList(), hasMore = false)
        }

        val activeMembers = runCatching { syncGroupService.getActiveMembers() }.getOrDefault(emptyList())
        val targetMember =
            activeMembers.firstOrNull { member ->
                member.deviceId == peerDeviceId &&
                    member.state == GroupMemberRecord.STATE_ACTIVE &&
                    member.allowSend
            } ?: return WsV4CatchupPage(emptyList(), hasMore = false)

        // Enforce strict fail-closed backward secrecy using local monotonic addEvent.receivedAt.
        val memberJoinedAtMs = resolveMemberJoinedAtMs(group.groupId, targetMember)
        if (memberJoinedAtMs <= 0L) {
            return WsV4CatchupPage(emptyList(), hasMore = false)
        }

        val gskB64 =
            runCatching { syncGroupService.getCurrentActiveGskB64() }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: return WsV4CatchupPage(emptyList(), hasMore = false)

        val maxEvents = request.maxEvents.coerceIn(1, MAX_CATCHUP_EVENTS)
        val originsToServe =
            buildList {
                add(group.localDeviceId)
                if (isClipboardRelayEnabled()) {
                    activeMembers
                        .asSequence()
                        .filter { member ->
                            member.state == GroupMemberRecord.STATE_ACTIVE &&
                                member.deviceId != group.localDeviceId &&
                                member.deviceId != peerDeviceId
                        }.map { it.deviceId }
                        .forEach { add(it) }
                }
            }.distinct()

        val peerWatermarks = request.watermarks.associateBy { it.originDeviceId }
        val result = mutableListOf<SyncEventEnvelope>()
        val emittedPasteDataIds = HashSet<Long>()
        var hasMore = false

        for (originId in originsToServe) {
            val wm = peerWatermarks[originId]
            val bitmap =
                wm?.let { entry ->
                    runCatching { codecs.base64Decode(entry.seenBitmapB64) }
                        .getOrNull()
                        ?.takeIf { it.size == WATERMARK_BITMAP_BYTES }
                }
            val remaining = maxEvents - result.size
            val afterSeq = computeCatchupAfterSeq(wm, bitmap)
            val needed = if (remaining > 0) remaining.toLong() + 1L else 1L
            val queryLimit =
                if (wm != null && wm.highSeq > afterSeq) {
                    (wm.highSeq - afterSeq + needed).coerceAtMost(MAX_CATCHUP_QUERY_LIMIT)
                } else {
                    needed.coerceAtMost(MAX_CATCHUP_QUERY_LIMIT)
                }
            val candidates =
                syncGroupDao.getCatchupPasteEventsForOrigin(
                    groupId = group.groupId,
                    originDeviceId = originId,
                    afterSeq = afterSeq,
                    minCreatedAt = memberJoinedAtMs,
                    limit = queryLimit,
                )
            for (record in candidates) {
                if (record.createdAt < memberJoinedAtMs) continue
                if (isSeqSeenInWatermark(record.originSeq, wm, bitmap)) continue
                val pasteDataId = record.pasteDataId ?: continue
                if (pasteDataId in emittedPasteDataIds) continue
                val pasteData = pasteDao.getNoDeletePasteData(pasteDataId) ?: continue
                if (pasteData.pasteState != PasteState.LOADED) continue
                if (result.size >= maxEvents) {
                    hasMore = true
                    break
                }
                val hopPath =
                    if (originId == group.localDeviceId) {
                        listOf(group.localDeviceId)
                    } else {
                        listOf(originId, group.localDeviceId)
                    }
                val sealed =
                    runCatching {
                        sealPasteEnvelope(
                            groupId = group.groupId,
                            keyEpoch = group.activeKeyEpoch,
                            keyEventId = group.activeKeyEventId,
                            gskB64 = gskB64,
                            eventId = record.eventId,
                            originDeviceId = record.originDeviceId,
                            originSeq = record.originSeq,
                            originTimestampMs = record.createdAt,
                            hopPath = hopPath,
                            pasteData = pasteData,
                            canonicalImageSha256Override = record.canonicalImageSha256,
                        )
                    }.onFailure { err ->
                        logger.warn(err) {
                            "Failed re-sealing catch-up event=${record.eventId} origin=$originId for $peerDeviceId"
                        }
                    }.getOrNull() ?: continue
                emittedPasteDataIds.add(pasteDataId)
                result.add(sealed.envelope)
            }
            if (hasMore) break
        }
        return WsV4CatchupPage(envelopes = result, hasMore = hasMore)
    }

    /**
     * Resolves the strictly local, monotonic timestamp at which [peerDeviceId] joined the active
     * SyncGroup (`GroupRosterEventEntity.receivedAt`). Fail-closed: returns `0L` if unknown.
     */
    suspend fun resolveMemberJoinedAtMsForPeer(peerDeviceId: String): Long {
        val group = runCatching { syncGroupService.getActiveGroup() }.getOrNull() ?: return 0L
        if (peerDeviceId == group.localDeviceId) return 0L
        val member =
            runCatching { syncGroupService.getActiveMembers() }
                .getOrDefault(emptyList())
                .firstOrNull {
                    it.deviceId == peerDeviceId && it.state == GroupMemberRecord.STATE_ACTIVE
                } ?: return 0L
        return resolveMemberJoinedAtMs(group.groupId, member)
    }

    private suspend fun resolveMemberJoinedAtMs(
        groupId: String,
        member: GroupMemberRecord,
    ): Long {
        val addEvent =
            runCatching { syncGroupDao.getRosterEventById(member.addEventId) }
                .getOrNull()
                ?.takeIf { it.groupId == groupId }
        return addEvent?.receivedAt?.takeIf { it > 0L } ?: 0L
    }

    /**
     * Triggered after a remote file paste transitions to [PasteState.LOADED] so any deferred
     * `LAZY_PULL` relay for [pasteDataId] is now safely forwarded once file bytes are on disk.
     */
    suspend fun onLocalFilePasteLoaded(pasteDataId: Long) {
        if (pasteDataId <= 0L) return
        val localPaste = runCatching { pasteDao.getNoDeletePasteData(pasteDataId) }.getOrNull() ?: return
        if (localPaste.pasteState != PasteState.LOADED) return
        val pending = pendingLazyRelaysMutex.withLock { pendingLazyRelays.remove(pasteDataId) } ?: return
        runCatching {
            relayAcceptedEnvelopeIfEnabled(pending.first, pending.second)
        }.onFailure { err ->
            if (err is CancellationException) throw err
            logger.warn(err) {
                "Failed deferred relay of LAZY_PULL event=${pending.second.eventId} for pasteId=$pasteDataId"
            }
        }
    }

    /**
     * Forwards an accepted L2-encrypted [envelope] to other eligible ACTIVE group members when
     * clipboard relay is enabled, preserving ciphertext/wrapped-CEK untouched and enforcing
     * loop-free `hopPath` validation via `crypto.validateHopPath` (max 2 hops).
     *
     * For [TransferMode.LAZY_PULL] envelopes, defers relaying until the local file paste reaches
     * [PasteState.LOADED] so downstream peers never pull incomplete 0-byte placeholders.
     */
    suspend fun relayAcceptedEnvelopeIfEnabled(
        sourcePeerDeviceId: String,
        envelope: SyncEventEnvelope,
    ) {
        if (!isClipboardRelayEnabled()) return
        if (!appControl.isSendEnabled()) return
        val group = runCatching { syncGroupService.getActiveGroup() }.getOrNull() ?: return
        if (envelope.groupId != group.groupId) return
        val localId = group.localDeviceId
        if (envelope.originDeviceId == localId ||
            localId in envelope.hopPath ||
            envelope.hopPath.size >= MAX_RELAY_HOPS
        ) {
            return
        }
        val hopValidation =
            crypto
                .validateHopPath(
                    buildJsonObject {
                        put("localDeviceId", localId)
                        put("hopPath", buildJsonArray { envelope.hopPath.forEach { add(it) } })
                    }.toString(),
                ).getOrNull() ?: return
        val isValid = hopValidation["valid"]?.jsonPrimitive?.booleanOrNull == true
        val verdict = hopValidation["verdict"]?.jsonPrimitive?.contentOrNull
        if (!isValid || verdict != "Eligible") return

        if (envelope.transferMode == TransferMode.LAZY_PULL) {
            val eventRecord =
                syncGroupDao.getPasteEventByKey(
                    groupId = group.groupId,
                    originDeviceId = envelope.originDeviceId,
                    eventId = envelope.eventId,
                )
            val localPasteId =
                eventRecord?.pasteDataId
                    ?: findPendingLocalPasteIdByEvent(envelope.originDeviceId, envelope.eventId)
                    ?: return
            val localPaste = pasteDao.getNoDeletePasteData(localPasteId) ?: return
            if (localPaste.pasteState != PasteState.LOADED) {
                pendingLazyRelaysMutex.withLock {
                    pendingLazyRelays.remove(localPasteId)
                    while (pendingLazyRelays.size >= MAX_PENDING_LAZY_RELAYS) {
                        val oldestKey = pendingLazyRelays.keys.firstOrNull() ?: break
                        pendingLazyRelays.remove(oldestKey)
                    }
                    pendingLazyRelays[localPasteId] = sourcePeerDeviceId to envelope
                }
                val rechecked = pasteDao.getNoDeletePasteData(localPasteId)
                if (rechecked?.pasteState != PasteState.LOADED) {
                    return
                }
                val stillOwned =
                    pendingLazyRelaysMutex.withLock {
                        pendingLazyRelays.remove(localPasteId) != null
                    }
                if (!stillOwned) return
            }
        }

        val targets =
            runCatching { syncGroupService.getActiveMembers() }
                .getOrDefault(emptyList())
                .filter { member ->
                    member.state == GroupMemberRecord.STATE_ACTIVE &&
                        member.allowSend &&
                        member.deviceId != localId &&
                        member.deviceId != sourcePeerDeviceId &&
                        member.deviceId != envelope.originDeviceId &&
                        member.deviceId !in envelope.hopPath
                }
        if (targets.isEmpty()) return

        val relayedEnvelope = envelope.copy(hopPath = envelope.hopPath + localId)
        coroutineScope {
            targets
                .map { member ->
                    async {
                        try {
                            sendEnvelopeFn(member.deviceId, relayedEnvelope).onFailure { err ->
                                logger.debug(err) {
                                    "Relay of event=${envelope.eventId} to ${member.deviceId} failed"
                                }
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (err: Throwable) {
                            logger.debug(err) {
                                "Unexpected error relaying event=${envelope.eventId} to ${member.deviceId}"
                            }
                        }
                    }
                }.awaitAll()
        }
    }

    /**
     * Unwraps an incoming [SyncEventEnvelope], records causal echo suppression, and synchronously
     * persists the local `PasteDataEntity` row BEFORE returning [SyncV4PasteReceiveOutcome] so
     * `SyncEventDedupGate.commitProcessed` stores the true local `PasteDataEntity.id` with zero
     * duplicate rows.
     */
    suspend fun receiveAndPersistV4Envelope(
        peerDeviceId: String,
        envelope: SyncEventEnvelope,
    ): SyncV4PasteReceiveOutcome {
        if (!appControl.isReceiveEnabled()) {
            return SyncV4PasteReceiveOutcome(pasteDataId = null)
        }

        val plaintextBytes = decryptEnvelopePayload(envelope)
        val parsedPasteData = jsonUtils.JSON.decodeFromString<PasteData>(plaintextBytes.decodeToString())
        val remotePasteId = parsedPasteData.id
        val boundPasteData = parsedPasteData.bindAuthenticatedRemoteIdentity(peerDeviceId)

        causalEchoGuard.recordRemoteClipboardWrite(
            remoteEventId = envelope.eventId,
            pasteType = envelope.pasteType,
            contentSha256 = envelope.contentHash,
            canonicalImageSha256 = envelope.canonicalImageSha256,
        )

        return if (!boundPasteData.isFileType()) {
            // Persist ONCE synchronously to obtain the real local PasteDataEntity.id, then
            // write to the OS clipboard via tryWritePasteboard(localOnly=true) without calling
            // tryWriteRemotePasteboard (which would insert a duplicate row).
            val localId = pasteDao.createPasteData(boundPasteData, PasteState.LOADED)
            recordPendingFileEventMeta(
                localPasteId = localId,
                meta =
                    PendingFileEventMeta(
                        originDeviceId = envelope.originDeviceId,
                        originSeq = envelope.originSeq,
                        eventId = envelope.eventId,
                        manifestJson = null,
                    ),
            )
            val persistedPasteData = boundPasteData.copy(id = localId, pasteState = PasteState.LOADED)
            val listeningEnabled =
                runCatching { pasteboardService.configManager.getCurrentConfig().enablePasteboardListening }
                    .getOrDefault(true)
            if (listeningEnabled) {
                pasteboardService
                    .tryWritePasteboard(
                        pasteData = persistedPasteData,
                        localOnly = true,
                    ).onFailure { err ->
                        logger.warn(err) {
                            "Clipboard write failed for v4 paste localId=$localId from $peerDeviceId"
                        }
                    }
            }
            pastePullService.updateMaxCreateTime(peerDeviceId, persistedPasteData.createTime)
            appControl.completeReceiveOperation()
            SyncV4PasteReceiveOutcome(
                pasteDataId = localId,
                transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
            )
        } else {
            val manifestJson = buildReceiveFileManifestJson(boundPasteData, remotePasteId)
            val existingMatchingIds =
                if (boundPasteData.hash.isNotEmpty()) {
                    pasteDao.getSameHashPasteDataIds(boundPasteData.hash, boundPasteData.pasteType, -1L).toSet()
                } else {
                    emptySet()
                }
            pasteReleaseService.releaseRemotePasteData(boundPasteData) { _ -> }.getOrThrow()
            val localId = resolveCreatedRemoteLocalPasteId(peerDeviceId, boundPasteData, existingMatchingIds)
            if (localId != null) {
                recordPendingFileEventMeta(
                    localPasteId = localId,
                    meta =
                        PendingFileEventMeta(
                            originDeviceId = envelope.originDeviceId,
                            originSeq = envelope.originSeq,
                            eventId = envelope.eventId,
                            manifestJson = manifestJson,
                        ),
                )
            }
            pastePullService.updateMaxCreateTime(peerDeviceId, boundPasteData.createTime)
            appControl.completeReceiveOperation()
            SyncV4PasteReceiveOutcome(
                pasteDataId = localId,
                transferState =
                    if (localId != null) {
                        PasteEventIndexRecord.TRANSFER_STATE_LAZY_PENDING
                    } else {
                        PasteEventIndexRecord.TRANSFER_STATE_COMPLETE
                    },
                manifestJson = manifestJson,
            )
        }
    }

    /**
     * Pulls all chunks of a file-type paste strictly over L1 Noise_XX AEAD `POST /sync/v4/pull/file`,
     * verifies whole-file SHA-256 digests against `PasteEventIndexRecord.manifestJson` (failing closed
     * if missing or mismatched), and transitions `PasteEventIndexRecord.transferState` to `COMPLETE`.
     *
     * NEVER falls back to legacy `/pull/file`.
     */
    suspend fun pullFileOverV4(
        pasteData: PasteData,
        remotePasteId: Long,
        pasteFiles: PasteFiles,
        pullChunks: IntArray = intArrayOf(),
    ): FilePullResult {
        val peerDeviceId = pasteData.appInstanceId
        val targetChannel = resolvePeerChannel(peerDeviceId)
        if (targetChannel == null && pullFileChunkViaWsFn == null) {
            return FilePullResult.NoSyncAddress(peerDeviceId)
        }

        val isRetry = pullChunks.isNotEmpty()
        val filesIndexBuilder = FilesIndexBuilder(FilePullService.CHUNK_SIZE)
        val dateString =
            dateUtils.getYMD(
                dateUtils.epochMillisecondsToLocalDateTime(pasteData.createTime),
            )
        val renameMap =
            userDataPathProvider.resolve(
                appInstanceId = peerDeviceId,
                dateString = dateString,
                pasteId = pasteData.id,
                pasteFiles = pasteFiles,
                isPull = true,
                filesIndexBuilder = filesIndexBuilder,
                resolveConflicts = !isRetry,
            )
        val filesIndex = filesIndexBuilder.build()
        val chunkCount = filesIndex.getChunkCount()
        if (chunkCount == 0) {
            logger.warn { "No files to pull over v4 for pasteId=${pasteData.id}, remotePasteId=$remotePasteId" }
            return FilePullResult.Empty
        }

        val effectivePullChunks =
            if (pullChunks.isEmpty() || pullChunks.size != chunkCount) {
                IntArray(chunkCount)
            } else {
                pullChunks.copyOf()
            }

        val initialEventRecord = syncGroupDao.getPasteEventByPasteDataId(pasteData.id)
        val pendingMeta = getPendingFileEventMeta(pasteData.id)
        val pullOriginDeviceId = initialEventRecord?.originDeviceId ?: pendingMeta?.originDeviceId
        val pullOriginSeq = initialEventRecord?.originSeq ?: pendingMeta?.originSeq
        val pullEventId = initialEventRecord?.eventId ?: pendingMeta?.eventId

        val failedChunks = mutableMapOf<Int, FailureResult>()
        for (chunkIndex in 0 until chunkCount) {
            if (effectivePullChunks[chunkIndex] == 1) continue
            val filesChunk =
                filesIndex.getChunk(chunkIndex) ?: run {
                    failedChunks[chunkIndex] =
                        createFailureResult(
                            StandardErrorCode.PULL_FILE_CHUNK_TASK_FAIL,
                            "v4 chunkIndex $chunkIndex out of range",
                        )
                    continue
                }
            val requestJson =
                jsonUtils.JSON.encodeToString(
                    PullFileRequest(
                        id = remotePasteId,
                        chunkIndex = chunkIndex,
                        originDeviceId = pullOriginDeviceId,
                        originSeq = pullOriginSeq,
                        eventId = pullEventId,
                    ),
                )
            val pullOutcome =
                runCatching {
                    val bodyBytes =
                        fetchFileChunkBytesWithWsFallback(
                            peerDeviceId = peerDeviceId,
                            targetChannel = targetChannel,
                            chunkIndex = chunkIndex,
                            requestJson = requestJson,
                        )
                    fileUtils.writeFilesChunk(filesChunk, ByteReadChannel(bodyBytes))
                }
            if (pullOutcome.isSuccess) {
                effectivePullChunks[chunkIndex] = 1
            } else {
                val err = pullOutcome.exceptionOrNull()
                if (err is CancellationException) throw err
                logger.warn(err) { "v4 file chunk $chunkIndex pull failed for pasteId=${pasteData.id}" }
                failedChunks[chunkIndex] =
                    createFailureResult(
                        StandardErrorCode.PULL_FILE_CHUNK_TASK_FAIL,
                        "v4 pull chunk $chunkIndex failed: ${err?.message}",
                    )
            }
        }

        val eventRecord = syncGroupDao.getPasteEventByPasteDataId(pasteData.id)
        val resolvedManifestJson = eventRecord?.manifestJson ?: pendingMeta?.manifestJson

        if (effectivePullChunks.contains(0)) {
            if (eventRecord != null && effectivePullChunks.contains(1)) {
                syncGroupDao.updatePasteEventTransferState(
                    groupId = eventRecord.groupId,
                    originDeviceId = eventRecord.originDeviceId,
                    eventId = eventRecord.eventId,
                    transferState = PasteEventIndexRecord.TRANSFER_STATE_PARTIAL,
                    manifestJson = eventRecord.manifestJson,
                    pasteDataId = pasteData.id,
                )
            }
            return FilePullResult.Failure(failedChunks, effectivePullChunks)
        }

        val verificationError =
            verifyPulledFilesAgainstManifest(
                pasteData = pasteData,
                pasteFiles = pasteFiles,
                dateString = dateString,
                renameMap = renameMap,
                manifestJson = resolvedManifestJson,
            )
        if (verificationError != null) {
            logger.error { "v4 file manifest verification failed for pasteId=${pasteData.id}: $verificationError" }
            return FilePullResult.Failure(
                failedChunks =
                    mapOf(
                        0 to
                            createFailureResult(
                                StandardErrorCode.PULL_FILE_TASK_FAIL,
                                verificationError,
                            ),
                    ),
                pullChunks = IntArray(chunkCount),
            )
        }

        if (eventRecord != null) {
            syncGroupDao.updatePasteEventTransferState(
                groupId = eventRecord.groupId,
                originDeviceId = eventRecord.originDeviceId,
                eventId = eventRecord.eventId,
                transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                manifestJson = eventRecord.manifestJson,
                pasteDataId = pasteData.id,
            )
        }

        return FilePullResult.Success(renameMap)
    }

    /**
     * Pulls a source application icon strictly over L1 Noise_XX AEAD `GET /sync/v4/pull/icon/{source}`
     * and writes it to [iconPath]. NEVER falls back to legacy `/pull/icon`.
     */
    suspend fun pullIconOverV4(
        peerDeviceId: String,
        source: String,
        iconPath: Path,
        pasteDataId: Long? = null,
        originDeviceId: String? = null,
    ): Boolean =
        runCatching {
            val rawOriginId =
                originDeviceId?.trim()?.takeIf { it.isNotBlank() }
                    ?: pasteDataId?.let { id ->
                        syncGroupDao.getPasteEventByPasteDataId(id)?.originDeviceId
                            ?: getPendingFileEventMeta(id)?.originDeviceId
                    }
            val resolvedOriginId = rawOriginId?.trim()?.takeIf { it.isNotBlank() }
            val targetChannel = resolvePeerChannel(peerDeviceId)
            val iconBytes: ByteArray? =
                if (targetChannel != null) {
                    val httpResp =
                        try {
                            httpClient.pullIcon(
                                peerDeviceId = peerDeviceId,
                                endpoint = targetChannel.first,
                                channelGeneration = targetChannel.second,
                                source = source,
                                originDeviceId = resolvedOriginId,
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (err: Throwable) {
                            Result.failure(err)
                        }
                    if (httpResp.isSuccess) {
                        val response = httpResp.getOrThrow()
                        if (response.statusCode in 200..299 && response.bodyBytes.isNotEmpty()) {
                            response.bodyBytes
                        } else {
                            null
                        }
                    } else {
                        val httpErr = httpResp.exceptionOrNull()!!
                        if (httpErr is CancellationException) throw httpErr
                        val wsPull = pullIconViaWsFn ?: return@runCatching false
                        logger.debug(httpErr) {
                            "HTTP v4 icon pull failed for source=$source peer=$peerDeviceId; falling back to live WS"
                        }
                        wsPull(peerDeviceId, source, resolvedOriginId).getOrThrow()
                    }
                } else {
                    val wsPull = pullIconViaWsFn ?: return@runCatching false
                    wsPull(peerDeviceId, source, resolvedOriginId).getOrThrow()
                }
            if (iconBytes == null || iconBytes.isEmpty()) {
                return@runCatching false
            }
            iconPath.parent?.let { fileUtils.createDir(it) }
            fileUtils.writeFile(iconPath) { sink ->
                sink.write(iconBytes)
            }
            true
        }.onFailure { err ->
            if (err is CancellationException) throw err
            logger.warn(err) { "v4 icon pull failed for source=$source from peer=$peerDeviceId" }
        }.getOrDefault(false)

    private suspend fun fetchFileChunkBytesWithWsFallback(
        peerDeviceId: String,
        targetChannel: Pair<String, Long>?,
        chunkIndex: Int,
        requestJson: String,
    ): ByteArray {
        if (targetChannel != null) {
            val httpResp =
                try {
                    httpClient.pullFileChunk(
                        peerDeviceId = peerDeviceId,
                        endpoint = targetChannel.first,
                        channelGeneration = targetChannel.second,
                        chunkIndex = chunkIndex,
                        requestJson = requestJson,
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    Result.failure(err)
                }
            if (httpResp.isSuccess) {
                val response = httpResp.getOrThrow()
                if (response.statusCode !in 200..299) {
                    error("HTTP ${response.statusCode} pulling v4 file chunk $chunkIndex from $peerDeviceId")
                }
                return response.bodyBytes
            }
            val httpErr = httpResp.exceptionOrNull()!!
            if (httpErr is CancellationException) throw httpErr
            val wsPull = pullFileChunkViaWsFn ?: throw httpErr
            logger.debug(httpErr) {
                "HTTP v4 file chunk $chunkIndex pull failed for $peerDeviceId; falling back to live WS"
            }
            return wsPull(peerDeviceId, chunkIndex, requestJson).getOrThrow()
                ?: error("WS v4 file chunk $chunkIndex not found on peer $peerDeviceId")
        }
        val wsPull =
            pullFileChunkViaWsFn
                ?: error("No sync address or WS pull fallback available for peer $peerDeviceId")
        return wsPull(peerDeviceId, chunkIndex, requestJson).getOrThrow()
            ?: error("WS v4 file chunk $chunkIndex not found on peer $peerDeviceId")
    }

    private fun sealPasteEnvelope(
        groupId: String,
        keyEpoch: Long,
        keyEventId: String,
        gskB64: String,
        eventId: String,
        originDeviceId: String,
        originSeq: Long,
        originTimestampMs: Long,
        hopPath: List<String>,
        pasteData: PasteData,
        canonicalImageSha256Override: String? = null,
    ): SealedPasteEnvelope {
        val eventIdBytesB64 = codecs.base64Encode(UuidV7.parseBytes(eventId))
        val fileEntries =
            if (pasteData.isFileType()) {
                collectLocalFileManifestEntries(pasteData)
            } else {
                emptyList()
            }
        val outboundPasteData = attachV4FileSha256Metadata(pasteData, fileEntries)
        val plaintextBytes = jsonUtils.JSON.encodeToString(outboundPasteData).encodeToByteArray()
        val plaintextSha256 = crypto.sha256Bytes(plaintextBytes).getOrThrow()
        val canonicalImageSha256 = canonicalImageSha256Override ?: computeCanonicalImageSha256(pasteData)

        val cekBytes = CryptographyRandom.nextBytes(32)
        try {
            val cekB64 = codecs.base64Encode(cekBytes)
            val wrapResp =
                crypto
                    .wrapCek(
                        buildJsonObject {
                            put("gskB64", gskB64)
                            put("groupId", groupId)
                            put("keyEpoch", keyEpoch)
                            put("keyEventId", keyEventId)
                            put("originDeviceId", originDeviceId)
                            put("eventId", eventId)
                            put("cekB64", cekB64)
                        }.toString(),
                    ).getOrThrow()

            val nonceBytes =
                wrapResp["nonce"]!!
                    .jsonArray
                    .map { it.jsonPrimitive.int.toByte() }
                    .toByteArray()
            val wrappedCekBytes =
                wrapResp["ciphertext"]!!
                    .jsonArray
                    .map { it.jsonPrimitive.int.toByte() }
                    .toByteArray()
            val nonceB64 = codecs.base64Encode(nonceBytes)
            val wrappedCekB64 = codecs.base64Encode(wrappedCekBytes)

            val sealResp =
                crypto
                    .sealManifestChunk(
                        buildJsonObject {
                            put("cekB64", cekB64)
                            put("groupId", groupId)
                            put("eventId", eventId)
                            put("eventIdBytesB64", eventIdBytesB64)
                            put("fileIdx", 0)
                            put("chunkIdx", 0)
                            put("expectedChunkSha256", plaintextSha256)
                            put("plaintextB64", codecs.base64Encode(plaintextBytes))
                        }.toString(),
                    ).getOrThrow()

            val sealedPayloadB64 = sealResp["ciphertextB64"]!!.jsonPrimitive.content
            val chunkSha256 = sealResp["chunkSha256"]!!.jsonPrimitive.content

            val envelope =
                SyncEventEnvelope(
                    protocolVersion = 4,
                    groupId = groupId,
                    keyEpoch = keyEpoch,
                    keyEventId = keyEventId,
                    eventId = eventId,
                    originDeviceId = originDeviceId,
                    originSeq = originSeq,
                    originTimestampMs = originTimestampMs,
                    contentHash = chunkSha256,
                    canonicalImageSha256 = canonicalImageSha256,
                    pasteType = pasteData.pasteType,
                    totalSize = pasteData.size,
                    transferMode = if (pasteData.isFileType()) TransferMode.LAZY_PULL else TransferMode.INLINE,
                    hopPath = hopPath,
                    wrappedCekNonceB64 = nonceB64,
                    wrappedCekCiphertextB64 = wrappedCekB64,
                    payloadCiphertext = sealedPayloadB64,
                )
            return SealedPasteEnvelope(
                envelope = envelope,
                chunkSha256 = chunkSha256,
                canonicalImageSha256 = canonicalImageSha256,
                fileEntries = fileEntries,
            )
        } finally {
            cekBytes.fill(0)
        }
    }

    private fun computeCatchupAfterSeq(
        watermark: WsV4OriginWatermarkEntry?,
        bitmap: ByteArray?,
    ): Long {
        if (watermark == null || watermark.highSeq <= 0L) return 0L
        if (bitmap == null) return watermark.highSeq
        val windowStart = maxOf(1L, watermark.highSeq - (WATERMARK_WINDOW_BITS - 1))
        for (seq in windowStart..watermark.highSeq) {
            if (!isSeqSeenInWatermark(seq, watermark, bitmap)) {
                return seq - 1L
            }
        }
        return watermark.highSeq
    }

    private fun isSeqSeenInWatermark(
        originSeq: Long,
        watermark: WsV4OriginWatermarkEntry?,
        bitmap: ByteArray?,
    ): Boolean {
        if (watermark == null || watermark.highSeq <= 0L) return false
        if (originSeq > watermark.highSeq) return false
        val diff = watermark.highSeq - originSeq
        if (diff >= WATERMARK_WINDOW_BITS) return true
        if (bitmap == null) return true
        val byteIndex = (WATERMARK_BITMAP_BYTES - 1) - (diff / 8L).toInt()
        val bitIndex = (diff % 8L).toInt()
        return (((bitmap[byteIndex].toInt() and 0xFF) ushr bitIndex) and 1) == 1
    }

    private suspend fun decryptEnvelopePayload(envelope: SyncEventEnvelope): ByteArray {
        val wrappedNonce = envelope.wrappedCekNonceB64
        val wrappedCek = envelope.wrappedCekCiphertextB64
        if (wrappedNonce.isNullOrBlank() || wrappedCek.isNullOrBlank()) {
            throw IllegalArgumentException(
                "SyncEventEnvelope missing mandatory L2 wrappedCek fields (eventId=${envelope.eventId})",
            )
        }
        val gskB64 =
            syncGroupService.resolveGskForEnvelope(envelope.keyEpoch, envelope.keyEventId)
                ?: error("Missing GSK for epoch=${envelope.keyEpoch}, keyEventId=${envelope.keyEventId}")
        val nonceBytes = codecs.base64Decode(wrappedNonce)
        val wrappedCekBytes = codecs.base64Decode(wrappedCek)
        val cekResp =
            crypto
                .unwrapCek(
                    buildJsonObject {
                        put("gskB64", gskB64)
                        put("groupId", envelope.groupId)
                        put("keyEpoch", envelope.keyEpoch)
                        put("keyEventId", envelope.keyEventId)
                        put("originDeviceId", envelope.originDeviceId)
                        put("eventId", envelope.eventId)
                        put(
                            "wrappedCek",
                            buildJsonObject {
                                put("nonce", buildJsonArray { nonceBytes.forEach { add(it.toInt() and 0xFF) } })
                                put(
                                    "ciphertext",
                                    buildJsonArray { wrappedCekBytes.forEach { add(it.toInt() and 0xFF) } },
                                )
                            },
                        )
                    }.toString(),
                ).getOrThrow()
        val cekB64 = cekResp["cekB64"]!!.jsonPrimitive.content
        val eventIdBytesB64 = codecs.base64Encode(UuidV7.parseBytes(envelope.eventId))
        val opened =
            crypto
                .openManifestChunk(
                    buildJsonObject {
                        put("cekB64", cekB64)
                        put("groupId", envelope.groupId)
                        put("eventId", envelope.eventId)
                        put("eventIdBytesB64", eventIdBytesB64)
                        put("fileIdx", 0)
                        put("chunkIdx", 0)
                        put("expectedChunkSha256", envelope.contentHash)
                        put("ciphertextB64", envelope.payloadCiphertext)
                    }.toString(),
                ).getOrThrow()
        return codecs.base64Decode(opened["plaintextB64"]!!.jsonPrimitive.content)
    }

    private suspend fun resolveCreatedRemoteLocalPasteId(
        peerDeviceId: String,
        boundPasteData: PasteData,
        existingMatchingIds: Set<Long>,
    ): Long? {
        if (boundPasteData.hash.isNotEmpty()) {
            val afterIds = pasteDao.getSameHashPasteDataIds(boundPasteData.hash, boundPasteData.pasteType, -1L)
            val createdId =
                afterIds
                    .filterNot { it in existingMatchingIds }
                    .sortedDescending()
                    .firstOrNull { candidateId ->
                        val row = pasteDao.getNoDeletePasteData(candidateId)
                        row != null && row.appInstanceId == peerDeviceId && row.remote
                    }
            if (createdId != null) {
                return createdId
            }
        }
        return runCatching {
            pasteDao
                .getPasteDataFlow(10L)
                .firstOrNull()
                ?.firstOrNull {
                    it.id !in existingMatchingIds &&
                        it.appInstanceId == peerDeviceId &&
                        it.remote &&
                        it.pasteType == boundPasteData.pasteType
                }?.id
        }.getOrNull()
    }

    private fun computeCanonicalImageSha256(pasteData: PasteData): String? {
        if (pasteData.getType() != PasteType.IMAGE_TYPE) return null
        val pasteFiles = pasteData.getPasteItem(PasteFiles::class) ?: return null
        val primaryPath =
            runCatching { pasteFiles.getFilePaths(userDataPathProvider).firstOrNull() }
                .getOrNull() ?: return null
        if (!fileUtils.existFile(primaryPath)) return null
        return runCatching {
            val rawBytes = readBoundedFileBytes(primaryPath, MAX_CANONICAL_IMAGE_PROBE_BYTES) ?: return null
            if (rawBytes.isEmpty()) return null
            val paddedLength = ((rawBytes.size + 3) / 4) * 4
            val rgbaInput =
                if (paddedLength == rawBytes.size) {
                    rawBytes
                } else {
                    ByteArray(paddedLength).also { rawBytes.copyInto(it) }
                }
            crypto
                .canonicalImageSha256(
                    width = 1,
                    height = rgbaInput.size / 4,
                    rgbaBytes = rgbaInput,
                ).getOrNull()
        }.getOrNull()
    }

    private fun findPasteFiles(pasteData: PasteData): PasteFiles? =
        pasteData.getPasteItem(PasteFiles::class)
            ?: pasteData.pasteCollection.pasteItems
                .filterIsInstance<PasteFiles>()
                .firstOrNull()

    private fun collectLocalFileManifestEntries(pasteData: PasteData): List<ManifestFileEntry> {
        val pasteFiles = findPasteFiles(pasteData) ?: return emptyList()
        val entries = mutableListOf<ManifestFileEntry>()
        val topPaths = runCatching { pasteFiles.getFilePaths(userDataPathProvider) }.getOrDefault(emptyList())
        for (filePath in topPaths) {
            val topName = filePath.name
            val tree = pasteFiles.fileInfoTreeMap[topName] ?: continue
            collectManifestEntriesFromTree(
                currentPath = filePath,
                relativePath = topName,
                tree = tree,
                out = entries,
            )
        }
        return entries
    }

    private fun collectManifestEntriesFromTree(
        currentPath: Path,
        relativePath: String,
        tree: FileInfoTree,
        out: MutableList<ManifestFileEntry>,
    ) {
        if (tree.isFile()) {
            val sha256 = computeFileSha256OrNull(currentPath)
            out.add(
                ManifestFileEntry(
                    relativePath = relativePath,
                    size = tree.size,
                    hash = tree.hash,
                    sha256 = sha256,
                ),
            )
        } else if (tree is DirFileInfoTree) {
            tree.iterator().forEach { (subName, childTree) ->
                collectManifestEntriesFromTree(
                    currentPath = currentPath / subName,
                    relativePath = "$relativePath/$subName",
                    tree = childTree,
                    out = out,
                )
            }
        }
    }

    private fun attachV4FileSha256Metadata(
        pasteData: PasteData,
        entries: List<ManifestFileEntry>,
    ): PasteData {
        if (!pasteData.isFileType()) return pasteData
        val shaMap = entries.mapNotNull { entry -> entry.sha256?.let { entry.relativePath to it } }
        if (shaMap.isEmpty()) return pasteData
        val shaJsonObj =
            buildJsonObject {
                shaMap.forEach { (relPath, digest) ->
                    put(relPath, digest)
                }
            }
        val updatedAppearItem =
            pasteData.pasteAppearItem?.copy {
                put(EXTRA_INFO_V4_FILE_SHA256, shaJsonObj)
            }
        val updatedItems =
            pasteData.pasteCollection.pasteItems.map { item ->
                if (item is PasteFiles) {
                    item.copy { put(EXTRA_INFO_V4_FILE_SHA256, shaJsonObj) }
                } else {
                    item
                }
            }
        return pasteData.copy(
            pasteAppearItem = updatedAppearItem,
            pasteCollection = pasteData.pasteCollection.copy(pasteItems = updatedItems),
        )
    }

    private fun buildReceiveFileManifestJson(
        pasteData: PasteData,
        remotePasteId: Long,
    ): String? {
        val pasteFiles = findPasteFiles(pasteData) ?: return null
        val shaJson =
            (pasteData.pasteAppearItem?.extraInfo?.get(EXTRA_INFO_V4_FILE_SHA256) as? JsonObject)
                ?: ((pasteFiles as? PasteItem)?.extraInfo?.get(EXTRA_INFO_V4_FILE_SHA256) as? JsonObject)
        val shaByRelPath =
            shaJson
                ?.mapValues { (_, v) -> v.jsonPrimitive.content }
                .orEmpty()
        val entries = mutableListOf<ManifestFileEntry>()
        pasteFiles.fileInfoTreeMap.entries
            .sortedBy { it.key }
            .forEach { (topName, tree) ->
                collectReceiveManifestEntries(
                    relativePath = topName,
                    tree = tree,
                    shaByRelPath = shaByRelPath,
                    out = entries,
                )
            }
        return buildFileManifestJson(remotePasteId, pasteData.size, entries)
    }

    private fun collectReceiveManifestEntries(
        relativePath: String,
        tree: FileInfoTree,
        shaByRelPath: Map<String, String>,
        out: MutableList<ManifestFileEntry>,
    ) {
        if (tree.isFile()) {
            out.add(
                ManifestFileEntry(
                    relativePath = relativePath,
                    size = tree.size,
                    hash = tree.hash,
                    sha256 = shaByRelPath[relativePath],
                ),
            )
        } else if (tree is DirFileInfoTree) {
            tree.iterator().forEach { (subName, childTree) ->
                collectReceiveManifestEntries(
                    relativePath = "$relativePath/$subName",
                    tree = childTree,
                    shaByRelPath = shaByRelPath,
                    out = out,
                )
            }
        }
    }

    private fun buildFileManifestJson(
        remotePasteId: Long,
        totalSize: Long,
        entries: List<ManifestFileEntry>,
    ): String =
        buildJsonObject {
            put("version", 1)
            put("remotePasteId", remotePasteId)
            put("totalSize", totalSize)
            put(
                "files",
                buildJsonArray {
                    entries.forEach { entry ->
                        add(
                            buildJsonObject {
                                put("relativePath", entry.relativePath)
                                put("size", entry.size)
                                put("hash", entry.hash)
                                entry.sha256?.let { put("sha256", it) }
                            },
                        )
                    }
                },
            )
        }.toString()

    private fun verifyPulledFilesAgainstManifest(
        pasteData: PasteData,
        pasteFiles: PasteFiles,
        dateString: String,
        renameMap: Map<String, String>,
        manifestJson: String?,
    ): String? {
        if (manifestJson.isNullOrBlank()) {
            return "Missing manifestJson for v4 file pull (pasteId=${pasteData.id})"
        }
        val manifestObj =
            runCatching { jsonUtils.JSON.parseToJsonElement(manifestJson).jsonObject }
                .getOrNull()
                ?: return "Malformed manifestJson for v4 file pull (pasteId=${pasteData.id})"
        val filesArray =
            runCatching { manifestObj["files"]?.jsonArray }.getOrNull()
                ?: return "Missing files array in manifest for v4 file pull (pasteId=${pasteData.id})"
        if (filesArray.isEmpty()) {
            return "Empty files array in manifest for v4 file pull (pasteId=${pasteData.id})"
        }
        val basePath =
            pasteFiles.basePath?.toPath()
                ?: userDataPathProvider
                    .resolve(appFileType = pasteFiles.getAppFileType())
                    .resolve(pasteData.appInstanceId)
                    .resolve(dateString)
                    .resolve(pasteData.id.toString())

        for (elem in filesArray) {
            val fileObj =
                runCatching { elem.jsonObject }.getOrNull()
                    ?: return "Malformed file entry in manifest for v4 file pull (pasteId=${pasteData.id})"
            val relPath =
                runCatching { fileObj["relativePath"]?.jsonPrimitive }
                    .getOrNull()
                    ?.takeIf { it.isString }
                    ?.content
                    ?.takeIf { it.isNotBlank() }
                    ?: return "Missing relativePath in manifest file entry (pasteId=${pasteData.id})"
            val expectedSha256 =
                runCatching { fileObj["sha256"]?.jsonPrimitive }
                    .getOrNull()
                    ?.takeIf { it.isString }
                    ?.content
                    ?.takeIf { it.isNotBlank() }
                    ?: return "Missing expected SHA-256 digest in manifest for $relPath"
            val expectedSize =
                runCatching { fileObj["size"]?.jsonPrimitive?.longOrNull }.getOrNull() ?: -1L
            val effectiveRelPath = applyTopLevelRename(relPath, renameMap)
            val targetPath =
                resolveRelativeSegments(basePath, effectiveRelPath)
                    ?: return "Unsafe relative path in manifest: $effectiveRelPath"
            if (!fileUtils.existFile(targetPath)) {
                return "Pulled file missing on disk: $effectiveRelPath"
            }
            if (expectedSize >= 0L && fileUtils.getFileSize(targetPath) != expectedSize) {
                return "Pulled file size mismatch for $effectiveRelPath"
            }
            val actualSha256 =
                computeFileSha256OrNull(targetPath)
                    ?: return "Unable to compute SHA-256 for pulled file $effectiveRelPath"
            if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                return "Pulled file SHA-256 mismatch for $effectiveRelPath"
            }
        }
        return null
    }

    private fun applyTopLevelRename(
        relativePath: String,
        renameMap: Map<String, String>,
    ): String {
        if (renameMap.isEmpty()) return relativePath
        val slashIdx = relativePath.indexOf('/')
        return if (slashIdx < 0) {
            renameMap[relativePath] ?: relativePath
        } else {
            val top = relativePath.substring(0, slashIdx)
            val rest = relativePath.substring(slashIdx + 1)
            val renamedTop = renameMap[top] ?: top
            "$renamedTop/$rest"
        }
    }

    private fun resolveRelativeSegments(
        basePath: Path,
        relativePath: String,
    ): Path? {
        val normalizedBase = basePath.normalized()
        var current = normalizedBase
        for (segment in relativePath.split('/').filter { it.isNotEmpty() }) {
            if (segment == "." || segment == ".." || segment.contains('\\')) {
                return null
            }
            val next = current.resolve(segment, normalize = true)
            if (next.parent != current) {
                return null
            }
            current = next
        }
        return current
    }

    private fun computeFileSha256OrNull(path: Path): String? {
        if (!fileUtils.existFile(path)) return null
        return runCatching {
            val hashingSink = HashingSink.sha256(blackholeSink())
            fileUtils.fileSystem.source(path).use { source ->
                hashingSink.use { sink ->
                    val buffer = Buffer()
                    while (true) {
                        val bytesRead = source.read(buffer, SHA256_STREAM_CHUNK_BYTES)
                        if (bytesRead == -1L) break
                        if (bytesRead > 0L) {
                            sink.write(buffer, bytesRead)
                        }
                    }
                    sink.flush()
                    sink.hash.hex()
                }
            }
        }.getOrNull()
    }

    private fun readBoundedFileBytes(
        path: Path,
        maxBytes: Long,
    ): ByteArray? =
        runCatching {
            val fileSize = fileUtils.getFileSize(path)
            if (fileSize > maxBytes) return@runCatching null
            fileUtils.fileSystem.source(path).buffer().use { source ->
                source.readByteArray()
            }
        }.getOrNull()

    private suspend fun recordPendingFileEventMeta(
        localPasteId: Long,
        meta: PendingFileEventMeta,
    ) {
        if (localPasteId <= 0L) return
        pendingFileEventMetaMutex.withLock {
            pendingFileEventMeta.remove(localPasteId)
            while (pendingFileEventMeta.size >= MAX_PENDING_FILE_EVENT_META) {
                val oldestKey = pendingFileEventMeta.keys.firstOrNull() ?: break
                pendingFileEventMeta.remove(oldestKey)
            }
            pendingFileEventMeta[localPasteId] = meta
        }
    }

    private suspend fun getPendingFileEventMeta(localPasteId: Long): PendingFileEventMeta? =
        pendingFileEventMetaMutex.withLock { pendingFileEventMeta[localPasteId] }

    private suspend fun findPendingLocalPasteIdByEvent(
        originDeviceId: String,
        eventId: String,
    ): Long? =
        pendingFileEventMetaMutex.withLock {
            pendingFileEventMeta.entries
                .firstOrNull { (_, meta) ->
                    meta.originDeviceId == originDeviceId && meta.eventId == eventId
                }?.key
        }

    companion object {
        private const val V4_DEVICE_ID_PREFIX = "npd_"
        private const val EXTRA_INFO_V4_FILE_SHA256 = "v4FileSha256"
        private const val MAX_CANONICAL_IMAGE_PROBE_BYTES = 32L * 1024 * 1024
        private const val SHA256_STREAM_CHUNK_BYTES = 64L * 1024
        private const val MAX_CATCHUP_EVENTS = 50
        private const val MAX_RELAY_HOPS = 2
        private const val WATERMARK_WINDOW_BITS = 256
        private const val WATERMARK_BITMAP_BYTES = 32
        private const val MAX_CATCHUP_QUERY_LIMIT = 310L
        private const val MAX_PENDING_FILE_EVENT_META = 256
        private const val MAX_PENDING_LAZY_RELAYS = 256
    }
}

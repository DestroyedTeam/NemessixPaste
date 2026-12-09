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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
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
    private val syncGroupDao: SyncGroupDao,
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
) {

    private val logger = KotlinLogging.logger {}
    private val codecs = getCodecsUtils()
    private val dateUtils = getDateUtils()
    private val fileUtils = getFileUtils()
    private val jsonUtils = getJsonUtils()

    private data class ManifestFileEntry(
        val relativePath: String,
        val size: Long,
        val hash: String,
        val sha256: String?,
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
        val originSeq = syncGroupDao.allocateNextOriginSeq(group.groupId, group.localDeviceId, now)
        val eventId = UuidV7.generate(now)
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
        val canonicalImageSha256 = computeCanonicalImageSha256(pasteData)

        val gskB64 = syncGroupService.getCurrentActiveGskB64()
        val cekBytes = CryptographyRandom.nextBytes(32)
        val envelope: SyncEventEnvelope
        val chunkSha256: String
        try {
            val cekB64 = codecs.base64Encode(cekBytes)
            val wrapResp =
                crypto
                    .wrapCek(
                        buildJsonObject {
                            put("gskB64", gskB64)
                            put("groupId", group.groupId)
                            put("keyEpoch", group.activeKeyEpoch)
                            put("keyEventId", group.activeKeyEventId)
                            put("originDeviceId", group.localDeviceId)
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
                            put("groupId", group.groupId)
                            put("eventId", eventId)
                            put("eventIdBytesB64", eventIdBytesB64)
                            put("fileIdx", 0)
                            put("chunkIdx", 0)
                            put("expectedChunkSha256", plaintextSha256)
                            put("plaintextB64", codecs.base64Encode(plaintextBytes))
                        }.toString(),
                    ).getOrThrow()

            val sealedPayloadB64 = sealResp["ciphertextB64"]!!.jsonPrimitive.content
            chunkSha256 = sealResp["chunkSha256"]!!.jsonPrimitive.content

            envelope =
                SyncEventEnvelope(
                    protocolVersion = 4,
                    groupId = group.groupId,
                    keyEpoch = group.activeKeyEpoch,
                    keyEventId = group.activeKeyEventId,
                    eventId = eventId,
                    originDeviceId = group.localDeviceId,
                    originSeq = originSeq,
                    originTimestampMs = now,
                    contentHash = chunkSha256,
                    canonicalImageSha256 = canonicalImageSha256,
                    pasteType = pasteData.pasteType,
                    totalSize = pasteData.size,
                    transferMode = if (pasteData.isFileType()) TransferMode.LAZY_PULL else TransferMode.INLINE,
                    hopPath = listOf(group.localDeviceId),
                    wrappedCekNonceB64 = nonceB64,
                    wrappedCekCiphertextB64 = wrappedCekB64,
                    payloadCiphertext = sealedPayloadB64,
                )
        } finally {
            cekBytes.fill(0)
        }

        if (pasteData.isFileType()) {
            val manifestJson = buildFileManifestJson(pasteData.id, pasteData.size, fileEntries)
            syncGroupDao.upsertPasteEventIndex(
                PasteEventIndexRecord(
                    groupId = group.groupId,
                    originDeviceId = group.localDeviceId,
                    eventId = eventId,
                    originSeq = originSeq,
                    contentSha256 = chunkSha256,
                    canonicalImageSha256 = canonicalImageSha256,
                    pasteDataId = pasteData.id.takeIf { it > 0L },
                    transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                    manifestJson = manifestJson,
                    createdAt = now,
                ),
            )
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
        val targetChannel =
            resolvePeerChannel(peerDeviceId)
                ?: return FilePullResult.NoSyncAddress(peerDeviceId)
        val (endpoint, channelGen) = targetChannel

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
                    PullFileRequest(id = remotePasteId, chunkIndex = chunkIndex),
                )
            val pullOutcome =
                runCatching {
                    val response =
                        httpClient
                            .pullFileChunk(
                                peerDeviceId = peerDeviceId,
                                endpoint = endpoint,
                                channelGeneration = channelGen,
                                chunkIndex = chunkIndex,
                                requestJson = requestJson,
                            ).getOrThrow()
                    if (response.statusCode !in 200..299) {
                        error("HTTP ${response.statusCode} pulling v4 file chunk $chunkIndex from $peerDeviceId")
                    }
                    fileUtils.writeFilesChunk(filesChunk, ByteReadChannel(response.bodyBytes))
                }
            if (pullOutcome.isSuccess) {
                effectivePullChunks[chunkIndex] = 1
            } else {
                val err = pullOutcome.exceptionOrNull()
                logger.warn(err) { "v4 file chunk $chunkIndex pull failed for pasteId=${pasteData.id}" }
                failedChunks[chunkIndex] =
                    createFailureResult(
                        StandardErrorCode.PULL_FILE_CHUNK_TASK_FAIL,
                        "v4 pull chunk $chunkIndex failed: ${err?.message}",
                    )
            }
        }

        val eventRecord = syncGroupDao.getPasteEventByPasteDataId(pasteData.id)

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
                manifestJson = eventRecord?.manifestJson,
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
    ): Boolean =
        runCatching {
            val (endpoint, channelGen) = resolvePeerChannel(peerDeviceId) ?: return@runCatching false
            val response =
                httpClient
                    .pullIcon(
                        peerDeviceId = peerDeviceId,
                        endpoint = endpoint,
                        channelGeneration = channelGen,
                        source = source,
                    ).getOrNull() ?: return@runCatching false
            if (response.statusCode !in 200..299 || response.bodyBytes.isEmpty()) {
                return@runCatching false
            }
            iconPath.parent?.let { fileUtils.createDir(it) }
            fileUtils.writeFile(iconPath) { sink ->
                sink.write(response.bodyBytes)
            }
            true
        }.onFailure { err ->
            logger.warn(err) { "v4 icon pull failed for source=$source from peer=$peerDeviceId" }
        }.getOrDefault(false)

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

    companion object {
        private const val V4_DEVICE_ID_PREFIX = "npd_"
        private const val EXTRA_INFO_V4_FILE_SHA256 = "v4FileSha256"
        private const val MAX_CANONICAL_IMAGE_PROBE_BYTES = 32L * 1024 * 1024
        private const val SHA256_STREAM_CHUNK_BYTES = 64L * 1024
    }
}

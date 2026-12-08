package com.destroyedteam.nemessixpaste.syncv4.dedup

import com.destroyedteam.nemessixpaste.db.syncgroup.OriginWatermarkRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.PasteEventIndexRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SeenSyncEventRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupDao
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class DedupDecision {
    ACCEPTED,
    DUPLICATE_ACK,
    EXPIRED_REPLAY,
    INVALID_SEQ,
}

data class WatermarkAdvanceOutcome(
    val verdict: String, // "Accepted" | "Duplicate" | "ExpiredReplay" | "InvalidSeq"
    val highSeq: Long,
    val seenBitmapB64: String,
)

/**
 * RFC-004 v2.1 §3.3.2 Layer 1: Transport-boundary permanent high-watermark idempotency gate.
 *
 * Mounted at the unified entry point of `/sync/v4/paste`, `/ws/sync/v4`, and future Tier 3
 * relays BEFORE `releaseRemotePasteData` or `PULL_FILE_TASK` scheduling:
 * 1. Atomic in-memory `IN_FLIGHT` reservation keyed by `(groupId, originDeviceId, eventId)`.
 * 2. Persistent `OriginWatermarkEntity(groupId, originDeviceId)` 256-bit sliding window
 *    (permanently rejects `originSeq <= highSeq - 256` even months later, isolated per `groupId`).
 * 3. Persistent `SeenSyncEventEntity(groupId, originDeviceId, eventId)` fast duplicate lookup.
 * 4. Persists `PasteEventIndexEntity` mapping and prunes seen events older than `highSeq - 256`.
 */
class SyncEventDedupGate(
    private val syncGroupDao: SyncGroupDao,
    private val advanceWatermarkFn: (
        groupId: String,
        originDeviceId: String,
        highSeq: Long,
        seenBitmapB64: String?,
        originSeq: Long,
    ) -> Result<WatermarkAdvanceOutcome>,
    private val nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
) {
    private val mutex = Mutex()
    private val inFlight = HashSet<String>()
    private val codecs = getCodecsUtils()

    private fun key(
        groupId: String,
        originDeviceId: String,
        eventId: String,
    ): String = "$groupId|$originDeviceId|$eventId"

    /**
     * Evaluates and atomically reserves an incoming [SyncEventEnvelope].
     * If [DedupDecision.ACCEPTED] is returned, the caller MUST subsequently call either
     * [commitProcessed] (on success) or [releaseInFlight] (on transient failure so a retry
     * with the same `eventId` is not permanently lost).
     */
    suspend fun tryAcquireIncoming(envelope: SyncEventEnvelope): DedupDecision {
        if (envelope.originSeq <= 0L) return DedupDecision.INVALID_SEQ
        val k = key(envelope.groupId, envelope.originDeviceId, envelope.eventId)
        return mutex.withLock {
            if (k in inFlight) {
                return@withLock DedupDecision.DUPLICATE_ACK
            }
            if (syncGroupDao.existsSeenEvent(envelope.groupId, envelope.originDeviceId, envelope.eventId)) {
                return@withLock DedupDecision.DUPLICATE_ACK
            }
            val currentWm = syncGroupDao.getWatermark(envelope.groupId, envelope.originDeviceId)
            val bitmapB64 = currentWm?.seenBitmap?.let { codecs.base64Encode(it) }
            val evaluated =
                advanceWatermarkFn(
                    envelope.groupId,
                    envelope.originDeviceId,
                    currentWm?.highSeq ?: 0L,
                    bitmapB64,
                    envelope.originSeq,
                ).getOrElse {
                    return@withLock DedupDecision.INVALID_SEQ
                }
            when (evaluated.verdict) {
                "Accepted" -> {
                    inFlight.add(k)
                    DedupDecision.ACCEPTED
                }
                "Duplicate" -> DedupDecision.DUPLICATE_ACK
                "ExpiredReplay" -> DedupDecision.EXPIRED_REPLAY
                else -> DedupDecision.INVALID_SEQ
            }
        }
    }

    /**
     * Atomically commits the persistent watermark, seen-event record, and `PasteEventIndexEntity`
     * after the payload has been accepted/persisted, and clears the `IN_FLIGHT` lock.
     */
    suspend fun commitProcessed(
        envelope: SyncEventEnvelope,
        pasteDataId: Long?,
        transferState: String = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
        manifestJson: String? = null,
    ): DedupDecision {
        val k = key(envelope.groupId, envelope.originDeviceId, envelope.eventId)
        val now = nowMs()
        return mutex.withLock {
            try {
                if (syncGroupDao.existsSeenEvent(envelope.groupId, envelope.originDeviceId, envelope.eventId)) {
                    return@withLock DedupDecision.DUPLICATE_ACK
                }
                val currentWm = syncGroupDao.getWatermark(envelope.groupId, envelope.originDeviceId)
                val bitmapB64 = currentWm?.seenBitmap?.let { codecs.base64Encode(it) }
                val advanced =
                    advanceWatermarkFn(
                        envelope.groupId,
                        envelope.originDeviceId,
                        currentWm?.highSeq ?: 0L,
                        bitmapB64,
                        envelope.originSeq,
                    ).getOrElse {
                        return@withLock DedupDecision.INVALID_SEQ
                    }
                if (advanced.verdict != "Accepted") {
                    return@withLock when (advanced.verdict) {
                        "Duplicate" -> DedupDecision.DUPLICATE_ACK
                        "ExpiredReplay" -> DedupDecision.EXPIRED_REPLAY
                        else -> DedupDecision.INVALID_SEQ
                    }
                }
                val newBitmap = codecs.base64Decode(advanced.seenBitmapB64)
                syncGroupDao.upsertWatermark(
                    OriginWatermarkRecord(
                        groupId = envelope.groupId,
                        originDeviceId = envelope.originDeviceId,
                        highSeq = advanced.highSeq,
                        seenBitmap = newBitmap,
                        updatedAt = now,
                    ),
                )
                syncGroupDao.insertSeenEventIgnore(
                    SeenSyncEventRecord(
                        groupId = envelope.groupId,
                        originDeviceId = envelope.originDeviceId,
                        eventId = envelope.eventId,
                        originSeq = envelope.originSeq,
                        receivedAt = now,
                    ),
                )
                if (advanced.highSeq > 256L) {
                    syncGroupDao.pruneSeenEventsBelowSeq(
                        groupId = envelope.groupId,
                        originDeviceId = envelope.originDeviceId,
                        minSeq = advanced.highSeq - 256L,
                    )
                }
                syncGroupDao.upsertPasteEventIndex(
                    PasteEventIndexRecord(
                        groupId = envelope.groupId,
                        originDeviceId = envelope.originDeviceId,
                        eventId = envelope.eventId,
                        originSeq = envelope.originSeq,
                        contentSha256 = envelope.contentHash,
                        canonicalImageSha256 = envelope.canonicalImageSha256,
                        pasteDataId = pasteDataId,
                        transferState = transferState,
                        manifestJson = manifestJson,
                        createdAt = now,
                    ),
                )
                DedupDecision.ACCEPTED
            } finally {
                inFlight.remove(k)
            }
        }
    }

    suspend fun releaseInFlight(envelope: SyncEventEnvelope) {
        val k = key(envelope.groupId, envelope.originDeviceId, envelope.eventId)
        mutex.withLock {
            inFlight.remove(k)
        }
    }
}

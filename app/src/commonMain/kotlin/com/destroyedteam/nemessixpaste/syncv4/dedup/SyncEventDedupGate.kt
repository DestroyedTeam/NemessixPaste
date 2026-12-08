package com.destroyedteam.nemessixpaste.syncv4.dedup

import com.destroyedteam.nemessixpaste.db.syncgroup.OriginWatermarkRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.PasteEventIndexRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SeenSyncEventRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupDao
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
 * 1. Atomic in-memory `IN_FLIGHT` reservation keyed per `(groupId, originDeviceId)` slot.
 * 2. Persistent `OriginWatermarkEntity(groupId, originDeviceId)` 256-bit sliding window
 *    (permanently rejects `originSeq <= highSeq - 256` even months later, isolated per `groupId`).
 * 3. Persistent `SeenSyncEventEntity(groupId, originDeviceId, eventId)` fast duplicate lookup.
 * 4. Persists `PasteEventIndexEntity` mapping and prunes seen events older than `highSeq - 256`
 *    in a single atomic database transaction.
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
    private val maxOriginSlots: Int = MAX_ORIGIN_SLOTS,
) {
    private data class OriginSlotKey(
        val groupId: String,
        val originDeviceId: String,
    )

    private class OriginSlot {
        val mutex = Mutex()
        val inFlightEventIds = HashSet<String>()
        val inFlightOriginSeqs = HashSet<Long>()
        var activeWaiters: Int = 0
        var lastAccessOrder: Long = 0L
    }

    private val originSlotGuard = Mutex()
    private val originSlots = HashMap<OriginSlotKey, OriginSlot>()
    private var accessCounter: Long = 0L
    private val codecs = getCodecsUtils()

    init {
        require(maxOriginSlots > 0) {
            "maxOriginSlots must be > 0, got $maxOriginSlots"
        }
    }

    private suspend fun <T> withOriginSlot(
        groupId: String,
        originDeviceId: String,
        block: suspend (OriginSlot) -> T,
    ): T {
        val key = OriginSlotKey(groupId, originDeviceId)
        val slot =
            originSlotGuard.withLock {
                val existing = originSlots.getOrPut(key) { OriginSlot() }
                existing.activeWaiters += 1
                existing.lastAccessOrder = ++accessCounter
                existing
            }
        return try {
            slot.mutex.withLock {
                block(slot)
            }
        } finally {
            withContext(NonCancellable) {
                originSlotGuard.withLock {
                    slot.activeWaiters -= 1
                    slot.lastAccessOrder = ++accessCounter
                    pruneIdleSlotsLocked()
                }
            }
        }
    }

    private fun pruneIdleSlotsLocked() {
        if (originSlots.size <= maxOriginSlots) return
        val excess = originSlots.size - maxOriginSlots
        val evictKeys =
            originSlots.entries
                .asSequence()
                .filter { (_, candidate) ->
                    candidate.activeWaiters == 0 &&
                        candidate.inFlightEventIds.isEmpty() &&
                        candidate.inFlightOriginSeqs.isEmpty()
                }.sortedBy { (_, candidate) -> candidate.lastAccessOrder }
                .take(excess)
                .map { (evictKey, _) -> evictKey }
                .toList()
        for (evictKey in evictKeys) {
            originSlots.remove(evictKey)
        }
    }

    internal suspend fun cachedOriginSlotCount(): Int =
        originSlotGuard.withLock {
            originSlots.size
        }

    /**
     * Evaluates and atomically reserves an incoming [SyncEventEnvelope] serialized per
     * `(groupId, originDeviceId)` (closing M1B-G-08).
     *
     * Reserves BOTH `(groupId, originDeviceId, eventId)` AND `(groupId, originDeviceId, originSeq)`
     * so concurrent HTTP + WS arrivals for the same origin sequence (even with differing eventIds)
     * can never both pass side effects.
     *
     * If [DedupDecision.ACCEPTED] is returned, the caller MUST subsequently call either
     * [commitProcessed] (on success) or [releaseInFlight] (on transient failure so a retry
     * with the same `eventId` is not permanently lost).
     */
    suspend fun tryAcquireIncoming(envelope: SyncEventEnvelope): DedupDecision {
        if (envelope.originSeq <= 0L) return DedupDecision.INVALID_SEQ
        return withOriginSlot(envelope.groupId, envelope.originDeviceId) { slot ->
            if (envelope.eventId in slot.inFlightEventIds || envelope.originSeq in slot.inFlightOriginSeqs) {
                return@withOriginSlot DedupDecision.DUPLICATE_ACK
            }
            if (syncGroupDao.existsSeenEvent(envelope.groupId, envelope.originDeviceId, envelope.eventId)) {
                return@withOriginSlot DedupDecision.DUPLICATE_ACK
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
                    return@withOriginSlot DedupDecision.INVALID_SEQ
                }
            when (evaluated.verdict) {
                "Accepted" -> {
                    slot.inFlightEventIds.add(envelope.eventId)
                    slot.inFlightOriginSeqs.add(envelope.originSeq)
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
     * in a single database transaction after the payload has been accepted/persisted, and clears
     * the `IN_FLIGHT` locks.
     */
    suspend fun commitProcessed(
        envelope: SyncEventEnvelope,
        pasteDataId: Long?,
        transferState: String = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
        manifestJson: String? = null,
    ): DedupDecision {
        val now = nowMs()
        return withOriginSlot(envelope.groupId, envelope.originDeviceId) { slot ->
            try {
                if (syncGroupDao.existsSeenEvent(envelope.groupId, envelope.originDeviceId, envelope.eventId)) {
                    return@withOriginSlot DedupDecision.DUPLICATE_ACK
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
                        return@withOriginSlot DedupDecision.INVALID_SEQ
                    }
                if (advanced.verdict != "Accepted") {
                    return@withOriginSlot when (advanced.verdict) {
                        "Duplicate" -> DedupDecision.DUPLICATE_ACK
                        "ExpiredReplay" -> DedupDecision.EXPIRED_REPLAY
                        else -> DedupDecision.INVALID_SEQ
                    }
                }
                val newBitmap = codecs.base64Decode(advanced.seenBitmapB64)
                val pruneBelowSeq = if (advanced.highSeq > 256L) advanced.highSeq - 256L else null
                syncGroupDao.commitDedupProcessed(
                    watermark =
                        OriginWatermarkRecord(
                            groupId = envelope.groupId,
                            originDeviceId = envelope.originDeviceId,
                            highSeq = advanced.highSeq,
                            seenBitmap = newBitmap,
                            updatedAt = now,
                        ),
                    seenEvent =
                        SeenSyncEventRecord(
                            groupId = envelope.groupId,
                            originDeviceId = envelope.originDeviceId,
                            eventId = envelope.eventId,
                            originSeq = envelope.originSeq,
                            receivedAt = now,
                        ),
                    pruneBelowSeq = pruneBelowSeq,
                    pasteEventIndex =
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
                slot.inFlightEventIds.remove(envelope.eventId)
                slot.inFlightOriginSeqs.remove(envelope.originSeq)
            }
        }
    }

    suspend fun releaseInFlight(envelope: SyncEventEnvelope) {
        val key = OriginSlotKey(envelope.groupId, envelope.originDeviceId)
        val slot =
            originSlotGuard.withLock {
                val existing = originSlots[key] ?: return
                existing.activeWaiters += 1
                existing.lastAccessOrder = ++accessCounter
                existing
            }
        try {
            slot.mutex.withLock {
                slot.inFlightEventIds.remove(envelope.eventId)
                slot.inFlightOriginSeqs.remove(envelope.originSeq)
            }
        } finally {
            withContext(NonCancellable) {
                originSlotGuard.withLock {
                    slot.activeWaiters -= 1
                    slot.lastAccessOrder = ++accessCounter
                    pruneIdleSlotsLocked()
                }
            }
        }
    }

    companion object {
        const val MAX_ORIGIN_SLOTS: Int = 1024
    }
}

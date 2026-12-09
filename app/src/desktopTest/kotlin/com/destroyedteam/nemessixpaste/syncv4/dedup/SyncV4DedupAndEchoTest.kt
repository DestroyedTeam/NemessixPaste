package com.destroyedteam.nemessixpaste.syncv4.dedup

import com.destroyedteam.nemessixpaste.core.nativecore.DesktopSyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.db.TestDriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.db.syncgroup.OriginWatermarkRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.PasteEventIndexRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SeenSyncEventRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SqlSyncGroupDao
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupDao
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.syncv4.model.UuidV7
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SyncV4DedupAndEchoTest {

    private class CountingCommitSyncGroupDao(
        private val delegate: SyncGroupDao,
    ) : SyncGroupDao by delegate {
        var commitDedupProcessedCalls: Int = 0
        var upsertWatermarkCalls: Int = 0
        var insertSeenEventCalls: Int = 0
        var pruneSeenEventsCalls: Int = 0
        var upsertPasteEventIndexCalls: Int = 0

        override suspend fun commitDedupProcessed(
            watermark: OriginWatermarkRecord,
            seenEvent: SeenSyncEventRecord,
            pruneBelowSeq: Long?,
            pasteEventIndex: PasteEventIndexRecord,
        ) {
            commitDedupProcessedCalls += 1
            delegate.commitDedupProcessed(
                watermark = watermark,
                seenEvent = seenEvent,
                pruneBelowSeq = pruneBelowSeq,
                pasteEventIndex = pasteEventIndex,
            )
        }

        override suspend fun upsertWatermark(watermark: OriginWatermarkRecord) {
            upsertWatermarkCalls += 1
            delegate.upsertWatermark(watermark)
        }

        override suspend fun insertSeenEventIgnore(event: SeenSyncEventRecord): Boolean {
            insertSeenEventCalls += 1
            return delegate.insertSeenEventIgnore(event)
        }

        override suspend fun pruneSeenEventsBelowSeq(
            groupId: String,
            originDeviceId: String,
            minSeq: Long,
        ) {
            pruneSeenEventsCalls += 1
            delegate.pruneSeenEventsBelowSeq(groupId, originDeviceId, minSeq)
        }

        override suspend fun upsertPasteEventIndex(record: PasteEventIndexRecord) {
            upsertPasteEventIndexCalls += 1
            delegate.upsertPasteEventIndex(record)
        }
    }

    private fun buildAdvanceWatermarkFn(): (String, String, Long, String?, Long) -> Result<WatermarkAdvanceOutcome> {
        val gateway = DesktopSyncV4CryptoGateway()
        if (gateway.isAvailable) {
            return { groupId, originDeviceId, highSeq, seenBitmapB64, originSeq ->
                val req =
                    buildJsonObject {
                        put("groupId", groupId)
                        put("originDeviceId", originDeviceId)
                        put("highSeq", highSeq)
                        if (seenBitmapB64 != null) put("seenBitmapB64", seenBitmapB64)
                        put("originSeq", originSeq)
                    }.toString()
                gateway.advanceWatermark(req).map { obj ->
                    WatermarkAdvanceOutcome(
                        verdict = obj["verdict"]!!.jsonPrimitive.content,
                        highSeq = obj["highSeq"]!!.jsonPrimitive.long,
                        seenBitmapB64 = obj["seenBitmapB64"]!!.jsonPrimitive.content,
                    )
                }
            }
        }
        val codecs = getCodecsUtils()
        return { _, _, highSeq, seenBitmapB64, originSeq ->
            val currentBitmap =
                if (seenBitmapB64 != null) {
                    codecs.base64Decode(seenBitmapB64).copyOf(OriginWatermarkRecord.BITMAP_BYTES)
                } else {
                    ByteArray(OriginWatermarkRecord.BITMAP_BYTES)
                }
            when {
                originSeq <= 0L ->
                    Result.success(
                        WatermarkAdvanceOutcome(
                            verdict = "InvalidSeq",
                            highSeq = highSeq,
                            seenBitmapB64 = codecs.base64Encode(currentBitmap),
                        ),
                    )
                highSeq == 0L -> {
                    val nextBitmap = ByteArray(OriginWatermarkRecord.BITMAP_BYTES)
                    nextBitmap[OriginWatermarkRecord.BITMAP_BYTES - 1] = 1
                    Result.success(
                        WatermarkAdvanceOutcome(
                            verdict = "Accepted",
                            highSeq = originSeq,
                            seenBitmapB64 = codecs.base64Encode(nextBitmap),
                        ),
                    )
                }
                originSeq > highSeq -> {
                    val shift = originSeq - highSeq
                    val nextBitmap =
                        if (shift >= 256L) {
                            ByteArray(OriginWatermarkRecord.BITMAP_BYTES)
                        } else {
                            shiftBigEndianBitmapLeft(currentBitmap, shift.toInt())
                        }
                    nextBitmap[OriginWatermarkRecord.BITMAP_BYTES - 1] =
                        (nextBitmap[OriginWatermarkRecord.BITMAP_BYTES - 1].toInt() or 1).toByte()
                    Result.success(
                        WatermarkAdvanceOutcome(
                            verdict = "Accepted",
                            highSeq = originSeq,
                            seenBitmapB64 = codecs.base64Encode(nextBitmap),
                        ),
                    )
                }
                highSeq - originSeq >= 256L ->
                    Result.success(
                        WatermarkAdvanceOutcome(
                            verdict = "ExpiredReplay",
                            highSeq = highSeq,
                            seenBitmapB64 = codecs.base64Encode(currentBitmap),
                        ),
                    )
                else -> {
                    val delta = (highSeq - originSeq).toInt()
                    val byteIndex = OriginWatermarkRecord.BITMAP_BYTES - 1 - (delta / 8)
                    val bitMask = 1 shl (delta % 8)
                    val alreadySeen = (currentBitmap[byteIndex].toInt() and bitMask) != 0
                    if (alreadySeen) {
                        Result.success(
                            WatermarkAdvanceOutcome(
                                verdict = "Duplicate",
                                highSeq = highSeq,
                                seenBitmapB64 = codecs.base64Encode(currentBitmap),
                            ),
                        )
                    } else {
                        currentBitmap[byteIndex] = (currentBitmap[byteIndex].toInt() or bitMask).toByte()
                        Result.success(
                            WatermarkAdvanceOutcome(
                                verdict = "Accepted",
                                highSeq = highSeq,
                                seenBitmapB64 = codecs.base64Encode(currentBitmap),
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun shiftBigEndianBitmapLeft(
        source: ByteArray,
        shiftBits: Int,
    ): ByteArray {
        val result = ByteArray(OriginWatermarkRecord.BITMAP_BYTES)
        for (bitPos in 0 until 256) {
            val srcByte = OriginWatermarkRecord.BITMAP_BYTES - 1 - (bitPos / 8)
            val srcMask = 1 shl (bitPos % 8)
            if ((source[srcByte].toInt() and srcMask) != 0) {
                val dstBit = bitPos + shiftBits
                if (dstBit < 256) {
                    val dstByte = OriginWatermarkRecord.BITMAP_BYTES - 1 - (dstBit / 8)
                    val dstMask = 1 shl (dstBit % 8)
                    result[dstByte] = (result[dstByte].toInt() or dstMask).toByte()
                }
            }
        }
        return result
    }

    private fun makeEnvelope(
        groupId: String,
        originDeviceId: String,
        originSeq: Long,
        eventId: String = UuidV7.generate(1_000L + originSeq),
        originTimestampMs: Long = 1_000L + originSeq,
    ): SyncEventEnvelope =
        SyncEventEnvelope(
            groupId = groupId,
            keyEpoch = 1L,
            keyEventId = "ev_key_1",
            eventId = eventId,
            originDeviceId = originDeviceId,
            originSeq = originSeq,
            originTimestampMs = originTimestampMs,
            contentHash = "a".repeat(64),
            pasteType = PasteType.TEXT_TYPE.type,
            totalSize = 12L,
            payloadCiphertext = "Y2lwaGVy",
        )

    @Test
    fun `causal echo guard prefers native marker and single-consumes fallback`() =
        runTest {
            var clock = 1_000L
            val guard = CausalEchoGuard(monoClockMs = { clock }, echoWindowMs = 2_500L)

            // 1. OS native self-write marker is ALWAYS suppressed without consuming fallback window
            assertTrue(
                guard.shouldSuppressAsEcho(
                    hasOsNativeSelfWriteMarker = true,
                    pasteType = PasteType.TEXT_TYPE.type,
                    contentSha256 = "abc123",
                ),
            )

            // 2. Remote FILE paste written to clipboard (stripped-marker fallback covers isFile() & LOADING!)
            guard.recordRemoteClipboardWrite(
                remoteEventId = UuidV7.generate(1_000L),
                pasteType = PasteType.FILE_TYPE.type,
                contentSha256 = "file-sha256-xyz",
            )
            clock = 1_400L
            // First stripped-marker echo is suppressed and consumes the token once
            assertTrue(
                guard.shouldSuppressAsEcho(
                    hasOsNativeSelfWriteMarker = false,
                    pasteType = PasteType.FILE_TYPE.type,
                    contentSha256 = "file-sha256-xyz",
                ),
            )
            // Second deliberate user copy of the EXACT same content MUST pass through!
            clock = 1_600L
            assertFalse(
                guard.shouldSuppressAsEcho(
                    hasOsNativeSelfWriteMarker = false,
                    pasteType = PasteType.FILE_TYPE.type,
                    contentSha256 = "file-sha256-xyz",
                ),
            )

            // 3. Cross-OS re-encoded image (different file bytes hash, IDENTICAL canonical RGBA8 pixel hash!)
            guard.recordRemoteClipboardWrite(
                remoteEventId = UuidV7.generate(2_000L),
                pasteType = PasteType.IMAGE_TYPE.type,
                contentSha256 = "macos-tiff-sha256",
                canonicalImageSha256 = "rgba8-canonical-pixel-sha256",
            )
            clock = 2_500L
            assertTrue(
                guard.shouldSuppressAsEcho(
                    hasOsNativeSelfWriteMarker = false,
                    pasteType = PasteType.IMAGE_TYPE.type,
                    contentSha256 = "win11-dib-reencoded-sha256",
                    canonicalImageSha256 = "rgba8-canonical-pixel-sha256",
                ),
            )
            // After single consume, user's explicit re-copy passes through
            clock = 2_800L
            assertFalse(
                guard.shouldSuppressAsEcho(
                    hasOsNativeSelfWriteMarker = false,
                    pasteType = PasteType.IMAGE_TYPE.type,
                    contentSha256 = "win11-dib-reencoded-sha256",
                    canonicalImageSha256 = "rgba8-canonical-pixel-sha256",
                ),
            )

            // 4. Expired window (>2500ms) never suppresses
            guard.recordRemoteClipboardWrite(
                remoteEventId = UuidV7.generate(5_000L),
                pasteType = PasteType.TEXT_TYPE.type,
                contentSha256 = "old-text-sha256",
            )
            clock = 8_000L
            assertFalse(
                guard.shouldSuppressAsEcho(
                    hasOsNativeSelfWriteMarker = false,
                    pasteType = PasteType.TEXT_TYPE.type,
                    contentSha256 = "old-text-sha256",
                ),
            )
        }

    @Test
    fun `transport boundary dedup gate blocks duplicates, expired replays, and isolates groups`() =
        runTest {
            val driverFactory = TestDriverFactory()
            try {
                val db = createDatabase(driverFactory)
                val dao = SqlSyncGroupDao(db)
                val gate = SyncEventDedupGate(dao, buildAdvanceWatermarkFn())

                val env1 =
                    makeEnvelope(
                        groupId = "npg_group_alpha",
                        originDeviceId = "npd_origin_a",
                        originSeq = 1L,
                        eventId = UuidV7.generate(1_000L),
                        originTimestampMs = 1_000L,
                    )

                // First arrival acquires IN_FLIGHT lock (eventId + originSeq)
                assertEquals(DedupDecision.ACCEPTED, gate.tryAcquireIncoming(env1))
                // Concurrent HTTP+WS duplicate arrival while IN_FLIGHT returns DUPLICATE_ACK immediately!
                assertEquals(DedupDecision.DUPLICATE_ACK, gate.tryAcquireIncoming(env1))
                // Concurrent same-origin same-originSeq arrival with a DIFFERENT eventId MUST ALSO be blocked!
                val env1DifferentEventId = env1.copy(eventId = UuidV7.generate(1_001L))
                assertEquals(DedupDecision.DUPLICATE_ACK, gate.tryAcquireIncoming(env1DifferentEventId))
                // Commit persists watermark + SeenSyncEvent + PasteEventIndex
                assertEquals(DedupDecision.ACCEPTED, gate.commitProcessed(env1, pasteDataId = null))
                // Post-commit replay returns DUPLICATE_ACK
                assertEquals(DedupDecision.DUPLICATE_ACK, gate.tryAcquireIncoming(env1))
                assertEquals(DedupDecision.DUPLICATE_ACK, gate.tryAcquireIncoming(env1DifferentEventId))

                // Advance originSeq to 300 -> seq=1 falls behind 256-bit window and is PERMANENTLY rejected
                val env300 = env1.copy(eventId = UuidV7.generate(2_000L), originSeq = 300L)
                assertEquals(DedupDecision.ACCEPTED, gate.tryAcquireIncoming(env300))
                assertEquals(DedupDecision.ACCEPTED, gate.commitProcessed(env300, pasteDataId = null))

                val replaySeq2 = env1.copy(eventId = UuidV7.generate(3_000L), originSeq = 2L)
                assertEquals(DedupDecision.EXPIRED_REPLAY, gate.tryAcquireIncoming(replaySeq2))

                // Cross-group isolation (R2-AG-05): SAME originDeviceId + seq=1 in a NEW groupId MUST be accepted!
                val newGroupEnv1 =
                    env1.copy(
                        groupId = "npg_group_beta",
                        eventId = UuidV7.generate(4_000L),
                        originSeq = 1L,
                    )
                assertEquals(DedupDecision.ACCEPTED, gate.tryAcquireIncoming(newGroupEnv1))
                assertEquals(DedupDecision.ACCEPTED, gate.commitProcessed(newGroupEnv1, pasteDataId = null))
            } finally {
                driverFactory.closeDriver()
            }
        }

    @Test
    fun `multi-origin concurrent stress has zero data races, lost updates, or false accepts`() =
        runTest {
            val driverFactory = TestDriverFactory()
            try {
                val db = createDatabase(driverFactory)
                val dao = SqlSyncGroupDao(db)
                val gate = SyncEventDedupGate(dao, buildAdvanceWatermarkFn())
                val groupId = "npg_group_stress"
                val originCount = 10
                val seqPerOrigin = 40

                val attempts =
                    buildList {
                        for (originIdx in 0 until originCount) {
                            val originId = "npd_origin_$originIdx"
                            for (seq in 1L..seqPerOrigin.toLong()) {
                                val primary =
                                    makeEnvelope(
                                        groupId = groupId,
                                        originDeviceId = originId,
                                        originSeq = seq,
                                        eventId = "ev_o${originIdx}_s${seq}_primary",
                                    )
                                add(primary)
                                // Same-eventId duplicate (HTTP + WS race)
                                add(primary.copy())
                                // Different-eventId same-originSeq duplicate (replay/collision)
                                add(primary.copy(eventId = "ev_o${originIdx}_s${seq}_dup"))
                            }
                        }
                    }.shuffled(Random(42))

                val results =
                    withContext(Dispatchers.Default) {
                        attempts
                            .map { envelope ->
                                async {
                                    val acquire = gate.tryAcquireIncoming(envelope)
                                    val commit =
                                        if (acquire == DedupDecision.ACCEPTED) {
                                            gate.commitProcessed(envelope, pasteDataId = null)
                                        } else {
                                            null
                                        }
                                    Triple(envelope, acquire, commit)
                                }
                            }.awaitAll()
                    }

                assertEquals(originCount * seqPerOrigin * 3, results.size)
                val byOriginAndSeq = results.groupBy { (env, _, _) -> env.originDeviceId to env.originSeq }
                assertEquals(originCount * seqPerOrigin, byOriginAndSeq.size)

                for (originIdx in 0 until originCount) {
                    val originId = "npd_origin_$originIdx"
                    for (seq in 1L..seqPerOrigin.toLong()) {
                        val seqResults = byOriginAndSeq[originId to seq].orEmpty()
                        assertEquals(3, seqResults.size)
                        val accepted = seqResults.filter { (_, acquire, _) -> acquire == DedupDecision.ACCEPTED }
                        val duplicates = seqResults.filter { (_, acquire, _) -> acquire == DedupDecision.DUPLICATE_ACK }
                        assertEquals(
                            1,
                            accepted.size,
                            "Expected exactly 1 ACCEPTED for origin=$originId seq=$seq",
                        )
                        assertEquals(
                            2,
                            duplicates.size,
                            "Expected exactly 2 DUPLICATE_ACK for origin=$originId seq=$seq",
                        )
                        val (winningEnv, _, commitDecision) = accepted.single()
                        assertEquals(DedupDecision.ACCEPTED, commitDecision)
                        assertTrue(dao.existsSeenEvent(groupId, originId, winningEnv.eventId))
                        val indexed = dao.getPasteEventByKey(groupId, originId, winningEnv.eventId)
                        assertNotNull(indexed)
                        assertEquals(seq, indexed.originSeq)
                    }

                    val wm = dao.getWatermark(groupId, originId)
                    assertNotNull(wm)
                    assertEquals(seqPerOrigin.toLong(), wm.highSeq)
                }
            } finally {
                driverFactory.closeDriver()
            }
        }

    @Test
    fun `origin slot registry bounds idle slots while preserving in-flight reservations`() =
        runTest {
            val driverFactory = TestDriverFactory()
            try {
                val db = createDatabase(driverFactory)
                val dao = SqlSyncGroupDao(db)
                val gate = SyncEventDedupGate(dao, buildAdvanceWatermarkFn(), maxOriginSlots = 8)
                val groupId = "npg_group_bounds"

                val heldEnv =
                    makeEnvelope(
                        groupId = groupId,
                        originDeviceId = "npd_origin_held",
                        originSeq = 1L,
                        eventId = "ev_held_1",
                    )
                assertEquals(DedupDecision.ACCEPTED, gate.tryAcquireIncoming(heldEnv))

                for (idx in 0 until 24) {
                    val idleEnv =
                        makeEnvelope(
                            groupId = groupId,
                            originDeviceId = "npd_origin_idle_$idx",
                            originSeq = 1L,
                            eventId = "ev_idle_$idx",
                        )
                    assertEquals(DedupDecision.ACCEPTED, gate.tryAcquireIncoming(idleEnv))
                    assertEquals(DedupDecision.ACCEPTED, gate.commitProcessed(idleEnv, pasteDataId = null))
                }

                assertEquals(8, gate.cachedOriginSlotCount())
                // In-flight origin slot MUST NOT have been evicted while its event is still in-flight
                assertEquals(DedupDecision.DUPLICATE_ACK, gate.tryAcquireIncoming(heldEnv))

                gate.releaseInFlight(heldEnv)
                assertEquals(DedupDecision.ACCEPTED, gate.tryAcquireIncoming(heldEnv))
                assertEquals(DedupDecision.ACCEPTED, gate.commitProcessed(heldEnv, pasteDataId = null))
                assertTrue(gate.cachedOriginSlotCount() <= 8)
            } finally {
                driverFactory.closeDriver()
            }
        }

    @Test
    fun `commitDedupProcessed commits atomically in a single transaction and rolls back on failure`() =
        runTest {
            val driverFactory = TestDriverFactory()
            try {
                val db = createDatabase(driverFactory)
                driverFactory.sqlDriver!!.execute(null, "PRAGMA foreign_keys = ON", 0)
                val realDao = SqlSyncGroupDao(db)
                val spyDao = CountingCommitSyncGroupDao(realDao)
                val gate = SyncEventDedupGate(spyDao, buildAdvanceWatermarkFn())
                val groupId = "npg_group_atomic"
                val spyOrigin = "npd_origin_spy"

                // 1. Gate commitProcessed invokes commitDedupProcessed ONCE (never the 4 separate writes)
                val env1 =
                    makeEnvelope(
                        groupId = groupId,
                        originDeviceId = spyOrigin,
                        originSeq = 1L,
                        eventId = "ev_spy_1",
                    )
                assertEquals(DedupDecision.ACCEPTED, gate.tryAcquireIncoming(env1))
                assertEquals(DedupDecision.ACCEPTED, gate.commitProcessed(env1, pasteDataId = null))

                val env300 =
                    makeEnvelope(
                        groupId = groupId,
                        originDeviceId = spyOrigin,
                        originSeq = 300L,
                        eventId = "ev_spy_300",
                    )
                assertEquals(DedupDecision.ACCEPTED, gate.tryAcquireIncoming(env300))
                assertEquals(DedupDecision.ACCEPTED, gate.commitProcessed(env300, pasteDataId = null))

                assertEquals(2, spyDao.commitDedupProcessedCalls)
                assertEquals(0, spyDao.upsertWatermarkCalls)
                assertEquals(0, spyDao.insertSeenEventCalls)
                assertEquals(0, spyDao.pruneSeenEventsCalls)
                assertEquals(0, spyDao.upsertPasteEventIndexCalls)

                assertEquals(300L, realDao.getWatermark(groupId, spyOrigin)?.highSeq)
                assertFalse(realDao.existsSeenEvent(groupId, spyOrigin, env1.eventId))
                assertTrue(realDao.existsSeenEvent(groupId, spyOrigin, env300.eventId))
                assertEquals(300L, realDao.getPasteEventByKey(groupId, spyOrigin, env300.eventId)?.originSeq)

                // 2. Real SqlSyncGroupDao single-transaction validation and rollback atomicity
                val atomicOrigin = "npd_origin_atomic"
                val validBitmap =
                    ByteArray(OriginWatermarkRecord.BITMAP_BYTES).also {
                        it[OriginWatermarkRecord.BITMAP_BYTES - 1] = 1
                    }
                val initialSeen =
                    SeenSyncEventRecord(
                        groupId = groupId,
                        originDeviceId = atomicOrigin,
                        eventId = "ev_atomic_1",
                        originSeq = 1L,
                        receivedAt = 1_000L,
                    )
                val initialIndex =
                    PasteEventIndexRecord(
                        groupId = groupId,
                        originDeviceId = atomicOrigin,
                        eventId = "ev_atomic_1",
                        originSeq = 1L,
                        contentSha256 = "b".repeat(64),
                        canonicalImageSha256 = null,
                        pasteDataId = null,
                        transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                        manifestJson = null,
                        createdAt = 1_000L,
                    )
                realDao.commitDedupProcessed(
                    watermark =
                        OriginWatermarkRecord(
                            groupId = groupId,
                            originDeviceId = atomicOrigin,
                            highSeq = 1L,
                            seenBitmap = validBitmap,
                            updatedAt = 1_000L,
                        ),
                    seenEvent = initialSeen,
                    pruneBelowSeq = null,
                    pasteEventIndex = initialIndex,
                )

                // Invalid watermark validation rejects before touching DB
                assertFailsWith<IllegalArgumentException> {
                    realDao.commitDedupProcessed(
                        watermark =
                            OriginWatermarkRecord(
                                groupId = groupId,
                                originDeviceId = atomicOrigin,
                                highSeq = -1L,
                                seenBitmap = validBitmap,
                                updatedAt = 2_000L,
                            ),
                        seenEvent = initialSeen.copy(eventId = "ev_atomic_neg", originSeq = 2L),
                        pruneBelowSeq = null,
                        pasteEventIndex = initialIndex.copy(eventId = "ev_atomic_neg", originSeq = 2L),
                    )
                }
                assertFailsWith<IllegalArgumentException> {
                    realDao.commitDedupProcessed(
                        watermark =
                            OriginWatermarkRecord(
                                groupId = groupId,
                                originDeviceId = atomicOrigin,
                                highSeq = 2L,
                                seenBitmap = ByteArray(16),
                                updatedAt = 2_000L,
                            ),
                        seenEvent = initialSeen.copy(eventId = "ev_atomic_badbmp", originSeq = 2L),
                        pruneBelowSeq = null,
                        pasteEventIndex = initialIndex.copy(eventId = "ev_atomic_badbmp", originSeq = 2L),
                    )
                }

                // Failing the 4th statement (invalid pasteDataId FK) MUST roll back watermark, seen insert, and prune!
                assertFailsWith<Exception> {
                    realDao.commitDedupProcessed(
                        watermark =
                            OriginWatermarkRecord(
                                groupId = groupId,
                                originDeviceId = atomicOrigin,
                                highSeq = 300L,
                                seenBitmap = validBitmap,
                                updatedAt = 3_000L,
                            ),
                        seenEvent =
                            SeenSyncEventRecord(
                                groupId = groupId,
                                originDeviceId = atomicOrigin,
                                eventId = "ev_atomic_300",
                                originSeq = 300L,
                                receivedAt = 3_000L,
                            ),
                        pruneBelowSeq = 44L,
                        pasteEventIndex =
                            PasteEventIndexRecord(
                                groupId = groupId,
                                originDeviceId = atomicOrigin,
                                eventId = "ev_atomic_300",
                                originSeq = 300L,
                                contentSha256 = "c".repeat(64),
                                canonicalImageSha256 = null,
                                pasteDataId = 999_999L,
                                transferState = PasteEventIndexRecord.TRANSFER_STATE_COMPLETE,
                                manifestJson = null,
                                createdAt = 3_000L,
                            ),
                    )
                }

                // All 3 preceding writes rolled back atomically
                assertEquals(1L, realDao.getWatermark(groupId, atomicOrigin)?.highSeq)
                assertTrue(realDao.existsSeenEvent(groupId, atomicOrigin, "ev_atomic_1"))
                assertFalse(realDao.existsSeenEvent(groupId, atomicOrigin, "ev_atomic_300"))
                assertNull(realDao.getPasteEventByKey(groupId, atomicOrigin, "ev_atomic_300"))
            } finally {
                driverFactory.closeDriver()
            }
        }
}

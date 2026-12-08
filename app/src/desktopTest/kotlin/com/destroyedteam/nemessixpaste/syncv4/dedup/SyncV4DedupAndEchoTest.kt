package com.destroyedteam.nemessixpaste.syncv4.dedup

import com.destroyedteam.nemessixpaste.core.nativecore.DesktopSyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.db.TestDriverFactory
import com.destroyedteam.nemessixpaste.db.createDatabase
import com.destroyedteam.nemessixpaste.db.syncgroup.SqlSyncGroupDao
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.syncv4.model.SyncEventEnvelope
import com.destroyedteam.nemessixpaste.syncv4.model.UuidV7
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SyncV4DedupAndEchoTest {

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
            val db = createDatabase(TestDriverFactory())
            val dao = SqlSyncGroupDao(db)
            val gateway = DesktopSyncV4CryptoGateway()

            // Use real Rust watermark engine when native lib is available, else deterministic fallback
            val advanceFn: (String, String, Long, String?, Long) -> Result<WatermarkAdvanceOutcome> =
                if (gateway.isAvailable) {
                    { groupId, originDeviceId, highSeq, seenBitmapB64, originSeq ->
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
                } else {
                    // Pure-Kotlin 256-bit sliding mirror for non-native fallback
                    { _, _, highSeq, _, originSeq ->
                        val verdict =
                            when {
                                originSeq <= 0L -> "InvalidSeq"
                                highSeq > 0L && originSeq <= highSeq - 256L -> "ExpiredReplay"
                                originSeq == highSeq -> "Duplicate"
                                else -> "Accepted"
                            }
                        val nextHigh = maxOf(highSeq, originSeq)
                        Result.success(
                            WatermarkAdvanceOutcome(
                                verdict = verdict,
                                highSeq = nextHigh,
                                seenBitmapB64 = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAE=",
                            ),
                        )
                    }
                }

            val gate = SyncEventDedupGate(dao, advanceFn)

            val env1 =
                SyncEventEnvelope(
                    groupId = "npg_group_alpha",
                    keyEpoch = 1L,
                    keyEventId = "ev_key_1",
                    eventId = UuidV7.generate(1_000L),
                    originDeviceId = "npd_origin_a",
                    originSeq = 1L,
                    originTimestampMs = 1_000L,
                    contentHash = "a".repeat(64),
                    pasteType = PasteType.TEXT_TYPE.type,
                    totalSize = 12L,
                    payloadCiphertext = "Y2lwaGVy",
                )

            // First arrival acquires IN_FLIGHT lock (eventId + originSeq)
            assertEquals(DedupDecision.ACCEPTED, gate.tryAcquireIncoming(env1))
            // Concurrent HTTP+WS duplicate arrival while IN_FLIGHT returns DUPLICATE_ACK immediately!
            assertEquals(DedupDecision.DUPLICATE_ACK, gate.tryAcquireIncoming(env1))
            // Concurrent same-origin same-originSeq arrival with a DIFFERENT eventId MUST ALSO be blocked (M1B-G-08)!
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
            val newGroupEnv1 = env1.copy(groupId = "npg_group_beta", eventId = UuidV7.generate(4_000L), originSeq = 1L)
            assertEquals(DedupDecision.ACCEPTED, gate.tryAcquireIncoming(newGroupEnv1))
            assertEquals(DedupDecision.ACCEPTED, gate.commitProcessed(newGroupEnv1, pasteDataId = null))
        }
}

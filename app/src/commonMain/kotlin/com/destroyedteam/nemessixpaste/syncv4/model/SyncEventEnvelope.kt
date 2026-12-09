package com.destroyedteam.nemessixpaste.syncv4.model

import dev.whyoleg.cryptography.random.CryptographyRandom
import kotlinx.serialization.Serializable

/**
 * RFC-004 v2.1 §3.3.1 immutable cross-channel sync event envelope.
 *
 * `eventId` (UUIDv7), `originDeviceId`, `originSeq` (persistent monotonic per origin),
 * and `contentHash` (64-hex SHA-256) are assigned once at capture time and NEVER overwritten
 * by relays. `(keyEpoch, keyEventId)` unambiguously selects the GSK from the 2-epoch / 5-min
 * grace cache (R2-AG-02).
 */
@Serializable
data class SyncEventEnvelope(
    val protocolVersion: Int = 4,
    val groupId: String,
    val keyEpoch: Long,
    val keyEventId: String,
    val eventId: String,
    val originDeviceId: String,
    val originSeq: Long,
    val originTimestampMs: Long,
    val contentHash: String,
    val canonicalImageSha256: String? = null,
    val pasteType: Int,
    val totalSize: Long,
    val transferMode: TransferMode = TransferMode.INLINE,
    val hopPath: List<String> = emptyList(),
    val wrappedCekNonceB64: String? = null,
    val wrappedCekCiphertextB64: String? = null,
    val payloadCiphertext: String,
)

@Serializable
enum class TransferMode {
    INLINE,
    LAZY_PULL,
    ACTIVE_PUSH,
}

/**
 * RFC 9562 UUIDv7 generator (48-bit Unix epoch ms + 12-bit rand_a + 62-bit rand_b)
 * plus 16-byte raw representation for L2 chunk key HKDF salt.
 */
object UuidV7 {
    fun generate(
        timestampMs: Long =
            com.destroyedteam.nemessixpaste.utils.DateUtils
                .nowEpochMilliseconds(),
    ): String {
        val bytes = generateBytes(timestampMs)
        return formatUuid(bytes)
    }

    fun generateBytes(timestampMs: Long): ByteArray {
        val bytes = CryptographyRandom.nextBytes(16)
        bytes[0] = ((timestampMs ushr 40) and 0xFF).toByte()
        bytes[1] = ((timestampMs ushr 32) and 0xFF).toByte()
        bytes[2] = ((timestampMs ushr 24) and 0xFF).toByte()
        bytes[3] = ((timestampMs ushr 16) and 0xFF).toByte()
        bytes[4] = ((timestampMs ushr 8) and 0xFF).toByte()
        bytes[5] = (timestampMs and 0xFF).toByte()
        // Version 7 (0111)
        bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x70).toByte()
        // Variant RFC 4122 (10xx)
        bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte()
        return bytes
    }

    fun parseBytes(uuid: String): ByteArray {
        val hex = uuid.replace("-", "")
        require(hex.length == 32) { "Invalid UUID string: $uuid" }
        return ByteArray(16) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun formatUuid(bytes: ByteArray): String {
        require(bytes.size == 16) { "UUID requires 16 bytes" }
        val hex = bytes.joinToString("") { b -> (b.toInt() and 0xFF).toString(16).padStart(2, '0') }
        return "${hex.substring(
            0,
            8,
        )}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20, 32)}"
    }
}

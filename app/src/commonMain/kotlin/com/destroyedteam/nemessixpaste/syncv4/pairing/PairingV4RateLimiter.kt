package com.destroyedteam.nemessixpaste.syncv4.pairing

import dev.whyoleg.cryptography.random.CryptographyRandom
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * RFC-004 v2.1 §4.5 tiered Pairing v4 rate limiter & LAN active-DoS defense:
 * - Stateless `/hello` HMAC cookie when active sessions > 2
 * - Per-source IP `/hello` cap: 5 requests / 60s
 * - Per-source `(sourceIp, bDeviceId)` verify backoff: 2s -> 5s -> 15s -> 60s (3 strikes = 60s block)
 * - Global per-PIN failure cap: 3 failures -> rotate fresh 6-digit PIN
 * - Global window failure cap: 10 failures -> lock window (`PAIRING_WINDOW_LOCKED`)
 */
class PairingV4RateLimiter(
    private val nowMs: () -> Long = {
        com.destroyedteam.nemessixpaste.utils.DateUtils
            .nowEpochMilliseconds()
    },
    private val hmacSha256: (key: ByteArray, data: ByteArray) -> ByteArray = ::defaultHmacSha256,
) {
    private val mutex = Mutex()
    private val cookieSecret: ByteArray = CryptographyRandom.nextBytes(32)

    private val helloTimestampsByIp = HashMap<String, ArrayDeque<Long>>()
    private val sourceFailures = HashMap<String, SourceFailureState>()

    private var currentPinFailures: Int = 0
    private var totalWindowFailures: Int = 0
    private var windowLocked: Boolean = false

    private data class SourceFailureState(
        var consecutiveFailures: Int = 0,
        var blockedUntilMs: Long = 0L,
    )

    sealed class HelloDecision {
        data object Allowed : HelloDecision()

        data class CookieChallenge(
            val cookie: String,
        ) : HelloDecision()

        data class Rejected(
            val httpStatus: Int,
            val errorCode: String,
            val retryAfterMs: Long = 0L,
        ) : HelloDecision()
    }

    sealed class VerifyCheckDecision {
        data object Allowed : VerifyCheckDecision()

        data class Rejected(
            val httpStatus: Int,
            val errorCode: String,
            val retryAfterMs: Long = 0L,
            val remainingPinAttempts: Int = 0,
            val windowLocked: Boolean = false,
        ) : VerifyCheckDecision()
    }

    data class FailureRecordOutcome(
        val pinRotated: Boolean,
        val windowLocked: Boolean,
        val remainingPinAttempts: Int,
        val sourceRetryAfterMs: Long,
    )

    suspend fun checkHello(
        sourceIp: String,
        sessionId: String,
        providedCookie: String?,
        activeSessionCount: Int,
    ): HelloDecision =
        mutex.withLock {
            val now = nowMs()
            if (windowLocked) {
                return@withLock HelloDecision.Rejected(423, CODE_WINDOW_LOCKED)
            }
            val queue = helloTimestampsByIp.getOrPut(sourceIp) { ArrayDeque() }
            while (queue.isNotEmpty() && now - queue.first() > HELLO_WINDOW_MS) {
                queue.removeFirst()
            }
            if (queue.size >= MAX_HELLO_PER_MIN_PER_IP) {
                val retryAfter = (HELLO_WINDOW_MS - (now - queue.first())).coerceAtLeast(1_000L)
                return@withLock HelloDecision.Rejected(429, CODE_RATE_LIMITED, retryAfter)
            }

            if (activeSessionCount > COOKIE_CHALLENGE_THRESHOLD) {
                val valid = verifyStatelessCookie(sourceIp, sessionId, providedCookie, now)
                if (!valid) {
                    // Count cookie challenge issuance against per-IP budget (M1B-G-12 / M1B-021).
                    queue.addLast(now)
                    val freshCookie = issueStatelessCookie(sourceIp, sessionId, now)
                    return@withLock HelloDecision.CookieChallenge(freshCookie)
                }
            }

            queue.addLast(now)
            HelloDecision.Allowed
        }

    suspend fun checkVerifyAllowed(
        sourceIp: String,
        bDeviceId: String,
    ): VerifyCheckDecision =
        mutex.withLock {
            val now = nowMs()
            if (windowLocked) {
                return@withLock VerifyCheckDecision.Rejected(
                    httpStatus = 423,
                    errorCode = CODE_WINDOW_LOCKED,
                    remainingPinAttempts = 0,
                    windowLocked = true,
                )
            }
            val key = "$sourceIp|$bDeviceId"
            val state = sourceFailures[key]
            if (state != null && now < state.blockedUntilMs) {
                return@withLock VerifyCheckDecision.Rejected(
                    httpStatus = 429,
                    errorCode = CODE_SOURCE_BACKOFF,
                    retryAfterMs = state.blockedUntilMs - now,
                    remainingPinAttempts = (MAX_FAILURES_PER_PIN - currentPinFailures).coerceAtLeast(0),
                    windowLocked = false,
                )
            }
            VerifyCheckDecision.Allowed
        }

    suspend fun recordVerifyFailure(
        sourceIp: String,
        bDeviceId: String,
    ): FailureRecordOutcome =
        mutex.withLock {
            val now = nowMs()
            val key = "$sourceIp|$bDeviceId"
            val state = sourceFailures.getOrPut(key) { SourceFailureState() }
            state.consecutiveFailures += 1
            val backoffMs =
                when (state.consecutiveFailures) {
                    1 -> 2_000L
                    2 -> 5_000L
                    3 -> 60_000L // 3 consecutive strikes: isolate malicious source for 60s
                    else -> 60_000L
                }
            state.blockedUntilMs = now + backoffMs

            currentPinFailures += 1
            totalWindowFailures += 1

            var pinRotated = false
            if (totalWindowFailures >= MAX_WINDOW_FAILURES) {
                windowLocked = true
            } else if (currentPinFailures >= MAX_FAILURES_PER_PIN) {
                currentPinFailures = 0
                pinRotated = true
            }

            FailureRecordOutcome(
                pinRotated = pinRotated,
                windowLocked = windowLocked,
                remainingPinAttempts =
                    if (windowLocked) 0 else (MAX_FAILURES_PER_PIN - currentPinFailures).coerceAtLeast(0),
                sourceRetryAfterMs = backoffMs,
            )
        }

    suspend fun recordVerifySuccess(
        sourceIp: String,
        bDeviceId: String,
    ) = mutex.withLock {
        sourceFailures.remove("$sourceIp|$bDeviceId")
        currentPinFailures = 0
    }

    suspend fun resetPinFailures() =
        mutex.withLock {
            currentPinFailures = 0
        }

    suspend fun unlockAndResetWindow() =
        mutex.withLock {
            windowLocked = false
            currentPinFailures = 0
            totalWindowFailures = 0
            sourceFailures.clear()
        }

    suspend fun isWindowLocked(): Boolean = mutex.withLock { windowLocked }

    suspend fun totalFailures(): Int = mutex.withLock { totalWindowFailures }

    fun issueStatelessCookie(
        sourceIp: String,
        sessionId: String,
        now: Long = nowMs(),
    ): String {
        val bucket = now / COOKIE_BUCKET_MS
        val payload = "np-v4-hello-cookie|$sourceIp|$sessionId|$bucket".encodeToByteArray()
        val mac = hmacSha256(cookieSecret, payload)
        return "$bucket:${mac.toHexString()}"
    }

    fun verifyStatelessCookie(
        sourceIp: String,
        sessionId: String,
        providedCookie: String?,
        now: Long = nowMs(),
    ): Boolean {
        if (providedCookie.isNullOrBlank()) return false
        val parts = providedCookie.split(":")
        if (parts.size != 2) return false
        val bucket = parts[0].toLongOrNull() ?: return false
        val currentBucket = now / COOKIE_BUCKET_MS
        // Accept current bucket and immediately preceding bucket (<= 2 buckets = 60s validity)
        if (bucket < currentBucket - 1 || bucket > currentBucket) return false
        val expectedPayload = "np-v4-hello-cookie|$sourceIp|$sessionId|$bucket".encodeToByteArray()
        val expectedHex = hmacSha256(cookieSecret, expectedPayload).toHexString()
        return constantTimeEqualsAscii(expectedHex, parts[1])
    }

    companion object {
        const val HELLO_WINDOW_MS = 60_000L
        const val MAX_HELLO_PER_MIN_PER_IP = 5
        const val COOKIE_CHALLENGE_THRESHOLD = 2
        const val COOKIE_BUCKET_MS = 30_000L
        const val MAX_FAILURES_PER_PIN = 3
        const val MAX_WINDOW_FAILURES = 10

        const val CODE_RATE_LIMITED = "PAIRING_RATE_LIMITED"
        const val CODE_SOURCE_BACKOFF = "PAIRING_SOURCE_BACKOFF"
        const val CODE_WINDOW_LOCKED = "PAIRING_WINDOW_LOCKED"
        const val CODE_PIN_ROTATED = "PAIRING_PIN_ROTATED"

        private fun ByteArray.toHexString(): String =
            joinToString("") { b -> (b.toInt() and 0xFF).toString(16).padStart(2, '0') }

        private fun constantTimeEqualsAscii(
            a: String,
            b: String,
        ): Boolean {
            if (a.length != b.length) return false
            var diff = 0
            for (i in a.indices) {
                diff = diff or (a[i].code xor b[i].code)
            }
            return diff == 0
        }

        private fun defaultHmacSha256(
            key: ByteArray,
            data: ByteArray,
        ): ByteArray {
            // Pure-Kotlin RFC 2104 HMAC-SHA256 fallback (platform-agnostic for commonMain).
            val blockSize = 64
            val normalizedKey =
                if (key.size > blockSize) {
                    sha256Pure(key)
                } else {
                    key.copyOf(blockSize)
                }
            val oKeyPad = ByteArray(blockSize) { i -> (normalizedKey[i].toInt() xor 0x5c).toByte() }
            val iKeyPad = ByteArray(blockSize) { i -> (normalizedKey[i].toInt() xor 0x36).toByte() }
            val inner = sha256Pure(iKeyPad + data)
            return sha256Pure(oKeyPad + inner)
        }

        private val SHA256_K =
            intArrayOf(
                0x428a2f98,
                0x71374491,
                0xb5c0fbcf.toInt(),
                0xe9b5dba5.toInt(),
                0x3956c25b,
                0x59f111f1,
                0x923f82a4.toInt(),
                0xab1c5ed5.toInt(),
                0xd807aa98.toInt(),
                0x12835b01,
                0x243185be,
                0x550c7dc3,
                0x72be5d74,
                0x80deb1fe.toInt(),
                0x9bdc06a7.toInt(),
                0xc19bf174.toInt(),
                0xe49b69c1.toInt(),
                0xefbe4786.toInt(),
                0x0fc19dc6,
                0x240ca1cc,
                0x2de92c6f,
                0x4a7484aa,
                0x5cb0a9dc,
                0x76f988da,
                0x983e5152.toInt(),
                0xa831c66d.toInt(),
                0xb00327c8.toInt(),
                0xbf597fc7.toInt(),
                0xc6e00bf3.toInt(),
                0xd5a79147.toInt(),
                0x06ca6351,
                0x14292967,
                0x27b70a85,
                0x2e1b2138,
                0x4d2c6dfc,
                0x53380d13,
                0x650a7354,
                0x766a0abb,
                0x81c2c92e.toInt(),
                0x92722c85.toInt(),
                0xa2bfe8a1.toInt(),
                0xa81a664b.toInt(),
                0xc24b8b70.toInt(),
                0xc76c51a3.toInt(),
                0xd192e819.toInt(),
                0xd6990624.toInt(),
                0xf40e3585.toInt(),
                0x106aa070,
                0x19a4c116,
                0x1e376c08,
                0x2748774c,
                0x34b0bcb5,
                0x391c0cb3,
                0x4ed8aa4a,
                0x5b9cca4f,
                0x682e6ff3,
                0x748f82ee,
                0x78a5636f,
                0x84c87814.toInt(),
                0x8cc70208.toInt(),
                0x90befffa.toInt(),
                0xa4506ceb.toInt(),
                0xbef9a3f7.toInt(),
                0xc67178f2.toInt(),
            )

        private fun sha256Pure(input: ByteArray): ByteArray {
            var h0 = 0x6a09e667
            var h1 = 0xbb67ae85.toInt()
            var h2 = 0x3c6ef372
            var h3 = 0xa54ff53a.toInt()
            var h4 = 0x510e527f
            var h5 = 0x9b05688c.toInt()
            var h6 = 0x1f83d9ab
            var h7 = 0x5be0cd19

            val bitLen = input.size.toLong() * 8L
            val padLen = ((56 - (input.size + 1) % 64) + 64) % 64
            val padded = ByteArray(input.size + 1 + padLen + 8)
            input.copyInto(padded, 0)
            padded[input.size] = 0x80.toByte()
            for (i in 0 until 8) {
                padded[padded.size - 8 + i] = ((bitLen ushr (56 - i * 8)) and 0xFF).toByte()
            }

            val w = IntArray(64)
            var offset = 0
            while (offset < padded.size) {
                for (i in 0 until 16) {
                    val idx = offset + i * 4
                    w[i] =
                        ((padded[idx].toInt() and 0xFF) shl 24) or
                        ((padded[idx + 1].toInt() and 0xFF) shl 16) or
                        ((padded[idx + 2].toInt() and 0xFF) shl 8) or
                        (padded[idx + 3].toInt() and 0xFF)
                }
                for (i in 16 until 64) {
                    val s0 = w[i - 15].rotateRight(7) xor w[i - 15].rotateRight(18) xor (w[i - 15] ushr 3)
                    val s1 = w[i - 2].rotateRight(17) xor w[i - 2].rotateRight(19) xor (w[i - 2] ushr 10)
                    w[i] = w[i - 16] + s0 + w[i - 7] + s1
                }
                var a = h0
                var b = h1
                var c = h2
                var d = h3
                var e = h4
                var f = h5
                var g = h6
                var h = h7
                for (i in 0 until 64) {
                    val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                    val ch = (e and f) xor (e.inv() and g)
                    val temp1 = h + s1 + ch + SHA256_K[i] + w[i]
                    val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                    val maj = (a and b) xor (a and c) xor (b and c)
                    val temp2 = s0 + maj
                    h = g
                    g = f
                    f = e
                    e = d + temp1
                    d = c
                    c = b
                    b = a
                    a = temp1 + temp2
                }
                h0 += a
                h1 += b
                h2 += c
                h3 += d
                h4 += e
                h5 += f
                h6 += g
                h7 += h
                offset += 64
            }

            val out = ByteArray(32)
            val hs = intArrayOf(h0, h1, h2, h3, h4, h5, h6, h7)
            for (i in 0 until 8) {
                val v = hs[i]
                out[i * 4] = ((v ushr 24) and 0xFF).toByte()
                out[i * 4 + 1] = ((v ushr 16) and 0xFF).toByte()
                out[i * 4 + 2] = ((v ushr 8) and 0xFF).toByte()
                out[i * 4 + 3] = (v and 0xFF).toByte()
            }
            return out
        }
    }
}

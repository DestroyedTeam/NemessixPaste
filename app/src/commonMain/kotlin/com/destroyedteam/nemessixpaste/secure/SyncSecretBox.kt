package com.destroyedteam.nemessixpaste.secure

/**
 * Platform-agnostic secret-at-rest sealing contract for SyncGroup v4 private keys,
 * `activeGskEnc` (including `(keyEpoch, keyEventId)` grace cache), and `groupHintKeyEnc`.
 */
interface SyncSecretBox {
    suspend fun seal(plaintext: ByteArray): ByteArray

    suspend fun open(ciphertext: ByteArray): ByteArray
}

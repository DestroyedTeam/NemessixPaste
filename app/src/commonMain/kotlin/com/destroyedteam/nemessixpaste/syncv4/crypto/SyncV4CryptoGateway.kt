package com.destroyedteam.nemessixpaste.syncv4.crypto

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Platform-agnostic cryptographic & protocol gateway for SyncGroup v4 (`M1B`).
 *
 * On desktop JVM, implemented by `DesktopSyncV4CryptoGateway` delegating 100% of
 * SPAKE2-P256, Noise_XX, AEAD, GSK/CEK/ContentManifest, `compile_roster`,
 * `ChannelGenerationArbiter`, `EphemeralTokenStateMachine`, and `OriginWatermark`
 * operations to the Rust `crates/nemessix-core` cdylib via JNA (`NemessixCoreBridge`).
 */
interface SyncV4CryptoGateway {
    val isAvailable: Boolean

    fun handleClose(handle: Long): Result<Boolean>

    fun generateIdentity(): Result<JsonObject>

    fun deriveDeviceId(signPublicKeyB64: String): Result<String>

    fun generateGroupId(): Result<String>

    fun generateGroupHintKey(): Result<String>

    fun computeMachineHint(
        groupHintKeyB64: String,
        osHardwareUuidB64: String,
    ): Result<String>

    fun ed25519Sign(
        signSecretB64: String,
        messageB64: String,
    ): Result<String>

    fun ed25519Verify(
        signPubB64: String,
        messageB64: String,
        signatureB64: String,
    ): Result<Boolean>

    fun sha256Bytes(bytes: ByteArray): Result<String>

    fun canonicalImageSha256(
        width: Int,
        height: Int,
        rgbaBytes: ByteArray,
    ): Result<String>

    fun encodeInvite(requestJson: String): Result<String>

    fun decodeVerifyInvite(
        uri: String,
        nowMs: Long,
    ): Result<JsonObject>

    fun redactInviteUris(text: String): Result<String>

    // SPAKE2-P256 2-RTT Pairing v4
    fun spake2InitiatorStart(requestJson: String): Result<JsonObject>

    fun spake2AcceptorStart(requestJson: String): Result<JsonObject>

    fun spake2InitiatorVerify(requestJson: String): Result<JsonObject>

    fun spake2AcceptorVerify(requestJson: String): Result<JsonObject>

    fun spake2AcceptorSealProvision(requestJson: String): Result<JsonObject>

    fun spake2InitiatorOpenProvision(requestJson: String): Result<JsonObject>

    fun spake2AcceptorVerifyAck(requestJson: String): Result<JsonObject>

    // Ephemeral Token 3-state machine
    fun tokenMachineCreate(requestJson: String): Result<JsonObject>

    fun tokenMachineOp(requestJson: String): Result<JsonObject>

    // Noise_XX L1 Handshake & Transport
    fun l1InitiatorStart(requestJson: String): Result<JsonObject>

    fun l1ResponderStep1(requestJson: String): Result<JsonObject>

    fun l1InitiatorStep2(requestJson: String): Result<JsonObject>

    fun l1ResponderStep2(requestJson: String): Result<JsonObject>

    fun l1WsSeal(requestJson: String): Result<JsonObject>

    fun l1WsOpen(requestJson: String): Result<JsonObject>

    fun l1HttpSealRequest(requestJson: String): Result<JsonObject>

    fun l1HttpOpenRequest(requestJson: String): Result<JsonObject>

    fun l1HttpSealResponse(requestJson: String): Result<JsonObject>

    fun l1HttpOpenResponse(requestJson: String): Result<JsonObject>

    // Roster DAG, GSK, CEK, Manifest, Leader & Merge
    fun compileRoster(requestJson: String): Result<JsonObject>

    fun wrapGskBatch(requestJson: String): Result<JsonObject>

    fun unwrapGsk(requestJson: String): Result<JsonObject>

    fun buildAndSignRosterEvent(requestJson: String): Result<JsonObject>

    fun signGroupMergeCosig(requestJson: String): Result<JsonObject>

    fun computeRosterProofHash(requestJson: String): Result<JsonObject>

    fun selectRotationLeader(requestJson: String): Result<JsonObject>

    fun chooseMergeWinner(requestJson: String): Result<JsonObject>

    fun wrapCek(requestJson: String): Result<JsonObject>

    fun unwrapCek(requestJson: String): Result<JsonObject>

    fun sealManifestChunk(requestJson: String): Result<JsonObject>

    fun openManifestChunk(requestJson: String): Result<JsonObject>

    fun validateManifest(requestJson: String): Result<JsonObject>

    fun validateHopPath(requestJson: String): Result<JsonObject>

    // Routing & Watermark
    fun classifyLocalRoute(requestJson: String): Result<JsonObject>

    fun advanceWatermark(requestJson: String): Result<JsonObject>

    fun channelArbiterCreate(requestJson: String): Result<JsonObject>

    fun channelArbiterOp(requestJson: String): Result<JsonObject>
}

/**
 * Helper to unwrap `{"ok": true, "data": ...}` or fail with `"error"`.
 */
fun unwrapSyncJsonObject(
    element: JsonElement?,
    opName: String,
): JsonObject =
    (element as? JsonObject)
        ?: error("$opName returned non-object data: $element")

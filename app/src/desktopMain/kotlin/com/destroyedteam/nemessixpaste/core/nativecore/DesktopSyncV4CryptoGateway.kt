package com.destroyedteam.nemessixpaste.core.nativecore

import com.destroyedteam.nemessixpaste.syncv4.crypto.SyncV4CryptoGateway
import com.sun.jna.NativeLibrary
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Desktop JVM implementation of [SyncV4CryptoGateway] backed by the Rust `nemessix-core`
 * `sync-core` cdylib via [NemessixCoreApi]. Every native pointer returned by Rust is
 * guaranteed to be released via `nemessix_core_free_string` in `finally`.
 */
class DesktopSyncV4CryptoGateway(
    private val apiProvider: () -> NemessixCoreApi? = { NemessixCoreApi.INSTANCE },
) : SyncV4CryptoGateway {
    private companion object {
        const val MAX_FFI_RESPONSE_BYTES = 16 * 1024 * 1024
    }

    private fun NemessixCoreApi.nemessix_core_c_str_len_bounded(
        ptr: Pointer?,
        maxBytes: NativeLong,
    ): NativeLong =
        NativeLibrary
            .getInstance("nemessix_core")
            .getFunction("nemessix_core_c_str_len_bounded")
            .invoke(NativeLong::class.java, arrayOf<Any?>(ptr, maxBytes)) as NativeLong

    private val json =
        Json {
            ignoreUnknownKeys = true
            isLenient = true
        }

    override val isAvailable: Boolean
        get() = apiProvider() != null

    private fun requireApi(): NemessixCoreApi = apiProvider() ?: error("nemessix_core native library is not loaded")

    private fun readAndFree(
        api: NemessixCoreApi,
        ptr: Pointer?,
    ): String {
        if (ptr == null) error("nemessix_core FFI returned null pointer")
        return try {
            val len = api.nemessix_core_c_str_len_bounded(ptr, NativeLong(MAX_FFI_RESPONSE_BYTES.toLong())).toLong()
            if (len < 0 || len > MAX_FFI_RESPONSE_BYTES) {
                throw IllegalStateException(
                    "Native FFI response exceeded bounded C-string limit ($MAX_FFI_RESPONSE_BYTES bytes)",
                )
            }
            if (len == 0L) return ""
            ptr.getByteArray(0, len.toInt()).decodeToString()
        } finally {
            api.nemessix_core_free_string(ptr)
        }
    }

    private fun callRaw(
        opName: String,
        invoke: (NemessixCoreApi) -> Pointer?,
    ): Result<JsonElement> =
        runCatching {
            val api = requireApi()
            val raw = readAndFree(api, invoke(api))
            val env = json.parseToJsonElement(raw).jsonObject
            val ok = env["ok"]?.jsonPrimitive?.booleanOrNull == true
            if (!ok) {
                val errMsg = env["error"]?.jsonPrimitive?.content ?: "$opName failed"
                error(errMsg)
            }
            env["data"] ?: error("$opName returned ok=true with missing data")
        }

    private fun callObj(
        opName: String,
        invoke: (NemessixCoreApi) -> Pointer?,
    ): Result<JsonObject> = callRaw(opName, invoke).map { it.jsonObject }

    private fun callStr(
        opName: String,
        invoke: (NemessixCoreApi) -> Pointer?,
    ): Result<String> = callRaw(opName, invoke).map { it.jsonPrimitive.content }

    override fun handleClose(handle: Long): Result<Boolean> =
        callObj("sync_handle_close") { it.nemessix_core_sync_handle_close(handle) }
            .map { it["closed"]?.jsonPrimitive?.boolean == true }

    override fun generateIdentity(): Result<JsonObject> =
        callObj("sync_generate_identity") { it.nemessix_core_sync_generate_identity() }

    override fun deriveDeviceId(signPublicKeyB64: String): Result<String> =
        callStr("sync_derive_device_id") { it.nemessix_core_sync_derive_device_id(signPublicKeyB64) }

    override fun generateGroupId(): Result<String> =
        callStr("sync_generate_group_id") { it.nemessix_core_sync_generate_group_id() }

    override fun generateGroupHintKey(): Result<String> =
        callStr("sync_generate_group_hint_key") { it.nemessix_core_sync_generate_group_hint_key() }

    override fun computeMachineHint(
        groupHintKeyB64: String,
        osHardwareUuidB64: String,
    ): Result<String> {
        val req =
            buildJsonObject {
                put("groupHintKeyB64", groupHintKeyB64)
                put("osHardwareUuidB64", osHardwareUuidB64)
            }.toString()
        return callStr("sync_compute_machine_hint") { it.nemessix_core_sync_compute_machine_hint(req) }
    }

    override fun ed25519Sign(
        signSecretB64: String,
        messageB64: String,
    ): Result<String> {
        val req =
            buildJsonObject {
                put("signSecretB64", signSecretB64)
                put("messageB64", messageB64)
            }.toString()
        return callObj("sync_ed25519_sign") { it.nemessix_core_sync_ed25519_sign(req) }
            .map { it["signatureB64"]!!.jsonPrimitive.content }
    }

    override fun ed25519Verify(
        signPubB64: String,
        messageB64: String,
        signatureB64: String,
    ): Result<Boolean> {
        val req =
            buildJsonObject {
                put("signPubB64", signPubB64)
                put("messageB64", messageB64)
                put("signatureB64", signatureB64)
            }.toString()
        return callObj("sync_ed25519_verify") { it.nemessix_core_sync_ed25519_verify(req) }
            .map { it["valid"]?.jsonPrimitive?.boolean == true }
    }

    override fun sha256Bytes(bytes: ByteArray): Result<String> =
        callStr("sync_sha256_bytes") { it.nemessix_core_sync_sha256_bytes(bytes, bytes.size.toLong()) }

    override fun canonicalImageSha256(
        width: Int,
        height: Int,
        rgbaBytes: ByteArray,
    ): Result<String> =
        callStr("sync_canonical_image_sha256") {
            it.nemessix_core_sync_canonical_image_sha256(width, height, rgbaBytes, rgbaBytes.size.toLong())
        }

    override fun encodeInvite(requestJson: String): Result<String> =
        callStr("sync_encode_invite") { it.nemessix_core_sync_encode_invite(requestJson) }

    override fun decodeVerifyInvite(
        uri: String,
        nowMs: Long,
    ): Result<JsonObject> {
        val req =
            buildJsonObject {
                put("uri", uri)
                put("nowMs", nowMs)
            }.toString()
        return callObj("sync_decode_verify_invite") { it.nemessix_core_sync_decode_verify_invite(req) }
    }

    override fun redactInviteUris(text: String): Result<String> =
        callStr("sync_redact_invite_uris") { it.nemessix_core_sync_redact_invite_uris(text) }

    override fun spake2InitiatorStart(requestJson: String): Result<JsonObject> =
        callObj("sync_spake2_initiator_start") { it.nemessix_core_sync_spake2_initiator_start(requestJson) }

    override fun spake2AcceptorStart(requestJson: String): Result<JsonObject> =
        callObj("sync_spake2_acceptor_start") { it.nemessix_core_sync_spake2_acceptor_start(requestJson) }

    override fun spake2InitiatorVerify(requestJson: String): Result<JsonObject> =
        callObj("sync_spake2_initiator_verify") { it.nemessix_core_sync_spake2_initiator_verify(requestJson) }

    override fun spake2AcceptorVerify(requestJson: String): Result<JsonObject> =
        callObj("sync_spake2_acceptor_verify") { it.nemessix_core_sync_spake2_acceptor_verify(requestJson) }

    override fun spake2AcceptorSealProvision(requestJson: String): Result<JsonObject> =
        callObj(
            "sync_spake2_acceptor_seal_provision",
        ) { it.nemessix_core_sync_spake2_acceptor_seal_provision(requestJson) }

    override fun spake2InitiatorOpenProvision(requestJson: String): Result<JsonObject> =
        callObj(
            "sync_spake2_initiator_open_provision",
        ) { it.nemessix_core_sync_spake2_initiator_open_provision(requestJson) }

    override fun spake2AcceptorVerifyAck(requestJson: String): Result<JsonObject> =
        callObj("sync_spake2_acceptor_verify_ack") { it.nemessix_core_sync_spake2_acceptor_verify_ack(requestJson) }

    override fun tokenMachineCreate(requestJson: String): Result<JsonObject> =
        callObj("sync_token_machine_create") { it.nemessix_core_sync_token_machine_create(requestJson) }

    override fun tokenMachineOp(requestJson: String): Result<JsonObject> =
        callObj("sync_token_machine_op") { it.nemessix_core_sync_token_machine_op(requestJson) }

    override fun l1InitiatorStart(requestJson: String): Result<JsonObject> =
        callObj("sync_l1_initiator_start") { it.nemessix_core_sync_l1_initiator_start(requestJson) }

    override fun l1ResponderStep1(requestJson: String): Result<JsonObject> =
        callObj("sync_l1_responder_step1") { it.nemessix_core_sync_l1_responder_step1(requestJson) }

    override fun l1InitiatorStep2(requestJson: String): Result<JsonObject> =
        callObj("sync_l1_initiator_step2") { it.nemessix_core_sync_l1_initiator_step2(requestJson) }

    override fun l1ResponderStep2(requestJson: String): Result<JsonObject> =
        callObj("sync_l1_responder_step2") { it.nemessix_core_sync_l1_responder_step2(requestJson) }

    override fun l1WsSeal(requestJson: String): Result<JsonObject> =
        callObj("sync_l1_ws_seal") { it.nemessix_core_sync_l1_ws_seal(requestJson) }

    override fun l1WsOpen(requestJson: String): Result<JsonObject> =
        callObj("sync_l1_ws_open") { it.nemessix_core_sync_l1_ws_open(requestJson) }

    override fun l1HttpSealRequest(requestJson: String): Result<JsonObject> =
        callObj("sync_l1_http_seal_request") { it.nemessix_core_sync_l1_http_seal_request(requestJson) }

    override fun l1HttpOpenRequest(requestJson: String): Result<JsonObject> =
        callObj("sync_l1_http_open_request") { it.nemessix_core_sync_l1_http_open_request(requestJson) }

    override fun l1HttpSealResponse(requestJson: String): Result<JsonObject> =
        callObj("sync_l1_http_seal_response") { it.nemessix_core_sync_l1_http_seal_response(requestJson) }

    override fun l1HttpOpenResponse(requestJson: String): Result<JsonObject> =
        callObj("sync_l1_http_open_response") { it.nemessix_core_sync_l1_http_open_response(requestJson) }

    override fun compileRoster(requestJson: String): Result<JsonObject> =
        callObj("sync_compile_roster") { it.nemessix_core_sync_compile_roster(requestJson) }

    override fun wrapGskBatch(requestJson: String): Result<JsonObject> =
        callObj("sync_wrap_gsk_batch") { it.nemessix_core_sync_wrap_gsk_batch(requestJson) }

    override fun unwrapGsk(requestJson: String): Result<JsonObject> =
        callObj("sync_unwrap_gsk") { it.nemessix_core_sync_unwrap_gsk(requestJson) }

    override fun buildAndSignRosterEvent(requestJson: String): Result<JsonObject> =
        callObj("sync_build_and_sign_roster_event") { it.nemessix_core_sync_build_and_sign_roster_event(requestJson) }

    override fun signGroupMergeCosig(requestJson: String): Result<JsonObject> =
        callObj("sync_sign_group_merge_cosig") { it.nemessix_core_sync_sign_group_merge_cosig(requestJson) }

    override fun computeRosterProofHash(requestJson: String): Result<JsonObject> =
        callObj("sync_compute_roster_proof_hash") { it.nemessix_core_sync_compute_roster_proof_hash(requestJson) }

    override fun selectRotationLeader(requestJson: String): Result<JsonObject> =
        callObj("sync_select_rotation_leader") { it.nemessix_core_sync_select_rotation_leader(requestJson) }

    override fun chooseMergeWinner(requestJson: String): Result<JsonObject> =
        callObj("sync_choose_merge_winner") { it.nemessix_core_sync_choose_merge_winner(requestJson) }

    override fun wrapCek(requestJson: String): Result<JsonObject> =
        callObj("sync_wrap_cek") { it.nemessix_core_sync_wrap_cek(requestJson) }

    override fun unwrapCek(requestJson: String): Result<JsonObject> =
        callObj("sync_unwrap_cek") { it.nemessix_core_sync_unwrap_cek(requestJson) }

    override fun sealManifestChunk(requestJson: String): Result<JsonObject> =
        callObj("sync_seal_manifest_chunk") { it.nemessix_core_sync_seal_manifest_chunk(requestJson) }

    override fun openManifestChunk(requestJson: String): Result<JsonObject> =
        callObj("sync_open_manifest_chunk") { it.nemessix_core_sync_open_manifest_chunk(requestJson) }

    override fun validateManifest(requestJson: String): Result<JsonObject> =
        callObj("sync_validate_manifest") { it.nemessix_core_sync_validate_manifest(requestJson) }

    override fun validateHopPath(requestJson: String): Result<JsonObject> =
        callObj("sync_validate_hop_path") { it.nemessix_core_sync_validate_hop_path(requestJson) }

    override fun classifyLocalRoute(requestJson: String): Result<JsonObject> =
        callObj("sync_classify_local_route") { it.nemessix_core_sync_classify_local_route(requestJson) }

    override fun advanceWatermark(requestJson: String): Result<JsonObject> =
        callObj("sync_advance_watermark") { it.nemessix_core_sync_advance_watermark(requestJson) }

    override fun channelArbiterCreate(requestJson: String): Result<JsonObject> =
        callObj("sync_channel_arbiter_create") { it.nemessix_core_sync_channel_arbiter_create(requestJson) }

    override fun channelArbiterOp(requestJson: String): Result<JsonObject> =
        callObj("sync_channel_arbiter_op") { it.nemessix_core_sync_channel_arbiter_op(requestJson) }
}

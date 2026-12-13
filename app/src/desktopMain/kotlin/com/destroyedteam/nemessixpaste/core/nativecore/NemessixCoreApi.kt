package com.destroyedteam.nemessixpaste.core.nativecore

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import io.github.oshai.kotlinlogging.KotlinLogging

/**
 * JNA bindings to the shared Rust `nemessix-core` dynamic library
 * (`libnemessix_core.dylib` / `nemessix_core.dll` / `libnemessix_core.so`).
 *
 * Every function returning [Pointer] yields a Rust-allocated UTF-8 C string containing a JSON
 * envelope `{"ok": true, "data": ...}` or `{"ok": false, "error": "..."}` that MUST be released
 * with [nemessix_core_free_string].
 */
interface NemessixCoreApi : Library {

    fun nemessix_core_free_string(ptr: Pointer?)

    fun nemessix_core_c_str_len_bounded(
        ptr: Pointer?,
        maxBytes: Long,
    ): Long

    fun nemessix_core_version(): Pointer?

    fun nemessix_core_tokenize_big_bang(reqJson: String): Pointer?

    fun nemessix_core_rejoin_tokens(reqJson: String): Pointer?

    fun nemessix_core_build_search_tokens(text: String): Pointer?

    fun nemessix_core_extract_flat_rtfd_base64(rtfdBase64: String): Pointer?

    fun nemessix_core_extract_rtf_picts_base64(rtfBase64: String): Pointer?

    fun nemessix_core_extract_html_assets(html: String): Pointer?

    fun nemessix_core_rewrite_html_inline(reqJson: String): Pointer?

    fun nemessix_core_parse_im_richedit_base64(xmlBase64: String): Pointer?

    fun nemessix_core_emit_im_richedit_xml(docJson: String): Pointer?

    fun nemessix_core_plan_paste(reqJson: String): Pointer?

    fun nemessix_core_project_composite(reqJson: String): Pointer?

    // Raw-byte pointer FFI & P0/P1 fused analysis / hash / media exports
    // Uses fixed-width 64-bit `Long` (`u64` in Rust) for safe LLP64/LP64 portability across Windows/macOS/Linux.

    fun nemessix_core_extract_flat_rtfd_bytes(
        bytes: ByteArray,
        len: Long,
    ): Pointer?

    fun nemessix_core_analyze_flat_rtfd_bytes(
        bytes: ByteArray,
        len: Long,
        optsJson: String?,
    ): Pointer?

    fun nemessix_core_extract_rtf_picts_bytes(
        bytes: ByteArray,
        len: Long,
    ): Pointer?

    fun nemessix_core_analyze_rtf_bytes(
        bytes: ByteArray,
        len: Long,
        optsJson: String?,
    ): Pointer?

    fun nemessix_core_parse_im_richedit_bytes(
        bytes: ByteArray,
        len: Long,
    ): Pointer?

    fun nemessix_core_decode_html_bytes(
        bytes: ByteArray,
        len: Long,
        knownCharset: String?,
    ): Pointer?

    fun nemessix_core_analyze_html_bytes(
        bytes: ByteArray,
        len: Long,
        optsJson: String?,
    ): Pointer?

    fun nemessix_core_sanitize_html_rich_text(
        bytes: ByteArray,
        len: Long,
    ): Pointer?

    fun nemessix_core_hash_file(
        path: String,
        emptyReturnsEmpty: Byte,
    ): Pointer?

    fun nemessix_core_build_file_info_tree(reqJson: String): Pointer?

    fun nemessix_core_calculate_total_size_with_limit(reqJson: String): Pointer?

    fun nemessix_core_probe_image_file(path: String): Pointer?

    fun nemessix_core_probe_image_bytes(
        bytes: ByteArray,
        len: Long,
    ): Pointer?

    fun nemessix_core_generate_thumbnail(reqJson: String): Pointer?

    // SyncGroup v4 (`sync-core`) panic-safe C-ABI exports (M1A)

    fun nemessix_core_sync_generate_identity(): Pointer?

    fun nemessix_core_sync_derive_device_id(signPubB64: String): Pointer?

    fun nemessix_core_sync_compute_machine_hint(reqJson: String): Pointer?

    fun nemessix_core_sync_encode_invite(reqJson: String): Pointer?

    fun nemessix_core_sync_decode_verify_invite(reqJson: String): Pointer?

    fun nemessix_core_sync_redact_invite_uris(text: String): Pointer?

    fun nemessix_core_sync_compile_roster(reqJson: String): Pointer?

    fun nemessix_core_sync_classify_local_route(reqJson: String): Pointer?

    fun nemessix_core_sync_advance_watermark(reqJson: String): Pointer?

    // SyncGroup v4 (`sync-core`) M1B runtime C-ABI exports

    fun nemessix_core_sync_handle_close(handle: Long): Pointer?

    fun nemessix_core_sync_generate_group_id(): Pointer?

    fun nemessix_core_sync_generate_group_hint_key(): Pointer?

    fun nemessix_core_sync_ed25519_sign(reqJson: String): Pointer?

    fun nemessix_core_sync_ed25519_verify(reqJson: String): Pointer?

    fun nemessix_core_sync_sha256_bytes(
        bytes: ByteArray,
        len: Long,
    ): Pointer?

    fun nemessix_core_sync_canonical_image_sha256(
        width: Int,
        height: Int,
        rgbaBytes: ByteArray,
        rgbaLen: Long,
    ): Pointer?

    fun nemessix_core_sync_spake2_initiator_start(reqJson: String): Pointer?

    fun nemessix_core_sync_spake2_acceptor_start(reqJson: String): Pointer?

    fun nemessix_core_sync_spake2_initiator_verify(reqJson: String): Pointer?

    fun nemessix_core_sync_spake2_acceptor_verify(reqJson: String): Pointer?

    fun nemessix_core_sync_spake2_acceptor_seal_provision(reqJson: String): Pointer?

    fun nemessix_core_sync_spake2_initiator_open_provision(reqJson: String): Pointer?

    fun nemessix_core_sync_spake2_acceptor_verify_ack(reqJson: String): Pointer?

    fun nemessix_core_sync_token_machine_create(reqJson: String): Pointer?

    fun nemessix_core_sync_token_machine_op(reqJson: String): Pointer?

    fun nemessix_core_sync_l1_initiator_start(reqJson: String): Pointer?

    fun nemessix_core_sync_l1_responder_step1(reqJson: String): Pointer?

    fun nemessix_core_sync_l1_initiator_step2(reqJson: String): Pointer?

    fun nemessix_core_sync_l1_responder_step2(reqJson: String): Pointer?

    fun nemessix_core_sync_l1_ws_seal(reqJson: String): Pointer?

    fun nemessix_core_sync_l1_ws_open(reqJson: String): Pointer?

    fun nemessix_core_sync_l1_http_seal_request(reqJson: String): Pointer?

    fun nemessix_core_sync_l1_http_open_request(reqJson: String): Pointer?

    fun nemessix_core_sync_l1_http_seal_response(reqJson: String): Pointer?

    fun nemessix_core_sync_l1_http_open_response(reqJson: String): Pointer?

    fun nemessix_core_sync_wrap_gsk_batch(reqJson: String): Pointer?

    fun nemessix_core_sync_unwrap_gsk(reqJson: String): Pointer?

    fun nemessix_core_sync_build_and_sign_roster_event(reqJson: String): Pointer?

    fun nemessix_core_sync_sign_group_merge_cosig(reqJson: String): Pointer?

    fun nemessix_core_sync_compute_roster_proof_hash(reqJson: String): Pointer?

    fun nemessix_core_sync_select_rotation_leader(reqJson: String): Pointer?

    fun nemessix_core_sync_choose_merge_winner(reqJson: String): Pointer?

    fun nemessix_core_sync_wrap_cek(reqJson: String): Pointer?

    fun nemessix_core_sync_unwrap_cek(reqJson: String): Pointer?

    fun nemessix_core_sync_seal_manifest_chunk(reqJson: String): Pointer?

    fun nemessix_core_sync_open_manifest_chunk(reqJson: String): Pointer?

    fun nemessix_core_sync_validate_manifest(reqJson: String): Pointer?

    fun nemessix_core_sync_validate_hop_path(reqJson: String): Pointer?

    fun nemessix_core_sync_channel_arbiter_create(reqJson: String): Pointer?

    fun nemessix_core_sync_channel_arbiter_op(reqJson: String): Pointer?

    companion object {
        private val logger = KotlinLogging.logger {}

        private val loadResult: NemessixCoreLoadResult by lazy {
            loadNemessixCoreApi(
                onError = { message, error ->
                    logger.error(error) { message }
                },
            )
        }

        val INSTANCE: NemessixCoreApi?
            get() = loadResult.api

        val LOAD_ERROR: Throwable?
            get() = loadResult.failure

        val LOAD_ERROR_SUMMARY: String?
            get() = loadResult.diagnosticMessage
    }
}

internal data class NemessixCoreLoadResult(
    val api: NemessixCoreApi?,
    val failure: Throwable? = null,
    val diagnosticMessage: String? = null,
)

internal fun expectedNemessixCoreResourcePath(
    osName: String,
    osArch: String,
): String {
    val normalizedOs = osName.lowercase()
    val normalizedArch = osArch.lowercase()
    val isArm = normalizedArch.contains("arm") || normalizedArch.contains("aarch64")
    val jnaDir =
        when {
            normalizedOs.contains("mac") || normalizedOs.contains("darwin") ->
                if (isArm) "darwin-aarch64" else "darwin-x86-64"
            normalizedOs.contains("win") ->
                if (isArm) "win32-aarch64" else "win32-x86-64"
            normalizedOs.contains("linux") ->
                if (isArm) "linux-aarch64" else "linux-x86-64"
            else -> "unknown"
        }
    val libName =
        when {
            normalizedOs.contains("mac") || normalizedOs.contains("darwin") -> "libnemessix_core.dylib"
            normalizedOs.contains("win") -> "nemessix_core.dll"
            else -> "libnemessix_core.so"
        }
    return "$jnaDir/$libName"
}

internal fun loadNemessixCoreApi(
    osName: String = System.getProperty("os.name").orEmpty(),
    osArch: String = System.getProperty("os.arch").orEmpty(),
    jnaLibraryPath: String? = System.getProperty("jna.library.path"),
    onError: (String, Throwable) -> Unit = { _, _ -> },
    loader: () -> NemessixCoreApi = {
        // Force UTF-8 marshaling for all C string arguments regardless of host ANSI codepage
        // (e.g. Windows Cp1252 would otherwise corrupt CJK/non-ASCII JSON payloads into '????').
        Native.load(
            "nemessix_core",
            NemessixCoreApi::class.java,
            mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"),
        )
    },
): NemessixCoreLoadResult =
    try {
        NemessixCoreLoadResult(api = loader())
    } catch (error: Throwable) {
        val expectedResource = expectedNemessixCoreResourcePath(osName, osArch)
        val pathSummary = jnaLibraryPath?.takeIf { it.isNotBlank() } ?: "<unset>"
        val errorClass = error::class.qualifiedName ?: error.javaClass.name
        val detail = error.message?.takeIf { it.isNotBlank() } ?: "<no message>"
        val message =
            "Failed to load nemessix_core native library " +
                "(os.name=$osName, os.arch=$osArch, expectedResource=$expectedResource, " +
                "jna.library.path=$pathSummary): $errorClass: $detail"
        onError(message, error)
        NemessixCoreLoadResult(
            api = null,
            failure = error,
            diagnosticMessage = message,
        )
    }

package com.destroyedteam.nemessixpaste.core.nativecore

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer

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

    companion object {
        val INSTANCE: NemessixCoreApi? by lazy {
            runCatching {
                // Force UTF-8 marshaling for all C string arguments regardless of host ANSI codepage
                // (e.g. Windows Cp1252 would otherwise corrupt CJK/non-ASCII JSON payloads into '????').
                Native.load(
                    "nemessix_core",
                    NemessixCoreApi::class.java,
                    mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"),
                )
            }.getOrNull()
        }
    }
}

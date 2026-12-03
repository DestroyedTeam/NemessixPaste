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

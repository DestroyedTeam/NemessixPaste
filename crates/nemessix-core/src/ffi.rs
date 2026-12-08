//! Panic-safe C-ABI surface for JVM (JNA), Swift, Kotlin/Native, and C consumers.
//!
//! Every exported function catches Rust panics at the FFI boundary and returns an allocated
//! UTF-8 C string (JSON envelope `{ "ok": ..., "error": ... }`) that callers release via
//! `nemessix_core_free_string`.

use base64::Engine as _;
use serde::{Deserialize, Serialize};
#[cfg(feature = "text-core")]
use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::panic::catch_unwind;

#[cfg(feature = "text-core")]
use std::path::Path;

#[cfg(feature = "text-core")]
use crate::bigbang::{
    build_search_tokens, rejoin_tokens, tokenize_big_bang, BigBangResult, BigBangToken, RejoinMode,
    TokenizeOptions,
};
#[cfg(feature = "text-core")]
use crate::composite::im_xml::{emit_im_richedit_xml, parse_im_richedit_bytes, ImRichDocument};
#[cfg(feature = "text-core")]
use crate::composite::paste_profile::{plan_paste, PastePlanRequest};
#[cfg(feature = "text-core")]
use crate::composite::{
    project_flat_rtfd, project_html_inline, project_markdown, project_plain_text,
    project_rtf_with_pict, CompositeDocument,
};
#[cfg(feature = "text-core")]
use crate::extract::charset::decode_html_bytes;
#[cfg(feature = "text-core")]
use crate::extract::flat_rtfd::{parse_flat_rtfd, RtfdAttachment};
#[cfg(feature = "text-core")]
use crate::extract::html_assets::{extract_html_assets, rewrite_html_for_web_inline};
#[cfg(feature = "text-core")]
use crate::extract::html_stream::{
    analyze_html, sanitize_html_for_rich_text, HtmlAnalyzeOptions,
};
#[cfg(feature = "text-core")]
use crate::extract::rtf_pict::extract_rtf_pictures;
#[cfg(feature = "text-core")]
use crate::extract::rtf_stream::{analyze_rtf, RtfAnalyzeOptions};
#[cfg(feature = "text-core")]
use crate::fs_hash::{
    build_file_info_tree, calculate_total_size_with_limit, hash_file_streaming,
    FileInfoTreeRequest, TotalSizeRequest,
};
#[cfg(feature = "text-core")]
use crate::media::{generate_thumbnail, probe_image_bytes, probe_image_file, ThumbnailRequest};
use crate::CORE_VERSION;

#[cfg(feature = "text-core")]
const MAX_FFI_INPUT_BYTES: u64 = 128 * 1024 * 1024;

#[derive(Serialize)]
struct FfiEnvelope<T: Serialize> {
    ok: bool,
    #[serde(skip_serializing_if = "Option::is_none")]
    data: Option<T>,
    #[serde(skip_serializing_if = "Option::is_none")]
    error: Option<String>,
}

fn to_c_string(s: String) -> *mut c_char {
    // Strip embedded NUL bytes defensively so CString::new never fails.
    let clean = if s.as_bytes().contains(&0) {
        s.replace('\0', "")
    } else {
        s
    };
    CString::new(clean)
        .unwrap_or_else(|_| CString::new("{\"ok\":false,\"error\":\"ffi encoding error\"}").unwrap())
        .into_raw()
}

fn json_ok<T: Serialize>(data: T) -> *mut c_char {
    let env = FfiEnvelope {
        ok: true,
        data: Some(data),
        error: None,
    };
    to_c_string(serde_json::to_string(&env).unwrap_or_else(|e| {
        format!(r#"{{"ok":false,"error":"serialize error: {e}"}}"#)
    }))
}

fn json_err(msg: impl Into<String>) -> *mut c_char {
    let env = FfiEnvelope::<()> {
        ok: false,
        data: None,
        error: Some(msg.into()),
    };
    to_c_string(serde_json::to_string(&env).unwrap_or_else(|_| {
        r#"{"ok":false,"error":"ffi error"}"#.to_string()
    }))
}

unsafe fn read_c_str(ptr: *const c_char) -> Result<String, String> {
    if ptr.is_null() {
        return Err("null C string pointer".into());
    }
    CStr::from_ptr(ptr)
        .to_str()
        .map(str::to_string)
        .map_err(|e| format!("invalid UTF-8 input: {e}"))
}

#[cfg(feature = "text-core")]
unsafe fn read_optional_c_str(ptr: *const c_char) -> Result<Option<String>, String> {
    if ptr.is_null() {
        return Ok(None);
    }
    let s = read_c_str(ptr)?;
    if s.is_empty() {
        Ok(None)
    } else {
        Ok(Some(s))
    }
}

#[cfg(feature = "text-core")]
unsafe fn read_byte_slice<'a>(ptr: *const u8, len: u64) -> Result<&'a [u8], String> {
    if len == 0 {
        return Ok(&[]);
    }
    if ptr.is_null() {
        return Err("null byte buffer pointer".into());
    }
    if len > MAX_FFI_INPUT_BYTES {
        return Err(format!("byte buffer exceeds safety cap: {len}"));
    }
    Ok(std::slice::from_raw_parts(ptr, len as usize))
}

fn ffi_guard<F: FnOnce() -> *mut c_char + std::panic::UnwindSafe>(f: F) -> *mut c_char {
    match catch_unwind(f) {
        Ok(ptr) => ptr,
        Err(_) => json_err("unexpected panic in nemessix-core FFI"),
    }
}

/// Free a string previously returned by any `nemessix_core_*` function.
///
/// # Safety
/// `ptr` must be null or a pointer previously returned by `nemessix_core_*`.
#[no_mangle]
pub unsafe extern "C" fn nemessix_core_free_string(ptr: *mut c_char) {
    if !ptr.is_null() {
        drop(CString::from_raw(ptr));
    }
}

#[no_mangle]
pub extern "C" fn nemessix_core_version() -> *mut c_char {
    ffi_guard(|| json_ok(CORE_VERSION))
}

#[cfg(feature = "text-core")]
#[allow(clippy::missing_safety_doc)]
mod text_core_exports {
    use super::*;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct TokenizeRequest {
    text: String,
    #[serde(default)]
    options: TokenizeOptions,
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_tokenize_big_bang(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let raw = match read_c_str(req_json) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        let req: TokenizeRequest = match serde_json::from_str(&raw) {
            Ok(r) => r,
            Err(e) => return json_err(format!("invalid tokenize request JSON: {e}")),
        };
        json_ok(tokenize_big_bang(&req.text, &req.options))
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RejoinRequest {
    original_text: String,
    tokens: Vec<BigBangToken>,
    selected_indices: Vec<usize>,
    mode: RejoinMode,
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_rejoin_tokens(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let raw = match read_c_str(req_json) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        let req: RejoinRequest = match serde_json::from_str(&raw) {
            Ok(r) => r,
            Err(e) => return json_err(format!("invalid rejoin request JSON: {e}")),
        };
        json_ok(rejoin_tokens(
            &req.original_text,
            &req.tokens,
            &req.selected_indices,
            req.mode,
        ))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_build_search_tokens(text_ptr: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let text = match read_c_str(text_ptr) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        json_ok(build_search_tokens(&text))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_extract_flat_rtfd_base64(
    rtfd_base64: *const c_char,
) -> *mut c_char {
    ffi_guard(|| {
        let b64_str = match read_c_str(rtfd_base64) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        let bytes = match base64::engine::general_purpose::STANDARD.decode(b64_str.trim()) {
            Ok(b) => b,
            Err(e) => return json_err(format!("invalid base64 flat-rtfd: {e}")),
        };
        match parse_flat_rtfd(&bytes) {
            Ok(res) => json_ok(res),
            Err(e) => json_err(e),
        }
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_extract_rtf_picts_base64(
    rtf_base64: *const c_char,
) -> *mut c_char {
    ffi_guard(|| {
        let b64_str = match read_c_str(rtf_base64) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        let bytes = match base64::engine::general_purpose::STANDARD.decode(b64_str.trim()) {
            Ok(b) => b,
            Err(e) => return json_err(format!("invalid base64 rtf: {e}")),
        };
        json_ok(extract_rtf_pictures(&bytes))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_extract_html_assets(html_ptr: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let html = match read_c_str(html_ptr) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        json_ok(extract_html_assets(&html))
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RewriteHtmlRequest {
    html: String,
    src_to_data_uri: HashMap<String, String>,
    #[serde(default = "default_inline_budget")]
    max_total_data_bytes: usize,
}

fn default_inline_budget() -> usize {
    8 * 1024 * 1024
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_rewrite_html_inline(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let raw = match read_c_str(req_json) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        let req: RewriteHtmlRequest = match serde_json::from_str(&raw) {
            Ok(r) => r,
            Err(e) => return json_err(format!("invalid rewrite html JSON: {e}")),
        };
        json_ok(rewrite_html_for_web_inline(
            &req.html,
            &req.src_to_data_uri,
            req.max_total_data_bytes,
        ))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_parse_im_richedit_base64(
    xml_base64: *const c_char,
) -> *mut c_char {
    ffi_guard(|| {
        let b64_str = match read_c_str(xml_base64) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        let bytes = match base64::engine::general_purpose::STANDARD.decode(b64_str.trim()) {
            Ok(b) => b,
            Err(e) => return json_err(format!("invalid base64 IM XML: {e}")),
        };
        match parse_im_richedit_bytes(&bytes) {
            Ok(doc) => json_ok(doc),
            Err(e) => json_err(e),
        }
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_emit_im_richedit_xml(doc_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let raw = match read_c_str(doc_json) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        let doc: ImRichDocument = match serde_json::from_str(&raw) {
            Ok(d) => d,
            Err(e) => return json_err(format!("invalid IM XML doc JSON: {e}")),
        };
        json_ok(emit_im_richedit_xml(&doc))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_plan_paste(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let raw = match read_c_str(req_json) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        let req: PastePlanRequest = match serde_json::from_str(&raw) {
            Ok(r) => r,
            Err(e) => return json_err(format!("invalid paste plan JSON: {e}")),
        };
        json_ok(plan_paste(&req))
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct ProjectCompositeRequest {
    document: CompositeDocument,
    #[serde(default)]
    asset_bytes_base64: HashMap<String, String>,
    #[serde(default)]
    asset_paths: HashMap<String, String>,
    #[serde(default = "default_inline_budget")]
    max_inline_image_bytes: usize,
    #[serde(default)]
    include_flat_rtfd: bool,
    #[serde(default)]
    include_rtf_pict: bool,
    #[serde(default)]
    include_html_inline: bool,
    #[serde(default)]
    include_markdown: bool,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProjectCompositeResponse {
    plain_text: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    markdown: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    html_inline: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    rtf_pict: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    flat_rtfd_base64: Option<String>,
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_project_composite(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let raw = match read_c_str(req_json) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        let req: ProjectCompositeRequest = match serde_json::from_str(&raw) {
            Ok(r) => r,
            Err(e) => return json_err(format!("invalid project composite JSON: {e}")),
        };
        let b64 = base64::engine::general_purpose::STANDARD;
        let mut decoded_assets = HashMap::with_capacity(req.asset_bytes_base64.len());
        for (id, enc) in &req.asset_bytes_base64 {
            if let Ok(bytes) = b64.decode(enc.trim()) {
                decoded_assets.insert(id.clone(), bytes);
            }
        }

        let plain_text = project_plain_text(&req.document);
        let markdown = if req.include_markdown {
            Some(project_markdown(&req.document, &req.asset_paths))
        } else {
            None
        };
        let html_inline = if req.include_html_inline {
            Some(project_html_inline(
                &req.document,
                &decoded_assets,
                req.max_inline_image_bytes,
            ))
        } else {
            None
        };
        let rtf_pict = if req.include_rtf_pict {
            Some(project_rtf_with_pict(&req.document, &decoded_assets))
        } else {
            None
        };
        let flat_rtfd_base64 = if req.include_flat_rtfd {
            let bytes = project_flat_rtfd(&req.document, &decoded_assets);
            Some(b64.encode(bytes))
        } else {
            None
        };

        json_ok(ProjectCompositeResponse {
            plain_text,
            markdown,
            html_inline,
            rtf_pict,
            flat_rtfd_base64,
        })
    })
}

// ---------------------------------------------------------------------------
// Raw-byte pointer FFI & P0/P1 fused analysis / hash / media exports
// ---------------------------------------------------------------------------

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_extract_flat_rtfd_bytes(
    ptr: *const u8,
    len: u64,
) -> *mut c_char {
    ffi_guard(|| {
        let bytes = match read_byte_slice(ptr, len) {
            Ok(b) => b,
            Err(e) => return json_err(e),
        };
        match parse_flat_rtfd(bytes) {
            Ok(res) => json_ok(res),
            Err(e) => json_err(e),
        }
    })
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct FlatRtfdAnalyzeResult {
    rtf_text: Option<String>,
    plain_text: String,
    total_plain_chars: usize,
    truncated: bool,
    background_argb: Option<i32>,
    attachments: Vec<RtfdAttachment>,
    skipped_symlinks: usize,
    #[serde(skip_serializing_if = "Option::is_none")]
    big_bang: Option<BigBangResult>,
    #[serde(skip_serializing_if = "Option::is_none")]
    big_bang_analyzed_text: Option<String>,
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_analyze_flat_rtfd_bytes(
    ptr: *const u8,
    len: u64,
    opts_json: *const c_char,
) -> *mut c_char {
    ffi_guard(|| {
        let bytes = match read_byte_slice(ptr, len) {
            Ok(b) => b,
            Err(e) => return json_err(e),
        };
        let opts: RtfAnalyzeOptions = match read_optional_c_str(opts_json) {
            Ok(Some(raw)) => match serde_json::from_str(&raw) {
                Ok(o) => o,
                Err(e) => return json_err(format!("invalid flat-rtfd analyze options JSON: {e}")),
            },
            Ok(None) => RtfAnalyzeOptions::default(),
            Err(e) => return json_err(e),
        };

        let extracted = match parse_flat_rtfd(bytes) {
            Ok(res) => res,
            Err(e) => return json_err(e),
        };

        if let Some(ref rtf_text) = extracted.rtf_text {
            let mut rtf_opts = opts;
            rtf_opts.include_pictures = false;
            let analyzed = analyze_rtf(rtf_text.as_bytes(), &rtf_opts);
            json_ok(FlatRtfdAnalyzeResult {
                rtf_text: extracted.rtf_text,
                plain_text: analyzed.plain_text,
                total_plain_chars: analyzed.total_plain_chars,
                truncated: analyzed.truncated,
                background_argb: analyzed.background_argb,
                attachments: extracted.attachments,
                skipped_symlinks: extracted.skipped_symlinks,
                big_bang: analyzed.big_bang,
                big_bang_analyzed_text: analyzed.big_bang_analyzed_text,
            })
        } else {
            json_ok(FlatRtfdAnalyzeResult {
                rtf_text: None,
                plain_text: String::new(),
                total_plain_chars: 0,
                truncated: false,
                background_argb: None,
                attachments: extracted.attachments,
                skipped_symlinks: extracted.skipped_symlinks,
                big_bang: None,
                big_bang_analyzed_text: None,
            })
        }
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_extract_rtf_picts_bytes(
    ptr: *const u8,
    len: u64,
) -> *mut c_char {
    ffi_guard(|| {
        let bytes = match read_byte_slice(ptr, len) {
            Ok(b) => b,
            Err(e) => return json_err(e),
        };
        json_ok(extract_rtf_pictures(bytes))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_analyze_rtf_bytes(
    ptr: *const u8,
    len: u64,
    opts_json: *const c_char,
) -> *mut c_char {
    ffi_guard(|| {
        let bytes = match read_byte_slice(ptr, len) {
            Ok(b) => b,
            Err(e) => return json_err(e),
        };
        let opts: RtfAnalyzeOptions = match read_optional_c_str(opts_json) {
            Ok(Some(raw)) => match serde_json::from_str(&raw) {
                Ok(o) => o,
                Err(e) => return json_err(format!("invalid rtf analyze options JSON: {e}")),
            },
            Ok(None) => RtfAnalyzeOptions::default(),
            Err(e) => return json_err(e),
        };
        json_ok(analyze_rtf(bytes, &opts))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_parse_im_richedit_bytes(
    ptr: *const u8,
    len: u64,
) -> *mut c_char {
    ffi_guard(|| {
        let bytes = match read_byte_slice(ptr, len) {
            Ok(b) => b,
            Err(e) => return json_err(e),
        };
        match parse_im_richedit_bytes(bytes) {
            Ok(doc) => json_ok(doc),
            Err(e) => json_err(e),
        }
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_decode_html_bytes(
    ptr: *const u8,
    len: u64,
    known_charset: *const c_char,
) -> *mut c_char {
    ffi_guard(|| {
        let bytes = match read_byte_slice(ptr, len) {
            Ok(b) => b,
            Err(e) => return json_err(e),
        };
        let known = match read_optional_c_str(known_charset) {
            Ok(k) => k,
            Err(e) => return json_err(e),
        };
        json_ok(decode_html_bytes(bytes, known.as_deref()))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_analyze_html_bytes(
    ptr: *const u8,
    len: u64,
    opts_json: *const c_char,
) -> *mut c_char {
    ffi_guard(|| {
        let bytes = match read_byte_slice(ptr, len) {
            Ok(b) => b,
            Err(e) => return json_err(e),
        };
        let opts: HtmlAnalyzeOptions = match read_optional_c_str(opts_json) {
            Ok(Some(raw)) => match serde_json::from_str(&raw) {
                Ok(o) => o,
                Err(e) => return json_err(format!("invalid html analyze options JSON: {e}")),
            },
            Ok(None) => HtmlAnalyzeOptions::default(),
            Err(e) => return json_err(e),
        };
        let html = String::from_utf8_lossy(bytes);
        json_ok(analyze_html(&html, &opts))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sanitize_html_rich_text(
    ptr: *const u8,
    len: u64,
) -> *mut c_char {
    ffi_guard(|| {
        let bytes = match read_byte_slice(ptr, len) {
            Ok(b) => b,
            Err(e) => return json_err(e),
        };
        let html = String::from_utf8_lossy(bytes);
        json_ok(sanitize_html_for_rich_text(&html))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_hash_file(
    path_ptr: *const c_char,
    empty_returns_empty: u8,
) -> *mut c_char {
    ffi_guard(|| {
        let path_str = match read_c_str(path_ptr) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        match hash_file_streaming(Path::new(&path_str), empty_returns_empty != 0) {
            Ok(res) => json_ok(res),
            Err(e) => json_err(e),
        }
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_build_file_info_tree(
    req_json: *const c_char,
) -> *mut c_char {
    ffi_guard(|| {
        let raw = match read_c_str(req_json) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        let req: FileInfoTreeRequest = match serde_json::from_str(&raw) {
            Ok(r) => r,
            Err(e) => return json_err(format!("invalid file info tree request JSON: {e}")),
        };
        match build_file_info_tree(&req) {
            Ok(tree) => json_ok(tree),
            Err(e) => json_err(e),
        }
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_calculate_total_size_with_limit(
    req_json: *const c_char,
) -> *mut c_char {
    ffi_guard(|| {
        let raw = match read_c_str(req_json) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        let req: TotalSizeRequest = match serde_json::from_str(&raw) {
            Ok(r) => r,
            Err(e) => return json_err(format!("invalid total size request JSON: {e}")),
        };
        json_ok(calculate_total_size_with_limit(&req))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_probe_image_file(path_ptr: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let path_str = match read_c_str(path_ptr) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        match probe_image_file(Path::new(&path_str)) {
            Ok(res) => json_ok(res),
            Err(e) => json_err(e),
        }
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_probe_image_bytes(
    ptr: *const u8,
    len: u64,
) -> *mut c_char {
    ffi_guard(|| {
        let bytes = match read_byte_slice(ptr, len) {
            Ok(b) => b,
            Err(e) => return json_err(e),
        };
        match probe_image_bytes(bytes) {
            Ok(res) => json_ok(res),
            Err(e) => json_err(e),
        }
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_generate_thumbnail(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let raw = match read_c_str(req_json) {
            Ok(s) => s,
            Err(e) => return json_err(e),
        };
        let req: ThumbnailRequest = match serde_json::from_str(&raw) {
            Ok(r) => r,
            Err(e) => return json_err(format!("invalid thumbnail request JSON: {e}")),
        };
        match generate_thumbnail(&req) {
            Ok(res) => json_ok(res),
            Err(e) => json_err(e),
        }
    })
}
} // mod text_core_exports

#[cfg(feature = "text-core")]
pub use text_core_exports::*;

// ---------------------------------------------------------------------------
// SyncGroup v4 (`sync-core`) panic-safe C-ABI exports (M1A)
// ---------------------------------------------------------------------------

#[cfg(feature = "sync-core")]
mod sync_core_exports {
    use super::*;
    use crate::crypto::identity::{
        compute_machine_hint, derive_device_id, DeviceIdentity,
    };
    use crate::crypto::spake2::{
        compute_token_commitment, decode_and_verify_invite, encode_signed_invite,
        redact_invite_uris, JoinMode, SignedInvite,
    };
    use crate::group::roster::{
        compile_roster_with_context, RosterEvent, TrustedAnchorAdmin,
    };
    use crate::net::routing::{classify_local_candidate, LocalRouteCandidate};
    use crate::sync::dedup::{OriginWatermark, OriginWatermarkStore};
    use std::collections::HashMap;
    use zeroize::{Zeroize, Zeroizing};

    const MAX_SYNC_FFI_JSON_BYTES: usize = 16 * 1024 * 1024;

    fn read_bounded_c_str(ptr: *const c_char) -> Result<String, String> {
        let s = unsafe { read_c_str(ptr)? };
        if s.len() > MAX_SYNC_FFI_JSON_BYTES {
            return Err(format!(
                "sync FFI JSON input exceeds safety cap: {} bytes",
                s.len()
            ));
        }
        Ok(s)
    }

    fn decode_b64_fixed<const N: usize>(b64_str: &str, field: &str) -> Result<[u8; N], String> {
        let raw = base64::engine::general_purpose::STANDARD
            .decode(b64_str.trim())
            .map_err(|e| format!("invalid base64 for {field}: {e}"))?;
        let mut raw = Zeroizing::new(raw);
        if raw.len() != N {
            return Err(format!(
                "invalid length for {field}: expected {N} bytes, got {}",
                raw.len()
            ));
        }
        let mut out = [0u8; N];
        out.copy_from_slice(&raw);
        raw.zeroize();
        Ok(out)
    }

    #[derive(Serialize)]
    #[serde(rename_all = "camelCase")]
    struct GeneratedIdentityResponse {
        device_id: String,
        sign_public_key_b64: String,
        kx_public_key_b64: String,
        sign_secret_key_b64: String,
        kx_secret_key_b64: String,
    }

    #[no_mangle]
    pub extern "C" fn nemessix_core_sync_generate_identity() -> *mut c_char {
        ffi_guard(|| {
            let id = DeviceIdentity::generate();
            let b64 = base64::engine::general_purpose::STANDARD;
            json_ok(GeneratedIdentityResponse {
                device_id: id.device_id().to_string(),
                sign_public_key_b64: b64.encode(id.sign_public()),
                kx_public_key_b64: b64.encode(id.kx_public()),
                sign_secret_key_b64: b64.encode(id.sign_secret()),
                kx_secret_key_b64: b64.encode(id.kx_secret()),
            })
        })
    }

    /// Derive the 30-character self-certifying `deviceId` from a Base64-encoded 32-byte Ed25519 public key.
    ///
    /// # Safety
    /// `sign_pub_b64` must be null or a valid NUL-terminated UTF-8 C string.
    #[no_mangle]
    pub unsafe extern "C" fn nemessix_core_sync_derive_device_id(
        sign_pub_b64: *const c_char,
    ) -> *mut c_char {
        ffi_guard(|| {
            let raw = match read_bounded_c_str(sign_pub_b64) {
                Ok(s) => s,
                Err(e) => return json_err(e),
            };
            let pk = match decode_b64_fixed::<32>(&raw, "signPublicKey") {
                Ok(k) => k,
                Err(e) => return json_err(e),
            };
            json_ok(derive_device_id(&pk))
        })
    }

    #[derive(Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct MachineHintRequest {
        group_hint_key_b64: String,
        os_hardware_uuid_b64: String,
    }

    /// Compute a 16-hex `machineHint` and immediately zeroize the decoded `osHardwareUuid` buffer.
    ///
    /// # Safety
    /// `req_json` must be null or a valid NUL-terminated UTF-8 C string.
    #[no_mangle]
    pub unsafe extern "C" fn nemessix_core_sync_compute_machine_hint(
        req_json: *const c_char,
    ) -> *mut c_char {
        ffi_guard(|| {
            let raw = match read_bounded_c_str(req_json) {
                Ok(s) => s,
                Err(e) => return json_err(e),
            };
            let mut req: MachineHintRequest = match serde_json::from_str(&raw) {
                Ok(r) => r,
                Err(e) => return json_err(format!("invalid machineHint request JSON: {e}")),
            };
            let key = match decode_b64_fixed::<32>(&req.group_hint_key_b64, "groupHintKey") {
                Ok(k) => Zeroizing::new(k),
                Err(e) => {
                    req.group_hint_key_b64.zeroize();
                    req.os_hardware_uuid_b64.zeroize();
                    return json_err(e);
                }
            };
            let mut uuid_bytes = match base64::engine::general_purpose::STANDARD
                .decode(req.os_hardware_uuid_b64.trim())
            {
                Ok(b) => b,
                Err(e) => {
                    req.group_hint_key_b64.zeroize();
                    req.os_hardware_uuid_b64.zeroize();
                    return json_err(format!("invalid base64 for osHardwareUuid: {e}"));
                }
            };
            req.group_hint_key_b64.zeroize();
            req.os_hardware_uuid_b64.zeroize();

            let hint = compute_machine_hint(&key, &mut uuid_bytes);
            json_ok(hint)
        })
    }

    #[derive(Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct EncodeInviteRequest {
        session_id_b64: String,
        group_id: String,
        inviter_device_id: String,
        inviter_sign_pub_b64: String,
        inviter_sign_secret_b64: String,
        inviter_name: String,
        endpoints: Vec<String>,
        relay_hint: Option<String>,
        join_mode: JoinMode,
        expires_at_ms: u64,
        ephemeral_join_token_b64: Option<String>,
    }

    /// Encode and Ed25519-sign a `npp4://v4/...` invite URI.
    ///
    /// # Safety
    /// `req_json` must be null or a valid NUL-terminated UTF-8 C string.
    #[no_mangle]
    pub unsafe extern "C" fn nemessix_core_sync_encode_invite(
        req_json: *const c_char,
    ) -> *mut c_char {
        ffi_guard(|| {
            let raw = match read_bounded_c_str(req_json) {
                Ok(s) => s,
                Err(e) => return json_err(e),
            };
            let mut req: EncodeInviteRequest = match serde_json::from_str(&raw) {
                Ok(r) => r,
                Err(e) => return json_err(format!("invalid encodeInvite request JSON: {e}")),
            };
            let session_id = match decode_b64_fixed::<16>(&req.session_id_b64, "sessionId") {
                Ok(v) => v,
                Err(e) => return json_err(e),
            };
            let inviter_sign_pub =
                match decode_b64_fixed::<32>(&req.inviter_sign_pub_b64, "inviterSignPub") {
                    Ok(v) => v,
                    Err(e) => return json_err(e),
                };
            let inviter_sign_secret = match decode_b64_fixed::<32>(
                &req.inviter_sign_secret_b64,
                "inviterSignSecret",
            ) {
                Ok(v) => Zeroizing::new(v),
                Err(e) => {
                    req.inviter_sign_secret_b64.zeroize();
                    return json_err(e);
                }
            };
            req.inviter_sign_secret_b64.zeroize();

            let ephemeral_join_token = match req.ephemeral_join_token_b64.take() {
                Some(mut tok_b64) => {
                    let tok = match decode_b64_fixed::<16>(&tok_b64, "ephemeralJoinToken") {
                        Ok(v) => v,
                        Err(e) => {
                            tok_b64.zeroize();
                            return json_err(e);
                        }
                    };
                    tok_b64.zeroize();
                    Some(tok)
                }
                None => None,
            };
            let token_commitment = ephemeral_join_token
                .as_ref()
                .map(|tok| compute_token_commitment(&session_id, tok));

            let invite = SignedInvite {
                version: 4,
                session_id,
                group_id: req.group_id,
                inviter_device_id: req.inviter_device_id,
                inviter_sign_pub,
                inviter_name: req.inviter_name,
                endpoints: req.endpoints,
                relay_hint: req.relay_hint,
                join_mode: req.join_mode,
                token_commitment,
                expires_at_ms: req.expires_at_ms,
                inviter_signature: Vec::new(),
                ephemeral_join_token,
            };
            match encode_signed_invite(&invite, &inviter_sign_secret) {
                Ok(uri) => json_ok(uri),
                Err(e) => json_err(e.to_string()),
            }
        })
    }

    #[derive(Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct DecodeInviteRequest {
        uri: String,
        now_ms: u64,
    }

    #[derive(Serialize)]
    #[serde(rename_all = "camelCase")]
    struct DecodedInviteResponse {
        version: u32,
        session_id_b64: String,
        group_id: String,
        inviter_device_id: String,
        inviter_sign_pub_b64: String,
        inviter_name: String,
        endpoints: Vec<String>,
        relay_hint: Option<String>,
        join_mode: JoinMode,
        expires_at_ms: u64,
        has_ephemeral_token: bool,
    }

    /// Decode and verify a `npp4://v4/...` invite URI before dialing any endpoint.
    ///
    /// # Safety
    /// `req_json` must be null or a valid NUL-terminated UTF-8 C string.
    #[no_mangle]
    pub unsafe extern "C" fn nemessix_core_sync_decode_verify_invite(
        req_json: *const c_char,
    ) -> *mut c_char {
        ffi_guard(|| {
            let raw = match read_bounded_c_str(req_json) {
                Ok(s) => s,
                Err(e) => return json_err(e),
            };
            let req: DecodeInviteRequest = match serde_json::from_str(&raw) {
                Ok(r) => r,
                Err(e) => return json_err(format!("invalid decodeInvite request JSON: {e}")),
            };
            match decode_and_verify_invite(&req.uri, req.now_ms) {
                Ok(inv) => {
                    let b64 = base64::engine::general_purpose::STANDARD;
                    json_ok(DecodedInviteResponse {
                        version: inv.version,
                        session_id_b64: b64.encode(inv.session_id),
                        group_id: inv.group_id,
                        inviter_device_id: inv.inviter_device_id,
                        inviter_sign_pub_b64: b64.encode(inv.inviter_sign_pub),
                        inviter_name: inv.inviter_name,
                        endpoints: inv.endpoints,
                        relay_hint: inv.relay_hint,
                        join_mode: inv.join_mode,
                        expires_at_ms: inv.expires_at_ms,
                        has_ephemeral_token: inv.ephemeral_join_token.is_some(),
                    })
                }
                Err(e) => json_err(e.to_string()),
            }
        })
    }

    /// Redact all `npp4://v4/...` invite URIs in `text_ptr` for safe logging (Rubric V7).
    ///
    /// # Safety
    /// `text_ptr` must be null or a valid NUL-terminated UTF-8 C string.
    #[no_mangle]
    pub unsafe extern "C" fn nemessix_core_sync_redact_invite_uris(
        text_ptr: *const c_char,
    ) -> *mut c_char {
        ffi_guard(|| {
            let text = match read_bounded_c_str(text_ptr) {
                Ok(s) => s,
                Err(e) => return json_err(e),
            };
            json_ok(redact_invite_uris(&text))
        })
    }

    #[derive(Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct CompileRosterRequest {
        events: Vec<RosterEvent>,
        #[serde(default)]
        loser_proofs: HashMap<String, Vec<RosterEvent>>,
        #[serde(default)]
        trusted_anchor_admins: Option<Vec<TrustedAnchorAdmin>>,
    }

    /// Deterministically compile and verify a `SignedGroupRoster` DAG from JSON events.
    ///
    /// # Safety
    /// `req_json` must be null or a valid NUL-terminated UTF-8 C string.
    #[no_mangle]
    pub unsafe extern "C" fn nemessix_core_sync_compile_roster(
        req_json: *const c_char,
    ) -> *mut c_char {
        ffi_guard(|| {
            let raw = match read_bounded_c_str(req_json) {
                Ok(s) => s,
                Err(e) => return json_err(e),
            };
            let req: CompileRosterRequest = match serde_json::from_str(&raw) {
                Ok(r) => r,
                Err(e) => return json_err(format!("invalid compileRoster request JSON: {e}")),
            };
            match compile_roster_with_context(
                &req.events,
                &req.loser_proofs,
                req.trusted_anchor_admins.as_deref(),
            ) {
                Ok(compiled) => json_ok(compiled),
                Err(e) => json_err(e.to_string()),
            }
        })
    }

    #[derive(Serialize)]
    #[serde(rename_all = "camelCase")]
    struct ClassifyRouteResponse {
        tier: String,
        priority_weight: u8,
        connect_timeout_ms: u64,
        probe_timeout_ms: u64,
        stagger_delay_ms: Option<u64>,
        excluded: bool,
    }

    /// Classify a local route candidate into `RouteTier` (`Tier1A`/`Tier1B`/`Tier2`/`Tier3`/`Excluded`).
    ///
    /// # Safety
    /// `req_json` must be null or a valid NUL-terminated UTF-8 C string.
    #[no_mangle]
    pub unsafe extern "C" fn nemessix_core_sync_classify_local_route(
        req_json: *const c_char,
    ) -> *mut c_char {
        ffi_guard(|| {
            let raw = match read_bounded_c_str(req_json) {
                Ok(s) => s,
                Err(e) => return json_err(e),
            };
            let candidate: LocalRouteCandidate = match serde_json::from_str(&raw) {
                Ok(r) => r,
                Err(e) => return json_err(format!("invalid route candidate JSON: {e}")),
            };
            let tier = classify_local_candidate(&candidate);
            json_ok(ClassifyRouteResponse {
                tier: format!("{tier:?}"),
                priority_weight: tier.priority_weight(),
                connect_timeout_ms: tier.connect_timeout_ms(),
                probe_timeout_ms: tier.probe_timeout_ms(),
                stagger_delay_ms: (!tier.is_excluded()).then(|| tier.stagger_delay_ms()),
                excluded: tier.is_excluded(),
            })
        })
    }

    #[derive(Deserialize)]
    #[serde(rename_all = "camelCase")]
    struct AdvanceWatermarkRequest {
        group_id: String,
        origin_device_id: String,
        #[serde(default)]
        high_seq: u64,
        #[serde(default)]
        seen_bitmap_b64: Option<String>,
        origin_seq: u64,
    }

    #[derive(Serialize)]
    #[serde(rename_all = "camelCase")]
    struct AdvanceWatermarkResponse {
        verdict: String,
        high_seq: u64,
        seen_bitmap_b64: String,
    }

    /// Evaluate and advance a `(groupId, originDeviceId)` 256-bit sliding `OriginWatermark`.
    ///
    /// # Safety
    /// `req_json` must be null or a valid NUL-terminated UTF-8 C string.
    #[no_mangle]
    pub unsafe extern "C" fn nemessix_core_sync_advance_watermark(
        req_json: *const c_char,
    ) -> *mut c_char {
        ffi_guard(|| {
            let raw = match read_bounded_c_str(req_json) {
                Ok(s) => s,
                Err(e) => return json_err(e),
            };
            let req: AdvanceWatermarkRequest = match serde_json::from_str(&raw) {
                Ok(r) => r,
                Err(e) => return json_err(format!("invalid watermark request JSON: {e}")),
            };
            let mut store = OriginWatermarkStore::new();
            if req.high_seq > 0 {
                let bytes = match req.seen_bitmap_b64.as_deref() {
                    Some(b64) if !b64.is_empty() => {
                        match decode_b64_fixed::<32>(b64, "seenBitmap") {
                            Ok(arr) => arr,
                            Err(e) => return json_err(e),
                        }
                    }
                    _ => [0u8; 32],
                };
                store.restore(
                    &req.group_id,
                    &req.origin_device_id,
                    OriginWatermark::from_high_seq_and_be_bytes(req.high_seq, bytes),
                );
            }
            let verdict =
                store.check_and_advance(&req.group_id, &req.origin_device_id, req.origin_seq);
            let wm = store
                .get(&req.group_id, &req.origin_device_id)
                .copied()
                .unwrap_or_default();
            json_ok(AdvanceWatermarkResponse {
                verdict: format!("{verdict:?}"),
                high_seq: wm.high_seq,
                seen_bitmap_b64: base64::engine::general_purpose::STANDARD
                    .encode(wm.bitmap_to_be_bytes()),
            })
        })
    }
} // mod sync_core_exports

#[cfg(feature = "sync-core")]
pub use sync_core_exports::*;

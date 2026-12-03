//! Panic-safe C-ABI surface for JVM (JNA), Swift, Kotlin/Native, and C consumers.
//!
//! Every exported function catches Rust panics at the FFI boundary and returns an allocated
//! UTF-8 C string (JSON envelope `{ "ok": ..., "error": ... }`) that callers release via
//! `nemessix_core_free_string`.

use base64::Engine as _;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::panic::catch_unwind;

use crate::bigbang::{
    build_search_tokens, rejoin_tokens, tokenize_big_bang, BigBangToken, RejoinMode, TokenizeOptions,
};
use crate::composite::im_xml::{emit_im_richedit_xml, parse_im_richedit_bytes, ImRichDocument};
use crate::composite::paste_profile::{plan_paste, PastePlanRequest};
use crate::composite::{
    project_flat_rtfd, project_html_inline, project_markdown, project_plain_text,
    project_rtf_with_pict, CompositeDocument,
};
use crate::extract::flat_rtfd::parse_flat_rtfd;
use crate::extract::html_assets::{extract_html_assets, rewrite_html_for_web_inline};
use crate::extract::rtf_pict::extract_rtf_pictures;
use crate::CORE_VERSION;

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

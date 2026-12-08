//! Black-box coverage for the Wave 1A SyncGroup C ABI.

#![cfg(feature = "sync-core")]

use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use nemessix_core::crypto::identity::DeviceIdentity;
use nemessix_core::ffi::*;
use serde_json::{json, Value};
use std::ffi::{CStr, CString};

fn call(f: unsafe extern "C" fn(*const std::os::raw::c_char) -> *mut std::os::raw::c_char, v: Value) -> Value {
    let input = CString::new(v.to_string()).unwrap();
    let ptr = unsafe { f(input.as_ptr()) };
    assert!(!ptr.is_null());
    let out = unsafe { CStr::from_ptr(ptr) }.to_str().unwrap().to_owned();
    unsafe { nemessix_core_free_string(ptr) };
    serde_json::from_str(&out).unwrap()
}

fn b64(bytes: &[u8]) -> String { B64.encode(bytes) }

fn close(handle: u64) -> Value {
    let ptr = unsafe { nemessix_core_sync_handle_close(handle) };
    let out = unsafe { CStr::from_ptr(ptr) }.to_str().unwrap().to_owned();
    unsafe { nemessix_core_free_string(ptr) };
    serde_json::from_str(&out).unwrap()
}

#[test]
fn identity_hash_and_signature_exports_use_json_envelopes() {
    let gid_ptr = unsafe { nemessix_core_sync_generate_group_id() };
    let gid = unsafe { CStr::from_ptr(gid_ptr) }.to_str().unwrap().to_owned();
    unsafe { nemessix_core_free_string(gid_ptr) };
    assert!(gid.contains(r#""ok":true"#));
    assert!(gid.contains("npg_"));

    let identity = DeviceIdentity::from_seeds([7; 32], [9; 32]);
    let message = b"The quick brown fox jumps over the lazy dog";
    let signed = call(nemessix_core_sync_ed25519_sign, json!({
        "signSecretB64": b64(identity.sign_secret()), "messageB64": b64(message)
    }));
    assert_eq!(signed["ok"], true);
    let sig = signed["data"]["signatureB64"].as_str().unwrap();
    let verified = call(nemessix_core_sync_ed25519_verify, json!({
        "signPubB64": b64(identity.sign_public()), "messageB64": b64(message), "signatureB64": sig
    }));
    assert_eq!(verified["data"]["valid"], true);

    let hash_ptr = unsafe { nemessix_core_sync_sha256_bytes(message.as_ptr(), message.len() as u64) };
    let hash = unsafe { CStr::from_ptr(hash_ptr) }.to_str().unwrap().to_owned();
    assert!(hash.contains("d7a8fbb3"));
    unsafe { nemessix_core_free_string(hash_ptr) };
}

#[test]
fn token_machine_preserves_domain_errors_inside_success_envelope() {
    let created = call(nemessix_core_sync_token_machine_create, json!({
        "mode": "ONE_TIME_TOKEN_CONFIRM", "createdAtMs": 1000, "ttlMs": 1000, "approvalTimeoutMs": 100
    }));
    assert_eq!(created["ok"], true);
    let handle = created["data"]["handle"].as_u64().unwrap();
    let first = call(nemessix_core_sync_token_machine_op, json!({
        "handle": handle, "op": "beginApproval", "nowMs": 1010, "claimantId": "claimant"
    }));
    assert_eq!(first["data"]["state"], "PENDING_APPROVAL");
    let busy = call(nemessix_core_sync_token_machine_op, json!({
        "handle": handle, "op": "beginApproval", "nowMs": 1020, "claimantId": "other"
    }));
    assert_eq!(busy["ok"], true);
    assert_eq!(busy["data"]["allowed"], false);
    assert_eq!(busy["data"]["httpStatus"], 429);
    assert_eq!(busy["data"]["errorCode"], "PAIRING_APPROVAL_BUSY");
    assert_eq!(close(handle)["data"]["closed"], true);
}

#[test]
fn close_is_idempotent_and_arbiter_reports_stale_generation() {
    let a = call(nemessix_core_sync_channel_arbiter_create, json!({
        "localDeviceId":"npd_a", "localClass":"Desktop", "peerDeviceId":"npd_b", "peerClass":"Mobile"
    }));
    let handle = a["data"]["handle"].as_u64().unwrap();
    let stale = call(nemessix_core_sync_channel_arbiter_op, json!({
        "handle": handle, "op":"validateIncoming", "generation": 99,
        "incomingKind":"Data", "nowMs": 10
    }));
    assert_eq!(stale["ok"], false);
    assert!(stale["error"].as_str().unwrap().contains("L1_STALE_CHANNEL_GEN"));
    assert_eq!(close(handle)["data"]["closed"], true);
    assert_eq!(close(handle)["data"]["closed"], false);
}

//! RFC-004 v2.1 SyncGroup FFI additions.
//!
//! This module deliberately keeps protocol state behind opaque, bounded handles.  Secrets are
//! decoded into short-lived `Zeroizing` buffers and are never returned by the FFI surface.

#![allow(clippy::missing_safety_doc)]

use super::{ffi_guard, json_err, json_ok, read_bounded_c_bytes};
use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use rand_core::{OsRng, RngCore};
use serde::{de::{DeserializeOwned, Deserializer}, Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::collections::{BTreeMap, HashMap};
use std::ffi::c_char;
use std::sync::{Arc, Mutex, OnceLock};
use zeroize::Zeroizing;

use crate::crypto::aead::{
    compute_http_req_mac, compute_http_resp_mac, open_http_stream_blocks, open_manifest_chunk,
    seal_http_stream_blocks, seal_manifest_chunk, unwrap_cek, unwrap_gsk_for_recipient,
    verify_and_open_http_response, verify_http_req_mac, wrap_cek, wrap_gsk_for_recipient,
    AeadError, HttpBlockContext, HttpReplayWindow, HttpRequestMeta, HttpResponseEnvelope,
    WrappedCek, WrappedGskEntry, WsStreamCipher, HTTP_DIR_REQUEST, HTTP_DIR_RESPONSE,
    MAX_HTTP_STREAM_BLOCK_PLAINTEXT,
};
use crate::crypto::identity::{
    ed25519_sign, ed25519_verify_strict, generate_group_hint_key, generate_group_id,
    verify_device_id, DeviceIdentity,
};
use crate::crypto::noise_xx::{
    L1HandshakeInitiator, L1HandshakeResponder, L1SessionKeys, PeerRosterKey,
};
use crate::crypto::spake2::{
    decode_and_verify_invite, EphemeralTokenStateMachine, HelloAckPayload, JoinIntent, JoinMode,
    LivePairingSessionContext, MemberRole, Spake2Acceptor, Spake2Initiator, Spake2SessionKeys,
    TokenState,
};
use crate::group::roster::{
    build_and_sign_event, canonical_group_merge_preimage, choose_merge_winner,
    compute_roster_proof_hash, select_rotation_leader_schedule, KeyRotationSpec, MemberSnapshot,
    MergeWinnerSelection, RosterEvent, RosterOp,
};
use crate::net::routing::{
    ChannelGenerationArbiter, DeviceClass, IncomingFrameKind, RouteTier,
};
use crate::sync::dedup::{validate_hop_path, ContentManifest, HopVerdict};

const MAX_SYNC_FFI_JSON_BYTES: usize = 128 * 1024 * 1024;
const MAX_SYNC_FFI_BYTES: u64 = 128 * 1024 * 1024;
const MAX_HANDLES: usize = 4096;

fn req(ptr: *const c_char) -> Result<Zeroizing<String>, String> {
    let bytes = unsafe { read_bounded_c_bytes(ptr, MAX_SYNC_FFI_JSON_BYTES)? };
    let s = std::str::from_utf8(bytes).map_err(|e| format!("invalid UTF-8 input: {e}"))?;
    Ok(Zeroizing::new(s.to_owned()))
}

fn parse<T: DeserializeOwned>(ptr: *const c_char, name: &str) -> Result<T, String> {
    let raw = req(ptr)?;
    serde_json::from_str(&raw).map_err(|e| format!("invalid {name} request JSON: {e}"))
}

fn deserialize_zeroizing_string<'de, D>(deserializer: D) -> Result<Zeroizing<String>, D::Error>
where
    D: Deserializer<'de>,
{
    String::deserialize(deserializer).map(Zeroizing::new)
}

fn deserialize_optional_zeroizing_string<'de, D>(
    deserializer: D,
) -> Result<Option<Zeroizing<String>>, D::Error>
where
    D: Deserializer<'de>,
{
    Option::<String>::deserialize(deserializer).map(|value| value.map(Zeroizing::new))
}

fn b64(s: &str, field: &str) -> Result<Vec<u8>, String> {
    B64.decode(s.trim()).map_err(|e| format!("invalid base64 {field}: {e}"))
}

fn fixed<const N: usize>(s: &str, field: &str) -> Result<[u8; N], String> {
    let v = b64(s, field)?;
    v.try_into()
        .map_err(|v: Vec<u8>| format!("{field} must be exactly {N} bytes, got {}", v.len()))
}

fn zero_secret<const N: usize>(s: &str, field: &str) -> Result<Zeroizing<[u8; N]>, String> {
    Ok(Zeroizing::new(fixed(s, field)?))
}

enum SyncHandleEntry {
    SpakeInitiator(SpakeInitiatorHandle),
    SpakeAcceptor(SpakeAcceptorHandle),
    Token(EphemeralTokenStateMachine),
    L1Initiator(L1HandshakeInitiator),
    L1Responder(L1HandshakeResponder),
    L1Session(L1Session),
    Arbiter(ChannelGenerationArbiter),
}

#[allow(dead_code)]
struct SpakeInitiatorHandle {
    state: Option<Spake2Initiator>,
    keys: Option<Spake2SessionKeys>,
    session_id: [u8; 16],
    a_device_id: String,
    b_device_id: String,
    p_a: Vec<u8>,
    nonce_a: Option<[u8; 16]>,
    nonce_b: [u8; 16],
}

#[allow(dead_code)]
struct SpakeAcceptorHandle {
    keys: Spake2SessionKeys,
    session_id: [u8; 16],
    a_device_id: String,
    a_group_id: String,
    b_device_id: String,
    b_sign_pub: [u8; 32],
    b_kx_pub: [u8; 32],
    nonce_a: [u8; 16],
    nonce_b: [u8; 16],
    roster_head_hashes: Vec<String>,
    expires_at_ms: u64,
}

struct L1Session {
    keys: L1SessionKeys,
    ws: WsStreamCipher,
    replay: HttpReplayWindow,
    next_http_req_seq: u64,
}

type HandleSlot = Arc<Mutex<Option<SyncHandleEntry>>>;

static HANDLES: OnceLock<Mutex<HashMap<u64, HandleSlot>>> = OnceLock::new();
static NEXT_HANDLE: OnceLock<Mutex<u64>> = OnceLock::new();

fn handles() -> &'static Mutex<HashMap<u64, HandleSlot>> {
    HANDLES.get_or_init(|| Mutex::new(HashMap::new()))
}

fn next_handle() -> &'static Mutex<u64> {
    NEXT_HANDLE.get_or_init(|| Mutex::new(1))
}

fn insert_handle(entry: SyncHandleEntry) -> Result<u64, String> {
    let mut map = handles().lock().map_err(|_| "handle registry poisoned".to_string())?;
    if map.len() >= MAX_HANDLES {
        return Err("sync handle registry capacity exhausted".into());
    }
    let mut next = next_handle().lock().map_err(|_| "handle counter poisoned".to_string())?;
    let id = *next;
    *next = next.checked_add(1).ok_or_else(|| "sync handle id exhausted".to_string())?;
    map.insert(id, Arc::new(Mutex::new(Some(entry))));
    Ok(id)
}

fn lookup_handle(id: u64) -> Result<Option<HandleSlot>, String> {
    Ok(handles()
        .lock()
        .map_err(|_| "handle registry poisoned".to_string())?
        .get(&id)
        .cloned())
}

fn take_handle(id: u64) -> Result<Option<SyncHandleEntry>, String> {
    let slot = handles()
        .lock()
        .map_err(|_| "handle registry poisoned".to_string())?
        .remove(&id);
    match slot {
        Some(slot) => Ok(slot
            .lock()
            .map_err(|_| "handle slot poisoned".to_string())?
            .take()),
        None => Ok(None),
    }
}

fn with_handle<F>(id: u64, f: F) -> Result<Value, String>
where
    F: FnOnce(&mut SyncHandleEntry) -> Result<Value, String>,
{
    let slot = lookup_handle(id)?.ok_or_else(|| "unknown sync handle".to_string())?;
    let mut entry = slot.lock().map_err(|_| "handle slot poisoned".to_string())?;
    let entry = entry.as_mut().ok_or_else(|| "unknown sync handle".to_string())?;
    f(entry)
}

#[doc(hidden)]
pub fn sync_live_handle_count() -> usize {
    handles().lock().map(|map| map.len()).unwrap_or(usize::MAX)
}

fn err<E: std::fmt::Display>(e: E) -> *mut c_char { json_err(e.to_string()) }

fn out_b64(v: &[u8]) -> String { B64.encode(v) }

fn random16() -> [u8; 16] {
    let mut v = [0u8; 16];
    OsRng.fill_bytes(&mut v);
    v
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct HandleResponse { handle: u64 }

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_handle_close(handle: u64) -> *mut c_char {
    ffi_guard(|| match take_handle(handle) {
        Ok(v) => json_ok(serde_json::json!({"closed": v.is_some()})),
        Err(e) => json_err(e),
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_generate_group_id() -> *mut c_char {
    ffi_guard(|| json_ok(generate_group_id()))
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_generate_group_hint_key() -> *mut c_char {
    ffi_guard(|| {
        let key = generate_group_hint_key();
        json_ok(out_b64(&*key))
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SignRequest {
    #[serde(deserialize_with = "deserialize_zeroizing_string")]
    sign_secret_b64: Zeroizing<String>,
    message_b64: String,
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_ed25519_sign(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: SignRequest = match parse(req_json, "ed25519 sign") { Ok(v) => v, Err(e) => return json_err(e) };
        let secret = match zero_secret::<32>(&r.sign_secret_b64, "signSecretB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let msg = match b64(&r.message_b64, "messageB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let sig = ed25519_sign(&secret, &msg);
        json_ok(serde_json::json!({"signatureB64": out_b64(&sig)}))
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct VerifyRequest { sign_pub_b64: String, message_b64: String, signature_b64: String }

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_ed25519_verify(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: VerifyRequest = match parse(req_json, "ed25519 verify") { Ok(v) => v, Err(e) => return json_err(e) };
        let pk = match fixed::<32>(&r.sign_pub_b64, "signPubB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let msg = match b64(&r.message_b64, "messageB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let sig = match fixed::<64>(&r.signature_b64, "signatureB64") { Ok(v) => v, Err(e) => return json_err(e) };
        json_ok(serde_json::json!({"valid": ed25519_verify_strict(&pk, &msg, &sig).is_ok()}))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_sha256_bytes(ptr: *const u8, len: u64) -> *mut c_char {
    ffi_guard(|| {
        if len > MAX_SYNC_FFI_BYTES { return json_err("byte buffer exceeds safety cap"); }
        if len > 0 && ptr.is_null() { return json_err("null byte buffer pointer"); }
        let bytes: &[u8] = if len == 0 { &[] } else { unsafe { std::slice::from_raw_parts(ptr, len as usize) } };
        json_ok(hex::encode(Sha256::digest(bytes)))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_canonical_image_sha256(
    width: u32, height: u32, rgba_ptr: *const u8, rgba_len: u64,
) -> *mut c_char {
    ffi_guard(|| {
        let expected = (width as u64).checked_mul(height as u64).and_then(|v| v.checked_mul(4));
        if expected != Some(rgba_len) { return json_err("rgba_len must equal width * height * 4"); }
        if rgba_len > MAX_SYNC_FFI_BYTES { return json_err("RGBA buffer exceeds safety cap"); }
        if rgba_len > 0 && rgba_ptr.is_null() { return json_err("null RGBA buffer pointer"); }
        let rgba: &[u8] = if rgba_len == 0 { &[] } else { unsafe { std::slice::from_raw_parts(rgba_ptr, rgba_len as usize) } };
        let mut h = Sha256::new(); h.update(width.to_be_bytes()); h.update(height.to_be_bytes()); h.update(rgba);
        json_ok(hex::encode(h.finalize()))
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SpakeStartRequest {
    session_id_b64: String, a_device_id: String, b_device_id: String,
    #[serde(default, deserialize_with = "deserialize_optional_zeroizing_string")]
    pin: Option<Zeroizing<String>>,
    #[serde(default, deserialize_with = "deserialize_optional_zeroizing_string")]
    invite_uri: Option<Zeroizing<String>>,
    now_ms: Option<u64>,
}

fn spake_secret(
    pin: Option<Zeroizing<String>>,
    invite: Option<Zeroizing<String>>,
    now: u64,
) -> Result<Zeroizing<Vec<u8>>, String> {
    if let Some(uri) = invite {
        let inv = decode_and_verify_invite(&uri, now).map_err(|e| e.to_string())?;
        let token = inv.ephemeral_join_token.ok_or_else(|| "invite has no ephemeral join token".to_string())?;
        return Ok(Zeroizing::new(token.to_vec()));
    }
    pin.map(|p| Zeroizing::new(p.as_bytes().to_vec())).ok_or_else(|| "pin or inviteUri is required".into())
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_spake2_initiator_start(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: SpakeStartRequest = match parse(req_json, "SPAKE2 initiator start") { Ok(v) => v, Err(e) => return json_err(e) };
        let sid = match fixed::<16>(&r.session_id_b64, "sessionIdB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let secret = match spake_secret(r.pin, r.invite_uri, r.now_ms.unwrap_or(0)) { Ok(v) => v, Err(e) => return json_err(e) };
        let state = match Spake2Initiator::new(&secret, sid, r.b_device_id.clone(), r.a_device_id.clone()) { Ok(v) => v, Err(e) => return err(e) };
        let p_a = state.public_share().to_vec(); let nonce_b = random16();
        let id = match insert_handle(SyncHandleEntry::SpakeInitiator(SpakeInitiatorHandle { state: Some(state), keys: None, session_id: sid, a_device_id: r.a_device_id, b_device_id: r.b_device_id, p_a: p_a.clone(), nonce_a: None, nonce_b })) { Ok(v) => v, Err(e) => return json_err(e) };
        json_ok(serde_json::json!({"handle": id, "pAB64": out_b64(&p_a), "nonceBB64": out_b64(&nonce_b)}))
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SpakeAcceptorStartRequest {
    session_id_b64: String, a_device_id: String, b_device_id: String, p_a_b64: String,
    #[serde(default, deserialize_with = "deserialize_optional_zeroizing_string")]
    pin: Option<Zeroizing<String>>,
    #[serde(default, deserialize_with = "deserialize_optional_zeroizing_string")]
    ephemeral_join_token_b64: Option<Zeroizing<String>>,
    #[serde(deserialize_with = "deserialize_zeroizing_string")]
    a_sign_secret_b64: Zeroizing<String>,
    a_kx_pub_b64: String, a_group_id: String, nonce_b_b64: String, b_sign_pub_b64: String,
    b_kx_pub_b64: String, a_roster_head_hashes: Vec<String>, expires_at_ms: u64,
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_spake2_acceptor_start(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: SpakeAcceptorStartRequest = match parse(req_json, "SPAKE2 acceptor start") { Ok(v) => v, Err(e) => return json_err(e) };
        let sid = match fixed::<16>(&r.session_id_b64, "sessionIdB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let p_a = match b64(&r.p_a_b64, "pAB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let nonce_b = match fixed::<16>(&r.nonce_b_b64, "nonceBB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let a_kx = match fixed::<32>(&r.a_kx_pub_b64, "aKxPubB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let b_sign = match fixed::<32>(&r.b_sign_pub_b64, "bSignPubB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let b_kx = match fixed::<32>(&r.b_kx_pub_b64, "bKxPubB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let secret = if let Some(t) = r.ephemeral_join_token_b64 { match b64(&t, "ephemeralJoinTokenB64") { Ok(v) => Zeroizing::new(v), Err(e) => return json_err(e) } } else if let Some(pin) = r.pin { Zeroizing::new(pin.as_bytes().to_vec()) } else { return json_err("pin or ephemeralJoinTokenB64 is required") };
        let sk = match zero_secret::<32>(&r.a_sign_secret_b64, "aSignSecretB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let acc = match Spake2Acceptor::new(&secret, sid, r.b_device_id.clone(), r.a_device_id.clone()) { Ok(v) => v, Err(e) => return err(e) };
        let p_b = acc.public_share().to_vec(); let nonce_a = random16();
        let payload = HelloAckPayload { session_id: sid, a_device_id: r.a_device_id.clone(), a_group_id: r.a_group_id.clone(), a_kx_pub: a_kx, p_b: p_b.clone(), nonce_a, nonce_b, b_device_id: r.b_device_id.clone(), b_sign_pub: b_sign, b_kx_pub: b_kx, p_a: p_a.clone(), a_roster_head_hashes: r.a_roster_head_hashes.clone(), expires_at_ms: r.expires_at_ms };
        let sig = payload.sign(&sk);
        let keys = match acc.finish(&p_a) { Ok(v) => v, Err(e) => return err(e) };
        let id = match insert_handle(SyncHandleEntry::SpakeAcceptor(SpakeAcceptorHandle { keys, session_id: sid, a_device_id: r.a_device_id, a_group_id: r.a_group_id, b_device_id: r.b_device_id, b_sign_pub: b_sign, b_kx_pub: b_kx, nonce_a, nonce_b, roster_head_hashes: r.a_roster_head_hashes, expires_at_ms: r.expires_at_ms })) { Ok(v) => v, Err(e) => return json_err(e) };
        json_ok(serde_json::json!({"handle": id, "pBB64": out_b64(&p_b), "nonceAB64": out_b64(&nonce_a), "aSigB64": out_b64(&sig), "expiresAtMs": r.expires_at_ms}))
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SpakeInitiatorVerifyRequest {
    handle: u64, p_b_b64: String, nonce_a_b64: String, a_device_id: String, a_sign_pub_b64: String,
    a_kx_pub_b64: String, a_group_id: String, a_roster_head_hashes: Vec<String>, expires_at_ms: u64,
    a_sig_b64: String, b_sign_pub_b64: String,
    #[serde(deserialize_with = "deserialize_zeroizing_string")]
    b_sign_secret_b64: Zeroizing<String>,
    b_kx_pub_b64: String,
    requested_role: MemberRole, display_name: String, platform: String, device_context_plaintext_b64: String,
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_spake2_initiator_verify(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: SpakeInitiatorVerifyRequest = match parse(req_json, "SPAKE2 initiator verify") { Ok(v) => v, Err(e) => return json_err(e) };
        // Decode and validate every request field before taking any mutable
        // protocol state.  Malformed attacker input therefore cannot consume
        // or accidentally resurrect a handle.
        let pb = match b64(&r.p_b_b64, "pBB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let na = match fixed::<16>(&r.nonce_a_b64, "nonceAB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let aspk = match fixed::<32>(&r.a_sign_pub_b64, "aSignPubB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let akx = match fixed::<32>(&r.a_kx_pub_b64, "aKxPubB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let bsig = match fixed::<32>(&r.b_sign_pub_b64, "bSignPubB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let bkx = match fixed::<32>(&r.b_kx_pub_b64, "bKxPubB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let sig = match b64(&r.a_sig_b64, "aSigB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let target_secret = match zero_secret::<32>(&r.b_sign_secret_b64, "bSignSecretB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let ctx = match b64(&r.device_context_plaintext_b64, "deviceContextPlaintextB64") { Ok(v) => v, Err(e) => return json_err(e) };
        match with_handle(r.handle, |entry| {
            let h = match entry { SyncHandleEntry::SpakeInitiator(v) => v, _ => return Err("handle is not a SPAKE2 initiator".into()) };
            let payload = HelloAckPayload { session_id: h.session_id, a_device_id: r.a_device_id.clone(), a_group_id: r.a_group_id.clone(), a_kx_pub: akx, p_b: pb.clone(), nonce_a: na, nonce_b: h.nonce_b, b_device_id: h.b_device_id.clone(), b_sign_pub: bsig, b_kx_pub: bkx, p_a: h.p_a.clone(), a_roster_head_hashes: r.a_roster_head_hashes.clone(), expires_at_ms: r.expires_at_ms };
            payload.verify(&aspk, &sig).map_err(|e| e.to_string())?;
            if !verify_device_id(&h.b_device_id, &bsig) { return Err("bDeviceId does not match bSignPubB64".into()); }
            let state = h.state.take().ok_or_else(|| "SPAKE2 initiator already finished".to_string())?;
            let keys = state.finish(&pb).map_err(|e| e.to_string())?;
            let mut intent = JoinIntent { protocol_version: 4, group_id: r.a_group_id.clone(), inviter_device_id: r.a_device_id.clone(), inviter_sign_pub: aspk, target_device_id: h.b_device_id.clone(), target_sign_pub: bsig, target_kx_pub: bkx, requested_role: r.requested_role, session_id: h.session_id, nonce_a: na, nonce_b: h.nonce_b, spake_transcript_hash: *keys.spake_transcript_hash(), roster_head_hashes: r.a_roster_head_hashes.clone(), expires_at_ms: r.expires_at_ms, display_name: r.display_name.clone(), platform: r.platform.clone(), member_acceptance_sig: Vec::new() };
            intent.sign(&target_secret).map_err(|e| e.to_string())?;
            let ctxt = keys.encrypt_device_context(&h.session_id, &ctx).map_err(|e| e.to_string())?;
            let confirm = keys.confirm_b().to_vec();
            let th = *keys.spake_transcript_hash();
            h.keys = Some(keys);
            h.nonce_a = Some(na);
            Ok(serde_json::json!({"confirmBB64": out_b64(&confirm), "joinIntent": intent, "deviceContextCiphertextB64": out_b64(&ctxt), "spakeTranscriptHashB64": out_b64(&th)}))
        }) {
            Ok(v) => json_ok(v),
            Err(e) => json_err(e),
        }
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct SpakeAcceptorVerifyRequest {
    handle: u64, confirm_b_b64: String, join_intent: JoinIntent, device_context_ciphertext_b64: String,
    expected_group_id: String, expected_inviter_device_id: String, expected_inviter_sign_pub_b64: String, now_ms: u64,
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_spake2_acceptor_verify(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: SpakeAcceptorVerifyRequest = match parse(req_json, "SPAKE2 acceptor verify") { Ok(v) => v, Err(e) => return json_err(e) };
        let confirm = match b64(&r.confirm_b_b64, "confirmBB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let inv = match fixed::<32>(&r.expected_inviter_sign_pub_b64, "expectedInviterSignPubB64") { Ok(v) => v, Err(e) => return json_err(e) };
        let ct = match b64(&r.device_context_ciphertext_b64, "deviceContextCiphertextB64") { Ok(v) => v, Err(e) => return json_err(e) };
        match with_handle(r.handle, |entry| {
            let h = match entry { SyncHandleEntry::SpakeAcceptor(v) => v, _ => return Err("handle is not a SPAKE2 acceptor".into()) };
            h.keys.verify_confirm_b(&confirm).map_err(|e| e.to_string())?;
            let ctx = LivePairingSessionContext { expected_group_id: &r.expected_group_id, expected_inviter_device_id: &r.expected_inviter_device_id, expected_inviter_sign_pub: &inv, expected_session_id: &h.session_id, expected_nonce_a: &h.nonce_a, expected_nonce_b: &h.nonce_b, expected_spake_transcript_hash: h.keys.spake_transcript_hash(), now_ms: r.now_ms };
            r.join_intent.verify_against_session(&ctx).map_err(|e| e.to_string())?;
            let pt = h.keys.decrypt_device_context(&h.session_id, &ct).map_err(|e| e.to_string())?;
            let th = *h.keys.spake_transcript_hash();
            Ok(serde_json::json!({"deviceContextPlaintextB64": out_b64(&pt), "spakeTranscriptHashB64": out_b64(&th)}))
        }) {
            Ok(v) => json_ok(v),
            Err(e) => json_err(e),
        }
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct HandleProvisionRequest {
    handle: u64,
    #[serde(default, deserialize_with = "deserialize_optional_zeroizing_string")]
    provision_plaintext_b64: Option<Zeroizing<String>>,
    #[serde(default, deserialize_with = "deserialize_optional_zeroizing_string")]
    confirm_a_b64: Option<Zeroizing<String>>,
    #[serde(default, deserialize_with = "deserialize_optional_zeroizing_string")]
    provision_ciphertext_b64: Option<Zeroizing<String>>,
    #[serde(default, deserialize_with = "deserialize_optional_zeroizing_string")]
    receipt_mac_b64: Option<Zeroizing<String>>,
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_spake2_acceptor_seal_provision(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: HandleProvisionRequest = match parse(req_json, "SPAKE2 seal provision") { Ok(v) => v, Err(e) => return json_err(e) };
        let pt = match r.provision_plaintext_b64.as_deref() { Some(v) => match b64(v, "provisionPlaintextB64") { Ok(v) => v, Err(e) => return json_err(e) }, None => return json_err("provisionPlaintextB64 is required") };
        match with_handle(r.handle, |entry| {
            let h = match entry { SyncHandleEntry::SpakeAcceptor(v) => v, _ => return Err("handle is not a SPAKE2 acceptor".into()) };
            let ct = h.keys.encrypt_provision_envelope(&h.session_id, &pt).map_err(|e| e.to_string())?;
            Ok(serde_json::json!({"confirmAB64": out_b64(h.keys.confirm_a()), "provisionCiphertextB64": out_b64(&ct)}))
        }) {
            Ok(v) => json_ok(v),
            Err(e) => json_err(e),
        }
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_spake2_initiator_open_provision(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: HandleProvisionRequest = match parse(req_json, "SPAKE2 open provision") { Ok(v) => v, Err(e) => return json_err(e) };
        let ca = match r.confirm_a_b64.as_deref() { Some(v) => match b64(v, "confirmAB64") { Ok(v) => v, Err(e) => return json_err(e) }, None => return json_err("confirmAB64 is required") };
        let ct = match r.provision_ciphertext_b64.as_deref() { Some(v) => match b64(v, "provisionCiphertextB64") { Ok(v) => v, Err(e) => return json_err(e) }, None => return json_err("provisionCiphertextB64 is required") };
        let entry = match take_handle(r.handle) { Ok(Some(v)) => v, Ok(None) => return json_err("unknown sync handle"), Err(e) => return json_err(e) };
        let h = match entry { SyncHandleEntry::SpakeInitiator(v) => v, _ => return json_err("handle is not a SPAKE2 initiator") };
        let keys = match h.keys { Some(v) => v, None => return json_err("SPAKE2 initiator has not verified HelloAck") };
        if let Err(e) = keys.verify_confirm_a(&ca) { return err(e); }
        let pt = match keys.decrypt_provision_envelope(&h.session_id, &ct) { Ok(v) => v, Err(e) => return err(e) };
        json_ok(serde_json::json!({"provisionPlaintextB64": out_b64(&pt), "receiptMacB64": out_b64(keys.receipt_mac())}))
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_spake2_acceptor_verify_ack(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: HandleProvisionRequest = match parse(req_json, "SPAKE2 verify ack") { Ok(v) => v, Err(e) => return json_err(e) };
        let mac = match r.receipt_mac_b64.as_deref() { Some(v) => match b64(v, "receiptMacB64") { Ok(v) => v, Err(e) => return json_err(e) }, None => return json_err("receiptMacB64 is required") };
        let entry = match take_handle(r.handle) { Ok(Some(v)) => v, Ok(None) => return json_err("unknown sync handle"), Err(e) => return json_err(e) };
        let h = match entry { SyncHandleEntry::SpakeAcceptor(v) => v, _ => return json_err("handle is not a SPAKE2 acceptor") };
        match h.keys.verify_receipt_mac(&mac) { Ok(()) => json_ok(serde_json::json!({"verified": true})), Err(e) => err(e) }
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct TokenCreateRequest { mode: JoinMode, created_at_ms: u64, ttl_ms: Option<u64>, approval_timeout_ms: Option<u64> }

fn token_state(s: TokenState) -> Value {
    match s {
        TokenState::Active => serde_json::json!({"state":"ACTIVE"}),
        TokenState::PendingApproval { claimant_id, entered_at_ms, approval_deadline_ms } => serde_json::json!({"state":"PENDING_APPROVAL", "claimantId": claimant_id, "enteredAtMs": entered_at_ms, "approvalDeadlineMs": approval_deadline_ms}),
        TokenState::Consumed { reason } => serde_json::json!({"state":"CONSUMED", "reason": serde_json::to_string(&reason).unwrap_or_default().trim_matches('"')}),
    }
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_token_machine_create(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: TokenCreateRequest = match parse(req_json, "token machine create") { Ok(v) => v, Err(e) => return json_err(e) };
        let sm = match (r.ttl_ms, r.approval_timeout_ms) { (Some(ttl), Some(timeout)) => EphemeralTokenStateMachine::with_config(r.mode, r.created_at_ms, r.created_at_ms.saturating_add(ttl), timeout), (Some(ttl), None) => EphemeralTokenStateMachine::with_config(r.mode, r.created_at_ms, r.created_at_ms.saturating_add(ttl), crate::crypto::spake2::DEFAULT_APPROVAL_TIMEOUT_MS), (None, Some(timeout)) => EphemeralTokenStateMachine::with_config(r.mode, r.created_at_ms, r.created_at_ms.saturating_add(crate::crypto::spake2::DEFAULT_TOKEN_TTL_MS), timeout), _ => EphemeralTokenStateMachine::new(r.mode, r.created_at_ms) };
        let sm = match sm { Ok(v) => v, Err(e) => return err(e) };
        match insert_handle(SyncHandleEntry::Token(sm)) { Ok(id) => json_ok(HandleResponse { handle: id }), Err(e) => json_err(e) }
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct TokenOpRequest { handle: u64, op: String, now_ms: u64, claimant_id: Option<String> }

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_token_machine_op(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: TokenOpRequest = match parse(req_json, "token machine op") { Ok(v) => v, Err(e) => return json_err(e) };
        match with_handle(r.handle, |entry| {
            let sm = match entry {
                SyncHandleEntry::Token(v) => v,
                _ => return Err("handle is not a token machine".into()),
            };
            let result: Result<(), crate::crypto::spake2::TokenError> = match r.op.as_str() {
                "stateAt" => {
                    let mut d = token_state(sm.state_at(r.now_ms));
                    d["ok"] = Value::Bool(true);
                    return Ok(d);
                }
                "beginApproval" => sm.begin_approval(r.claimant_id.clone().unwrap_or_default(), r.now_ms).map(|_| ()),
                "cancelApproval" => sm.cancel_approval(r.claimant_id.as_deref().unwrap_or_default(), r.now_ms),
                "approveAndConsume" => sm.approve_and_consume(&r.claimant_id.clone().unwrap_or_default(), r.now_ms),
                "rejectOrRevoke" => sm.reject_or_revoke(r.now_ms),
                "consumeUnattended" => sm.consume_unattended(r.now_ms),
                _ => Err(crate::crypto::spake2::TokenError::InvalidMode),
            };
            let state = token_state(sm.state_at(r.now_ms));
            Ok(match result {
                Ok(()) => { let mut d = state; d["ok"] = Value::Bool(true); d }
                Err(e) => serde_json::json!({"state": state.get("state").cloned().unwrap_or(Value::Null), "ok": false, "allowed": false, "httpStatus": e.http_status(), "errorCode": e.error_code()}),
            })
        }) {
            Ok(data) => json_ok(data),
            Err(e) => json_err(e),
        }
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct L1StartRequest {
    #[serde(deserialize_with = "deserialize_zeroizing_string")]
    local_sign_secret_b64: Zeroizing<String>,
    #[serde(deserialize_with = "deserialize_zeroizing_string")]
    local_kx_secret_b64: Zeroizing<String>,
    group_id: String,
    channel_generation: u64,
    active_key_epoch: u64,
    head_hashes: Vec<String>,
}

fn identity_from_req(r: &L1StartRequest) -> Result<DeviceIdentity, String> {
    let sign = zero_secret::<32>(&r.local_sign_secret_b64, "localSignSecretB64")?;
    let kx = zero_secret::<32>(&r.local_kx_secret_b64, "localKxSecretB64")?;
    Ok(DeviceIdentity::from_seeds(*sign, *kx))
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_l1_initiator_start(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: L1StartRequest = match parse(req_json, "L1 initiator start") { Ok(v) => v, Err(e) => return json_err(e) };
        let idt = match identity_from_req(&r) { Ok(v) => v, Err(e) => return json_err(e) };
        let mut hs = L1HandshakeInitiator::new(idt, r.group_id, r.channel_generation, r.active_key_epoch, r.head_hashes);
        let msg1 = match hs.write_msg1() { Ok(v) => v, Err(e) => return err(e) };
        match insert_handle(SyncHandleEntry::L1Initiator(hs)) { Ok(id) => json_ok(serde_json::json!({"handle":id,"msg1B64":out_b64(&msg1)})), Err(e) => json_err(e) }
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_l1_responder_step1(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: L1StartRequest = match parse(req_json, "L1 responder step1") { Ok(v) => v, Err(e) => return json_err(e) };
        let idt = match identity_from_req(&r) { Ok(v) => v, Err(e) => return json_err(e) };
        let mut hs = L1HandshakeResponder::new(idt, r.group_id, r.channel_generation, r.active_key_epoch, r.head_hashes);
        let msg1: Value = match serde_json::from_str("null") { Ok(v) => v, Err(_) => Value::Null }; let _ = msg1;
        let reqv: Value = match parse(req_json, "L1 responder step1") { Ok(v) => v, Err(e) => return json_err(e) };
        let msg1s = match reqv.get("msg1B64").and_then(Value::as_str) { Some(v) => v, None => return json_err("msg1B64 is required") };
        let msg1 = match b64(msg1s, "msg1B64") { Ok(v) => v, Err(e) => return json_err(e) };
        let msg2 = match hs.process_msg1_and_write_msg2(&msg1) { Ok(v) => v, Err(e) => return err(e) };
        match insert_handle(SyncHandleEntry::L1Responder(hs)) { Ok(id) => json_ok(serde_json::json!({"handle":id,"msg2B64":out_b64(&msg2)})), Err(e) => json_err(e) }
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct PeerInput { device_id: String, sign_pub_b64: String, kx_pub_b64: String }

fn roster_lookup(peers: &[PeerInput], id: &str) -> Result<PeerRosterKey, String> {
    let p = peers.iter().find(|p| p.device_id == id).ok_or_else(|| "peer deviceId not found in peers".to_string())?;
    Ok(PeerRosterKey { sign_public: fixed::<32>(&p.sign_pub_b64, "signPubB64")?, kx_public: fixed::<32>(&p.kx_pub_b64, "kxPubB64")? })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct L1Step2Request { handle: u64, msg2_b64: Option<String>, msg3_b64: Option<String>, peers: Vec<PeerInput> }

fn session_response(id: u64, msg3: Option<&[u8]>, done: &crate::crypto::noise_xx::L1HandshakeCompleted) -> Value {
    let mut v = serde_json::json!({"sessionHandle":id,"sessionIdB64":out_b64(&done.session_keys.session_id),"channelGeneration":done.session_keys.channel_generation,"peerDeviceId":done.peer_bind.device_id,"peerActiveKeyEpoch":done.peer_bind.active_key_epoch,"peerHeadHashes":done.peer_bind.head_hashes});
    if let Some(msg3) = msg3 { v["msg3B64"] = Value::String(out_b64(msg3)); }
    v
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_l1_initiator_step2(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: L1Step2Request = match parse(req_json, "L1 initiator step2") { Ok(v) => v, Err(e) => return json_err(e) };
        let msg2 = match r.msg2_b64.as_deref() { Some(v) => match b64(v, "msg2B64") { Ok(v) => v, Err(e) => return json_err(e) }, None => return json_err("msg2B64 is required") };
        for peer in &r.peers {
            if let Err(e) = fixed::<32>(&peer.sign_pub_b64, "signPubB64") { return json_err(e); }
            if let Err(e) = fixed::<32>(&peer.kx_pub_b64, "kxPubB64") { return json_err(e); }
        }
        let entry = match take_handle(r.handle) { Ok(Some(v)) => v, Ok(None) => return json_err("unknown sync handle"), Err(e) => return json_err(e) };
        let mut hs = match entry { SyncHandleEntry::L1Initiator(v) => v, _ => return json_err("handle is not an L1 initiator") };
        let done = match hs.process_msg2_and_write_msg3(&msg2, |id| roster_lookup(&r.peers, id).ok()) { Ok((msg3, done)) => (msg3, done), Err(e) => return err(e) };
        let response = session_response(0, Some(&done.0), &done.1);
        let keys = done.1.session_keys;
        let session = L1Session { ws: WsStreamCipher::from_session_keys(&keys, true), keys, replay: HttpReplayWindow::new(), next_http_req_seq: 1 };
        let sid = match insert_handle(SyncHandleEntry::L1Session(session)) { Ok(v) => v, Err(e) => return json_err(e) };
        let mut response = response;
        response["sessionHandle"] = serde_json::json!(sid);
        json_ok(response)
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_l1_responder_step2(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: L1Step2Request = match parse(req_json, "L1 responder step2") { Ok(v) => v, Err(e) => return json_err(e) };
        let msg3 = match r.msg3_b64.as_deref() { Some(v) => match b64(v, "msg3B64") { Ok(v) => v, Err(e) => return json_err(e) }, None => return json_err("msg3B64 is required") };
        for peer in &r.peers {
            if let Err(e) = fixed::<32>(&peer.sign_pub_b64, "signPubB64") { return json_err(e); }
            if let Err(e) = fixed::<32>(&peer.kx_pub_b64, "kxPubB64") { return json_err(e); }
        }
        let entry = match take_handle(r.handle) { Ok(Some(v)) => v, Ok(None) => return json_err("unknown sync handle"), Err(e) => return json_err(e) };
        let mut hs = match entry { SyncHandleEntry::L1Responder(v) => v, _ => return json_err("handle is not an L1 responder") };
        let done = match hs.process_msg3(&msg3, |id| roster_lookup(&r.peers, id).ok()) { Ok(v) => v, Err(e) => return err(e) };
        let mut response = session_response(0, None, &done);
        let keys = done.session_keys;
        let session = L1Session { ws: WsStreamCipher::from_session_keys(&keys, false), keys, replay: HttpReplayWindow::new(), next_http_req_seq: 1 };
        let sid = match insert_handle(SyncHandleEntry::L1Session(session)) { Ok(v) => v, Err(e) => return json_err(e) };
        response["sessionHandle"] = serde_json::json!(sid);
        json_ok(response)
    })
}

fn aead_err_str(e: AeadError) -> String {
    match e {
        AeadError::ReplayDuplicate => format!("L1_REPLAY_DUPLICATE: {e}"),
        AeadError::ReplayExpired => format!("L1_REPLAY_EXPIRED: {e}"),
        AeadError::ResponseBindingMismatch => format!("L1_RESPONSE_BINDING_MISMATCH: {e}"),
        AeadError::TruncatedResponse => format!("L1_TRUNCATED_RESPONSE: {e}"),
        AeadError::RekeyRequired => format!("L1_REKEY_REQUIRED: {e}"),
        other => other.to_string(),
    }
}

fn with_session<F>(id: u64, f: F) -> *mut c_char
where
    F: FnOnce(&mut L1Session) -> Result<Value, String>,
{
    let res = with_handle(id, |entry| match entry {
        SyncHandleEntry::L1Session(session) => f(session),
        _ => Err("handle is not an L1 session".into()),
    });
    match res {
        Ok(v) => json_ok(v),
        Err(e) => json_err(e),
    }
}

fn seal_stream_chunked(
    key: &[u8; 32],
    ctx: &HttpBlockContext<'_>,
    pt: &[u8],
) -> Result<Vec<u8>, AeadError> {
    if pt.is_empty() {
        return seal_http_stream_blocks(key, ctx, &[&[]]);
    }
    let chunks: Vec<&[u8]> = pt.chunks(MAX_HTTP_STREAM_BLOCK_PLAINTEXT).collect();
    seal_http_stream_blocks(key, ctx, &chunks)
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct WsRequest { session_handle: u64, frame_type: u8, plaintext_b64: Option<String>, frame_seq: Option<u64>, ciphertext_b64: Option<String> }

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_l1_ws_seal(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: WsRequest = match parse(req_json, "L1 WS seal") { Ok(v) => v, Err(e) => return json_err(e) };
        with_session(r.session_handle, |s| {
            let pt = b64(r.plaintext_b64.as_deref().ok_or("plaintextB64 is required")?, "plaintextB64")?;
            let (seq, ct) = s.ws.seal_next(r.frame_type, &pt).map_err(aead_err_str)?;
            Ok(serde_json::json!({"frameSeq": seq, "ciphertextB64": out_b64(&ct)}))
        })
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_l1_ws_open(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: WsRequest = match parse(req_json, "L1 WS open") { Ok(v) => v, Err(e) => return json_err(e) };
        with_session(r.session_handle, |s| {
            let seq = r.frame_seq.ok_or_else(|| "frameSeq is required".to_string())?;
            let ct = b64(r.ciphertext_b64.as_deref().ok_or("ciphertextB64 is required")?, "ciphertextB64")?;
            let pt = s.ws.open_incoming(seq, r.frame_type, &ct).map_err(aead_err_str)?;
            Ok(serde_json::json!({"plaintextB64": out_b64(&pt)}))
        })
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct HttpRequest { session_handle: u64, method: String, path: String, query: Option<String>, header_sha256_b64: String, chunk_index: u32, plaintext_b64: Option<String>, req_seq: Option<u64>, req_salt_b64: Option<String>, req_mac_b64: Option<String>, blocks_b64: Option<Vec<String>>, channel_generation: Option<u64> }

fn blocks_decode(v: &[String]) -> Result<Vec<u8>, String> { let mut out = Vec::new(); for s in v { out.extend_from_slice(&b64(s, "blocksB64")?); } Ok(out) }

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_l1_http_seal_request(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: HttpRequest = match parse(req_json, "L1 HTTP seal request") { Ok(v) => v, Err(e) => return json_err(e) };
        with_session(r.session_handle, |s| {
            let header = fixed::<32>(&r.header_sha256_b64, "headerSha256B64")?;
            let pt = b64(r.plaintext_b64.as_deref().ok_or("plaintextB64 is required")?, "plaintextB64")?;
            let salt = random16();
            let seq = s.next_http_req_seq;
            s.next_http_req_seq = seq.checked_add(1).ok_or_else(|| "HTTP request sequence exhausted".to_string())?;
            let mac = compute_http_req_mac(&s.keys.http_mac_key, &r.method, &r.path, r.query.as_deref().unwrap_or(""), &s.keys.session_id, s.keys.channel_generation, seq, &salt, &header);
            let key = crate::crypto::aead::derive_http_req_key(&s.keys.http_master_key, &salt, HTTP_DIR_REQUEST, seq);
            let ctx = HttpBlockContext { group_id: &s.keys.group_id, session_id: &s.keys.session_id, channel_gen: s.keys.channel_generation, direction_u8: HTTP_DIR_REQUEST, req_seq: seq, method: &r.method, path: &r.path, chunk_index: r.chunk_index };
            let framed = seal_stream_chunked(&key, &ctx, &pt).map_err(aead_err_str)?;
            Ok(serde_json::json!({"sessionIdB64": out_b64(&s.keys.session_id), "channelGeneration": s.keys.channel_generation, "reqSeq": seq, "reqSaltB64": out_b64(&salt), "reqMacB64": out_b64(&mac), "blocksB64": [out_b64(&framed)]}))
        })
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_l1_http_open_request(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: HttpRequest = match parse(req_json, "L1 HTTP open request") { Ok(v) => v, Err(e) => return json_err(e) };
        with_session(r.session_handle, |s| {
            let gen = r.channel_generation.ok_or_else(|| "channelGeneration is required".to_string())?;
            if gen != s.keys.channel_generation {
                return Err("L1_STALE_CHANNEL_GEN".into());
            }
            let seq = r.req_seq.ok_or_else(|| "reqSeq is required".to_string())?;
            s.replay.check(seq).map_err(aead_err_str)?;
            let salt = fixed::<16>(r.req_salt_b64.as_deref().ok_or("reqSaltB64 is required")?, "reqSaltB64")?;
            let mac = fixed::<32>(r.req_mac_b64.as_deref().ok_or("reqMacB64 is required")?, "reqMacB64")?;
            let hdr = fixed::<32>(&r.header_sha256_b64, "headerSha256B64")?;
            verify_http_req_mac(&s.keys.http_mac_key, &r.method, &r.path, r.query.as_deref().unwrap_or(""), &s.keys.session_id, gen, seq, &salt, &hdr, &mac).map_err(aead_err_str)?;
            let key = crate::crypto::aead::derive_http_req_key(&s.keys.http_master_key, &salt, HTTP_DIR_REQUEST, seq);
            let ctx = HttpBlockContext { group_id: &s.keys.group_id, session_id: &s.keys.session_id, channel_gen: gen, direction_u8: HTTP_DIR_REQUEST, req_seq: seq, method: &r.method, path: &r.path, chunk_index: r.chunk_index };
            let framed = blocks_decode(r.blocks_b64.as_deref().ok_or("blocksB64 is required")?)?;
            let pt = open_http_stream_blocks(&key, &ctx, &framed).map_err(aead_err_str)?;
            s.replay.commit(seq).map_err(aead_err_str)?;
            Ok(serde_json::json!({"plaintextB64": out_b64(&pt)}))
        })
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct HttpResponseRequest { session_handle:u64,http_status:u16,method:String,path:String,req_seq:u64,req_salt_b64:String,resp_header_sha256_b64:String,chunk_index:u32,plaintext_b64:Option<String>,sent_session_id_b64:Option<String>,sent_channel_gen:Option<u64>,sent_req_seq:Option<u64>,sent_req_salt_b64:Option<String>,resp_session_id_b64:Option<String>,resp_channel_gen:Option<u64>,resp_req_seq:Option<u64>,resp_req_salt_b64:Option<String>,resp_mac_b64:Option<String>,blocks_b64:Option<Vec<String>> }

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_l1_http_seal_response(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: HttpResponseRequest = match parse(req_json, "L1 HTTP seal response") { Ok(v) => v, Err(e) => return json_err(e) };
        with_session(r.session_handle, |s| {
            let salt = fixed::<16>(&r.req_salt_b64, "reqSaltB64")?;
            let hdr = fixed::<32>(&r.resp_header_sha256_b64, "respHeaderSha256B64")?;
            let pt = b64(r.plaintext_b64.as_deref().ok_or("plaintextB64 is required")?, "plaintextB64")?;
            let mac = compute_http_resp_mac(&s.keys.http_mac_key, r.http_status, &s.keys.session_id, s.keys.channel_generation, r.req_seq, &salt, &hdr);
            let key = crate::crypto::aead::derive_http_req_key(&s.keys.http_master_key, &salt, HTTP_DIR_RESPONSE, r.req_seq);
            let ctx = HttpBlockContext { group_id: &s.keys.group_id, session_id: &s.keys.session_id, channel_gen: s.keys.channel_generation, direction_u8: HTTP_DIR_RESPONSE, req_seq: r.req_seq, method: &r.method, path: &r.path, chunk_index: r.chunk_index };
            let framed = seal_stream_chunked(&key, &ctx, &pt).map_err(aead_err_str)?;
            Ok(serde_json::json!({"sessionIdB64": out_b64(&s.keys.session_id), "channelGeneration": s.keys.channel_generation, "reqSeq": r.req_seq, "reqSaltB64": out_b64(&salt), "respMacB64": out_b64(&mac), "blocksB64": [out_b64(&framed)]}))
        })
    })
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_l1_http_open_response(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: HttpResponseRequest = match parse(req_json, "L1 HTTP open response") { Ok(v) => v, Err(e) => return json_err(e) };
        with_session(r.session_handle, |s| {
            let sent_sid = fixed::<16>(&r.sent_session_id_b64.unwrap_or_default(), "sentSessionIdB64")?;
            let sent_salt = fixed::<16>(&r.sent_req_salt_b64.unwrap_or_default(), "sentReqSaltB64")?;
            let resp_sid = fixed::<16>(&r.resp_session_id_b64.unwrap_or_default(), "respSessionIdB64")?;
            let resp_salt = fixed::<16>(&r.resp_req_salt_b64.unwrap_or_default(), "respReqSaltB64")?;
            let hdr = fixed::<32>(&r.resp_header_sha256_b64, "respHeaderSha256B64")?;
            let mac = fixed::<32>(&r.resp_mac_b64.unwrap_or_default(), "respMacB64")?;
            let framed = blocks_decode(&r.blocks_b64.unwrap_or_default())?;
            let sent = HttpRequestMeta { group_id: &s.keys.group_id, session_id: sent_sid, channel_gen: r.sent_channel_gen.unwrap_or(0), req_seq: r.sent_req_seq.unwrap_or(0), req_salt: sent_salt, method: &r.method, path: &r.path, chunk_index: r.chunk_index };
            let resp = HttpResponseEnvelope { http_status: r.http_status, session_id: resp_sid, channel_gen: r.resp_channel_gen.unwrap_or(0), req_seq: r.resp_req_seq.unwrap_or(0), req_salt: resp_salt, resp_header_sha256: hdr, resp_mac: mac, framed_body: &framed };
            let pt = verify_and_open_http_response(&s.keys.http_master_key, &s.keys.http_mac_key, &sent, &resp).map_err(aead_err_str)?;
            Ok(serde_json::json!({"plaintextB64": out_b64(&pt)}))
        })
    })
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct WrapGskRequest {
    group_id:String,new_key_epoch:u64,event_height:u64,parent_event_ids:Vec<String>,actor_device_id:String,
    #[serde(default, deserialize_with = "deserialize_optional_zeroizing_string")]
    gsk_b64:Option<Zeroizing<String>>,
    recipients:Vec<Recipient>
}
#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct Recipient{device_id:String,kx_pub_b64:String}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_wrap_gsk_batch(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:WrapGskRequest=match parse(req_json,"wrap GSK batch"){Ok(v)=>v,Err(e)=>return json_err(e)};let g=match r.gsk_b64{Some(v)=>match zero_secret::<32>(&v,"gskB64"){Ok(v)=>v,Err(e)=>return json_err(e)},None=>{let mut v=Zeroizing::new([0u8;32]);OsRng.fill_bytes(&mut *v);v}};let mut map=BTreeMap::new();for p in &r.recipients{let k=match fixed::<32>(&p.kx_pub_b64,"kxPubB64"){Ok(v)=>v,Err(e)=>return json_err(e)};let e=match wrap_gsk_for_recipient(&r.group_id,r.new_key_epoch,r.event_height,&r.parent_event_ids,&p.device_id,&k,&r.actor_device_id,&g){Ok(v)=>v,Err(e)=>return err(e)};map.insert(p.device_id.clone(),e);}json_ok(serde_json::json!({"gskB64":out_b64(&*g),"keyRotation":KeyRotationSpec{wrap_version:1,new_key_epoch:r.new_key_epoch,wrapped_gsk_by_device:map}}))})}

#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct UnwrapGskRequest{
    #[serde(deserialize_with = "deserialize_zeroizing_string")]
    recipient_kx_secret_b64:Zeroizing<String>,
    group_id:String,new_key_epoch:u64,event_height:u64,parent_event_ids:Vec<String>,recipient_device_id:String,actor_device_id:String,wrapped_entry:WrappedGskEntry
}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_unwrap_gsk(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:UnwrapGskRequest=match parse(req_json,"unwrap GSK"){Ok(v)=>v,Err(e)=>return json_err(e)};let sk=match zero_secret::<32>(&r.recipient_kx_secret_b64,"recipientKxSecretB64"){Ok(v)=>v,Err(e)=>return json_err(e)};match unwrap_gsk_for_recipient(&r.group_id,r.new_key_epoch,r.event_height,&r.parent_event_ids,&r.recipient_device_id,&sk,&r.actor_device_id,&r.wrapped_entry){Ok(v)=>json_ok(serde_json::json!({"gskB64":out_b64(&*v)})),Err(e)=>err(e)}})}

#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct RosterEventRequest{group_id:String,height:u64,parent_event_ids:Vec<String>,actor_device_id:String,#[serde(deserialize_with = "deserialize_zeroizing_string")]actor_sign_secret_b64:Zeroizing<String>,display_timestamp_ms:u64,op:RosterOp}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_build_and_sign_roster_event(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:RosterEventRequest=match parse(req_json,"roster event"){Ok(v)=>v,Err(e)=>return json_err(e)};let sk=match zero_secret::<32>(&r.actor_sign_secret_b64,"actorSignSecretB64"){Ok(v)=>v,Err(e)=>return json_err(e)};let ev=match build_and_sign_event(r.group_id,r.height,r.parent_event_ids,r.actor_device_id,&sk,r.display_timestamp_ms,r.op){Ok(v)=>v,Err(e)=>return err(e)};let body=match crate::group::roster::canonical_event_body_bytes(&ev){Ok(v)=>v,Err(e)=>return err(e)};json_ok(serde_json::json!({"event":ev,"canonicalBodyB64":out_b64(&body)}))})}

#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct MergeCosigRequest{#[serde(deserialize_with = "deserialize_zeroizing_string")]co_signer_sign_secret_b64:Zeroizing<String>,winner_group_id:String,loser_group_id:String,winner_head_hashes:Vec<String>,loser_head_hashes:Vec<String>,imported_members:Vec<MemberSnapshot>,imported_revoked_ids:Vec<String>,winner_selection:MergeWinnerSelection}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_sign_group_merge_cosig(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:MergeCosigRequest=match parse(req_json,"group merge cosig"){Ok(v)=>v,Err(e)=>return json_err(e)};let sk=match zero_secret::<32>(&r.co_signer_sign_secret_b64,"coSignerSignSecretB64"){Ok(v)=>v,Err(e)=>return json_err(e)};let pre=match canonical_group_merge_preimage(&r.winner_group_id,&r.loser_group_id,&r.winner_head_hashes,&r.loser_head_hashes,&r.imported_members,&r.imported_revoked_ids,&r.winner_selection){Ok(v)=>v,Err(e)=>return err(e)};json_ok(serde_json::json!({"coSignatureB64":out_b64(&ed25519_sign(&sk,&pre))}))})}

#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct EventsRequest{events:Vec<RosterEvent>}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_compute_roster_proof_hash(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:EventsRequest=match parse(req_json,"roster proof"){Ok(v)=>v,Err(e)=>return json_err(e)};match compute_roster_proof_hash(&r.events){Ok(v)=>json_ok(serde_json::json!({"proofHashHex":v})),Err(e)=>err(e)}})}
#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct LeadersRequest{online_active_admins:Vec<String>}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_select_rotation_leader(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:LeadersRequest=match parse(req_json,"rotation leader"){Ok(v)=>v,Err(e)=>return json_err(e)};let schedule=select_rotation_leader_schedule(&r.online_active_admins).into_iter().enumerate().map(|(rank,(device_id,backoff_ms))|serde_json::json!({"deviceId":device_id,"rank":rank,"backoffMs":backoff_ms})).collect::<Vec<_>>();json_ok(serde_json::json!({"schedule":schedule}))})}
#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct ChooseWinnerRequest{group_a_id:String,genesis_a:String,group_b_id:String,genesis_b:String,selection:MergeWinnerSelection}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_choose_merge_winner(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:ChooseWinnerRequest=match parse(req_json,"merge winner"){Ok(v)=>v,Err(e)=>return json_err(e)};let a=r.group_a_id.clone();let b=r.group_b_id.clone();let explicit=match r.selection{MergeWinnerSelection::ExplicitDualAdminChoice{ref winner_group_id}=>Some(winner_group_id.as_str()),MergeWinnerSelection::NonInteractiveGenesisAsc=>None};let w=match choose_merge_winner(&a,&r.genesis_a,&b,&r.genesis_b,explicit){Ok(v)=>v,Err(e)=>return err(e)};let winner=w.to_string();let loser=if w==a{b}else{a};json_ok(serde_json::json!({"winnerGroupId":winner,"loserGroupId":loser}))})}

#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct CekRequest{
    #[serde(deserialize_with = "deserialize_zeroizing_string")]
    gsk_b64:Zeroizing<String>,
    group_id:String,key_epoch:u64,key_event_id:String,origin_device_id:String,event_id:String,
    #[serde(default, deserialize_with = "deserialize_optional_zeroizing_string")]
    cek_b64:Option<Zeroizing<String>>,
    wrapped_cek:Option<WrappedCek>
}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_wrap_cek(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:CekRequest=match parse(req_json,"wrap CEK"){Ok(v)=>v,Err(e)=>return json_err(e)};let g=match zero_secret::<32>(&r.gsk_b64,"gskB64"){Ok(v)=>v,Err(e)=>return json_err(e)};let c=match r.cek_b64{Some(v)=>match zero_secret::<32>(&v,"cekB64"){Ok(v)=>v,Err(e)=>return json_err(e)},None=>return json_err("cekB64 is required")};match wrap_cek(&g,&c,&r.group_id,r.key_epoch,&r.key_event_id,&r.origin_device_id,&r.event_id){Ok(v)=>json_ok(v),Err(e)=>err(e)}})}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_unwrap_cek(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:CekRequest=match parse(req_json,"unwrap CEK"){Ok(v)=>v,Err(e)=>return json_err(e)};let g=match zero_secret::<32>(&r.gsk_b64,"gskB64"){Ok(v)=>v,Err(e)=>return json_err(e)};let w=match r.wrapped_cek{Some(v)=>v,None=>return json_err("wrappedCek is required")};match unwrap_cek(&g,&w,&r.group_id,r.key_epoch,&r.key_event_id,&r.origin_device_id,&r.event_id){Ok(v)=>json_ok(serde_json::json!({"cekB64":out_b64(&*v)})),Err(e)=>err(e)}})}

#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct ManifestChunkRequest{
    #[serde(deserialize_with = "deserialize_zeroizing_string")]
    cek_b64:Zeroizing<String>,
    group_id:String,event_id:String,event_id_bytes_b64:String,file_idx:u32,chunk_idx:u32,expected_chunk_sha256:String,plaintext_b64:Option<String>,ciphertext_b64:Option<String>
}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_seal_manifest_chunk(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:ManifestChunkRequest=match parse(req_json,"seal manifest chunk"){Ok(v)=>v,Err(e)=>return json_err(e)};let cek=match zero_secret::<32>(&r.cek_b64,"cekB64"){Ok(v)=>v,Err(e)=>return json_err(e)};let eid=match fixed::<16>(&r.event_id_bytes_b64,"eventIdBytesB64"){Ok(v)=>v,Err(e)=>return json_err(e)};let pt=match r.plaintext_b64{Some(v)=>match b64(&v,"plaintextB64"){Ok(v)=>v,Err(e)=>return json_err(e)},None=>return json_err("plaintextB64 is required")};match seal_manifest_chunk(&eid,&cek,&r.group_id,&r.event_id,r.file_idx,r.chunk_idx,&pt){Ok((ct,h))=>json_ok(serde_json::json!({"ciphertextB64":out_b64(&ct),"chunkSha256":hex::encode(h)})),Err(e)=>err(e)}})}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_open_manifest_chunk(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:ManifestChunkRequest=match parse(req_json,"open manifest chunk"){Ok(v)=>v,Err(e)=>return json_err(e)};let cek=match zero_secret::<32>(&r.cek_b64,"cekB64"){Ok(v)=>v,Err(e)=>return json_err(e)};let eid=match fixed::<16>(&r.event_id_bytes_b64,"eventIdBytesB64"){Ok(v)=>v,Err(e)=>return json_err(e)};let raw=match hex::decode(&r.expected_chunk_sha256){Ok(v)=>v,Err(e)=>return json_err(e.to_string())};let exp:[u8;32]=match raw.try_into(){Ok(v)=>v,Err(v)=>return json_err(format!("expectedChunkSha256 must be 32 bytes, got {}",v.len()))};let ct=match r.ciphertext_b64{Some(v)=>match b64(&v,"ciphertextB64"){Ok(v)=>v,Err(e)=>return json_err(e)},None=>return json_err("ciphertextB64 is required")};match open_manifest_chunk(&eid,&cek,&r.group_id,&r.event_id,r.file_idx,r.chunk_idx,&exp,&ct){Ok(v)=>json_ok(serde_json::json!({"plaintextB64":out_b64(&v)})),Err(e)=>err(e)}})}
#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct ManifestRequest{manifest:ContentManifest}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_validate_manifest(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:ManifestRequest=match parse(req_json,"manifest validation"){Ok(v)=>v,Err(e)=>return json_err(e)};match r.manifest.validate_manifest(){Ok(())=>json_ok(serde_json::json!({"valid":true})),Err(e)=>err(e)}})}
#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct HopRequest{local_device_id:String,hop_path:Vec<String>}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_validate_hop_path(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:HopRequest=match parse(req_json,"hop path validation"){Ok(v)=>v,Err(e)=>return json_err(e)};let v=validate_hop_path(&r.local_device_id,&r.hop_path);json_ok(serde_json::json!({"verdict":format!("{v:?}"),"valid":v==HopVerdict::Eligible}))})}

#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct ArbiterCreateRequest{local_device_id:String,local_class:DeviceClass,peer_device_id:String,peer_class:DeviceClass,initial_primary:Option<InitialPrimary>}
#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct InitialPrimary{generation:u64,endpoint:String,tier:RouteTier,promoted_at_ms:u64}
#[no_mangle]pub unsafe extern "C" fn nemessix_core_sync_channel_arbiter_create(req_json:*const c_char)->*mut c_char{ffi_guard(||{let r:ArbiterCreateRequest=match parse(req_json,"channel arbiter create"){Ok(v)=>v,Err(e)=>return json_err(e)};let a=match r.initial_primary{Some(p)=>match ChannelGenerationArbiter::with_initial_primary(r.local_device_id,r.local_class,r.peer_device_id,r.peer_class,p.generation,p.tier,p.endpoint,p.promoted_at_ms){Ok(v)=>v,Err(e)=>return err(e)},None=>ChannelGenerationArbiter::new(r.local_device_id,r.local_class,r.peer_device_id,r.peer_class)};let owner=a.owner_device_id().to_string();let local=a.is_local_owner();match insert_handle(SyncHandleEntry::Arbiter(a)){Ok(id)=>json_ok(serde_json::json!({"handle":id,"ownerDeviceId":owner,"isLocalOwner":local})),Err(e)=>json_err(e)}})}

#[derive(Deserialize)]#[serde(rename_all="camelCase")]struct ArbiterOpRequest{handle:u64,op:String,generation:Option<u64>,tier:Option<RouteTier>,endpoint:Option<String>,now_ms:Option<u64>,remote_sender_device_id:Option<String>,old_generation:Option<u64>,old_in_flight:Option<u32>,consecutive_probe_successes:Option<u32>,os_network_changed:Option<bool>,incoming_kind:Option<IncomingFrameKind>}
fn arbiter_op(a: &mut ChannelGenerationArbiter, r: &ArbiterOpRequest) -> Result<Value, String> {
    let now = r.now_ms.unwrap_or(0);
    let generation = r.generation.unwrap_or(0);
    match r.op.as_str() {
        "stageCandidate" => a.stage_candidate(generation, r.tier.ok_or_else(|| "tier required".to_string())?, r.endpoint.clone().ok_or_else(|| "endpoint required".to_string())?, now)
            .map(|v| serde_json::to_value(v).unwrap_or(Value::Null)).map_err(|e| e.to_string()),
        "acceptOwnerCandidate" => a.accept_owner_candidate(
            r.remote_sender_device_id.as_deref().ok_or_else(|| "remoteSenderDeviceId required".to_string())?,
            generation, r.tier.ok_or_else(|| "tier required".to_string())?, r.endpoint.clone().ok_or_else(|| "endpoint required".to_string())?, now,
        ).map(|v| serde_json::to_value(v).unwrap_or(Value::Null)).map_err(|e| e.to_string()),
        "markCandidateAuthenticated" => a.mark_candidate_authenticated(generation)
            .map(|_| serde_json::json!({"ok": true})).map_err(|e| e.to_string()),
        "markOwnerCandidateAuthenticated" => a.mark_owner_candidate_authenticated(
            r.remote_sender_device_id.as_deref().ok_or_else(|| "remoteSenderDeviceId required".to_string())?, generation,
        ).map(|_| serde_json::json!({"ok": true})).map_err(|e| e.to_string()),
        "canPromote" => Ok(serde_json::json!({"canPromote": a.can_promote(
            r.tier.ok_or_else(|| "tier required".to_string())?, r.consecutive_probe_successes.unwrap_or(0), r.os_network_changed.unwrap_or(false), now,
        )})),
        "promoteCandidate" => a.promote_candidate_with_in_flight(
            generation, r.old_generation.unwrap_or(0), r.tier.ok_or_else(|| "tier required".to_string())?, r.endpoint.clone().ok_or_else(|| "endpoint required".to_string())?, r.old_in_flight.unwrap_or(0), now,
        ).map(|v| serde_json::to_value(v).unwrap_or(Value::Null)).map_err(|e| e.to_string()),
        "acceptOwnerPromotion" => a.accept_owner_promotion(
            r.remote_sender_device_id.as_deref().ok_or_else(|| "remoteSenderDeviceId required".to_string())?,
            generation, r.old_generation.unwrap_or(0), r.tier.ok_or_else(|| "tier required".to_string())?, r.endpoint.clone().ok_or_else(|| "endpoint required".to_string())?, r.old_in_flight.unwrap_or(0), now,
        ).map(|v| serde_json::to_value(v).unwrap_or(Value::Null)).map_err(|e| e.to_string()),
        "recordInFlightComplete" => Ok(serde_json::json!({"recorded": a.record_in_flight_complete(generation, now)})),
        "reapDraining" => Ok(serde_json::json!({"reaped": a.reap_draining(now)})),
        "validateIncoming" => a.validate_incoming_generation(
            generation, r.incoming_kind.ok_or_else(|| "incomingKind required".to_string())?, now,
        ).map(|v| serde_json::json!({"slot": format!("{v:?}"), "valid": true})).map_err(|e| e.to_string()),
        "clearCandidate" => Ok(serde_json::json!({"cleared": a.clear_candidate().is_some()})),
        "snapshot" => Ok(serde_json::json!({
            "localDeviceId": a.local_device_id(), "peerDeviceId": a.peer_device_id(),
            "ownerDeviceId": a.owner_device_id(), "isLocalOwner": a.is_local_owner(),
            "primary": a.primary_slot(), "candidate": a.candidate_slot(), "draining": a.draining_slots(),
        })),
        _ => Err("unknown channel arbiter op".into()),
    }
}

#[no_mangle]
pub unsafe extern "C" fn nemessix_core_sync_channel_arbiter_op(req_json: *const c_char) -> *mut c_char {
    ffi_guard(|| {
        let r: ArbiterOpRequest = match parse(req_json, "channel arbiter op") { Ok(v) => v, Err(e) => return json_err(e) };
        match with_handle(r.handle, |entry| match entry {
            SyncHandleEntry::Arbiter(a) => arbiter_op(a, &r),
            _ => Err("handle is not a channel arbiter".into()),
        }) {
            Ok(v) => json_ok(v),
            Err(e) => json_err(e),
        }
    })
}

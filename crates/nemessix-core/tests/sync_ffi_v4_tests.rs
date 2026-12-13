//! Black-box coverage for the Wave 1A SyncGroup C ABI.

#![cfg(feature = "sync-core")]

use base64::{engine::general_purpose::STANDARD as B64, Engine as _};
use nemessix_core::crypto::identity::DeviceIdentity;
use nemessix_core::crypto::spake2::{JoinIntent, MemberRole};
use nemessix_core::ffi::*;
use serde_json::{json, Value};
use std::ffi::{CStr, CString};
use std::ptr;
use std::sync::{Arc, Barrier, Mutex, MutexGuard, OnceLock};
use std::thread;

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

fn establish_l1_session() -> (u64, u64, u64, u64, DeviceIdentity, DeviceIdentity) {
    let initiator = DeviceIdentity::from_seeds([7; 32], [9; 32]);
    let responder = DeviceIdentity::from_seeds([17; 32], [19; 32]);
    let start = json!({
        "localSignSecretB64": b64(initiator.sign_secret()),
        "localKxSecretB64": b64(initiator.kx_secret()),
        "groupId": "npg_test_group",
        "channelGeneration": 1,
        "activeKeyEpoch": 1,
        "headHashes": []
    });
    let init_start = call(nemessix_core_sync_l1_initiator_start, start.clone());
    let init_handle = init_start["data"]["handle"].as_u64().unwrap();
    let resp_start = call(nemessix_core_sync_l1_responder_step1, json!({
        "localSignSecretB64": b64(responder.sign_secret()),
        "localKxSecretB64": b64(responder.kx_secret()),
        "groupId": "npg_test_group",
        "channelGeneration": 1,
        "activeKeyEpoch": 1,
        "headHashes": [],
        "msg1B64": init_start["data"]["msg1B64"]
    }));
    let resp_handle = resp_start["data"]["handle"].as_u64().unwrap();
    let init_finish = call(nemessix_core_sync_l1_initiator_step2, json!({
        "handle": init_handle,
        "msg2B64": resp_start["data"]["msg2B64"],
        "peers": [{
            "deviceId": responder.device_id(),
            "signPubB64": b64(responder.sign_public()),
            "kxPubB64": b64(responder.kx_public())
        }]
    }));
    assert_eq!(init_finish["ok"], true, "initiator finish: {init_finish}");
    let init_session = init_finish["data"]["sessionHandle"].as_u64().unwrap();
    let resp_finish = call(nemessix_core_sync_l1_responder_step2, json!({
        "handle": resp_handle,
        "msg3B64": init_finish["data"]["msg3B64"],
        "peers": [{
            "deviceId": initiator.device_id(),
            "signPubB64": b64(initiator.sign_public()),
            "kxPubB64": b64(initiator.kx_public())
        }]
    }));
    assert_eq!(resp_finish["ok"], true, "responder finish: {resp_finish}");
    let resp_session = resp_finish["data"]["sessionHandle"].as_u64().unwrap();
    (init_handle, init_session, resp_handle, resp_session, initiator, responder)
}

fn ws_seal(handle: u64) -> Value {
    call(nemessix_core_sync_l1_ws_seal, json!({
        "sessionHandle": handle,
        "frameType": 1,
        "plaintextB64": b64(b"concurrent-payload")
    }))
}

fn test_lock() -> MutexGuard<'static, ()> {
    static LOCK: OnceLock<Mutex<()>> = OnceLock::new();
    LOCK.get_or_init(|| Mutex::new(())).lock().unwrap()
}

#[test]
fn bounded_c_string_length_never_reads_past_requested_limit() {
    let empty = CString::new("").unwrap();
    let hello = CString::new("hello").unwrap();

    assert_eq!(unsafe { nemessix_core_c_str_len_bounded(ptr::null(), 5_u64) }, -1_i64);
    assert_eq!(unsafe { nemessix_core_c_str_len_bounded(empty.as_ptr(), 0_u64) }, 0_i64);
    assert_eq!(unsafe { nemessix_core_c_str_len_bounded(hello.as_ptr(), 5_u64) }, 5_i64);
    assert_eq!(unsafe { nemessix_core_c_str_len_bounded(hello.as_ptr(), 4_u64) }, -1_i64);
    assert_eq!(
        unsafe { nemessix_core_c_str_len_bounded(hello.as_ptr(), u64::MAX) },
        -1_i64
    );
    assert_eq!(
        unsafe {
            nemessix_core_c_str_len_bounded(hello.as_ptr(), (i64::MAX as u64) + 1)
        },
        -1_i64
    );
}

#[test]
fn identity_hash_and_signature_exports_use_json_envelopes() {
    let _guard = test_lock();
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
fn rename_group_ffi_round_trip() {
    let _guard = test_lock();
    let admin = DeviceIdentity::from_seeds([1; 32], [11; 32]);
    let gid = "npg_rename_ffi";
    let wrapped = call(nemessix_core_sync_wrap_gsk_batch, json!({
        "groupId": gid, "newKeyEpoch": 1, "eventHeight": 1, "parentEventIds": [],
        "actorDeviceId": admin.device_id(),
        "recipients": [{"deviceId": admin.device_id(), "kxPubB64": b64(admin.kx_public())}]
    }));
    let sign = |actor: &DeviceIdentity, height: u64, parents: Value, op: Value| {
        let response = call(nemessix_core_sync_build_and_sign_roster_event, json!({
            "groupId": gid, "height": height, "parentEventIds": parents,
            "actorDeviceId": actor.device_id(), "actorSignSecretB64": b64(actor.sign_secret()),
            "displayTimestampMs": height, "op": op
        }));
        assert_eq!(response["ok"], true, "{response}");
        response["data"]["event"].clone()
    };
    let genesis = sign(&admin, 1, json!([]), json!({
        "type": "GENESIS", "groupName": "Before", "creatorDisplayName": "Admin",
        "creatorPlatform": "MACOS", "creatorSignPub": admin.sign_public(),
        "creatorKxPub": admin.kx_public(), "keyRotation": wrapped["data"]["keyRotation"]
    }));
    let rename = |name: &str| sign(&admin, 2, json!([genesis["eventId"]]), json!({
        "type": "RENAME_GROUP", "newGroupName": name
    }));
    let event = rename("  After  ");
    assert_eq!(event["op"]["newGroupName"], "  After  ");
    for events in [json!([genesis, event]), json!([event, genesis])] {
        let compiled = call(nemessix_core_sync_compile_roster, json!({"events": events}));
        assert_eq!(compiled["data"]["groupName"], "After", "{compiled}");
    }
    for invalid in ["  ", &"a".repeat(65)] {
        let failed = call(nemessix_core_sync_compile_roster, json!({"events": [genesis, rename(invalid)]}));
        assert_eq!(failed["ok"], false);
        assert!(failed["error"].as_str().unwrap().contains("InvalidGroupName"));
    }

    let member = DeviceIdentity::from_seeds([2; 32], [12; 32]);
    let mut intent = JoinIntent {
        protocol_version: 4,
        group_id: gid.into(),
        inviter_device_id: admin.device_id().into(),
        inviter_sign_pub: *admin.sign_public(),
        target_device_id: member.device_id().into(),
        target_sign_pub: *member.sign_public(),
        target_kx_pub: *member.kx_public(),
        requested_role: MemberRole::Member,
        session_id: [1; 16],
        nonce_a: [2; 16],
        nonce_b: [3; 16],
        spake_transcript_hash: [4; 32],
        roster_head_hashes: vec![genesis["eventId"].as_str().unwrap().into()],
        expires_at_ms: 9_999_999_999,
        display_name: "Member".into(),
        platform: "MACOS".into(),
        member_acceptance_sig: vec![],
    };
    intent.sign(member.sign_secret()).unwrap();
    let add = sign(&admin, 2, json!([genesis["eventId"]]), json!({
        "type": "ADD_MEMBER", "joinIntent": intent
    }));
    let forbidden = sign(&member, 3, json!([add["eventId"]]), json!({
        "type": "RENAME_GROUP", "newGroupName": "Forbidden"
    }));
    let failed = call(nemessix_core_sync_compile_roster, json!({"events": [genesis, add, forbidden]}));
    assert_eq!(failed["ok"], false);
    assert!(failed["error"].as_str().unwrap().contains("UnauthorizedActor"));
}

#[test]
fn rename_group_ffi_sanitizes_control_bidi_and_oversized_raw_inputs() {
    let _guard = test_lock();
    let admin = DeviceIdentity::from_seeds([3; 32], [13; 32]);
    let gid = "npg_rename_sanitize_ffi";
    let wrapped = call(nemessix_core_sync_wrap_gsk_batch, json!({
        "groupId": gid, "newKeyEpoch": 1, "eventHeight": 1, "parentEventIds": [],
        "actorDeviceId": admin.device_id(),
        "recipients": [{"deviceId": admin.device_id(), "kxPubB64": b64(admin.kx_public())}]
    }));
    let sign = |height: u64, parents: Value, op: Value| {
        let response = call(nemessix_core_sync_build_and_sign_roster_event, json!({
            "groupId": gid, "height": height, "parentEventIds": parents,
            "actorDeviceId": admin.device_id(), "actorSignSecretB64": b64(admin.sign_secret()),
            "displayTimestampMs": height, "op": op
        }));
        assert_eq!(response["ok"], true, "{response}");
        response["data"]["event"].clone()
    };
    let genesis = sign(1, json!([]), json!({
        "type": "GENESIS", "groupName": "Initial", "creatorDisplayName": "Admin",
        "creatorPlatform": "MACOS", "creatorSignPub": admin.sign_public(),
        "creatorKxPub": admin.kx_public(), "keyRotation": wrapped["data"]["keyRotation"]
    }));
    let rename = |name: &str| sign(2, json!([genesis["eventId"]]), json!({
        "type": "RENAME_GROUP", "newGroupName": name
    }));

    let oversized_spaces = format!("{}Valid", " ".repeat(257));
    let oversized_raw_padded = format!("{}Valid", " ".repeat(252));
    let oversized_cjk = "\u{540C}".repeat(65);
    for invalid in [
        "Line1\nLine2",
        "Bell\u{0007}Alert",
        "Carriage\rReturn",
        "Escape\u{001B}[2J",
        "Bidi\u{202E}txt.exe",
        "\u{202A}Embed\u{202C}",
        "\u{2066}Isolate\u{2069}",
        "\u{200E}LrmName",
        "\u{200F}RlmName",
        "\u{061C}AlmName",
        oversized_spaces.as_str(),
        oversized_raw_padded.as_str(),
        oversized_cjk.as_str(),
    ] {
        let failed = call(
            nemessix_core_sync_compile_roster,
            json!({"events": [genesis, rename(invalid)]}),
        );
        assert_eq!(failed["ok"], false, "expected rejection for {invalid:?}: {failed}");
        assert!(
            failed["error"].as_str().unwrap().contains("InvalidGroupName"),
            "unexpected error for {invalid:?}: {failed}"
        );
    }

    let cjk_single = "\u{540C}";
    let cjk_mixed = "  \u{540C}\u{6B65}\u{7EC4} Studio \u{1F989}  ";
    let cjk_64 = "\u{540C}\u{6B65}\u{7EC4}\u{7BA1}".repeat(16);
    let exact_raw_256 = format!("{}Valid", " ".repeat(251));
    for (raw, expected) in [
        (cjk_single, cjk_single),
        (cjk_mixed, "\u{540C}\u{6B65}\u{7EC4} Studio \u{1F989}"),
        (cjk_64.as_str(), cjk_64.as_str()),
        (exact_raw_256.as_str(), "Valid"),
    ] {
        let compiled = call(
            nemessix_core_sync_compile_roster,
            json!({"events": [genesis, rename(raw)]}),
        );
        assert_eq!(compiled["ok"], true, "expected success for {raw:?}: {compiled}");
        assert_eq!(compiled["data"]["groupName"], expected, "{compiled}");
    }
}

#[test]
fn token_machine_preserves_domain_errors_inside_success_envelope() {
    let _guard = test_lock();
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
    let transition = |op: &str, claimant: &str, now: u64| {
        call(nemessix_core_sync_token_machine_op, json!({
            "handle": handle, "op": op, "nowMs": now, "claimantId": claimant
        }))["data"].clone()
    };
    assert_eq!(transition("cancelApproval", "other", 1021)["ok"], false);
    assert_eq!(transition("cancelApproval", "claimant", 1022)["state"], "ACTIVE");
    assert_eq!(transition("beginApproval", "other", 1023)["ok"], true);
    assert_eq!(transition("approveAndConsume", "other", 1024)["state"], "CONSUMED");
    assert_eq!(transition("cancelApproval", "other", 1025)["ok"], false);
    assert_eq!(close(handle)["data"]["closed"], true);
}

#[test]
fn close_is_idempotent_and_arbiter_reports_stale_generation() {
    let _guard = test_lock();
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

#[test]
fn l1_session_slot_serializes_concurrent_seal_and_close_without_resurrection() {
    let _guard = test_lock();
    let baseline = sync_live_handle_count();
    let (_init_handle, init_session, _resp_handle, resp_session, _a, _b) = establish_l1_session();

    // While the session remains registered, every concurrent operation must
    // either succeed or return a protocol error, never an unknown-handle error.
    let barrier = Arc::new(Barrier::new(9));
    let mut workers = Vec::new();
    for _ in 0..8 {
        let barrier = Arc::clone(&barrier);
        workers.push(thread::spawn(move || {
            barrier.wait();
            ws_seal(init_session)
        }));
    }
    barrier.wait();
    for worker in workers {
        let out = worker.join().unwrap();
        assert!(!out["error"].as_str().unwrap_or_default().contains("unknown sync handle"), "{out}");
    }

    // A close may win the race against a final seal, but after it returns the
    // registry has no slot and no later operation can resurrect it.
    let barrier = Arc::new(Barrier::new(9));
    let mut workers = Vec::new();
    for _ in 0..8 {
        let barrier = Arc::clone(&barrier);
        workers.push(thread::spawn(move || {
            barrier.wait();
            ws_seal(init_session)
        }));
    }
    let close_barrier = Arc::clone(&barrier);
    let closer = thread::spawn(move || {
        close_barrier.wait();
        close(init_session)
    });
    for worker in workers {
        let _ = worker.join().unwrap();
    }
    assert_eq!(closer.join().unwrap()["data"]["closed"], true);

    for _ in 0..16 {
        let out = ws_seal(init_session);
        assert_eq!(out["ok"], false, "closed session unexpectedly accepted a request: {out}");
        assert!(out["error"].as_str().unwrap_or_default().contains("unknown sync handle"), "{out}");
    }
    assert_eq!(close(resp_session)["data"]["closed"], true);
    assert_eq!(sync_live_handle_count(), baseline);
}

#[test]
fn malformed_spake_noise_and_arbiter_inputs_do_not_exhaust_handles() {
    let _guard = test_lock();
    let baseline = sync_live_handle_count();
    for _ in 0..100 {
        let spake = call(nemessix_core_sync_spake2_initiator_start, json!({
            "sessionIdB64": "not-base64", "aDeviceId": "a", "bDeviceId": "b", "pin": "1234"
        }));
        assert_eq!(spake["ok"], false);
        let noise = call(nemessix_core_sync_l1_initiator_start, json!({
            "localSignSecretB64": "bad", "localKxSecretB64": "bad", "groupId": "g",
            "channelGeneration": 1, "activeKeyEpoch": 1, "headHashes": []
        }));
        assert_eq!(noise["ok"], false);
        let arbiter = call(nemessix_core_sync_channel_arbiter_create, json!({
            "localDeviceId": "a", "localClass": "not-a-class", "peerDeviceId": "b", "peerClass": "Mobile"
        }));
        assert_eq!(arbiter["ok"], false);
    }
    assert_eq!(sync_live_handle_count(), baseline);
}

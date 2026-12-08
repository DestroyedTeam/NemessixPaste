#![cfg(feature = "sync-core")]

//! Cross-language deterministic SyncGroup v4 test vector verification (`sync-v4-vectors.v1`)
//! and official RFC 9382 (SPAKE2-P256) + Noise Protocol Framework Revision 34
//! (`Noise_XX_25519_ChaChaPoly_SHA256`) integration conformance tests.

use std::collections::BTreeMap;
use std::path::PathBuf;

use base64::engine::general_purpose::STANDARD as BASE64_STANDARD;
use base64::Engine;
use p256::elliptic_curve::PrimeField;
use p256::{FieldBytes, Scalar};
use serde::Deserialize;

use nemessix_core::canonical::{sha256_bytes, sha256_hex, CanonicalReader, CanonicalWriter};
use nemessix_core::crypto::aead::{
    cek_wrap_aad, compute_http_req_mac, compute_http_resp_mac, derive_chunk_key, derive_gmk,
    derive_http_req_key, gsk_wrap_aad, http_block_aad, http_block_nonce, manifest_chunk_aad,
    manifest_chunk_nonce, open_http_stream_blocks, open_manifest_chunk, open_ws_frame,
    seal_http_stream_blocks, seal_manifest_chunk, seal_ws_frame, unwrap_cek,
    unwrap_gsk_for_recipient, verify_and_open_http_response, verify_http_req_mac,
    verify_http_resp_mac, wrap_cek_with_nonce, wrap_gsk_for_recipient_with_ephemeral,
    HttpBlockContext, HttpRequestMeta, HttpResponseEnvelope, WrappedCek, WrappedGskEntry,
    WsDirection, HTTP_DIR_REQUEST, HTTP_DIR_RESPONSE,
};
use nemessix_core::crypto::identity::{
    compute_machine_hint, derive_device_id, ed25519_verify_strict, group_id_from_bytes,
    verify_device_id, x25519_public_from_secret, DeviceIdentity,
};
use nemessix_core::crypto::noise_xx::{
    build_l1_prologue, l1_identity_bind_canonical, L1HandshakeInitiator, L1HandshakeResponder,
    NoiseXxHandshake, PeerRosterKey,
};
use nemessix_core::crypto::spake2::{
    build_rfc9382_transcript, compute_token_commitment, decode_and_verify_invite, derive_spake2_w,
    encode_signed_invite, redact_invite_uris, HelloAckPayload, JoinIntent, JoinMode,
    LivePairingSessionContext, MemberRole, SignedInvite, Spake2Acceptor, Spake2Initiator,
    DEVICE_CONTEXT_NONCE, PROVISION_ENVELOPE_NONCE,
};
use nemessix_core::group::roster::{
    build_and_sign_event, compile_roster, KeyRotationSpec, RevokeReason, RevokeSpec, RosterEvent,
    RosterOp,
};
use nemessix_core::sync::dedup::{OriginWatermark, OriginWatermarkStore, WatermarkVerdict};

// ============================================================================
// Typed Schema for `test-vectors/sync-v4-vectors.json` (`sync-v4-vectors.v1`)
// ============================================================================

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct SyncV4VectorFile {
    version: String,
    spec: String,
    notes: String,
    #[serde(rename = "canonical_writer_v4")]
    canonical_writer_v4: CanonicalWriterVector,
    #[serde(rename = "identity_and_machine_hint")]
    identity_and_machine_hint: IdentityAndMachineHintVector,
    #[serde(rename = "spake2_p256_pairing_v4")]
    spake2_p256_pairing_v4: Spake2PairingVector,
    #[serde(rename = "signed_invite_uri")]
    signed_invite_uri: SignedInviteVector,
    #[serde(rename = "noise_xx_l1_and_aead")]
    noise_xx_l1_and_aead: NoiseL1AeadVector,
    #[serde(rename = "l2_gsk_cek_manifest_gmk")]
    l2_gsk_cek_manifest_gmk: L2CryptoVector,
    #[serde(rename = "roster_dag_canonical")]
    roster_dag_canonical: RosterDagVector,
    #[serde(rename = "origin_watermark_v4")]
    origin_watermark_v4: OriginWatermarkVector,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct CanonicalWriterVector {
    domain: String,
    fields: CanonicalFieldsInput,
    expected: CanonicalWriterExpected,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct CanonicalFieldsInput {
    f1_u8: u8,
    f2_u16_be: u16,
    f3_u32_be: u32,
    f4_u64_be: u64,
    f5_bool: bool,
    f6_str: String,
    f7_bytes_hex: String,
    f8_opt_str_none: Option<String>,
    f9_opt_str_some: Option<String>,
    f10_sorted_str_list_input: Vec<String>,
    f11_bytes_list_hex: Vec<String>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct CanonicalWriterExpected {
    encoded_hex: String,
    encoded_base64: String,
    sha256_hex: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct DeviceIdentityVector {
    sign_secret_hex: String,
    kx_secret_hex: String,
    expected_sign_public_key_hex: String,
    expected_kx_public_key_hex: String,
    expected_device_id: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct MachineHintVector {
    fixture_only: bool,
    group_hint_key_hex: String,
    os_hardware_uuid_utf8: String,
    expected_machine_hint_hex: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct IdentityAndMachineHintVector {
    alice: DeviceIdentityVector,
    bob: DeviceIdentityVector,
    group_id_seed_hex: String,
    expected_group_id: String,
    expected_dh_shared_secret_hex: String,
    sample_sign_message_hex: String,
    expected_alice_signature_hex: String,
    machine_hint: MachineHintVector,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Spake2PairingVector {
    inputs: Spake2PairingInputs,
    expected: Spake2PairingExpected,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Spake2HelloAckInputs {
    a_group_id: String,
    nonce_a_hex: String,
    nonce_b_hex: String,
    a_roster_head_hashes: Vec<String>,
    expires_at_ms: u64,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Spake2JoinIntentInputs {
    protocol_version: u32,
    requested_role: MemberRole,
    roster_head_hashes: Vec<String>,
    expires_at_ms: u64,
    display_name: String,
    platform: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Spake2PairingInputs {
    session_id_hex: String,
    a_device_id: String,
    b_device_id: String,
    pin: String,
    x_scalar_hex: String,
    y_scalar_hex: String,
    device_context_plaintext_utf8: String,
    provision_envelope_plaintext_utf8: String,
    hello_ack: Spake2HelloAckInputs,
    join_intent: Spake2JoinIntentInputs,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Spake2PairingExpected {
    w_hex: String,
    p_a_hex: String,
    p_b_hex: String,
    k_hex: String,
    tt_hex: String,
    spake_transcript_hash_hex: String,
    ke_hex: String,
    ka_hex: String,
    confirm_b_key_hex: String,
    confirm_a_key_hex: String,
    confirm_b_hex: String,
    confirm_a_hex: String,
    handshake_aead_hex: String,
    receipt_key_hex: String,
    receipt_mac_hex: String,
    device_context_nonce_hex: String,
    device_context_ciphertext_hex: String,
    provision_envelope_nonce_hex: String,
    provision_envelope_ciphertext_hex: String,
    hello_ack_preimage_hex: String,
    hello_ack_a_sig_hex: String,
    join_intent_preimage_hex: String,
    join_intent_member_acceptance_sig_hex: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct SignedInviteVector {
    inputs: SignedInviteInputs,
    expected: SignedInviteExpected,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct SignedInviteInputs {
    version: u32,
    session_id_hex: String,
    group_id: String,
    inviter_device_id: String,
    inviter_sign_pub_hex: String,
    inviter_name: String,
    endpoints: Vec<String>,
    relay_hint: Option<String>,
    join_mode: JoinMode,
    ephemeral_join_token_hex: Option<String>,
    expires_at_ms: u64,
    verify_now_ms: u64,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct SignedInviteExpected {
    token_commitment_hex: String,
    inviter_signature_hex: String,
    uri: String,
    redacted_uri: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct NoiseL1AeadVector {
    inputs: NoiseL1Inputs,
    expected: NoiseL1Expected,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WsSampleInput {
    direction_u8: u8,
    frame_seq: u64,
    frame_type: u8,
    plaintext_utf8: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct HttpSampleInput {
    method: String,
    path: String,
    query: String,
    req_seq: u64,
    req_salt_hex: String,
    chunk_index: u32,
    req_header_sha256_hex: String,
    req_blocks_utf8: Vec<String>,
    http_status: u16,
    resp_header_sha256_hex: String,
    resp_blocks_utf8: Vec<String>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct NoiseL1Inputs {
    group_id: String,
    channel_generation: u64,
    init_static_secret_hex: String,
    init_ephemeral_secret_hex: String,
    resp_static_secret_hex: String,
    resp_ephemeral_secret_hex: String,
    init_active_key_epoch: u64,
    resp_active_key_epoch: u64,
    init_head_hashes: Vec<String>,
    resp_head_hashes: Vec<String>,
    ws_sample: WsSampleInput,
    http_sample: HttpSampleInput,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct NoiseL1Expected {
    prologue_hex: String,
    msg1_hex: String,
    h_pre2_hex: String,
    resp_identity_bind_preimage_hex: String,
    resp_identity_bind_sig_hex: String,
    msg2_hex: String,
    h_pre3_hex: String,
    init_identity_bind_preimage_hex: String,
    init_identity_bind_sig_hex: String,
    msg3_hex: String,
    final_handshake_hash_hex: String,
    ws_key_i2r_hex: String,
    ws_key_r2i_hex: String,
    http_master_key_hex: String,
    http_mac_key_hex: String,
    session_id_hex: String,
    ws_frame_nonce_hex: String,
    ws_frame_aad_hex: String,
    ws_frame_ciphertext_hex: String,
    http_req_mac_hex: String,
    http_req_key_hex: String,
    http_req_block_nonce_hex: String,
    http_req_block_aad_hex: String,
    http_req_framed_body_hex: String,
    http_resp_mac_hex: String,
    http_resp_key_hex: String,
    http_resp_framed_body_hex: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct L2CryptoVector {
    inputs: L2CryptoInputs,
    expected: L2CryptoExpected,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct L2CryptoInputs {
    group_id: String,
    new_key_epoch: u64,
    height: u64,
    parent_event_ids: Vec<String>,
    recipient_device_id: String,
    actor_device_id: String,
    gsk_hex: String,
    gsk_ephemeral_secret_hex: String,
    cek_hex: String,
    cek_nonce_hex: String,
    key_event_id: String,
    origin_device_id: String,
    event_id: String,
    event_id_16b_hex: String,
    file_idx: u32,
    chunk_idx: u32,
    chunk_plaintext_utf8: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct L2CryptoExpected {
    wrapped_gsk_ephemeral_kx_pub_hex: String,
    wrapped_gsk_aad_hex: String,
    wrapped_gsk_ciphertext_hex: String,
    cek_aad_hex: String,
    wrapped_cek_ciphertext_hex: String,
    chunk_key_hex: String,
    chunk_nonce_hex: String,
    chunk_sha256_hex: String,
    chunk_aad_hex: String,
    chunk_ciphertext_hex: String,
    gmk_hex: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RosterDagVector {
    inputs: RosterDagInputs,
    events: Vec<RosterEvent>,
    expected: RosterDagExpected,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RosterDagInputs {
    group_id: String,
    group_name: String,
    genesis_display_timestamp_ms: u64,
    genesis_gsk_hex: String,
    genesis_wrap_ephemeral_alice_hex: String,
    add_bob_display_timestamp_ms: u64,
    add_bob_gsk_hex: String,
    add_bob_wrap_ephemeral_alice_hex: String,
    add_bob_wrap_ephemeral_bob_hex: String,
    add_bob_join_intent_session_id_hex: String,
    add_bob_join_intent_nonce_a_hex: String,
    add_bob_join_intent_nonce_b_hex: String,
    add_bob_join_intent_transcript_hash_hex: String,
    add_bob_join_intent_expires_at_ms: u64,
    revoke_bob_display_timestamp_ms: u64,
    revoke_bob_gsk_hex: String,
    revoke_bob_wrap_ephemeral_alice_hex: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct RosterDagExpected {
    genesis_event_id: String,
    genesis_actor_signature_hex: String,
    add_member_event_id: String,
    add_member_actor_signature_hex: String,
    revoke_member_event_id: String,
    revoke_member_actor_signature_hex: String,
    compiled_state_hash: String,
    head_hashes: Vec<String>,
    active_key_epoch: u64,
    active_key_event_id: String,
    active_member_ids: Vec<String>,
    revoked_device_ids: Vec<String>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WatermarkStepInput {
    group_id: String,
    origin_device_id: String,
    origin_seq: u64,
    expected_verdict: WatermarkVerdict,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct WatermarkFinalEntry {
    group_id: String,
    origin_device_id: String,
    high_seq: u64,
    seen_bitmap_hex: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct OriginWatermarkVector {
    updates: Vec<WatermarkStepInput>,
    expected_entries: Vec<WatermarkFinalEntry>,
}

// ============================================================================
// Hex & Scalar Helpers
// ============================================================================

fn decode_hex_fixed<const N: usize>(s: &str) -> [u8; N] {
    let bytes = hex::decode(s).expect("valid hex");
    assert_eq!(bytes.len(), N, "hex string {s} must decode to {N} bytes");
    bytes.try_into().expect("exact length")
}

fn scalar_from_hex(s: &str) -> Scalar {
    let bytes = decode_hex_fixed::<32>(s);
    Option::<Scalar>::from(Scalar::from_repr(*FieldBytes::from_slice(&bytes)))
        .expect("canonical non-overflowing P-256 scalar")
}

fn vectors_json_path() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .join("test-vectors")
        .join("sync-v4-vectors.json")
}

fn load_vectors() -> SyncV4VectorFile {
    let raw = std::fs::read_to_string(vectors_json_path())
        .expect("crates/nemessix-core/test-vectors/sync-v4-vectors.json must exist");
    let parsed: SyncV4VectorFile =
        serde_json::from_str(&raw).expect("sync-v4-vectors.json must parse cleanly");
    assert_eq!(parsed.version, "sync-v4-vectors.v1");
    assert!(!parsed.spec.is_empty());
    assert!(!parsed.notes.is_empty());
    parsed
}

// ============================================================================
// Bit-Exact Cross-Language Test Vector Verification (All 8 Sections)
// ============================================================================

#[test]
fn vector_01_canonical_writer_v4_exact_match() {
    let v = load_vectors().canonical_writer_v4;
    let f = &v.fields;

    let mut w = CanonicalWriter::new(&v.domain);
    w.write_u8(1, f.f1_u8).unwrap();
    w.write_u16_be(2, f.f2_u16_be).unwrap();
    w.write_u32_be(3, f.f3_u32_be).unwrap();
    w.write_u64_be(4, f.f4_u64_be).unwrap();
    w.write_bool(5, f.f5_bool).unwrap();
    w.write_str(6, &f.f6_str).unwrap();
    w.write_bytes(7, &hex::decode(&f.f7_bytes_hex).unwrap())
        .unwrap();
    w.write_opt_str(8, f.f8_opt_str_none.as_deref()).unwrap();
    w.write_opt_str(9, f.f9_opt_str_some.as_deref()).unwrap();
    w.write_sorted_str_list(10, &f.f10_sorted_str_list_input)
        .unwrap();
    let bytes_list: Vec<Vec<u8>> = f
        .f11_bytes_list_hex
        .iter()
        .map(|h| hex::decode(h).unwrap())
        .collect();
    w.write_bytes_list(11, &bytes_list).unwrap();
    let encoded = w.finish();

    assert_eq!(hex::encode(&encoded), v.expected.encoded_hex);
    assert_eq!(BASE64_STANDARD.encode(&encoded), v.expected.encoded_base64);
    assert_eq!(sha256_hex(&encoded), v.expected.sha256_hex);

    // Roundtrip parse verification
    let reader = CanonicalReader::parse(&encoded, &v.domain).unwrap();
    assert_eq!(reader.field_count(), 11);
    assert_eq!(reader.get_u8(1).unwrap(), f.f1_u8);
    assert_eq!(reader.get_u32_be(3).unwrap(), f.f3_u32_be);
    assert_eq!(reader.get_u64_be(4).unwrap(), f.f4_u64_be);
    assert_eq!(reader.get_str(6).unwrap(), f.f6_str);
    assert_eq!(reader.get_opt_str(8).unwrap(), None);
    assert_eq!(reader.get_opt_str(9).unwrap(), Some(""));
    assert_eq!(
        reader.get_str_list(10).unwrap(),
        vec!["alpha".to_string(), "mid".to_string(), "zeta".to_string()]
    );
}

#[test]
fn vector_02_identity_and_machine_hint_exact_match() {
    let v = load_vectors().identity_and_machine_hint;

    let alice = DeviceIdentity::from_seeds(
        decode_hex_fixed::<32>(&v.alice.sign_secret_hex),
        decode_hex_fixed::<32>(&v.alice.kx_secret_hex),
    );
    let bob = DeviceIdentity::from_seeds(
        decode_hex_fixed::<32>(&v.bob.sign_secret_hex),
        decode_hex_fixed::<32>(&v.bob.kx_secret_hex),
    );

    assert_eq!(
        hex::encode(alice.sign_public()),
        v.alice.expected_sign_public_key_hex
    );
    assert_eq!(
        hex::encode(alice.kx_public()),
        v.alice.expected_kx_public_key_hex
    );
    assert_eq!(alice.device_id(), v.alice.expected_device_id);
    assert_eq!(alice.device_id().len(), 30);
    assert!(verify_device_id(alice.device_id(), alice.sign_public()));
    assert_eq!(derive_device_id(alice.sign_public()), alice.device_id());

    assert_eq!(
        hex::encode(bob.sign_public()),
        v.bob.expected_sign_public_key_hex
    );
    assert_eq!(hex::encode(bob.kx_public()), v.bob.expected_kx_public_key_hex);
    assert_eq!(bob.device_id(), v.bob.expected_device_id);
    assert_eq!(bob.device_id().len(), 30);
    assert!(verify_device_id(bob.device_id(), bob.sign_public()));

    let gid = group_id_from_bytes(&decode_hex_fixed::<16>(&v.group_id_seed_hex));
    assert_eq!(gid, v.expected_group_id);
    assert_eq!(gid.len(), 30);

    let dh_ab = alice.dh(bob.kx_public()).unwrap();
    let dh_ba = bob.dh(alice.kx_public()).unwrap();
    assert_eq!(*dh_ab, *dh_ba);
    assert_eq!(hex::encode(*dh_ab), v.expected_dh_shared_secret_hex);

    let msg = hex::decode(&v.sample_sign_message_hex).unwrap();
    let sig = alice.sign(&msg);
    assert_eq!(hex::encode(sig), v.expected_alice_signature_hex);
    assert!(ed25519_verify_strict(alice.sign_public(), &msg, &sig).is_ok());

    assert!(v.machine_hint.fixture_only);
    let group_hint_key = decode_hex_fixed::<32>(&v.machine_hint.group_hint_key_hex);
    let mut uuid_buf = v.machine_hint.os_hardware_uuid_utf8.as_bytes().to_vec();
    let hint = compute_machine_hint(&group_hint_key, &mut uuid_buf);
    assert!(uuid_buf.is_empty(), "osHardwareUuid must be zeroized & cleared");
    assert_eq!(hint.len(), 16);
    assert_eq!(hint, v.machine_hint.expected_machine_hint_hex);
}

#[test]
fn vector_03_spake2_p256_pairing_v4_exact_match() {
    let all = load_vectors();
    let alice = DeviceIdentity::from_seeds(
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.alice.sign_secret_hex),
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.alice.kx_secret_hex),
    );
    let bob = DeviceIdentity::from_seeds(
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.bob.sign_secret_hex),
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.bob.kx_secret_hex),
    );
    let v = all.spake2_p256_pairing_v4;
    let inp = &v.inputs;
    let exp = &v.expected;

    let session_id = decode_hex_fixed::<16>(&inp.session_id_hex);
    let w = derive_spake2_w(inp.pin.as_bytes(), &session_id, &inp.a_device_id).unwrap();
    assert_eq!(hex::encode(w.to_bytes()), exp.w_hex);

    let x = scalar_from_hex(&inp.x_scalar_hex);
    let y = scalar_from_hex(&inp.y_scalar_hex);

    let init =
        Spake2Initiator::from_scalar(w, x, session_id, &inp.b_device_id, &inp.a_device_id).unwrap();
    let acc =
        Spake2Acceptor::from_scalar(w, y, session_id, &inp.b_device_id, &inp.a_device_id).unwrap();

    let pa = *init.public_share();
    let pb = *acc.public_share();
    assert_eq!(hex::encode(pa), exp.p_a_hex);
    assert_eq!(hex::encode(pb), exp.p_b_hex);

    let k_init = init.compute_shared_point(&pb).unwrap();
    let k_acc = acc.compute_shared_point(&pa).unwrap();
    assert_eq!(k_init, k_acc);
    assert_eq!(hex::encode(k_init), exp.k_hex);

    let tt = build_rfc9382_transcript(
        inp.b_device_id.as_bytes(),
        inp.a_device_id.as_bytes(),
        &pa,
        &pb,
        &k_init,
        &w.to_bytes(),
    );
    assert_eq!(hex::encode(&tt), exp.tt_hex);

    let keys_b = init.finish(&pb).unwrap();
    let keys_a = acc.finish(&pa).unwrap();

    assert_eq!(
        hex::encode(keys_b.spake_transcript_hash()),
        exp.spake_transcript_hash_hex
    );
    assert_eq!(keys_a.spake_transcript_hash(), keys_b.spake_transcript_hash());
    assert_eq!(hex::encode(keys_b.ke()), exp.ke_hex);
    assert_eq!(hex::encode(keys_b.ka()), exp.ka_hex);
    assert_eq!(hex::encode(keys_b.confirm_b_key()), exp.confirm_b_key_hex);
    assert_eq!(hex::encode(keys_b.confirm_a_key()), exp.confirm_a_key_hex);
    assert_eq!(hex::encode(keys_b.confirm_b()), exp.confirm_b_hex);
    assert_eq!(hex::encode(keys_b.confirm_a()), exp.confirm_a_hex);
    assert_eq!(
        hex::encode(keys_b.handshake_aead_key()),
        exp.handshake_aead_hex
    );
    assert_eq!(hex::encode(keys_b.receipt_key()), exp.receipt_key_hex);
    assert_eq!(hex::encode(keys_b.receipt_mac()), exp.receipt_mac_hex);

    assert!(keys_a.verify_confirm_b(keys_b.confirm_b()).is_ok());
    assert!(keys_b.verify_confirm_a(keys_a.confirm_a()).is_ok());
    assert!(keys_a.verify_receipt_mac(keys_b.receipt_mac()).is_ok());

    // DeviceContext (nonce 0x01 || 0^11) & ProvisionEnvelope (nonce 0x02 || 0^11)
    assert_eq!(hex::encode(DEVICE_CONTEXT_NONCE), exp.device_context_nonce_hex);
    assert_eq!(
        hex::encode(PROVISION_ENVELOPE_NONCE),
        exp.provision_envelope_nonce_hex
    );
    let ctx_ct = keys_b
        .encrypt_device_context(&session_id, inp.device_context_plaintext_utf8.as_bytes())
        .unwrap();
    assert_eq!(hex::encode(&ctx_ct), exp.device_context_ciphertext_hex);
    let ctx_pt = keys_a.decrypt_device_context(&session_id, &ctx_ct).unwrap();
    assert_eq!(ctx_pt, inp.device_context_plaintext_utf8.as_bytes());

    let prov_ct = keys_a
        .encrypt_provision_envelope(
            &session_id,
            inp.provision_envelope_plaintext_utf8.as_bytes(),
        )
        .unwrap();
    assert_eq!(hex::encode(&prov_ct), exp.provision_envelope_ciphertext_hex);
    let prov_pt = keys_b
        .decrypt_provision_envelope(&session_id, &prov_ct)
        .unwrap();
    assert_eq!(prov_pt, inp.provision_envelope_plaintext_utf8.as_bytes());

    // HelloAck A_sig
    let nonce_a = decode_hex_fixed::<16>(&inp.hello_ack.nonce_a_hex);
    let nonce_b = decode_hex_fixed::<16>(&inp.hello_ack.nonce_b_hex);
    let hello_ack = HelloAckPayload {
        session_id,
        a_device_id: inp.a_device_id.clone(),
        a_group_id: inp.hello_ack.a_group_id.clone(),
        a_kx_pub: *alice.kx_public(),
        p_b: pb.to_vec(),
        nonce_a,
        nonce_b,
        b_device_id: inp.b_device_id.clone(),
        b_sign_pub: *bob.sign_public(),
        b_kx_pub: *bob.kx_public(),
        p_a: pa.to_vec(),
        a_roster_head_hashes: inp.hello_ack.a_roster_head_hashes.clone(),
        expires_at_ms: inp.hello_ack.expires_at_ms,
    };
    assert_eq!(
        hex::encode(hello_ack.canonical_bytes()),
        exp.hello_ack_preimage_hex
    );
    let a_sig = hello_ack.sign(alice.sign_secret());
    assert_eq!(hex::encode(a_sig), exp.hello_ack_a_sig_hex);
    assert!(hello_ack.verify(alice.sign_public(), &a_sig).is_ok());

    // JoinIntent bound to spakeTranscriptHash
    let mut ji = JoinIntent {
        protocol_version: inp.join_intent.protocol_version,
        group_id: inp.hello_ack.a_group_id.clone(),
        inviter_device_id: inp.a_device_id.clone(),
        inviter_sign_pub: *alice.sign_public(),
        target_device_id: inp.b_device_id.clone(),
        target_sign_pub: *bob.sign_public(),
        target_kx_pub: *bob.kx_public(),
        requested_role: inp.join_intent.requested_role,
        session_id,
        nonce_a,
        nonce_b,
        spake_transcript_hash: *keys_b.spake_transcript_hash(),
        roster_head_hashes: inp.join_intent.roster_head_hashes.clone(),
        expires_at_ms: inp.join_intent.expires_at_ms,
        display_name: inp.join_intent.display_name.clone(),
        platform: inp.join_intent.platform.clone(),
        member_acceptance_sig: Vec::new(),
    };
    assert_eq!(
        hex::encode(ji.canonical_bytes().unwrap()),
        exp.join_intent_preimage_hex
    );
    ji.sign(bob.sign_secret()).unwrap();
    assert_eq!(
        hex::encode(&ji.member_acceptance_sig),
        exp.join_intent_member_acceptance_sig_hex
    );
    assert!(ji.verify_historical_signature_only().is_ok());
    let live_ctx = LivePairingSessionContext {
        expected_group_id: &inp.hello_ack.a_group_id,
        expected_inviter_device_id: &inp.a_device_id,
        expected_inviter_sign_pub: alice.sign_public(),
        expected_session_id: &session_id,
        expected_nonce_a: &nonce_a,
        expected_nonce_b: &nonce_b,
        expected_spake_transcript_hash: keys_b.spake_transcript_hash(),
        now_ms: inp.join_intent.expires_at_ms,
    };
    assert!(ji.verify_against_session(&live_ctx).is_ok());

    // Also verify live random-scalar SPAKE2 constructors (`Result<_, Spake2Error>`)
    let live_init = Spake2Initiator::new(
        inp.pin.as_bytes(),
        session_id,
        &inp.b_device_id,
        &inp.a_device_id,
    )
    .unwrap();
    let live_acc = Spake2Acceptor::new(
        inp.pin.as_bytes(),
        session_id,
        &inp.b_device_id,
        &inp.a_device_id,
    )
    .unwrap();
    let live_pa = *live_init.public_share();
    let live_pb = *live_acc.public_share();
    let live_kb = live_init.finish(&live_pb).unwrap();
    let live_ka = live_acc.finish(&live_pa).unwrap();
    assert_eq!(
        live_ka.spake_transcript_hash(),
        live_kb.spake_transcript_hash()
    );
    assert!(live_ka.verify_confirm_b(live_kb.confirm_b()).is_ok());
    assert!(live_kb.verify_confirm_a(live_ka.confirm_a()).is_ok());
}

#[test]
fn vector_04_signed_invite_uri_exact_match() {
    let all = load_vectors();
    let alice = DeviceIdentity::from_seeds(
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.alice.sign_secret_hex),
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.alice.kx_secret_hex),
    );
    let v = all.signed_invite_uri;
    let inp = &v.inputs;
    let exp = &v.expected;

    let session_id = decode_hex_fixed::<16>(&inp.session_id_hex);
    let token = decode_hex_fixed::<16>(inp.ephemeral_join_token_hex.as_ref().unwrap());
    let commitment = compute_token_commitment(&session_id, &token);
    assert_eq!(hex::encode(commitment), exp.token_commitment_hex);

    let invite = SignedInvite {
        version: inp.version,
        session_id,
        group_id: inp.group_id.clone(),
        inviter_device_id: inp.inviter_device_id.clone(),
        inviter_sign_pub: decode_hex_fixed::<32>(&inp.inviter_sign_pub_hex),
        inviter_name: inp.inviter_name.clone(),
        endpoints: inp.endpoints.clone(),
        relay_hint: inp.relay_hint.clone(),
        join_mode: inp.join_mode,
        token_commitment: Some(commitment),
        expires_at_ms: inp.expires_at_ms,
        inviter_signature: Vec::new(),
        ephemeral_join_token: Some(token),
    };

    let uri = encode_signed_invite(&invite, alice.sign_secret()).unwrap();
    assert_eq!(uri, exp.uri);
    assert_eq!(redact_invite_uris(&uri), exp.redacted_uri);

    let decoded = decode_and_verify_invite(&uri, inp.verify_now_ms).unwrap();
    assert_eq!(hex::encode(&decoded.inviter_signature), exp.inviter_signature_hex);
    assert_eq!(decoded.token_commitment, Some(commitment));
    assert_eq!(decoded.ephemeral_join_token, Some(token));
}

#[test]
fn vector_05_noise_xx_l1_and_aead_exact_match() {
    let all = load_vectors();
    let alice = DeviceIdentity::from_seeds(
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.alice.sign_secret_hex),
        decode_hex_fixed::<32>(&all.noise_xx_l1_and_aead.inputs.init_static_secret_hex),
    );
    let bob = DeviceIdentity::from_seeds(
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.bob.sign_secret_hex),
        decode_hex_fixed::<32>(&all.noise_xx_l1_and_aead.inputs.resp_static_secret_hex),
    );
    let v = all.noise_xx_l1_and_aead;
    let inp = &v.inputs;
    let exp = &v.expected;

    let prologue = build_l1_prologue(&inp.group_id, inp.channel_generation);
    assert_eq!(hex::encode(&prologue), exp.prologue_hex);

    let roster_lookup = |dev_id: &str| -> Option<PeerRosterKey> {
        if dev_id == alice.device_id() {
            Some(PeerRosterKey {
                sign_public: *alice.sign_public(),
                kx_public: *alice.kx_public(),
            })
        } else if dev_id == bob.device_id() {
            Some(PeerRosterKey {
                sign_public: *bob.sign_public(),
                kx_public: *bob.kx_public(),
            })
        } else {
            None
        }
    };

    let mut init = L1HandshakeInitiator::new_with_ephemeral(
        alice.clone(),
        decode_hex_fixed::<32>(&inp.init_ephemeral_secret_hex),
        &inp.group_id,
        inp.channel_generation,
        inp.init_active_key_epoch,
        inp.init_head_hashes.clone(),
    );
    let mut resp = L1HandshakeResponder::new_with_ephemeral(
        bob.clone(),
        decode_hex_fixed::<32>(&inp.resp_ephemeral_secret_hex),
        &inp.group_id,
        inp.channel_generation,
        inp.resp_active_key_epoch,
        inp.resp_head_hashes.clone(),
    );

    let msg1 = init.write_msg1().unwrap();
    assert_eq!(hex::encode(&msg1), exp.msg1_hex);

    let msg2 = resp.process_msg1_and_write_msg2(&msg1).unwrap();
    assert_eq!(hex::encode(&msg2), exp.msg2_hex);

    let (msg3, init_done) = init
        .process_msg2_and_write_msg3(&msg2, roster_lookup)
        .unwrap();
    assert_eq!(hex::encode(&msg3), exp.msg3_hex);

    let resp_done = resp.process_msg3(&msg3, roster_lookup).unwrap();

    assert_eq!(hex::encode(init_done.h_pre2), exp.h_pre2_hex);
    assert_eq!(hex::encode(resp_done.h_pre2), exp.h_pre2_hex);
    assert_eq!(hex::encode(init_done.h_pre3), exp.h_pre3_hex);
    assert_eq!(hex::encode(resp_done.h_pre3), exp.h_pre3_hex);

    let resp_bind_pre = l1_identity_bind_canonical(
        &init_done.h_pre2,
        &inp.group_id,
        bob.device_id(),
        bob.kx_public(),
        inp.channel_generation,
    );
    let init_bind_pre = l1_identity_bind_canonical(
        &resp_done.h_pre3,
        &inp.group_id,
        alice.device_id(),
        alice.kx_public(),
        inp.channel_generation,
    );
    assert_eq!(
        hex::encode(&resp_bind_pre),
        exp.resp_identity_bind_preimage_hex
    );
    assert_eq!(
        hex::encode(&init_done.peer_bind.ed25519_sig),
        exp.resp_identity_bind_sig_hex
    );
    assert_eq!(
        hex::encode(&init_bind_pre),
        exp.init_identity_bind_preimage_hex
    );
    assert_eq!(
        hex::encode(&resp_done.peer_bind.ed25519_sig),
        exp.init_identity_bind_sig_hex
    );

    let sk = &init_done.session_keys;
    let rk = &resp_done.session_keys;
    assert_eq!(sk.final_handshake_hash, rk.final_handshake_hash);
    assert_eq!(sk.ws_key_i2r, rk.ws_key_i2r);
    assert_eq!(sk.ws_key_r2i, rk.ws_key_r2i);
    assert_eq!(sk.http_master_key, rk.http_master_key);
    assert_eq!(sk.http_mac_key, rk.http_mac_key);
    assert_eq!(sk.session_id, rk.session_id);

    assert_eq!(
        hex::encode(sk.final_handshake_hash),
        exp.final_handshake_hash_hex
    );
    assert_eq!(hex::encode(sk.ws_key_i2r), exp.ws_key_i2r_hex);
    assert_eq!(hex::encode(sk.ws_key_r2i), exp.ws_key_r2i_hex);
    assert_eq!(hex::encode(sk.http_master_key), exp.http_master_key_hex);
    assert_eq!(hex::encode(sk.http_mac_key), exp.http_mac_key_hex);
    assert_eq!(hex::encode(sk.session_id), exp.session_id_hex);

    // WS frame sample
    let dir = match inp.ws_sample.direction_u8 {
        1 => WsDirection::InitiatorToResponder,
        2 => WsDirection::ResponderToInitiator,
        other => panic!("unexpected ws direction {other}"),
    };
    let ws_nonce = nemessix_core::crypto::aead::ws_frame_nonce(
        dir,
        inp.channel_generation,
        inp.ws_sample.frame_seq,
    );
    let ws_aad = nemessix_core::crypto::aead::ws_frame_aad(
        &inp.group_id,
        &sk.session_id,
        inp.channel_generation,
        dir,
        inp.ws_sample.frame_seq,
        inp.ws_sample.frame_type,
    );
    let ws_ct = seal_ws_frame(
        &sk.ws_key_i2r,
        &inp.group_id,
        &sk.session_id,
        inp.channel_generation,
        dir,
        inp.ws_sample.frame_seq,
        inp.ws_sample.frame_type,
        inp.ws_sample.plaintext_utf8.as_bytes(),
    )
    .unwrap();
    assert_eq!(hex::encode(ws_nonce), exp.ws_frame_nonce_hex);
    assert_eq!(hex::encode(&ws_aad), exp.ws_frame_aad_hex);
    assert_eq!(hex::encode(&ws_ct), exp.ws_frame_ciphertext_hex);
    let ws_pt = open_ws_frame(
        &rk.ws_key_i2r,
        &inp.group_id,
        &rk.session_id,
        inp.channel_generation,
        dir,
        inp.ws_sample.frame_seq,
        inp.ws_sample.frame_type,
        &ws_ct,
    )
    .unwrap();
    assert_eq!(ws_pt, inp.ws_sample.plaintext_utf8.as_bytes());

    // HTTP request & response sample
    let hs = &inp.http_sample;
    let req_salt = decode_hex_fixed::<16>(&hs.req_salt_hex);
    let req_hdr_sha = decode_hex_fixed::<32>(&hs.req_header_sha256_hex);
    let resp_hdr_sha = decode_hex_fixed::<32>(&hs.resp_header_sha256_hex);

    let req_mac = compute_http_req_mac(
        &sk.http_mac_key,
        &hs.method,
        &hs.path,
        &hs.query,
        &sk.session_id,
        inp.channel_generation,
        hs.req_seq,
        &req_salt,
        &req_hdr_sha,
    );
    assert_eq!(hex::encode(req_mac), exp.http_req_mac_hex);
    assert!(verify_http_req_mac(
        &rk.http_mac_key,
        &hs.method,
        &hs.path,
        &hs.query,
        &rk.session_id,
        inp.channel_generation,
        hs.req_seq,
        &req_salt,
        &req_hdr_sha,
        &req_mac,
    )
    .is_ok());

    let req_key = derive_http_req_key(&sk.http_master_key, &req_salt, HTTP_DIR_REQUEST, hs.req_seq);
    assert_eq!(hex::encode(*req_key), exp.http_req_key_hex);
    assert_eq!(
        hex::encode(http_block_nonce(HTTP_DIR_REQUEST, 0, hs.chunk_index)),
        exp.http_req_block_nonce_hex
    );
    assert_eq!(
        hex::encode(http_block_aad(
            &inp.group_id,
            &sk.session_id,
            inp.channel_generation,
            HTTP_DIR_REQUEST,
            hs.req_seq,
            &hs.method,
            &hs.path,
            0,
            hs.chunk_index,
            0x01,
        )),
        exp.http_req_block_aad_hex
    );
    let req_ctx = HttpBlockContext {
        group_id: &inp.group_id,
        session_id: &sk.session_id,
        channel_gen: inp.channel_generation,
        direction_u8: HTTP_DIR_REQUEST,
        req_seq: hs.req_seq,
        method: &hs.method,
        path: &hs.path,
        chunk_index: hs.chunk_index,
    };
    let req_slices: Vec<&[u8]> = hs.req_blocks_utf8.iter().map(|s| s.as_bytes()).collect();
    let req_framed = seal_http_stream_blocks(&req_key, &req_ctx, &req_slices).unwrap();
    assert_eq!(hex::encode(&req_framed), exp.http_req_framed_body_hex);
    let req_opened = open_http_stream_blocks(&req_key, &req_ctx, &req_framed).unwrap();
    assert_eq!(req_opened, hs.req_blocks_utf8.concat().as_bytes());

    let resp_mac = compute_http_resp_mac(
        &rk.http_mac_key,
        hs.http_status,
        &rk.session_id,
        inp.channel_generation,
        hs.req_seq,
        &req_salt,
        &resp_hdr_sha,
    );
    assert_eq!(hex::encode(resp_mac), exp.http_resp_mac_hex);
    assert!(verify_http_resp_mac(
        &sk.http_mac_key,
        hs.http_status,
        &sk.session_id,
        inp.channel_generation,
        hs.req_seq,
        &req_salt,
        &resp_hdr_sha,
        &resp_mac,
    )
    .is_ok());

    let resp_key =
        derive_http_req_key(&rk.http_master_key, &req_salt, HTTP_DIR_RESPONSE, hs.req_seq);
    assert_eq!(hex::encode(*resp_key), exp.http_resp_key_hex);
    let resp_ctx = HttpBlockContext {
        group_id: &inp.group_id,
        session_id: &rk.session_id,
        channel_gen: inp.channel_generation,
        direction_u8: HTTP_DIR_RESPONSE,
        req_seq: hs.req_seq,
        method: &hs.method,
        path: &hs.path,
        chunk_index: hs.chunk_index,
    };
    let resp_slices: Vec<&[u8]> = hs.resp_blocks_utf8.iter().map(|s| s.as_bytes()).collect();
    let resp_framed = seal_http_stream_blocks(&resp_key, &resp_ctx, &resp_slices).unwrap();
    assert_eq!(hex::encode(&resp_framed), exp.http_resp_framed_body_hex);

    let opened_resp = verify_and_open_http_response(
        &sk.http_master_key,
        &sk.http_mac_key,
        &HttpRequestMeta {
            group_id: &inp.group_id,
            session_id: sk.session_id,
            channel_gen: inp.channel_generation,
            req_seq: hs.req_seq,
            req_salt,
            method: &hs.method,
            path: &hs.path,
            chunk_index: hs.chunk_index,
        },
        &HttpResponseEnvelope {
            http_status: hs.http_status,
            session_id: sk.session_id,
            channel_gen: inp.channel_generation,
            req_seq: hs.req_seq,
            req_salt,
            resp_header_sha256: resp_hdr_sha,
            resp_mac,
            framed_body: &resp_framed,
        },
    )
    .unwrap();
    assert_eq!(opened_resp, hs.resp_blocks_utf8.concat().as_bytes());
}

#[test]
fn vector_06_l2_gsk_cek_manifest_gmk_exact_match() {
    let all = load_vectors();
    let bob = DeviceIdentity::from_seeds(
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.bob.sign_secret_hex),
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.bob.kx_secret_hex),
    );
    let v = all.l2_gsk_cek_manifest_gmk;
    let inp = &v.inputs;
    let exp = &v.expected;

    let gsk = decode_hex_fixed::<32>(&inp.gsk_hex);
    let ek = decode_hex_fixed::<32>(&inp.gsk_ephemeral_secret_hex);
    let aad = gsk_wrap_aad(
        &inp.group_id,
        inp.new_key_epoch,
        inp.height,
        &inp.parent_event_ids,
        &inp.recipient_device_id,
        &inp.actor_device_id,
    );
    assert_eq!(hex::encode(&aad), exp.wrapped_gsk_aad_hex);

    let wrapped = wrap_gsk_for_recipient_with_ephemeral(
        &inp.group_id,
        inp.new_key_epoch,
        inp.height,
        &inp.parent_event_ids,
        &inp.recipient_device_id,
        bob.kx_public(),
        &inp.actor_device_id,
        &gsk,
        &ek,
    )
    .unwrap();
    assert_eq!(wrapped.ciphertext.len(), 48);
    assert_eq!(
        hex::encode(wrapped.ephemeral_kx_pub),
        exp.wrapped_gsk_ephemeral_kx_pub_hex
    );
    assert_eq!(hex::encode(&wrapped.ciphertext), exp.wrapped_gsk_ciphertext_hex);

    let unwrapped_gsk = unwrap_gsk_for_recipient(
        &inp.group_id,
        inp.new_key_epoch,
        inp.height,
        &inp.parent_event_ids,
        &inp.recipient_device_id,
        bob.kx_secret(),
        &inp.actor_device_id,
        &WrappedGskEntry {
            ephemeral_kx_pub: wrapped.ephemeral_kx_pub,
            ciphertext: wrapped.ciphertext.clone(),
        },
    )
    .unwrap();
    assert_eq!(*unwrapped_gsk, gsk);

    // CEK wrap with (keyEpoch, keyEventId) AAD
    let cek = decode_hex_fixed::<32>(&inp.cek_hex);
    let cek_nonce = decode_hex_fixed::<12>(&inp.cek_nonce_hex);
    let cek_aad = cek_wrap_aad(
        &inp.group_id,
        inp.new_key_epoch,
        &inp.key_event_id,
        &inp.origin_device_id,
        &inp.event_id,
    );
    assert_eq!(hex::encode(&cek_aad), exp.cek_aad_hex);

    let wrapped_cek = wrap_cek_with_nonce(
        &gsk,
        &cek,
        &cek_nonce,
        &inp.group_id,
        inp.new_key_epoch,
        &inp.key_event_id,
        &inp.origin_device_id,
        &inp.event_id,
    )
    .unwrap();
    assert_eq!(wrapped_cek.ciphertext.len(), 48);
    assert_eq!(hex::encode(&wrapped_cek.ciphertext), exp.wrapped_cek_ciphertext_hex);
    let unwrapped_cek = unwrap_cek(
        &gsk,
        &WrappedCek {
            nonce: cek_nonce,
            ciphertext: wrapped_cek.ciphertext.clone(),
        },
        &inp.group_id,
        inp.new_key_epoch,
        &inp.key_event_id,
        &inp.origin_device_id,
        &inp.event_id,
    )
    .unwrap();
    assert_eq!(*unwrapped_cek, cek);

    // ContentManifest chunk encryption & decryption
    let event_id_16b = decode_hex_fixed::<16>(&inp.event_id_16b_hex);
    let chunk_key = derive_chunk_key(&event_id_16b, &cek, inp.file_idx, inp.chunk_idx);
    let chunk_nonce = manifest_chunk_nonce(inp.file_idx, inp.chunk_idx);
    let (chunk_ct, chunk_sha) = seal_manifest_chunk(
        &event_id_16b,
        &cek,
        &inp.group_id,
        &inp.event_id,
        inp.file_idx,
        inp.chunk_idx,
        inp.chunk_plaintext_utf8.as_bytes(),
    )
    .unwrap();
    let chunk_aad = manifest_chunk_aad(
        &inp.group_id,
        &inp.event_id,
        inp.file_idx,
        inp.chunk_idx,
        &chunk_sha,
    );
    assert_eq!(hex::encode(*chunk_key), exp.chunk_key_hex);
    assert_eq!(hex::encode(chunk_nonce), exp.chunk_nonce_hex);
    assert_eq!(hex::encode(chunk_sha), exp.chunk_sha256_hex);
    assert_eq!(hex::encode(&chunk_aad), exp.chunk_aad_hex);
    assert_eq!(hex::encode(&chunk_ct), exp.chunk_ciphertext_hex);

    let opened_chunk = open_manifest_chunk(
        &event_id_16b,
        &cek,
        &inp.group_id,
        &inp.event_id,
        inp.file_idx,
        inp.chunk_idx,
        &chunk_sha,
        &chunk_ct,
    )
    .unwrap();
    assert_eq!(opened_chunk, inp.chunk_plaintext_utf8.as_bytes());

    // GMK derivation
    let gmk = derive_gmk(&inp.group_id, &inp.key_event_id, &gsk);
    assert_eq!(hex::encode(*gmk), exp.gmk_hex);
}

#[test]
fn vector_07_roster_dag_canonical_exact_match() {
    let all = load_vectors();
    let alice = DeviceIdentity::from_seeds(
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.alice.sign_secret_hex),
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.alice.kx_secret_hex),
    );
    let bob = DeviceIdentity::from_seeds(
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.bob.sign_secret_hex),
        decode_hex_fixed::<32>(&all.identity_and_machine_hint.bob.kx_secret_hex),
    );
    let v = all.roster_dag_canonical;
    let inp = &v.inputs;
    let exp = &v.expected;

    let mut gen_wrapped = BTreeMap::new();
    gen_wrapped.insert(
        alice.device_id().to_string(),
        wrap_gsk_for_recipient_with_ephemeral(
            &inp.group_id,
            1,
            1,
            &[],
            alice.device_id(),
            alice.kx_public(),
            alice.device_id(),
            &decode_hex_fixed::<32>(&inp.genesis_gsk_hex),
            &decode_hex_fixed::<32>(&inp.genesis_wrap_ephemeral_alice_hex),
        )
        .unwrap(),
    );
    let e_genesis = build_and_sign_event(
        &inp.group_id,
        1,
        vec![],
        alice.device_id(),
        alice.sign_secret(),
        inp.genesis_display_timestamp_ms,
        RosterOp::Genesis {
            group_name: inp.group_name.clone(),
            creator_display_name: "Alice".to_string(),
            creator_platform: "MACOS".to_string(),
            creator_sign_pub: *alice.sign_public(),
            creator_kx_pub: *alice.kx_public(),
            computed_machine_hint: None,
            key_rotation: KeyRotationSpec {
                wrap_version: 1,
                new_key_epoch: 1,
                wrapped_gsk_by_device: gen_wrapped,
            },
        },
    )
    .unwrap();
    assert_eq!(e_genesis.event_id, exp.genesis_event_id);
    assert_eq!(
        hex::encode(&e_genesis.actor_signature),
        exp.genesis_actor_signature_hex
    );

    let add_parents = vec![e_genesis.event_id.clone()];
    let add_gsk = decode_hex_fixed::<32>(&inp.add_bob_gsk_hex);
    let mut add_wrapped = BTreeMap::new();
    add_wrapped.insert(
        alice.device_id().to_string(),
        wrap_gsk_for_recipient_with_ephemeral(
            &inp.group_id,
            2,
            2,
            &add_parents,
            alice.device_id(),
            alice.kx_public(),
            alice.device_id(),
            &add_gsk,
            &decode_hex_fixed::<32>(&inp.add_bob_wrap_ephemeral_alice_hex),
        )
        .unwrap(),
    );
    add_wrapped.insert(
        bob.device_id().to_string(),
        wrap_gsk_for_recipient_with_ephemeral(
            &inp.group_id,
            2,
            2,
            &add_parents,
            bob.device_id(),
            bob.kx_public(),
            alice.device_id(),
            &add_gsk,
            &decode_hex_fixed::<32>(&inp.add_bob_wrap_ephemeral_bob_hex),
        )
        .unwrap(),
    );
    let mut ji_bob = JoinIntent {
        protocol_version: 4,
        group_id: inp.group_id.clone(),
        inviter_device_id: alice.device_id().to_string(),
        inviter_sign_pub: *alice.sign_public(),
        target_device_id: bob.device_id().to_string(),
        target_sign_pub: *bob.sign_public(),
        target_kx_pub: *bob.kx_public(),
        requested_role: MemberRole::Admin,
        session_id: decode_hex_fixed::<16>(&inp.add_bob_join_intent_session_id_hex),
        nonce_a: decode_hex_fixed::<16>(&inp.add_bob_join_intent_nonce_a_hex),
        nonce_b: decode_hex_fixed::<16>(&inp.add_bob_join_intent_nonce_b_hex),
        spake_transcript_hash: decode_hex_fixed::<32>(&inp.add_bob_join_intent_transcript_hash_hex),
        roster_head_hashes: add_parents.clone(),
        expires_at_ms: inp.add_bob_join_intent_expires_at_ms,
        display_name: "Bob".to_string(),
        platform: "WINDOWS".to_string(),
        member_acceptance_sig: Vec::new(),
    };
    ji_bob.sign(bob.sign_secret()).unwrap();
    let e_add_bob = build_and_sign_event(
        &inp.group_id,
        2,
        add_parents,
        alice.device_id(),
        alice.sign_secret(),
        inp.add_bob_display_timestamp_ms,
        RosterOp::AddMember {
            join_intent: ji_bob,
            computed_machine_hint: None,
            key_rotation: Some(KeyRotationSpec {
                wrap_version: 1,
                new_key_epoch: 2,
                wrapped_gsk_by_device: add_wrapped,
            }),
        },
    )
    .unwrap();
    assert_eq!(e_add_bob.event_id, exp.add_member_event_id);
    assert_eq!(
        hex::encode(&e_add_bob.actor_signature),
        exp.add_member_actor_signature_hex
    );

    let rev_parents = vec![e_add_bob.event_id.clone()];
    let mut rev_wrapped = BTreeMap::new();
    rev_wrapped.insert(
        alice.device_id().to_string(),
        wrap_gsk_for_recipient_with_ephemeral(
            &inp.group_id,
            3,
            3,
            &rev_parents,
            alice.device_id(),
            alice.kx_public(),
            alice.device_id(),
            &decode_hex_fixed::<32>(&inp.revoke_bob_gsk_hex),
            &decode_hex_fixed::<32>(&inp.revoke_bob_wrap_ephemeral_alice_hex),
        )
        .unwrap(),
    );
    let e_revoke_bob = build_and_sign_event(
        &inp.group_id,
        3,
        rev_parents,
        alice.device_id(),
        alice.sign_secret(),
        inp.revoke_bob_display_timestamp_ms,
        RosterOp::RevokeMember {
            revoke_spec: RevokeSpec {
                target_device_id: bob.device_id().to_string(),
                reason: RevokeReason::Compromised,
                replacement_device_id: None,
            },
            key_rotation: KeyRotationSpec {
                wrap_version: 1,
                new_key_epoch: 3,
                wrapped_gsk_by_device: rev_wrapped,
            },
        },
    )
    .unwrap();
    assert_eq!(e_revoke_bob.event_id, exp.revoke_member_event_id);
    assert_eq!(
        hex::encode(&e_revoke_bob.actor_signature),
        exp.revoke_member_actor_signature_hex
    );

    let constructed_events = vec![e_genesis.clone(), e_add_bob.clone(), e_revoke_bob.clone()];
    assert_eq!(
        v.events, constructed_events,
        "roster_dag_canonical.events in sync-v4-vectors.json must match freshly constructed [genesis, add_bob, revoke_bob]"
    );

    // Verify order-invariance: forward JSON vector events AND reverse delivery order yield bit-identical CompiledRoster!
    let compiled_from_json = compile_roster(&v.events).unwrap();
    let compiled = compile_roster(&[e_revoke_bob, e_add_bob, e_genesis]).unwrap();
    assert_eq!(compiled_from_json, compiled);
    assert_eq!(compiled.compiled_state_hash, exp.compiled_state_hash);
    assert_eq!(compiled.head_hashes, exp.head_hashes);
    assert_eq!(compiled.active_key_epoch, exp.active_key_epoch);
    assert_eq!(compiled.active_key_event_id, exp.active_key_event_id);
    assert_eq!(
        compiled
            .members
            .iter()
            .map(|m| m.device_id.clone())
            .collect::<Vec<_>>(),
        exp.active_member_ids
    );
    assert_eq!(
        compiled
            .revoked
            .iter()
            .map(|r| r.device_id.clone())
            .collect::<Vec<_>>(),
        exp.revoked_device_ids
    );
}

#[test]
fn vector_08_origin_watermark_v4_exact_match() {
    let v = load_vectors().origin_watermark_v4;
    let mut store = OriginWatermarkStore::new();

    for (idx, step) in v.updates.iter().enumerate() {
        let actual = store.check_and_advance(&step.group_id, &step.origin_device_id, step.origin_seq);
        assert_eq!(
            actual, step.expected_verdict,
            "watermark step {idx} ({}, {}, seq={}) verdict mismatch",
            step.group_id, step.origin_device_id, step.origin_seq
        );
    }

    assert_eq!(store.len(), v.expected_entries.len());
    let mut restored_store = OriginWatermarkStore::new();
    for entry in &v.expected_entries {
        let wm = store
            .get(&entry.group_id, &entry.origin_device_id)
            .expect("expected watermark entry must exist");
        assert_eq!(wm.high_seq, entry.high_seq);
        let be = wm.bitmap_to_be_bytes();
        assert_eq!(hex::encode(be), entry.seen_bitmap_hex);

        // Verify exact 32-byte roundtrip restore and store invariant restoration
        let restored = OriginWatermark::from_high_seq_and_be_bytes(entry.high_seq, be);
        assert_eq!(restored, *wm);
        restored_store
            .restore(&entry.group_id, &entry.origin_device_id, restored)
            .unwrap();
        assert_eq!(
            restored_store.get(&entry.group_id, &entry.origin_device_id),
            Some(&restored)
        );
    }
}

// ============================================================================
// Official External Standards Conformance Integration Tests
// ============================================================================

#[test]
fn rfc9382_official_spake2_p256_appendix_b_integration() {
    struct Rfc9382Vector {
        id_a: &'static str,
        id_b: &'static str,
        w: &'static str,
        x: &'static str,
        pa: &'static str,
        y: &'static str,
        pb: &'static str,
        k: &'static str,
        tt: &'static str,
        hash_tt: &'static str,
        ke: &'static str,
        ka: &'static str,
    }

    let vectors = [
        Rfc9382Vector {
            id_a: "server",
            id_b: "client",
            w: "2ee57912099d31560b3a44b1184b9b4866e904c49d12ac5042c97dca461b1a5f",
            x: "43dd0fd7215bdcb482879fca3220c6a968e66d70b1356cac18bb26c84a78d729",
            pa: "04a56fa807caaa53a4d28dbb9853b9815c61a411118a6fe516a8798434751470f9010153ac33d0d5f2047ffdb1a3e42c9b4e6be662766e1eeb4116988ede5f912c",
            y: "dcb60106f276b02606d8ef0a328c02e4b629f84f89786af5befb0bc75b6e66be",
            pb: "0406557e482bd03097ad0cbaa5df82115460d951e3451962f1eaf4367a420676d09857ccbc522686c83d1852abfa8ed6e4a1155cf8f1543ceca528afb591a1e0b7",
            k: "0412af7e89717850671913e6b469ace67bd90a4df8ce45c2af19010175e37eed69f75897996d539356e2fa6a406d528501f907e04d97515fbe83db277b715d3325",
            tt: "06000000000000007365727665720600000000000000636c69656e74410000000000000004a56fa807caaa53a4d28dbb9853b9815c61a411118a6fe516a8798434751470f9010153ac33d0d5f2047ffdb1a3e42c9b4e6be662766e1eeb4116988ede5f912c41000000000000000406557e482bd03097ad0cbaa5df82115460d951e3451962f1eaf4367a420676d09857ccbc522686c83d1852abfa8ed6e4a1155cf8f1543ceca528afb591a1e0b741000000000000000412af7e89717850671913e6b469ace67bd90a4df8ce45c2af19010175e37eed69f75897996d539356e2fa6a406d528501f907e04d97515fbe83db277b715d332520000000000000002ee57912099d31560b3a44b1184b9b4866e904c49d12ac5042c97dca461b1a5f",
            hash_tt: "0e0672dc86f8e45565d338b0540abe6915bdf72e2b35b5c9e5663168e960a91b",
            ke: "0e0672dc86f8e45565d338b0540abe69",
            ka: "15bdf72e2b35b5c9e5663168e960a91b",
        },
        Rfc9382Vector {
            id_a: "",
            id_b: "client",
            w: "0548d8729f730589e579b0475a582c1608138ddf7054b73b5381c7e883e2efae",
            x: "403abbe3b1b4b9ba17e3032849759d723939a27a27b9d921c500edde18ed654b",
            pa: "04a897b769e681c62ac1c2357319a3d363f610839c4477720d24cbe32f5fd85f44fb92ba966578c1b712be6962498834078262caa5b441ecfa9d4a9485720e918a",
            y: "903023b6598908936ea7c929bd761af6039577a9c3f9581064187c3049d87065",
            pb: "04e0f816fd1c35e22065d5556215c097e799390d16661c386e0ecc84593974a61b881a8c82327687d0501862970c64565560cb5671f696048050ca66ca5f8cc7fc",
            k: "048f83ec9f6e4f87cc6f9dc740bdc2769725f923364f01c84148c049a39a735ebda82eac03e00112fd6a5710682767cff5361f7e819e53d8d3c3a2922e0d837aa6",
            tt: "00000000000000000600000000000000636c69656e74410000000000000004a897b769e681c62ac1c2357319a3d363f610839c4477720d24cbe32f5fd85f44fb92ba966578c1b712be6962498834078262caa5b441ecfa9d4a9485720e918a410000000000000004e0f816fd1c35e22065d5556215c097e799390d16661c386e0ecc84593974a61b881a8c82327687d0501862970c64565560cb5671f696048050ca66ca5f8cc7fc4100000000000000048f83ec9f6e4f87cc6f9dc740bdc2769725f923364f01c84148c049a39a735ebda82eac03e00112fd6a5710682767cff5361f7e819e53d8d3c3a2922e0d837aa620000000000000000548d8729f730589e579b0475a582c1608138ddf7054b73b5381c7e883e2efae",
            hash_tt: "642f05c473c2cd79909f9a841e2f30a70bf89b18180af97353ba198789c2b963",
            ke: "642f05c473c2cd79909f9a841e2f30a7",
            ka: "0bf89b18180af97353ba198789c2b963",
        },
        Rfc9382Vector {
            id_a: "server",
            id_b: "",
            w: "626e0cdc7b14c9db3e52a0b1b3a768c98e37852d5db30febe0497b14eae8c254",
            x: "07adb3db6bc623d3399726bfdbfd3d15a58ea776ab8a308b00392621291f9633",
            pa: "04f88fb71c99bfffaea370966b7eb99cd4be0ff1a7d335caac4211c4afd855e2e15a873b298503ad8ba1d9cbb9a392d2ba309b48bfd7879aefd0f2cea6009763b0",
            y: "b6a4fc8dbb629d4ba51d6f91ed1532cf87adec98f25dd153a75accafafedec16",
            pb: "040c269d6be017dccb15182ac6bfcd9e2a14de019dd587eaf4bdfd353f031101e7cca177f8eb362a6e83e7d5e729c0732e1b528879c086f39ba0f31a9661bd34db",
            k: "0445ee233b8ecb51ebd6e7da3f307e88a1616bae2166121221fdc0dadb986afaf3ec8a988dc9c626fa3b99f58a7ca7c9b844bb3e8dd9554aafc5b53813504c1cbe",
            tt: "06000000000000007365727665720000000000000000410000000000000004f88fb71c99bfffaea370966b7eb99cd4be0ff1a7d335caac4211c4afd855e2e15a873b298503ad8ba1d9cbb9a392d2ba309b48bfd7879aefd0f2cea6009763b04100000000000000040c269d6be017dccb15182ac6bfcd9e2a14de019dd587eaf4bdfd353f031101e7cca177f8eb362a6e83e7d5e729c0732e1b528879c086f39ba0f31a9661bd34db41000000000000000445ee233b8ecb51ebd6e7da3f307e88a1616bae2166121221fdc0dadb986afaf3ec8a988dc9c626fa3b99f58a7ca7c9b844bb3e8dd9554aafc5b53813504c1cbe2000000000000000626e0cdc7b14c9db3e52a0b1b3a768c98e37852d5db30febe0497b14eae8c254",
            hash_tt: "005184ff460da2ce59062c87733c299c3521297d736598fc0a1127600efa1afb",
            ke: "005184ff460da2ce59062c87733c299c",
            ka: "3521297d736598fc0a1127600efa1afb",
        },
    ];

    let session_id = [0xAA; 16];
    for v in vectors {
        let w = scalar_from_hex(v.w);
        let x = scalar_from_hex(v.x);
        let y = scalar_from_hex(v.y);

        let init = Spake2Initiator::from_scalar(w, x, session_id, v.id_a, v.id_b).unwrap();
        let acc = Spake2Acceptor::from_scalar(w, y, session_id, v.id_a, v.id_b).unwrap();

        assert_eq!(hex::encode(init.public_share()), v.pa);
        assert_eq!(hex::encode(acc.public_share()), v.pb);

        let k_init = init.compute_shared_point(acc.public_share()).unwrap();
        let k_acc = acc.compute_shared_point(init.public_share()).unwrap();
        assert_eq!(hex::encode(k_init), v.k);
        assert_eq!(hex::encode(k_acc), v.k);

        let tt = build_rfc9382_transcript(
            v.id_a.as_bytes(),
            v.id_b.as_bytes(),
            init.public_share(),
            acc.public_share(),
            &k_init,
            &w.to_bytes(),
        );
        assert_eq!(hex::encode(&tt), v.tt);
        assert_eq!(hex::encode(sha256_bytes(&tt)), v.hash_tt);

        let pa = *init.public_share();
        let pb = *acc.public_share();
        let keys_init = init.finish(&pb).unwrap();
        let keys_acc = acc.finish(&pa).unwrap();
        assert_eq!(hex::encode(keys_init.spake_transcript_hash()), v.hash_tt);
        assert_eq!(hex::encode(keys_init.ke()), v.ke);
        assert_eq!(hex::encode(keys_init.ka()), v.ka);
        assert_eq!(keys_init.confirm_a(), keys_acc.confirm_a());
        assert_eq!(keys_init.confirm_b(), keys_acc.confirm_b());
        assert_eq!(keys_init.handshake_aead_key(), keys_acc.handshake_aead_key());
        assert_eq!(keys_init.receipt_mac(), keys_acc.receipt_mac());
    }
}

#[test]
fn noise_protocol_framework_official_xx_25519_chachapoly_sha256_integration() {
    let prologue = hex::decode("4a6f686e2047616c74").unwrap(); // "John Galt"
    let init_static =
        decode_hex_fixed::<32>("e61ef9919cde45dd5f82166404bd08e38bceb5dfdfded0a34c8df7ed542214d1");
    let init_ephemeral =
        decode_hex_fixed::<32>("893e28b9dc6ca8d611ab664754b8ceb7bac5117349a4439a6b0569da977c464a");
    let resp_static =
        decode_hex_fixed::<32>("4a3acbfdb163dec651dfa3194dece676d437029c62a408b4c5ea9114246e4893");
    let resp_ephemeral =
        decode_hex_fixed::<32>("bbdb4cdbd309f1a1f2e1456967fe288cadd6f712d65dc7b7793d5e63da6b375b");
    let expected_handshake_hash =
        decode_hex_fixed::<32>("c8e5f64e846193be2a834104c2a009868d6c9f3bd3c186299888b488b2f1f58e");

    let p0 = hex::decode("4c756477696720766f6e204d69736573").unwrap();
    let c0 = hex::decode(
        "ca35def5ae56cec33dc2036731ab14896bc4c75dbb07a61f879f8e3afa4c79444c756477696720766f6e204d69736573",
    )
    .unwrap();
    let p1 = hex::decode("4d757272617920526f746862617264").unwrap();
    let c1 = hex::decode(
        "95ebc60d2b1fa672c1f46a8aa265ef51bfe38e7ccb39ec5be34069f14480884381cbad1f276e038c48378ffce2b65285e08d6b68aaa3629a5a8639392490e5b9bd5269c2f1e4f488ed8831161f19b7815528f8982ffe09be9b5c412f8a0db50f8814c7194e83f23dbd8d162c9326ad",
    )
    .unwrap();
    let p2 = hex::decode("462e20412e20486179656b").unwrap();
    let c2 = hex::decode(
        "c7195ffacac1307ff99046f219750fc47693e23c3cb08b89c2af808b444850a80ae475b9df0f169ae80a89be0865b57f58c9fea0d4ec82a286427402f113e4b6ae769a1d95941d49b25030",
    )
    .unwrap();
    let p3 = hex::decode("4361726c204d656e676572").unwrap();
    let c3 = hex::decode("96763ed773f8e47bb3712f0e29b3060ffc956ffc146cee53d5e1df").unwrap();
    let p4 = hex::decode("4a65616e2d426170746973746520536179").unwrap();
    let c4 = hex::decode("3e40f15f6f3a46ae446b253bf8b1d9ffb6ed9b174d272328ff91a7e2e5c79c07f5")
        .unwrap();
    let p5 = hex::decode("457567656e2042f6686d20766f6e2042617765726b").unwrap();
    let c5 =
        hex::decode("eb3f3515110702e047a6c9da4478b6ead94873c11c0f2d710ddb3f09fce024b3a58502ae3f")
            .unwrap();

    let mut init =
        NoiseXxHandshake::new_initiator_with_ephemeral(init_static, init_ephemeral, &prologue);
    let mut resp =
        NoiseXxHandshake::new_responder_with_ephemeral(resp_static, resp_ephemeral, &prologue);

    let msg1 = init.write_message_1(&p0).unwrap();
    assert_eq!(msg1, c0);
    assert_eq!(resp.read_message_1(&msg1).unwrap(), p0);

    let (msg2, resp_h_pre2) = resp.write_message_2(&p1).unwrap();
    assert_eq!(msg2, c1);
    let m2_out = init.read_message_2(&msg2).unwrap();
    assert_eq!(m2_out.payload, p1);
    assert_eq!(m2_out.h_pre2, resp_h_pre2);
    assert_eq!(m2_out.remote_static, x25519_public_from_secret(&resp_static));

    let (msg3, init_h_pre3, mut init_res) = init.write_message_3(&p2).unwrap();
    assert_eq!(msg3, c2);
    let mut m3_out = resp.read_message_3(&msg3).unwrap();
    assert_eq!(m3_out.payload, p2);
    assert_eq!(m3_out.h_pre3, init_h_pre3);
    assert_eq!(m3_out.remote_static, x25519_public_from_secret(&init_static));

    assert_eq!(*init_res.handshake_hash(), expected_handshake_hash);
    assert_eq!(*m3_out.result.handshake_hash(), expected_handshake_hash);
    assert_eq!(init_res.chaining_key(), m3_out.result.chaining_key());

    let t3 = m3_out.result.tx_cipher.encrypt_with_ad(&[], &p3).unwrap();
    assert_eq!(t3, c3);
    assert_eq!(init_res.rx_cipher.decrypt_with_ad(&[], &t3).unwrap(), p3);

    let t4 = init_res.tx_cipher.encrypt_with_ad(&[], &p4).unwrap();
    assert_eq!(t4, c4);
    assert_eq!(m3_out.result.rx_cipher.decrypt_with_ad(&[], &t4).unwrap(), p4);

    let t5 = m3_out.result.tx_cipher.encrypt_with_ad(&[], &p5).unwrap();
    assert_eq!(t5, c5);
    assert_eq!(init_res.rx_cipher.decrypt_with_ad(&[], &t5).unwrap(), p5);
}

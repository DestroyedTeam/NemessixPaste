#![cfg(feature = "sync-core")]

//! Comprehensive Adversarial Property-Based Test Suite (`proptest`, 2,780 cases across 20
//! proptests + 3 deterministic adversarial tests) covering all 6 `G6-SG-16` security invariants
//! from RFC-004 v2.1 AND all M1A Crypto Gate R1 hardening invariants (`M1A-CG-01..14`):
//!
//! 1. Compromised ADMIN offline forged high-`height` branch + tampered `displayTimestampMs`
//!    (Revocation Causal Cut + permutation & timestamp invariance).
//! 2. Noise pre-payload `h_pre` tamper + client HTTP response tamper / echo mismatch /
//!    truncation / trailing bytes.
//! 3. Concurrent same-`keyEpoch` dual GSK (`4a/4b`) in-flight decryption + immediate
//!    revocation eviction (`GskGraceCache`).
//! 4. SPAKE2 RFC 9382 `TT / Ke||Ka / A_sig / JoinIntent(spakeTranscriptHash)` + signed
//!    `npp4://v4/...` URI positive & tamper rejection.
//! 5. `CHECKPOINT` duplicate signer / non-ADMIN / state tamper rejection + `GROUP_MERGE`
//!    forged `loserRosterProof` / revoked resurrection block / anti-Sybil `genesisEventId ASC`.
//! 6. 256-window `originSeq` permanent replay rejection, cross-`groupId` watermark isolation,
//!    stale `channelGeneration -> 409`, and `ephemeralJoinToken` 3-state anti-pre-consumption (`429`).

use std::collections::{BTreeMap, HashMap, HashSet};
use std::ffi::{CStr, CString};
use std::os::raw::c_char;

use base64::engine::general_purpose::{STANDARD as BASE64_STANDARD, URL_SAFE_NO_PAD};
use base64::Engine;
use p256::elliptic_curve::PrimeField;
use p256::{FieldBytes, Scalar};
use proptest::prelude::*;

use nemessix_core::canonical::{sha256_bytes, sha256_hex};
use nemessix_core::crypto::aead::{
    derive_http_req_key, open_manifest_chunk, seal_http_stream_blocks, seal_manifest_chunk,
    unwrap_cek, verify_and_open_http_response, wrap_cek_with_nonce,
    wrap_gsk_for_recipient_with_ephemeral, AeadError, GskGraceCache, HttpBlockContext,
    HttpRequestMeta, HttpResponseEnvelope, HTTP_DIR_RESPONSE,
};
use nemessix_core::crypto::identity::{
    ed25519_verify, ed25519_verify_strict, group_id_from_bytes, DeviceIdentity, IdentityError,
};
use nemessix_core::crypto::noise_xx::{
    build_l1_prologue, sign_l1_identity_bind, verify_l1_identity_bind, L1HandshakeInitiator,
    L1HandshakeResponder, L1IdentityBind, NoiseError, NoiseXxHandshake, PeerRosterKey,
};
use nemessix_core::crypto::spake2::{
    compute_token_commitment, decode_and_verify_invite, derive_spake2_w, encode_signed_invite,
    redact_invite_uris, EphemeralTokenStateMachine, HelloAckPayload, JoinIntent, JoinMode,
    LivePairingSessionContext, MemberRole, SignedInvite, Spake2Acceptor, Spake2Error,
    Spake2Initiator, TokenConsumeReason, TokenError, TokenState, DEFAULT_APPROVAL_TIMEOUT_MS,
    INVITE_URI_PREFIX,
};
use nemessix_core::ffi::{
    nemessix_core_free_string, nemessix_core_sync_advance_watermark,
    nemessix_core_sync_classify_local_route, nemessix_core_sync_compile_roster,
    nemessix_core_sync_compute_machine_hint, nemessix_core_sync_decode_verify_invite,
    nemessix_core_sync_derive_device_id, nemessix_core_sync_encode_invite,
    nemessix_core_sync_generate_identity, nemessix_core_sync_redact_invite_uris,
};
use nemessix_core::group::roster::{
    build_and_sign_event, canonical_checkpoint_preimage, canonical_event_sig_preimage,
    canonical_group_merge_preimage, checkpoint_quorum_threshold, compile_roster,
    compile_roster_with_context, compute_compiled_state_hash, compute_event_id,
    compute_roster_proof_hash, CheckpointSignature, CheckpointSpec, CompileStatus, EndorseSpec,
    KeyRotationSpec, MergeDirection, MergeSpec, MergeWinnerSelection, RevokeReason, RevokeSpec,
    RosterError, RosterEvent, RosterOp, TrustedAnchorAdmin, ROSTER_SCHEMA_VERSION,
};
use nemessix_core::net::routing::{
    ChannelError, ChannelGenerationArbiter, DeviceClass, GenerationSlot, IncomingFrameKind,
    RouteTier, DRAIN_TIMEOUT_MS, STALE_CHANNEL_GEN_CODE, STALE_CHANNEL_GEN_STATUS,
};
use nemessix_core::sync::dedup::{
    validate_hop_path, ContentManifest, DedupError, HopVerdict, ManifestFileEntry,
    ManifestFileVerifier, OriginWatermark, OriginWatermarkStore, WatermarkVerdict,
    MAX_MANIFEST_CHUNKS_PER_FILE, MAX_MANIFEST_CHUNK_SIZE, MAX_MANIFEST_FILES,
    MAX_MANIFEST_TOTAL_CHUNKS, MAX_MANIFEST_TOTAL_SIZE,
};

// ============================================================================
// Shared Deterministic Helpers
// ============================================================================

fn identity_from_u8(tag: u8) -> DeviceIdentity {
    let mut s = [0u8; 32];
    let mut k = [0u8; 32];
    s[0] = tag;
    s[31] = tag.wrapping_mul(37).wrapping_add(1);
    k[0] = tag.wrapping_add(100);
    k[31] = tag.wrapping_mul(73).wrapping_add(3);
    DeviceIdentity::from_seeds(s, k)
}

#[allow(clippy::too_many_arguments)]
fn make_key_rotation_det(
    group_id: &str,
    epoch: u64,
    height: u64,
    parents: &[String],
    actor: &DeviceIdentity,
    recipients: &[&DeviceIdentity],
    gsk: &[u8; 32],
    seed_byte: u8,
) -> KeyRotationSpec {
    let mut wrapped = BTreeMap::new();
    for (idx, r) in recipients.iter().enumerate() {
        let mut ek = [seed_byte.wrapping_add(idx as u8).wrapping_add(1); 32];
        ek[0] ^= (epoch & 0xFF) as u8;
        ek[1] ^= (height & 0xFF) as u8;
        let entry = wrap_gsk_for_recipient_with_ephemeral(
            group_id,
            epoch,
            height,
            parents,
            r.device_id(),
            r.kx_public(),
            actor.device_id(),
            gsk,
            &ek,
        )
        .expect("deterministic GSK wrap");
        wrapped.insert(r.device_id().to_string(), entry);
    }
    KeyRotationSpec {
        wrap_version: 1,
        new_key_epoch: epoch,
        wrapped_gsk_by_device: wrapped,
    }
}

fn make_signed_join_intent(
    group_id: &str,
    inviter: &DeviceIdentity,
    target: &DeviceIdentity,
    role: MemberRole,
    heads: Vec<String>,
    name: &str,
    transcript_tag: u8,
) -> JoinIntent {
    let mut ji = JoinIntent {
        protocol_version: 4,
        group_id: group_id.to_string(),
        inviter_device_id: inviter.device_id().to_string(),
        inviter_sign_pub: *inviter.sign_public(),
        target_device_id: target.device_id().to_string(),
        target_sign_pub: *target.sign_public(),
        target_kx_pub: *target.kx_public(),
        requested_role: role,
        session_id: [transcript_tag.wrapping_add(1); 16],
        nonce_a: [transcript_tag.wrapping_add(2); 16],
        nonce_b: [transcript_tag.wrapping_add(3); 16],
        spake_transcript_hash: [transcript_tag.wrapping_add(4); 32],
        roster_head_hashes: heads,
        expires_at_ms: 9_999_999_999_999,
        display_name: name.to_string(),
        platform: "MACOS".to_string(),
        member_acceptance_sig: Vec::new(),
    };
    ji.sign(target.sign_secret()).expect("sign JoinIntent");
    ji
}

fn deterministic_shuffle<T>(items: &mut [T], mut seed: u64) {
    let n = items.len();
    for i in (1..n).rev() {
        seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        let j = (seed as usize) % (i + 1);
        items.swap(i, j);
    }
}

fn nonzero_p256_scalar(seed: [u8; 32]) -> Scalar {
    let mut buf = seed;
    buf[0] &= 0x7F; // strictly < P-256 curve order n (~0xFFFF...)
    if buf.iter().all(|&b| b == 0) {
        buf[31] = 1;
    }
    Option::<Scalar>::from(Scalar::from_repr(*FieldBytes::from_slice(&buf)))
        .expect("MSB-cleared non-zero 32B value is always a canonical P-256 scalar")
}

// ============================================================================
// Category 1 (50 cases): Compromised ADMIN offline forged high-height branch
// + tampered displayTimestampMs + shuffled delivery order
// ============================================================================

proptest! {
    #![proptest_config(ProptestConfig::with_cases(50))]

    #[test]
    fn g6_cat1_compromised_admin_offline_fork_causal_cut_and_invariance(
        fork_depth in 1usize..=50,
        ts_honest_gen in any::<u64>(),
        ts_honest_add_a in any::<u64>(),
        ts_honest_add_c in any::<u64>(),
        ts_honest_revoke_a in any::<u64>(),
        ts_evil_base in any::<u64>(),
        ts_alt_delta in 1u64..=10_000_000,
        shuffle_seed in any::<u64>(),
        include_forged_revoke_c in any::<bool>(),
        endorse_quarantined_z in any::<bool>(),
    ) {
        let g = identity_from_u8(1);
        let a = identity_from_u8(2);
        let c_legit = identity_from_u8(3);
        let z_evil = identity_from_u8(4);
        let gid = "npg_cat1revocationcut000000000";

        let build_dag = |ts_offset: u64| {
            let kr1 = make_key_rotation_det(gid, 1, 1, &[], &g, &[&g], &[0x11; 32], 1);
            let e1 = build_and_sign_event(
                gid,
                1,
                vec![],
                g.device_id(),
                g.sign_secret(),
                ts_honest_gen.wrapping_add(ts_offset),
                RosterOp::Genesis {
                    group_name: "CutGroup".into(),
                    creator_display_name: "G".into(),
                    creator_platform: "MACOS".into(),
                    creator_sign_pub: *g.sign_public(),
                    creator_kx_pub: *g.kx_public(),
                    computed_machine_hint: None,
                    key_rotation: kr1,
                },
            )
            .unwrap();

            // G adds A as ADMIN (h=2)
            let ji_a = make_signed_join_intent(gid, &g, &a, MemberRole::Admin, vec![e1.event_id.clone()], "A", 10);
            let kr2 = make_key_rotation_det(gid, 2, 2, std::slice::from_ref(&e1.event_id), &g, &[&g, &a], &[0x22; 32], 2);
            let e2 = build_and_sign_event(
                gid,
                2,
                vec![e1.event_id.clone()],
                g.device_id(),
                g.sign_secret(),
                ts_honest_add_a.wrapping_add(ts_offset),
                RosterOp::AddMember {
                    join_intent: ji_a,
                    computed_machine_hint: None,
                    key_rotation: Some(kr2),
                },
            )
            .unwrap();

            // A legitimately adds C_legit BEFORE A is revoked (h=3) -> inside Anc(r_A)
            let ji_c = make_signed_join_intent(gid, &a, &c_legit, MemberRole::Member, vec![e2.event_id.clone()], "C", 20);
            let e3 = build_and_sign_event(
                gid,
                3,
                vec![e2.event_id.clone()],
                a.device_id(),
                a.sign_secret(),
                ts_honest_add_c.wrapping_add(ts_offset),
                RosterOp::AddMember {
                    join_intent: ji_c,
                    computed_machine_hint: None,
                    key_rotation: None,
                },
            )
            .unwrap();

            // G observes e3 and revokes compromised A (h=4, epoch=3)
            let kr3 = make_key_rotation_det(gid, 3, 4, std::slice::from_ref(&e3.event_id), &g, &[&g, &c_legit], &[0x33; 32], 3);
            let e4_revoke_a = build_and_sign_event(
                gid,
                4,
                vec![e3.event_id.clone()],
                g.device_id(),
                g.sign_secret(),
                ts_honest_revoke_a.wrapping_add(ts_offset),
                RosterOp::RevokeMember {
                    revoke_spec: RevokeSpec {
                        target_device_id: a.device_id().to_string(),
                        reason: RevokeReason::Compromised,
                        replacement_device_id: None,
                    },
                    key_rotation: kr3,
                },
            )
            .unwrap();

            let mut events = vec![e1, e2, e3.clone(), e4_revoke_a.clone()];

            // Compromised A forks offline from e3 with arbitrary backdated/future displayTimestampMs
            let ji_z = make_signed_join_intent(gid, &a, &z_evil, MemberRole::Admin, vec![e3.event_id.clone()], "EvilZ", 30);
            let e_evil_add = build_and_sign_event(
                gid,
                4,
                vec![e3.event_id.clone()],
                a.device_id(),
                a.sign_secret(),
                ts_evil_base.wrapping_sub(ts_offset),
                RosterOp::AddMember {
                    join_intent: ji_z,
                    computed_machine_hint: None,
                    key_rotation: None,
                },
            )
            .unwrap();
            let mut prev_id = e_evil_add.event_id.clone();
            let mut cur_height = 4u64;
            let evil_add_id = e_evil_add.event_id.clone();
            events.push(e_evil_add);

            let mut expected_pruned_keys = 0usize;

            // Optional forged REVOKE_MEMBER targeting pre-cut legitimate member C_legit
            if include_forged_revoke_c {
                cur_height += 1;
                let kr_forged_rev = make_key_rotation_det(
                    gid,
                    8000,
                    cur_height,
                    &[prev_id.clone()],
                    &a,
                    &[&a],
                    &[0x88; 32],
                    88,
                );
                let e_forged_rev = build_and_sign_event(
                    gid,
                    cur_height,
                    vec![prev_id.clone()],
                    a.device_id(),
                    a.sign_secret(),
                    ts_evil_base.wrapping_add(cur_height).wrapping_sub(ts_offset),
                    RosterOp::RevokeMember {
                        revoke_spec: RevokeSpec {
                            target_device_id: c_legit.device_id().to_string(),
                            reason: RevokeReason::UserRemoved,
                            replacement_device_id: None,
                        },
                        key_rotation: kr_forged_rev,
                    },
                )
                .unwrap();
                prev_id = e_forged_rev.event_id.clone();
                events.push(e_forged_rev);
                expected_pruned_keys += 1;
            }

            // Pump `fork_depth` forged high-height / high-epoch ROTATE_KEY events
            for step in 1..=(fork_depth as u64) {
                cur_height += 1;
                let kr_fake = make_key_rotation_det(
                    gid,
                    9000 + step,
                    cur_height,
                    &[prev_id.clone()],
                    &a,
                    &[&a],
                    &[0xEE; 32],
                    (step as u8).wrapping_add(40),
                );
                let ev = build_and_sign_event(
                    gid,
                    cur_height,
                    vec![prev_id.clone()],
                    a.device_id(),
                    a.sign_secret(),
                    ts_evil_base.wrapping_mul(step).wrapping_sub(ts_offset),
                    RosterOp::RotateKey {
                        key_rotation: kr_fake,
                    },
                )
                .unwrap();
                prev_id = ev.event_id.clone();
                events.push(ev);
                expected_pruned_keys += 1;
            }

            // Optional explicit ENDORSE_MEMBER from unrevoked ADMIN G lifting Z out of quarantine
            if endorse_quarantined_z {
                let parents = vec![e4_revoke_a.event_id.clone(), evil_add_id.clone()];
                let e_endorse = build_and_sign_event(
                    gid,
                    5,
                    parents,
                    g.device_id(),
                    g.sign_secret(),
                    ts_honest_revoke_a.wrapping_add(1),
                    RosterOp::EndorseMember {
                        endorse_spec: EndorseSpec {
                            target_device_id: z_evil.device_id().to_string(),
                            target_add_event_id: evil_add_id,
                        },
                    },
                )
                .unwrap();
                events.push(e_endorse);
            }

            (events, e4_revoke_a.event_id, expected_pruned_keys)
        };

        let (events_orig, revoke_a_id, expected_pruned) = build_dag(0);
        let compiled_orig = compile_roster(&events_orig).unwrap();

        prop_assert_eq!(compiled_orig.compile_status, CompileStatus::Converged);
        // Honest G and pre-cut legitimate C_legit MUST remain ACTIVE!
        prop_assert!(compiled_orig.members.iter().any(|m| m.device_id == g.device_id()));
        prop_assert!(compiled_orig.members.iter().any(|m| m.device_id == c_legit.device_id()));
        // Compromised A MUST be REVOKED and NOT active
        prop_assert!(compiled_orig.revoked.iter().any(|r| r.device_id == a.device_id()));
        prop_assert!(!compiled_orig.members.iter().any(|m| m.device_id == a.device_id()));
        // Forged REVOKE_MEMBER(C_legit) MUST be pruned so C_legit is NEVER revoked!
        prop_assert!(!compiled_orig.revoked.iter().any(|r| r.device_id == c_legit.device_id()));

        if endorse_quarantined_z {
            prop_assert!(compiled_orig.members.iter().any(|m| m.device_id == z_evil.device_id()));
            prop_assert!(!compiled_orig.quarantined.iter().any(|q| q.device_id == z_evil.device_id()));
        } else {
            // Unendorsed Z_evil added outside Cut(A) MUST be QUARANTINED (never ACTIVE!)
            prop_assert!(!compiled_orig.members.iter().any(|m| m.device_id == z_evil.device_id()));
            prop_assert!(compiled_orig.quarantined.iter().any(|q| q.device_id == z_evil.device_id()));
        }

        // ALL forged high-height ROTATE_KEY / REVOKE_MEMBER key rotations MUST be hard-pruned
        prop_assert_eq!(compiled_orig.active_key_epoch, 3);
        prop_assert_eq!(&compiled_orig.active_key_event_id, &revoke_a_id);
        prop_assert_eq!(compiled_orig.pruned_key_event_ids.len(), expected_pruned);

        // Delivery-order shuffle invariance: bit-identical compiled_state_hash and full state!
        let mut shuffled = events_orig.clone();
        deterministic_shuffle(&mut shuffled, shuffle_seed);
        let compiled_shuffled = compile_roster(&shuffled).unwrap();
        prop_assert_eq!(compiled_shuffled, compiled_orig.clone());

        // displayTimestampMs invariance: completely different timestamps produce identical semantic state!
        let (events_alt_ts, _, _) = build_dag(ts_alt_delta);
        let compiled_alt_ts = compile_roster(&events_alt_ts).unwrap();
        prop_assert_eq!(compiled_alt_ts.compile_status, compiled_orig.compile_status);
        prop_assert_eq!(compiled_alt_ts.active_key_epoch, compiled_orig.active_key_epoch);
        prop_assert_eq!(compiled_alt_ts.pruned_key_event_ids.len(), compiled_orig.pruned_key_event_ids.len());
        let ids_orig: Vec<_> = compiled_orig.members.iter().map(|m| &m.device_id).collect();
        let ids_alt: Vec<_> = compiled_alt_ts.members.iter().map(|m| &m.device_id).collect();
        prop_assert_eq!(ids_orig, ids_alt);
        let q_orig: Vec<_> = compiled_orig.quarantined.iter().map(|q| &q.device_id).collect();
        let q_alt: Vec<_> = compiled_alt_ts.quarantined.iter().map(|q| &q.device_id).collect();
        prop_assert_eq!(q_orig, q_alt);
        let r_orig: Vec<_> = compiled_orig.revoked.iter().map(|r| &r.device_id).collect();
        let r_alt: Vec<_> = compiled_alt_ts.revoked.iter().map(|r| &r.device_id).collect();
        prop_assert_eq!(r_orig, r_alt);
    }
}

// ============================================================================
// Category 2 (150 + 250 = 400 cases): Noise pre-payload h_pre tamper +
// client HTTP response MAC/echo tamper, truncation & trailing bytes
// ============================================================================

proptest! {
    #![proptest_config(ProptestConfig::with_cases(150))]

    #[test]
    fn g6_cat2a_noise_h_pre_and_identity_bind_tamper_rejection(
        channel_gen in 1u64..100_000,
        gid_seed in any::<[u8; 16]>(),
        init_eph in any::<[u8; 32]>(),
        resp_eph in any::<[u8; 32]>(),
        flip_idx_32 in 0usize..32,
        flip_idx_64 in 0usize..64,
        flip_mask in 1u8..=255,
        tamper_which in 0u8..5,
    ) {
        let alice = identity_from_u8(11);
        let bob = identity_from_u8(12);
        let mallory = identity_from_u8(13);
        let group_id = group_id_from_bytes(&gid_seed);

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

        // 1. Positive full L1 handshake succeeds and derives identical session keys
        let mut init = L1HandshakeInitiator::new_with_ephemeral(
            alice.clone(),
            init_eph,
            &group_id,
            channel_gen,
            1,
            vec![],
        );
        let mut resp = L1HandshakeResponder::new_with_ephemeral(
            bob.clone(),
            resp_eph,
            &group_id,
            channel_gen,
            1,
            vec![],
        );
        let m1 = init.write_msg1().unwrap();
        let m2 = resp.process_msg1_and_write_msg2(&m1).unwrap();
        let (m3, init_done) = init.process_msg2_and_write_msg3(&m2, roster_lookup).unwrap();
        let resp_done = resp.process_msg3(&m3, roster_lookup).unwrap();
        prop_assert_eq!(init_done.h_pre2, resp_done.h_pre2);
        prop_assert_eq!(init_done.h_pre3, resp_done.h_pre3);
        prop_assert_eq!(init_done.session_keys.session_id, resp_done.session_keys.session_id);

        // 2. Adversarial tamper of h_pre2 / h_pre3 / channelGeneration / staticX25519Pub / sig
        let prologue = build_l1_prologue(&group_id, channel_gen);
        let mut raw_init = NoiseXxHandshake::new_initiator_with_ephemeral(*alice.kx_secret(), init_eph, &prologue);
        let mut raw_resp = NoiseXxHandshake::new_responder_with_ephemeral(*bob.kx_secret(), resp_eph, &prologue);
        let rm1 = raw_init.write_message_1(&[]).unwrap();
        raw_resp.read_message_1(&rm1).unwrap();

        match tamper_which {
            0 => {
                // Tamper h_pre2 signed inside Msg 2
                let (rm2, _) = raw_resp
                    .write_message_2_with_hook(|h_pre2| {
                        let mut bad_h = *h_pre2;
                        bad_h[flip_idx_32] ^= flip_mask;
                        let bind = sign_l1_identity_bind(&bob, &bad_h, &group_id, channel_gen, 1, vec![]);
                        Ok(serde_json::to_vec(&bind).unwrap())
                    })
                    .unwrap();
                let out2 = raw_init.read_message_2(&rm2).unwrap();
                let parsed: L1IdentityBind = serde_json::from_slice(&out2.payload).unwrap();
                let err = verify_l1_identity_bind(
                    &parsed,
                    &out2.h_pre2,
                    &group_id,
                    channel_gen,
                    &out2.remote_static,
                    bob.sign_public(),
                    bob.kx_public(),
                )
                .unwrap_err();
                prop_assert!(matches!(err, NoiseError::IdentityMismatch(_)));
            }
            1 => {
                // Tamper h_pre3 signed inside Msg 3
                let (rm2, _) = raw_resp
                    .write_message_2_with_hook(|h_pre2| {
                        let bind = sign_l1_identity_bind(&bob, h_pre2, &group_id, channel_gen, 1, vec![]);
                        Ok(serde_json::to_vec(&bind).unwrap())
                    })
                    .unwrap();
                let _ = raw_init.read_message_2(&rm2).unwrap();
                let (rm3, _, _) = raw_init
                    .write_message_3_with_hook(|h_pre3| {
                        let mut bad_h = *h_pre3;
                        bad_h[flip_idx_32] ^= flip_mask;
                        let bind = sign_l1_identity_bind(&alice, &bad_h, &group_id, channel_gen, 1, vec![]);
                        Ok(serde_json::to_vec(&bind).unwrap())
                    })
                    .unwrap();
                let out3 = raw_resp.read_message_3(&rm3).unwrap();
                let parsed: L1IdentityBind = serde_json::from_slice(&out3.payload).unwrap();
                let err = verify_l1_identity_bind(
                    &parsed,
                    &out3.h_pre3,
                    &group_id,
                    channel_gen,
                    &out3.remote_static,
                    alice.sign_public(),
                    alice.kx_public(),
                )
                .unwrap_err();
                prop_assert!(matches!(err, NoiseError::IdentityMismatch(_)));
            }
            2 => {
                // Mismatched channelGeneration in L1IdentityBind verification
                let bind = sign_l1_identity_bind(&bob, &init_done.h_pre2, &group_id, channel_gen, 1, vec![]);
                let err = verify_l1_identity_bind(
                    &bind,
                    &init_done.h_pre2,
                    &group_id,
                    channel_gen.wrapping_add(1),
                    bob.kx_public(),
                    bob.sign_public(),
                    bob.kx_public(),
                )
                .unwrap_err();
                prop_assert!(matches!(err, NoiseError::IdentityMismatch(_)));
            }
            3 => {
                // Substituted staticX25519Pub (MITM static key mismatch)
                let bind = sign_l1_identity_bind(&bob, &init_done.h_pre2, &group_id, channel_gen, 1, vec![]);
                let err = verify_l1_identity_bind(
                    &bind,
                    &init_done.h_pre2,
                    &group_id,
                    channel_gen,
                    mallory.kx_public(),
                    bob.sign_public(),
                    bob.kx_public(),
                )
                .unwrap_err();
                prop_assert!(matches!(err, NoiseError::IdentityMismatch(_)));
            }
            _ => {
                // Bit-flipped Ed25519 signature in L1IdentityBind
                let mut bind = sign_l1_identity_bind(&bob, &init_done.h_pre2, &group_id, channel_gen, 1, vec![]);
                bind.ed25519_sig[flip_idx_64] ^= flip_mask;
                let err = verify_l1_identity_bind(
                    &bind,
                    &init_done.h_pre2,
                    &group_id,
                    channel_gen,
                    bob.kx_public(),
                    bob.sign_public(),
                    bob.kx_public(),
                )
                .unwrap_err();
                prop_assert!(matches!(err, NoiseError::IdentityMismatch(_)));
            }
        }
    }
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(250))]

    #[test]
    fn g6_cat2b_http_response_mac_echo_truncation_and_trailing_bytes(
        master_key in any::<[u8; 32]>(),
        mac_key in any::<[u8; 32]>(),
        session_id in any::<[u8; 16]>(),
        req_salt in any::<[u8; 16]>(),
        channel_gen in 1u64..1000,
        req_seq in 1u64..100_000,
        http_status in prop_oneof![Just(200u16), Just(201u16), Just(206u16)],
        blocks in prop::collection::vec(prop::collection::vec(any::<u8>(), 0..=48), 2..=5),
        mac_flip_idx in 0usize..32,
        flip_mask in 1u8..=255,
        trailing in prop::collection::vec(any::<u8>(), 1..=64),
        truncate_cut in 1usize..=64,
        echo_field in 0u8..4,
    ) {
        let group_id = "npg_cat2bhttptest0000000000000";
        let resp_hdr_sha = sha256_bytes(b"http-resp-hdr-v4");

        let sent = HttpRequestMeta {
            group_id,
            session_id,
            channel_gen,
            req_seq,
            req_salt,
            method: "POST",
            path: "/v4/sync/pull",
            chunk_index: 0,
        };

        let resp_key = derive_http_req_key(&master_key, &req_salt, HTTP_DIR_RESPONSE, req_seq);
        let resp_ctx = HttpBlockContext {
            group_id,
            session_id: &session_id,
            channel_gen,
            direction_u8: HTTP_DIR_RESPONSE,
            req_seq,
            method: "POST",
            path: "/v4/sync/pull",
            chunk_index: 0,
        };
        let block_slices: Vec<&[u8]> = blocks.iter().map(Vec::as_slice).collect();
        let framed = seal_http_stream_blocks(&resp_key, &resp_ctx, &block_slices).unwrap();
        let expected_plain: Vec<u8> = blocks.iter().flatten().copied().collect();

        let resp_mac = nemessix_core::crypto::aead::compute_http_resp_mac(
            &mac_key,
            http_status,
            &session_id,
            channel_gen,
            req_seq,
            &req_salt,
            &resp_hdr_sha,
        );

        let valid_resp = HttpResponseEnvelope {
            http_status,
            session_id,
            channel_gen,
            req_seq,
            req_salt,
            resp_header_sha256: resp_hdr_sha,
            resp_mac,
            framed_body: &framed,
        };

        // 1. Valid multi-block response opens identically
        let opened = verify_and_open_http_response(&master_key, &mac_key, &sent, &valid_resp).unwrap();
        prop_assert_eq!(opened, expected_plain);

        // 2. Tampered X-NP-Resp-Mac -> MacMismatch
        let mut bad_mac_resp = valid_resp.clone();
        bad_mac_resp.resp_mac[mac_flip_idx] ^= flip_mask;
        prop_assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &bad_mac_resp).unwrap_err(),
            AeadError::MacMismatch
        );

        // 3. Mutated echo header -> ResponseBindingMismatch
        let mut bad_echo = valid_resp.clone();
        match echo_field {
            0 => bad_echo.session_id[0] ^= flip_mask,
            1 => bad_echo.channel_gen = bad_echo.channel_gen.wrapping_add(1),
            2 => bad_echo.req_seq = bad_echo.req_seq.wrapping_add(1),
            _ => bad_echo.req_salt[0] ^= flip_mask,
        }
        prop_assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &bad_echo).unwrap_err(),
            AeadError::ResponseBindingMismatch
        );

        // 4. Stripped final block (EOF with only isFinalBlock_u8 == 0 blocks) -> TruncatedResponse
        let mut pos = 0usize;
        let mut prefix_without_final = 0usize;
        while pos + 5 <= framed.len() {
            let ct_len = u32::from_be_bytes([framed[pos], framed[pos + 1], framed[pos + 2], framed[pos + 3]]) as usize;
            let is_final = framed[pos + 4];
            if is_final == 0x01 {
                prefix_without_final = pos;
                break;
            }
            pos += 5 + ct_len;
        }
        prop_assert!(prefix_without_final > 0);
        let mut stripped_final = valid_resp.clone();
        stripped_final.framed_body = &framed[..prefix_without_final];
        prop_assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &stripped_final).unwrap_err(),
            AeadError::TruncatedResponse
        );

        // 5. Truncated mid-stream -> TruncatedResponse
        let cut = truncate_cut.min(framed.len());
        let mut truncated = valid_resp.clone();
        truncated.framed_body = &framed[..framed.len() - cut];
        prop_assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &truncated).unwrap_err(),
            AeadError::TruncatedResponse
        );

        // 6. 1..=64 appended trailing bytes -> TruncatedResponse
        let mut with_trailing = framed.clone();
        with_trailing.extend_from_slice(&trailing);
        let mut trailing_resp = valid_resp.clone();
        trailing_resp.framed_body = &with_trailing;
        prop_assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &trailing_resp).unwrap_err(),
            AeadError::TruncatedResponse
        );
    }
}

// ============================================================================
// Category 3 (250 cases): Concurrent same-keyEpoch dual GSK (4a/4b) in-flight
// decryption + immediate revocation eviction
// ============================================================================

proptest! {
    #![proptest_config(ProptestConfig::with_cases(250))]

    #[test]
    fn g6_cat3_concurrent_dual_gsk_grace_cache_and_revocation_eviction(
        epoch in 1u64..1000,
        gsk_4a in any::<[u8; 32]>(),
        mut gsk_4b in any::<[u8; 32]>(),
        cek_4a in any::<[u8; 32]>(),
        cek_4b in any::<[u8; 32]>(),
        nonce_a in any::<[u8; 12]>(),
        nonce_b in any::<[u8; 12]>(),
        ev_id_16a in any::<[u8; 16]>(),
        ev_id_16b in any::<[u8; 16]>(),
        payload_a in prop::collection::vec(any::<u8>(), 0..=128),
        payload_b in prop::collection::vec(any::<u8>(), 0..=128),
        now_ms in 1_000_000u64..10_000_000,
        evict_by_id_mode in any::<bool>(),
    ) {
        if gsk_4a == gsk_4b {
            gsk_4b[0] ^= 0xFF;
        }
        let group_id = "npg_cat3dualgsk000000000000000";
        let author_honest = "npd_honestadmin000000000000000";
        let author_compromised = "npd_compromisedadmin0000000000";
        let ev_4a = format!("ev_{epoch}_branch_a");
        let ev_4b = format!("ev_{epoch}_branch_b");

        let mut cache = GskGraceCache::new();
        cache.insert(epoch, ev_4a.clone(), author_honest, gsk_4a, now_ms);
        cache.insert(epoch, ev_4b.clone(), author_compromised, gsk_4b, now_ms);

        // Both concurrent same-epoch keys coexist unambiguously
        prop_assert_eq!(cache.get_all_for_epoch(epoch, now_ms).len(), 2);
        let k4a = *cache.get(epoch, &ev_4a, now_ms).unwrap();
        let k4b = *cache.get(epoch, &ev_4b, now_ms).unwrap();
        prop_assert_eq!(k4a, gsk_4a);
        prop_assert_eq!(k4b, gsk_4b);

        // Wrap CEKs & seal manifest chunks under 4a and 4b
        let wcek_a = wrap_cek_with_nonce(&k4a, &cek_4a, &nonce_a, group_id, epoch, &ev_4a, author_honest, "sync-a").unwrap();
        let wcek_b = wrap_cek_with_nonce(&k4b, &cek_4b, &nonce_b, group_id, epoch, &ev_4b, author_compromised, "sync-b").unwrap();

        let (ct_a, sha_a) = seal_manifest_chunk(&ev_id_16a, &cek_4a, group_id, "sync-a", 0, 0, &payload_a).unwrap();
        let (ct_b, sha_b) = seal_manifest_chunk(&ev_id_16b, &cek_4b, group_id, "sync-b", 0, 0, &payload_b).unwrap();

        // Unambiguous decryption via (keyEpoch, keyEventId)
        let ucek_a = unwrap_cek(cache.get(epoch, &ev_4a, now_ms).unwrap(), &wcek_a, group_id, epoch, &ev_4a, author_honest, "sync-a").unwrap();
        let ucek_b = unwrap_cek(cache.get(epoch, &ev_4b, now_ms).unwrap(), &wcek_b, group_id, epoch, &ev_4b, author_compromised, "sync-b").unwrap();
        prop_assert_eq!(*ucek_a, cek_4a);
        prop_assert_eq!(*ucek_b, cek_4b);

        prop_assert_eq!(
            open_manifest_chunk(&ev_id_16a, &ucek_a, group_id, "sync-a", 0, 0, &sha_a, &ct_a).unwrap(),
            payload_a.clone()
        );
        prop_assert_eq!(
            open_manifest_chunk(&ev_id_16b, &ucek_b, group_id, "sync-b", 0, 0, &sha_b, &ct_b).unwrap(),
            payload_b
        );

        // Cross-key / cross-keyEventId mismatch MUST be rejected
        prop_assert_eq!(
            unwrap_cek(&k4a, &wcek_b, group_id, epoch, &ev_4b, author_compromised, "sync-b").unwrap_err(),
            AeadError::DecryptionFailed
        );
        prop_assert_eq!(
            unwrap_cek(&k4a, &wcek_a, group_id, epoch, &ev_4b, author_honest, "sync-a").unwrap_err(),
            AeadError::DecryptionFailed
        );

        // Immediate revocation-cut eviction removes ONLY compromised branch 4b, retaining honest 4a!
        let removed = if evict_by_id_mode {
            cache.evict_by_event_ids(std::slice::from_ref(&ev_4b))
        } else {
            cache.evict_by_author(author_compromised)
        };
        prop_assert_eq!(removed, 1);
        prop_assert!(cache.get(epoch, &ev_4b, now_ms).is_none());
        let retained = cache.get(epoch, &ev_4a, now_ms).unwrap();
        prop_assert_eq!(*retained, gsk_4a);
        let ucek_a2 = unwrap_cek(retained, &wcek_a, group_id, epoch, &ev_4a, author_honest, "sync-a").unwrap();
        prop_assert_eq!(
            open_manifest_chunk(&ev_id_16a, &ucek_a2, group_id, "sync-a", 0, 0, &sha_a, &ct_a).unwrap(),
            payload_a
        );
    }
}

// ============================================================================
// Category 4 (120 + 150 = 270 cases): SPAKE2 RFC 9382 TT / Ke||Ka / A_sig /
// JoinIntent(spakeTranscriptHash) + npp4://v4/... URI positive & tamper rejection
// ============================================================================

proptest! {
    #![proptest_config(ProptestConfig::with_cases(120))]

    #[test]
    fn g6_cat4a_spake2_p256_transcript_mac_hello_ack_and_join_intent(
        pin_num in 0u32..1_000_000,
        session_id in any::<[u8; 16]>(),
        x_seed in any::<[u8; 32]>(),
        y_seed in any::<[u8; 32]>(),
        nonce_a in any::<[u8; 16]>(),
        nonce_b in any::<[u8; 16]>(),
        flip_idx_32 in 0usize..32,
        flip_idx_64 in 0usize..64,
        flip_idx_65 in 0usize..65,
        flip_mask in 1u8..=255,
    ) {
        let alice = identity_from_u8(21);
        let bob = identity_from_u8(22);
        let pin = format!("{pin_num:06}");
        let group_id = "npg_cat4spake2test000000000000";

        let w = derive_spake2_w(pin.as_bytes(), &session_id, alice.device_id()).unwrap();
        let x = nonzero_p256_scalar(x_seed);
        let y = nonzero_p256_scalar(y_seed);

        let init = Spake2Initiator::from_scalar(w, x, session_id, bob.device_id(), alice.device_id()).unwrap();
        let acc = Spake2Acceptor::from_scalar(w, y, session_id, bob.device_id(), alice.device_id()).unwrap();
        let pa = *init.public_share();
        let pb = *acc.public_share();

        // 1. Positive roundtrip
        let keys_b = init.finish(&pb).unwrap();
        let keys_a = acc.finish(&pa).unwrap();
        prop_assert_eq!(keys_a.spake_transcript_hash(), keys_b.spake_transcript_hash());
        prop_assert_eq!(keys_a.ke(), keys_b.ke());
        prop_assert_eq!(keys_a.ka(), keys_b.ka());
        prop_assert!(keys_a.verify_confirm_b(keys_b.confirm_b()).is_ok());
        prop_assert!(keys_b.verify_confirm_a(keys_a.confirm_a()).is_ok());
        prop_assert!(keys_a.verify_receipt_mac(keys_b.receipt_mac()).is_ok());

        let ctx_ct = keys_b.encrypt_device_context(&session_id, b"ctx").unwrap();
        prop_assert_eq!(keys_a.decrypt_device_context(&session_id, &ctx_ct).unwrap(), b"ctx");
        let prov_ct = keys_a.encrypt_provision_envelope(&session_id, b"prov").unwrap();
        prop_assert_eq!(keys_b.decrypt_provision_envelope(&session_id, &prov_ct).unwrap(), b"prov");

        // 2. Tamper confirmB, confirmA, receiptMac -> rejected
        let mut bad_cb = *keys_b.confirm_b();
        bad_cb[flip_idx_32] ^= flip_mask;
        prop_assert_eq!(keys_a.verify_confirm_b(&bad_cb).unwrap_err(), Spake2Error::ConfirmationFailed);

        let mut bad_ca = *keys_a.confirm_a();
        bad_ca[flip_idx_32] ^= flip_mask;
        prop_assert_eq!(keys_b.verify_confirm_a(&bad_ca).unwrap_err(), Spake2Error::ConfirmationFailed);

        let mut bad_rmac = *keys_b.receipt_mac();
        bad_rmac[flip_idx_32] ^= flip_mask;
        prop_assert_eq!(keys_a.verify_receipt_mac(&bad_rmac).unwrap_err(), Spake2Error::ReceiptMacFailed);

        // 3. Tamper pA / pB -> either off-curve/encoding error OR mismatched confirm MACs
        let mut bad_pa = pa;
        bad_pa[flip_idx_65] ^= flip_mask;
        let acc2 = Spake2Acceptor::from_scalar(w, y, session_id, bob.device_id(), alice.device_id()).unwrap();
        match acc2.finish(&bad_pa) {
            Err(_) => {}
            Ok(bad_keys_a) => {
                prop_assert_eq!(
                    bad_keys_a.verify_confirm_b(keys_b.confirm_b()).unwrap_err(),
                    Spake2Error::ConfirmationFailed
                );
            }
        }

        let mut bad_pb = pb;
        bad_pb[flip_idx_65] ^= flip_mask;
        let init2 = Spake2Initiator::from_scalar(w, x, session_id, bob.device_id(), alice.device_id()).unwrap();
        match init2.finish(&bad_pb) {
            Err(_) => {}
            Ok(bad_keys_b) => {
                prop_assert_eq!(
                    keys_a.verify_confirm_b(bad_keys_b.confirm_b()).unwrap_err(),
                    Spake2Error::ConfirmationFailed
                );
            }
        }

        // 4. HelloAck A_sig positive & tamper rejection
        let hello_ack = HelloAckPayload {
            session_id,
            a_device_id: alice.device_id().to_string(),
            a_group_id: group_id.to_string(),
            a_kx_pub: *alice.kx_public(),
            p_b: pb.to_vec(),
            nonce_a,
            nonce_b,
            b_device_id: bob.device_id().to_string(),
            b_sign_pub: *bob.sign_public(),
            b_kx_pub: *bob.kx_public(),
            p_a: pa.to_vec(),
            a_roster_head_hashes: vec!["h1".into()],
            expires_at_ms: 1_900_000_000_000,
        };
        let a_sig = hello_ack.sign(alice.sign_secret());
        prop_assert!(hello_ack.verify(alice.sign_public(), &a_sig).is_ok());

        let mut bad_a_sig = a_sig;
        bad_a_sig[flip_idx_64] ^= flip_mask;
        prop_assert_eq!(
            hello_ack.verify(alice.sign_public(), &bad_a_sig).unwrap_err(),
            Spake2Error::SignatureVerificationFailed
        );

        let mut bad_hello = hello_ack.clone();
        bad_hello.expires_at_ms = bad_hello.expires_at_ms.wrapping_add(1);
        prop_assert_eq!(
            bad_hello.verify(alice.sign_public(), &a_sig).unwrap_err(),
            Spake2Error::SignatureVerificationFailed
        );

        // 5. JoinIntent bound to spakeTranscriptHash: positive & flip rejection
        let mut ji = JoinIntent {
            protocol_version: 4,
            group_id: group_id.to_string(),
            inviter_device_id: alice.device_id().to_string(),
            inviter_sign_pub: *alice.sign_public(),
            target_device_id: bob.device_id().to_string(),
            target_sign_pub: *bob.sign_public(),
            target_kx_pub: *bob.kx_public(),
            requested_role: MemberRole::Member,
            session_id,
            nonce_a,
            nonce_b,
            spake_transcript_hash: *keys_b.spake_transcript_hash(),
            roster_head_hashes: vec!["h1".into()],
            expires_at_ms: 1_900_000_000_000,
            display_name: "Bob".into(),
            platform: "MACOS".into(),
            member_acceptance_sig: Vec::new(),
        };
        ji.sign(bob.sign_secret()).unwrap();
        prop_assert!(ji.verify_historical_signature_only().is_ok());
        let live_ctx = LivePairingSessionContext {
            expected_group_id: group_id,
            expected_inviter_device_id: alice.device_id(),
            expected_inviter_sign_pub: alice.sign_public(),
            expected_session_id: &session_id,
            expected_nonce_a: &nonce_a,
            expected_nonce_b: &nonce_b,
            expected_spake_transcript_hash: keys_b.spake_transcript_hash(),
            now_ms: 1_899_999_999_999,
        };
        prop_assert!(ji.verify_against_session(&live_ctx).is_ok());

        let mut bad_ji = ji.clone();
        bad_ji.spake_transcript_hash[flip_idx_32] ^= flip_mask;
        prop_assert_eq!(
            bad_ji.verify_historical_signature_only().unwrap_err(),
            Spake2Error::SignatureVerificationFailed
        );
        prop_assert_eq!(
            bad_ji.verify_against_session(&live_ctx).unwrap_err(),
            Spake2Error::SignatureVerificationFailed
        );
    }
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(150))]

    #[test]
    fn g6_cat4b_signed_invite_uri_positive_tamper_expiry_and_redaction(
        session_id in any::<[u8; 16]>(),
        token in any::<[u8; 16]>(),
        mode_idx in 0u8..3,
        expires_at_ms in 10_000u64..1_000_000_000,
        flip_pos_pct in 0usize..100,
        flip_mask in 1u8..=255,
    ) {
        let alice = identity_from_u8(23);
        let group_id = "npg_cat4inviteuri0000000000000";
        let (join_mode, tok_opt, commit_opt) = match mode_idx {
            0 => (JoinMode::PinRequired, None, None),
            1 => (
                JoinMode::OneTimeTokenConfirm,
                Some(token),
                Some(compute_token_commitment(&session_id, &token)),
            ),
            _ => (
                JoinMode::OneTimeTokenUnattended,
                Some(token),
                Some(compute_token_commitment(&session_id, &token)),
            ),
        };

        let invite = SignedInvite {
            version: 4,
            session_id,
            group_id: group_id.to_string(),
            inviter_device_id: alice.device_id().to_string(),
            inviter_sign_pub: *alice.sign_public(),
            inviter_name: "Alice".into(),
            endpoints: vec!["192.168.1.5:49321".into()],
            relay_hint: None,
            join_mode,
            token_commitment: commit_opt,
            expires_at_ms,
            inviter_signature: Vec::new(),
            ephemeral_join_token: tok_opt,
        };

        let uri = encode_signed_invite(&invite, alice.sign_secret()).unwrap();
        prop_assert!(uri.starts_with(INVITE_URI_PREFIX));

        // 1. Valid decode before expiry
        let decoded = decode_and_verify_invite(&uri, expires_at_ms).unwrap();
        prop_assert_eq!(decoded.session_id, session_id);
        prop_assert_eq!(decoded.join_mode, join_mode);
        prop_assert_eq!(decoded.ephemeral_join_token, tok_opt);

        // 2. Expired URI rejected
        prop_assert_eq!(
            decode_and_verify_invite(&uri, expires_at_ms + 1).unwrap_err(),
            Spake2Error::InviteExpired
        );

        // 3. Any single-byte flip in decoded canonical payload MUST fail verification
        let b64 = uri.strip_prefix(INVITE_URI_PREFIX).unwrap();
        let mut raw = URL_SAFE_NO_PAD.decode(b64).unwrap();
        let idx = (flip_pos_pct * raw.len()) / 100;
        raw[idx] ^= flip_mask;
        let tampered_uri = format!("{INVITE_URI_PREFIX}{}", URL_SAFE_NO_PAD.encode(&raw));
        prop_assert!(decode_and_verify_invite(&tampered_uri, expires_at_ms).is_err());

        // 4. Redaction hides payload and is idempotent
        let log_line = format!("pair invite={uri} status=ok");
        let redacted = redact_invite_uris(&log_line);
        prop_assert_eq!(&redacted, "pair invite=npp4://v4/<REDACTED> status=ok");
        prop_assert_eq!(redact_invite_uris(&redacted), redacted);
    }
}

// ============================================================================
// Category 5 (120 + 120 = 240 cases): CHECKPOINT duplicate signer / non-ADMIN /
// state tamper rejection + GROUP_MERGE forged proof / revoked resurrection / anti-Sybil
// ============================================================================

proptest! {
    #![proptest_config(ProptestConfig::with_cases(120))]

    #[test]
    fn g6_cat5a_checkpoint_quorum_duplicate_non_admin_and_tamper_rejection(
        admin_count in 2usize..=5,
        attack_kind in 0u8..5,
        flip_idx in 0usize..64,
        flip_mask in 1u8..=255,
    ) {
        let gid = "npg_cat5checkpoint000000000000";
        let admins: Vec<DeviceIdentity> = (0..admin_count).map(|i| identity_from_u8(40 + i as u8)).collect();
        let non_admin = identity_from_u8(60);

        let kr1 = make_key_rotation_det(gid, 1, 1, &[], &admins[0], &[&admins[0]], &[0x11; 32], 1);
        let mut events = vec![build_and_sign_event(
            gid,
            1,
            vec![],
            admins[0].device_id(),
            admins[0].sign_secret(),
            100,
            RosterOp::Genesis {
                group_name: "CP".into(),
                creator_display_name: "A0".into(),
                creator_platform: "MACOS".into(),
                creator_sign_pub: *admins[0].sign_public(),
                creator_kx_pub: *admins[0].kx_public(),
                computed_machine_hint: None,
                key_rotation: kr1,
            },
        )
        .unwrap()];

        let mut prev = events[0].event_id.clone();
        let mut height = 1u64;
        for (i, adm) in admins.iter().enumerate().skip(1) {
            height += 1;
            let ji = make_signed_join_intent(gid, &admins[0], adm, MemberRole::Admin, vec![prev.clone()], &format!("A{i}"), 40 + i as u8);
            let ev = build_and_sign_event(
                gid,
                height,
                vec![prev.clone()],
                admins[0].device_id(),
                admins[0].sign_secret(),
                100 + height,
                RosterOp::AddMember {
                    join_intent: ji,
                    computed_machine_hint: None,
                    key_rotation: None,
                },
            )
            .unwrap();
            prev = ev.event_id.clone();
            events.push(ev);
        }

        // Add non-admin MEMBER
        height += 1;
        let ji_m = make_signed_join_intent(gid, &admins[0], &non_admin, MemberRole::Member, vec![prev.clone()], "M", 60);
        let ev_m = build_and_sign_event(
            gid,
            height,
            vec![prev.clone()],
            admins[0].device_id(),
            admins[0].sign_secret(),
            100 + height,
            RosterOp::AddMember {
                join_intent: ji_m,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();
        events.push(ev_m);

        let pre = compile_roster(&events).unwrap();
        let cp_height = height + 1;
        let required_quorum = checkpoint_quorum_threshold(admin_count);
        let preimage = canonical_checkpoint_preimage(
            gid,
            cp_height,
            &pre.compiled_state_hash,
            pre.active_key_epoch,
            &pre.active_key_event_id,
            &pre.head_hashes,
            &pre.members,
            &[],
        )
        .unwrap();

        // 1. Valid distinct ADMIN quorum succeeds
        let valid_sigs: Vec<CheckpointSignature> = admins
            .iter()
            .take(required_quorum)
            .map(|a| CheckpointSignature {
                signer_device_id: a.device_id().to_string(),
                signature: a.sign(&preimage).to_vec(),
            })
            .collect();
        let good_cp = build_and_sign_event(
            gid,
            cp_height,
            pre.head_hashes.clone(),
            admins[0].device_id(),
            admins[0].sign_secret(),
            500,
            RosterOp::Checkpoint {
                checkpoint_spec: CheckpointSpec {
                    compiled_state_hash: pre.compiled_state_hash.clone(),
                    active_key_epoch: pre.active_key_epoch,
                    active_key_event_id: pre.active_key_event_id.clone(),
                    covered_head_hashes: pre.head_hashes.clone(),
                    quorum_signatures: valid_sigs.clone(),
                    snapshot_active_members: pre.members.clone(),
                    snapshot_revoked_ids: vec![],
                },
            },
        )
        .unwrap();
        let mut with_good = events.clone();
        with_good.push(good_cp.clone());
        let ok_res = compile_roster(&with_good).unwrap();
        prop_assert_eq!(ok_res.checkpoint_event_id, Some(good_cp.event_id));

        // 2. Adversarial CHECKPOINT mutation MUST be rejected with InvalidCheckpoint
        let bad_spec = match attack_kind {
            0 => {
                // Duplicate signer A0 repeated `required_quorum` times
                let sig0 = admins[0].sign(&preimage).to_vec();
                CheckpointSpec {
                    compiled_state_hash: pre.compiled_state_hash.clone(),
                    active_key_epoch: pre.active_key_epoch,
                    active_key_event_id: pre.active_key_event_id.clone(),
                    covered_head_hashes: pre.head_hashes.clone(),
                    quorum_signatures: (0..required_quorum)
                        .map(|_| CheckpointSignature {
                            signer_device_id: admins[0].device_id().to_string(),
                            signature: sig0.clone(),
                        })
                        .collect(),
                    snapshot_active_members: pre.members.clone(),
                    snapshot_revoked_ids: vec![],
                }
            }
            1 => {
                // Non-admin MEMBER substituted as one of the quorum signers
                let mut sigs = valid_sigs.clone();
                sigs[required_quorum - 1] = CheckpointSignature {
                    signer_device_id: non_admin.device_id().to_string(),
                    signature: non_admin.sign(&preimage).to_vec(),
                };
                CheckpointSpec {
                    compiled_state_hash: pre.compiled_state_hash.clone(),
                    active_key_epoch: pre.active_key_epoch,
                    active_key_event_id: pre.active_key_event_id.clone(),
                    covered_head_hashes: pre.head_hashes.clone(),
                    quorum_signatures: sigs,
                    snapshot_active_members: pre.members.clone(),
                    snapshot_revoked_ids: vec![],
                }
            }
            2 => {
                // Tampered compiledStateHash (re-signed by quorum admins!)
                let mut bad_hash = pre.compiled_state_hash.clone();
                bad_hash.replace_range(0..1, if bad_hash.starts_with('0') { "1" } else { "0" });
                let bad_preimage = canonical_checkpoint_preimage(
                    gid,
                    cp_height,
                    &bad_hash,
                    pre.active_key_epoch,
                    &pre.active_key_event_id,
                    &pre.head_hashes,
                    &pre.members,
                    &[],
                )
                .unwrap();
                let bad_sigs = admins
                    .iter()
                    .take(required_quorum)
                    .map(|a| CheckpointSignature {
                        signer_device_id: a.device_id().to_string(),
                        signature: a.sign(&bad_preimage).to_vec(),
                    })
                    .collect();
                CheckpointSpec {
                    compiled_state_hash: bad_hash,
                    active_key_epoch: pre.active_key_epoch,
                    active_key_event_id: pre.active_key_event_id.clone(),
                    covered_head_hashes: pre.head_hashes.clone(),
                    quorum_signatures: bad_sigs,
                    snapshot_active_members: pre.members.clone(),
                    snapshot_revoked_ids: vec![],
                }
            }
            3 => {
                // Insufficient quorum (required_quorum - 1 distinct admins)
                CheckpointSpec {
                    compiled_state_hash: pre.compiled_state_hash.clone(),
                    active_key_epoch: pre.active_key_epoch,
                    active_key_event_id: pre.active_key_event_id.clone(),
                    covered_head_hashes: pre.head_hashes.clone(),
                    quorum_signatures: valid_sigs[..required_quorum - 1].to_vec(),
                    snapshot_active_members: pre.members.clone(),
                    snapshot_revoked_ids: vec![],
                }
            }
            _ => {
                // Bit-flipped quorum signature
                let mut sigs = valid_sigs;
                sigs[0].signature[flip_idx] ^= flip_mask;
                CheckpointSpec {
                    compiled_state_hash: pre.compiled_state_hash.clone(),
                    active_key_epoch: pre.active_key_epoch,
                    active_key_event_id: pre.active_key_event_id.clone(),
                    covered_head_hashes: pre.head_hashes.clone(),
                    quorum_signatures: sigs,
                    snapshot_active_members: pre.members.clone(),
                    snapshot_revoked_ids: vec![],
                }
            }
        };

        let bad_cp = build_and_sign_event(
            gid,
            cp_height,
            pre.head_hashes,
            admins[0].device_id(),
            admins[0].sign_secret(),
            501,
            RosterOp::Checkpoint {
                checkpoint_spec: bad_spec,
            },
        )
        .unwrap();
        let mut with_bad = events;
        with_bad.push(bad_cp);
        prop_assert!(matches!(
            compile_roster(&with_bad),
            Err(RosterError::InvalidCheckpoint(_))
        ));
    }
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(120))]

    #[test]
    fn g6_cat5b_group_merge_forged_proof_resurrection_block_and_anti_sybil(
        revoked_count in 1usize..=3,
        attack_kind in 0u8..4,
        sybil_count in 2usize..=12,
        sybil_group_seed in any::<[u8; 16]>(),
        honest_group_seed in any::<[u8; 16]>(),
    ) {
        let w_admin = identity_from_u8(70);
        let l_admin = identity_from_u8(71);
        let gid_w = "npg_cat5winner0000000000000000";
        let gid_l = "npg_cat5loser00000000000000000";

        // Build Winner group {w_admin}
        let w_kr1 = make_key_rotation_det(gid_w, 1, 1, &[], &w_admin, &[&w_admin], &[0x11; 32], 1);
        let w1 = build_and_sign_event(
            gid_w,
            1,
            vec![],
            w_admin.device_id(),
            w_admin.sign_secret(),
            100,
            RosterOp::Genesis {
                group_name: "Winner".into(),
                creator_display_name: "W".into(),
                creator_platform: "MACOS".into(),
                creator_sign_pub: *w_admin.sign_public(),
                creator_kx_pub: *w_admin.kx_public(),
                computed_machine_hint: None,
                key_rotation: w_kr1,
            },
        )
        .unwrap();

        // Build Loser group {l_admin} + `revoked_count` members added and then revoked
        let l_kr1 = make_key_rotation_det(gid_l, 1, 1, &[], &l_admin, &[&l_admin], &[0x22; 32], 2);
        let l1 = build_and_sign_event(
            gid_l,
            1,
            vec![],
            l_admin.device_id(),
            l_admin.sign_secret(),
            100,
            RosterOp::Genesis {
                group_name: "Loser".into(),
                creator_display_name: "L".into(),
                creator_platform: "WINDOWS".into(),
                creator_sign_pub: *l_admin.sign_public(),
                creator_kx_pub: *l_admin.kx_public(),
                computed_machine_hint: None,
                key_rotation: l_kr1,
            },
        )
        .unwrap();

        let mut loser_events = vec![l1.clone()];
        let mut prev = l1.event_id.clone();
        let mut h = 1u64;
        let mut epoch = 1u64;
        let mut revoked_devs = Vec::new();
        for i in 0..revoked_count {
            let dev = identity_from_u8(80 + i as u8);
            h += 1;
            let ji = make_signed_join_intent(gid_l, &l_admin, &dev, MemberRole::Member, vec![prev.clone()], &format!("R{i}"), 80 + i as u8);
            let ev_add = build_and_sign_event(
                gid_l,
                h,
                vec![prev.clone()],
                l_admin.device_id(),
                l_admin.sign_secret(),
                100 + h,
                RosterOp::AddMember {
                    join_intent: ji,
                    computed_machine_hint: None,
                    key_rotation: None,
                },
            )
            .unwrap();
            prev = ev_add.event_id.clone();
            loser_events.push(ev_add);

            h += 1;
            epoch += 1;
            let kr_rev = make_key_rotation_det(gid_l, epoch, h, &[prev.clone()], &l_admin, &[&l_admin], &[0x33; 32], 30 + i as u8);
            let ev_rev = build_and_sign_event(
                gid_l,
                h,
                vec![prev.clone()],
                l_admin.device_id(),
                l_admin.sign_secret(),
                100 + h,
                RosterOp::RevokeMember {
                    revoke_spec: RevokeSpec {
                        target_device_id: dev.device_id().to_string(),
                        reason: RevokeReason::Compromised,
                        replacement_device_id: None,
                    },
                    key_rotation: kr_rev,
                },
            )
            .unwrap();
            prev = ev_rev.event_id.clone();
            loser_events.push(ev_rev);
            revoked_devs.push(dev);
        }

        let loser_compiled = compile_roster(&loser_events).unwrap();
        let proof_hash = compute_roster_proof_hash(&loser_events).unwrap();
        let all_revoked_ids: Vec<String> = loser_compiled.revoked.iter().map(|r| r.device_id.clone()).collect();
        let explicit_sel = MergeWinnerSelection::ExplicitDualAdminChoice {
            winner_group_id: gid_w.to_string(),
        };

        // 1. Valid merge with complete loserRosterProof & revocation union passes
        let good_pre = canonical_group_merge_preimage(
            gid_w,
            gid_l,
            std::slice::from_ref(&w1.event_id),
            &loser_compiled.head_hashes,
            &loser_compiled.members,
            &all_revoked_ids,
            &explicit_sel,
        )
        .unwrap();
        let w_kr2 = make_key_rotation_det(gid_w, 2, 2, std::slice::from_ref(&w1.event_id), &w_admin, &[&w_admin, &l_admin], &[0x44; 32], 4);
        let good_merge = build_and_sign_event(
            gid_w,
            2,
            vec![w1.event_id.clone()],
            w_admin.device_id(),
            w_admin.sign_secret(),
            400,
            RosterOp::GroupMerge {
                merge_spec: MergeSpec {
                    direction: MergeDirection::AbsorbLoser,
                    peer_group_id: gid_l.to_string(),
                    peer_genesis_hash: l1.event_id.clone(),
                    peer_head_hashes: loser_compiled.head_hashes.clone(),
                    co_signer_device_id: l_admin.device_id().to_string(),
                    co_signer_sign_pub: *l_admin.sign_public(),
                    co_signature: l_admin.sign(&good_pre).to_vec(),
                    loser_roster_proof_hash: proof_hash.clone(),
                    winner_roster_proof_hash: None,
                    winner_selection: explicit_sel.clone(),
                    imported_members: loser_compiled.members.clone(),
                    imported_revoked_ids: all_revoked_ids.clone(),
                },
                key_rotation: Some(w_kr2),
            },
        )
        .unwrap();

        let mut proofs = HashMap::new();
        proofs.insert(proof_hash.clone(), loser_events.clone());
        let merged = compile_roster_with_context(&[w1.clone(), good_merge.clone()], &proofs, None).unwrap();
        prop_assert_eq!(merged.members.len(), 2);
        for dev in &revoked_devs {
            prop_assert!(merged.revoked.iter().any(|r| r.device_id == dev.device_id()));
            prop_assert!(!merged.members.iter().any(|m| m.device_id == dev.device_id()));
        }

        // 2. Adversarial merge attacks MUST fail with InvalidMergeProof
        match attack_kind {
            0 => {
                // Missing loserRosterProof map entry
                let empty_proofs: HashMap<String, Vec<RosterEvent>> = HashMap::new();
                prop_assert!(matches!(
                    compile_roster_with_context(&[w1.clone(), good_merge], &empty_proofs, None),
                    Err(RosterError::InvalidMergeProof(_))
                ));
            }
            1 => {
                // Corrupted loserRosterProof (truncated events under same proof_hash key)
                let mut corrupted = HashMap::new();
                corrupted.insert(proof_hash.clone(), vec![l1.clone()]);
                prop_assert!(matches!(
                    compile_roster_with_context(&[w1.clone(), good_merge], &corrupted, None),
                    Err(RosterError::InvalidMergeProof(_))
                ));
            }
            2 => {
                // Omitted revoked member from importedRevokedIds (resurrection bypass attempt!)
                let partial_revoked = all_revoked_ids[1..].to_vec();
                let bad_pre = canonical_group_merge_preimage(
                    gid_w,
                    gid_l,
                    std::slice::from_ref(&w1.event_id),
                    &loser_compiled.head_hashes,
                    &loser_compiled.members,
                    &partial_revoked,
                    &explicit_sel,
                )
                .unwrap();
                let bad_merge = build_and_sign_event(
                    gid_w,
                    2,
                    vec![w1.event_id.clone()],
                    w_admin.device_id(),
                    w_admin.sign_secret(),
                    401,
                    RosterOp::GroupMerge {
                        merge_spec: MergeSpec {
                            direction: MergeDirection::AbsorbLoser,
                            peer_group_id: gid_l.to_string(),
                            peer_genesis_hash: l1.event_id.clone(),
                            peer_head_hashes: loser_compiled.head_hashes.clone(),
                            co_signer_device_id: l_admin.device_id().to_string(),
                            co_signer_sign_pub: *l_admin.sign_public(),
                            co_signature: l_admin.sign(&bad_pre).to_vec(),
                            loser_roster_proof_hash: proof_hash.clone(),
                            winner_roster_proof_hash: None,
                            winner_selection: explicit_sel.clone(),
                            imported_members: loser_compiled.members.clone(),
                            imported_revoked_ids: partial_revoked,
                        },
                        key_rotation: None,
                    },
                )
                .unwrap();
                prop_assert!(matches!(
                    compile_roster_with_context(&[w1.clone(), bad_merge], &proofs, None),
                    Err(RosterError::InvalidMergeProof(_))
                ));
            }
            _ => {
                // Forged extra resurrected member injected into importedMembers
                let mut forged_members = loser_compiled.members.clone();
                let mut fake_snap = forged_members[0].clone();
                fake_snap.device_id = revoked_devs[0].device_id().to_string();
                fake_snap.sign_public_key = *revoked_devs[0].sign_public();
                fake_snap.kx_public_key = *revoked_devs[0].kx_public();
                forged_members.push(fake_snap);
                let bad_pre = canonical_group_merge_preimage(
                    gid_w,
                    gid_l,
                    std::slice::from_ref(&w1.event_id),
                    &loser_compiled.head_hashes,
                    &forged_members,
                    &all_revoked_ids,
                    &explicit_sel,
                )
                .unwrap();
                let bad_merge = build_and_sign_event(
                    gid_w,
                    2,
                    vec![w1.event_id.clone()],
                    w_admin.device_id(),
                    w_admin.sign_secret(),
                    402,
                    RosterOp::GroupMerge {
                        merge_spec: MergeSpec {
                            direction: MergeDirection::AbsorbLoser,
                            peer_group_id: gid_l.to_string(),
                            peer_genesis_hash: l1.event_id.clone(),
                            peer_head_hashes: loser_compiled.head_hashes.clone(),
                            co_signer_device_id: l_admin.device_id().to_string(),
                            co_signer_sign_pub: *l_admin.sign_public(),
                            co_signature: l_admin.sign(&bad_pre).to_vec(),
                            loser_roster_proof_hash: proof_hash.clone(),
                            winner_roster_proof_hash: None,
                            winner_selection: explicit_sel,
                            imported_members: forged_members,
                            imported_revoked_ids: all_revoked_ids,
                        },
                        key_rotation: None,
                    },
                )
                .unwrap();
                prop_assert!(matches!(
                    compile_roster_with_context(&[w1.clone(), bad_merge], &proofs, None),
                    Err(RosterError::InvalidMergeProof(_))
                ));
            }
        }

        // 3. Real Sybil multi-member group anti-Sybil enforcement in `compile_roster_with_context`:
        // Construct two real signed groups, inflate the lexicographically-larger-genesis group with
        // `sybil_count` (2..=12) signed ADD_MEMBERs, and prove NonInteractiveGenesisAsc strictly
        // rejects the larger Sybil group as winner while accepting the smaller honest group!
        let seed_a = honest_group_seed;
        let mut seed_b = sybil_group_seed;
        if seed_a == seed_b {
            seed_b[0] ^= 0x01;
        }
        let gid_a = group_id_from_bytes(&seed_a);
        let gid_b = group_id_from_bytes(&seed_b);
        let adm_a = identity_from_u8(90);
        let adm_b = identity_from_u8(91);

        let kr_a = make_key_rotation_det(&gid_a, 1, 1, &[], &adm_a, &[&adm_a], &[0x51; 32], 51);
        let gen_a = build_and_sign_event(
            &gid_a,
            1,
            vec![],
            adm_a.device_id(),
            adm_a.sign_secret(),
            100,
            RosterOp::Genesis {
                group_name: "GroupA".into(),
                creator_display_name: "A".into(),
                creator_platform: "MACOS".into(),
                creator_sign_pub: *adm_a.sign_public(),
                creator_kx_pub: *adm_a.kx_public(),
                computed_machine_hint: None,
                key_rotation: kr_a,
            },
        )
        .unwrap();
        let kr_b = make_key_rotation_det(&gid_b, 1, 1, &[], &adm_b, &[&adm_b], &[0x52; 32], 52);
        let gen_b = build_and_sign_event(
            &gid_b,
            1,
            vec![],
            adm_b.device_id(),
            adm_b.sign_secret(),
            100,
            RosterOp::Genesis {
                group_name: "GroupB".into(),
                creator_display_name: "B".into(),
                creator_platform: "LINUX".into(),
                creator_sign_pub: *adm_b.sign_public(),
                creator_kx_pub: *adm_b.kx_public(),
                computed_machine_hint: None,
                key_rotation: kr_b,
            },
        )
        .unwrap();

        // Assign honest_small = smaller genesisEventId, sybil_large = larger genesisEventId
        let (honest_gid, honest_adm, honest_gen, sybil_gid, sybil_adm, sybil_gen) =
            if gen_a.event_id < gen_b.event_id {
                (gid_a, adm_a, gen_a, gid_b, adm_b, gen_b)
            } else {
                (gid_b, adm_b, gen_b, gid_a, adm_a, gen_a)
            };

        // Inflate sybil_large with `sybil_count` real signed ADD_MEMBER devices
        let mut sybil_events = vec![sybil_gen.clone()];
        let mut sybil_prev = sybil_gen.event_id.clone();
        for idx in 0..sybil_count {
            let sybil_dev = identity_from_u8(120 + idx as u8);
            let height = (idx as u64) + 2;
            let ji = make_signed_join_intent(
                &sybil_gid,
                &sybil_adm,
                &sybil_dev,
                MemberRole::Member,
                vec![sybil_prev.clone()],
                &format!("Sybil{idx}"),
                120 + idx as u8,
            );
            let ev = build_and_sign_event(
                &sybil_gid,
                height,
                vec![sybil_prev.clone()],
                sybil_adm.device_id(),
                sybil_adm.sign_secret(),
                100 + height,
                RosterOp::AddMember {
                    join_intent: ji,
                    computed_machine_hint: None,
                    key_rotation: None,
                },
            )
            .unwrap();
            sybil_prev = ev.event_id.clone();
            sybil_events.push(ev);
        }
        let sybil_compiled = compile_roster(&sybil_events).unwrap();
        prop_assert_eq!(sybil_compiled.members.len(), 1 + sybil_count);

        let honest_events = vec![honest_gen.clone()];
        let honest_compiled = compile_roster(&honest_events).unwrap();
        prop_assert_eq!(honest_compiled.members.len(), 1);

        let honest_proof_hash = compute_roster_proof_hash(&honest_events).unwrap();
        let sybil_proof_hash = compute_roster_proof_hash(&sybil_events).unwrap();
        let mut anti_sybil_proofs = HashMap::new();
        anti_sybil_proofs.insert(honest_proof_hash.clone(), honest_events.clone());
        anti_sybil_proofs.insert(sybil_proof_hash.clone(), sybil_events.clone());

        // 3a. Larger Sybil group attempting to absorb smaller honest group under NonInteractiveGenesisAsc MUST FAIL!
        let sybil_pre = canonical_group_merge_preimage(
            &sybil_gid,
            &honest_gid,
            &sybil_compiled.head_hashes,
            &honest_compiled.head_hashes,
            &honest_compiled.members,
            &[],
            &MergeWinnerSelection::NonInteractiveGenesisAsc,
        )
        .unwrap();
        let sybil_takeover = build_and_sign_event(
            &sybil_gid,
            (sybil_count as u64) + 2,
            sybil_compiled.head_hashes.clone(),
            sybil_adm.device_id(),
            sybil_adm.sign_secret(),
            500,
            RosterOp::GroupMerge {
                merge_spec: MergeSpec {
                    direction: MergeDirection::AbsorbLoser,
                    peer_group_id: honest_gid.clone(),
                    peer_genesis_hash: honest_gen.event_id.clone(),
                    peer_head_hashes: honest_compiled.head_hashes.clone(),
                    co_signer_device_id: honest_adm.device_id().to_string(),
                    co_signer_sign_pub: *honest_adm.sign_public(),
                    co_signature: honest_adm.sign(&sybil_pre).to_vec(),
                    loser_roster_proof_hash: honest_proof_hash,
                    winner_roster_proof_hash: None,
                    winner_selection: MergeWinnerSelection::NonInteractiveGenesisAsc,
                    imported_members: honest_compiled.members.clone(),
                    imported_revoked_ids: vec![],
                },
                key_rotation: None,
            },
        )
        .unwrap();
        let mut sybil_attempt_dag = sybil_events;
        sybil_attempt_dag.push(sybil_takeover);
        prop_assert!(matches!(
            compile_roster_with_context(&sybil_attempt_dag, &anti_sybil_proofs, None),
            Err(RosterError::InvalidMergeProof(_))
        ));

        // 3b. Smaller honest group (smaller genesisEventId) absorbing larger Sybil group under NonInteractiveGenesisAsc SUCCEEDS!
        let honest_pre = canonical_group_merge_preimage(
            &honest_gid,
            &sybil_gid,
            &honest_compiled.head_hashes,
            &sybil_compiled.head_hashes,
            &sybil_compiled.members,
            &[],
            &MergeWinnerSelection::NonInteractiveGenesisAsc,
        )
        .unwrap();
        let honest_absorb = build_and_sign_event(
            &honest_gid,
            2,
            honest_compiled.head_hashes.clone(),
            honest_adm.device_id(),
            honest_adm.sign_secret(),
            501,
            RosterOp::GroupMerge {
                merge_spec: MergeSpec {
                    direction: MergeDirection::AbsorbLoser,
                    peer_group_id: sybil_gid,
                    peer_genesis_hash: sybil_gen.event_id,
                    peer_head_hashes: sybil_compiled.head_hashes.clone(),
                    co_signer_device_id: sybil_adm.device_id().to_string(),
                    co_signer_sign_pub: *sybil_adm.sign_public(),
                    co_signature: sybil_adm.sign(&honest_pre).to_vec(),
                    loser_roster_proof_hash: sybil_proof_hash,
                    winner_roster_proof_hash: None,
                    winner_selection: MergeWinnerSelection::NonInteractiveGenesisAsc,
                    imported_members: sybil_compiled.members.clone(),
                    imported_revoked_ids: vec![],
                },
                key_rotation: None,
            },
        )
        .unwrap();
        let merged_honest =
            compile_roster_with_context(&[honest_gen, honest_absorb], &anti_sybil_proofs, None)
                .unwrap();
        prop_assert_eq!(merged_honest.members.len(), 2 + sybil_count);
    }
}

// ============================================================================
// Category 6 (250 + 150 + 150 = 550 cases): 256-window originSeq permanent
// replay rejection, cross-groupId watermark isolation, stale channelGeneration
// -> 409, and ephemeralJoinToken 3-state anti-pre-consumption (429 -> 410)
// ============================================================================

proptest! {
    #![proptest_config(ProptestConfig::with_cases(250))]

    #[test]
    fn g6_cat6a_origin_watermark_256_replay_and_cross_group_isolation(
        seq_ops in prop::collection::vec(1u64..1500, 10..=60),
        large_jump in 257u64..10_000,
    ) {
        let mut store = OriginWatermarkStore::new();
        let g1 = "npg_cat6groupalpha000000000000";
        let g2 = "npg_cat6groupbeta0000000000000";
        let origin = "npd_sharedorigin00000000000000";

        // Zero is ALWAYS InvalidSeq
        prop_assert_eq!(store.check_and_advance(g1, origin, 0), WatermarkVerdict::InvalidSeq);

        // Reference model for g1
        let mut ref_high: u64 = 0;
        let mut ref_seen: HashSet<u64> = HashSet::new();
        for &seq in &seq_ops {
            let expected = if ref_high == 0 || seq > ref_high {
                ref_high = seq;
                ref_seen.insert(seq);
                WatermarkVerdict::Accepted
            } else if ref_high - seq >= 256 {
                WatermarkVerdict::ExpiredReplay
            } else if ref_seen.contains(&seq) {
                WatermarkVerdict::Duplicate
            } else {
                ref_seen.insert(seq);
                WatermarkVerdict::Accepted
            };

            prop_assert_eq!(store.peek(g1, origin, seq), expected);
            prop_assert_eq!(store.check_and_advance(g1, origin, seq), expected);
            // Any accepted seq immediately becomes Duplicate on replay
            if expected == WatermarkVerdict::Accepted {
                prop_assert_eq!(store.check_and_advance(g1, origin, seq), WatermarkVerdict::Duplicate);
            }
        }

        // Large jump (> 256) permanently expires ALL previous sequences <= new_high - 256
        let jumped = ref_high.saturating_add(large_jump);
        prop_assert_eq!(store.check_and_advance(g1, origin, jumped), WatermarkVerdict::Accepted);
        for &old_seq in &seq_ops {
            prop_assert_eq!(store.check_and_advance(g1, origin, old_seq), WatermarkVerdict::ExpiredReplay);
        }
        prop_assert_eq!(
            store.check_and_advance(g1, origin, jumped - 256),
            WatermarkVerdict::ExpiredReplay
        );
        prop_assert_eq!(
            store.check_and_advance(g1, origin, jumped - 255),
            WatermarkVerdict::Accepted
        );
        prop_assert_eq!(
            store.check_and_advance(g1, origin, jumped - 255),
            WatermarkVerdict::Duplicate
        );

        // 32-byte BE serialization roundtrip matches exact state
        let wm = *store.get(g1, origin).unwrap();
        let restored = OriginWatermark::from_high_seq_and_be_bytes(wm.high_seq, wm.bitmap_to_be_bytes());
        prop_assert_eq!(restored, wm);

        // Cross-group isolation: same originDeviceId in g2 accepts seq 1 independently!
        prop_assert_eq!(store.check_and_advance(g2, origin, 1), WatermarkVerdict::Accepted);
        prop_assert_eq!(store.check_and_advance(g2, origin, 1), WatermarkVerdict::Duplicate);
        // Resetting g1 MUST NOT affect g2
        prop_assert_eq!(store.reset_group(g1), 1);
        prop_assert_eq!(store.check_and_advance(g1, origin, 1), WatermarkVerdict::Accepted);
        prop_assert_eq!(store.check_and_advance(g2, origin, 1), WatermarkVerdict::Duplicate);
    }
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(150))]

    #[test]
    fn g6_cat6b_channel_generation_promotions_drain_and_stale_409(
        promotions in 1usize..=15,
        start_time in 10_000u64..1_000_000,
        in_flight in 1u32..=5,
        step_ms in 100u64..=5_000,
    ) {
        let mut now = start_time;
        let mut arbiter = ChannelGenerationArbiter::with_initial_primary(
            "npd_local_owner",
            DeviceClass::Extension,
            "npd_remote_peer",
            DeviceClass::Desktop,
            1,
            RouteTier::Tier2,
            "10.0.0.1:49321",
            now,
        )
        .unwrap();

        let mut prev_primary_gen = 1u64;
        for step in 0..promotions {
            now = now.saturating_add(step_ms);
            let cand_gen = arbiter.allocate_next_generation().unwrap();
            let tier = if step % 2 == 0 { RouteTier::Tier1B } else { RouteTier::Tier1A };
            let ep = format!("192.168.1.{}:49321", (step % 200) + 10);

            arbiter.stage_candidate(cand_gen, tier, &ep, now).unwrap();
            prop_assert_eq!(
                arbiter
                    .validate_incoming_generation(cand_gen, IncomingFrameKind::HandshakeOrControl, now)
                    .unwrap(),
                GenerationSlot::Candidate
            );
            // Unpromoted candidate MUST reject Data frames!
            prop_assert_eq!(
                arbiter
                    .validate_incoming_generation(cand_gen, IncomingFrameKind::Data, now)
                    .unwrap_err(),
                ChannelError::CandidateNotPromoted {
                    candidate_gen: cand_gen,
                }
            );
            arbiter.mark_candidate_authenticated(cand_gen).unwrap();

            let outcome = arbiter
                .promote_candidate_with_in_flight(cand_gen, prev_primary_gen, tier, &ep, in_flight, now)
                .unwrap();
            prop_assert_eq!(outcome.new_primary.generation, cand_gen);
            let draining = outcome.draining.unwrap();
            prop_assert_eq!(draining.generation, prev_primary_gen);

            // Primary slot accepts normal Data frames
            prop_assert_eq!(
                arbiter
                    .validate_incoming_generation(cand_gen, IncomingFrameKind::Data, now)
                    .unwrap(),
                GenerationSlot::Primary
            );
            // Draining slot accepts in-flight responses within DRAIN_TIMEOUT_MS, rejects Data frames with 409!
            prop_assert_eq!(
                arbiter
                    .validate_incoming_generation(
                        prev_primary_gen,
                        IncomingFrameKind::InFlightResponse,
                        now + DRAIN_TIMEOUT_MS,
                    )
                    .unwrap(),
                GenerationSlot::DrainingResponse
            );
            prop_assert_eq!(
                arbiter
                    .validate_incoming_generation(prev_primary_gen, IncomingFrameKind::Data, now)
                    .unwrap_err(),
                ChannelError::StaleChannelGeneration {
                    status_code: STALE_CHANNEL_GEN_STATUS,
                    code: STALE_CHANNEL_GEN_CODE,
                    received_gen: prev_primary_gen,
                    current_primary_gen: cand_gen,
                }
            );
            // Past DRAIN_TIMEOUT_MS, even in-flight responses on draining gen return 409!
            prop_assert_eq!(
                arbiter
                    .validate_incoming_generation(
                        prev_primary_gen,
                        IncomingFrameKind::InFlightResponse,
                        now + DRAIN_TIMEOUT_MS + 1,
                    )
                    .unwrap_err(),
                ChannelError::StaleChannelGeneration {
                    status_code: STALE_CHANNEL_GEN_STATUS,
                    code: STALE_CHANNEL_GEN_CODE,
                    received_gen: prev_primary_gen,
                    current_primary_gen: cand_gen,
                }
            );
            // Any strictly older generation (< prev_primary_gen) ALWAYS rejects Data frames with 409 L1_STALE_CHANNEL_GEN!
            if prev_primary_gen > 1 {
                let stale = prev_primary_gen - 1;
                prop_assert_eq!(
                    arbiter
                        .validate_incoming_generation(stale, IncomingFrameKind::Data, now)
                        .unwrap_err(),
                    ChannelError::StaleChannelGeneration {
                        status_code: STALE_CHANNEL_GEN_STATUS,
                        code: STALE_CHANNEL_GEN_CODE,
                        received_gen: stale,
                        current_primary_gen: cand_gen,
                    }
                );
            }

            prev_primary_gen = cand_gen;
        }
    }
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(150))]

    #[test]
    fn g6_cat6c_ephemeral_token_3_state_anti_pre_consumption_429_and_410(
        created_at in 10_000u64..10_000_000,
        probe_count in 1usize..=8,
        probe_offset_ms in 1u64..=59_999,
        final_action in 0u8..3,
    ) {
        let mut sm = EphemeralTokenStateMachine::new(JoinMode::OneTimeTokenConfirm, created_at).unwrap();
        let t_claim1 = created_at + 1_000;
        let deadline = sm.begin_approval("npd_claimant_1", t_claim1).unwrap();
        prop_assert_eq!(deadline, t_claim1 + DEFAULT_APPROVAL_TIMEOUT_MS);

        // Concurrent probes during PENDING_APPROVAL MUST return 429 ApprovalBusy WITHOUT consuming token!
        for p in 0..probe_count {
            let t_probe = t_claim1 + (probe_offset_ms.min(DEFAULT_APPROVAL_TIMEOUT_MS - 1));
            let err = sm.begin_approval(format!("npd_attacker_{p}"), t_probe).unwrap_err();
            prop_assert_eq!(err.http_status(), 429);
            prop_assert_eq!(err, TokenError::ApprovalBusy);
            let is_pending = matches!(sm.state_at(t_probe), TokenState::PendingApproval { .. });
            prop_assert!(is_pending);
        }

        // Wrong claimant cannot approve
        let wrong_err = sm.approve_and_consume("npd_attacker_0", t_claim1 + 500).unwrap_err();
        prop_assert_eq!(wrong_err, TokenError::ClaimantMismatch);

        // After 60s approval timeout (and still before 180s TTL), token reverts to ACTIVE!
        let t_after_timeout = deadline;
        prop_assert_eq!(sm.state_at(t_after_timeout), TokenState::Active);

        // A legitimate second claimant can now claim the reverted ACTIVE token!
        let _deadline2 = sm.begin_approval("npd_claimant_2", t_after_timeout).unwrap();

        // Final termination path -> permanent 410 InviteConsumed
        match final_action {
            0 => {
                // Approved & VerifyAck delivered -> Consumed(Delivered)
                sm.approve_and_consume("npd_claimant_2", t_after_timeout + 500).unwrap();
                prop_assert_eq!(
                    sm.state_at(t_after_timeout + 500),
                    TokenState::Consumed {
                        reason: TokenConsumeReason::Delivered
                    }
                );
                let err = sm.begin_approval("npd_late", t_after_timeout + 600).unwrap_err();
                prop_assert_eq!(err.http_status(), 410);
                prop_assert_eq!(err, TokenError::InviteConsumed);
            }
            1 => {
                // Explicitly rejected/revoked -> Consumed(RejectedOrRevoked)
                sm.reject_or_revoke(t_after_timeout + 500).unwrap();
                prop_assert_eq!(
                    sm.state_at(t_after_timeout + 500),
                    TokenState::Consumed {
                        reason: TokenConsumeReason::RejectedOrRevoked
                    }
                );
                let err = sm.begin_approval("npd_late", t_after_timeout + 600).unwrap_err();
                prop_assert_eq!(err.http_status(), 410);
                prop_assert_eq!(err, TokenError::InviteConsumed);
            }
            _ => {
                // TTL expiry (> 180s) -> Consumed(Expired) -> 410
                let t_expired = sm.expires_at_ms() + 1;
                prop_assert_eq!(
                    sm.state_at(t_expired),
                    TokenState::Consumed {
                        reason: TokenConsumeReason::Expired
                    }
                );
                let err = sm.begin_approval("npd_late", t_expired).unwrap_err();
                prop_assert_eq!(err.http_status(), 410);
                prop_assert_eq!(err, TokenError::InviteConsumed);
            }
        }
    }
}

// ============================================================================
// R1 Adversarial Suite (M1A-CG-01..14) — Closing ALL M1A-CG-10 Blind Spots
// ============================================================================

/// Helper for constructing raw manually-signed events bypassing `build_and_sign_event`'s
/// automatic parent sorting/deduplication so malformed DAG inputs can be tested directly.
#[allow(clippy::too_many_arguments)]
fn build_raw_event_without_parent_normalization(
    group_id: &str,
    height: u64,
    parent_event_ids: Vec<String>,
    actor: &DeviceIdentity,
    display_timestamp_ms: u64,
    op: RosterOp,
) -> RosterEvent {
    let mut ev = RosterEvent {
        schema_version: ROSTER_SCHEMA_VERSION,
        event_id: String::new(),
        group_id: group_id.to_string(),
        height,
        parent_event_ids,
        actor_device_id: actor.device_id().to_string(),
        display_timestamp_ms,
        op,
        actor_signature: Vec::new(),
    };
    ev.event_id = compute_event_id(&ev).expect("compute event id");
    let preimage = canonical_event_sig_preimage(&ev.event_id).expect("sig preimage");
    ev.actor_signature = actor.sign(&preimage).to_vec();
    ev
}

// ----------------------------------------------------------------------------
// R1-A (100 cases): GROUP_MERGE REDIRECT_TO_WINNER adversarial tests (M1A-CG-01)
// ----------------------------------------------------------------------------

proptest! {
    #![proptest_config(ProptestConfig::with_cases(100))]

    #[test]
    fn m1a_cg01_group_merge_redirect_to_winner_adversarial(
        seed_a in any::<[u8; 16]>(),
        mut seed_b in any::<[u8; 16]>(),
        attack_kind in 0u8..7,
        use_explicit_choice in any::<bool>(),
    ) {
        if seed_a == seed_b {
            seed_b[0] ^= 0xFF;
        }
        let gid_a = group_id_from_bytes(&seed_a);
        let gid_b = group_id_from_bytes(&seed_b);

        let adm_a = identity_from_u8(140);
        let adm_b = identity_from_u8(141);
        let non_admin_w = identity_from_u8(142);
        let revoked_l = identity_from_u8(143);

        let kr_a = make_key_rotation_det(&gid_a, 1, 1, &[], &adm_a, &[&adm_a], &[0xA1; 32], 11);
        let gen_a = build_and_sign_event(
            &gid_a,
            1,
            vec![],
            adm_a.device_id(),
            adm_a.sign_secret(),
            100,
            RosterOp::Genesis {
                group_name: "Alpha".into(),
                creator_display_name: "AdmA".into(),
                creator_platform: "MACOS".into(),
                creator_sign_pub: *adm_a.sign_public(),
                creator_kx_pub: *adm_a.kx_public(),
                computed_machine_hint: None,
                key_rotation: kr_a,
            },
        )
        .unwrap();

        let kr_b = make_key_rotation_det(&gid_b, 1, 1, &[], &adm_b, &[&adm_b], &[0xB1; 32], 12);
        let gen_b = build_and_sign_event(
            &gid_b,
            1,
            vec![],
            adm_b.device_id(),
            adm_b.sign_secret(),
            100,
            RosterOp::Genesis {
                group_name: "Beta".into(),
                creator_display_name: "AdmB".into(),
                creator_platform: "WINDOWS".into(),
                creator_sign_pub: *adm_b.sign_public(),
                creator_kx_pub: *adm_b.kx_public(),
                computed_machine_hint: None,
                key_rotation: kr_b,
            },
        )
        .unwrap();

        // Pick winner = smaller genesisEventId, loser = larger genesisEventId
        let (w_gid, w_adm, w_gen, l_gid, l_adm, l_gen) = if gen_a.event_id < gen_b.event_id {
            (gid_a, adm_a, gen_a, gid_b, adm_b, gen_b)
        } else {
            (gid_b, adm_b, gen_b, gid_a, adm_a, gen_a)
        };

        // Add a non-admin MEMBER to winner group (for non-admin co-signer attack)
        let ji_non_adm = make_signed_join_intent(
            &w_gid,
            &w_adm,
            &non_admin_w,
            MemberRole::Member,
            vec![w_gen.event_id.clone()],
            "NonAdmW",
            142,
        );
        let w_add_member = build_and_sign_event(
            &w_gid,
            2,
            vec![w_gen.event_id.clone()],
            w_adm.device_id(),
            w_adm.sign_secret(),
            101,
            RosterOp::AddMember {
                join_intent: ji_non_adm,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();
        let winner_events = vec![w_gen.clone(), w_add_member];
        let winner_compiled = compile_roster(&winner_events).unwrap();
        let winner_proof_hash = compute_roster_proof_hash(&winner_events).unwrap();

        // Add and revoke a member in loser group (for omitted importedRevokedIds attack)
        let ji_rev = make_signed_join_intent(
            &l_gid,
            &l_adm,
            &revoked_l,
            MemberRole::Member,
            vec![l_gen.event_id.clone()],
            "RevL",
            143,
        );
        let l_add = build_and_sign_event(
            &l_gid,
            2,
            vec![l_gen.event_id.clone()],
            l_adm.device_id(),
            l_adm.sign_secret(),
            101,
            RosterOp::AddMember {
                join_intent: ji_rev,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();
        let l_kr2 = make_key_rotation_det(
            &l_gid,
            2,
            3,
            std::slice::from_ref(&l_add.event_id),
            &l_adm,
            &[&l_adm],
            &[0xC2; 32],
            22,
        );
        let l_rev = build_and_sign_event(
            &l_gid,
            3,
            vec![l_add.event_id.clone()],
            l_adm.device_id(),
            l_adm.sign_secret(),
            102,
            RosterOp::RevokeMember {
                revoke_spec: RevokeSpec {
                    target_device_id: revoked_l.device_id().to_string(),
                    reason: RevokeReason::Compromised,
                    replacement_device_id: None,
                },
                key_rotation: l_kr2,
            },
        )
        .unwrap();
        let loser_base = vec![l_gen.clone(), l_add, l_rev];
        let loser_compiled = compile_roster(&loser_base).unwrap();
        let loser_proof_hash = compute_roster_proof_hash(&loser_base).unwrap();
        let loser_revoked_ids: Vec<String> =
            loser_compiled.revoked.iter().map(|r| r.device_id.clone()).collect();

        let sel = if use_explicit_choice {
            MergeWinnerSelection::ExplicitDualAdminChoice {
                winner_group_id: w_gid.clone(),
            }
        } else {
            MergeWinnerSelection::NonInteractiveGenesisAsc
        };

        let valid_pre = canonical_group_merge_preimage(
            &w_gid,
            &l_gid,
            &winner_compiled.head_hashes,
            &loser_compiled.head_hashes,
            &loser_compiled.members,
            &loser_revoked_ids,
            &sel,
        )
        .unwrap();

        let valid_redirect = build_and_sign_event(
            &l_gid,
            4,
            loser_compiled.head_hashes.clone(),
            l_adm.device_id(),
            l_adm.sign_secret(),
            200,
            RosterOp::GroupMerge {
                merge_spec: MergeSpec {
                    direction: MergeDirection::RedirectToWinner,
                    peer_group_id: w_gid.clone(),
                    peer_genesis_hash: w_gen.event_id.clone(),
                    peer_head_hashes: winner_compiled.head_hashes.clone(),
                    co_signer_device_id: w_adm.device_id().to_string(),
                    co_signer_sign_pub: *w_adm.sign_public(),
                    co_signature: w_adm.sign(&valid_pre).to_vec(),
                    loser_roster_proof_hash: loser_proof_hash.clone(),
                    winner_roster_proof_hash: Some(winner_proof_hash.clone()),
                    winner_selection: sel.clone(),
                    imported_members: loser_compiled.members.clone(),
                    imported_revoked_ids: loser_revoked_ids.clone(),
                },
                key_rotation: None,
            },
        )
        .unwrap();

        let mut proofs = HashMap::new();
        proofs.insert(winner_proof_hash.clone(), winner_events.clone());
        proofs.insert(loser_proof_hash.clone(), loser_base.clone());

        // 1. Valid co-signed REDIRECT_TO_WINNER with verified winner proof SUCCEEDS!
        let mut valid_dag = loser_base.clone();
        valid_dag.push(valid_redirect.clone());
        let ok = compile_roster_with_context(&valid_dag, &proofs, None).unwrap();
        prop_assert_eq!(ok.compile_status, CompileStatus::Converged);

        // 2. Adversarial REDIRECT_TO_WINNER cases MUST fail with InvalidMergeProof!
        match attack_kind {
            0 => {
                // Missing winnerRosterProofHash (None)
                let bad_ev = build_and_sign_event(
                    &l_gid,
                    4,
                    loser_compiled.head_hashes.clone(),
                    l_adm.device_id(),
                    l_adm.sign_secret(),
                    201,
                    RosterOp::GroupMerge {
                        merge_spec: MergeSpec {
                            direction: MergeDirection::RedirectToWinner,
                            peer_group_id: w_gid.clone(),
                            peer_genesis_hash: w_gen.event_id.clone(),
                            peer_head_hashes: winner_compiled.head_hashes.clone(),
                            co_signer_device_id: w_adm.device_id().to_string(),
                            co_signer_sign_pub: *w_adm.sign_public(),
                            co_signature: w_adm.sign(&valid_pre).to_vec(),
                            loser_roster_proof_hash: loser_proof_hash.clone(),
                            winner_roster_proof_hash: None,
                            winner_selection: sel,
                            imported_members: loser_compiled.members.clone(),
                            imported_revoked_ids: loser_revoked_ids,
                        },
                        key_rotation: None,
                    },
                )
                .unwrap();
                let mut dag = loser_base;
                dag.push(bad_ev);
                prop_assert!(matches!(
                    compile_roster_with_context(&dag, &proofs, None),
                    Err(RosterError::InvalidMergeProof(_))
                ));
            }
            1 => {
                // Empty string winnerRosterProofHash
                let bad_ev = build_and_sign_event(
                    &l_gid,
                    4,
                    loser_compiled.head_hashes.clone(),
                    l_adm.device_id(),
                    l_adm.sign_secret(),
                    202,
                    RosterOp::GroupMerge {
                        merge_spec: MergeSpec {
                            direction: MergeDirection::RedirectToWinner,
                            peer_group_id: w_gid.clone(),
                            peer_genesis_hash: w_gen.event_id.clone(),
                            peer_head_hashes: winner_compiled.head_hashes.clone(),
                            co_signer_device_id: w_adm.device_id().to_string(),
                            co_signer_sign_pub: *w_adm.sign_public(),
                            co_signature: w_adm.sign(&valid_pre).to_vec(),
                            loser_roster_proof_hash: loser_proof_hash.clone(),
                            winner_roster_proof_hash: Some(String::new()),
                            winner_selection: sel,
                            imported_members: loser_compiled.members.clone(),
                            imported_revoked_ids: loser_revoked_ids,
                        },
                        key_rotation: None,
                    },
                )
                .unwrap();
                let mut dag = loser_base;
                dag.push(bad_ev);
                prop_assert!(matches!(
                    compile_roster_with_context(&dag, &proofs, None),
                    Err(RosterError::InvalidMergeProof(_))
                ));
            }
            2 => {
                // Winner proof missing from context map
                let empty_proofs: HashMap<String, Vec<RosterEvent>> = HashMap::new();
                prop_assert!(matches!(
                    compile_roster_with_context(&valid_dag, &empty_proofs, None),
                    Err(RosterError::InvalidMergeProof(_))
                ));
            }
            3 => {
                // Corrupted winner proof (truncated winner DAG under winner_proof_hash key)
                let mut corrupted = HashMap::new();
                corrupted.insert(winner_proof_hash.clone(), vec![w_gen]);
                prop_assert!(matches!(
                    compile_roster_with_context(&valid_dag, &corrupted, None),
                    Err(RosterError::InvalidMergeProof(_))
                ));
            }
            4 => {
                // Non-admin MEMBER in winner group co-signs REDIRECT_TO_WINNER -> REJECTED!
                let bad_ev = build_and_sign_event(
                    &l_gid,
                    4,
                    loser_compiled.head_hashes.clone(),
                    l_adm.device_id(),
                    l_adm.sign_secret(),
                    203,
                    RosterOp::GroupMerge {
                        merge_spec: MergeSpec {
                            direction: MergeDirection::RedirectToWinner,
                            peer_group_id: w_gid.clone(),
                            peer_genesis_hash: w_gen.event_id.clone(),
                            peer_head_hashes: winner_compiled.head_hashes.clone(),
                            co_signer_device_id: non_admin_w.device_id().to_string(),
                            co_signer_sign_pub: *non_admin_w.sign_public(),
                            co_signature: non_admin_w.sign(&valid_pre).to_vec(),
                            loser_roster_proof_hash: loser_proof_hash.clone(),
                            winner_roster_proof_hash: Some(winner_proof_hash),
                            winner_selection: sel,
                            imported_members: loser_compiled.members.clone(),
                            imported_revoked_ids: loser_revoked_ids,
                        },
                        key_rotation: None,
                    },
                )
                .unwrap();
                let mut dag = loser_base;
                dag.push(bad_ev);
                prop_assert!(matches!(
                    compile_roster_with_context(&dag, &proofs, None),
                    Err(RosterError::InvalidMergeProof(_))
                ));
            }
            5 => {
                // Conflicting NonInteractiveGenesisAsc winner rule:
                // Winner (smaller genesis) tries to REDIRECT_TO_WINNER toward loser (larger genesis)
                // under NonInteractiveGenesisAsc -> MUST be rejected!
                let bad_pre = canonical_group_merge_preimage(
                    &l_gid,
                    &w_gid,
                    &loser_compiled.head_hashes,
                    &winner_compiled.head_hashes,
                    &winner_compiled.members,
                    &[],
                    &MergeWinnerSelection::NonInteractiveGenesisAsc,
                )
                .unwrap();
                let bad_ev = build_and_sign_event(
                    &w_gid,
                    3,
                    winner_compiled.head_hashes.clone(),
                    w_adm.device_id(),
                    w_adm.sign_secret(),
                    204,
                    RosterOp::GroupMerge {
                        merge_spec: MergeSpec {
                            direction: MergeDirection::RedirectToWinner,
                            peer_group_id: l_gid,
                            peer_genesis_hash: l_gen.event_id,
                            peer_head_hashes: loser_compiled.head_hashes.clone(),
                            co_signer_device_id: l_adm.device_id().to_string(),
                            co_signer_sign_pub: *l_adm.sign_public(),
                            co_signature: l_adm.sign(&bad_pre).to_vec(),
                            loser_roster_proof_hash: winner_proof_hash,
                            winner_roster_proof_hash: Some(loser_proof_hash),
                            winner_selection: MergeWinnerSelection::NonInteractiveGenesisAsc,
                            imported_members: winner_compiled.members.clone(),
                            imported_revoked_ids: vec![],
                        },
                        key_rotation: None,
                    },
                )
                .unwrap();
                let mut dag = winner_events;
                dag.push(bad_ev);
                prop_assert!(matches!(
                    compile_roster_with_context(&dag, &proofs, None),
                    Err(RosterError::InvalidMergeProof(_))
                ));
            }
            _ => {
                // Omitted loser revoked member in importedRevokedIds on REDIRECT_TO_WINNER -> REJECTED!
                let bad_pre = canonical_group_merge_preimage(
                    &w_gid,
                    &l_gid,
                    &winner_compiled.head_hashes,
                    &loser_compiled.head_hashes,
                    &loser_compiled.members,
                    &[],
                    &sel,
                )
                .unwrap();
                let bad_ev = build_and_sign_event(
                    &l_gid,
                    4,
                    loser_compiled.head_hashes.clone(),
                    l_adm.device_id(),
                    l_adm.sign_secret(),
                    205,
                    RosterOp::GroupMerge {
                        merge_spec: MergeSpec {
                            direction: MergeDirection::RedirectToWinner,
                            peer_group_id: w_gid,
                            peer_genesis_hash: w_gen.event_id,
                            peer_head_hashes: winner_compiled.head_hashes.clone(),
                            co_signer_device_id: w_adm.device_id().to_string(),
                            co_signer_sign_pub: *w_adm.sign_public(),
                            co_signature: w_adm.sign(&bad_pre).to_vec(),
                            loser_roster_proof_hash: loser_proof_hash,
                            winner_roster_proof_hash: Some(winner_proof_hash),
                            winner_selection: sel,
                            imported_members: loser_compiled.members.clone(),
                            imported_revoked_ids: vec![],
                        },
                        key_rotation: None,
                    },
                )
                .unwrap();
                let mut dag = loser_base;
                dag.push(bad_ev);
                prop_assert!(matches!(
                    compile_roster_with_context(&dag, &proofs, None),
                    Err(RosterError::InvalidMergeProof(_))
                ));
            }
        }
    }
}

// ----------------------------------------------------------------------------
// R1-B (100 cases): Malformed DAG & parent/delivery permutation invariance (M1A-CG-10)
// ----------------------------------------------------------------------------

proptest! {
    #![proptest_config(ProptestConfig::with_cases(100))]

    #[test]
    fn m1a_cg10_malformed_dag_and_permutation_invariance(
        shuffle_seed_a in any::<u64>(),
        shuffle_seed_b in any::<u64>(),
        bad_height_mode in 0u8..4,
        malformed_case in 0u8..6,
    ) {
        let g = identity_from_u8(150);
        let a2 = identity_from_u8(151);
        let m1 = identity_from_u8(152);
        let m2 = identity_from_u8(153);
        let gid = "npg_malformeddagtest0000000000";

        let kr1 = make_key_rotation_det(gid, 1, 1, &[], &g, &[&g], &[0x11; 32], 1);
        let e1 = build_and_sign_event(
            gid,
            1,
            vec![],
            g.device_id(),
            g.sign_secret(),
            100,
            RosterOp::Genesis {
                group_name: "DagTest".into(),
                creator_display_name: "G".into(),
                creator_platform: "MACOS".into(),
                creator_sign_pub: *g.sign_public(),
                creator_kx_pub: *g.kx_public(),
                computed_machine_hint: None,
                key_rotation: kr1,
            },
        )
        .unwrap();

        let ji_a2 = make_signed_join_intent(gid, &g, &a2, MemberRole::Admin, vec![e1.event_id.clone()], "A2", 151);
        let e2 = build_and_sign_event(
            gid,
            2,
            vec![e1.event_id.clone()],
            g.device_id(),
            g.sign_secret(),
            101,
            RosterOp::AddMember {
                join_intent: ji_a2,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();

        // Two concurrent branches from e2 (diamond DAG)
        let ji_m1 = make_signed_join_intent(gid, &g, &m1, MemberRole::Member, vec![e2.event_id.clone()], "M1", 152);
        let e3a = build_and_sign_event(
            gid,
            3,
            vec![e2.event_id.clone()],
            g.device_id(),
            g.sign_secret(),
            102,
            RosterOp::AddMember {
                join_intent: ji_m1,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();

        let ji_m2 = make_signed_join_intent(gid, &a2, &m2, MemberRole::Member, vec![e2.event_id.clone()], "M2", 153);
        let e3b = build_and_sign_event(
            gid,
            3,
            vec![e2.event_id.clone()],
            a2.device_id(),
            a2.sign_secret(),
            103,
            RosterOp::AddMember {
                join_intent: ji_m2,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();

        // 1. Parent-order invariance in build_and_sign_event & delivery-order permutation invariance
        let parents_ab = vec![e3a.event_id.clone(), e3b.event_id.clone()];
        let parents_ba = vec![e3b.event_id.clone(), e3a.event_id.clone()];
        let kr_join_ab = make_key_rotation_det(gid, 2, 4, &parents_ab, &g, &[&g, &a2, &m1, &m2], &[0x44; 32], 44);
        let kr_join_ba = make_key_rotation_det(gid, 2, 4, &parents_ba, &g, &[&g, &a2, &m1, &m2], &[0x44; 32], 44);
        let e4_ab = build_and_sign_event(
            gid,
            4,
            parents_ab,
            g.device_id(),
            g.sign_secret(),
            104,
            RosterOp::RotateKey { key_rotation: kr_join_ab },
        )
        .unwrap();
        let e4_ba = build_and_sign_event(
            gid,
            4,
            parents_ba,
            g.device_id(),
            g.sign_secret(),
            104,
            RosterOp::RotateKey { key_rotation: kr_join_ba },
        )
        .unwrap();
        prop_assert_eq!(&e4_ab.event_id, &e4_ba.event_id);
        prop_assert_eq!(&e4_ab.parent_event_ids, &e4_ba.parent_event_ids);

        let diamond = vec![e1.clone(), e2.clone(), e3a.clone(), e3b.clone(), e4_ab];
        let mut perm_a = diamond.clone();
        let mut perm_b = diamond.clone();
        deterministic_shuffle(&mut perm_a, shuffle_seed_a);
        deterministic_shuffle(&mut perm_b, shuffle_seed_b);
        let compiled_orig = compile_roster(&diamond).unwrap();
        let compiled_a = compile_roster(&perm_a).unwrap();
        let compiled_b = compile_roster(&perm_b).unwrap();
        prop_assert_eq!(&compiled_a, &compiled_orig);
        prop_assert_eq!(&compiled_b, &compiled_orig);

        // 2. Malformed DAG cases MUST ALL be rejected!
        match malformed_case {
            0 => {
                // Missing parent
                let kr = make_key_rotation_det(gid, 2, 3, &["0".repeat(64)], &g, &[&g], &[0x55; 32], 5);
                let orphan = build_and_sign_event(
                    gid,
                    3,
                    vec!["0".repeat(64)],
                    g.device_id(),
                    g.sign_secret(),
                    200,
                    RosterOp::RotateKey { key_rotation: kr },
                )
                .unwrap();
                let is_missing_parent = matches!(
                    compile_roster(&[e1, e2, orphan]),
                    Err(RosterError::MissingParent { .. })
                );
                prop_assert!(is_missing_parent);
            }
            1 => {
                // Multiple GENESIS events
                let kr_g2 = make_key_rotation_det(gid, 1, 1, &[], &a2, &[&a2], &[0x66; 32], 6);
                let e1_dup = build_and_sign_event(
                    gid,
                    1,
                    vec![],
                    a2.device_id(),
                    a2.sign_secret(),
                    105,
                    RosterOp::Genesis {
                        group_name: "SecondGenesis".into(),
                        creator_display_name: "A2".into(),
                        creator_platform: "LINUX".into(),
                        creator_sign_pub: *a2.sign_public(),
                        creator_kx_pub: *a2.kx_public(),
                        computed_machine_hint: None,
                        key_rotation: kr_g2,
                    },
                )
                .unwrap();
                prop_assert_eq!(
                    compile_roster(&[e1, e1_dup]).unwrap_err(),
                    RosterError::MultipleGenesisEvents
                );
            }
            2 => {
                // Wrong height: off-by-1 (expected+1 or expected-1), 0, or 9999
                let bad_h = match bad_height_mode {
                    0 => 0u64,
                    1 => 1u64, // expected 2 (off-by-1 low)
                    2 => 3u64, // expected 2 (off-by-1 high)
                    _ => 9999u64,
                };
                let kr = make_key_rotation_det(gid, 2, bad_h, std::slice::from_ref(&e1.event_id), &g, &[&g], &[0x77; 32], 7);
                let bad_ev = build_and_sign_event(
                    gid,
                    bad_h,
                    vec![e1.event_id.clone()],
                    g.device_id(),
                    g.sign_secret(),
                    201,
                    RosterOp::RotateKey { key_rotation: kr },
                )
                .unwrap();
                let is_bad_height = matches!(
                    compile_roster(&[e1, bad_ev]),
                    Err(RosterError::InvalidHeight { expected: 2, actual, .. }) if actual == bad_h
                );
                prop_assert!(is_bad_height);
            }
            3 => {
                // Unsorted parentEventIds
                let mut descending = vec![e3a.event_id.clone(), e3b.event_id.clone()];
                descending.sort();
                descending.reverse();
                let kr = make_key_rotation_det(gid, 2, 4, &descending, &g, &[&g, &a2, &m1, &m2], &[0x88; 32], 8);
                let bad_ev = build_raw_event_without_parent_normalization(
                    gid,
                    4,
                    descending,
                    &g,
                    202,
                    RosterOp::RotateKey { key_rotation: kr },
                );
                prop_assert!(matches!(
                    compile_roster(&[e1, e2, e3a, e3b, bad_ev]),
                    Err(RosterError::UnsortedOrDuplicateParents(_))
                ));
            }
            4 => {
                // Duplicate parentEventIds
                let dup_parents = vec![e2.event_id.clone(), e2.event_id.clone()];
                let kr = make_key_rotation_det(gid, 2, 3, &dup_parents, &g, &[&g, &a2], &[0x89; 32], 9);
                let bad_ev = build_raw_event_without_parent_normalization(
                    gid,
                    3,
                    dup_parents,
                    &g,
                    203,
                    RosterOp::RotateKey { key_rotation: kr },
                );
                prop_assert!(matches!(
                    compile_roster(&[e1, e2, bad_ev]),
                    Err(RosterError::UnsortedOrDuplicateParents(_))
                ));
            }
            _ => {
                // Self-parent attempt (tampered parent_event_ids to self) + u64::MAX height cycle overflow
                let kr = make_key_rotation_det(gid, 2, 2, std::slice::from_ref(&e1.event_id), &g, &[&g], &[0x99; 32], 10);
                let mut self_parent_ev = build_and_sign_event(
                    gid,
                    2,
                    vec![e1.event_id.clone()],
                    g.device_id(),
                    g.sign_secret(),
                    204,
                    RosterOp::RotateKey { key_rotation: kr },
                )
                .unwrap();
                self_parent_ev.parent_event_ids = vec![self_parent_ev.event_id.clone()];
                let is_id_mismatch = matches!(
                    compile_roster(&[e1.clone(), self_parent_ev]),
                    Err(RosterError::EventIdMismatch { .. })
                );
                prop_assert!(is_id_mismatch);

                // Pruned checkpoint root at u64::MAX height with a child -> checked_add(1) overflow -> CycleDetected
                let pre = compile_roster(&[e1]).unwrap();
                let cp_pre = canonical_checkpoint_preimage(
                    gid,
                    u64::MAX,
                    &pre.compiled_state_hash,
                    pre.active_key_epoch,
                    &pre.active_key_event_id,
                    &pre.head_hashes,
                    &pre.members,
                    &[],
                )
                .unwrap();
                let max_h_cp = build_and_sign_event(
                    gid,
                    u64::MAX,
                    pre.head_hashes.clone(),
                    g.device_id(),
                    g.sign_secret(),
                    205,
                    RosterOp::Checkpoint {
                        checkpoint_spec: CheckpointSpec {
                            compiled_state_hash: pre.compiled_state_hash,
                            active_key_epoch: pre.active_key_epoch,
                            active_key_event_id: pre.active_key_event_id,
                            covered_head_hashes: pre.head_hashes,
                            quorum_signatures: vec![CheckpointSignature {
                                signer_device_id: g.device_id().to_string(),
                                signature: g.sign(&cp_pre).to_vec(),
                            }],
                            snapshot_active_members: pre.members,
                            snapshot_revoked_ids: vec![],
                        },
                    },
                )
                .unwrap();
                let child_kr = make_key_rotation_det(gid, 2, 1, std::slice::from_ref(&max_h_cp.event_id), &g, &[&g], &[0xAA; 32], 11);
                let child = build_and_sign_event(
                    gid,
                    1,
                    vec![max_h_cp.event_id.clone()],
                    g.device_id(),
                    g.sign_secret(),
                    206,
                    RosterOp::RotateKey { key_rotation: child_kr },
                )
                .unwrap();
                let anchors = [TrustedAnchorAdmin {
                    device_id: g.device_id().to_string(),
                    sign_public_key: *g.sign_public(),
                }];
                prop_assert_eq!(
                    compile_roster_with_context(&[max_h_cp, child], &HashMap::new(), Some(&anchors))
                        .unwrap_err(),
                    RosterError::CycleDetected
                );
            }
        }
    }
}

// ----------------------------------------------------------------------------
// R1-C (120 cases): Timestamp-grinding consensus invariance (M1A-CG-04)
// ----------------------------------------------------------------------------

proptest! {
    #![proptest_config(ProptestConfig::with_cases(120))]

    #[test]
    fn m1a_cg04_timestamp_grinding_consensus_invariance(
        ts_a in any::<u64>(),
        ts_b in any::<u64>(),
        gsk_a in any::<[u8; 32]>(),
        gsk_b in any::<[u8; 32]>(),
    ) {
        let a = identity_from_u8(160);
        let b = identity_from_u8(161);
        let gid = "npg_tsgrinding0000000000000000";

        let kr1 = make_key_rotation_det(gid, 1, 1, &[], &a, &[&a], &[0x11; 32], 1);
        let e1 = build_and_sign_event(
            gid,
            1,
            vec![],
            a.device_id(),
            a.sign_secret(),
            100,
            RosterOp::Genesis {
                group_name: "TSGrind".into(),
                creator_display_name: "A".into(),
                creator_platform: "MACOS".into(),
                creator_sign_pub: *a.sign_public(),
                creator_kx_pub: *a.kx_public(),
                computed_machine_hint: None,
                key_rotation: kr1,
            },
        )
        .unwrap();
        let ji_b = make_signed_join_intent(gid, &a, &b, MemberRole::Admin, vec![e1.event_id.clone()], "B", 161);
        let e2 = build_and_sign_event(
            gid,
            2,
            vec![e1.event_id.clone()],
            a.device_id(),
            a.sign_secret(),
            101,
            RosterOp::AddMember {
                join_intent: ji_b,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();

        // 1. Concurrent same-keyEpoch ROTATE_KEY: displayTimestampMs NEVER flips winning actor!
        let kr_a = make_key_rotation_det(gid, 2, 3, std::slice::from_ref(&e2.event_id), &a, &[&a, &b], &gsk_a, 21);
        let kr_b = make_key_rotation_det(gid, 2, 3, std::slice::from_ref(&e2.event_id), &b, &[&a, &b], &gsk_b, 22);

        let compile_rot = |ta: u64, tb: u64| {
            let ra = build_and_sign_event(
                gid,
                3,
                vec![e2.event_id.clone()],
                a.device_id(),
                a.sign_secret(),
                ta,
                RosterOp::RotateKey { key_rotation: kr_a.clone() },
            )
            .unwrap();
            let rb = build_and_sign_event(
                gid,
                3,
                vec![e2.event_id.clone()],
                b.device_id(),
                b.sign_secret(),
                tb,
                RosterOp::RotateKey { key_rotation: kr_b.clone() },
            )
            .unwrap();
            compile_roster(&[e1.clone(), e2.clone(), ra, rb]).unwrap()
        };

        let r_ref = compile_rot(0, u64::MAX);
        let r_flip = compile_rot(u64::MAX, 0);
        let r_rand = compile_rot(ts_a, ts_b);
        let r_swap = compile_rot(ts_b, ts_a);

        for cand in [&r_flip, &r_rand, &r_swap] {
            prop_assert_eq!(cand.active_key_epoch, 2);
            prop_assert_eq!(
                &cand.valid_key_rotations[0].actor_device_id,
                &r_ref.valid_key_rotations[0].actor_device_id
            );
            prop_assert_eq!(
                &cand.valid_key_rotations[0].consensus_tiebreak_id,
                &r_ref.valid_key_rotations[0].consensus_tiebreak_id
            );
        }

        // 2. 2-Admin concurrent mutual revocation conflict pair: displayTimestampMs NEVER flips ConflictDetail ordering!
        let kr_rev_a = make_key_rotation_det(gid, 3, 3, std::slice::from_ref(&e2.event_id), &a, &[&a], &gsk_a, 31);
        let kr_rev_b = make_key_rotation_det(gid, 3, 3, std::slice::from_ref(&e2.event_id), &b, &[&b], &gsk_b, 32);

        let compile_conflict = |ta: u64, tb: u64| {
            let rev_b_by_a = build_and_sign_event(
                gid,
                3,
                vec![e2.event_id.clone()],
                a.device_id(),
                a.sign_secret(),
                ta,
                RosterOp::RevokeMember {
                    revoke_spec: RevokeSpec {
                        target_device_id: b.device_id().to_string(),
                        reason: RevokeReason::Compromised,
                        replacement_device_id: None,
                    },
                    key_rotation: kr_rev_a.clone(),
                },
            )
            .unwrap();
            let rev_a_by_b = build_and_sign_event(
                gid,
                3,
                vec![e2.event_id.clone()],
                b.device_id(),
                b.sign_secret(),
                tb,
                RosterOp::RevokeMember {
                    revoke_spec: RevokeSpec {
                        target_device_id: a.device_id().to_string(),
                        reason: RevokeReason::Compromised,
                        replacement_device_id: None,
                    },
                    key_rotation: kr_rev_b.clone(),
                },
            )
            .unwrap();
            compile_roster(&[e1.clone(), e2.clone(), rev_b_by_a, rev_a_by_b]).unwrap()
        };

        let c_ref = compile_conflict(0, u64::MAX);
        let c_flip = compile_conflict(u64::MAX, 0);
        let c_rand = compile_conflict(ts_a, ts_b);
        let c_swap = compile_conflict(ts_b, ts_a);

        prop_assert_eq!(c_ref.compile_status, CompileStatus::ConflictUserResolve);
        let d_ref = c_ref.conflict_detail.as_ref().unwrap();
        for cand in [&c_flip, &c_rand, &c_swap] {
            prop_assert_eq!(cand.compile_status, CompileStatus::ConflictUserResolve);
            let d = cand.conflict_detail.as_ref().unwrap();
            prop_assert_eq!(&d.actor_a, &d_ref.actor_a);
            prop_assert_eq!(&d.target_a, &d_ref.target_a);
            prop_assert_eq!(&d.actor_b, &d_ref.actor_b);
            prop_assert_eq!(&d.target_b, &d_ref.target_b);
        }
    }
}

// ----------------------------------------------------------------------------
// R1-D (100 cases): CHECKPOINT partial frontier & pruned root tampering (M1A-CG-02)
// ----------------------------------------------------------------------------

proptest! {
    #![proptest_config(ProptestConfig::with_cases(100))]

    #[test]
    fn m1a_cg02_checkpoint_partial_frontier_and_pruned_root_tampering(
        pruned_attack in 0u8..7,
        frontier_attack in 0u8..3,
    ) {
        let a1 = identity_from_u8(170);
        let a2 = identity_from_u8(171);
        let victim = identity_from_u8(172);
        let m_extra = identity_from_u8(173);
        let gid = "npg_cpprunedfrontier0000000000";

        let kr1 = make_key_rotation_det(gid, 1, 1, &[], &a1, &[&a1], &[0x11; 32], 1);
        let e1 = build_and_sign_event(
            gid,
            1,
            vec![],
            a1.device_id(),
            a1.sign_secret(),
            100,
            RosterOp::Genesis {
                group_name: "CPTest".into(),
                creator_display_name: "A1".into(),
                creator_platform: "MACOS".into(),
                creator_sign_pub: *a1.sign_public(),
                creator_kx_pub: *a1.kx_public(),
                computed_machine_hint: None,
                key_rotation: kr1,
            },
        )
        .unwrap();

        let ji_a2 = make_signed_join_intent(gid, &a1, &a2, MemberRole::Admin, vec![e1.event_id.clone()], "A2", 171);
        let e2 = build_and_sign_event(
            gid,
            2,
            vec![e1.event_id.clone()],
            a1.device_id(),
            a1.sign_secret(),
            101,
            RosterOp::AddMember {
                join_intent: ji_a2,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();

        let ji_v = make_signed_join_intent(gid, &a1, &victim, MemberRole::Member, vec![e2.event_id.clone()], "Victim", 172);
        let e3 = build_and_sign_event(
            gid,
            3,
            vec![e2.event_id.clone()],
            a1.device_id(),
            a1.sign_secret(),
            102,
            RosterOp::AddMember {
                join_intent: ji_v,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();

        // Fork at h=4: branch 1 adds m_extra; branch 2 revokes victim!
        let ji_m = make_signed_join_intent(gid, &a2, &m_extra, MemberRole::Member, vec![e3.event_id.clone()], "Extra", 173);
        let b1_add = build_and_sign_event(
            gid,
            4,
            vec![e3.event_id.clone()],
            a2.device_id(),
            a2.sign_secret(),
            103,
            RosterOp::AddMember {
                join_intent: ji_m,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();

        let kr_rev = make_key_rotation_det(
            gid,
            2,
            4,
            std::slice::from_ref(&e3.event_id),
            &a1,
            &[&a1, &a2],
            &[0x22; 32],
            2,
        );
        let b2_revoke = build_and_sign_event(
            gid,
            4,
            vec![e3.event_id.clone()],
            a1.device_id(),
            a1.sign_secret(),
            104,
            RosterOp::RevokeMember {
                revoke_spec: RevokeSpec {
                    target_device_id: victim.device_id().to_string(),
                    reason: RevokeReason::Compromised,
                    replacement_device_id: None,
                },
                key_rotation: kr_rev,
            },
        )
        .unwrap();

        let base_events = vec![e1, e2, e3.clone(), b1_add.clone(), b2_revoke.clone()];
        let pre_full = compile_roster(&base_events).unwrap();
        let pre_revoked_ids: Vec<String> =
            pre_full.revoked.iter().map(|r| r.device_id.clone()).collect();
        let anchors = [
            TrustedAnchorAdmin {
                device_id: a1.device_id().to_string(),
                sign_public_key: *a1.sign_public(),
            },
            TrustedAnchorAdmin {
                device_id: a2.device_id().to_string(),
                sign_public_key: *a2.sign_public(),
            },
        ];

        // 1. Partial frontier / non-antichain / epoch mismatch attacks on full-DAG CHECKPOINT
        let bad_frontier_cp = match frontier_attack {
            0 => {
                // Parents include both [b1_add, b2_revoke], but coveredHeadHashes omits b2_revoke!
                let partial_heads = vec![b1_add.event_id.clone()];
                let pre_img = canonical_checkpoint_preimage(
                    gid,
                    5,
                    &pre_full.compiled_state_hash,
                    pre_full.active_key_epoch,
                    &pre_full.active_key_event_id,
                    &partial_heads,
                    &pre_full.members,
                    &pre_revoked_ids,
                )
                .unwrap();
                build_and_sign_event(
                    gid,
                    5,
                    pre_full.head_hashes.clone(),
                    a1.device_id(),
                    a1.sign_secret(),
                    300,
                    RosterOp::Checkpoint {
                        checkpoint_spec: CheckpointSpec {
                            compiled_state_hash: pre_full.compiled_state_hash.clone(),
                            active_key_epoch: pre_full.active_key_epoch,
                            active_key_event_id: pre_full.active_key_event_id.clone(),
                            covered_head_hashes: partial_heads,
                            quorum_signatures: vec![
                                CheckpointSignature {
                                    signer_device_id: a1.device_id().to_string(),
                                    signature: a1.sign(&pre_img).to_vec(),
                                },
                                CheckpointSignature {
                                    signer_device_id: a2.device_id().to_string(),
                                    signature: a2.sign(&pre_img).to_vec(),
                                },
                            ],
                            snapshot_active_members: pre_full.members.clone(),
                            snapshot_revoked_ids: pre_revoked_ids.clone(),
                        },
                    },
                )
                .unwrap()
            }
            1 => {
                // Non-antichain: includes ancestor e3 alongside its descendant b1_add!
                let mut non_antichain = vec![e3.event_id.clone(), b1_add.event_id.clone(), b2_revoke.event_id.clone()];
                non_antichain.sort();
                let pre_img = canonical_checkpoint_preimage(
                    gid,
                    5,
                    &pre_full.compiled_state_hash,
                    pre_full.active_key_epoch,
                    &pre_full.active_key_event_id,
                    &non_antichain,
                    &pre_full.members,
                    &pre_revoked_ids,
                )
                .unwrap();
                build_and_sign_event(
                    gid,
                    5,
                    non_antichain.clone(),
                    a1.device_id(),
                    a1.sign_secret(),
                    301,
                    RosterOp::Checkpoint {
                        checkpoint_spec: CheckpointSpec {
                            compiled_state_hash: pre_full.compiled_state_hash.clone(),
                            active_key_epoch: pre_full.active_key_epoch,
                            active_key_event_id: pre_full.active_key_event_id.clone(),
                            covered_head_hashes: non_antichain,
                            quorum_signatures: vec![
                                CheckpointSignature {
                                    signer_device_id: a1.device_id().to_string(),
                                    signature: a1.sign(&pre_img).to_vec(),
                                },
                                CheckpointSignature {
                                    signer_device_id: a2.device_id().to_string(),
                                    signature: a2.sign(&pre_img).to_vec(),
                                },
                            ],
                            snapshot_active_members: pre_full.members.clone(),
                            snapshot_revoked_ids: pre_revoked_ids.clone(),
                        },
                    },
                )
                .unwrap()
            }
            _ => {
                // Wrong active_key_epoch in CheckpointSpec
                let wrong_epoch = pre_full.active_key_epoch + 1;
                let pre_img = canonical_checkpoint_preimage(
                    gid,
                    5,
                    &pre_full.compiled_state_hash,
                    wrong_epoch,
                    &pre_full.active_key_event_id,
                    &pre_full.head_hashes,
                    &pre_full.members,
                    &pre_revoked_ids,
                )
                .unwrap();
                build_and_sign_event(
                    gid,
                    5,
                    pre_full.head_hashes.clone(),
                    a1.device_id(),
                    a1.sign_secret(),
                    302,
                    RosterOp::Checkpoint {
                        checkpoint_spec: CheckpointSpec {
                            compiled_state_hash: pre_full.compiled_state_hash.clone(),
                            active_key_epoch: wrong_epoch,
                            active_key_event_id: pre_full.active_key_event_id.clone(),
                            covered_head_hashes: pre_full.head_hashes.clone(),
                            quorum_signatures: vec![
                                CheckpointSignature {
                                    signer_device_id: a1.device_id().to_string(),
                                    signature: a1.sign(&pre_img).to_vec(),
                                },
                                CheckpointSignature {
                                    signer_device_id: a2.device_id().to_string(),
                                    signature: a2.sign(&pre_img).to_vec(),
                                },
                            ],
                            snapshot_active_members: pre_full.members.clone(),
                            snapshot_revoked_ids: pre_revoked_ids.clone(),
                        },
                    },
                )
                .unwrap()
            }
        };
        let mut with_bad_frontier = base_events;
        with_bad_frontier.push(bad_frontier_cp);
        prop_assert!(matches!(
            compile_roster(&with_bad_frontier),
            Err(RosterError::InvalidCheckpoint(_))
        ));

        // 2. Valid pruned checkpoint root (no GENESIS, compiled with trusted anchors) SUCCEEDS!
        let valid_cp_pre = canonical_checkpoint_preimage(
            gid,
            5,
            &pre_full.compiled_state_hash,
            pre_full.active_key_epoch,
            &pre_full.active_key_event_id,
            &pre_full.head_hashes,
            &pre_full.members,
            &pre_revoked_ids,
        )
        .unwrap();
        let valid_pruned_cp = build_and_sign_event(
            gid,
            5,
            pre_full.head_hashes.clone(),
            a1.device_id(),
            a1.sign_secret(),
            310,
            RosterOp::Checkpoint {
                checkpoint_spec: CheckpointSpec {
                    compiled_state_hash: pre_full.compiled_state_hash.clone(),
                    active_key_epoch: pre_full.active_key_epoch,
                    active_key_event_id: pre_full.active_key_event_id.clone(),
                    covered_head_hashes: pre_full.head_hashes.clone(),
                    quorum_signatures: vec![
                        CheckpointSignature {
                            signer_device_id: a1.device_id().to_string(),
                            signature: a1.sign(&valid_cp_pre).to_vec(),
                        },
                        CheckpointSignature {
                            signer_device_id: a2.device_id().to_string(),
                            signature: a2.sign(&valid_cp_pre).to_vec(),
                        },
                    ],
                    snapshot_active_members: pre_full.members.clone(),
                    snapshot_revoked_ids: pre_revoked_ids.clone(),
                },
            },
        )
        .unwrap();
        let pruned_ok = compile_roster_with_context(
            std::slice::from_ref(&valid_pruned_cp),
            &HashMap::new(),
            Some(&anchors),
        )
        .unwrap();
        prop_assert_eq!(pruned_ok.active_key_epoch, pre_full.active_key_epoch);
        prop_assert_eq!(&pruned_ok.active_key_event_id, &pre_full.active_key_event_id);
        prop_assert_eq!(pruned_ok.members.len(), pre_full.members.len());
        prop_assert_eq!(pruned_ok.revoked.len(), pre_full.revoked.len());

        // 3. Pruned checkpoint root tampering MUST ALL be rejected with InvalidCheckpoint!
        let mut tampered_members = pre_full.members.clone();
        let mut tampered_revoked = pre_revoked_ids.clone();
        let mut tampered_epoch = pre_full.active_key_epoch;
        let mut recompute_hash = true;

        match pruned_attack {
            0 => {
                // Forged deviceId (does not match sign_public_key)
                tampered_members[0].device_id = "npd_forgeddeviceid000000000000".into();
            }
            1 => {
                // Low-order kx_public_key
                tampered_members[0].kx_public_key = [0u8; 32];
            }
            2 => {
                // Duplicate active member
                let dup = tampered_members[0].clone();
                tampered_members.push(dup);
            }
            3 => {
                // active ∩ revoked != ∅ (active member also listed in revoked_ids)
                tampered_revoked.push(tampered_members[0].device_id.clone());
            }
            4 => {
                // Tampered compiledStateHash (re-signed by quorum!)
                recompute_hash = false;
            }
            5 => {
                // Invalid activeKeyEpoch == 0
                tampered_epoch = 0;
            }
            _ => {
                // Invalid activeKeyEpoch == u64::MAX
                tampered_epoch = u64::MAX;
            }
        }

        let tampered_hash = if recompute_hash {
            compute_compiled_state_hash(
                gid,
                tampered_epoch,
                &pre_full.active_key_event_id,
                &pre_full.head_hashes,
                &tampered_members,
                &tampered_revoked,
            )
            .unwrap()
        } else {
            let mut h = pre_full.compiled_state_hash.clone();
            h.replace_range(0..1, if h.starts_with('0') { "1" } else { "0" });
            h
        };
        let t_pre = canonical_checkpoint_preimage(
            gid,
            5,
            &tampered_hash,
            tampered_epoch,
            &pre_full.active_key_event_id,
            &pre_full.head_hashes,
            &tampered_members,
            &tampered_revoked,
        )
        .unwrap();
        let tampered_cp = build_and_sign_event(
            gid,
            5,
            pre_full.head_hashes,
            a1.device_id(),
            a1.sign_secret(),
            311,
            RosterOp::Checkpoint {
                checkpoint_spec: CheckpointSpec {
                    compiled_state_hash: tampered_hash,
                    active_key_epoch: tampered_epoch,
                    active_key_event_id: pre_full.active_key_event_id,
                    covered_head_hashes: valid_pruned_cp.parent_event_ids,
                    quorum_signatures: vec![
                        CheckpointSignature {
                            signer_device_id: a1.device_id().to_string(),
                            signature: a1.sign(&t_pre).to_vec(),
                        },
                        CheckpointSignature {
                            signer_device_id: a2.device_id().to_string(),
                            signature: a2.sign(&t_pre).to_vec(),
                        },
                    ],
                    snapshot_active_members: tampered_members,
                    snapshot_revoked_ids: tampered_revoked,
                },
            },
        )
        .unwrap();

        prop_assert!(matches!(
            compile_roster_with_context(&[tampered_cp], &HashMap::new(), Some(&anchors)),
            Err(RosterError::InvalidCheckpoint(_))
        ));
    }
}

// ----------------------------------------------------------------------------
// R1-E (100 cases): Malformed / revoked-recipient KeyRotationSpec (M1A-CG-03)
// ----------------------------------------------------------------------------

proptest! {
    #![proptest_config(ProptestConfig::with_cases(100))]

    #[test]
    fn m1a_cg03_malformed_and_revoked_recipient_key_rotation(
        attack_kind in 0u8..8,
        bad_ct_len in (0usize..=96).prop_filter("ciphertext len != 48", |&l| l != 48),
        low_order_idx in 0usize..6,
    ) {
        let admin = identity_from_u8(180);
        let revoked_dev = identity_from_u8(181);
        let unknown_dev = identity_from_u8(182);
        let gid = "npg_keyrotmalformed00000000000";

        let kr1 = make_key_rotation_det(gid, 1, 1, &[], &admin, &[&admin], &[0x11; 32], 1);
        let e1 = build_and_sign_event(
            gid,
            1,
            vec![],
            admin.device_id(),
            admin.sign_secret(),
            100,
            RosterOp::Genesis {
                group_name: "KeyRotTest".into(),
                creator_display_name: "Admin".into(),
                creator_platform: "MACOS".into(),
                creator_sign_pub: *admin.sign_public(),
                creator_kx_pub: *admin.kx_public(),
                computed_machine_hint: None,
                key_rotation: kr1,
            },
        )
        .unwrap();

        let ji_r = make_signed_join_intent(gid, &admin, &revoked_dev, MemberRole::Member, vec![e1.event_id.clone()], "Rev", 181);
        let e2 = build_and_sign_event(
            gid,
            2,
            vec![e1.event_id.clone()],
            admin.device_id(),
            admin.sign_secret(),
            101,
            RosterOp::AddMember {
                join_intent: ji_r,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();

        let kr2 = make_key_rotation_det(gid, 2, 3, std::slice::from_ref(&e2.event_id), &admin, &[&admin], &[0x22; 32], 2);
        let e3 = build_and_sign_event(
            gid,
            3,
            vec![e2.event_id.clone()],
            admin.device_id(),
            admin.sign_secret(),
            102,
            RosterOp::RevokeMember {
                revoke_spec: RevokeSpec {
                    target_device_id: revoked_dev.device_id().to_string(),
                    reason: RevokeReason::Compromised,
                    replacement_device_id: None,
                },
                key_rotation: kr2,
            },
        )
        .unwrap();

        let low_order_pts: [&str; 6] = [
            "0000000000000000000000000000000000000000000000000000000000000000",
            "0100000000000000000000000000000000000000000000000000000000000000",
            "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800",
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
            "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
        ];
        let low_order_pub: [u8; 32] = hex::decode(low_order_pts[low_order_idx])
            .unwrap()
            .try_into()
            .unwrap();

        let parents = vec![e3.event_id.clone()];
        let base_kr = make_key_rotation_det(gid, 3, 4, &parents, &admin, &[&admin], &[0x33; 32], 3);

        let bad_kr = match attack_kind {
            0 => {
                // Empty wrappedGskByDevice
                KeyRotationSpec {
                    wrap_version: 1,
                    new_key_epoch: 3,
                    wrapped_gsk_by_device: BTreeMap::new(),
                }
            }
            1 => {
                // Historically revoked recipient included!
                make_key_rotation_det(gid, 3, 4, &parents, &admin, &[&admin, &revoked_dev], &[0x33; 32], 3)
            }
            2 => {
                // Unknown non-member recipient included!
                make_key_rotation_det(gid, 3, 4, &parents, &admin, &[&admin, &unknown_dev], &[0x33; 32], 3)
            }
            3 => {
                // Low-order ephemeral_kx_pub
                let mut kr = base_kr;
                kr.wrapped_gsk_by_device.get_mut(admin.device_id()).unwrap().ephemeral_kx_pub =
                    low_order_pub;
                kr
            }
            4 => {
                // Ciphertext length != 48
                let mut kr = base_kr;
                kr.wrapped_gsk_by_device.get_mut(admin.device_id()).unwrap().ciphertext =
                    vec![0xAB; bad_ct_len];
                kr
            }
            5 => {
                // new_key_epoch == u64::MAX
                let mut kr = base_kr;
                kr.new_key_epoch = u64::MAX;
                kr
            }
            6 => {
                // new_key_epoch == 0
                let mut kr = base_kr;
                kr.new_key_epoch = 0;
                kr
            }
            _ => {
                // Invalid wrap_version != 1
                let mut kr = base_kr;
                kr.wrap_version = 2;
                kr
            }
        };

        let bad_rot = build_and_sign_event(
            gid,
            4,
            parents,
            admin.device_id(),
            admin.sign_secret(),
            200,
            RosterOp::RotateKey { key_rotation: bad_kr },
        )
        .unwrap();

        prop_assert!(matches!(
            compile_roster(&[e1, e2, e3, bad_rot]),
            Err(RosterError::InvalidKeyRotation(_))
        ));
    }
}

// ----------------------------------------------------------------------------
// R1-F (150 cases + unit): Live JoinIntent::verify_against_session transplant
// & strict Ed25519 small-order / malleable signature rejection (M1A-CG-05/06)
// ----------------------------------------------------------------------------

proptest! {
    #![proptest_config(ProptestConfig::with_cases(150))]

    #[test]
    fn m1a_cg06_live_join_intent_cross_session_transplant_rejection(
        session_id in any::<[u8; 16]>(),
        nonce_a in any::<[u8; 16]>(),
        nonce_b in any::<[u8; 16]>(),
        transcript_hash in any::<[u8; 32]>(),
        expires_at_ms in 10_000u64..10_000_000_000,
        flip_idx_16 in 0usize..16,
        flip_idx_32 in 0usize..32,
        flip_mask in 1u8..=255,
    ) {
        let inviter = identity_from_u8(190);
        let other_inviter = identity_from_u8(191);
        let target = identity_from_u8(192);
        let gid = "npg_livejoinintent000000000000";
        let other_gid = "npg_othergroup0000000000000000";

        let mut ji = JoinIntent {
            protocol_version: 4,
            group_id: gid.to_string(),
            inviter_device_id: inviter.device_id().to_string(),
            inviter_sign_pub: *inviter.sign_public(),
            target_device_id: target.device_id().to_string(),
            target_sign_pub: *target.sign_public(),
            target_kx_pub: *target.kx_public(),
            requested_role: MemberRole::Member,
            session_id,
            nonce_a,
            nonce_b,
            spake_transcript_hash: transcript_hash,
            roster_head_hashes: vec!["h1".into()],
            expires_at_ms,
            display_name: "Target".into(),
            platform: "MACOS".into(),
            member_acceptance_sig: Vec::new(),
        };
        ji.sign(target.sign_secret()).unwrap();

        let valid_ctx = LivePairingSessionContext {
            expected_group_id: gid,
            expected_inviter_device_id: inviter.device_id(),
            expected_inviter_sign_pub: inviter.sign_public(),
            expected_session_id: &session_id,
            expected_nonce_a: &nonce_a,
            expected_nonce_b: &nonce_b,
            expected_spake_transcript_hash: &transcript_hash,
            now_ms: expires_at_ms,
        };
        prop_assert!(ji.verify_against_session(&valid_ctx).is_ok());
        prop_assert!(ji.verify_historical_signature_only().is_ok());

        // Transplant 1: wrong spakeTranscriptHash
        let mut wrong_th = transcript_hash;
        wrong_th[flip_idx_32] ^= flip_mask;
        let ctx_th = LivePairingSessionContext {
            expected_spake_transcript_hash: &wrong_th,
            ..valid_ctx
        };
        prop_assert_eq!(
            ji.verify_against_session(&ctx_th).unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("spake_transcript_hash")
        );

        // Transplant 2: wrong sessionId
        let mut wrong_sid = session_id;
        wrong_sid[flip_idx_16] ^= flip_mask;
        let ctx_sid = LivePairingSessionContext {
            expected_session_id: &wrong_sid,
            ..valid_ctx
        };
        prop_assert_eq!(
            ji.verify_against_session(&ctx_sid).unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("session_id")
        );

        // Transplant 3: wrong nonceA
        let mut wrong_na = nonce_a;
        wrong_na[flip_idx_16] ^= flip_mask;
        let ctx_na = LivePairingSessionContext {
            expected_nonce_a: &wrong_na,
            ..valid_ctx
        };
        prop_assert_eq!(
            ji.verify_against_session(&ctx_na).unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("nonce_a")
        );

        // Transplant 4: wrong nonceB
        let mut wrong_nb = nonce_b;
        wrong_nb[flip_idx_16] ^= flip_mask;
        let ctx_nb = LivePairingSessionContext {
            expected_nonce_b: &wrong_nb,
            ..valid_ctx
        };
        prop_assert_eq!(
            ji.verify_against_session(&ctx_nb).unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("nonce_b")
        );

        // Transplant 5: wrong groupId
        let ctx_gid = LivePairingSessionContext {
            expected_group_id: other_gid,
            ..valid_ctx
        };
        prop_assert_eq!(
            ji.verify_against_session(&ctx_gid).unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("group_id")
        );

        // Transplant 6: wrong inviter deviceId / signPub
        let ctx_inv_id = LivePairingSessionContext {
            expected_inviter_device_id: other_inviter.device_id(),
            ..valid_ctx
        };
        prop_assert_eq!(
            ji.verify_against_session(&ctx_inv_id).unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("inviter_device_id")
        );
        let ctx_inv_pub = LivePairingSessionContext {
            expected_inviter_sign_pub: other_inviter.sign_public(),
            ..valid_ctx
        };
        prop_assert_eq!(
            ji.verify_against_session(&ctx_inv_pub).unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("inviter_sign_pub")
        );

        // Transplant 7: expired now_ms > expires_at_ms
        let ctx_exp = LivePairingSessionContext {
            now_ms: expires_at_ms + 1,
            ..valid_ctx
        };
        prop_assert_eq!(
            ji.verify_against_session(&ctx_exp).unwrap_err(),
            Spake2Error::JoinIntentExpired
        );
        // Historical signature-only verification still succeeds after expiry (for historical DAG replay)
        prop_assert!(ji.verify_historical_signature_only().is_ok());
    }
}

#[test]
fn m1a_cg05_ed25519_verify_rejects_small_order_keys_and_malleable_signatures() {
    let msg = b"nemessix-v4-strict-ed25519-check";

    // 1. Small-order identity point (order 1) public key with R = identity, S = 0
    let mut identity_pt = [0u8; 32];
    identity_pt[0] = 1;
    let mut sig_id = [0u8; 64];
    sig_id[..32].copy_from_slice(&identity_pt);
    assert!(ed25519_verify(&identity_pt, msg, &sig_id).is_err());
    assert!(ed25519_verify_strict(&identity_pt, msg, &sig_id).is_err());

    // 2. Small-order point (order 2) public key
    let mut order2_pt = [0xffu8; 32];
    order2_pt[0] = 0xec;
    order2_pt[31] = 0x7f;
    let mut sig_order2 = [0u8; 64];
    sig_order2[..32].copy_from_slice(&order2_pt);
    assert!(ed25519_verify(&order2_pt, msg, &sig_order2).is_err());
    assert!(ed25519_verify_strict(&order2_pt, msg, &sig_order2).is_err());

    // 3. Malleable signature S' = S + L (Ed25519 order L)
    let id = identity_from_u8(195);
    let valid_sig = id.sign(msg);
    assert!(ed25519_verify(id.sign_public(), msg, &valid_sig).is_ok());

    const ED25519_ORDER_L: [u8; 32] = [
        0xed, 0xd3, 0xf5, 0x5c, 0x1a, 0x63, 0x12, 0x58, 0xd6, 0x9c, 0xf7, 0xa2, 0xde, 0xf9, 0xde,
        0x14, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x00, 0x10,
    ];
    let mut malleable = valid_sig;
    let mut carry = 0u16;
    for i in 0..32 {
        let sum = u16::from(malleable[32 + i]) + u16::from(ED25519_ORDER_L[i]) + carry;
        malleable[32 + i] = (sum & 0xFF) as u8;
        carry = sum >> 8;
    }
    assert_eq!(carry, 0);
    assert_eq!(
        ed25519_verify(id.sign_public(), msg, &malleable).unwrap_err(),
        IdentityError::InvalidSignature
    );

    // 4. Small-order R component
    let mut small_r = valid_sig;
    small_r[..32].copy_from_slice(&identity_pt);
    assert_eq!(
        ed25519_verify(id.sign_public(), msg, &small_r).unwrap_err(),
        IdentityError::InvalidSignature
    );
}

// ----------------------------------------------------------------------------
// R1-G (150 cases + unit): ContentManifest whole-file fileSha256, path dedup,
// DoS limits, OriginWatermarkStore::restore invariants, hopPath (M1A-CG-09/12)
// ----------------------------------------------------------------------------

proptest! {
    #![proptest_config(ProptestConfig::with_cases(150))]

    #[test]
    fn m1a_cg09_12_manifest_whole_file_hash_path_dedup_watermark_restore_and_hop_path(
        payload in prop::collection::vec(any::<u8>(), 1..=512),
        chunk_size in 16u32..=128,
        bad_high_seq in 1u64..255,
    ) {
        let chunks: Vec<&[u8]> = payload.chunks(chunk_size as usize).collect();
        let chunk_hashes: Vec<String> = chunks.iter().map(|c| sha256_hex(c)).collect();
        let real_file_sha = sha256_hex(&payload);

        let manifest = ContentManifest {
            manifest_version: 1,
            total_size: payload.len() as u64,
            file_count: 1,
            files: vec![ManifestFileEntry {
                rel_path: "Docs/Report.bin".into(),
                size: payload.len() as u64,
                file_sha256: real_file_sha.clone(),
                chunk_size,
                chunk_count: chunk_hashes.len() as u32,
                chunk_sha256_list: chunk_hashes.clone(),
            }],
            preview_thumbnail_bytes: None,
        };

        // 1. Valid multi-chunk streaming verification passes finish()
        let mut verifier = ManifestFileVerifier::new(&manifest, 0).unwrap();
        for (idx, chunk) in chunks.iter().enumerate() {
            verifier.push_chunk(idx as u32, chunk).unwrap();
        }
        prop_assert!(verifier.finish().is_ok());

        // 2. Valid per-chunk hashes + corrupted whole-file fileSha256 MUST fail finish() with FileHashMismatch!
        let mut bad_sha = real_file_sha.clone();
        bad_sha.replace_range(0..1, if bad_sha.starts_with('0') { "1" } else { "0" });
        let mut bad_manifest = manifest.clone();
        bad_manifest.files[0].file_sha256 = bad_sha.clone();
        let mut bad_verifier = ManifestFileVerifier::new(&bad_manifest, 0).unwrap();
        for (idx, chunk) in chunks.iter().enumerate() {
            bad_verifier.push_chunk(idx as u32, chunk).unwrap();
        }
        prop_assert_eq!(
            bad_verifier.finish().unwrap_err(),
            DedupError::FileHashMismatch {
                file_idx: 0,
                expected: bad_sha,
                actual: real_file_sha,
            }
        );

        // 3. Out-of-order chunk push MUST fail with OutOfOrderChunk!
        let mut ooo_verifier = ManifestFileVerifier::new(&manifest, 0).unwrap();
        if chunks.len() >= 2 {
            prop_assert_eq!(
                ooo_verifier.push_chunk(1, chunks[1]).unwrap_err(),
                DedupError::OutOfOrderChunk {
                    file_idx: 0,
                    expected: 0,
                    actual: 1,
                }
            );
            // Incomplete file fails finish()
            ooo_verifier.push_chunk(0, chunks[0]).unwrap();
            let is_incomplete = matches!(
                ooo_verifier.finish(),
                Err(DedupError::IncompleteFile { file_idx: 0, .. })
            );
            prop_assert!(is_incomplete);
        } else {
            prop_assert_eq!(
                ooo_verifier.push_chunk(1, chunks[0]).unwrap_err(),
                DedupError::OutOfOrderChunk {
                    file_idx: 0,
                    expected: 0,
                    actual: 1,
                }
            );
        }

        // 4. Case-colliding duplicate rel_path MUST fail with DuplicatePath!
        let mut dup_manifest = manifest.clone();
        let mut second = dup_manifest.files[0].clone();
        second.rel_path = "docs/report.BIN".into();
        dup_manifest.files.push(second);
        dup_manifest.file_count = 2;
        dup_manifest.total_size = (payload.len() as u64) * 2;
        prop_assert!(matches!(
            dup_manifest.validate_manifest(),
            Err(DedupError::DuplicatePath(_))
        ));

        // 5. Invalid OriginWatermarkStore::restore invariants MUST fail with InvalidWatermarkState!
        let mut store = OriginWatermarkStore::new();
        // 5a: high_seq == 0 with non-zero bitmap
        prop_assert_eq!(
            store
                .restore("g1", "d1", OriginWatermark { high_seq: 0, seen_bitmap: [1, 0, 0, 0] })
                .unwrap_err(),
            DedupError::InvalidWatermarkState
        );
        // 5b: high_seq > 0 with bit 0 clear
        prop_assert_eq!(
            store
                .restore("g1", "d1", OriginWatermark { high_seq: bad_high_seq, seen_bitmap: [0, 0, 0, 0] })
                .unwrap_err(),
            DedupError::InvalidWatermarkState
        );
        // 5c: 0 < high_seq < 256 with bit at offset == high_seq set (implies seq == 0!)
        let mut illegal_bm = [1u64, 0, 0, 0];
        let off = bad_high_seq as usize;
        illegal_bm[off / 64] |= 1u64 << (off % 64);
        prop_assert_eq!(
            store
                .restore("g1", "d1", OriginWatermark { high_seq: bad_high_seq, seen_bitmap: illegal_bm })
                .unwrap_err(),
            DedupError::InvalidWatermarkState
        );
    }
}

#[test]
fn m1a_cg09_12_manifest_dos_limits_and_hop_path_guards() {
    let empty_sha = sha256_hex(b"");

    // 1. Exceed MAX_MANIFEST_FILES
    let too_many_files: Vec<ManifestFileEntry> = (0..=MAX_MANIFEST_FILES)
        .map(|i| ManifestFileEntry {
            rel_path: format!("f_{i}.txt"),
            size: 0,
            file_sha256: empty_sha.clone(),
            chunk_size: 64,
            chunk_count: 0,
            chunk_sha256_list: vec![],
        })
        .collect();
    let m_files = ContentManifest {
        manifest_version: 1,
        total_size: 0,
        file_count: too_many_files.len() as u32,
        files: too_many_files,
        preview_thumbnail_bytes: None,
    };
    assert!(matches!(
        m_files.validate_manifest(),
        Err(DedupError::ManifestLimitExceeded(_))
    ));

    // 2. Exceed MAX_MANIFEST_CHUNK_SIZE
    let m_csize = ContentManifest {
        manifest_version: 1,
        total_size: 0,
        file_count: 1,
        files: vec![ManifestFileEntry {
            rel_path: "a.bin".into(),
            size: 0,
            file_sha256: empty_sha.clone(),
            chunk_size: MAX_MANIFEST_CHUNK_SIZE + 1,
            chunk_count: 0,
            chunk_sha256_list: vec![],
        }],
        preview_thumbnail_bytes: None,
    };
    assert!(matches!(
        m_csize.validate_manifest(),
        Err(DedupError::ManifestLimitExceeded(_))
    ));

    // 3. Exceed MAX_MANIFEST_CHUNKS_PER_FILE
    let m_cper = ContentManifest {
        manifest_version: 1,
        total_size: u64::from(MAX_MANIFEST_CHUNKS_PER_FILE + 1),
        file_count: 1,
        files: vec![ManifestFileEntry {
            rel_path: "a.bin".into(),
            size: u64::from(MAX_MANIFEST_CHUNKS_PER_FILE + 1),
            file_sha256: empty_sha.clone(),
            chunk_size: 1,
            chunk_count: MAX_MANIFEST_CHUNKS_PER_FILE + 1,
            chunk_sha256_list: vec![],
        }],
        preview_thumbnail_bytes: None,
    };
    assert!(matches!(
        m_cper.validate_manifest(),
        Err(DedupError::ManifestLimitExceeded(_))
    ));

    // 4. Exceed MAX_MANIFEST_TOTAL_CHUNKS across multiple files
    let per_file = MAX_MANIFEST_CHUNKS_PER_FILE;
    let file_chunks = vec![empty_sha.clone(); per_file as usize];
    let m_total_chunks = ContentManifest {
        manifest_version: 1,
        total_size: u64::from(per_file) * 3,
        file_count: 3,
        files: (0..3)
            .map(|i| ManifestFileEntry {
                rel_path: format!("big_{i}.bin"),
                size: u64::from(per_file),
                file_sha256: empty_sha.clone(),
                chunk_size: 1,
                chunk_count: per_file,
                chunk_sha256_list: file_chunks.clone(),
            })
            .collect(),
        preview_thumbnail_bytes: None,
    };
    assert!(u64::from(per_file) * 3 > MAX_MANIFEST_TOTAL_CHUNKS as u64);
    assert!(matches!(
        m_total_chunks.validate_manifest(),
        Err(DedupError::ManifestLimitExceeded(_))
    ));

    // 5. Exceed MAX_MANIFEST_TOTAL_SIZE
    let m_tsize = ContentManifest {
        manifest_version: 1,
        total_size: MAX_MANIFEST_TOTAL_SIZE + 1,
        file_count: 0,
        files: vec![],
        preview_thumbnail_bytes: None,
    };
    assert!(matches!(
        m_tsize.validate_manifest(),
        Err(DedupError::ManifestLimitExceeded(_))
    ));

    // 6. hopPath empty / whitespace / duplicate / self-loop / max-hops guards
    assert_eq!(validate_hop_path("", &[]), HopVerdict::InvalidHopId);
    assert_eq!(validate_hop_path("   ", &[]), HopVerdict::InvalidHopId);
    assert_eq!(
        validate_hop_path("npd_local", &["".into()]),
        HopVerdict::InvalidHopId
    );
    assert_eq!(
        validate_hop_path("npd_local", &["npd_a".into(), " \t ".into()]),
        HopVerdict::InvalidHopId
    );
    assert_eq!(
        validate_hop_path("npd_local", &["npd_a".into(), "npd_a".into()]),
        HopVerdict::LoopDetected
    );
    assert_eq!(
        validate_hop_path("npd_local", &["npd_a".into(), "npd_local".into()]),
        HopVerdict::LoopDetected
    );
    assert_eq!(
        validate_hop_path("npd_local", &["npd_a".into(), "npd_b".into()]),
        HopVerdict::MaxHopsExceeded
    );
    assert_eq!(
        validate_hop_path("npd_local", &["npd_a".into()]),
        HopVerdict::Eligible
    );
}

// ----------------------------------------------------------------------------
// R1-H (150 cases): ChannelGenerationArbiter multi-draining-slot rapid promotions,
// single-owner enforcement, strict G+1, and u64::MAX overflow (M1A-CG-08)
// ----------------------------------------------------------------------------

proptest! {
    #![proptest_config(ProptestConfig::with_cases(150))]

    #[test]
    fn m1a_cg08_channel_multi_draining_rapid_promotions_owner_and_overflow(
        start_time in 10_000u64..1_000_000,
        step1_ms in 50u64..=350,
        step2_ms in 50u64..=350,
        step3_ms in 50u64..=350,
        in_flight in 1u32..=4,
    ) {
        let mut owner = ChannelGenerationArbiter::with_initial_primary(
            "npd_owner",
            DeviceClass::Extension,
            "npd_non_owner",
            DeviceClass::Desktop,
            1,
            RouteTier::Tier2,
            "10.0.0.1:49321",
            start_time,
        )
        .unwrap();
        prop_assert!(owner.is_local_owner());

        // Non-owner MUST fail allocate_next_generation with NotChannelOwner!
        let mut non_owner = ChannelGenerationArbiter::with_initial_primary(
            "npd_non_owner",
            DeviceClass::Desktop,
            "npd_owner",
            DeviceClass::Extension,
            1,
            RouteTier::Tier2,
            "10.0.0.1:49321",
            start_time,
        )
        .unwrap();
        prop_assert!(!non_owner.is_local_owner());
        prop_assert_eq!(
            non_owner.allocate_next_generation().unwrap_err(),
            ChannelError::NotChannelOwner {
                local_device_id: "npd_non_owner".into(),
                owner_device_id: "npd_owner".into(),
            }
        );
        // Non-owner MUST also fail direct stage/auth/promote mutators AND forged accept_owner_* (M1A-CG-08-RES)!
        prop_assert!(
            matches!(
                non_owner.stage_candidate(2, RouteTier::Tier1A, "192.168.1.2:49321", start_time + 5),
                Err(ChannelError::NotChannelOwner { .. })
            ),
            "non-owner stage_candidate must fail with NotChannelOwner"
        );
        prop_assert!(
            matches!(
                non_owner.mark_candidate_authenticated(2),
                Err(ChannelError::NotChannelOwner { .. })
            ),
            "non-owner mark_candidate_authenticated must fail with NotChannelOwner"
        );
        prop_assert!(
            matches!(
                non_owner.promote_candidate(2, 1, RouteTier::Tier1A, "192.168.1.2:49321", start_time + 5),
                Err(ChannelError::NotChannelOwner { .. })
            ),
            "non-owner promote_candidate must fail with NotChannelOwner"
        );
        prop_assert!(
            matches!(
                non_owner.accept_owner_candidate("npd_impostor", 2, RouteTier::Tier1A, "192.168.1.2:49321", start_time + 5),
                Err(ChannelError::NotChannelOwner { .. })
            ),
            "forged accept_owner_candidate must fail with NotChannelOwner"
        );
        // Responder accepts genuine remote Owner's controlled promotion cleanly!
        non_owner
            .accept_owner_candidate("npd_owner", 2, RouteTier::Tier1A, "192.168.1.2:49321", start_time + 5)
            .unwrap();
        non_owner
            .mark_owner_candidate_authenticated("npd_owner", 2)
            .unwrap();
        let resp_outcome = non_owner
            .accept_owner_promotion("npd_owner", 2, 1, RouteTier::Tier1A, "192.168.1.2:49321", 1, start_time + 10)
            .unwrap();
        prop_assert_eq!(resp_outcome.new_primary.generation, 2);

        // Skipping generation (G+2) rejected with InvalidGenerationOrder!
        prop_assert_eq!(
            owner
                .stage_candidate(3, RouteTier::Tier1A, "192.168.1.3:49321", start_time + 10)
                .unwrap_err(),
            ChannelError::InvalidGenerationOrder {
                new_gen: 3,
                expected_old_gen: 1,
                actual_primary_gen: 1,
            }
        );

        // Rapid consecutive promotions: gen 1 -> gen 2 -> gen 3 -> gen 4 within < 2s!
        let t2 = start_time + step1_ms;
        let t3 = t2 + step2_ms;
        let t4 = t3 + step3_ms;
        prop_assert!(t4 <= start_time + step1_ms + DRAIN_TIMEOUT_MS);

        for (step_idx, (expected_gen, t_now)) in [(2u64, t2), (3u64, t3), (4u64, t4)].into_iter().enumerate() {
            let next_gen = owner.allocate_next_generation().unwrap();
            prop_assert_eq!(next_gen, expected_gen);
            let ep = format!("192.168.1.{}:49321", 10 + step_idx);
            owner.stage_candidate(next_gen, RouteTier::Tier1A, &ep, t_now).unwrap();

            // Unpromoted candidate rejects Data & InFlightResponse, accepts HandshakeOrControl
            prop_assert_eq!(
                owner
                    .validate_incoming_generation(next_gen, IncomingFrameKind::HandshakeOrControl, t_now)
                    .unwrap(),
                GenerationSlot::Candidate
            );
            prop_assert_eq!(
                owner
                    .validate_incoming_generation(next_gen, IncomingFrameKind::Data, t_now)
                    .unwrap_err(),
                ChannelError::CandidateNotPromoted { candidate_gen: next_gen }
            );
            prop_assert_eq!(
                owner
                    .validate_incoming_generation(next_gen, IncomingFrameKind::InFlightResponse, t_now)
                    .unwrap_err(),
                ChannelError::CandidateNotPromoted { candidate_gen: next_gen }
            );

            // Unauthenticated candidate promotion MUST fail with CandidateNotAuthenticated!
            prop_assert_eq!(
                owner
                    .promote_candidate_with_in_flight(next_gen, next_gen - 1, RouteTier::Tier1A, &ep, in_flight, t_now)
                    .unwrap_err(),
                ChannelError::CandidateNotAuthenticated { generation: next_gen }
            );

            owner.mark_candidate_authenticated(next_gen).unwrap();
            owner
                .promote_candidate_with_in_flight(next_gen, next_gen - 1, RouteTier::Tier1A, &ep, in_flight, t_now)
                .unwrap();
        }

        // ALL THREE earlier generations (1, 2, 3) MUST remain active draining slots at t4!
        prop_assert_eq!(owner.draining_slots().len(), 3);
        for old_gen in [1u64, 2, 3] {
            // InFlightResponse accepted!
            prop_assert_eq!(
                owner
                    .validate_incoming_generation(old_gen, IncomingFrameKind::InFlightResponse, t4)
                    .unwrap(),
                GenerationSlot::DrainingResponse
            );
            // Data frame rejected with 409 L1_STALE_CHANNEL_GEN!
            prop_assert_eq!(
                owner
                    .validate_incoming_generation(old_gen, IncomingFrameKind::Data, t4)
                    .unwrap_err(),
                ChannelError::StaleChannelGeneration {
                    status_code: STALE_CHANNEL_GEN_STATUS,
                    code: STALE_CHANNEL_GEN_CODE,
                    received_gen: old_gen,
                    current_primary_gen: 4,
                }
            );
        }

        // Complete all in-flight responses for gen 1 -> gen 1 removed while gen 2 & 3 stay active!
        for _ in 0..in_flight {
            prop_assert!(owner.record_in_flight_complete(1, t4));
        }
        let gen1_expired = matches!(
            owner.validate_incoming_generation(1, IncomingFrameKind::InFlightResponse, t4),
            Err(ChannelError::StaleChannelGeneration { received_gen: 1, current_primary_gen: 4, .. })
        );
        prop_assert!(gen1_expired);
        prop_assert_eq!(
            owner.validate_incoming_generation(2, IncomingFrameKind::InFlightResponse, t4).unwrap(),
            GenerationSlot::DrainingResponse
        );

        // Past gen 3's deadline, all draining slots are expired
        let after_all = t4 + DRAIN_TIMEOUT_MS + 1;
        let gen3_expired = matches!(
            owner.validate_incoming_generation(3, IncomingFrameKind::InFlightResponse, after_all),
            Err(ChannelError::StaleChannelGeneration { received_gen: 3, current_primary_gen: 4, .. })
        );
        prop_assert!(gen3_expired);

        // u64::MAX overflow returns Err(GenerationOverflow) with ZERO panic!
        let mut max_arb = ChannelGenerationArbiter::with_initial_primary(
            "npd_owner",
            DeviceClass::Extension,
            "npd_non_owner",
            DeviceClass::Desktop,
            u64::MAX,
            RouteTier::Tier1A,
            "192.168.1.99:49321",
            t4,
        )
        .unwrap();
        prop_assert_eq!(
            max_arb.allocate_next_generation().unwrap_err(),
            ChannelError::GenerationOverflow
        );
        prop_assert_eq!(
            max_arb
                .stage_candidate(u64::MAX, RouteTier::Tier1A, "192.168.1.100:49321", t4)
                .unwrap_err(),
            ChannelError::GenerationOverflow
        );
        prop_assert_eq!(
            max_arb
                .promote_candidate(u64::MAX, u64::MAX, RouteTier::Tier1A, "192.168.1.100:49321", t4)
                .unwrap_err(),
            ChannelError::GenerationOverflow
        );
    }
}

// ----------------------------------------------------------------------------
// R1-I (50 cases + unit): FFI boundary & output fidelity (M1A-CG-07, M1A-CG-14)
// ----------------------------------------------------------------------------

unsafe fn take_ffi_json(ptr: *mut c_char) -> serde_json::Value {
    assert!(!ptr.is_null(), "FFI returned null pointer");
    let raw = CStr::from_ptr(ptr)
        .to_str()
        .expect("FFI output must be valid UTF-8")
        .to_string();
    nemessix_core_free_string(ptr);
    serde_json::from_str(&raw).expect("FFI output must be valid JSON envelope")
}

#[test]
fn m1a_cg07_14_ffi_sync_boundary_null_malformed_utf8_oversized_and_roundtrips() {
    unsafe {
        // Freeing null pointer is a safe no-op
        nemessix_core_free_string(std::ptr::null_mut());

        // 1. Null pointers rejected cleanly with ok=false across all input-taking sync FFI exports
        for ptr in [
            nemessix_core_sync_derive_device_id(std::ptr::null()),
            nemessix_core_sync_compute_machine_hint(std::ptr::null()),
            nemessix_core_sync_encode_invite(std::ptr::null()),
            nemessix_core_sync_decode_verify_invite(std::ptr::null()),
            nemessix_core_sync_redact_invite_uris(std::ptr::null()),
            nemessix_core_sync_compile_roster(std::ptr::null()),
            nemessix_core_sync_classify_local_route(std::ptr::null()),
            nemessix_core_sync_advance_watermark(std::ptr::null()),
        ] {
            let v = take_ffi_json(ptr);
            assert_eq!(v["ok"], false, "expected ok=false for null input: {v}");
            assert!(v["error"].as_str().unwrap_or("").contains("null"));
        }

        // 2. Malformed JSON rejected cleanly
        let bad_json = CString::new("{not-valid-json").unwrap();
        for ptr in [
            nemessix_core_sync_compute_machine_hint(bad_json.as_ptr()),
            nemessix_core_sync_encode_invite(bad_json.as_ptr()),
            nemessix_core_sync_decode_verify_invite(bad_json.as_ptr()),
            nemessix_core_sync_compile_roster(bad_json.as_ptr()),
            nemessix_core_sync_classify_local_route(bad_json.as_ptr()),
            nemessix_core_sync_advance_watermark(bad_json.as_ptr()),
        ] {
            let v = take_ffi_json(ptr);
            assert_eq!(v["ok"], false, "expected ok=false for malformed JSON: {v}");
        }

        // 3. Invalid UTF-8 rejected cleanly
        let bad_utf8: [u8; 4] = [0xFF, 0xFE, 0xFD, 0x00];
        let bad_utf8_ptr = bad_utf8.as_ptr().cast::<c_char>();
        for ptr in [
            nemessix_core_sync_derive_device_id(bad_utf8_ptr),
            nemessix_core_sync_redact_invite_uris(bad_utf8_ptr),
            nemessix_core_sync_compile_roster(bad_utf8_ptr),
        ] {
            let v = take_ffi_json(ptr);
            assert_eq!(v["ok"], false);
            assert!(v["error"].as_str().unwrap_or("").contains("UTF-8"));
        }

        // 4. Oversized input (> 16 MiB cap) rejected cleanly without OOM or UB
        let mut oversized = vec![b' '; 16 * 1024 * 1024 + 32];
        oversized.push(0);
        let v_big = take_ffi_json(nemessix_core_sync_redact_invite_uris(
            oversized.as_ptr().cast::<c_char>(),
        ));
        assert_eq!(v_big["ok"], false);
        assert!(v_big["error"].as_str().unwrap_or("").contains("safety cap"));

        // 5. Valid roundtrips across identity, deviceId, watermark (including invalid restore!),
        //    route classification, invite redaction, and roster compilation
        let gen_v = take_ffi_json(nemessix_core_sync_generate_identity());
        assert_eq!(gen_v["ok"], true);
        let dev_id = gen_v["data"]["deviceId"].as_str().unwrap().to_string();
        let sign_pub_b64 = gen_v["data"]["signPublicKeyB64"].as_str().unwrap();
        let sign_pub_c = CString::new(sign_pub_b64).unwrap();
        let derived_v = take_ffi_json(nemessix_core_sync_derive_device_id(sign_pub_c.as_ptr()));
        assert_eq!(derived_v["ok"], true);
        assert_eq!(derived_v["data"].as_str(), Some(dev_id.as_str()));

        // Invalid restored watermark (high_seq > 0 with all-zero bitmap) rejected via FFI!
        let bad_wm_req = CString::new(
            serde_json::json!({
                "groupId": "npg_ffiwatermark00000000000000",
                "originDeviceId": dev_id,
                "highSeq": 10,
                "seenBitmapB64": BASE64_STANDARD.encode([0u8; 32]),
                "originSeq": 11,
            })
            .to_string(),
        )
        .unwrap();
        let bad_wm_v = take_ffi_json(nemessix_core_sync_advance_watermark(bad_wm_req.as_ptr()));
        assert_eq!(bad_wm_v["ok"], false);

        // Valid watermark advance via FFI
        let ok_wm_req = CString::new(
            serde_json::json!({
                "groupId": "npg_ffiwatermark00000000000000",
                "originDeviceId": dev_id,
                "highSeq": 0,
                "originSeq": 42,
            })
            .to_string(),
        )
        .unwrap();
        let ok_wm_v = take_ffi_json(nemessix_core_sync_advance_watermark(ok_wm_req.as_ptr()));
        assert_eq!(ok_wm_v["ok"], true);
        assert_eq!(ok_wm_v["data"]["verdict"], "Accepted");
        assert_eq!(ok_wm_v["data"]["highSeq"], 42);

        // Classify local route via FFI
        let route_req = CString::new(
            serde_json::json!({
                "device_id": dev_id,
                "endpoint": "192.168.1.50:49321",
                "ip": "192.168.1.50",
                "prefix_len": 24,
                "interface_name": "en0",
                "interface_kind": "WiredEthernet",
                "is_on_link": true,
                "enable_wan_relay": false,
            })
            .to_string(),
        )
        .unwrap();
        let route_v = take_ffi_json(nemessix_core_sync_classify_local_route(route_req.as_ptr()));
        assert_eq!(route_v["ok"], true);
        assert_eq!(route_v["data"]["tier"], "Tier1A");
        assert_eq!(route_v["data"]["excluded"], false);

        // Compile roster via FFI matches Rust compile_roster bit-for-bit!
        let admin = identity_from_u8(200);
        let gid = "npg_fficompileroster0000000000";
        let kr1 = make_key_rotation_det(gid, 1, 1, &[], &admin, &[&admin], &[0x71; 32], 71);
        let g_ev = build_and_sign_event(
            gid,
            1,
            vec![],
            admin.device_id(),
            admin.sign_secret(),
            1000,
            RosterOp::Genesis {
                group_name: "FFIGroup".into(),
                creator_display_name: "Admin".into(),
                creator_platform: "MACOS".into(),
                creator_sign_pub: *admin.sign_public(),
                creator_kx_pub: *admin.kx_public(),
                computed_machine_hint: None,
                key_rotation: kr1,
            },
        )
        .unwrap();
        let expected_compiled = compile_roster(std::slice::from_ref(&g_ev)).unwrap();
        let compile_req = CString::new(
            serde_json::json!({
                "events": [g_ev],
            })
            .to_string(),
        )
        .unwrap();
        let compile_v = take_ffi_json(nemessix_core_sync_compile_roster(compile_req.as_ptr()));
        assert_eq!(compile_v["ok"], true);
        assert_eq!(
            compile_v["data"]["compiledStateHash"].as_str(),
            Some(expected_compiled.compiled_state_hash.as_str())
        );
        assert_eq!(compile_v["data"]["activeKeyEpoch"], 1);
    }
}

proptest! {
    #![proptest_config(ProptestConfig::with_cases(50))]

    #[test]
    fn m1a_cg07_ffi_redact_and_watermark_proptest_roundtrip(
        token_bytes in prop::collection::vec(b'a'..=b'z', 8..=40),
        seq1 in 1u64..500,
        seq2 in 1u64..500,
    ) {
        let token = String::from_utf8(token_bytes).unwrap();
        let line = format!("uri=npp4://v4/{token} end");
        let c_line = CString::new(line).unwrap();
        let redacted_v = unsafe { take_ffi_json(nemessix_core_sync_redact_invite_uris(c_line.as_ptr())) };
        prop_assert_eq!(&redacted_v["ok"], &serde_json::Value::Bool(true));
        prop_assert_eq!(
            redacted_v["data"].as_str(),
            Some("uri=npp4://v4/<REDACTED> end")
        );

        let req1 = CString::new(
            serde_json::json!({
                "groupId": "npg_ffiprop0000000000000000000",
                "originDeviceId": "npd_ffiprop0000000000000000000",
                "highSeq": 0,
                "originSeq": seq1,
            })
            .to_string(),
        )
        .unwrap();
        let v1 = unsafe { take_ffi_json(nemessix_core_sync_advance_watermark(req1.as_ptr())) };
        prop_assert_eq!(&v1["ok"], &serde_json::Value::Bool(true));
        prop_assert_eq!(v1["data"]["verdict"].as_str(), Some("Accepted"));

        let req2 = CString::new(
            serde_json::json!({
                "groupId": "npg_ffiprop0000000000000000000",
                "originDeviceId": "npd_ffiprop0000000000000000000",
                "highSeq": v1["data"]["highSeq"].as_u64().unwrap(),
                "seenBitmapB64": v1["data"]["seenBitmapB64"].as_str().unwrap(),
                "originSeq": seq2,
            })
            .to_string(),
        )
        .unwrap();
        let v2 = unsafe { take_ffi_json(nemessix_core_sync_advance_watermark(req2.as_ptr())) };
        prop_assert_eq!(&v2["ok"], &serde_json::Value::Bool(true));
        let expected_verdict = if seq2 == seq1 {
            "Duplicate"
        } else if seq1 > seq2 && (seq1 - seq2) >= 256 {
            "ExpiredReplay"
        } else {
            "Accepted"
        };
        prop_assert_eq!(v2["data"]["verdict"].as_str(), Some(expected_verdict));
    }
}

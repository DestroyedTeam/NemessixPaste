#![cfg(feature = "sync-core")]

//! Comprehensive Adversarial Property-Based Test Suite (`proptest`, >= 1000 cases)
//! covering all 6 `G6-SG-16` security invariants from RFC-004 v2.1:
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

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use p256::elliptic_curve::PrimeField;
use p256::{FieldBytes, Scalar};
use proptest::prelude::*;

use nemessix_core::canonical::sha256_bytes;
use nemessix_core::crypto::aead::{
    derive_http_req_key, open_manifest_chunk, seal_http_stream_blocks, seal_manifest_chunk,
    unwrap_cek, verify_and_open_http_response, wrap_cek_with_nonce,
    wrap_gsk_for_recipient_with_ephemeral, AeadError, GskGraceCache, HttpBlockContext,
    HttpRequestMeta, HttpResponseEnvelope, HTTP_DIR_RESPONSE,
};
use nemessix_core::crypto::identity::{group_id_from_bytes, DeviceIdentity};
use nemessix_core::crypto::noise_xx::{
    build_l1_prologue, sign_l1_identity_bind, verify_l1_identity_bind, L1HandshakeInitiator,
    L1HandshakeResponder, L1IdentityBind, NoiseError, NoiseXxHandshake, PeerRosterKey,
};
use nemessix_core::crypto::spake2::{
    compute_token_commitment, decode_and_verify_invite, derive_spake2_w, encode_signed_invite,
    redact_invite_uris, EphemeralTokenStateMachine, HelloAckPayload, JoinIntent, JoinMode,
    MemberRole, SignedInvite, Spake2Acceptor, Spake2Error, Spake2Initiator, TokenConsumeReason,
    TokenError, TokenState, DEFAULT_APPROVAL_TIMEOUT_MS, INVITE_URI_PREFIX,
};
use nemessix_core::group::roster::{
    build_and_sign_event, canonical_checkpoint_preimage, canonical_group_merge_preimage,
    checkpoint_quorum_threshold, choose_merge_winner, compile_roster, compile_roster_with_context,
    compute_roster_proof_hash, CheckpointSignature, CheckpointSpec, CompileStatus, EndorseSpec,
    KeyRotationSpec, MergeDirection, MergeSpec, RevokeReason, RevokeSpec, RosterError, RosterOp,
};
use nemessix_core::net::routing::{
    ChannelError, ChannelGenerationArbiter, GenerationSlot, RouteTier, DRAIN_TIMEOUT_MS,
    STALE_CHANNEL_GEN_CODE, STALE_CHANNEL_GEN_STATUS,
};
use nemessix_core::sync::dedup::{OriginWatermark, OriginWatermarkStore, WatermarkVerdict};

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

        let w = derive_spake2_w(pin.as_bytes(), &session_id, alice.device_id());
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
        prop_assert!(ji.verify().is_ok());

        let mut bad_ji = ji.clone();
        bad_ji.spake_transcript_hash[flip_idx_32] ^= flip_mask;
        prop_assert_eq!(bad_ji.verify().unwrap_err(), Spake2Error::SignatureVerificationFailed);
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
        sybil_count in 10usize..=100,
        gen_a_bytes in any::<[u8; 16]>(),
        gen_b_bytes in any::<[u8; 16]>(),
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

        // 1. Valid merge with complete loserRosterProof & revocation union passes
        let good_pre = canonical_group_merge_preimage(
            gid_w,
            gid_l,
            std::slice::from_ref(&w1.event_id),
            &loser_compiled.head_hashes,
            &loser_compiled.members,
            &all_revoked_ids,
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
                let empty_proofs: HashMap<String, Vec<nemessix_core::group::roster::RosterEvent>> = HashMap::new();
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

        // 3. Anti-Sybil non-interactive fallback: genesisEventId ASC ALWAYS wins regardless of Sybil count!
        let _sybil_group_size = sybil_count;
        let gen_a = hex::encode(gen_a_bytes);
        let gen_b = hex::encode(gen_b_bytes);
        let winner = choose_merge_winner("npg_small_honest", &gen_a, "npg_large_sybil", &gen_b, None).unwrap();
        let expected = if gen_a <= gen_b { "npg_small_honest" } else { "npg_large_sybil" };
        prop_assert_eq!(winner, expected);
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
            1,
            RouteTier::Tier2,
            "10.0.0.1:49321",
            now,
        )
        .unwrap();

        let mut prev_primary_gen = 1u64;
        for step in 0..promotions {
            now = now.saturating_add(step_ms);
            let cand_gen = arbiter.allocate_next_generation();
            let tier = if step % 2 == 0 { RouteTier::Tier1B } else { RouteTier::Tier1A };
            let ep = format!("192.168.1.{}:49321", (step % 200) + 10);

            arbiter.stage_candidate(cand_gen, tier, &ep, now).unwrap();
            prop_assert_eq!(
                arbiter.validate_incoming_generation(cand_gen, false, now).unwrap(),
                GenerationSlot::Candidate
            );

            let outcome = arbiter
                .promote_candidate_with_in_flight(cand_gen, prev_primary_gen, tier, &ep, in_flight, now)
                .unwrap();
            prop_assert_eq!(outcome.new_primary.generation, cand_gen);
            let draining = outcome.draining.unwrap();
            prop_assert_eq!(draining.generation, prev_primary_gen);

            // Primary slot accepts normal frames
            prop_assert_eq!(
                arbiter.validate_incoming_generation(cand_gen, false, now).unwrap(),
                GenerationSlot::Primary
            );
            // Draining slot accepts in-flight responses within DRAIN_TIMEOUT_MS, rejects new requests with 409!
            prop_assert_eq!(
                arbiter.validate_incoming_generation(prev_primary_gen, true, now + DRAIN_TIMEOUT_MS).unwrap(),
                GenerationSlot::DrainingResponse
            );
            prop_assert_eq!(
                arbiter.validate_incoming_generation(prev_primary_gen, false, now).unwrap_err(),
                ChannelError::StaleChannelGeneration {
                    status_code: STALE_CHANNEL_GEN_STATUS,
                    code: STALE_CHANNEL_GEN_CODE,
                    received_gen: prev_primary_gen,
                    current_primary_gen: cand_gen,
                }
            );
            // Past DRAIN_TIMEOUT_MS, even in-flight responses on draining gen return 409!
            prop_assert_eq!(
                arbiter.validate_incoming_generation(prev_primary_gen, true, now + DRAIN_TIMEOUT_MS + 1).unwrap_err(),
                ChannelError::StaleChannelGeneration {
                    status_code: STALE_CHANNEL_GEN_STATUS,
                    code: STALE_CHANNEL_GEN_CODE,
                    received_gen: prev_primary_gen,
                    current_primary_gen: cand_gen,
                }
            );
            // Any strictly older generation (< prev_primary_gen) ALWAYS returns 409 L1_STALE_CHANNEL_GEN!
            if prev_primary_gen > 1 {
                let stale = prev_primary_gen - 1;
                prop_assert_eq!(
                    arbiter.validate_incoming_generation(stale, true, now).unwrap_err(),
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

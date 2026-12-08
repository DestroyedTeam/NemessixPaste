//! Formal signed causal DAG `SignedGroupRoster` & deterministic `compile_roster()`
//! (RFC-004 v2.1 §2.3 & §2.4, closing AG-003, AG-004, AG-006, F-13, R2-AG-02, R2-AG-04).
//!
//! Core security invariants enforced here:
//! 1. Strict DAG height invariant: `GENESIS.height == 1`, non-genesis `height == max(parent.height) + 1`.
//! 2. `displayTimestampMs` is NEVER consulted for ordering, authorization, leader election, or conflict resolution.
//! 3. Ancestor-closure `Anc(e)` authorization: every event's actor must be an `ACTIVE ADMIN` in `Anc(e)`.
//! 4. Revocation Causal Cut: any event authored by a revoked admin `A` outside `Cut(A) = ⋃ Anc(valid_revoke(A))`
//!    is hard-pruned (`ROTATE_KEY`/`REVOKE_MEMBER`/`CHECKPOINT`/`GROUP_MERGE`) or quarantined (`ADD_MEMBER`/
//!    `REPLACE_MEMBER` unless backed by an unrevoked ADMIN's `ENDORSE_MEMBER`).
//! 5. 2-Admin concurrent mutual revocation enters deterministic `CONFLICT_USER_RESOLVE` state (D6).
//! 6. Deterministic active key epoch selection `(newKeyEpoch DESC, eventId ASC)` + valid concurrent
//!    `(keyEpoch, keyEventId)` pool + deterministic `ROTATE_KEY` leader election (`min(onlineActiveAdmin)`).
//! 7. Independent `compile_roster(loserRosterProof)` verification for `GROUP_MERGE` + anti-Sybil
//!    `genesisEventId ASC` fallback + revocation union preventing member resurrection.
//! 8. Exact canonical preimage & `distinct(signerDeviceId)` quorum verification for `CHECKPOINT`.

use crate::canonical::{sha256_bytes, sha256_hex, CanonicalError, CanonicalWriter};
use crate::crypto::aead::WrappedGskEntry;
use crate::crypto::identity::{ed25519_sign, ed25519_verify_strict, verify_device_id};
use crate::crypto::spake2::{JoinIntent, MemberRole};
use serde::{Deserialize, Serialize};
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};

pub const ROSTER_SCHEMA_VERSION: u32 = 4;
pub const ROSTER_EVENT_SIG_DOMAIN: &str = "NemessixPaste-RosterEvent-v4";
pub const ROSTER_EVENT_BODY_DOMAIN: &str = "NemessixPaste-RosterEventBody-v4";
pub const GROUP_MERGE_SIG_DOMAIN: &str = "np-v4-group-merge";
pub const CHECKPOINT_SIG_DOMAIN: &str = "np-v4-checkpoint-v1";
pub const LEADER_BACKOFF_STEP_MS: u64 = 3_000;
pub const CHECKPOINT_MIN_EVENTS_FOR_PRUNE: usize = 200;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RosterError {
    Canonical(CanonicalError),
    UnsupportedSchemaVersion(u32),
    EmptyEventSet,
    GroupIdMismatch { expected: String, actual: String },
    DuplicateEventIdConflict(String),
    MultipleGenesisEvents,
    MissingGenesisOrAnchor,
    UnsortedOrDuplicateParents(String),
    MissingParent { event_id: String, parent_id: String },
    InvalidHeight { event_id: String, expected: u64, actual: u64 },
    EventIdMismatch { expected: String, actual: String },
    InvalidActorSignature(String),
    UnauthorizedActor { event_id: String, actor: String, reason: String },
    InvalidJoinIntent(String),
    InvalidRevokeSpec(String),
    InvalidEndorseSpec(String),
    InvalidKeyRotation(String),
    InvalidMergeProof(String),
    InvalidCheckpoint(String),
    CycleDetected,
    InvalidMergeWinnerChoice(String),
}

impl From<CanonicalError> for RosterError {
    fn from(e: CanonicalError) -> Self {
        Self::Canonical(e)
    }
}

impl std::fmt::Display for RosterError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{self:?}")
    }
}

impl std::error::Error for RosterError {}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum RevokeReason {
    UserRemoved,
    Compromised,
    ReplacedReinstall,
}

impl RevokeReason {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::UserRemoved => "USER_REMOVED",
            Self::Compromised => "COMPROMISED",
            Self::ReplacedReinstall => "REPLACED_REINSTALL",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RevokeSpec {
    pub target_device_id: String,
    pub reason: RevokeReason,
    pub replacement_device_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EndorseSpec {
    pub target_device_id: String,
    pub target_add_event_id: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct KeyRotationSpec {
    pub wrap_version: u32,
    pub new_key_epoch: u64,
    pub wrapped_gsk_by_device: BTreeMap<String, WrappedGskEntry>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum MergeDirection {
    AbsorbLoser,
    RedirectToWinner,
}

impl MergeDirection {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::AbsorbLoser => "ABSORB_LOSER",
            Self::RedirectToWinner => "REDIRECT_TO_WINNER",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MemberSnapshot {
    pub device_id: String,
    pub display_name: String,
    pub platform: String,
    pub role: MemberRole,
    pub sign_public_key: [u8; 32],
    pub kx_public_key: [u8; 32],
    pub machine_hint: Option<String>,
    pub add_event_id: String,
    pub added_by: String,
    pub endorsements: Vec<EndorsementRecord>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct EndorsementRecord {
    pub endorse_event_id: String,
    pub actor_device_id: String,
    pub target_add_event_id: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MergeSpec {
    pub direction: MergeDirection,
    pub peer_group_id: String,
    pub peer_genesis_hash: String,
    pub peer_head_hashes: Vec<String>,
    pub co_signer_device_id: String,
    pub co_signer_sign_pub: [u8; 32],
    pub co_signature: Vec<u8>,
    pub loser_roster_proof_hash: String,
    pub imported_members: Vec<MemberSnapshot>,
    pub imported_revoked_ids: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CheckpointSignature {
    pub signer_device_id: String,
    pub signature: Vec<u8>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CheckpointSpec {
    pub compiled_state_hash: String,
    pub covered_head_hashes: Vec<String>,
    pub quorum_signatures: Vec<CheckpointSignature>,
    pub snapshot_active_members: Vec<MemberSnapshot>,
    pub snapshot_revoked_ids: Vec<String>,
}

/// Complete closed set of 8 `RosterEvent` operation types (RFC-004 v2.1 §2.3.1).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum RosterOp {
    #[serde(rename_all = "camelCase")]
    Genesis {
        group_name: String,
        creator_display_name: String,
        creator_platform: String,
        creator_sign_pub: [u8; 32],
        creator_kx_pub: [u8; 32],
        computed_machine_hint: Option<String>,
        key_rotation: KeyRotationSpec,
    },
    #[serde(rename_all = "camelCase")]
    AddMember {
        join_intent: JoinIntent,
        computed_machine_hint: Option<String>,
        key_rotation: Option<KeyRotationSpec>,
    },
    #[serde(rename_all = "camelCase")]
    RevokeMember {
        revoke_spec: RevokeSpec,
        key_rotation: KeyRotationSpec,
    },
    #[serde(rename_all = "camelCase")]
    ReplaceMember {
        join_intent: JoinIntent,
        computed_machine_hint: Option<String>,
        revoke_spec: RevokeSpec,
        key_rotation: KeyRotationSpec,
    },
    #[serde(rename_all = "camelCase")]
    EndorseMember { endorse_spec: EndorseSpec },
    #[serde(rename_all = "camelCase")]
    RotateKey { key_rotation: KeyRotationSpec },
    #[serde(rename_all = "camelCase")]
    GroupMerge {
        merge_spec: MergeSpec,
        key_rotation: Option<KeyRotationSpec>,
    },
    #[serde(rename_all = "camelCase")]
    Checkpoint { checkpoint_spec: CheckpointSpec },
}

impl RosterOp {
    pub fn op_type_str(&self) -> &'static str {
        match self {
            Self::Genesis { .. } => "GENESIS",
            Self::AddMember { .. } => "ADD_MEMBER",
            Self::RevokeMember { .. } => "REVOKE_MEMBER",
            Self::ReplaceMember { .. } => "REPLACE_MEMBER",
            Self::EndorseMember { .. } => "ENDORSE_MEMBER",
            Self::RotateKey { .. } => "ROTATE_KEY",
            Self::GroupMerge { .. } => "GROUP_MERGE",
            Self::Checkpoint { .. } => "CHECKPOINT",
        }
    }

    pub fn key_rotation(&self) -> Option<&KeyRotationSpec> {
        match self {
            Self::Genesis { key_rotation, .. }
            | Self::RevokeMember { key_rotation, .. }
            | Self::ReplaceMember { key_rotation, .. }
            | Self::RotateKey { key_rotation } => Some(key_rotation),
            Self::AddMember { key_rotation, .. } | Self::GroupMerge { key_rotation, .. } => {
                key_rotation.as_ref()
            }
            Self::EndorseMember { .. } | Self::Checkpoint { .. } => None,
        }
    }
}

/// Immutable signed causal event unit (`schemaVersion = 4`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RosterEvent {
    pub schema_version: u32,
    pub event_id: String,
    pub group_id: String,
    pub height: u64,
    pub parent_event_ids: Vec<String>,
    pub actor_device_id: String,
    /// Strictly for UI display ONLY! NEVER used in ordering, authorization, leader election, or conflict resolution.
    pub display_timestamp_ms: u64,
    pub op: RosterOp,
    pub actor_signature: Vec<u8>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum CompileStatus {
    Converged,
    ConflictUserResolve,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct QuarantinedMember {
    pub device_id: String,
    pub add_event_id: String,
    pub added_by: String,
    pub reason: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct RevokedMember {
    pub device_id: String,
    pub revoke_event_id: String,
    pub revoked_by: String,
    pub reason: RevokeReason,
    pub replacement_device_id: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConflictDetail {
    pub event_a_id: String,
    pub actor_a: String,
    pub target_a: String,
    pub event_b_id: String,
    pub actor_b: String,
    pub target_b: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ValidKeyRotationRef {
    pub key_epoch: u64,
    pub key_event_id: String,
    pub actor_device_id: String,
    pub height: u64,
    pub parent_event_ids: Vec<String>,
    pub wrapped_gsk_by_device: BTreeMap<String, WrappedGskEntry>,
}

/// Pure deterministic derived roster view (`SignedGroupRoster`, RFC-004 §2.3.3).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CompiledRoster {
    pub schema_version: u32,
    pub group_id: String,
    pub group_name: String,
    pub genesis_event_id: Option<String>,
    pub compile_status: CompileStatus,
    /// Display/quick-compare hint ONLY: `max(e.height)`.
    pub epoch: u64,
    pub active_key_epoch: u64,
    pub active_key_event_id: String,
    pub head_hashes: Vec<String>,
    pub checkpoint_event_id: Option<String>,
    pub members: Vec<MemberSnapshot>,
    pub quarantined: Vec<QuarantinedMember>,
    pub revoked: Vec<RevokedMember>,
    pub conflict_detail: Option<ConflictDetail>,
    pub valid_key_rotations: Vec<ValidKeyRotationRef>,
    pub pruned_key_event_ids: Vec<String>,
    pub needs_convergence_rotation: bool,
    pub compiled_state_hash: String,
}

/// Trusted admin anchor used ONLY when verifying a pruned DAG starting at a `CHECKPOINT`.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TrustedAnchorAdmin {
    pub device_id: String,
    pub sign_public_key: [u8; 32],
}

// ---------------------------------------------------------------------------
// Canonical Encoding Helpers (RFC-004 §2.3 / §2.3.1 / R2-AG-04)
// ---------------------------------------------------------------------------

fn encode_key_rotation(kr: &KeyRotationSpec) -> Result<Vec<u8>, CanonicalError> {
    let mut w = CanonicalWriter::new("np-v4-key-rotation");
    w.write_u32_be(1, kr.wrap_version)?;
    w.write_u64_be(2, kr.new_key_epoch)?;
    let mut entries = Vec::with_capacity(kr.wrapped_gsk_by_device.len());
    for (dev_id, entry) in &kr.wrapped_gsk_by_device {
        let mut ew = CanonicalWriter::new("np-v4-wrapped-gsk-entry");
        ew.write_str(1, dev_id)?;
        ew.write_bytes(2, &entry.ephemeral_kx_pub)?;
        ew.write_bytes(3, &entry.ciphertext)?;
        entries.push(ew.finish());
    }
    w.write_bytes_list(3, &entries)?;
    Ok(w.finish())
}

fn encode_revoke_spec(rs: &RevokeSpec) -> Result<Vec<u8>, CanonicalError> {
    let mut w = CanonicalWriter::new("np-v4-revoke-spec");
    w.write_str(1, &rs.target_device_id)?;
    w.write_str(2, rs.reason.as_str())?;
    w.write_opt_str(3, rs.replacement_device_id.as_deref())?;
    Ok(w.finish())
}

fn encode_endorse_spec(es: &EndorseSpec) -> Result<Vec<u8>, CanonicalError> {
    let mut w = CanonicalWriter::new("np-v4-endorse-spec");
    w.write_str(1, &es.target_device_id)?;
    w.write_str(2, &es.target_add_event_id)?;
    Ok(w.finish())
}

/// Canonical encoding of a sorted list of `MemberSnapshot` (used by `GROUP_MERGE` and `CHECKPOINT`).
pub fn canonical_members_bytes(members: &[MemberSnapshot]) -> Result<Vec<u8>, CanonicalError> {
    let mut sorted = members.to_vec();
    sorted.sort_by(|a, b| a.device_id.cmp(&b.device_id));
    let mut items = Vec::with_capacity(sorted.len());
    for m in &sorted {
        let mut mw = CanonicalWriter::new("np-v4-member-snapshot");
        mw.write_str(1, &m.device_id)?;
        mw.write_str(2, &m.display_name)?;
        mw.write_str(3, &m.platform)?;
        mw.write_str(4, m.role.as_str())?;
        mw.write_bytes(5, &m.sign_public_key)?;
        mw.write_bytes(6, &m.kx_public_key)?;
        mw.write_opt_str(7, m.machine_hint.as_deref())?;
        mw.write_str(8, &m.add_event_id)?;
        mw.write_str(9, &m.added_by)?;
        let mut sorted_end = m.endorsements.clone();
        sorted_end.sort_by(|a, b| a.endorse_event_id.cmp(&b.endorse_event_id));
        let mut end_items = Vec::with_capacity(sorted_end.len());
        for er in &sorted_end {
            let mut ew = CanonicalWriter::new("np-v4-endorsement-rec");
            ew.write_str(1, &er.endorse_event_id)?;
            ew.write_str(2, &er.actor_device_id)?;
            ew.write_str(3, &er.target_add_event_id)?;
            end_items.push(ew.finish());
        }
        mw.write_bytes_list(10, &end_items)?;
        items.push(mw.finish());
    }
    let mut w = CanonicalWriter::new("np-v4-members-list");
    w.write_bytes_list(1, &items)?;
    Ok(w.finish())
}

/// Canonical encoding of a sorted list of revoked device IDs.
pub fn canonical_revoked_ids_bytes(revoked_ids: &[String]) -> Result<Vec<u8>, CanonicalError> {
    let mut w = CanonicalWriter::new("np-v4-revoked-ids");
    w.write_sorted_str_list(1, revoked_ids)?;
    Ok(w.finish())
}

/// Exact canonical preimage for `GROUP_MERGE.coSignature` (RFC-004 v2.1 §2.3.1, R2-AG-04).
pub fn canonical_group_merge_preimage(
    winner_group_id: &str,
    loser_group_id: &str,
    winner_heads: &[String],
    loser_heads: &[String],
    imported_members: &[MemberSnapshot],
    imported_revoked_ids: &[String],
) -> Result<Vec<u8>, CanonicalError> {
    let members_hash = sha256_bytes(&canonical_members_bytes(imported_members)?);
    let revoked_hash = sha256_bytes(&canonical_revoked_ids_bytes(imported_revoked_ids)?);
    let mut w = CanonicalWriter::new(GROUP_MERGE_SIG_DOMAIN);
    w.write_str(1, winner_group_id)?;
    w.write_str(2, loser_group_id)?;
    w.write_sorted_str_list(3, winner_heads)?;
    w.write_sorted_str_list(4, loser_heads)?;
    w.write_bytes(5, &members_hash)?;
    w.write_bytes(6, &revoked_hash)?;
    Ok(w.finish())
}

/// Exact canonical preimage for `CHECKPOINT.quorumSignatures` (RFC-004 v2.1 §2.3.1 & §2.4.1, R2-AG-04).
pub fn canonical_checkpoint_preimage(
    group_id: &str,
    height: u64,
    compiled_state_hash: &str,
    covered_head_hashes: &[String],
    snapshot_active_members: &[MemberSnapshot],
    snapshot_revoked_ids: &[String],
) -> Result<Vec<u8>, CanonicalError> {
    let active_hash = sha256_bytes(&canonical_members_bytes(snapshot_active_members)?);
    let revoked_hash = sha256_bytes(&canonical_revoked_ids_bytes(snapshot_revoked_ids)?);
    let mut w = CanonicalWriter::new(CHECKPOINT_SIG_DOMAIN);
    w.write_str(1, group_id)?;
    w.write_u64_be(2, height)?;
    w.write_str(3, compiled_state_hash)?;
    w.write_sorted_str_list(4, covered_head_hashes)?;
    w.write_bytes(5, &active_hash)?;
    w.write_bytes(6, &revoked_hash)?;
    Ok(w.finish())
}

fn encode_join_intent_full(ji: &JoinIntent) -> Result<Vec<u8>, RosterError> {
    let preimage = ji
        .canonical_bytes()
        .map_err(|e| RosterError::InvalidJoinIntent(e.to_string()))?;
    let mut w = CanonicalWriter::new("np-v4-join-intent-full");
    w.write_bytes(1, &preimage)?;
    w.write_bytes(2, &ji.member_acceptance_sig)?;
    Ok(w.finish())
}

fn encode_merge_spec(ms: &MergeSpec) -> Result<Vec<u8>, CanonicalError> {
    let mut w = CanonicalWriter::new("np-v4-merge-spec");
    w.write_str(1, ms.direction.as_str())?;
    w.write_str(2, &ms.peer_group_id)?;
    w.write_str(3, &ms.peer_genesis_hash)?;
    w.write_sorted_str_list(4, &ms.peer_head_hashes)?;
    w.write_str(5, &ms.co_signer_device_id)?;
    w.write_bytes(6, &ms.co_signer_sign_pub)?;
    w.write_bytes(7, &ms.co_signature)?;
    w.write_str(8, &ms.loser_roster_proof_hash)?;
    w.write_bytes(9, &canonical_members_bytes(&ms.imported_members)?)?;
    w.write_bytes(10, &canonical_revoked_ids_bytes(&ms.imported_revoked_ids)?)?;
    Ok(w.finish())
}

fn encode_checkpoint_spec(cs: &CheckpointSpec) -> Result<Vec<u8>, CanonicalError> {
    let mut w = CanonicalWriter::new("np-v4-checkpoint-spec");
    w.write_str(1, &cs.compiled_state_hash)?;
    w.write_sorted_str_list(2, &cs.covered_head_hashes)?;
    let mut sorted_sigs = cs.quorum_signatures.clone();
    sorted_sigs.sort_by(|a, b| a.signer_device_id.cmp(&b.signer_device_id));
    let mut sig_items = Vec::with_capacity(sorted_sigs.len());
    for qs in &sorted_sigs {
        let mut sw = CanonicalWriter::new("np-v4-checkpoint-sig");
        sw.write_str(1, &qs.signer_device_id)?;
        sw.write_bytes(2, &qs.signature)?;
        sig_items.push(sw.finish());
    }
    w.write_bytes_list(3, &sig_items)?;
    w.write_bytes(4, &canonical_members_bytes(&cs.snapshot_active_members)?)?;
    w.write_bytes(5, &canonical_revoked_ids_bytes(&cs.snapshot_revoked_ids)?)?;
    Ok(w.finish())
}

fn encode_op(op: &RosterOp) -> Result<Vec<u8>, RosterError> {
    let mut w = CanonicalWriter::new("np-v4-roster-op");
    w.write_str(1, op.op_type_str())?;
    match op {
        RosterOp::Genesis {
            group_name,
            creator_display_name,
            creator_platform,
            creator_sign_pub,
            creator_kx_pub,
            computed_machine_hint,
            key_rotation,
        } => {
            w.write_str(2, group_name)?;
            w.write_str(3, creator_display_name)?;
            w.write_str(4, creator_platform)?;
            w.write_bytes(5, creator_sign_pub)?;
            w.write_bytes(6, creator_kx_pub)?;
            w.write_opt_str(7, computed_machine_hint.as_deref())?;
            w.write_bytes(8, &encode_key_rotation(key_rotation)?)?;
        }
        RosterOp::AddMember {
            join_intent,
            computed_machine_hint,
            key_rotation,
        } => {
            w.write_bytes(2, &encode_join_intent_full(join_intent)?)?;
            w.write_opt_str(3, computed_machine_hint.as_deref())?;
            let kr_opt = key_rotation.as_ref().map(encode_key_rotation).transpose()?;
            w.write_opt_bytes(4, kr_opt.as_deref())?;
        }
        RosterOp::RevokeMember {
            revoke_spec,
            key_rotation,
        } => {
            w.write_bytes(2, &encode_revoke_spec(revoke_spec)?)?;
            w.write_bytes(3, &encode_key_rotation(key_rotation)?)?;
        }
        RosterOp::ReplaceMember {
            join_intent,
            computed_machine_hint,
            revoke_spec,
            key_rotation,
        } => {
            w.write_bytes(2, &encode_join_intent_full(join_intent)?)?;
            w.write_opt_str(3, computed_machine_hint.as_deref())?;
            w.write_bytes(4, &encode_revoke_spec(revoke_spec)?)?;
            w.write_bytes(5, &encode_key_rotation(key_rotation)?)?;
        }
        RosterOp::EndorseMember { endorse_spec } => {
            w.write_bytes(2, &encode_endorse_spec(endorse_spec)?)?;
        }
        RosterOp::RotateKey { key_rotation } => {
            w.write_bytes(2, &encode_key_rotation(key_rotation)?)?;
        }
        RosterOp::GroupMerge {
            merge_spec,
            key_rotation,
        } => {
            w.write_bytes(2, &encode_merge_spec(merge_spec)?)?;
            let kr_opt = key_rotation.as_ref().map(encode_key_rotation).transpose()?;
            w.write_opt_bytes(3, kr_opt.as_deref())?;
        }
        RosterOp::Checkpoint { checkpoint_spec } => {
            w.write_bytes(2, &encode_checkpoint_spec(checkpoint_spec)?)?;
        }
    }
    Ok(w.finish())
}

/// Compute the canonical body bytes of a `RosterEvent` (excluding `eventId` and `actorSignature`).
pub fn canonical_event_body_bytes(event: &RosterEvent) -> Result<Vec<u8>, RosterError> {
    let mut w = CanonicalWriter::new(ROSTER_EVENT_BODY_DOMAIN);
    w.write_u32_be(1, event.schema_version)?;
    w.write_str(2, &event.group_id)?;
    w.write_u64_be(3, event.height)?;
    w.write_str_list(4, &event.parent_event_ids)?;
    w.write_str(5, &event.actor_device_id)?;
    w.write_u64_be(6, event.display_timestamp_ms)?;
    w.write_bytes(7, &encode_op(&event.op)?)?;
    Ok(w.finish())
}

/// Compute deterministic SHA-256 hex `eventId` over canonical event body.
pub fn compute_event_id(event: &RosterEvent) -> Result<String, RosterError> {
    Ok(sha256_hex(&canonical_event_body_bytes(event)?))
}

/// Canonical preimage signed by `actorSignature`: `Canonical("NemessixPaste-RosterEvent-v4", 1:eventId)`.
pub fn canonical_event_sig_preimage(event_id: &str) -> Result<Vec<u8>, CanonicalError> {
    let mut w = CanonicalWriter::new(ROSTER_EVENT_SIG_DOMAIN);
    w.write_str(1, event_id)?;
    Ok(w.finish())
}

/// Compute deterministic `loserRosterProofHash` over a canonical sorted list of signed `RosterEvent`s.
pub fn compute_roster_proof_hash(events: &[RosterEvent]) -> Result<String, RosterError> {
    let mut sorted = events.to_vec();
    sorted.sort_by(|a, b| a.event_id.cmp(&b.event_id));
    let mut encoded = Vec::with_capacity(sorted.len());
    for ev in &sorted {
        let mut ew = CanonicalWriter::new("np-v4-proof-event");
        ew.write_str(1, &ev.event_id)?;
        ew.write_bytes(2, &canonical_event_body_bytes(ev)?)?;
        ew.write_bytes(3, &ev.actor_signature)?;
        encoded.push(ew.finish());
    }
    let mut w = CanonicalWriter::new("np-v4-loser-roster-proof");
    w.write_bytes_list(1, &encoded)?;
    Ok(sha256_hex(&w.finish()))
}

/// Build, hash, and sign a `RosterEvent`. Sorts & deduplicates `parent_event_ids`.
pub fn build_and_sign_event(
    group_id: impl Into<String>,
    height: u64,
    mut parent_event_ids: Vec<String>,
    actor_device_id: impl Into<String>,
    actor_sign_secret: &[u8; 32],
    display_timestamp_ms: u64,
    op: RosterOp,
) -> Result<RosterEvent, RosterError> {
    parent_event_ids.sort();
    parent_event_ids.dedup();
    let mut ev = RosterEvent {
        schema_version: ROSTER_SCHEMA_VERSION,
        event_id: String::new(),
        group_id: group_id.into(),
        height,
        parent_event_ids,
        actor_device_id: actor_device_id.into(),
        display_timestamp_ms,
        op,
        actor_signature: Vec::new(),
    };
    ev.event_id = compute_event_id(&ev)?;
    let sig_preimage = canonical_event_sig_preimage(&ev.event_id)?;
    ev.actor_signature = ed25519_sign(actor_sign_secret, &sig_preimage).to_vec();
    Ok(ev)
}

/// Quorum size required for a `CHECKPOINT` given the number of pre-checkpoint active admins.
/// Single-admin group = 1; multi-admin group = `max(2, ceil(n / 2))` (RFC-004 §2.4.1).
pub fn checkpoint_quorum_threshold(active_admin_count: usize) -> usize {
    if active_admin_count <= 1 {
        1
    } else {
        active_admin_count.div_ceil(2).max(2)
    }
}

/// Deterministic `ROTATE_KEY` leader schedule (RFC-004 §2.4.1):
/// sorts online active admin IDs ascending and assigns backoff `rank * 3000ms` (Rank 0 = 0ms).
pub fn select_rotation_leader_schedule(online_active_admins: &[String]) -> Vec<(String, u64)> {
    let mut unique: BTreeSet<String> = online_active_admins.iter().cloned().collect();
    let mut result = Vec::with_capacity(unique.len());
    let mut rank = 0u64;
    while let Some(id) = unique.pop_first() {
        result.push((id, rank * LEADER_BACKOFF_STEP_MS));
        rank += 1;
    }
    result
}

/// Deterministic anti-Sybil `GROUP_MERGE` winner selection (RFC-004 v2.1 §2.4.1, R2-AG-04):
/// honors explicit dual-admin dialog choice; non-interactive fallback uses `genesisEventId ASC`
/// (NEVER `activeMemberCount`).
pub fn choose_merge_winner<'a>(
    group_a_id: &'a str,
    genesis_a_id: &str,
    group_b_id: &'a str,
    genesis_b_id: &str,
    explicit_winner_group_id: Option<&str>,
) -> Result<&'a str, RosterError> {
    if let Some(choice) = explicit_winner_group_id {
        if choice == group_a_id {
            return Ok(group_a_id);
        }
        if choice == group_b_id {
            return Ok(group_b_id);
        }
        return Err(RosterError::InvalidMergeWinnerChoice(choice.to_string()));
    }
    if genesis_a_id <= genesis_b_id {
        Ok(group_a_id)
    } else {
        Ok(group_b_id)
    }
}

/// Compute canonical hash of a compiled roster's state for `CHECKPOINT.compiledStateHash`.
pub fn compute_compiled_state_hash(
    group_id: &str,
    active_key_epoch: u64,
    active_key_event_id: &str,
    head_hashes: &[String],
    members: &[MemberSnapshot],
    revoked_ids: &[String],
) -> Result<String, CanonicalError> {
    let mut w = CanonicalWriter::new("np-v4-compiled-state");
    w.write_str(1, group_id)?;
    w.write_u64_be(2, active_key_epoch)?;
    w.write_str(3, active_key_event_id)?;
    w.write_sorted_str_list(4, head_hashes)?;
    w.write_bytes(5, &canonical_members_bytes(members)?)?;
    w.write_bytes(6, &canonical_revoked_ids_bytes(revoked_ids)?)?;
    Ok(sha256_hex(&w.finish()))
}

// ---------------------------------------------------------------------------
// Pure Deterministic DAG Compiler (`compile_roster`)
// ---------------------------------------------------------------------------

/// Compile a full-history `RosterEvent` DAG starting from `GENESIS` (no external loser proofs).
pub fn compile_roster(events: &[RosterEvent]) -> Result<CompiledRoster, RosterError> {
    let empty_proofs: HashMap<String, Vec<RosterEvent>> = HashMap::new();
    compile_roster_with_context(events, &empty_proofs, None)
}

/// Compile a `RosterEvent` DAG with optional `GROUP_MERGE` loser roster proofs (keyed by
/// `loserRosterProofHash`) and optional trusted admin anchor (only needed when compiling a
/// checkpoint-pruned DAG whose `GENESIS` was compacted away).
pub fn compile_roster_with_context(
    events: &[RosterEvent],
    loser_proofs: &HashMap<String, Vec<RosterEvent>>,
    trusted_anchor_admins: Option<&[TrustedAnchorAdmin]>,
) -> Result<CompiledRoster, RosterError> {
    if events.is_empty() {
        return Err(RosterError::EmptyEventSet);
    }

    // 1. Deduplicate identical events & run per-event structural/hash checks.
    let mut by_id: BTreeMap<String, RosterEvent> = BTreeMap::new();
    let expected_group_id = events[0].group_id.clone();

    for ev in events {
        if ev.schema_version != ROSTER_SCHEMA_VERSION {
            return Err(RosterError::UnsupportedSchemaVersion(ev.schema_version));
        }
        if ev.group_id != expected_group_id {
            return Err(RosterError::GroupIdMismatch {
                expected: expected_group_id,
                actual: ev.group_id.clone(),
            });
        }
        // Verify parent_event_ids strictly sorted & unique
        for win in ev.parent_event_ids.windows(2) {
            if win[0] >= win[1] {
                return Err(RosterError::UnsortedOrDuplicateParents(ev.event_id.clone()));
            }
        }
        // Verify canonical eventId
        let recomputed = compute_event_id(ev)?;
        if recomputed != ev.event_id {
            return Err(RosterError::EventIdMismatch {
                expected: recomputed,
                actual: ev.event_id.clone(),
            });
        }
        if let Some(existing) = by_id.get(&ev.event_id) {
            if existing != ev {
                return Err(RosterError::DuplicateEventIdConflict(ev.event_id.clone()));
            }
            continue;
        }
        by_id.insert(ev.event_id.clone(), ev.clone());
    }

    // Identify Genesis vs pruned Checkpoint root
    let genesis_ids: Vec<String> = by_id
        .values()
        .filter(|e| matches!(e.op, RosterOp::Genesis { .. }))
        .map(|e| e.event_id.clone())
        .collect();
    if genesis_ids.len() > 1 {
        return Err(RosterError::MultipleGenesisEvents);
    }
    let genesis_id = genesis_ids.into_iter().next();

    let pruned_checkpoint_root: Option<String> = if genesis_id.is_none() {
        // Find a CHECKPOINT whose parents are pruned (absent from by_id)
        let candidates: Vec<String> = by_id
            .values()
            .filter(|e| {
                matches!(e.op, RosterOp::Checkpoint { .. })
                    && e.parent_event_ids.iter().all(|p| !by_id.contains_key(p))
            })
            .map(|e| e.event_id.clone())
            .collect();
        if candidates.len() != 1 || trusted_anchor_admins.is_none() {
            return Err(RosterError::MissingGenesisOrAnchor);
        }
        Some(candidates[0].clone())
    } else {
        None
    };

    // 2. Verify parent existence & strict height invariant (never using displayTimestampMs!).
    for ev in by_id.values() {
        match &ev.op {
            RosterOp::Genesis {
                creator_sign_pub,
                key_rotation,
                ..
            } => {
                if !ev.parent_event_ids.is_empty() {
                    return Err(RosterError::InvalidHeight {
                        event_id: ev.event_id.clone(),
                        expected: 1,
                        actual: ev.height,
                    });
                }
                if ev.height != 1 {
                    return Err(RosterError::InvalidHeight {
                        event_id: ev.event_id.clone(),
                        expected: 1,
                        actual: ev.height,
                    });
                }
                if !verify_device_id(&ev.actor_device_id, creator_sign_pub) {
                    return Err(RosterError::UnauthorizedActor {
                        event_id: ev.event_id.clone(),
                        actor: ev.actor_device_id.clone(),
                        reason: "genesis actorDeviceId does not match creatorSignPub".into(),
                    });
                }
                verify_actor_sig(ev, creator_sign_pub)?;
                if key_rotation.wrap_version != 1 || key_rotation.new_key_epoch == 0 {
                    return Err(RosterError::InvalidKeyRotation(ev.event_id.clone()));
                }
            }
            _ => {
                if pruned_checkpoint_root.as_deref() == Some(ev.event_id.as_str()) {
                    // Validated against trusted_anchor_admins below
                    continue;
                }
                if ev.parent_event_ids.is_empty() {
                    return Err(RosterError::MissingParent {
                        event_id: ev.event_id.clone(),
                        parent_id: "<none>".into(),
                    });
                }
                let mut max_parent_height = 0u64;
                for pid in &ev.parent_event_ids {
                    let parent = by_id.get(pid).ok_or_else(|| RosterError::MissingParent {
                        event_id: ev.event_id.clone(),
                        parent_id: pid.clone(),
                    })?;
                    max_parent_height = max_parent_height.max(parent.height);
                }
                let expected_height = max_parent_height
                    .checked_add(1)
                    .ok_or(RosterError::CycleDetected)?;
                if ev.height != expected_height {
                    return Err(RosterError::InvalidHeight {
                        event_id: ev.event_id.clone(),
                        expected: expected_height,
                        actual: ev.height,
                    });
                }
            }
        }
    }

    // 3. Topological sort by (height ASC, event_id ASC) — 100% deterministic, zero timestamp use.
    let mut topo_ids: Vec<String> = by_id.keys().cloned().collect();
    topo_ids.sort_by(|a, b| {
        let ea = &by_id[a];
        let eb = &by_id[b];
        ea.height.cmp(&eb.height).then_with(|| a.cmp(b))
    });

    // Precompute strict ancestor sets Anc(e) for every event in topo order.
    let mut anc_map: HashMap<String, HashSet<String>> = HashMap::with_capacity(topo_ids.len());
    for eid in &topo_ids {
        let ev = &by_id[eid];
        let mut anc = HashSet::new();
        for pid in &ev.parent_event_ids {
            if by_id.contains_key(pid) {
                anc.insert(pid.clone());
                if let Some(p_anc) = anc_map.get(pid) {
                    anc.extend(p_anc.iter().cloned());
                }
            }
        }
        if anc.contains(eid) {
            return Err(RosterError::CycleDetected);
        }
        anc_map.insert(eid.clone(), anc);
    }

    // 4. Verify ancestor-closure authorization & per-op cryptographic proofs in topological order.
    // Memoize compiled states of strict subgraphs to keep compilation fast and exact.
    let mut verified_merges: HashMap<String, CompiledRoster> = HashMap::new();

    for eid in &topo_ids {
        let ev = &by_id[eid];
        if matches!(ev.op, RosterOp::Genesis { .. }) {
            continue;
        }

        if pruned_checkpoint_root.as_deref() == Some(eid.as_str()) {
            let anchors = trusted_anchor_admins.ok_or(RosterError::MissingGenesisOrAnchor)?;
            verify_pruned_checkpoint_root(ev, anchors)?;
            continue;
        }

        // Compile Anc(e) using already-validated ancestors
        let anc_ids = &anc_map[eid];
        let anc_state = compile_validated_subset(
            anc_ids,
            &by_id,
            &anc_map,
            &verified_merges,
            pruned_checkpoint_root.as_deref(),
        )?;

        // Actor must be an ACTIVE ADMIN in Anc(e)
        let actor_member = anc_state
            .members
            .iter()
            .find(|m| m.device_id == ev.actor_device_id)
            .ok_or_else(|| RosterError::UnauthorizedActor {
                event_id: ev.event_id.clone(),
                actor: ev.actor_device_id.clone(),
                reason: "actor is not an active member in Anc(e)".into(),
            })?;
        if actor_member.role != MemberRole::Admin {
            return Err(RosterError::UnauthorizedActor {
                event_id: ev.event_id.clone(),
                actor: ev.actor_device_id.clone(),
                reason: "actor role is MEMBER, requires ADMIN".into(),
            });
        }
        verify_actor_sig(ev, &actor_member.sign_public_key)?;

        // Per-op cryptographic & semantic validation in Anc(e)
        match &ev.op {
            RosterOp::Genesis { .. } => unreachable!(),
            RosterOp::AddMember {
                join_intent,
                key_rotation,
                ..
            } => {
                validate_join_intent_in_context(
                    ev,
                    join_intent,
                    &actor_member.sign_public_key,
                    &anc_state,
                )?;
                if let Some(kr) = key_rotation {
                    validate_key_rotation_basic(ev, kr, None)?;
                }
            }
            RosterOp::RevokeMember {
                revoke_spec,
                key_rotation,
            } => {
                if !anc_state
                    .members
                    .iter()
                    .any(|m| m.device_id == revoke_spec.target_device_id)
                    && !anc_state
                        .quarantined
                        .iter()
                        .any(|q| q.device_id == revoke_spec.target_device_id)
                {
                    return Err(RosterError::InvalidRevokeSpec(format!(
                        "target {} not found in Anc({})",
                        revoke_spec.target_device_id, ev.event_id
                    )));
                }
                if revoke_spec.replacement_device_id.is_some() {
                    return Err(RosterError::InvalidRevokeSpec(
                        "REVOKE_MEMBER must have replacementDeviceId = None".into(),
                    ));
                }
                validate_key_rotation_basic(ev, key_rotation, Some(&revoke_spec.target_device_id))?;
            }
            RosterOp::ReplaceMember {
                join_intent,
                revoke_spec,
                key_rotation,
                ..
            } => {
                validate_join_intent_in_context(
                    ev,
                    join_intent,
                    &actor_member.sign_public_key,
                    &anc_state,
                )?;
                if !anc_state
                    .members
                    .iter()
                    .any(|m| m.device_id == revoke_spec.target_device_id)
                {
                    return Err(RosterError::InvalidRevokeSpec(format!(
                        "replace target {} is not active in Anc({})",
                        revoke_spec.target_device_id, ev.event_id
                    )));
                }
                if revoke_spec.replacement_device_id.as_deref()
                    != Some(join_intent.target_device_id.as_str())
                {
                    return Err(RosterError::InvalidRevokeSpec(
                        "REPLACE_MEMBER replacementDeviceId must match joinIntent.targetDeviceId"
                            .into(),
                    ));
                }
                if revoke_spec.target_device_id == join_intent.target_device_id {
                    return Err(RosterError::InvalidRevokeSpec(
                        "REPLACE_MEMBER cannot replace a device with the same deviceId".into(),
                    ));
                }
                validate_key_rotation_basic(ev, key_rotation, Some(&revoke_spec.target_device_id))?;
            }
            RosterOp::EndorseMember { endorse_spec } => {
                if !anc_ids.contains(&endorse_spec.target_add_event_id) {
                    return Err(RosterError::InvalidEndorseSpec(format!(
                        "targetAddEventId {} not in Anc({})",
                        endorse_spec.target_add_event_id, ev.event_id
                    )));
                }
                let add_ev = &by_id[&endorse_spec.target_add_event_id];
                let added_target = match &add_ev.op {
                    RosterOp::AddMember { join_intent, .. }
                    | RosterOp::ReplaceMember { join_intent, .. } => &join_intent.target_device_id,
                    _ => {
                        return Err(RosterError::InvalidEndorseSpec(
                            "targetAddEventId is not an ADD_MEMBER or REPLACE_MEMBER event".into(),
                        ))
                    }
                };
                if added_target != &endorse_spec.target_device_id {
                    return Err(RosterError::InvalidEndorseSpec(
                        "endorseSpec.targetDeviceId does not match targetAddEventId".into(),
                    ));
                }
                if add_ev.actor_device_id == ev.actor_device_id {
                    return Err(RosterError::InvalidEndorseSpec(
                        "actor cannot self-endorse its own ADD_MEMBER/REPLACE_MEMBER".into(),
                    ));
                }
            }
            RosterOp::RotateKey { key_rotation } => {
                validate_key_rotation_basic(ev, key_rotation, None)?;
            }
            RosterOp::GroupMerge {
                merge_spec,
                key_rotation,
            } => {
                if let Some(kr) = key_rotation {
                    validate_key_rotation_basic(ev, kr, None)?;
                }
                let loser_compiled_opt = verify_group_merge_op(ev, merge_spec, loser_proofs)?;
                if let Some(loser_compiled) = loser_compiled_opt {
                    verified_merges.insert(ev.event_id.clone(), loser_compiled);
                }
            }
            RosterOp::Checkpoint { checkpoint_spec } => {
                verify_checkpoint_op(
                    ev,
                    checkpoint_spec,
                    &by_id,
                    &anc_map,
                    &verified_merges,
                    pruned_checkpoint_root.as_deref(),
                )?;
            }
        }
    }

    // 5. Compile the full validated DAG.
    let all_ids: HashSet<String> = by_id.keys().cloned().collect();
    compile_validated_subset(
        &all_ids,
        &by_id,
        &anc_map,
        &verified_merges,
        pruned_checkpoint_root.as_deref(),
    )
}

fn verify_actor_sig(ev: &RosterEvent, sign_pub: &[u8; 32]) -> Result<(), RosterError> {
    let sig_arr: [u8; 64] = ev
        .actor_signature
        .as_slice()
        .try_into()
        .map_err(|_| RosterError::InvalidActorSignature(ev.event_id.clone()))?;
    let preimage = canonical_event_sig_preimage(&ev.event_id)?;
    ed25519_verify_strict(sign_pub, &preimage, &sig_arr)
        .map_err(|_| RosterError::InvalidActorSignature(ev.event_id.clone()))
}

fn validate_key_rotation_basic(
    ev: &RosterEvent,
    kr: &KeyRotationSpec,
    must_exclude_device: Option<&str>,
) -> Result<(), RosterError> {
    if kr.wrap_version != 1 || kr.new_key_epoch == 0 {
        return Err(RosterError::InvalidKeyRotation(format!(
            "invalid wrapVersion or epoch in {}",
            ev.event_id
        )));
    }
    if let Some(excluded) = must_exclude_device {
        if kr.wrapped_gsk_by_device.contains_key(excluded) {
            return Err(RosterError::InvalidKeyRotation(format!(
                "revoked target {excluded} must not receive wrapped GSK in {}",
                ev.event_id
            )));
        }
    }
    Ok(())
}

fn validate_join_intent_in_context(
    ev: &RosterEvent,
    ji: &JoinIntent,
    actor_sign_pub: &[u8; 32],
    anc_state: &CompiledRoster,
) -> Result<(), RosterError> {
    ji.verify()
        .map_err(|e| RosterError::InvalidJoinIntent(e.to_string()))?;
    if ji.group_id != ev.group_id {
        return Err(RosterError::InvalidJoinIntent("groupId mismatch".into()));
    }
    if ji.inviter_device_id != ev.actor_device_id {
        return Err(RosterError::InvalidJoinIntent(
            "inviterDeviceId does not match actorDeviceId".into(),
        ));
    }
    if &ji.inviter_sign_pub != actor_sign_pub {
        return Err(RosterError::InvalidJoinIntent(
            "inviterSignPub does not match actor signPublicKey".into(),
        ));
    }
    if anc_state
        .revoked
        .iter()
        .any(|r| r.device_id == ji.target_device_id)
    {
        return Err(RosterError::InvalidJoinIntent(format!(
            "cannot re-add permanently revoked deviceId {}",
            ji.target_device_id
        )));
    }
    Ok(())
}

fn verify_group_merge_op(
    ev: &RosterEvent,
    ms: &MergeSpec,
    loser_proofs: &HashMap<String, Vec<RosterEvent>>,
) -> Result<Option<CompiledRoster>, RosterError> {
    if !verify_device_id(&ms.co_signer_device_id, &ms.co_signer_sign_pub) {
        return Err(RosterError::InvalidMergeProof(
            "coSignerDeviceId does not match coSignerSignPub".into(),
        ));
    }
    let co_sig: [u8; 64] = ms
        .co_signature
        .as_slice()
        .try_into()
        .map_err(|_| RosterError::InvalidMergeProof("invalid coSignature length".into()))?;

    let (winner_gid, loser_gid, winner_heads, loser_heads) = match ms.direction {
        MergeDirection::AbsorbLoser => (
            ev.group_id.as_str(),
            ms.peer_group_id.as_str(),
            ev.parent_event_ids.as_slice(),
            ms.peer_head_hashes.as_slice(),
        ),
        MergeDirection::RedirectToWinner => (
            ms.peer_group_id.as_str(),
            ev.group_id.as_str(),
            ms.peer_head_hashes.as_slice(),
            ev.parent_event_ids.as_slice(),
        ),
    };

    let preimage = canonical_group_merge_preimage(
        winner_gid,
        loser_gid,
        winner_heads,
        loser_heads,
        &ms.imported_members,
        &ms.imported_revoked_ids,
    )?;
    ed25519_verify_strict(&ms.co_signer_sign_pub, &preimage, &co_sig)
        .map_err(|_| RosterError::InvalidMergeProof("coSignature verification failed".into()))?;

    if ms.direction == MergeDirection::RedirectToWinner {
        return Ok(None);
    }

    // ABSORB_LOSER: MUST verify complete loserRosterProof independently via compile_roster!
    let loser_events = loser_proofs.get(&ms.loser_roster_proof_hash).ok_or_else(|| {
        RosterError::InvalidMergeProof(format!(
            "missing loserRosterProof for hash {}",
            ms.loser_roster_proof_hash
        ))
    })?;
    let actual_proof_hash = compute_roster_proof_hash(loser_events)?;
    if actual_proof_hash != ms.loser_roster_proof_hash {
        return Err(RosterError::InvalidMergeProof(
            "loserRosterProofHash mismatch".into(),
        ));
    }

    let loser_compiled = compile_roster_with_context(loser_events, loser_proofs, None)?;
    if loser_compiled.compile_status != CompileStatus::Converged {
        return Err(RosterError::InvalidMergeProof(
            "loser group is in unresolved conflict state".into(),
        ));
    }
    if loser_compiled.group_id != ms.peer_group_id {
        return Err(RosterError::InvalidMergeProof(
            "loserRosterProof groupId mismatch".into(),
        ));
    }
    if loser_compiled.genesis_event_id.as_deref() != Some(ms.peer_genesis_hash.as_str()) {
        return Err(RosterError::InvalidMergeProof(
            "loserRosterProof genesisEventId mismatch".into(),
        ));
    }
    let mut expected_loser_heads = ms.peer_head_hashes.clone();
    expected_loser_heads.sort();
    if loser_compiled.head_hashes != expected_loser_heads {
        return Err(RosterError::InvalidMergeProof(
            "loserRosterProof headHashes mismatch".into(),
        ));
    }

    // Verify coSigner is ACTIVE ADMIN in loser_compiled with matching public key
    let loser_admin = loser_compiled
        .members
        .iter()
        .find(|m| m.device_id == ms.co_signer_device_id && m.role == MemberRole::Admin)
        .ok_or_else(|| {
            RosterError::InvalidMergeProof(
                "coSignerDeviceId is not an ACTIVE ADMIN in loserRosterProof".into(),
            )
        })?;
    if loser_admin.sign_public_key != ms.co_signer_sign_pub {
        return Err(RosterError::InvalidMergeProof(
            "coSignerSignPub does not match loser admin public key".into(),
        ));
    }

    // Verify importedMembers strictly equals loser_compiled.members
    let mut claimed_members = ms.imported_members.clone();
    claimed_members.sort_by(|a, b| a.device_id.cmp(&b.device_id));
    let mut actual_members = loser_compiled.members.clone();
    actual_members.sort_by(|a, b| a.device_id.cmp(&b.device_id));
    if claimed_members != actual_members {
        return Err(RosterError::InvalidMergeProof(
            "importedMembers does not match compile_roster(loserRosterProof).members".into(),
        ));
    }

    // Verify importedRevokedIds is a superset of loser_compiled.revoked
    let claimed_revoked: HashSet<&str> =
        ms.imported_revoked_ids.iter().map(String::as_str).collect();
    for rev in &loser_compiled.revoked {
        if !claimed_revoked.contains(rev.device_id.as_str()) {
            return Err(RosterError::InvalidMergeProof(format!(
                "importedRevokedIds omits revoked loser member {}",
                rev.device_id
            )));
        }
    }

    Ok(Some(loser_compiled))
}

fn verify_checkpoint_op(
    ev: &RosterEvent,
    cs: &CheckpointSpec,
    by_id: &BTreeMap<String, RosterEvent>,
    anc_map: &HashMap<String, HashSet<String>>,
    verified_merges: &HashMap<String, CompiledRoster>,
    pruned_checkpoint_root: Option<&str>,
) -> Result<(), RosterError> {
    if cs.covered_head_hashes.is_empty() {
        return Err(RosterError::InvalidCheckpoint(
            "coveredHeadHashes cannot be empty".into(),
        ));
    }
    let mut covered_subset = HashSet::new();
    for hid in &cs.covered_head_hashes {
        if !anc_map[&ev.event_id].contains(hid) {
            return Err(RosterError::InvalidCheckpoint(format!(
                "coveredHeadHash {hid} is not in Anc({})",
                ev.event_id
            )));
        }
        covered_subset.insert(hid.clone());
        covered_subset.extend(anc_map[hid].iter().cloned());
    }

    let pre_state = compile_validated_subset(
        &covered_subset,
        by_id,
        anc_map,
        verified_merges,
        pruned_checkpoint_root,
    )?;

    if pre_state.compile_status != CompileStatus::Converged {
        return Err(RosterError::InvalidCheckpoint(
            "cannot checkpoint an unresolved conflict state".into(),
        ));
    }

    // Verify snapshot contents & compiledStateHash match pre-checkpoint compiled state
    let mut expected_active = pre_state.members.clone();
    expected_active.sort_by(|a, b| a.device_id.cmp(&b.device_id));
    let mut claimed_active = cs.snapshot_active_members.clone();
    claimed_active.sort_by(|a, b| a.device_id.cmp(&b.device_id));
    if expected_active != claimed_active {
        return Err(RosterError::InvalidCheckpoint(
            "checkpoint snapshotActiveMembers does not match pre-checkpoint state".into(),
        ));
    }

    let mut expected_revoked: Vec<String> =
        pre_state.revoked.iter().map(|r| r.device_id.clone()).collect();
    expected_revoked.sort();
    expected_revoked.dedup();
    let mut claimed_revoked = cs.snapshot_revoked_ids.clone();
    claimed_revoked.sort();
    claimed_revoked.dedup();
    if expected_revoked != claimed_revoked {
        return Err(RosterError::InvalidCheckpoint(
            "checkpoint snapshotRevokedIds does not match pre-checkpoint state".into(),
        ));
    }

    if cs.compiled_state_hash != pre_state.compiled_state_hash {
        return Err(RosterError::InvalidCheckpoint(
            "checkpoint compiledStateHash mismatch".into(),
        ));
    }

    let pre_admins: HashMap<&str, &[u8; 32]> = pre_state
        .members
        .iter()
        .filter(|m| m.role == MemberRole::Admin)
        .map(|m| (m.device_id.as_str(), &m.sign_public_key))
        .collect();

    verify_checkpoint_quorum_signatures(ev, cs, &pre_admins)
}

fn verify_pruned_checkpoint_root(
    ev: &RosterEvent,
    anchors: &[TrustedAnchorAdmin],
) -> Result<(), RosterError> {
    let cs = match &ev.op {
        RosterOp::Checkpoint { checkpoint_spec } => checkpoint_spec,
        _ => return Err(RosterError::MissingGenesisOrAnchor),
    };
    let anchor_map: HashMap<&str, &[u8; 32]> = anchors
        .iter()
        .map(|a| (a.device_id.as_str(), &a.sign_public_key))
        .collect();
    let actor_pub = anchor_map.get(ev.actor_device_id.as_str()).ok_or_else(|| {
        RosterError::UnauthorizedActor {
            event_id: ev.event_id.clone(),
            actor: ev.actor_device_id.clone(),
            reason: "pruned checkpoint actor is not in trusted anchor admins".into(),
        }
    })?;
    verify_actor_sig(ev, actor_pub)?;
    verify_checkpoint_quorum_signatures(ev, cs, &anchor_map)
}

fn verify_checkpoint_quorum_signatures(
    ev: &RosterEvent,
    cs: &CheckpointSpec,
    eligible_admins: &HashMap<&str, &[u8; 32]>,
) -> Result<(), RosterError> {
    let preimage = canonical_checkpoint_preimage(
        &ev.group_id,
        ev.height,
        &cs.compiled_state_hash,
        &cs.covered_head_hashes,
        &cs.snapshot_active_members,
        &cs.snapshot_revoked_ids,
    )?;

    let mut seen_signers: HashSet<&str> = HashSet::new();
    for qs in &cs.quorum_signatures {
        // Strict deduplication of signerDeviceId (R2-AG-04)
        if !seen_signers.insert(qs.signer_device_id.as_str()) {
            return Err(RosterError::InvalidCheckpoint(format!(
                "duplicate checkpoint signerDeviceId: {}",
                qs.signer_device_id
            )));
        }
        let pub_key = eligible_admins
            .get(qs.signer_device_id.as_str())
            .ok_or_else(|| {
                RosterError::InvalidCheckpoint(format!(
                    "checkpoint signer {} is not an ACTIVE ADMIN in pre-checkpoint state",
                    qs.signer_device_id
                ))
            })?;
        let sig_arr: [u8; 64] = qs
            .signature
            .as_slice()
            .try_into()
            .map_err(|_| RosterError::InvalidCheckpoint("invalid quorum signature length".into()))?;
        ed25519_verify_strict(pub_key, &preimage, &sig_arr).map_err(|_| {
            RosterError::InvalidCheckpoint(format!(
                "invalid checkpoint signature from {}",
                qs.signer_device_id
            ))
        })?;
    }

    let required = checkpoint_quorum_threshold(eligible_admins.len());
    if seen_signers.len() < required {
        return Err(RosterError::InvalidCheckpoint(format!(
            "insufficient checkpoint quorum: got {}, need {required}",
            seen_signers.len()
        )));
    }
    Ok(())
}

// ---------------------------------------------------------------------------
// Core Fixed-Point Revocation Causal Cut & State Derivation
// ---------------------------------------------------------------------------

#[derive(Debug, Clone)]
struct RevokeAction {
    event_id: String,
    actor: String,
    target: String,
    reason: RevokeReason,
    replacement_device_id: Option<String>,
}

fn compile_validated_subset(
    subset: &HashSet<String>,
    by_id: &BTreeMap<String, RosterEvent>,
    anc_map: &HashMap<String, HashSet<String>>,
    verified_merges: &HashMap<String, CompiledRoster>,
    pruned_checkpoint_root: Option<&str>,
) -> Result<CompiledRoster, RosterError> {
    let mut sub_topo: Vec<&RosterEvent> = subset.iter().map(|id| &by_id[id]).collect();
    sub_topo.sort_by(|a, b| a.height.cmp(&b.height).then_with(|| a.event_id.cmp(&b.event_id)));

    let group_id = sub_topo[0].group_id.clone();
    let mut group_name = String::new();
    let mut genesis_event_id: Option<String> = None;
    let mut latest_checkpoint_id: Option<String> = None;

    // Collect all revocation actions present in subset
    let mut revoke_actions: Vec<RevokeAction> = Vec::new();
    for ev in &sub_topo {
        match &ev.op {
            RosterOp::Genesis { group_name: gn, .. } => {
                group_name = gn.clone();
                genesis_event_id = Some(ev.event_id.clone());
            }
            RosterOp::RevokeMember { revoke_spec, .. } => {
                revoke_actions.push(RevokeAction {
                    event_id: ev.event_id.clone(),
                    actor: ev.actor_device_id.clone(),
                    target: revoke_spec.target_device_id.clone(),
                    reason: revoke_spec.reason,
                    replacement_device_id: None,
                });
            }
            RosterOp::ReplaceMember { revoke_spec, .. } => {
                revoke_actions.push(RevokeAction {
                    event_id: ev.event_id.clone(),
                    actor: ev.actor_device_id.clone(),
                    target: revoke_spec.target_device_id.clone(),
                    reason: revoke_spec.reason,
                    replacement_device_id: revoke_spec.replacement_device_id.clone(),
                });
            }
            _ => {}
        }
    }

    // Collect all actors that appear anywhere in revoke_actions
    let mut involved_actors: BTreeSet<String> = BTreeSet::new();
    for ra in &revoke_actions {
        involved_actors.insert(ra.actor.clone());
        involved_actors.insert(ra.target.clone());
    }

    // Fixed-point computation of ValidRevocations and Revocation Causal Cuts
    let mut active_revokes: Vec<RevokeAction> = revoke_actions.clone();
    let mut definitely_unrevoked: HashSet<String> = HashSet::new();
    let mut definitely_revoked: HashSet<String> = HashSet::new();
    let mut valid_revokes_of: HashMap<String, Vec<RevokeAction>> = HashMap::new();

    loop {
        let mut changed = false;

        // 1. Any actor with no active revocations targeting them is definitely unrevoked
        for actor in &involved_actors {
            if !definitely_unrevoked.contains(actor) && !definitely_revoked.contains(actor) {
                let targeted = active_revokes.iter().any(|r| &r.target == actor);
                if !targeted {
                    definitely_unrevoked.insert(actor.clone());
                    changed = true;
                }
            }
        }

        // 2. Any active revocation authored by a definitely_unrevoked actor (or authored by a
        //    revoked actor strictly inside their causal cut) is valid!
        let mut newly_valid: Vec<RevokeAction> = Vec::new();
        for ra in &active_revokes {
            let author_ok = definitely_unrevoked.contains(&ra.actor)
                || (definitely_revoked.contains(&ra.actor)
                    && is_in_causal_cut(&ra.event_id, &ra.actor, &valid_revokes_of, anc_map));
            if author_ok {
                let list = valid_revokes_of.entry(ra.target.clone()).or_default();
                if !list.iter().any(|x| x.event_id == ra.event_id) {
                    list.push(ra.clone());
                    newly_valid.push(ra.clone());
                    changed = true;
                }
                if definitely_revoked.insert(ra.target.clone()) {
                    changed = true;
                }
            }
        }

        // 3. Prune any active revocation authored by a definitely_revoked actor X outside Cut(X)
        let before_len = active_revokes.len();
        active_revokes.retain(|ra| {
            if definitely_revoked.contains(&ra.actor) {
                is_in_causal_cut(&ra.event_id, &ra.actor, &valid_revokes_of, anc_map)
            } else {
                true
            }
        });
        if active_revokes.len() != before_len {
            changed = true;
        }

        if !changed {
            break;
        }
    }

    // Check for unresolved concurrent mutual revocation (2-Admin CAP/Byzantine conflict, D6)
    let unresolved: Vec<&RevokeAction> = active_revokes
        .iter()
        .filter(|ra| !definitely_unrevoked.contains(&ra.actor) && !definitely_revoked.contains(&ra.actor))
        .collect();

    let mut conflict_detail: Option<ConflictDetail> = None;
    let mut frozen_conflict_actors: HashSet<String> = HashSet::new();
    let mut conflict_common_anc: Option<HashSet<String>> = None;

    if !unresolved.is_empty() {
        // Find canonical mutual concurrent pair (r_a, r_b) where r_a.actor == r_b.target && r_b.actor == r_a.target
        let mut pairs: Vec<(&RevokeAction, &RevokeAction)> = Vec::new();
        for i in 0..unresolved.len() {
            for j in (i + 1)..unresolved.len() {
                let a = unresolved[i];
                let b = unresolved[j];
                let is_mutual = a.actor == b.target && b.actor == a.target;
                let is_concurrent = !anc_map[&a.event_id].contains(&b.event_id)
                    && !anc_map[&b.event_id].contains(&a.event_id);
                if is_mutual && is_concurrent {
                    if a.event_id <= b.event_id {
                        pairs.push((a, b));
                    } else {
                        pairs.push((b, a));
                    }
                }
            }
        }
        pairs.sort_by(|x, y| {
            x.0.event_id
                .cmp(&y.0.event_id)
                .then_with(|| x.1.event_id.cmp(&y.1.event_id))
        });

        if let Some((ra, rb)) = pairs.first() {
            conflict_detail = Some(ConflictDetail {
                event_a_id: ra.event_id.clone(),
                actor_a: ra.actor.clone(),
                target_a: ra.target.clone(),
                event_b_id: rb.event_id.clone(),
                actor_b: rb.actor.clone(),
                target_b: rb.target.clone(),
            });
            frozen_conflict_actors.insert(ra.actor.clone());
            frozen_conflict_actors.insert(rb.actor.clone());
            let common: HashSet<String> = anc_map[&ra.event_id]
                .intersection(&anc_map[&rb.event_id])
                .cloned()
                .collect();
            conflict_common_anc = Some(common);
        } else {
            // General unresolved cycle among >2 admins: freeze all actors in unresolved set
            for ra in &unresolved {
                frozen_conflict_actors.insert(ra.actor.clone());
                frozen_conflict_actors.insert(ra.target.clone());
            }
            let first = unresolved[0];
            let second = unresolved.get(1).copied().unwrap_or(first);
            conflict_detail = Some(ConflictDetail {
                event_a_id: first.event_id.clone(),
                actor_a: first.actor.clone(),
                target_a: first.target.clone(),
                event_b_id: second.event_id.clone(),
                actor_b: second.actor.clone(),
                target_b: second.target.clone(),
            });
            conflict_common_anc = Some(HashSet::new());
        }
    }

    let compile_status = if conflict_detail.is_some() {
        CompileStatus::ConflictUserResolve
    } else {
        CompileStatus::Converged
    };

    // Helper: is an event cut by Revocation Causal Cut or frozen by unresolved conflict?
    let is_event_cut = |ev: &RosterEvent| -> bool {
        if definitely_revoked.contains(&ev.actor_device_id)
            && !is_in_causal_cut(&ev.event_id, &ev.actor_device_id, &valid_revokes_of, anc_map)
        {
            return true;
        }
        if let Some(ref common_anc) = conflict_common_anc {
            if frozen_conflict_actors.contains(&ev.actor_device_id)
                && !common_anc.contains(&ev.event_id)
            {
                return true;
            }
        }
        false
    };

    // Collect valid endorsements authored by UNREVOKED (non-cut) actors
    let mut valid_endorsements_by_add: HashMap<String, Vec<EndorsementRecord>> = HashMap::new();
    for ev in &sub_topo {
        if let RosterOp::EndorseMember { endorse_spec } = &ev.op {
            // Endorsement only counts if endorser is NOT revoked (and not frozen post-conflict)
            let endorser_revoked = definitely_revoked.contains(&ev.actor_device_id);
            let endorser_frozen = conflict_common_anc.as_ref().is_some_and(|common| {
                frozen_conflict_actors.contains(&ev.actor_device_id)
                    && !common.contains(&ev.event_id)
            });
            if !endorser_revoked && !endorser_frozen {
                valid_endorsements_by_add
                    .entry(endorse_spec.target_add_event_id.clone())
                    .or_default()
                    .push(EndorsementRecord {
                        endorse_event_id: ev.event_id.clone(),
                        actor_device_id: ev.actor_device_id.clone(),
                        target_add_event_id: endorse_spec.target_add_event_id.clone(),
                    });
            }
        }
    }

    // Build member, quarantine, revocation, and key rotation tables
    let mut members_map: BTreeMap<String, MemberSnapshot> = BTreeMap::new();
    let mut quarantined_map: BTreeMap<String, QuarantinedMember> = BTreeMap::new();
    let mut revoked_map: BTreeMap<String, RevokedMember> = BTreeMap::new();
    let mut valid_key_rotations: Vec<ValidKeyRotationRef> = Vec::new();
    let mut pruned_key_event_ids: Vec<String> = Vec::new();

    // Seed from pruned checkpoint root if present
    if let Some(root_id) = pruned_checkpoint_root {
        if subset.contains(root_id) {
            if let RosterOp::Checkpoint { checkpoint_spec } = &by_id[root_id].op {
                latest_checkpoint_id = Some(root_id.to_string());
                for m in &checkpoint_spec.snapshot_active_members {
                    members_map.insert(m.device_id.clone(), m.clone());
                }
                for rid in &checkpoint_spec.snapshot_revoked_ids {
                    revoked_map.insert(
                        rid.clone(),
                        RevokedMember {
                            device_id: rid.clone(),
                            revoke_event_id: root_id.to_string(),
                            revoked_by: by_id[root_id].actor_device_id.clone(),
                            reason: RevokeReason::UserRemoved,
                            replacement_device_id: None,
                        },
                    );
                }
            }
        }
    }

    // Apply all definitely valid revocations first so tombstones are permanent
    for (target, rlist) in &valid_revokes_of {
        let mut sorted_r = rlist.clone();
        sorted_r.sort_by(|a, b| a.event_id.cmp(&b.event_id));
        let first = &sorted_r[0];
        revoked_map.insert(
            target.clone(),
            RevokedMember {
                device_id: target.clone(),
                revoke_event_id: first.event_id.clone(),
                revoked_by: first.actor.clone(),
                reason: first.reason,
                replacement_device_id: first.replacement_device_id.clone(),
            },
        );
    }

    // Replay events in deterministic topological order
    for ev in &sub_topo {
        let cut = is_event_cut(ev);

        // Track key rotations (hard-pruned if cut!)
        if let Some(kr) = ev.op.key_rotation() {
            if cut {
                pruned_key_event_ids.push(ev.event_id.clone());
            } else {
                valid_key_rotations.push(ValidKeyRotationRef {
                    key_epoch: kr.new_key_epoch,
                    key_event_id: ev.event_id.clone(),
                    actor_device_id: ev.actor_device_id.clone(),
                    height: ev.height,
                    parent_event_ids: ev.parent_event_ids.clone(),
                    wrapped_gsk_by_device: kr.wrapped_gsk_by_device.clone(),
                });
            }
        }

        match &ev.op {
            RosterOp::Genesis {
                creator_display_name,
                creator_platform,
                creator_sign_pub,
                creator_kx_pub,
                computed_machine_hint,
                ..
            } => {
                if !revoked_map.contains_key(&ev.actor_device_id) {
                    members_map.insert(
                        ev.actor_device_id.clone(),
                        MemberSnapshot {
                            device_id: ev.actor_device_id.clone(),
                            display_name: creator_display_name.clone(),
                            platform: creator_platform.clone(),
                            role: MemberRole::Admin,
                            sign_public_key: *creator_sign_pub,
                            kx_public_key: *creator_kx_pub,
                            machine_hint: computed_machine_hint.clone(),
                            add_event_id: ev.event_id.clone(),
                            added_by: ev.actor_device_id.clone(),
                            endorsements: Vec::new(),
                        },
                    );
                }
            }
            RosterOp::AddMember {
                join_intent,
                computed_machine_hint,
                ..
            }
            | RosterOp::ReplaceMember {
                join_intent,
                computed_machine_hint,
                ..
            } => {
                let target_id = &join_intent.target_device_id;
                if revoked_map.contains_key(target_id) {
                    continue;
                }
                let mut endorsements = valid_endorsements_by_add
                    .get(&ev.event_id)
                    .cloned()
                    .unwrap_or_default();
                endorsements.sort_by(|a, b| a.endorse_event_id.cmp(&b.endorse_event_id));

                if cut && endorsements.is_empty() {
                    // Added by a revoked actor outside Cut(actor) with NO unrevoked ADMIN endorsement -> QUARANTINED!
                    quarantined_map.insert(
                        target_id.clone(),
                        QuarantinedMember {
                            device_id: target_id.clone(),
                            add_event_id: ev.event_id.clone(),
                            added_by: ev.actor_device_id.clone(),
                            reason: "ADDED_BEYOND_REVOCATION_CUT".into(),
                        },
                    );
                } else {
                    quarantined_map.remove(target_id);
                    members_map.insert(
                        target_id.clone(),
                        MemberSnapshot {
                            device_id: target_id.clone(),
                            display_name: join_intent.display_name.clone(),
                            platform: join_intent.platform.clone(),
                            role: join_intent.requested_role,
                            sign_public_key: join_intent.target_sign_pub,
                            kx_public_key: join_intent.target_kx_pub,
                            machine_hint: computed_machine_hint.clone(),
                            add_event_id: ev.event_id.clone(),
                            added_by: ev.actor_device_id.clone(),
                            endorsements,
                        },
                    );
                }
            }
            RosterOp::GroupMerge { merge_spec, .. } => {
                if cut {
                    continue;
                }
                if merge_spec.direction == MergeDirection::AbsorbLoser {
                    // First record all imported revoked IDs (revocation union prevents resurrection!)
                    for rid in &merge_spec.imported_revoked_ids {
                        members_map.remove(rid);
                        quarantined_map.remove(rid);
                        revoked_map.entry(rid.clone()).or_insert_with(|| RevokedMember {
                            device_id: rid.clone(),
                            revoke_event_id: ev.event_id.clone(),
                            revoked_by: merge_spec.co_signer_device_id.clone(),
                            reason: RevokeReason::UserRemoved,
                            replacement_device_id: None,
                        });
                    }
                    // Import verified active members (never resurrecting any revoked device!)
                    let imported = verified_merges
                        .get(&ev.event_id)
                        .map(|c| c.members.as_slice())
                        .unwrap_or(merge_spec.imported_members.as_slice());
                    for m in imported {
                        if revoked_map.contains_key(&m.device_id) {
                            continue;
                        }
                        members_map.entry(m.device_id.clone()).or_insert_with(|| m.clone());
                    }
                }
            }
            RosterOp::Checkpoint { .. } => {
                if !cut {
                    latest_checkpoint_id = Some(ev.event_id.clone());
                }
            }
            RosterOp::RevokeMember { .. }
            | RosterOp::EndorseMember { .. }
            | RosterOp::RotateKey { .. } => {}
        }
    }

    // Ensure no revoked member remains in members_map or quarantined_map
    for rid in revoked_map.keys() {
        members_map.remove(rid);
        quarantined_map.remove(rid);
    }

    // Compute DAG headHashes (tips in subset with no children in subset)
    let mut referenced_as_parent: HashSet<&str> = HashSet::new();
    for ev in &sub_topo {
        for pid in &ev.parent_event_ids {
            if subset.contains(pid) {
                referenced_as_parent.insert(pid.as_str());
            }
        }
    }
    let mut head_hashes: Vec<String> = sub_topo
        .iter()
        .filter(|ev| !referenced_as_parent.contains(ev.event_id.as_str()))
        .map(|ev| ev.event_id.clone())
        .collect();
    head_hashes.sort();

    let epoch = sub_topo.iter().map(|e| e.height).max().unwrap_or(0);

    // Deterministic winning active key epoch: (newKeyEpoch DESC, eventId ASC)
    valid_key_rotations.sort_by(|a, b| {
        b.key_epoch
            .cmp(&a.key_epoch)
            .then_with(|| a.key_event_id.cmp(&b.key_event_id))
    });
    pruned_key_event_ids.sort();

    let (active_key_epoch, active_key_event_id, needs_convergence_rotation) =
        if let Some(winner) = valid_key_rotations.first() {
            let missing_any = members_map
                .keys()
                .any(|dev_id| !winner.wrapped_gsk_by_device.contains_key(dev_id));
            (winner.key_epoch, winner.key_event_id.clone(), missing_any)
        } else {
            (0, String::new(), !members_map.is_empty())
        };

    let members: Vec<MemberSnapshot> = members_map.into_values().collect();
    let quarantined: Vec<QuarantinedMember> = quarantined_map.into_values().collect();
    let revoked: Vec<RevokedMember> = revoked_map.into_values().collect();
    let revoked_ids: Vec<String> = revoked.iter().map(|r| r.device_id.clone()).collect();

    let compiled_state_hash = compute_compiled_state_hash(
        &group_id,
        active_key_epoch,
        &active_key_event_id,
        &head_hashes,
        &members,
        &revoked_ids,
    )?;

    Ok(CompiledRoster {
        schema_version: ROSTER_SCHEMA_VERSION,
        group_id,
        group_name,
        genesis_event_id,
        compile_status,
        epoch,
        active_key_epoch,
        active_key_event_id,
        head_hashes,
        checkpoint_event_id: latest_checkpoint_id,
        members,
        quarantined,
        revoked,
        conflict_detail,
        valid_key_rotations,
        pruned_key_event_ids,
        needs_convergence_rotation,
        compiled_state_hash,
    })
}

fn is_in_causal_cut(
    event_id: &str,
    actor: &str,
    valid_revokes_of: &HashMap<String, Vec<RevokeAction>>,
    anc_map: &HashMap<String, HashSet<String>>,
) -> bool {
    if let Some(revokes) = valid_revokes_of.get(actor) {
        revokes.iter().any(|r| anc_map[&r.event_id].contains(event_id))
    } else {
        true
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::aead::wrap_gsk_for_recipient;
    use crate::crypto::identity::DeviceIdentity;

    fn make_key_rotation(
        group_id: &str,
        epoch: u64,
        height: u64,
        parents: &[String],
        actor: &DeviceIdentity,
        recipients: &[&DeviceIdentity],
        gsk: &[u8; 32],
    ) -> KeyRotationSpec {
        let mut wrapped = BTreeMap::new();
        for r in recipients {
            let entry = wrap_gsk_for_recipient(
                group_id,
                epoch,
                height,
                parents,
                r.device_id(),
                r.kx_public(),
                actor.device_id(),
                gsk,
            )
            .unwrap();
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
            session_id: [0x11; 16],
            nonce_a: [0x22; 16],
            nonce_b: [0x33; 16],
            spake_transcript_hash: [0x44; 32],
            roster_head_hashes: heads,
            expires_at_ms: 9_999_999_999,
            display_name: name.to_string(),
            platform: "MACOS".to_string(),
            member_acceptance_sig: Vec::new(),
        };
        ji.sign(target.sign_secret()).unwrap();
        ji
    }

    #[test]
    fn revocation_causal_cut_prunes_stolen_admin_high_height_fork_and_quarantines_unendorsed_add() {
        let g = DeviceIdentity::from_seeds([1; 32], [11; 32]);
        let a = DeviceIdentity::from_seeds([2; 32], [12; 32]);
        let c_legit = DeviceIdentity::from_seeds([3; 32], [13; 32]);
        let z_evil = DeviceIdentity::from_seeds([4; 32], [14; 32]);
        let gid = "npg_testgrouprevocationcut0000";

        let kr1 = make_key_rotation(gid, 1, 1, &[], &g, &[&g], &[0xAA; 32]);
        let e1 = build_and_sign_event(
            gid,
            1,
            vec![],
            g.device_id(),
            g.sign_secret(),
            1000,
            RosterOp::Genesis {
                group_name: "Team".into(),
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
        let ji_a = make_signed_join_intent(gid, &g, &a, MemberRole::Admin, vec![e1.event_id.clone()], "A");
        let kr2 = make_key_rotation(gid, 2, 2, std::slice::from_ref(&e1.event_id), &g, &[&g, &a], &[0xBB; 32]);
        let e2 = build_and_sign_event(
            gid,
            2,
            vec![e1.event_id.clone()],
            g.device_id(),
            g.sign_secret(),
            2000,
            RosterOp::AddMember {
                join_intent: ji_a,
                computed_machine_hint: None,
                key_rotation: Some(kr2),
            },
        )
        .unwrap();

        // A legitimately adds C_legit (h=3) BEFORE A is revoked
        let ji_c = make_signed_join_intent(gid, &a, &c_legit, MemberRole::Member, vec![e2.event_id.clone()], "C");
        let e3 = build_and_sign_event(
            gid,
            3,
            vec![e2.event_id.clone()],
            a.device_id(),
            a.sign_secret(),
            3000,
            RosterOp::AddMember {
                join_intent: ji_c,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();

        // G observes e3 and revokes compromised A (h=4, epoch=3)
        let kr3 = make_key_rotation(gid, 3, 4, std::slice::from_ref(&e3.event_id), &g, &[&g, &c_legit], &[0xCC; 32]);
        let e4_revoke_a = build_and_sign_event(
            gid,
            4,
            vec![e3.event_id.clone()],
            g.device_id(),
            g.sign_secret(),
            4000,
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

        // Compromised A offline forks from e3, adds Z_evil (h=4, backdated timestamp=1!),
        // and pumps 50 ROTATE_KEY events up to height=54, epoch=9999!
        let mut events = vec![e1.clone(), e2.clone(), e3.clone(), e4_revoke_a.clone()];
        let ji_z = make_signed_join_intent(gid, &a, &z_evil, MemberRole::Admin, vec![e3.event_id.clone()], "Evil");
        let e_evil_add = build_and_sign_event(
            gid,
            4,
            vec![e3.event_id.clone()],
            a.device_id(),
            a.sign_secret(),
            1, // backdated displayTimestampMs!
            RosterOp::AddMember {
                join_intent: ji_z,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();
        let mut prev_id = e_evil_add.event_id.clone();
        events.push(e_evil_add);
        for i in 1..=20u64 {
            let h = 4 + i;
            let kr_fake = make_key_rotation(gid, 9000 + i, h, &[prev_id.clone()], &a, &[&a, &z_evil], &[0xEE; 32]);
            let ev = build_and_sign_event(
                gid,
                h,
                vec![prev_id.clone()],
                a.device_id(),
                a.sign_secret(),
                1,
                RosterOp::RotateKey { key_rotation: kr_fake },
            )
            .unwrap();
            prev_id = ev.event_id.clone();
            events.push(ev);
        }

        let compiled = compile_roster(&events).unwrap();
        assert_eq!(compiled.compile_status, CompileStatus::Converged);
        // Legitimate C added inside Anc(revoke_A) stays ACTIVE!
        assert!(compiled.members.iter().any(|m| m.device_id == c_legit.device_id()));
        // Compromised A is REVOKED
        assert!(compiled.revoked.iter().any(|r| r.device_id == a.device_id()));
        // Evil Z added outside Cut(A) is QUARANTINED (never ACTIVE!)
        assert!(!compiled.members.iter().any(|m| m.device_id == z_evil.device_id()));
        assert!(compiled.quarantined.iter().any(|q| q.device_id == z_evil.device_id()));
        // All 20 forged ROTATE_KEY epochs (9001..9020) are HARD PRUNED; honest epoch 3 wins!
        assert_eq!(compiled.active_key_epoch, 3);
        assert_eq!(compiled.active_key_event_id, e4_revoke_a.event_id);
        assert_eq!(compiled.pruned_key_event_ids.len(), 20);
    }

    #[test]
    fn two_admin_concurrent_mutual_revocation_enters_conflict_user_resolve() {
        let a = DeviceIdentity::from_seeds([10; 32], [20; 32]);
        let b = DeviceIdentity::from_seeds([11; 32], [21; 32]);
        let gid = "npg_mutualconflict000000000000";

        let kr1 = make_key_rotation(gid, 1, 1, &[], &a, &[&a], &[1; 32]);
        let e1 = build_and_sign_event(
            gid,
            1,
            vec![],
            a.device_id(),
            a.sign_secret(),
            100,
            RosterOp::Genesis {
                group_name: "Duo".into(),
                creator_display_name: "A".into(),
                creator_platform: "MACOS".into(),
                creator_sign_pub: *a.sign_public(),
                creator_kx_pub: *a.kx_public(),
                computed_machine_hint: None,
                key_rotation: kr1,
            },
        )
        .unwrap();

        let ji_b = make_signed_join_intent(gid, &a, &b, MemberRole::Admin, vec![e1.event_id.clone()], "B");
        let kr2 = make_key_rotation(gid, 2, 2, std::slice::from_ref(&e1.event_id), &a, &[&a, &b], &[2; 32]);
        let e2 = build_and_sign_event(
            gid,
            2,
            vec![e1.event_id.clone()],
            a.device_id(),
            a.sign_secret(),
            200,
            RosterOp::AddMember {
                join_intent: ji_b,
                computed_machine_hint: None,
                key_rotation: Some(kr2),
            },
        )
        .unwrap();

        // Concurrent mutual revocations from e2
        let kr_a = make_key_rotation(gid, 3, 3, std::slice::from_ref(&e2.event_id), &a, &[&a], &[3; 32]);
        let r_b = build_and_sign_event(
            gid,
            3,
            vec![e2.event_id.clone()],
            a.device_id(),
            a.sign_secret(),
            300,
            RosterOp::RevokeMember {
                revoke_spec: RevokeSpec {
                    target_device_id: b.device_id().to_string(),
                    reason: RevokeReason::Compromised,
                    replacement_device_id: None,
                },
                key_rotation: kr_a,
            },
        )
        .unwrap();

        let kr_b = make_key_rotation(gid, 3, 3, std::slice::from_ref(&e2.event_id), &b, &[&b], &[4; 32]);
        let r_a = build_and_sign_event(
            gid,
            3,
            vec![e2.event_id.clone()],
            b.device_id(),
            b.sign_secret(),
            301,
            RosterOp::RevokeMember {
                revoke_spec: RevokeSpec {
                    target_device_id: a.device_id().to_string(),
                    reason: RevokeReason::Compromised,
                    replacement_device_id: None,
                },
                key_rotation: kr_b,
            },
        )
        .unwrap();

        let compiled = compile_roster(&[e1, e2, r_b, r_a]).unwrap();
        assert_eq!(compiled.compile_status, CompileStatus::ConflictUserResolve);
        assert!(compiled.conflict_detail.is_some());
        assert_eq!(compiled.active_key_epoch, 2); // post-conflict rotations frozen
    }

    #[test]
    fn checkpoint_rejects_duplicate_signer_and_non_admin_and_accepts_valid_quorum() {
        let a = DeviceIdentity::from_seeds([31; 32], [41; 32]);
        let b = DeviceIdentity::from_seeds([32; 32], [42; 32]);
        let m = DeviceIdentity::from_seeds([33; 32], [43; 32]);
        let gid = "npg_checkpointtest000000000000";

        let kr1 = make_key_rotation(gid, 1, 1, &[], &a, &[&a], &[1; 32]);
        let e1 = build_and_sign_event(
            gid,
            1,
            vec![],
            a.device_id(),
            a.sign_secret(),
            10,
            RosterOp::Genesis {
                group_name: "CP".into(),
                creator_display_name: "A".into(),
                creator_platform: "MACOS".into(),
                creator_sign_pub: *a.sign_public(),
                creator_kx_pub: *a.kx_public(),
                computed_machine_hint: None,
                key_rotation: kr1,
            },
        )
        .unwrap();
        let ji_b = make_signed_join_intent(gid, &a, &b, MemberRole::Admin, vec![e1.event_id.clone()], "B");
        let e2 = build_and_sign_event(
            gid,
            2,
            vec![e1.event_id.clone()],
            a.device_id(),
            a.sign_secret(),
            20,
            RosterOp::AddMember {
                join_intent: ji_b,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();
        let ji_m = make_signed_join_intent(gid, &a, &m, MemberRole::Member, vec![e2.event_id.clone()], "M");
        let e3 = build_and_sign_event(
            gid,
            3,
            vec![e2.event_id.clone()],
            a.device_id(),
            a.sign_secret(),
            30,
            RosterOp::AddMember {
                join_intent: ji_m,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();

        let pre = compile_roster(&[e1.clone(), e2.clone(), e3.clone()]).unwrap();
        let preimage = canonical_checkpoint_preimage(
            gid,
            4,
            &pre.compiled_state_hash,
            &pre.head_hashes,
            &pre.members,
            &[],
        )
        .unwrap();
        let sig_a = a.sign(&preimage).to_vec();
        let sig_b = b.sign(&preimage).to_vec();
        let sig_m = m.sign(&preimage).to_vec();

        // 1. Duplicate signer A twice -> MUST FAIL!
        let bad_dup = build_and_sign_event(
            gid,
            4,
            pre.head_hashes.clone(),
            a.device_id(),
            a.sign_secret(),
            40,
            RosterOp::Checkpoint {
                checkpoint_spec: CheckpointSpec {
                    compiled_state_hash: pre.compiled_state_hash.clone(),
                    covered_head_hashes: pre.head_hashes.clone(),
                    quorum_signatures: vec![
                        CheckpointSignature {
                            signer_device_id: a.device_id().to_string(),
                            signature: sig_a.clone(),
                        },
                        CheckpointSignature {
                            signer_device_id: a.device_id().to_string(),
                            signature: sig_a.clone(),
                        },
                    ],
                    snapshot_active_members: pre.members.clone(),
                    snapshot_revoked_ids: vec![],
                },
            },
        )
        .unwrap();
        assert!(matches!(
            compile_roster(&[e1.clone(), e2.clone(), e3.clone(), bad_dup]),
            Err(RosterError::InvalidCheckpoint(_))
        ));

        // 2. Non-admin M as second signer -> MUST FAIL!
        let bad_member = build_and_sign_event(
            gid,
            4,
            pre.head_hashes.clone(),
            a.device_id(),
            a.sign_secret(),
            40,
            RosterOp::Checkpoint {
                checkpoint_spec: CheckpointSpec {
                    compiled_state_hash: pre.compiled_state_hash.clone(),
                    covered_head_hashes: pre.head_hashes.clone(),
                    quorum_signatures: vec![
                        CheckpointSignature {
                            signer_device_id: a.device_id().to_string(),
                            signature: sig_a.clone(),
                        },
                        CheckpointSignature {
                            signer_device_id: m.device_id().to_string(),
                            signature: sig_m,
                        },
                    ],
                    snapshot_active_members: pre.members.clone(),
                    snapshot_revoked_ids: vec![],
                },
            },
        )
        .unwrap();
        assert!(matches!(
            compile_roster(&[e1.clone(), e2.clone(), e3.clone(), bad_member]),
            Err(RosterError::InvalidCheckpoint(_))
        ));

        // 3. Valid distinct ADMIN quorum {A, B} -> PASS!
        let good_cp = build_and_sign_event(
            gid,
            4,
            pre.head_hashes.clone(),
            a.device_id(),
            a.sign_secret(),
            40,
            RosterOp::Checkpoint {
                checkpoint_spec: CheckpointSpec {
                    compiled_state_hash: pre.compiled_state_hash.clone(),
                    covered_head_hashes: pre.head_hashes.clone(),
                    quorum_signatures: vec![
                        CheckpointSignature {
                            signer_device_id: a.device_id().to_string(),
                            signature: sig_a,
                        },
                        CheckpointSignature {
                            signer_device_id: b.device_id().to_string(),
                            signature: sig_b,
                        },
                    ],
                    snapshot_active_members: pre.members.clone(),
                    snapshot_revoked_ids: vec![],
                },
            },
        )
        .unwrap();
        let compiled = compile_roster(&[e1, e2, e3, good_cp.clone()]).unwrap();
        assert_eq!(compiled.checkpoint_event_id, Some(good_cp.event_id));
    }

    #[test]
    fn group_merge_verifies_loser_proof_and_blocks_revoked_resurrection() {
        let w_admin = DeviceIdentity::from_seeds([51; 32], [61; 32]);
        let l_admin = DeviceIdentity::from_seeds([52; 32], [62; 32]);
        let l_revoked = DeviceIdentity::from_seeds([53; 32], [63; 32]);
        let gid_w = "npg_winnergroup000000000000000";
        let gid_l = "npg_losergroup0000000000000000";

        // Build Winner group {w_admin}
        let w_kr1 = make_key_rotation(gid_w, 1, 1, &[], &w_admin, &[&w_admin], &[0x11; 32]);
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

        // Build Loser group {l_admin} with l_revoked added then revoked
        let l_kr1 = make_key_rotation(gid_l, 1, 1, &[], &l_admin, &[&l_admin], &[0x22; 32]);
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
        let ji_lr = make_signed_join_intent(gid_l, &l_admin, &l_revoked, MemberRole::Member, vec![l1.event_id.clone()], "Bad");
        let l2 = build_and_sign_event(
            gid_l,
            2,
            vec![l1.event_id.clone()],
            l_admin.device_id(),
            l_admin.sign_secret(),
            200,
            RosterOp::AddMember {
                join_intent: ji_lr,
                computed_machine_hint: None,
                key_rotation: None,
            },
        )
        .unwrap();
        let l_kr2 = make_key_rotation(gid_l, 2, 3, std::slice::from_ref(&l2.event_id), &l_admin, &[&l_admin], &[0x33; 32]);
        let l3 = build_and_sign_event(
            gid_l,
            3,
            vec![l2.event_id.clone()],
            l_admin.device_id(),
            l_admin.sign_secret(),
            300,
            RosterOp::RevokeMember {
                revoke_spec: RevokeSpec {
                    target_device_id: l_revoked.device_id().to_string(),
                    reason: RevokeReason::Compromised,
                    replacement_device_id: None,
                },
                key_rotation: l_kr2,
            },
        )
        .unwrap();

        let loser_events = vec![l1.clone(), l2.clone(), l3.clone()];
        let loser_compiled = compile_roster(&loser_events).unwrap();
        let proof_hash = compute_roster_proof_hash(&loser_events).unwrap();
        let mut proofs = HashMap::new();
        proofs.insert(proof_hash.clone(), loser_events);

        // Attempt 1: omit l_revoked from importedRevokedIds -> MUST FAIL!
        let bad_pre = canonical_group_merge_preimage(
            gid_w,
            gid_l,
            std::slice::from_ref(&w1.event_id),
            &loser_compiled.head_hashes,
            &loser_compiled.members,
            &[],
        )
        .unwrap();
        let bad_merge = build_and_sign_event(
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
                    co_signature: l_admin.sign(&bad_pre).to_vec(),
                    loser_roster_proof_hash: proof_hash.clone(),
                    imported_members: loser_compiled.members.clone(),
                    imported_revoked_ids: vec![], // omits revoked member!
                },
                key_rotation: None,
            },
        )
        .unwrap();
        assert!(matches!(
            compile_roster_with_context(&[w1.clone(), bad_merge], &proofs, None),
            Err(RosterError::InvalidMergeProof(_))
        ));

        // Attempt 2: honest merge with full importedRevokedIds -> PASS!
        let imported_revoked = vec![l_revoked.device_id().to_string()];
        let good_pre = canonical_group_merge_preimage(
            gid_w,
            gid_l,
            std::slice::from_ref(&w1.event_id),
            &loser_compiled.head_hashes,
            &loser_compiled.members,
            &imported_revoked,
        )
        .unwrap();
        let w_kr2 = make_key_rotation(
            gid_w,
            2,
            2,
            std::slice::from_ref(&w1.event_id),
            &w_admin,
            &[&w_admin, &l_admin],
            &[0x44; 32],
        );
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
                    loser_roster_proof_hash: proof_hash,
                    imported_members: loser_compiled.members.clone(),
                    imported_revoked_ids: imported_revoked,
                },
                key_rotation: Some(w_kr2),
            },
        )
        .unwrap();
        let merged = compile_roster_with_context(&[w1, good_merge], &proofs, None).unwrap();
        assert_eq!(merged.members.len(), 2);
        assert!(merged.revoked.iter().any(|r| r.device_id == l_revoked.device_id()));
        assert!(!merged.needs_convergence_rotation);
    }
}

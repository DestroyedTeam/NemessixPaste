//! RFC-004 v2.1 §2.3.2, §2.5.1, and §2.5.2 AEAD & key-derivation primitives:
//!
//! 1. L1 WebSocket bidirectional stream AEAD (`WsStreamCipher`, monotonic `frame_seq < 2^32`).
//! 2. L1 Stateless HTTP per-request AEAD, HMAC request/response binding, RFC 6479 256-bit
//!    sliding anti-replay window (`HttpReplayWindow`), and streaming block truncation guard
//!    (`verify_and_open_http_response`, `R2-AG-01`).
//! 3. `wrappedGskByDevice` acyclic AAD envelope (`WrappedGskEntry`, §2.3.2).
//! 4. L2 CEK wrapping (`R2-AG-02` `key_event_id` binding), `ContentManifest` chunk AEAD +
//!    SHA-256 verification, GMK derivation, and concurrent-fork `GskGraceCache`.

use std::collections::BTreeMap;

use chacha20poly1305::{
    aead::{Aead, KeyInit, Payload},
    ChaCha20Poly1305, Nonce,
};
use hkdf::Hkdf;
use hmac::{Hmac, Mac};
use rand_core::{OsRng, RngCore};
use serde::{Deserialize, Serialize};
use sha2::Sha256;
use subtle::ConstantTimeEq;
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

use crate::canonical::{sha256_bytes, CanonicalWriter};
use crate::crypto::identity::{x25519_dh, x25519_public_from_secret};
use crate::crypto::noise_xx::L1SessionKeys;

type HmacSha256 = Hmac<Sha256>;

/// Hard sequence cap for L1 WebSocket stream frames (`2^32`).
pub const MAX_WS_FRAME_SEQ: u64 = 1u64 << 32;

/// Maximum plaintext size for a single L1 HTTP streaming AEAD block (256 KiB).
pub const MAX_HTTP_STREAM_BLOCK_PLAINTEXT: usize = 256 * 1024;
/// Maximum ciphertext size (including 16-byte Poly1305 tag) for a single L1 HTTP streaming block.
pub const MAX_HTTP_STREAM_BLOCK_CIPHERTEXT: usize = MAX_HTTP_STREAM_BLOCK_PLAINTEXT + 16;

pub const WS_AAD_DOMAIN: &str = "np-l1-ws-aad-v4";

pub const HTTP_DIR_REQUEST: u8 = 0x11;
pub const HTTP_DIR_RESPONSE: u8 = 0x12;
pub const HTTP_REQ_KEY_INFO: &[u8] = b"np-l1-http-req";
pub const HTTP_AAD_DOMAIN: &str = "np-l1-http-aad-v4";
pub const HTTP_REQ_MAC_DOMAIN: &str = "np-l1-http-req-mac-v4";
pub const HTTP_RESP_MAC_DOMAIN: &str = "np-l1-http-resp-mac-v4";

pub const GSK_WRAP_INFO: &[u8] = b"nemessixpaste-v4-gsk-wrap-v1";
pub const GSK_AAD_DOMAIN: &str = "nemessixpaste-v4-gsk-aad-v1";

pub const L2_CEK_AAD_DOMAIN: &str = "np-l2-cek-v4";
pub const L2_CHUNK_KEY_INFO: &[u8] = b"np-l2-chunk-v4";
pub const L2_CHUNK_AAD_DOMAIN: &str = "np-l2-chunk-aad-v4";
pub const GMK_INFO: &[u8] = b"nemessixpaste-v4-roster-meta";

/// Maximum epoch delta kept in `GskGraceCache` (current epoch plus 2 preceding epochs).
pub const GSK_GRACE_MAX_EPOCH_DELTA: u64 = 2;
/// Maximum time (5 minutes) a superseded GSK remains valid in `GskGraceCache`.
pub const GSK_GRACE_WINDOW_MS: u64 = 300_000;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum AeadError {
    EncryptionFailed,
    DecryptionFailed,
    InvalidSeq,
    RekeyRequired,
    ReplayDuplicate,
    ReplayExpired,
    MacMismatch,
    ResponseBindingMismatch,
    /// `L1_TRUNCATED_RESPONSE`: premature EOF, missing/invalid final flag, or trailing bytes.
    TruncatedResponse,
    LowOrderDhPoint,
    InvalidKeyLength,
    InvalidFrame,
    BlockTooLarge,
    ChunkHashMismatch,
}

impl std::fmt::Display for AeadError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::EncryptionFailed => write!(f, "ChaCha20-Poly1305 encryption failed"),
            Self::DecryptionFailed => write!(f, "ChaCha20-Poly1305 decryption failed"),
            Self::InvalidSeq => write!(f, "sequence number must be >= 1"),
            Self::RekeyRequired => write!(f, "WS frame_seq reached 2^32 cap; L1 rekey required"),
            Self::ReplayDuplicate => write!(f, "duplicate sequence number detected (replay)"),
            Self::ReplayExpired => write!(f, "sequence number fell behind 256-bit replay window"),
            Self::MacMismatch => write!(f, "HMAC-SHA256 authentication failed"),
            Self::ResponseBindingMismatch => {
                write!(f, "HTTP response echo headers do not match sent request")
            }
            Self::TruncatedResponse => write!(f, "L1_TRUNCATED_RESPONSE: invalid stream framing"),
            Self::LowOrderDhPoint => write!(f, "X25519 DH produced all-zero low-order shared secret"),
            Self::InvalidKeyLength => write!(f, "unwrapped key plaintext is not 32 bytes"),
            Self::InvalidFrame => write!(f, "invalid AEAD frame parameters"),
            Self::BlockTooLarge => write!(
                f,
                "HTTP stream block exceeds MAX_HTTP_STREAM_BLOCK_PLAINTEXT/CIPHERTEXT"
            ),
            Self::ChunkHashMismatch => {
                write!(f, "decrypted manifest chunk SHA-256 does not match expected hash")
            }
        }
    }
}

impl std::error::Error for AeadError {}

fn chacha_seal(
    key: &[u8; 32],
    nonce: &[u8; 12],
    aad: &[u8],
    plaintext: &[u8],
) -> Result<Vec<u8>, AeadError> {
    let cipher = ChaCha20Poly1305::new(key.into());
    cipher
        .encrypt(
            Nonce::from_slice(nonce),
            Payload {
                msg: plaintext,
                aad,
            },
        )
        .map_err(|_| AeadError::EncryptionFailed)
}

fn chacha_open(
    key: &[u8; 32],
    nonce: &[u8; 12],
    aad: &[u8],
    ciphertext: &[u8],
) -> Result<Vec<u8>, AeadError> {
    if ciphertext.len() < 16 {
        return Err(AeadError::DecryptionFailed);
    }
    let cipher = ChaCha20Poly1305::new(key.into());
    cipher
        .decrypt(
            Nonce::from_slice(nonce),
            Payload {
                msg: ciphertext,
                aad,
            },
        )
        .map_err(|_| AeadError::DecryptionFailed)
}

// ============================================================================
// 1. WS Bidirectional Stream AEAD (§2.5.1)
// ============================================================================

/// Direction byte for L1 WebSocket stream AEAD.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum WsDirection {
    InitiatorToResponder = 0x01,
    ResponderToInitiator = 0x02,
}

/// Exact 12-byte WS frame nonce:
/// - Byte 0: `direction_u8` (`0x01` or `0x02`)
/// - Bytes 1..4: low 24 bits of `channel_generation` in big-endian
/// - Bytes 4..12: `frame_seq.to_be_bytes()`
pub fn ws_frame_nonce(direction: WsDirection, channel_generation: u64, frame_seq: u64) -> [u8; 12] {
    let mut nonce = [0u8; 12];
    nonce[0] = direction as u8;
    nonce[1] = ((channel_generation >> 16) & 0xFF) as u8;
    nonce[2] = ((channel_generation >> 8) & 0xFF) as u8;
    nonce[3] = (channel_generation & 0xFF) as u8;
    nonce[4..12].copy_from_slice(&frame_seq.to_be_bytes());
    nonce
}

/// Exact WS frame AAD:
/// `Canonical("np-l1-ws-aad-v4", 1:group_id, 2:session_id, 3:u64_be(channel_gen), 4:u8(direction), 5:u64_be(frame_seq), 6:u8(frame_type))`.
pub fn ws_frame_aad(
    group_id: &str,
    session_id: &[u8; 16],
    channel_generation: u64,
    direction: WsDirection,
    frame_seq: u64,
    frame_type: u8,
) -> Vec<u8> {
    let mut w = CanonicalWriter::new(WS_AAD_DOMAIN);
    w.write_str(1, group_id).expect("canonical field 1");
    w.write_bytes(2, session_id).expect("canonical field 2");
    w.write_u64_be(3, channel_generation)
        .expect("canonical field 3");
    w.write_u8(4, direction as u8).expect("canonical field 4");
    w.write_u64_be(5, frame_seq).expect("canonical field 5");
    w.write_u8(6, frame_type).expect("canonical field 6");
    w.finish()
}

/// Seal a single L1 WebSocket frame. Enforces `1 <= frame_seq < 2^32`.
#[allow(clippy::too_many_arguments)]
pub fn seal_ws_frame(
    key: &[u8; 32],
    group_id: &str,
    session_id: &[u8; 16],
    channel_generation: u64,
    direction: WsDirection,
    frame_seq: u64,
    frame_type: u8,
    plaintext: &[u8],
) -> Result<Vec<u8>, AeadError> {
    if frame_seq == 0 {
        return Err(AeadError::InvalidSeq);
    }
    if frame_seq >= MAX_WS_FRAME_SEQ {
        return Err(AeadError::RekeyRequired);
    }
    let nonce = ws_frame_nonce(direction, channel_generation, frame_seq);
    let aad = ws_frame_aad(
        group_id,
        session_id,
        channel_generation,
        direction,
        frame_seq,
        frame_type,
    );
    chacha_seal(key, &nonce, &aad, plaintext)
}

/// Open a single L1 WebSocket frame. Enforces `1 <= frame_seq < 2^32`.
#[allow(clippy::too_many_arguments)]
pub fn open_ws_frame(
    key: &[u8; 32],
    group_id: &str,
    session_id: &[u8; 16],
    channel_generation: u64,
    direction: WsDirection,
    frame_seq: u64,
    frame_type: u8,
    ciphertext: &[u8],
) -> Result<Vec<u8>, AeadError> {
    if frame_seq == 0 {
        return Err(AeadError::InvalidSeq);
    }
    if frame_seq >= MAX_WS_FRAME_SEQ {
        return Err(AeadError::RekeyRequired);
    }
    let nonce = ws_frame_nonce(direction, channel_generation, frame_seq);
    let aad = ws_frame_aad(
        group_id,
        session_id,
        channel_generation,
        direction,
        frame_seq,
        frame_type,
    );
    chacha_open(key, &nonce, &aad, ciphertext)
}

/// Stateful bidirectional L1 WebSocket stream cipher enforcing strictly monotonic `frame_seq`
/// starting at 1, rejecting `0`, replays, out-of-order frames, and `>= 2^32`.
#[derive(Zeroize, ZeroizeOnDrop)]
pub struct WsStreamCipher {
    tx_key: [u8; 32],
    rx_key: [u8; 32],
    #[zeroize(skip)]
    tx_dir: WsDirection,
    #[zeroize(skip)]
    rx_dir: WsDirection,
    #[zeroize(skip)]
    group_id: String,
    #[zeroize(skip)]
    session_id: [u8; 16],
    #[zeroize(skip)]
    channel_generation: u64,
    #[zeroize(skip)]
    next_tx_seq: u64,
    #[zeroize(skip)]
    last_rx_seq: u64,
}

impl std::fmt::Debug for WsStreamCipher {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("WsStreamCipher")
            .field("tx_dir", &self.tx_dir)
            .field("rx_dir", &self.rx_dir)
            .field("channel_generation", &self.channel_generation)
            .field("next_tx_seq", &self.next_tx_seq)
            .field("last_rx_seq", &self.last_rx_seq)
            .finish_non_exhaustive()
    }
}

impl WsStreamCipher {
    pub fn from_session_keys(keys: &L1SessionKeys, is_initiator: bool) -> Self {
        if is_initiator {
            Self::new_initiator(
                keys.ws_key_i2r,
                keys.ws_key_r2i,
                keys.group_id.clone(),
                keys.session_id,
                keys.channel_generation,
            )
        } else {
            Self::new_responder(
                keys.ws_key_i2r,
                keys.ws_key_r2i,
                keys.group_id.clone(),
                keys.session_id,
                keys.channel_generation,
            )
        }
    }

    pub fn new_initiator(
        ws_key_i2r: [u8; 32],
        ws_key_r2i: [u8; 32],
        group_id: impl Into<String>,
        session_id: [u8; 16],
        channel_generation: u64,
    ) -> Self {
        Self {
            tx_key: ws_key_i2r,
            rx_key: ws_key_r2i,
            tx_dir: WsDirection::InitiatorToResponder,
            rx_dir: WsDirection::ResponderToInitiator,
            group_id: group_id.into(),
            session_id,
            channel_generation,
            next_tx_seq: 1,
            last_rx_seq: 0,
        }
    }

    pub fn new_responder(
        ws_key_i2r: [u8; 32],
        ws_key_r2i: [u8; 32],
        group_id: impl Into<String>,
        session_id: [u8; 16],
        channel_generation: u64,
    ) -> Self {
        Self {
            tx_key: ws_key_r2i,
            rx_key: ws_key_i2r,
            tx_dir: WsDirection::ResponderToInitiator,
            rx_dir: WsDirection::InitiatorToResponder,
            group_id: group_id.into(),
            session_id,
            channel_generation,
            next_tx_seq: 1,
            last_rx_seq: 0,
        }
    }

    pub fn next_tx_seq(&self) -> u64 {
        self.next_tx_seq
    }

    pub fn last_rx_seq(&self) -> u64 {
        self.last_rx_seq
    }

    /// Seal the next outgoing WS frame, returning `(assigned_frame_seq, ciphertext)`.
    pub fn seal_next(&mut self, frame_type: u8, plaintext: &[u8]) -> Result<(u64, Vec<u8>), AeadError> {
        let seq = self.next_tx_seq;
        if seq >= MAX_WS_FRAME_SEQ {
            return Err(AeadError::RekeyRequired);
        }
        let ct = seal_ws_frame(
            &self.tx_key,
            &self.group_id,
            &self.session_id,
            self.channel_generation,
            self.tx_dir,
            seq,
            frame_type,
            plaintext,
        )?;
        self.next_tx_seq = seq + 1;
        Ok((seq, ct))
    }

    /// Open an incoming WS frame. Enforces strictly monotonic `frame_seq > last_rx_seq`
    /// and updates `last_rx_seq` ONLY after AEAD authentication succeeds.
    pub fn open_incoming(
        &mut self,
        frame_seq: u64,
        frame_type: u8,
        ciphertext: &[u8],
    ) -> Result<Vec<u8>, AeadError> {
        if frame_seq == 0 {
            return Err(AeadError::InvalidSeq);
        }
        if frame_seq >= MAX_WS_FRAME_SEQ {
            return Err(AeadError::RekeyRequired);
        }
        if frame_seq <= self.last_rx_seq {
            return Err(AeadError::ReplayDuplicate);
        }
        let pt = open_ws_frame(
            &self.rx_key,
            &self.group_id,
            &self.session_id,
            self.channel_generation,
            self.rx_dir,
            frame_seq,
            frame_type,
            ciphertext,
        )?;
        self.last_rx_seq = frame_seq;
        Ok(pt)
    }
}

// ============================================================================
// 2. Stateless HTTP Per-Request AEAD, 256-bit Replay Window & Response Binding
// ============================================================================

/// Derive per-request/response HTTP AEAD key:
/// `HKDF-SHA256(salt = req_salt, ikm = http_master_key, info = b"np-l1-http-req" || [direction_u8] || u64_be(req_seq), L = 32)`.
pub fn derive_http_req_key(
    http_master_key: &[u8; 32],
    req_salt: &[u8; 16],
    direction_u8: u8,
    req_seq: u64,
) -> Zeroizing<[u8; 32]> {
    let hk = Hkdf::<Sha256>::new(Some(req_salt.as_slice()), http_master_key);
    let dir = [direction_u8];
    let seq_be = req_seq.to_be_bytes();
    let mut out = Zeroizing::new([0u8; 32]);
    hk.expand_multi_info(&[HTTP_REQ_KEY_INFO, &dir, &seq_be], &mut *out)
        .expect("32-byte HKDF output");
    out
}

/// Exact 12-byte HTTP block nonce:
/// `[direction_u8, 0, 0, 0, block_index_be[0..4], chunk_index_be[0..4]]`.
pub fn http_block_nonce(direction_u8: u8, block_index: u32, chunk_index: u32) -> [u8; 12] {
    let mut nonce = [0u8; 12];
    nonce[0] = direction_u8;
    nonce[4..8].copy_from_slice(&block_index.to_be_bytes());
    nonce[8..12].copy_from_slice(&chunk_index.to_be_bytes());
    nonce
}

/// Exact HTTP block AAD:
/// `Canonical("np-l1-http-aad-v4", 1:group_id, 2:session_id, 3:u64_be(channel_gen), 4:u8(direction_u8), 5:u64_be(req_seq), 6:method, 7:path, 8:u32_be(block_index), 9:u32_be(chunk_index), 10:u8(is_final_block))`.
#[allow(clippy::too_many_arguments)]
pub fn http_block_aad(
    group_id: &str,
    session_id: &[u8; 16],
    channel_gen: u64,
    direction_u8: u8,
    req_seq: u64,
    method: &str,
    path: &str,
    block_index: u32,
    chunk_index: u32,
    is_final_block: u8,
) -> Vec<u8> {
    let mut w = CanonicalWriter::new(HTTP_AAD_DOMAIN);
    w.write_str(1, group_id).expect("canonical field 1");
    w.write_bytes(2, session_id).expect("canonical field 2");
    w.write_u64_be(3, channel_gen).expect("canonical field 3");
    w.write_u8(4, direction_u8).expect("canonical field 4");
    w.write_u64_be(5, req_seq).expect("canonical field 5");
    w.write_str(6, method).expect("canonical field 6");
    w.write_str(7, path).expect("canonical field 7");
    w.write_u32_be(8, block_index).expect("canonical field 8");
    w.write_u32_be(9, chunk_index).expect("canonical field 9");
    w.write_u8(10, is_final_block).expect("canonical field 10");
    w.finish()
}

/// Compute `X-NP-Req-Mac`:
/// `HMAC-SHA256(http_mac_key, Canonical("np-l1-http-req-mac-v4", 1:method, 2:path, 3:query, 4:session_id, 5:u64_be(channel_gen), 6:u64_be(req_seq), 7:req_salt, 8:header_sha256))`.
#[allow(clippy::too_many_arguments)]
pub fn compute_http_req_mac(
    http_mac_key: &[u8; 32],
    method: &str,
    path: &str,
    query: &str,
    session_id: &[u8; 16],
    channel_gen: u64,
    req_seq: u64,
    req_salt: &[u8; 16],
    header_sha256: &[u8; 32],
) -> [u8; 32] {
    let mut w = CanonicalWriter::new(HTTP_REQ_MAC_DOMAIN);
    w.write_str(1, method).expect("canonical field 1");
    w.write_str(2, path).expect("canonical field 2");
    w.write_str(3, query).expect("canonical field 3");
    w.write_bytes(4, session_id).expect("canonical field 4");
    w.write_u64_be(5, channel_gen).expect("canonical field 5");
    w.write_u64_be(6, req_seq).expect("canonical field 6");
    w.write_bytes(7, req_salt).expect("canonical field 7");
    w.write_bytes(8, header_sha256).expect("canonical field 8");
    let canonical = w.finish();

    let mut mac = <HmacSha256 as Mac>::new_from_slice(http_mac_key)
        .expect("HMAC-SHA256 accepts 32-byte key");
    mac.update(&canonical);
    mac.finalize().into_bytes().into()
}

/// Constant-time verification of `X-NP-Req-Mac`.
#[allow(clippy::too_many_arguments)]
pub fn verify_http_req_mac(
    http_mac_key: &[u8; 32],
    method: &str,
    path: &str,
    query: &str,
    session_id: &[u8; 16],
    channel_gen: u64,
    req_seq: u64,
    req_salt: &[u8; 16],
    header_sha256: &[u8; 32],
    expected_mac: &[u8; 32],
) -> Result<(), AeadError> {
    let actual = compute_http_req_mac(
        http_mac_key,
        method,
        path,
        query,
        session_id,
        channel_gen,
        req_seq,
        req_salt,
        header_sha256,
    );
    if bool::from(actual.ct_eq(expected_mac)) {
        Ok(())
    } else {
        Err(AeadError::MacMismatch)
    }
}

/// Compute `X-NP-Resp-Mac`:
/// `HMAC-SHA256(http_mac_key, Canonical("np-l1-http-resp-mac-v4", 1:u16_be(http_status), 2:session_id, 3:u64_be(channel_gen), 4:u64_be(req_seq), 5:req_salt, 6:resp_header_sha256))`.
pub fn compute_http_resp_mac(
    http_mac_key: &[u8; 32],
    http_status: u16,
    session_id: &[u8; 16],
    channel_gen: u64,
    req_seq: u64,
    req_salt: &[u8; 16],
    resp_header_sha256: &[u8; 32],
) -> [u8; 32] {
    let mut w = CanonicalWriter::new(HTTP_RESP_MAC_DOMAIN);
    w.write_u16_be(1, http_status).expect("canonical field 1");
    w.write_bytes(2, session_id).expect("canonical field 2");
    w.write_u64_be(3, channel_gen).expect("canonical field 3");
    w.write_u64_be(4, req_seq).expect("canonical field 4");
    w.write_bytes(5, req_salt).expect("canonical field 5");
    w.write_bytes(6, resp_header_sha256)
        .expect("canonical field 6");
    let canonical = w.finish();

    let mut mac = <HmacSha256 as Mac>::new_from_slice(http_mac_key)
        .expect("HMAC-SHA256 accepts 32-byte key");
    mac.update(&canonical);
    mac.finalize().into_bytes().into()
}

/// Constant-time verification of `X-NP-Resp-Mac`.
#[allow(clippy::too_many_arguments)]
pub fn verify_http_resp_mac(
    http_mac_key: &[u8; 32],
    http_status: u16,
    session_id: &[u8; 16],
    channel_gen: u64,
    req_seq: u64,
    req_salt: &[u8; 16],
    resp_header_sha256: &[u8; 32],
    expected_mac: &[u8; 32],
) -> Result<(), AeadError> {
    let actual = compute_http_resp_mac(
        http_mac_key,
        http_status,
        session_id,
        channel_gen,
        req_seq,
        req_salt,
        resp_header_sha256,
    );
    if bool::from(actual.ct_eq(expected_mac)) {
        Ok(())
    } else {
        Err(AeadError::MacMismatch)
    }
}

/// RFC 6479 256-bit sliding anti-replay window for stateless L1 HTTP requests.
///
/// Call `check(req_seq)` before decryption/MAC, and `commit(req_seq)` ONLY AFTER
/// MAC + AEAD authentication succeed.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct HttpReplayWindow {
    highest: u64,
    bitmap: [u64; 4],
}

impl HttpReplayWindow {
    pub const WINDOW_SIZE: u64 = 256;

    pub fn new() -> Self {
        Self::default()
    }

    pub fn highest(&self) -> u64 {
        self.highest
    }

    /// Read-only replay check without mutating window state.
    pub fn check(&self, req_seq: u64) -> Result<(), AeadError> {
        if req_seq == 0 {
            return Err(AeadError::InvalidSeq);
        }
        if self.highest == 0 || req_seq > self.highest {
            return Ok(());
        }
        if self.highest > Self::WINDOW_SIZE && req_seq <= self.highest - Self::WINDOW_SIZE {
            return Err(AeadError::ReplayExpired);
        }
        let delta = self.highest - req_seq;
        let word = (delta / 64) as usize;
        let bit = (delta % 64) as u32;
        if (self.bitmap[word] & (1u64 << bit)) != 0 {
            return Err(AeadError::ReplayDuplicate);
        }
        Ok(())
    }

    /// Atomically mark `req_seq` as seen. Must be invoked ONLY after MAC + AEAD verification.
    pub fn commit(&mut self, req_seq: u64) -> Result<(), AeadError> {
        self.check(req_seq)?;
        if self.highest == 0 {
            self.highest = req_seq;
            self.bitmap = [1u64, 0, 0, 0];
            return Ok(());
        }
        if req_seq > self.highest {
            let shift = req_seq - self.highest;
            if shift >= Self::WINDOW_SIZE {
                self.bitmap = [1u64, 0, 0, 0];
            } else {
                let word_shift = (shift / 64) as usize;
                let bit_shift = (shift % 64) as u32;
                let mut next = [0u64; 4];
                for (dst, slot) in next.iter_mut().enumerate() {
                    if dst >= word_shift {
                        let src = dst - word_shift;
                        *slot |= self.bitmap[src] << bit_shift;
                        if bit_shift > 0 && src > 0 {
                            *slot |= self.bitmap[src - 1] >> (64 - bit_shift);
                        }
                    }
                }
                next[0] |= 1u64;
                self.bitmap = next;
            }
            self.highest = req_seq;
        } else {
            let delta = self.highest - req_seq;
            let word = (delta / 64) as usize;
            let bit = (delta % 64) as u32;
            self.bitmap[word] |= 1u64 << bit;
        }
        Ok(())
    }
}

/// Shared context for sealing/opening L1 HTTP streaming body blocks.
#[derive(Debug, Clone, Copy)]
pub struct HttpBlockContext<'a> {
    pub group_id: &'a str,
    pub session_id: &'a [u8; 16],
    pub channel_gen: u64,
    pub direction_u8: u8,
    pub req_seq: u64,
    pub method: &'a str,
    pub path: &'a str,
    pub chunk_index: u32,
}

/// Seal HTTP streaming body blocks into `[u32_be ct_len][u8 is_final_block (0x00|0x01)][ct_bytes]`.
///
/// An empty slice `&[]` emits one authenticated empty final block (`is_final_block = 0x01`)
/// so empty bodies remain tamper- and truncation-resistant.
pub fn seal_http_stream_blocks(
    key: &[u8; 32],
    ctx: &HttpBlockContext<'_>,
    blocks: &[&[u8]],
) -> Result<Vec<u8>, AeadError> {
    let empty_block: [&[u8]; 1] = [&[]];
    let effective_blocks: &[&[u8]] = if blocks.is_empty() {
        &empty_block
    } else {
        blocks
    };

    let mut out = Vec::new();
    let total = effective_blocks.len();
    for (idx, pt) in effective_blocks.iter().enumerate() {
        if pt.len() > MAX_HTTP_STREAM_BLOCK_PLAINTEXT {
            return Err(AeadError::BlockTooLarge);
        }
        let block_index = u32::try_from(idx).map_err(|_| AeadError::InvalidFrame)?;
        let is_final: u8 = if idx + 1 == total { 0x01 } else { 0x00 };
        let nonce = http_block_nonce(ctx.direction_u8, block_index, ctx.chunk_index);
        let aad = http_block_aad(
            ctx.group_id,
            ctx.session_id,
            ctx.channel_gen,
            ctx.direction_u8,
            ctx.req_seq,
            ctx.method,
            ctx.path,
            block_index,
            ctx.chunk_index,
            is_final,
        );
        let ct = chacha_seal(key, &nonce, &aad, pt)?;
        let ct_len = u32::try_from(ct.len()).map_err(|_| AeadError::InvalidFrame)?;
        out.extend_from_slice(&ct_len.to_be_bytes());
        out.push(is_final);
        out.extend_from_slice(&ct);
    }
    Ok(out)
}

/// Open HTTP streaming body blocks framed as `[u32_be ct_len][u8 is_final_block][ct_bytes]`.
///
/// Enforces `16 <= ct_len <= MAX_HTTP_STREAM_BLOCK_CIPHERTEXT` before slicing or allocating,
/// sequential `block_index = 0, 1, ...`, unique `is_final_block == 0x01`, valid flag byte
/// (`0x00` or `0x01`), and exact EOF immediately after the final block. Any premature EOF, missing
/// final flag, invalid flag byte, or trailing byte returns `AeadError::TruncatedResponse`.
pub fn open_http_stream_blocks(
    key: &[u8; 32],
    ctx: &HttpBlockContext<'_>,
    framed_body: &[u8],
) -> Result<Vec<u8>, AeadError> {
    if framed_body.is_empty() {
        return Err(AeadError::TruncatedResponse);
    }

    let mut out = Vec::new();
    let mut pos = 0usize;
    let mut block_index = 0u32;

    while pos < framed_body.len() {
        if framed_body.len() - pos < 5 {
            return Err(AeadError::TruncatedResponse);
        }
        let ct_len = u32::from_be_bytes([
            framed_body[pos],
            framed_body[pos + 1],
            framed_body[pos + 2],
            framed_body[pos + 3],
        ]) as usize;
        let is_final = framed_body[pos + 4];
        if is_final != 0x00 && is_final != 0x01 {
            return Err(AeadError::TruncatedResponse);
        }
        if ct_len < 16 {
            return Err(AeadError::InvalidFrame);
        }
        if ct_len > MAX_HTTP_STREAM_BLOCK_CIPHERTEXT {
            return Err(AeadError::BlockTooLarge);
        }
        pos += 5;

        if framed_body.len() - pos < ct_len {
            return Err(AeadError::TruncatedResponse);
        }
        let ct = &framed_body[pos..pos + ct_len];
        pos += ct_len;

        let nonce = http_block_nonce(ctx.direction_u8, block_index, ctx.chunk_index);
        let aad = http_block_aad(
            ctx.group_id,
            ctx.session_id,
            ctx.channel_gen,
            ctx.direction_u8,
            ctx.req_seq,
            ctx.method,
            ctx.path,
            block_index,
            ctx.chunk_index,
            is_final,
        );
        let pt = chacha_open(key, &nonce, &aad, ct)?;
        out.extend_from_slice(&pt);

        if is_final == 0x01 {
            if pos != framed_body.len() {
                return Err(AeadError::TruncatedResponse);
            }
            return Ok(out);
        }

        block_index = block_index
            .checked_add(1)
            .ok_or(AeadError::InvalidFrame)?;
    }

    // Reached EOF without encountering `is_final_block == 0x01`.
    Err(AeadError::TruncatedResponse)
}

/// Client-side metadata from the outgoing L1 HTTP request used to verify response binding.
#[derive(Debug, Clone)]
pub struct HttpRequestMeta<'a> {
    pub group_id: &'a str,
    pub session_id: [u8; 16],
    pub channel_gen: u64,
    pub req_seq: u64,
    pub req_salt: [u8; 16],
    pub method: &'a str,
    pub path: &'a str,
    pub chunk_index: u32,
}

/// Server-returned L1 HTTP response headers + framed body envelope.
#[derive(Debug, Clone)]
pub struct HttpResponseEnvelope<'a> {
    pub http_status: u16,
    pub session_id: [u8; 16],
    pub channel_gen: u64,
    pub req_seq: u64,
    pub req_salt: [u8; 16],
    pub resp_header_sha256: [u8; 32],
    pub resp_mac: [u8; 32],
    pub framed_body: &'a [u8],
}

/// Client-side strict L1 HTTP response verification and decryption (RFC-004 §2.5.1, R2-AG-01):
///
/// 1. Verifies echo headers (`session_id`, `channel_gen`, `req_seq`, `req_salt`) match `sent`.
/// 2. Verifies `X-NP-Resp-Mac` in constant time.
/// 3. Derives `resp_key` with `direction_u8 = 0x12` (`HTTP_DIR_RESPONSE`).
/// 4. Decrypts sequential blocks `0, 1, ...` verifying `http_block_aad`.
/// 5. Enforces unique `is_final_block == 0x01` and exact EOF (`L1_TRUNCATED_RESPONSE`).
pub fn verify_and_open_http_response(
    http_master_key: &[u8; 32],
    http_mac_key: &[u8; 32],
    sent: &HttpRequestMeta<'_>,
    resp: &HttpResponseEnvelope<'_>,
) -> Result<Vec<u8>, AeadError> {
    let echo_match = bool::from(resp.session_id.ct_eq(&sent.session_id))
        && resp.channel_gen == sent.channel_gen
        && resp.req_seq == sent.req_seq
        && bool::from(resp.req_salt.ct_eq(&sent.req_salt));
    if !echo_match {
        return Err(AeadError::ResponseBindingMismatch);
    }

    verify_http_resp_mac(
        http_mac_key,
        resp.http_status,
        &resp.session_id,
        resp.channel_gen,
        resp.req_seq,
        &resp.req_salt,
        &resp.resp_header_sha256,
        &resp.resp_mac,
    )?;

    let resp_key = derive_http_req_key(
        http_master_key,
        &sent.req_salt,
        HTTP_DIR_RESPONSE,
        sent.req_seq,
    );

    let ctx = HttpBlockContext {
        group_id: sent.group_id,
        session_id: &sent.session_id,
        channel_gen: sent.channel_gen,
        direction_u8: HTTP_DIR_RESPONSE,
        req_seq: sent.req_seq,
        method: sent.method,
        path: sent.path,
        chunk_index: sent.chunk_index,
    };

    open_http_stream_blocks(&resp_key, &ctx, resp.framed_body)
}

// ============================================================================
// 3. `wrappedGskByDevice` Acyclic AAD Envelope (§2.3.2)
// ============================================================================

/// Per-recipient wrapped GSK entry stored inside `RotateGroupKey` / roster events.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WrappedGskEntry {
    pub ephemeral_kx_pub: [u8; 32],
    pub ciphertext: Vec<u8>,
}

/// Acyclic AAD for `wrappedGskByDevice` (RFC-004 §2.3.2):
/// `Canonical("nemessixpaste-v4-gsk-aad-v1", 1:group_id, 2:u64_be(new_key_epoch), 3:u64_be(height), 4:sorted(parent_event_ids), 5:recipient_device_id, 6:actor_device_id)`.
pub fn gsk_wrap_aad(
    group_id: &str,
    new_key_epoch: u64,
    height: u64,
    parent_event_ids: &[String],
    recipient_device_id: &str,
    actor_device_id: &str,
) -> Vec<u8> {
    let mut w = CanonicalWriter::new(GSK_AAD_DOMAIN);
    w.write_str(1, group_id).expect("canonical field 1");
    w.write_u64_be(2, new_key_epoch).expect("canonical field 2");
    w.write_u64_be(3, height).expect("canonical field 3");
    w.write_sorted_str_list(4, parent_event_ids)
        .expect("canonical field 4");
    w.write_str(5, recipient_device_id)
        .expect("canonical field 5");
    w.write_str(6, actor_device_id).expect("canonical field 6");
    w.finish()
}

fn derive_gsk_wrap_material(
    dh: &[u8; 32],
    ek_pub: &[u8; 32],
    recipient_kx_pub: &[u8; 32],
    group_id: &str,
    new_key_epoch: u64,
) -> Zeroizing<[u8; 44]> {
    let mut salt = [0u8; 64];
    salt[..32].copy_from_slice(ek_pub);
    salt[32..].copy_from_slice(recipient_kx_pub);

    let hk = Hkdf::<Sha256>::new(Some(&salt), dh);
    let epoch_be = new_key_epoch.to_be_bytes();
    let mut okm44 = Zeroizing::new([0u8; 44]);
    hk.expand_multi_info(&[GSK_WRAP_INFO, group_id.as_bytes(), &epoch_be], &mut *okm44)
        .expect("44-byte HKDF output");
    okm44
}

/// Deterministically wrap a 32-byte GSK for `recipient_device_id` using an explicit ephemeral
/// X25519 secret key (RFC-004 §2.3.2).
#[allow(clippy::too_many_arguments)]
pub fn wrap_gsk_for_recipient_with_ephemeral(
    group_id: &str,
    new_key_epoch: u64,
    height: u64,
    parent_event_ids: &[String],
    recipient_device_id: &str,
    recipient_kx_pub: &[u8; 32],
    actor_device_id: &str,
    gsk: &[u8; 32],
    ek_secret: &[u8; 32],
) -> Result<WrappedGskEntry, AeadError> {
    let ek_pub = x25519_public_from_secret(ek_secret);
    let dh = x25519_dh(ek_secret, recipient_kx_pub).map_err(|_| AeadError::LowOrderDhPoint)?;
    let okm44 = derive_gsk_wrap_material(&dh, &ek_pub, recipient_kx_pub, group_id, new_key_epoch);
    let wrap_key: &[u8; 32] = okm44[..32].try_into().expect("32 bytes");
    let wrap_nonce: &[u8; 12] = okm44[32..44].try_into().expect("12 bytes");
    let aad = gsk_wrap_aad(
        group_id,
        new_key_epoch,
        height,
        parent_event_ids,
        recipient_device_id,
        actor_device_id,
    );
    let ciphertext = chacha_seal(wrap_key, wrap_nonce, &aad, gsk)?;
    Ok(WrappedGskEntry {
        ephemeral_kx_pub: ek_pub,
        ciphertext,
    })
}

/// Wrap a 32-byte GSK for `recipient_device_id` using a fresh OS-random X25519 ephemeral key.
#[allow(clippy::too_many_arguments)]
pub fn wrap_gsk_for_recipient(
    group_id: &str,
    new_key_epoch: u64,
    height: u64,
    parent_event_ids: &[String],
    recipient_device_id: &str,
    recipient_kx_pub: &[u8; 32],
    actor_device_id: &str,
    gsk: &[u8; 32],
) -> Result<WrappedGskEntry, AeadError> {
    let mut ek_secret = Zeroizing::new([0u8; 32]);
    OsRng.fill_bytes(&mut *ek_secret);
    wrap_gsk_for_recipient_with_ephemeral(
        group_id,
        new_key_epoch,
        height,
        parent_event_ids,
        recipient_device_id,
        recipient_kx_pub,
        actor_device_id,
        gsk,
        &ek_secret,
    )
}

/// Unwrap a 32-byte GSK from a `WrappedGskEntry` verifying the acyclic AAD envelope.
#[allow(clippy::too_many_arguments)]
pub fn unwrap_gsk_for_recipient(
    group_id: &str,
    new_key_epoch: u64,
    height: u64,
    parent_event_ids: &[String],
    recipient_device_id: &str,
    recipient_kx_secret: &[u8; 32],
    actor_device_id: &str,
    entry: &WrappedGskEntry,
) -> Result<Zeroizing<[u8; 32]>, AeadError> {
    let recipient_kx_pub = x25519_public_from_secret(recipient_kx_secret);
    let dh = x25519_dh(recipient_kx_secret, &entry.ephemeral_kx_pub)
        .map_err(|_| AeadError::LowOrderDhPoint)?;
    let okm44 = derive_gsk_wrap_material(
        &dh,
        &entry.ephemeral_kx_pub,
        &recipient_kx_pub,
        group_id,
        new_key_epoch,
    );
    let wrap_key: &[u8; 32] = okm44[..32].try_into().expect("32 bytes");
    let wrap_nonce: &[u8; 12] = okm44[32..44].try_into().expect("12 bytes");
    let aad = gsk_wrap_aad(
        group_id,
        new_key_epoch,
        height,
        parent_event_ids,
        recipient_device_id,
        actor_device_id,
    );
    let mut pt = chacha_open(wrap_key, wrap_nonce, &aad, &entry.ciphertext)?;
    if pt.len() != 32 {
        pt.zeroize();
        return Err(AeadError::InvalidKeyLength);
    }
    let mut gsk = Zeroizing::new([0u8; 32]);
    gsk.copy_from_slice(&pt);
    pt.zeroize();
    Ok(gsk)
}

// ============================================================================
// 4. L2 CEK, ContentManifest Chunk AEAD, GMK & GskGraceCache (§2.5.2)
// ============================================================================

/// Wrapped L2 Content Encryption Key (`CEK`) with its 12-byte nonce and 48-byte ciphertext.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct WrappedCek {
    pub nonce: [u8; 12],
    pub ciphertext: Vec<u8>,
}

/// Exact AAD for L2 CEK wrapping (`R2-AG-02`: binds `key_event_id` to prevent same-epoch confusion):
/// `Canonical("np-l2-cek-v4", 1:group_id, 2:u64_be(key_epoch), 3:key_event_id, 4:origin_device_id, 5:event_id)`.
pub fn cek_wrap_aad(
    group_id: &str,
    key_epoch: u64,
    key_event_id: &str,
    origin_device_id: &str,
    event_id: &str,
) -> Vec<u8> {
    let mut w = CanonicalWriter::new(L2_CEK_AAD_DOMAIN);
    w.write_str(1, group_id).expect("canonical field 1");
    w.write_u64_be(2, key_epoch).expect("canonical field 2");
    w.write_str(3, key_event_id).expect("canonical field 3");
    w.write_str(4, origin_device_id).expect("canonical field 4");
    w.write_str(5, event_id).expect("canonical field 5");
    w.finish()
}

/// Wrap a 32-byte L2 CEK under `gsk` using an explicit 12-byte nonce.
#[allow(clippy::too_many_arguments)]
pub fn wrap_cek_with_nonce(
    gsk: &[u8; 32],
    cek: &[u8; 32],
    nonce: &[u8; 12],
    group_id: &str,
    key_epoch: u64,
    key_event_id: &str,
    origin_device_id: &str,
    event_id: &str,
) -> Result<WrappedCek, AeadError> {
    let aad = cek_wrap_aad(group_id, key_epoch, key_event_id, origin_device_id, event_id);
    let ciphertext = chacha_seal(gsk, nonce, &aad, cek)?;
    Ok(WrappedCek {
        nonce: *nonce,
        ciphertext,
    })
}

/// Wrap a 32-byte L2 CEK under `gsk` with a fresh random 12-byte nonce.
pub fn wrap_cek(
    gsk: &[u8; 32],
    cek: &[u8; 32],
    group_id: &str,
    key_epoch: u64,
    key_event_id: &str,
    origin_device_id: &str,
    event_id: &str,
) -> Result<WrappedCek, AeadError> {
    let mut nonce = [0u8; 12];
    OsRng.fill_bytes(&mut nonce);
    wrap_cek_with_nonce(
        gsk,
        cek,
        &nonce,
        group_id,
        key_epoch,
        key_event_id,
        origin_device_id,
        event_id,
    )
}

/// Unwrap a 32-byte L2 CEK under `gsk`.
pub fn unwrap_cek(
    gsk: &[u8; 32],
    wrapped: &WrappedCek,
    group_id: &str,
    key_epoch: u64,
    key_event_id: &str,
    origin_device_id: &str,
    event_id: &str,
) -> Result<Zeroizing<[u8; 32]>, AeadError> {
    let aad = cek_wrap_aad(group_id, key_epoch, key_event_id, origin_device_id, event_id);
    let mut pt = chacha_open(gsk, &wrapped.nonce, &aad, &wrapped.ciphertext)?;
    if pt.len() != 32 {
        pt.zeroize();
        return Err(AeadError::InvalidKeyLength);
    }
    let mut cek = Zeroizing::new([0u8; 32]);
    cek.copy_from_slice(&pt);
    pt.zeroize();
    Ok(cek)
}

/// Derive per-chunk L2 encryption key:
/// `HKDF-SHA256(salt = event_id_16b, ikm = cek, info = b"np-l2-chunk-v4" || u32_be(file_idx) || u32_be(chunk_idx), L = 32)`.
pub fn derive_chunk_key(
    event_id_16b: &[u8; 16],
    cek: &[u8; 32],
    file_idx: u32,
    chunk_idx: u32,
) -> Zeroizing<[u8; 32]> {
    let hk = Hkdf::<Sha256>::new(Some(event_id_16b.as_slice()), cek);
    let file_be = file_idx.to_be_bytes();
    let chunk_be = chunk_idx.to_be_bytes();
    let mut out = Zeroizing::new([0u8; 32]);
    hk.expand_multi_info(&[L2_CHUNK_KEY_INFO, &file_be, &chunk_be], &mut *out)
        .expect("32-byte HKDF output");
    out
}

/// Exact 12-byte manifest chunk nonce: `u32_be(file_idx) || u32_be(chunk_idx) || [0,0,0,0]`.
pub fn manifest_chunk_nonce(file_idx: u32, chunk_idx: u32) -> [u8; 12] {
    let mut nonce = [0u8; 12];
    nonce[0..4].copy_from_slice(&file_idx.to_be_bytes());
    nonce[4..8].copy_from_slice(&chunk_idx.to_be_bytes());
    nonce
}

/// Exact manifest chunk AAD:
/// `Canonical("np-l2-chunk-aad-v4", 1:group_id, 2:event_id, 3:u32_be(file_idx), 4:u32_be(chunk_idx), 5:expected_chunk_sha256)`.
pub fn manifest_chunk_aad(
    group_id: &str,
    event_id: &str,
    file_idx: u32,
    chunk_idx: u32,
    expected_chunk_sha256: &[u8; 32],
) -> Vec<u8> {
    let mut w = CanonicalWriter::new(L2_CHUNK_AAD_DOMAIN);
    w.write_str(1, group_id).expect("canonical field 1");
    w.write_str(2, event_id).expect("canonical field 2");
    w.write_u32_be(3, file_idx).expect("canonical field 3");
    w.write_u32_be(4, chunk_idx).expect("canonical field 4");
    w.write_bytes(5, expected_chunk_sha256)
        .expect("canonical field 5");
    w.finish()
}

/// Seal a `ContentManifest` chunk, computing `chunk_sha256 = SHA-256(plaintext)` and binding it in AAD.
/// Returns `(ciphertext, chunk_sha256)`.
pub fn seal_manifest_chunk(
    event_id_16b: &[u8; 16],
    cek: &[u8; 32],
    group_id: &str,
    event_id: &str,
    file_idx: u32,
    chunk_idx: u32,
    plaintext: &[u8],
) -> Result<(Vec<u8>, [u8; 32]), AeadError> {
    let chunk_sha256 = sha256_bytes(plaintext);
    let chunk_key = derive_chunk_key(event_id_16b, cek, file_idx, chunk_idx);
    let nonce = manifest_chunk_nonce(file_idx, chunk_idx);
    let aad = manifest_chunk_aad(group_id, event_id, file_idx, chunk_idx, &chunk_sha256);
    let ct = chacha_seal(&chunk_key, &nonce, &aad, plaintext)?;
    Ok((ct, chunk_sha256))
}

/// Open a `ContentManifest` chunk and verify BOTH Poly1305 AEAD tag and `SHA-256(plaintext) == expected_chunk_sha256`.
#[allow(clippy::too_many_arguments)]
pub fn open_manifest_chunk(
    event_id_16b: &[u8; 16],
    cek: &[u8; 32],
    group_id: &str,
    event_id: &str,
    file_idx: u32,
    chunk_idx: u32,
    expected_chunk_sha256: &[u8; 32],
    ciphertext: &[u8],
) -> Result<Vec<u8>, AeadError> {
    let chunk_key = derive_chunk_key(event_id_16b, cek, file_idx, chunk_idx);
    let nonce = manifest_chunk_nonce(file_idx, chunk_idx);
    let aad = manifest_chunk_aad(group_id, event_id, file_idx, chunk_idx, expected_chunk_sha256);
    let pt = chacha_open(&chunk_key, &nonce, &aad, ciphertext)?;
    let actual_hash = sha256_bytes(&pt);
    if !bool::from(actual_hash.ct_eq(expected_chunk_sha256)) {
        return Err(AeadError::ChunkHashMismatch);
    }
    Ok(pt)
}

/// Derive Group Metadata Key (`GMK`, RFC-004 §2.5.2):
/// `HKDF-SHA256(salt = group_id.as_bytes() || key_event_id.as_bytes(), ikm = gsk, info = b"nemessixpaste-v4-roster-meta", L = 32)`.
pub fn derive_gmk(group_id: &str, key_event_id: &str, gsk: &[u8; 32]) -> Zeroizing<[u8; 32]> {
    let mut salt = Vec::with_capacity(group_id.len() + key_event_id.len());
    salt.extend_from_slice(group_id.as_bytes());
    salt.extend_from_slice(key_event_id.as_bytes());

    let hk = Hkdf::<Sha256>::new(Some(&salt), gsk);
    let mut out = Zeroizing::new([0u8; 32]);
    hk.expand(GMK_INFO, &mut *out)
        .expect("32-byte HKDF output");
    out
}

#[derive(Clone)]
struct GskCacheEntry {
    gsk: Zeroizing<[u8; 32]>,
    author_device_id: String,
    superseded_at_ms: Option<u64>,
}

/// Multi-key GSK grace cache keyed by `(key_epoch, key_event_id)` supporting:
/// - Concurrent same-epoch rotations (`4a` / `4b` fork keys);
/// - 2-epoch / 5-minute (`300_000 ms`) grace retention after supersession;
/// - Immediate revocation-cut eviction by `event_ids` or `author_device_id` with automatic zeroize.
#[derive(Default)]
pub struct GskGraceCache {
    active_epoch: u64,
    entries: BTreeMap<(u64, String), GskCacheEntry>,
}

impl std::fmt::Debug for GskGraceCache {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("GskGraceCache")
            .field("active_epoch", &self.active_epoch)
            .field("entry_count", &self.entries.len())
            .finish()
    }
}

impl GskGraceCache {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn active_epoch(&self) -> u64 {
        self.active_epoch
    }

    pub fn len(&self) -> usize {
        self.entries.len()
    }

    pub fn is_empty(&self) -> bool {
        self.entries.is_empty()
    }

    /// Insert a GSK for `(key_epoch, key_event_id)` authored by `author_device_id` at `now_ms`.
    ///
    /// If `key_epoch > active_epoch`, all lower-epoch entries begin their 5-minute grace window.
    /// Concurrent keys at the same `key_epoch` (`4a`, `4b`) coexist without overwriting each other.
    pub fn insert(
        &mut self,
        key_epoch: u64,
        key_event_id: impl Into<String>,
        author_device_id: impl Into<String>,
        gsk: [u8; 32],
        now_ms: u64,
    ) {
        if key_epoch > self.active_epoch {
            for ((ep, _), entry) in &mut self.entries {
                if *ep < key_epoch && entry.superseded_at_ms.is_none() {
                    entry.superseded_at_ms = Some(now_ms);
                }
            }
            self.active_epoch = key_epoch;
        }

        let superseded_at_ms = if key_epoch < self.active_epoch {
            Some(now_ms)
        } else {
            None
        };

        self.entries.insert(
            (key_epoch, key_event_id.into()),
            GskCacheEntry {
                gsk: Zeroizing::new(gsk),
                author_device_id: author_device_id.into(),
                superseded_at_ms,
            },
        );
        self.prune(now_ms);
    }

    fn is_entry_valid(&self, epoch: u64, entry: &GskCacheEntry, now_ms: u64) -> bool {
        if self.active_epoch.saturating_sub(epoch) > GSK_GRACE_MAX_EPOCH_DELTA {
            return false;
        }
        if let Some(superseded_at) = entry.superseded_at_ms {
            if now_ms.saturating_sub(superseded_at) > GSK_GRACE_WINDOW_MS {
                return false;
            }
        }
        true
    }

    /// Look up a specific `(key_epoch, key_event_id)` key if still within grace retention.
    pub fn get(&self, key_epoch: u64, key_event_id: &str, now_ms: u64) -> Option<&[u8; 32]> {
        let key = (key_epoch, key_event_id.to_string());
        let entry = self.entries.get(&key)?;
        if self.is_entry_valid(key_epoch, entry, now_ms) {
            Some(&*entry.gsk)
        } else {
            None
        }
    }

    /// Return all currently valid keys at `key_epoch` (e.g. concurrent `4a` and `4b`).
    pub fn get_all_for_epoch(&self, key_epoch: u64, now_ms: u64) -> Vec<(&str, &[u8; 32])> {
        self.entries
            .iter()
            .filter(|((ep, _), entry)| *ep == key_epoch && self.is_entry_valid(*ep, entry, now_ms))
            .map(|((_, ev_id), entry)| (ev_id.as_str(), &*entry.gsk))
            .collect()
    }

    /// Evict and zeroize all entries that exceeded either the 2-epoch delta or 5-minute window.
    pub fn prune(&mut self, now_ms: u64) -> usize {
        let before = self.entries.len();
        let active = self.active_epoch;
        self.entries.retain(|(ep, _), entry| {
            let within_epoch = active.saturating_sub(*ep) <= GSK_GRACE_MAX_EPOCH_DELTA;
            let within_time = entry
                .superseded_at_ms
                .is_none_or(|t| now_ms.saturating_sub(t) <= GSK_GRACE_WINDOW_MS);
            within_epoch && within_time
        });
        before - self.entries.len()
    }

    /// Immediately evict (and zeroize) keys whose `key_event_id` is listed in `event_ids`.
    pub fn evict_by_event_ids(&mut self, event_ids: &[String]) -> usize {
        let before = self.entries.len();
        self.entries
            .retain(|(_, ev_id), _| !event_ids.iter().any(|target| target == ev_id));
        let removed = before - self.entries.len();
        if removed > 0 {
            self.recompute_active_epoch();
        }
        removed
    }

    /// Immediately evict (and zeroize) all keys rotated by a revoked `author_device_id`.
    pub fn evict_by_author(&mut self, author_device_id: &str) -> usize {
        let before = self.entries.len();
        self.entries
            .retain(|_, entry| entry.author_device_id != author_device_id);
        let removed = before - self.entries.len();
        if removed > 0 {
            self.recompute_active_epoch();
        }
        removed
    }

    fn recompute_active_epoch(&mut self) {
        self.active_epoch = self.entries.keys().map(|(ep, _)| *ep).max().unwrap_or(0);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::identity::DeviceIdentity;

    #[test]
    fn ws_stream_cipher_nonce_layout_monotonicity_and_cap() {
        let nonce = ws_frame_nonce(WsDirection::InitiatorToResponder, 0x0102_0304_0506_0708, 42);
        assert_eq!(nonce[0], 0x01);
        // Low 24 bits of channel_generation in big-endian: 0x06, 0x07, 0x08
        assert_eq!(&nonce[1..4], &[0x06, 0x07, 0x08]);
        assert_eq!(&nonce[4..12], &42u64.to_be_bytes());

        let k_i2r = [0x11u8; 32];
        let k_r2i = [0x22u8; 32];
        let sid = [0xAAu8; 16];
        let group = "npg_ws_test_group_000000000000";

        let mut init = WsStreamCipher::new_initiator(k_i2r, k_r2i, group, sid, 9);
        let mut resp = WsStreamCipher::new_responder(k_i2r, k_r2i, group, sid, 9);

        let (s1, ct1) = init.seal_next(0x01, b"frame-1").unwrap();
        let (s2, ct2) = init.seal_next(0x02, b"frame-2").unwrap();
        assert_eq!((s1, s2), (1, 2));

        assert_eq!(resp.open_incoming(s1, 0x01, &ct1).unwrap(), b"frame-1");
        // Replay rejected
        assert_eq!(
            resp.open_incoming(s1, 0x01, &ct1).unwrap_err(),
            AeadError::ReplayDuplicate
        );
        // Zero rejected
        assert_eq!(
            resp.open_incoming(0, 0x01, &ct1).unwrap_err(),
            AeadError::InvalidSeq
        );
        // Wrong frame_type fails AAD authentication without advancing last_rx_seq
        assert_eq!(
            resp.open_incoming(s2, 0x99, &ct2).unwrap_err(),
            AeadError::DecryptionFailed
        );
        assert_eq!(resp.last_rx_seq(), 1);
        // Valid frame 2 still succeeds
        assert_eq!(resp.open_incoming(s2, 0x02, &ct2).unwrap(), b"frame-2");

        // Responder -> Initiator uses separate direction & key
        let (rs1, rct1) = resp.seal_next(0x03, b"reply-1").unwrap();
        assert_eq!(init.open_incoming(rs1, 0x03, &rct1).unwrap(), b"reply-1");

        // Cap at 2^32 returns RekeyRequired
        assert_eq!(
            seal_ws_frame(&k_i2r, group, &sid, 9, WsDirection::InitiatorToResponder, MAX_WS_FRAME_SEQ, 1, b"x")
                .unwrap_err(),
            AeadError::RekeyRequired
        );
        assert_eq!(
            open_ws_frame(&k_i2r, group, &sid, 9, WsDirection::InitiatorToResponder, MAX_WS_FRAME_SEQ, 1, &[0u8; 20])
                .unwrap_err(),
            AeadError::RekeyRequired
        );
    }

    #[test]
    fn http_replay_window_256_bit_sliding_boundaries() {
        let mut win = HttpReplayWindow::new();
        assert_eq!(win.check(0).unwrap_err(), AeadError::InvalidSeq);

        // First commit at 10
        assert!(win.commit(10).is_ok());
        assert_eq!(win.check(10).unwrap_err(), AeadError::ReplayDuplicate);

        // Out-of-order earlier packets still accepted
        assert!(win.commit(1).is_ok());
        assert!(win.commit(9).is_ok());
        assert_eq!(win.commit(1).unwrap_err(), AeadError::ReplayDuplicate);

        // Advance to 256: seq 1 is delta=255 (still in window & already seen); seq 2 is unseen
        assert!(win.commit(256).is_ok());
        assert_eq!(win.check(1).unwrap_err(), AeadError::ReplayDuplicate);
        assert!(win.commit(2).is_ok());
        assert_eq!(win.check(2).unwrap_err(), AeadError::ReplayDuplicate);

        // Advance to 257: seq 1 is delta=256 -> ReplayExpired; seq 2 is delta=255 -> ReplayDuplicate; seq 3 unseen
        assert!(win.commit(257).is_ok());
        assert_eq!(win.check(1).unwrap_err(), AeadError::ReplayExpired);
        assert_eq!(win.check(2).unwrap_err(), AeadError::ReplayDuplicate);
        assert!(win.commit(3).is_ok());

        // Large jump (> 256) clears old bitmap cleanly
        assert!(win.commit(1000).is_ok());
        assert_eq!(win.check(744).unwrap_err(), AeadError::ReplayExpired);
        assert!(win.commit(745).is_ok()); // delta = 255
        assert_eq!(win.check(745).unwrap_err(), AeadError::ReplayDuplicate);
        assert_eq!(win.check(1000).unwrap_err(), AeadError::ReplayDuplicate);
    }

    #[test]
    fn http_request_response_mac_and_truncation_guard() {
        let master_key = [0x31u8; 32];
        let mac_key = [0x32u8; 32];
        let session_id = [0x44u8; 16];
        let req_salt = [0x55u8; 16];
        let header_hash = sha256_bytes(b"req-headers");
        let resp_header_hash = sha256_bytes(b"resp-headers");
        let group_id = "npg_http_test_group_0000000000";

        let req_mac = compute_http_req_mac(
            &mac_key,
            "POST",
            "/v4/sync",
            "epoch=3",
            &session_id,
            12,
            7,
            &req_salt,
            &header_hash,
        );
        assert!(verify_http_req_mac(
            &mac_key,
            "POST",
            "/v4/sync",
            "epoch=3",
            &session_id,
            12,
            7,
            &req_salt,
            &header_hash,
            &req_mac,
        )
        .is_ok());
        assert_eq!(
            verify_http_req_mac(
                &mac_key,
                "POST",
                "/v4/sync",
                "epoch=4",
                &session_id,
                12,
                7,
                &req_salt,
                &header_hash,
                &req_mac,
            )
            .unwrap_err(),
            AeadError::MacMismatch
        );

        let sent = HttpRequestMeta {
            group_id,
            session_id,
            channel_gen: 12,
            req_seq: 7,
            req_salt,
            method: "POST",
            path: "/v4/sync",
            chunk_index: 0,
        };

        let resp_key = derive_http_req_key(&master_key, &req_salt, HTTP_DIR_RESPONSE, 7);
        let resp_ctx = HttpBlockContext {
            group_id,
            session_id: &session_id,
            channel_gen: 12,
            direction_u8: HTTP_DIR_RESPONSE,
            req_seq: 7,
            method: "POST",
            path: "/v4/sync",
            chunk_index: 0,
        };
        let framed = seal_http_stream_blocks(&resp_key, &resp_ctx, &[b"hello ", b"world!"]).unwrap();
        let resp_mac = compute_http_resp_mac(
            &mac_key,
            200,
            &session_id,
            12,
            7,
            &req_salt,
            &resp_header_hash,
        );

        let valid_resp = HttpResponseEnvelope {
            http_status: 200,
            session_id,
            channel_gen: 12,
            req_seq: 7,
            req_salt,
            resp_header_sha256: resp_header_hash,
            resp_mac,
            framed_body: &framed,
        };
        let pt = verify_and_open_http_response(&master_key, &mac_key, &sent, &valid_resp).unwrap();
        assert_eq!(pt, b"hello world!");

        // 1. Echo header mismatch (swapped req_seq)
        let mut wrong_echo = valid_resp.clone();
        wrong_echo.req_seq = 8;
        assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &wrong_echo).unwrap_err(),
            AeadError::ResponseBindingMismatch
        );

        // 2. MAC mismatch (tampered http_status)
        let mut wrong_status = valid_resp.clone();
        wrong_status.http_status = 500;
        assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &wrong_status).unwrap_err(),
            AeadError::MacMismatch
        );

        // 3. Premature EOF (truncated final block) -> TruncatedResponse
        let truncated_body = &framed[..framed.len() - 3];
        let mut trunc_resp = valid_resp.clone();
        trunc_resp.framed_body = truncated_body;
        assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &trunc_resp).unwrap_err(),
            AeadError::TruncatedResponse
        );

        // 4. Dropped second block (EOF after non-final block 0) -> TruncatedResponse
        let first_ct_len = u32::from_be_bytes([framed[0], framed[1], framed[2], framed[3]]) as usize;
        let only_first_block = &framed[..5 + first_ct_len];
        let mut missing_final = valid_resp.clone();
        missing_final.framed_body = only_first_block;
        assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &missing_final).unwrap_err(),
            AeadError::TruncatedResponse
        );

        // 5. Trailing bytes after final block -> TruncatedResponse
        let mut with_trailing = framed.clone();
        with_trailing.push(0x00);
        let mut trailing_resp = valid_resp.clone();
        trailing_resp.framed_body = &with_trailing;
        assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &trailing_resp).unwrap_err(),
            AeadError::TruncatedResponse
        );

        // 6. Invalid flag byte (0x02) -> TruncatedResponse
        let mut bad_flag = framed.clone();
        bad_flag[4] = 0x02;
        let mut bad_flag_resp = valid_resp.clone();
        bad_flag_resp.framed_body = &bad_flag;
        assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &bad_flag_resp).unwrap_err(),
            AeadError::TruncatedResponse
        );

        // 7. Empty body roundtrip emits authenticated final empty block
        let empty_framed = seal_http_stream_blocks(&resp_key, &resp_ctx, &[]).unwrap();
        let mut empty_resp = valid_resp.clone();
        empty_resp.framed_body = &empty_framed;
        assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &empty_resp).unwrap(),
            b""
        );

        // 8. Forged is_final=0x01 on block 0 fails AEAD authentication (cannot silently truncate)
        let mut forged_final = only_first_block.to_vec();
        forged_final[4] = 0x01;
        let mut forged_resp = valid_resp.clone();
        forged_resp.framed_body = &forged_final;
        assert_eq!(
            verify_and_open_http_response(&master_key, &mac_key, &sent, &forged_resp).unwrap_err(),
            AeadError::DecryptionFailed
        );

        // 9. Oversized block length headers (256 KiB + 17 and u32::MAX) rejected before allocation
        for bad_ct_len in [(MAX_HTTP_STREAM_BLOCK_CIPHERTEXT as u32) + 1, u32::MAX] {
            let mut bad_hdr = Vec::with_capacity(5);
            bad_hdr.extend_from_slice(&bad_ct_len.to_be_bytes());
            bad_hdr.push(0x01);
            assert_eq!(
                open_http_stream_blocks(&resp_key, &resp_ctx, &bad_hdr).unwrap_err(),
                AeadError::BlockTooLarge
            );
            let mut oversized_resp = valid_resp.clone();
            oversized_resp.framed_body = &bad_hdr;
            assert_eq!(
                verify_and_open_http_response(&master_key, &mac_key, &sent, &oversized_resp)
                    .unwrap_err(),
                AeadError::BlockTooLarge
            );
        }

        // 10. Undersized block length headers (< 16-byte Poly1305 tag) rejected as InvalidFrame
        for tiny_ct_len in [0u32, 15u32] {
            let mut tiny_hdr = Vec::with_capacity(5);
            tiny_hdr.extend_from_slice(&tiny_ct_len.to_be_bytes());
            tiny_hdr.push(0x01);
            assert_eq!(
                open_http_stream_blocks(&resp_key, &resp_ctx, &tiny_hdr).unwrap_err(),
                AeadError::InvalidFrame
            );
        }

        // 11. Sealing rejects plaintext block > MAX_HTTP_STREAM_BLOCK_PLAINTEXT, accepts exact boundary
        let too_big_pt = vec![0xABu8; MAX_HTTP_STREAM_BLOCK_PLAINTEXT + 1];
        assert_eq!(
            seal_http_stream_blocks(&resp_key, &resp_ctx, &[&too_big_pt]).unwrap_err(),
            AeadError::BlockTooLarge
        );
        let exact_max_pt = vec![0xCDu8; MAX_HTTP_STREAM_BLOCK_PLAINTEXT];
        let exact_framed =
            seal_http_stream_blocks(&resp_key, &resp_ctx, &[&exact_max_pt]).unwrap();
        assert_eq!(
            open_http_stream_blocks(&resp_key, &resp_ctx, &exact_framed).unwrap(),
            exact_max_pt
        );
    }

    #[test]
    fn end_to_end_noise_xx_handshake_to_ws_and_http_aead() {
        use crate::crypto::noise_xx::{
            L1HandshakeInitiator, L1HandshakeResponder, PeerRosterKey,
        };

        let alice = DeviceIdentity::from_seeds([0xD1; 32], [0xD2; 32]);
        let bob = DeviceIdentity::from_seeds([0xE1; 32], [0xE2; 32]);
        let group_id = "npg_e2e_l1_group_0000000000000";
        let gen = 3u64;

        let lookup = |id: &str| -> Option<PeerRosterKey> {
            if id == alice.device_id() {
                Some(PeerRosterKey {
                    sign_public: *alice.sign_public(),
                    kx_public: *alice.kx_public(),
                })
            } else if id == bob.device_id() {
                Some(PeerRosterKey {
                    sign_public: *bob.sign_public(),
                    kx_public: *bob.kx_public(),
                })
            } else {
                None
            }
        };

        let mut init = L1HandshakeInitiator::new(alice.clone(), group_id, gen, 2, vec![]);
        let mut resp = L1HandshakeResponder::new(bob.clone(), group_id, gen, 2, vec![]);

        let m1 = init.write_msg1().unwrap();
        let m2 = resp.process_msg1_and_write_msg2(&m1).unwrap();
        let (m3, init_done) = init.process_msg2_and_write_msg3(&m2, lookup).unwrap();
        let resp_done = resp.process_msg3(&m3, lookup).unwrap();

        // WS bidirectional stream using derived L1SessionKeys
        let mut ws_init = WsStreamCipher::from_session_keys(&init_done.session_keys, true);
        let mut ws_resp = WsStreamCipher::from_session_keys(&resp_done.session_keys, false);

        let (seq, ct) = ws_init.seal_next(0x10, b"sync-ping").unwrap();
        assert_eq!(ws_resp.open_incoming(seq, 0x10, &ct).unwrap(), b"sync-ping");
        let (rseq, rct) = ws_resp.seal_next(0x11, b"sync-pong").unwrap();
        assert_eq!(ws_init.open_incoming(rseq, 0x11, &rct).unwrap(), b"sync-pong");

        // HTTP stateless request/response using derived http_master_key & http_mac_key
        let req_salt = [0x9Au8; 16];
        let req_seq = 1u64;
        let sent = HttpRequestMeta {
            group_id,
            session_id: init_done.session_keys.session_id,
            channel_gen: gen,
            req_seq,
            req_salt,
            method: "GET",
            path: "/v4/chunks/0",
            chunk_index: 0,
        };
        let resp_key = derive_http_req_key(
            &resp_done.session_keys.http_master_key,
            &req_salt,
            HTTP_DIR_RESPONSE,
            req_seq,
        );
        let resp_ctx = HttpBlockContext {
            group_id,
            session_id: &resp_done.session_keys.session_id,
            channel_gen: gen,
            direction_u8: HTTP_DIR_RESPONSE,
            req_seq,
            method: "GET",
            path: "/v4/chunks/0",
            chunk_index: 0,
        };
        let framed = seal_http_stream_blocks(&resp_key, &resp_ctx, &[b"chunk-part-1", b"-part-2"])
            .unwrap();
        let resp_header_sha256 = sha256_bytes(b"content-type:application/octet-stream");
        let resp_mac = compute_http_resp_mac(
            &resp_done.session_keys.http_mac_key,
            200,
            &resp_done.session_keys.session_id,
            gen,
            req_seq,
            &req_salt,
            &resp_header_sha256,
        );
        let envelope = HttpResponseEnvelope {
            http_status: 200,
            session_id: resp_done.session_keys.session_id,
            channel_gen: gen,
            req_seq,
            req_salt,
            resp_header_sha256,
            resp_mac,
            framed_body: &framed,
        };
        let body = verify_and_open_http_response(
            &init_done.session_keys.http_master_key,
            &init_done.session_keys.http_mac_key,
            &sent,
            &envelope,
        )
        .unwrap();
        assert_eq!(body, b"chunk-part-1-part-2");
    }

    #[test]
    fn wrapped_gsk_acyclic_aad_roundtrip_and_parent_order_invariance() {
        let actor = DeviceIdentity::from_seeds([0x10; 32], [0x11; 32]);
        let recipient = DeviceIdentity::from_seeds([0x20; 32], [0x21; 32]);
        let gsk = [0x99u8; 32];
        let group_id = "npg_gsk_test_group_00000000000";
        let parents_ab = vec!["ev_b".to_string(), "ev_a".to_string()];
        let parents_ba = vec!["ev_a".to_string(), "ev_b".to_string()];

        let wrapped = wrap_gsk_for_recipient_with_ephemeral(
            group_id,
            5,
            12,
            &parents_ab,
            recipient.device_id(),
            recipient.kx_public(),
            actor.device_id(),
            &gsk,
            &[0x77u8; 32],
        )
        .unwrap();
        assert_eq!(wrapped.ciphertext.len(), 48);

        // Unwrapping succeeds even when parent_event_ids are passed in different order (sorted in AAD)
        let unwrapped = unwrap_gsk_for_recipient(
            group_id,
            5,
            12,
            &parents_ba,
            recipient.device_id(),
            recipient.kx_secret(),
            actor.device_id(),
            &wrapped,
        )
        .unwrap();
        assert_eq!(*unwrapped, gsk);

        // Tampering height, epoch, actor, or parent set fails decryption
        assert_eq!(
            unwrap_gsk_for_recipient(
                group_id,
                5,
                13,
                &parents_ba,
                recipient.device_id(),
                recipient.kx_secret(),
                actor.device_id(),
                &wrapped,
            )
            .unwrap_err(),
            AeadError::DecryptionFailed
        );
        assert_eq!(
            unwrap_gsk_for_recipient(
                group_id,
                6,
                12,
                &parents_ba,
                recipient.device_id(),
                recipient.kx_secret(),
                actor.device_id(),
                &wrapped,
            )
            .unwrap_err(),
            AeadError::DecryptionFailed
        );
    }

    #[test]
    fn l2_cek_manifest_chunk_gmk_and_grace_cache() {
        let gsk_4a = [0xA4u8; 32];
        let gsk_4b = [0xB4u8; 32];
        let cek = [0xC3u8; 32];
        let group_id = "npg_l2_test_group_000000000000";
        let event_id = "ev_clip_001";
        let event_id_16b = [0x12u8; 16];

        // CEK wrapping binds key_event_id (R2-AG-02)
        let wrapped_cek = wrap_cek(&gsk_4a, &cek, group_id, 4, "ev_rot_4a", "npd_origin", event_id).unwrap();
        let opened_cek =
            unwrap_cek(&gsk_4a, &wrapped_cek, group_id, 4, "ev_rot_4a", "npd_origin", event_id).unwrap();
        assert_eq!(*opened_cek, cek);
        // Wrong key_event_id fails even with same key bytes
        assert_eq!(
            unwrap_cek(&gsk_4a, &wrapped_cek, group_id, 4, "ev_rot_4b", "npd_origin", event_id)
                .unwrap_err(),
            AeadError::DecryptionFailed
        );

        // Manifest chunk AEAD + SHA-256 verification
        let chunk_pt = b"chunk payload bytes for NemessixPaste v4";
        let (chunk_ct, chunk_hash) =
            seal_manifest_chunk(&event_id_16b, &cek, group_id, event_id, 2, 5, chunk_pt).unwrap();
        let opened_pt = open_manifest_chunk(
            &event_id_16b,
            &cek,
            group_id,
            event_id,
            2,
            5,
            &chunk_hash,
            &chunk_ct,
        )
        .unwrap();
        assert_eq!(opened_pt, chunk_pt);
        let mut wrong_hash = chunk_hash;
        wrong_hash[0] ^= 0x01;
        assert_eq!(
            open_manifest_chunk(
                &event_id_16b,
                &cek,
                group_id,
                event_id,
                2,
                5,
                &wrong_hash,
                &chunk_ct,
            )
            .unwrap_err(),
            AeadError::DecryptionFailed
        );

        // GMK differs per key_event_id
        let gmk_4a = derive_gmk(group_id, "ev_rot_4a", &gsk_4a);
        let gmk_4b = derive_gmk(group_id, "ev_rot_4b", &gsk_4a);
        assert_ne!(*gmk_4a, *gmk_4b);

        // GskGraceCache: concurrent same-epoch 4a/4b + 2-epoch / 5-min grace + revocation-cut eviction
        let mut cache = GskGraceCache::new();
        cache.insert(3, "ev_rot_3", "npd_alice", [0x03u8; 32], 1_000);
        cache.insert(4, "ev_rot_4a", "npd_alice", gsk_4a, 2_000);
        cache.insert(4, "ev_rot_4b", "npd_bob", gsk_4b, 2_500);

        assert_eq!(cache.get(4, "ev_rot_4a", 3_000), Some(&gsk_4a));
        assert_eq!(cache.get(4, "ev_rot_4b", 3_000), Some(&gsk_4b));
        assert_eq!(cache.get_all_for_epoch(4, 3_000).len(), 2);
        // Epoch 3 superseded at t=2_000 -> valid at t=302_000, expired at t=302_001
        assert!(cache.get(3, "ev_rot_3", 302_000).is_some());
        assert!(cache.get(3, "ev_rot_3", 302_001).is_none());

        // Epoch 6 pushes epoch 3 outside 2-epoch delta even before 5 min
        cache.insert(6, "ev_rot_6", "npd_alice", [0x06u8; 32], 4_000);
        assert!(cache.get(3, "ev_rot_3", 4_000).is_none());
        assert!(cache.get(4, "ev_rot_4a", 4_000).is_some());
        assert!(cache.get(4, "ev_rot_4b", 4_000).is_some());

        // Revocation-cut eviction by author removes Bob's 4b immediately
        assert_eq!(cache.evict_by_author("npd_bob"), 1);
        assert!(cache.get(4, "ev_rot_4b", 4_000).is_none());
        assert!(cache.get(4, "ev_rot_4a", 4_000).is_some());

        // Eviction by event_id removes 4a immediately
        assert_eq!(cache.evict_by_event_ids(&["ev_rot_4a".to_string()]), 1);
        assert!(cache.get(4, "ev_rot_4a", 4_000).is_none());
    }
}

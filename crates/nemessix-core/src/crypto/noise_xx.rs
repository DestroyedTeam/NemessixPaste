//! Pure-Rust `Noise_XX_25519_ChaChaPoly_SHA256` handshake state machine (Noise Protocol Framework
//! Revision 34) with RFC-004 v2.1 §2.5.1 pre-payload `h_pre` hooks, `L1IdentityBind` Ed25519
//! binding, and L1 session key derivation.
//!
//! Intentionally self-contained (zero `snow` crate dependency, per Chief Auditor `R3-PROP-01`)
//! so `h_pre2` and `h_pre3` are extracted deterministically immediately before `EncryptAndHash` /
//! `DecryptAndHash` of Message 2 and Message 3 payloads.

use chacha20poly1305::{
    aead::{Aead, KeyInit, Payload},
    ChaCha20Poly1305, Nonce,
};
use hkdf::Hkdf;
use hmac::{Hmac, Mac};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

use crate::canonical::CanonicalWriter;
use crate::crypto::identity::{
    ed25519_verify_strict, generate_x25519_keypair, verify_device_id, x25519_dh,
    x25519_public_from_secret, DeviceIdentity,
};

type HmacSha256 = Hmac<Sha256>;

/// Exact 32-byte Noise protocol name (`HASHLEN == 32`).
pub const NOISE_PROTOCOL_NAME: &[u8; 32] = b"Noise_XX_25519_ChaChaPoly_SHA256";
pub const L1_PROLOGUE_DOMAIN: &str = "nemessixpaste-l1-v4";
pub const L1_BIND_DOMAIN: &str = "nemessixpaste-l1-bind-v4";
pub const L1_PROTOCOL_VERSION: u32 = 4;

const INFO_WS_I2R: &[u8] = b"np-l1-ws-i2r";
const INFO_WS_R2I: &[u8] = b"np-l1-ws-r2i";
const INFO_HTTP_MASTER: &[u8] = b"np-l1-http-master";
const INFO_HTTP_MAC: &[u8] = b"np-l1-http-mac";
const INFO_SESSION_ID: &[u8] = b"np-l1-session-id";

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum NoiseError {
    InvalidState(&'static str),
    MessageTooShort { expected_min: usize, actual: usize },
    LowOrderDhPoint,
    EncryptionFailed,
    DecryptionFailed,
    NonceExhausted,
    InvalidPayload,
    /// HTTP 401 `L1_IDENTITY_MISMATCH`
    IdentityMismatch(&'static str),
}

impl std::fmt::Display for NoiseError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::InvalidState(msg) => write!(f, "invalid Noise XX handshake state: {msg}"),
            Self::MessageTooShort {
                expected_min,
                actual,
            } => write!(
                f,
                "Noise message too short: expected at least {expected_min} bytes, got {actual}"
            ),
            Self::LowOrderDhPoint => {
                write!(f, "X25519 DH produced all-zero low-order shared secret")
            }
            Self::EncryptionFailed => write!(f, "Noise ChaChaPoly encryption failed"),
            Self::DecryptionFailed => write!(f, "Noise ChaChaPoly decryption failed"),
            Self::NonceExhausted => write!(f, "Noise cipher nonce reached u64::MAX"),
            Self::InvalidPayload => write!(f, "invalid L1 handshake payload encoding"),
            Self::IdentityMismatch(reason) => write!(f, "401 L1_IDENTITY_MISMATCH: {reason}"),
        }
    }
}

impl std::error::Error for NoiseError {}

/// Noise Revision 34 `CipherState` for `ChaChaPoly`.
///
/// Nonce layout: 4 zero bytes followed by 64-bit little-endian `n`.
#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct NoiseCipherState {
    key: Option<Zeroizing<[u8; 32]>>,
    nonce: u64,
}

impl std::fmt::Debug for NoiseCipherState {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("NoiseCipherState")
            .field("has_key", &self.key.is_some())
            .field("nonce", &self.nonce)
            .finish()
    }
}

impl NoiseCipherState {
    pub fn empty() -> Self {
        Self {
            key: None,
            nonce: 0,
        }
    }

    pub fn with_key(mut key: [u8; 32]) -> Self {
        let state = Self::from_key_ref(&key);
        key.zeroize();
        state
    }

    fn from_key_ref(key: &[u8; 32]) -> Self {
        let mut dst = Zeroizing::new([0u8; 32]);
        dst.copy_from_slice(key);
        Self {
            key: Some(dst),
            nonce: 0,
        }
    }

    pub fn initialize_key(&mut self, mut key: [u8; 32]) {
        self.initialize_key_from_ref(&key);
        key.zeroize();
    }

    fn initialize_key_from_ref(&mut self, key: &[u8; 32]) {
        match self.key {
            Some(ref mut prev) => prev.copy_from_slice(key),
            None => {
                let mut dst = Zeroizing::new([0u8; 32]);
                dst.copy_from_slice(key);
                self.key = Some(dst);
            }
        }
        self.nonce = 0;
    }

    pub fn has_key(&self) -> bool {
        self.key.is_some()
    }

    pub fn nonce(&self) -> u64 {
        self.nonce
    }

    fn build_noise_nonce(n: u64) -> [u8; 12] {
        let mut out = [0u8; 12];
        out[4..12].copy_from_slice(&n.to_le_bytes());
        out
    }

    /// `EncryptWithAd(ad, plaintext)` per Noise Revision 34 §5.1.
    pub fn encrypt_with_ad(&mut self, ad: &[u8], plaintext: &[u8]) -> Result<Vec<u8>, NoiseError> {
        let Some(ref key) = self.key else {
            return Ok(plaintext.to_vec());
        };
        if self.nonce == u64::MAX {
            return Err(NoiseError::NonceExhausted);
        }
        let nonce_bytes = Self::build_noise_nonce(self.nonce);
        let cipher = ChaCha20Poly1305::new((&**key).into());
        let ct = cipher
            .encrypt(
                Nonce::from_slice(&nonce_bytes),
                Payload { msg: plaintext, aad: ad },
            )
            .map_err(|_| NoiseError::EncryptionFailed)?;
        self.nonce += 1;
        Ok(ct)
    }

    /// `DecryptWithAd(ad, ciphertext)` per Noise Revision 34 §5.1.
    ///
    /// Does NOT increment `nonce` on authentication failure.
    pub fn decrypt_with_ad(&mut self, ad: &[u8], ciphertext: &[u8]) -> Result<Vec<u8>, NoiseError> {
        let Some(ref key) = self.key else {
            return Ok(ciphertext.to_vec());
        };
        if self.nonce == u64::MAX {
            return Err(NoiseError::NonceExhausted);
        }
        if ciphertext.len() < 16 {
            return Err(NoiseError::DecryptionFailed);
        }
        let nonce_bytes = Self::build_noise_nonce(self.nonce);
        let cipher = ChaCha20Poly1305::new((&**key).into());
        let pt = cipher
            .decrypt(
                Nonce::from_slice(&nonce_bytes),
                Payload { msg: ciphertext, aad: ad },
            )
            .map_err(|_| NoiseError::DecryptionFailed)?;
        self.nonce += 1;
        Ok(pt)
    }
}

/// Noise Revision 34 `HKDF(chaining_key, input_key_material, 2)` with HMAC-SHA256.
fn noise_hkdf2(chaining_key: &[u8; 32], ikm: &[u8]) -> (Zeroizing<[u8; 32]>, Zeroizing<[u8; 32]>) {
    let mut mac = <HmacSha256 as Mac>::new_from_slice(chaining_key)
        .expect("HMAC-SHA256 accepts 32-byte key");
    mac.update(ikm);
    let mut temp_key = Zeroizing::new([0u8; 32]);
    let mut tag = mac.finalize().into_bytes();
    temp_key.copy_from_slice(&tag);
    tag.as_mut_slice().zeroize();

    let mut mac1 = <HmacSha256 as Mac>::new_from_slice(&*temp_key)
        .expect("HMAC-SHA256 accepts 32-byte key");
    mac1.update(&[0x01u8]);
    let mut out1 = Zeroizing::new([0u8; 32]);
    let mut tag1 = mac1.finalize().into_bytes();
    out1.copy_from_slice(&tag1);
    tag1.as_mut_slice().zeroize();

    let mut mac2 = <HmacSha256 as Mac>::new_from_slice(&*temp_key)
        .expect("HMAC-SHA256 accepts 32-byte key");
    mac2.update(&*out1);
    mac2.update(&[0x02u8]);
    let mut out2 = Zeroizing::new([0u8; 32]);
    let mut tag2 = mac2.finalize().into_bytes();
    out2.copy_from_slice(&tag2);
    tag2.as_mut_slice().zeroize();

    (out1, out2)
}

/// Noise Revision 34 `SymmetricState`.
#[derive(Clone, Zeroize, ZeroizeOnDrop)]
struct SymmetricState {
    cipher: NoiseCipherState,
    ck: Zeroizing<[u8; 32]>,
    #[zeroize(skip)]
    h: [u8; 32],
}

impl SymmetricState {
    fn initialize(protocol_name: &[u8; 32]) -> Self {
        // Because protocol_name.len() == 32 == HASHLEN, h = protocol_name, ck = h.
        let mut ck = Zeroizing::new([0u8; 32]);
        ck.copy_from_slice(protocol_name);
        Self {
            cipher: NoiseCipherState::empty(),
            ck,
            h: *protocol_name,
        }
    }

    fn mix_hash(&mut self, data: &[u8]) {
        let mut hasher = Sha256::new();
        hasher.update(self.h);
        hasher.update(data);
        self.h = hasher.finalize().into();
    }

    fn mix_key(&mut self, ikm: &[u8]) {
        let (ck_next, temp_k) = noise_hkdf2(&self.ck, ikm);
        self.ck.copy_from_slice(&*ck_next);
        self.cipher.initialize_key_from_ref(&temp_k);
    }

    fn encrypt_and_hash(&mut self, plaintext: &[u8]) -> Result<Vec<u8>, NoiseError> {
        let ct = self.cipher.encrypt_with_ad(&self.h, plaintext)?;
        self.mix_hash(&ct);
        Ok(ct)
    }

    fn decrypt_and_hash(&mut self, ciphertext: &[u8]) -> Result<Vec<u8>, NoiseError> {
        let pt = self.cipher.decrypt_with_ad(&self.h, ciphertext)?;
        self.mix_hash(ciphertext);
        Ok(pt)
    }

    fn split(&self) -> (NoiseCipherState, NoiseCipherState) {
        let (k1, k2) = noise_hkdf2(&self.ck, &[]);
        (
            NoiseCipherState::from_key_ref(&k1),
            NoiseCipherState::from_key_ref(&k2),
        )
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum HandshakePhase {
    InitSendMsg1,
    InitRecvMsg2,
    InitSendMsg3,
    RespRecvMsg1,
    RespSendMsg2,
    RespRecvMsg3,
    Complete,
    Failed,
}

/// Output from Initiator reading Message 2 (`<- e, ee, s, es, [payload2]`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Msg2Output {
    /// Handshake hash `h_pre2` immediately BEFORE `DecryptAndHash(payload2)`.
    pub h_pre2: [u8; 32],
    /// Responder's static X25519 public key decrypted in Msg 2.
    pub remote_static: [u8; 32],
    /// Decrypted Msg 2 payload bytes.
    pub payload: Vec<u8>,
}

/// Output from Responder reading Message 3 (`-> s, se, [payload3]`).
#[derive(Debug)]
pub struct Msg3Output {
    /// Handshake hash `h_pre3` immediately BEFORE `DecryptAndHash(payload3)`.
    pub h_pre3: [u8; 32],
    /// Initiator's static X25519 public key decrypted in Msg 3.
    pub remote_static: [u8; 32],
    /// Decrypted Msg 3 payload bytes.
    pub payload: Vec<u8>,
    /// Finalized handshake secrets and transport ciphers.
    pub result: NoiseHandshakeResult,
}

/// Finalized output of a completed `Noise_XX_25519_ChaChaPoly_SHA256` handshake.
#[derive(Zeroize, ZeroizeOnDrop)]
pub struct NoiseHandshakeResult {
    chaining_key: Zeroizing<[u8; 32]>,
    #[zeroize(skip)]
    handshake_hash: [u8; 32],
    #[zeroize(skip)]
    remote_static: [u8; 32],
    /// Transport cipher for outgoing messages (`c1` for initiator, `c2` for responder).
    pub tx_cipher: NoiseCipherState,
    /// Transport cipher for incoming messages (`c2` for initiator, `c1` for responder).
    pub rx_cipher: NoiseCipherState,
}

impl std::fmt::Debug for NoiseHandshakeResult {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("NoiseHandshakeResult")
            .field("handshake_hash", &hex::encode(self.handshake_hash))
            .field("remote_static", &hex::encode(self.remote_static))
            .finish_non_exhaustive()
    }
}

impl NoiseHandshakeResult {
    pub fn chaining_key(&self) -> &[u8; 32] {
        &self.chaining_key
    }

    pub fn handshake_hash(&self) -> &[u8; 32] {
        &self.handshake_hash
    }

    pub fn remote_static(&self) -> &[u8; 32] {
        &self.remote_static
    }

    /// Derive RFC-004 v2.1 §2.5.1 L1 session keys from final `(ck, h)`.
    pub fn derive_l1_session_keys(&self, group_id: &str, channel_generation: u64) -> L1SessionKeys {
        derive_l1_session_keys(
            &self.chaining_key,
            &self.handshake_hash,
            group_id,
            channel_generation,
        )
    }
}

/// Self-contained `Noise_XX_25519_ChaChaPoly_SHA256` handshake state machine with explicit
/// pre-payload `h_pre2` / `h_pre3` hooks.
#[derive(Zeroize, ZeroizeOnDrop)]
pub struct NoiseXxHandshake {
    symmetric: SymmetricState,
    s_priv: Zeroizing<[u8; 32]>,
    #[zeroize(skip)]
    s_pub: [u8; 32],
    e_priv: Option<Zeroizing<[u8; 32]>>,
    #[zeroize(skip)]
    e_pub: Option<[u8; 32]>,
    #[zeroize(skip)]
    rs: Option<[u8; 32]>,
    #[zeroize(skip)]
    re: Option<[u8; 32]>,
    #[zeroize(skip)]
    phase: HandshakePhase,
}

impl NoiseXxHandshake {
    /// Initialize a new Initiator state for `Noise_XX_25519_ChaChaPoly_SHA256`.
    pub fn new_initiator(mut local_static_secret: [u8; 32], prologue: &[u8]) -> Self {
        let hs = Self::new_initiator_from_ref(&local_static_secret, prologue);
        local_static_secret.zeroize();
        hs
    }

    fn new_initiator_from_ref(local_static_secret: &[u8; 32], prologue: &[u8]) -> Self {
        let mut symmetric = SymmetricState::initialize(NOISE_PROTOCOL_NAME);
        symmetric.mix_hash(prologue);
        let s_pub = x25519_public_from_secret(local_static_secret);
        let mut s_priv = Zeroizing::new([0u8; 32]);
        s_priv.copy_from_slice(local_static_secret);
        Self {
            symmetric,
            s_priv,
            s_pub,
            e_priv: None,
            e_pub: None,
            rs: None,
            re: None,
            phase: HandshakePhase::InitSendMsg1,
        }
    }

    /// Initialize a new Responder state for `Noise_XX_25519_ChaChaPoly_SHA256`.
    pub fn new_responder(mut local_static_secret: [u8; 32], prologue: &[u8]) -> Self {
        let hs = Self::new_responder_from_ref(&local_static_secret, prologue);
        local_static_secret.zeroize();
        hs
    }

    fn new_responder_from_ref(local_static_secret: &[u8; 32], prologue: &[u8]) -> Self {
        let mut symmetric = SymmetricState::initialize(NOISE_PROTOCOL_NAME);
        symmetric.mix_hash(prologue);
        let s_pub = x25519_public_from_secret(local_static_secret);
        let mut s_priv = Zeroizing::new([0u8; 32]);
        s_priv.copy_from_slice(local_static_secret);
        Self {
            symmetric,
            s_priv,
            s_pub,
            e_priv: None,
            e_pub: None,
            rs: None,
            re: None,
            phase: HandshakePhase::RespRecvMsg1,
        }
    }

    /// Initialize an Initiator with a deterministic ephemeral secret (for test vectors).
    pub fn new_initiator_with_ephemeral(
        mut local_static_secret: [u8; 32],
        mut ephemeral_secret: [u8; 32],
        prologue: &[u8],
    ) -> Self {
        let mut hs = Self::new_initiator_from_ref(&local_static_secret, prologue);
        hs.set_ephemeral_for_test_ref(&ephemeral_secret);
        local_static_secret.zeroize();
        ephemeral_secret.zeroize();
        hs
    }

    /// Initialize a Responder with a deterministic ephemeral secret (for test vectors).
    pub fn new_responder_with_ephemeral(
        mut local_static_secret: [u8; 32],
        mut ephemeral_secret: [u8; 32],
        prologue: &[u8],
    ) -> Self {
        let mut hs = Self::new_responder_from_ref(&local_static_secret, prologue);
        hs.set_ephemeral_for_test_ref(&ephemeral_secret);
        local_static_secret.zeroize();
        ephemeral_secret.zeroize();
        hs
    }

    /// Pre-configure a deterministic ephemeral keypair for test vectors.
    pub fn set_ephemeral_for_test(&mut self, mut ephemeral_secret: [u8; 32]) {
        self.set_ephemeral_for_test_ref(&ephemeral_secret);
        ephemeral_secret.zeroize();
    }

    fn set_ephemeral_for_test_ref(&mut self, ephemeral_secret: &[u8; 32]) {
        let pub_key = x25519_public_from_secret(ephemeral_secret);
        let mut e_priv = Zeroizing::new([0u8; 32]);
        e_priv.copy_from_slice(ephemeral_secret);
        self.e_priv = Some(e_priv);
        self.e_pub = Some(pub_key);
    }

    /// Current handshake transcript hash `h`.
    pub fn current_hash(&self) -> &[u8; 32] {
        &self.symmetric.h
    }

    fn ensure_local_ephemeral(&mut self) -> (Zeroizing<[u8; 32]>, [u8; 32]) {
        if let (Some(priv_k), Some(pub_k)) = (self.e_priv.as_ref(), self.e_pub) {
            return (priv_k.clone(), pub_k);
        }
        let (priv_z, pub_k) = generate_x25519_keypair();
        self.e_priv = Some(priv_z.clone());
        self.e_pub = Some(pub_k);
        (priv_z, pub_k)
    }

    fn zeroize_ephemeral(&mut self) {
        if let Some(ref mut e) = self.e_priv {
            e.zeroize();
        }
        self.e_priv = None;
    }

    fn mark_failed(&mut self) {
        self.zeroize_ephemeral();
        self.symmetric.ck.zeroize();
        self.symmetric.cipher.zeroize();
        self.phase = HandshakePhase::Failed;
    }

    /// Initiator Msg 1 (`-> e`, payload1).
    pub fn write_message_1(&mut self, payload1: &[u8]) -> Result<Vec<u8>, NoiseError> {
        if self.phase != HandshakePhase::InitSendMsg1 {
            return Err(NoiseError::InvalidState("expected InitSendMsg1"));
        }
        let (_e_priv, e_pub) = self.ensure_local_ephemeral();
        self.symmetric.mix_hash(&e_pub);
        let enc_payload = match self.symmetric.encrypt_and_hash(payload1) {
            Ok(ct) => ct,
            Err(err) => {
                self.mark_failed();
                return Err(err);
            }
        };
        let mut out = Vec::with_capacity(32 + enc_payload.len());
        out.extend_from_slice(&e_pub);
        out.extend_from_slice(&enc_payload);
        self.phase = HandshakePhase::InitRecvMsg2;
        Ok(out)
    }

    /// Responder Msg 1 (`-> e`, payload1).
    pub fn read_message_1(&mut self, msg1: &[u8]) -> Result<Vec<u8>, NoiseError> {
        if self.phase != HandshakePhase::RespRecvMsg1 {
            return Err(NoiseError::InvalidState("expected RespRecvMsg1"));
        }
        if msg1.len() < 32 {
            self.mark_failed();
            return Err(NoiseError::MessageTooShort {
                expected_min: 32,
                actual: msg1.len(),
            });
        }
        let mut re = [0u8; 32];
        re.copy_from_slice(&msg1[..32]);
        self.symmetric.mix_hash(&re);
        let payload1 = match self.symmetric.decrypt_and_hash(&msg1[32..]) {
            Ok(pt) => pt,
            Err(err) => {
                self.mark_failed();
                return Err(err);
            }
        };
        self.re = Some(re);
        self.phase = HandshakePhase::RespSendMsg2;
        Ok(payload1)
    }

    /// Responder Msg 2 (`<- e, ee, s, es, [payload2]`) with explicit pre-payload `h_pre2` hook.
    ///
    /// Processes `e, ee, s, es`, captures `h_pre2 = state.h` BEFORE `EncryptAndHash(payload2)`,
    /// invokes `payload_builder(&h_pre2)`, and encrypts/hashes the returned payload.
    pub fn write_message_2_with_hook<F>(
        &mut self,
        payload_builder: F,
    ) -> Result<(Vec<u8>, [u8; 32]), NoiseError>
    where
        F: FnOnce(&[u8; 32]) -> Result<Vec<u8>, NoiseError>,
    {
        if self.phase != HandshakePhase::RespSendMsg2 {
            return Err(NoiseError::InvalidState("expected RespSendMsg2"));
        }
        let Some(re) = self.re else {
            self.mark_failed();
            return Err(NoiseError::InvalidState("missing initiator ephemeral key"));
        };
        let (e_priv, e_pub) = self.ensure_local_ephemeral();

        // e
        self.symmetric.mix_hash(&e_pub);

        // ee: DH(e_resp, re_init)
        let dh_ee = match x25519_dh(&e_priv, &re) {
            Ok(ss) => ss,
            Err(_) => {
                self.mark_failed();
                return Err(NoiseError::LowOrderDhPoint);
            }
        };
        self.symmetric.mix_key(&*dh_ee);

        // s: EncryptAndHash(s_resp_pub)
        let enc_s = match self.symmetric.encrypt_and_hash(&self.s_pub) {
            Ok(ct) => ct,
            Err(err) => {
                self.mark_failed();
                return Err(err);
            }
        };

        // es: DH(s_resp, re_init)
        let dh_es = match x25519_dh(&self.s_priv, &re) {
            Ok(ss) => ss,
            Err(_) => {
                self.mark_failed();
                return Err(NoiseError::LowOrderDhPoint);
            }
        };
        self.symmetric.mix_key(&*dh_es);

        // Extract h_pre2 strictly BEFORE EncryptAndHash(payload2)
        let h_pre2 = self.symmetric.h;
        let payload2 = match payload_builder(&h_pre2) {
            Ok(p) => p,
            Err(err) => {
                self.mark_failed();
                return Err(err);
            }
        };

        let enc_payload2 = match self.symmetric.encrypt_and_hash(&payload2) {
            Ok(ct) => ct,
            Err(err) => {
                self.mark_failed();
                return Err(err);
            }
        };

        let mut out = Vec::with_capacity(32 + enc_s.len() + enc_payload2.len());
        out.extend_from_slice(&e_pub);
        out.extend_from_slice(&enc_s);
        out.extend_from_slice(&enc_payload2);

        self.phase = HandshakePhase::RespRecvMsg3;
        Ok((out, h_pre2))
    }

    /// Convenience wrapper for Responder Msg 2 with a static payload slice.
    pub fn write_message_2(&mut self, payload2: &[u8]) -> Result<(Vec<u8>, [u8; 32]), NoiseError> {
        self.write_message_2_with_hook(|_| Ok(payload2.to_vec()))
    }

    /// Initiator Msg 2 (`<- e, ee, s, es, [payload2]`).
    ///
    /// Extracts `h_pre2 = state.h` immediately BEFORE `DecryptAndHash(payload2)` and returns
    /// `(h_pre2, remote_static, payload2)` so the caller can verify `L1IdentityBind`.
    pub fn read_message_2(&mut self, msg2: &[u8]) -> Result<Msg2Output, NoiseError> {
        if self.phase != HandshakePhase::InitRecvMsg2 {
            return Err(NoiseError::InvalidState("expected InitRecvMsg2"));
        }
        // Minimum: 32 (e) + 48 (encrypted s + tag) + 16 (empty payload tag) = 96 bytes
        if msg2.len() < 96 {
            self.mark_failed();
            return Err(NoiseError::MessageTooShort {
                expected_min: 96,
                actual: msg2.len(),
            });
        }
        let Some(e_priv) = self.e_priv.clone() else {
            self.mark_failed();
            return Err(NoiseError::InvalidState("missing initiator ephemeral key"));
        };

        // re
        let mut re = [0u8; 32];
        re.copy_from_slice(&msg2[..32]);
        self.symmetric.mix_hash(&re);

        // ee: DH(e_init, re_resp)
        let dh_ee = match x25519_dh(&e_priv, &re) {
            Ok(ss) => ss,
            Err(_) => {
                self.mark_failed();
                return Err(NoiseError::LowOrderDhPoint);
            }
        };
        self.symmetric.mix_key(&*dh_ee);

        // rs: DecryptAndHash(msg2[32..80])
        let rs_vec = match self.symmetric.decrypt_and_hash(&msg2[32..80]) {
            Ok(pt) => pt,
            Err(err) => {
                self.mark_failed();
                return Err(err);
            }
        };
        if rs_vec.len() != 32 {
            self.mark_failed();
            return Err(NoiseError::DecryptionFailed);
        }
        let mut rs = [0u8; 32];
        rs.copy_from_slice(&rs_vec);

        // es: DH(e_init, rs_resp)
        let dh_es = match x25519_dh(&e_priv, &rs) {
            Ok(ss) => ss,
            Err(_) => {
                self.mark_failed();
                return Err(NoiseError::LowOrderDhPoint);
            }
        };
        self.symmetric.mix_key(&*dh_es);

        // Extract h_pre2 strictly BEFORE DecryptAndHash(payload2)
        let h_pre2 = self.symmetric.h;
        let payload = match self.symmetric.decrypt_and_hash(&msg2[80..]) {
            Ok(pt) => pt,
            Err(err) => {
                self.mark_failed();
                return Err(err);
            }
        };

        self.re = Some(re);
        self.rs = Some(rs);
        self.phase = HandshakePhase::InitSendMsg3;

        Ok(Msg2Output {
            h_pre2,
            remote_static: rs,
            payload,
        })
    }

    /// Initiator Msg 3 (`-> s, se, [payload3]`) with explicit pre-payload `h_pre3` hook.
    ///
    /// Processes `s, se`, captures `h_pre3 = state.h` BEFORE `EncryptAndHash(payload3)`,
    /// invokes `payload_builder(&h_pre3)`, encrypts/hashes the payload, and completes `Split()`.
    pub fn write_message_3_with_hook<F>(
        &mut self,
        payload_builder: F,
    ) -> Result<(Vec<u8>, [u8; 32], NoiseHandshakeResult), NoiseError>
    where
        F: FnOnce(&[u8; 32]) -> Result<Vec<u8>, NoiseError>,
    {
        if self.phase != HandshakePhase::InitSendMsg3 {
            return Err(NoiseError::InvalidState("expected InitSendMsg3"));
        }
        let (Some(re), Some(rs)) = (self.re, self.rs) else {
            self.mark_failed();
            return Err(NoiseError::InvalidState("missing responder keys"));
        };

        // s: EncryptAndHash(s_init_pub)
        let enc_s = match self.symmetric.encrypt_and_hash(&self.s_pub) {
            Ok(ct) => ct,
            Err(err) => {
                self.mark_failed();
                return Err(err);
            }
        };

        // se: DH(s_init, re_resp)
        let dh_se = match x25519_dh(&self.s_priv, &re) {
            Ok(ss) => ss,
            Err(_) => {
                self.mark_failed();
                return Err(NoiseError::LowOrderDhPoint);
            }
        };
        self.symmetric.mix_key(&*dh_se);

        // Extract h_pre3 strictly BEFORE EncryptAndHash(payload3)
        let h_pre3 = self.symmetric.h;
        let payload3 = match payload_builder(&h_pre3) {
            Ok(p) => p,
            Err(err) => {
                self.mark_failed();
                return Err(err);
            }
        };

        let enc_payload3 = match self.symmetric.encrypt_and_hash(&payload3) {
            Ok(ct) => ct,
            Err(err) => {
                self.mark_failed();
                return Err(err);
            }
        };

        let mut out = Vec::with_capacity(enc_s.len() + enc_payload3.len());
        out.extend_from_slice(&enc_s);
        out.extend_from_slice(&enc_payload3);

        let (c1, c2) = self.symmetric.split();
        let result = NoiseHandshakeResult {
            chaining_key: self.symmetric.ck.clone(),
            handshake_hash: self.symmetric.h,
            remote_static: rs,
            tx_cipher: c1,
            rx_cipher: c2,
        };

        self.zeroize_ephemeral();
        self.symmetric.ck.zeroize();
        self.symmetric.cipher.zeroize();
        self.phase = HandshakePhase::Complete;
        Ok((out, h_pre3, result))
    }

    /// Convenience wrapper for Initiator Msg 3 with a static payload slice.
    pub fn write_message_3(
        &mut self,
        payload3: &[u8],
    ) -> Result<(Vec<u8>, [u8; 32], NoiseHandshakeResult), NoiseError> {
        self.write_message_3_with_hook(|_| Ok(payload3.to_vec()))
    }

    /// Responder Msg 3 (`-> s, se, [payload3]`).
    ///
    /// Extracts `h_pre3 = state.h` immediately BEFORE `DecryptAndHash(payload3)`, decrypts
    /// `payload3`, and completes `Split()`.
    pub fn read_message_3(&mut self, msg3: &[u8]) -> Result<Msg3Output, NoiseError> {
        if self.phase != HandshakePhase::RespRecvMsg3 {
            return Err(NoiseError::InvalidState("expected RespRecvMsg3"));
        }
        // Minimum: 48 (encrypted s + tag) + 16 (empty payload tag) = 64 bytes
        if msg3.len() < 64 {
            self.mark_failed();
            return Err(NoiseError::MessageTooShort {
                expected_min: 64,
                actual: msg3.len(),
            });
        }
        let Some(e_priv) = self.e_priv.clone() else {
            self.mark_failed();
            return Err(NoiseError::InvalidState("missing responder ephemeral key"));
        };

        // rs: DecryptAndHash(msg3[0..48])
        let rs_vec = match self.symmetric.decrypt_and_hash(&msg3[..48]) {
            Ok(pt) => pt,
            Err(err) => {
                self.mark_failed();
                return Err(err);
            }
        };
        if rs_vec.len() != 32 {
            self.mark_failed();
            return Err(NoiseError::DecryptionFailed);
        }
        let mut rs = [0u8; 32];
        rs.copy_from_slice(&rs_vec);

        // se: DH(e_resp, rs_init)
        let dh_se = match x25519_dh(&e_priv, &rs) {
            Ok(ss) => ss,
            Err(_) => {
                self.mark_failed();
                return Err(NoiseError::LowOrderDhPoint);
            }
        };
        self.symmetric.mix_key(&*dh_se);

        // Extract h_pre3 strictly BEFORE DecryptAndHash(payload3)
        let h_pre3 = self.symmetric.h;
        let payload = match self.symmetric.decrypt_and_hash(&msg3[48..]) {
            Ok(pt) => pt,
            Err(err) => {
                self.mark_failed();
                return Err(err);
            }
        };

        let (c1, c2) = self.symmetric.split();
        let result = NoiseHandshakeResult {
            chaining_key: self.symmetric.ck.clone(),
            handshake_hash: self.symmetric.h,
            remote_static: rs,
            tx_cipher: c2,
            rx_cipher: c1,
        };

        self.rs = Some(rs);
        self.zeroize_ephemeral();
        self.symmetric.ck.zeroize();
        self.symmetric.cipher.zeroize();
        self.phase = HandshakePhase::Complete;

        Ok(Msg3Output {
            h_pre3,
            remote_static: rs,
            payload,
            result,
        })
    }
}

/// Build the RFC-004 v2.1 §2.5.1 L1 Noise prologue:
/// `Canonical("nemessixpaste-l1-v4", 1:u32_be(4), 2:group_id, 3:u64_be(channel_generation))`.
pub fn build_l1_prologue(group_id: &str, channel_generation: u64) -> Vec<u8> {
    let mut w = CanonicalWriter::new(L1_PROLOGUE_DOMAIN);
    w.write_u32_be(1, L1_PROTOCOL_VERSION)
        .expect("canonical field 1");
    w.write_str(2, group_id).expect("canonical field 2");
    w.write_u64_be(3, channel_generation)
        .expect("canonical field 3");
    w.finish()
}

/// RFC-004 v2.1 §2.5.1 `L1IdentityBind` carried inside Noise Msg 2 and Msg 3 payloads.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct L1IdentityBind {
    pub device_id: String,
    pub active_key_epoch: u64,
    pub head_hashes: Vec<String>,
    pub ed25519_sig: Vec<u8>,
}

/// Build the exact canonical signing/verification transcript for `L1IdentityBind`:
/// `Canonical("nemessixpaste-l1-bind-v4", 1:h_pre, 2:group_id, 3:device_id, 4:static_x25519_pub, 5:u64_be(channel_generation))`.
pub fn l1_identity_bind_canonical(
    h_pre: &[u8; 32],
    group_id: &str,
    device_id: &str,
    static_x25519_pub: &[u8; 32],
    channel_generation: u64,
) -> Vec<u8> {
    let mut w = CanonicalWriter::new(L1_BIND_DOMAIN);
    w.write_bytes(1, h_pre).expect("canonical field 1");
    w.write_str(2, group_id).expect("canonical field 2");
    w.write_str(3, device_id).expect("canonical field 3");
    w.write_bytes(4, static_x25519_pub)
        .expect("canonical field 4");
    w.write_u64_be(5, channel_generation)
        .expect("canonical field 5");
    w.finish()
}

/// Construct and Ed25519-sign an `L1IdentityBind` bound to `h_pre`, `group_id`,
/// `identity.kx_public()`, and `channel_generation`.
pub fn sign_l1_identity_bind(
    identity: &DeviceIdentity,
    h_pre: &[u8; 32],
    group_id: &str,
    channel_generation: u64,
    active_key_epoch: u64,
    head_hashes: Vec<String>,
) -> L1IdentityBind {
    let msg = l1_identity_bind_canonical(
        h_pre,
        group_id,
        identity.device_id(),
        identity.kx_public(),
        channel_generation,
    );
    let sig = identity.sign(&msg);
    L1IdentityBind {
        device_id: identity.device_id().to_string(),
        active_key_epoch,
        head_hashes,
        ed25519_sig: sig.to_vec(),
    }
}

/// Strictly verify an `L1IdentityBind` against:
/// 1. Self-certifying `device_id` <-> `member_sign_pub`;
/// 2. Noise static key `observed_static_x25519_pub == member_kx_pub`;
/// 3. Strict RFC 8032 Ed25519 signature over `l1_identity_bind_canonical(...)`.
///
/// Any violation returns `NoiseError::IdentityMismatch` (`401 L1_IDENTITY_MISMATCH`).
pub fn verify_l1_identity_bind(
    bind: &L1IdentityBind,
    h_pre: &[u8; 32],
    group_id: &str,
    channel_generation: u64,
    observed_static_x25519_pub: &[u8; 32],
    member_sign_pub: &[u8; 32],
    member_kx_pub: &[u8; 32],
) -> Result<(), NoiseError> {
    if !verify_device_id(&bind.device_id, member_sign_pub) {
        return Err(NoiseError::IdentityMismatch(
            "deviceId does not match member signPublicKey",
        ));
    }
    if !bool::from(observed_static_x25519_pub.ct_eq(member_kx_pub)) {
        return Err(NoiseError::IdentityMismatch(
            "Noise static X25519 public key does not match member kxPublicKey",
        ));
    }
    let sig: [u8; 64] = bind
        .ed25519_sig
        .as_slice()
        .try_into()
        .map_err(|_| NoiseError::IdentityMismatch("ed25519_sig must be exactly 64 bytes"))?;

    let msg = l1_identity_bind_canonical(
        h_pre,
        group_id,
        &bind.device_id,
        observed_static_x25519_pub,
        channel_generation,
    );
    ed25519_verify_strict(member_sign_pub, &msg, &sig)
        .map_err(|_| NoiseError::IdentityMismatch("Ed25519 signature verification failed"))
}

/// RFC-004 v2.1 §2.5.1 L1 session keys derived from final Noise `(ck, h)`.
#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct L1SessionKeys {
    pub ws_key_i2r: [u8; 32],
    pub ws_key_r2i: [u8; 32],
    pub http_master_key: [u8; 32],
    pub http_mac_key: [u8; 32],
    #[zeroize(skip)]
    pub session_id: [u8; 16],
    #[zeroize(skip)]
    pub final_handshake_hash: [u8; 32],
    #[zeroize(skip)]
    pub channel_generation: u64,
    #[zeroize(skip)]
    pub group_id: String,
}

impl std::fmt::Debug for L1SessionKeys {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("L1SessionKeys")
            .field("session_id", &hex::encode(self.session_id))
            .field("final_handshake_hash", &hex::encode(self.final_handshake_hash))
            .field("channel_generation", &self.channel_generation)
            .field("group_id", &self.group_id)
            .finish_non_exhaustive()
    }
}

/// Derive all RFC-004 v2.1 §2.5.1 L1 session keys from Noise final `(ck, h)`.
pub fn derive_l1_session_keys(
    ck: &[u8; 32],
    h: &[u8; 32],
    group_id: &str,
    channel_generation: u64,
) -> L1SessionKeys {
    let hk = Hkdf::<Sha256>::new(None, ck);

    let mut keys = L1SessionKeys {
        ws_key_i2r: [0u8; 32],
        ws_key_r2i: [0u8; 32],
        http_master_key: [0u8; 32],
        http_mac_key: [0u8; 32],
        session_id: [0u8; 16],
        final_handshake_hash: *h,
        channel_generation,
        group_id: group_id.to_string(),
    };

    hk.expand_multi_info(&[INFO_WS_I2R, h], &mut keys.ws_key_i2r)
        .expect("32-byte HKDF output");
    hk.expand_multi_info(&[INFO_WS_R2I, h], &mut keys.ws_key_r2i)
        .expect("32-byte HKDF output");
    hk.expand_multi_info(&[INFO_HTTP_MASTER, h], &mut keys.http_master_key)
        .expect("32-byte HKDF output");
    hk.expand_multi_info(&[INFO_HTTP_MAC, h], &mut keys.http_mac_key)
        .expect("32-byte HKDF output");
    hk.expand_multi_info(&[INFO_SESSION_ID, h], &mut keys.session_id)
        .expect("16-byte HKDF output");

    keys
}

/// Public key material for an authorized group member returned by a roster lookup closure.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct PeerRosterKey {
    pub sign_public: [u8; 32],
    pub kx_public: [u8; 32],
}

/// Completed L1 mutual-authenticated handshake result.
#[derive(Debug)]
pub struct L1HandshakeCompleted {
    pub session_keys: L1SessionKeys,
    pub peer_bind: L1IdentityBind,
    pub remote_static: [u8; 32],
    pub h_pre2: [u8; 32],
    pub h_pre3: [u8; 32],
}

/// High-level Initiator driver for the 3-message L1 `Noise_XX` + `L1IdentityBind` handshake.
pub struct L1HandshakeInitiator {
    handshake: NoiseXxHandshake,
    local_identity: DeviceIdentity,
    group_id: String,
    channel_generation: u64,
    active_key_epoch: u64,
    head_hashes: Vec<String>,
    verified_peer: Option<(L1IdentityBind, [u8; 32], [u8; 32])>,
}

impl L1HandshakeInitiator {
    pub fn new(
        local_identity: DeviceIdentity,
        group_id: impl Into<String>,
        channel_generation: u64,
        active_key_epoch: u64,
        head_hashes: Vec<String>,
    ) -> Self {
        let group_id = group_id.into();
        let prologue = build_l1_prologue(&group_id, channel_generation);
        let handshake = NoiseXxHandshake::new_initiator_from_ref(local_identity.kx_secret(), &prologue);
        Self {
            handshake,
            local_identity,
            group_id,
            channel_generation,
            active_key_epoch,
            head_hashes,
            verified_peer: None,
        }
    }

    pub fn new_with_ephemeral(
        local_identity: DeviceIdentity,
        mut ephemeral_secret: [u8; 32],
        group_id: impl Into<String>,
        channel_generation: u64,
        active_key_epoch: u64,
        head_hashes: Vec<String>,
    ) -> Self {
        let mut init = Self::new(
            local_identity,
            group_id,
            channel_generation,
            active_key_epoch,
            head_hashes,
        );
        init.handshake.set_ephemeral_for_test_ref(&ephemeral_secret);
        ephemeral_secret.zeroize();
        init
    }

    /// Produce Noise Msg 1 (`-> e`).
    pub fn write_msg1(&mut self) -> Result<Vec<u8>, NoiseError> {
        self.handshake.write_message_1(&[])
    }

    /// Consume Responder's Msg 2 and verify its `L1IdentityBind` against `roster_lookup`.
    pub fn read_msg2<F>(&mut self, msg2: &[u8], roster_lookup: F) -> Result<&L1IdentityBind, NoiseError>
    where
        F: FnOnce(&str) -> Option<PeerRosterKey>,
    {
        let out = self.handshake.read_message_2(msg2)?;
        let peer_bind: L1IdentityBind =
            serde_json::from_slice(&out.payload).map_err(|_| NoiseError::InvalidPayload)?;
        let peer_keys = roster_lookup(&peer_bind.device_id)
            .ok_or(NoiseError::IdentityMismatch("peer deviceId not in active roster"))?;
        verify_l1_identity_bind(
            &peer_bind,
            &out.h_pre2,
            &self.group_id,
            self.channel_generation,
            &out.remote_static,
            &peer_keys.sign_public,
            &peer_keys.kx_public,
        )?;
        self.verified_peer = Some((peer_bind, out.remote_static, out.h_pre2));
        Ok(&self.verified_peer.as_ref().expect("just set").0)
    }

    /// Produce Initiator's Msg 3 signing `L1IdentityBind` over `h_pre3`, and derive `L1SessionKeys`.
    pub fn write_msg3(&mut self) -> Result<(Vec<u8>, L1HandshakeCompleted), NoiseError> {
        let (peer_bind, remote_static, h_pre2) = self
            .verified_peer
            .take()
            .ok_or(NoiseError::InvalidState("read_msg2 must succeed before write_msg3"))?;

        let local_identity = &self.local_identity;
        let group_id = &self.group_id;
        let channel_generation = self.channel_generation;
        let active_key_epoch = self.active_key_epoch;
        let head_hashes = &self.head_hashes;

        let (msg3, h_pre3, hs_res) = self.handshake.write_message_3_with_hook(|h_pre3| {
            let bind = sign_l1_identity_bind(
                local_identity,
                h_pre3,
                group_id,
                channel_generation,
                active_key_epoch,
                head_hashes.clone(),
            );
            serde_json::to_vec(&bind).map_err(|_| NoiseError::InvalidPayload)
        })?;

        let session_keys = hs_res.derive_l1_session_keys(group_id, channel_generation);
        Ok((
            msg3,
            L1HandshakeCompleted {
                session_keys,
                peer_bind,
                remote_static,
                h_pre2,
                h_pre3,
            },
        ))
    }

    /// Combined helper: verify Msg 2 against `roster_lookup`, produce Msg 3, and derive L1 session keys.
    pub fn process_msg2_and_write_msg3<F>(
        &mut self,
        msg2: &[u8],
        roster_lookup: F,
    ) -> Result<(Vec<u8>, L1HandshakeCompleted), NoiseError>
    where
        F: FnOnce(&str) -> Option<PeerRosterKey>,
    {
        self.read_msg2(msg2, roster_lookup)?;
        self.write_msg3()
    }
}

/// High-level Responder driver for the 3-message L1 `Noise_XX` + `L1IdentityBind` handshake.
pub struct L1HandshakeResponder {
    handshake: NoiseXxHandshake,
    local_identity: DeviceIdentity,
    group_id: String,
    channel_generation: u64,
    active_key_epoch: u64,
    head_hashes: Vec<String>,
    h_pre2: Option<[u8; 32]>,
}

impl L1HandshakeResponder {
    pub fn new(
        local_identity: DeviceIdentity,
        group_id: impl Into<String>,
        channel_generation: u64,
        active_key_epoch: u64,
        head_hashes: Vec<String>,
    ) -> Self {
        let group_id = group_id.into();
        let prologue = build_l1_prologue(&group_id, channel_generation);
        let handshake = NoiseXxHandshake::new_responder_from_ref(local_identity.kx_secret(), &prologue);
        Self {
            handshake,
            local_identity,
            group_id,
            channel_generation,
            active_key_epoch,
            head_hashes,
            h_pre2: None,
        }
    }

    pub fn new_with_ephemeral(
        local_identity: DeviceIdentity,
        mut ephemeral_secret: [u8; 32],
        group_id: impl Into<String>,
        channel_generation: u64,
        active_key_epoch: u64,
        head_hashes: Vec<String>,
    ) -> Self {
        let mut resp = Self::new(
            local_identity,
            group_id,
            channel_generation,
            active_key_epoch,
            head_hashes,
        );
        resp.handshake.set_ephemeral_for_test_ref(&ephemeral_secret);
        ephemeral_secret.zeroize();
        resp
    }

    /// Consume Initiator's Msg 1 and emit Msg 2 with Responder's `L1IdentityBind` bound to `h_pre2`.
    pub fn process_msg1_and_write_msg2(&mut self, msg1: &[u8]) -> Result<Vec<u8>, NoiseError> {
        let _ = self.handshake.read_message_1(msg1)?;

        let local_identity = &self.local_identity;
        let group_id = &self.group_id;
        let channel_generation = self.channel_generation;
        let active_key_epoch = self.active_key_epoch;
        let head_hashes = &self.head_hashes;

        let (msg2, h_pre2) = self.handshake.write_message_2_with_hook(|h_pre2| {
            let bind = sign_l1_identity_bind(
                local_identity,
                h_pre2,
                group_id,
                channel_generation,
                active_key_epoch,
                head_hashes.clone(),
            );
            serde_json::to_vec(&bind).map_err(|_| NoiseError::InvalidPayload)
        })?;
        self.h_pre2 = Some(h_pre2);
        Ok(msg2)
    }

    /// Consume Initiator's Msg 3, verify `L1IdentityBind` against `roster_lookup`, and derive L1 session keys.
    pub fn process_msg3<F>(
        &mut self,
        msg3: &[u8],
        roster_lookup: F,
    ) -> Result<L1HandshakeCompleted, NoiseError>
    where
        F: FnOnce(&str) -> Option<PeerRosterKey>,
    {
        let h_pre2 = self
            .h_pre2
            .ok_or(NoiseError::InvalidState("process_msg1_and_write_msg2 must run first"))?;
        let out = self.handshake.read_message_3(msg3)?;
        let peer_bind: L1IdentityBind =
            serde_json::from_slice(&out.payload).map_err(|_| NoiseError::InvalidPayload)?;
        let peer_keys = roster_lookup(&peer_bind.device_id)
            .ok_or(NoiseError::IdentityMismatch("peer deviceId not in active roster"))?;
        verify_l1_identity_bind(
            &peer_bind,
            &out.h_pre3,
            &self.group_id,
            self.channel_generation,
            &out.remote_static,
            &peer_keys.sign_public,
            &peer_keys.kx_public,
        )?;
        let session_keys = out
            .result
            .derive_l1_session_keys(&self.group_id, self.channel_generation);
        Ok(L1HandshakeCompleted {
            session_keys,
            peer_bind,
            remote_static: out.remote_static,
            h_pre2,
            h_pre3: out.h_pre3,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn decode_hex_32(s: &str) -> [u8; 32] {
        hex::decode(s).unwrap().try_into().unwrap()
    }

    /// Official Noise Protocol Framework Revision 34 test vector (`cacophony.txt` / `snow`)
    /// for `Noise_XX_25519_ChaChaPoly_SHA256`.
    #[test]
    fn official_cacophony_noise_xx_25519_chachapoly_sha256_vector() {
        let prologue = hex::decode("4a6f686e2047616c74").unwrap(); // "John Galt"
        let init_static =
            decode_hex_32("e61ef9919cde45dd5f82166404bd08e38bceb5dfdfded0a34c8df7ed542214d1");
        let init_ephemeral =
            decode_hex_32("893e28b9dc6ca8d611ab664754b8ceb7bac5117349a4439a6b0569da977c464a");
        let resp_static =
            decode_hex_32("4a3acbfdb163dec651dfa3194dece676d437029c62a408b4c5ea9114246e4893");
        let resp_ephemeral =
            decode_hex_32("bbdb4cdbd309f1a1f2e1456967fe288cadd6f712d65dc7b7793d5e63da6b375b");
        let expected_handshake_hash =
            decode_hex_32("c8e5f64e846193be2a834104c2a009868d6c9f3bd3c186299888b488b2f1f58e");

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
        let c4 = hex::decode(
            "3e40f15f6f3a46ae446b253bf8b1d9ffb6ed9b174d272328ff91a7e2e5c79c07f5",
        )
        .unwrap();

        let p5 = hex::decode("457567656e2042f6686d20766f6e2042617765726b").unwrap();
        let c5 = hex::decode(
            "eb3f3515110702e047a6c9da4478b6ead94873c11c0f2d710ddb3f09fce024b3a58502ae3f",
        )
        .unwrap();

        let mut initiator =
            NoiseXxHandshake::new_initiator_with_ephemeral(init_static, init_ephemeral, &prologue);
        let mut responder =
            NoiseXxHandshake::new_responder_with_ephemeral(resp_static, resp_ephemeral, &prologue);

        // Message 1: I -> R
        let msg1 = initiator.write_message_1(&p0).unwrap();
        assert_eq!(msg1, c0);
        let recv_p0 = responder.read_message_1(&msg1).unwrap();
        assert_eq!(recv_p0, p0);

        // Message 2: R -> I
        let (msg2, resp_h_pre2) = responder.write_message_2(&p1).unwrap();
        assert_eq!(msg2, c1);
        let msg2_out = initiator.read_message_2(&msg2).unwrap();
        assert_eq!(msg2_out.payload, p1);
        assert_eq!(msg2_out.h_pre2, resp_h_pre2);
        assert_eq!(
            msg2_out.remote_static,
            x25519_public_from_secret(&resp_static)
        );

        // Message 3: I -> R
        let (msg3, init_h_pre3, mut init_res) = initiator.write_message_3(&p2).unwrap();
        assert_eq!(msg3, c2);
        let mut msg3_out = responder.read_message_3(&msg3).unwrap();
        assert_eq!(msg3_out.payload, p2);
        assert_eq!(msg3_out.h_pre3, init_h_pre3);
        assert_eq!(
            msg3_out.remote_static,
            x25519_public_from_secret(&init_static)
        );

        // Final handshake hash & chaining key match official vector
        assert_eq!(*init_res.handshake_hash(), expected_handshake_hash);
        assert_eq!(*msg3_out.result.handshake_hash(), expected_handshake_hash);
        assert_eq!(init_res.chaining_key(), msg3_out.result.chaining_key());

        // Transport messages alternate direction after Msg 3 (I->R):
        // index 3: R -> I (c2, n=0), index 4: I -> R (c1, n=0), index 5: R -> I (c2, n=1)
        let t3 = msg3_out.result.tx_cipher.encrypt_with_ad(&[], &p3).unwrap();
        assert_eq!(t3, c3);
        assert_eq!(init_res.rx_cipher.decrypt_with_ad(&[], &t3).unwrap(), p3);

        let t4 = init_res.tx_cipher.encrypt_with_ad(&[], &p4).unwrap();
        assert_eq!(t4, c4);
        assert_eq!(msg3_out.result.rx_cipher.decrypt_with_ad(&[], &t4).unwrap(), p4);

        let t5 = msg3_out.result.tx_cipher.encrypt_with_ad(&[], &p5).unwrap();
        assert_eq!(t5, c5);
        assert_eq!(init_res.rx_cipher.decrypt_with_ad(&[], &t5).unwrap(), p5);
    }

    #[test]
    fn full_l1_identity_bind_handshake_roundtrip_and_key_agreement() {
        let alice = DeviceIdentity::from_seeds([0x11; 32], [0x22; 32]);
        let bob = DeviceIdentity::from_seeds([0x33; 32], [0x44; 32]);
        let group_id = "npg_aaaaaaaaaaaaaaaaaaaaaaaaaa";
        let channel_gen = 7u64;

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

        let mut init = L1HandshakeInitiator::new(
            alice.clone(),
            group_id,
            channel_gen,
            4,
            vec!["head_a".to_string()],
        );
        let mut resp = L1HandshakeResponder::new(
            bob.clone(),
            group_id,
            channel_gen,
            4,
            vec!["head_b".to_string()],
        );

        let msg1 = init.write_msg1().unwrap();
        let msg2 = resp.process_msg1_and_write_msg2(&msg1).unwrap();
        let (msg3, init_done) = init
            .process_msg2_and_write_msg3(&msg2, roster_lookup)
            .unwrap();
        let resp_done = resp.process_msg3(&msg3, roster_lookup).unwrap();

        assert_eq!(init_done.h_pre2, resp_done.h_pre2);
        assert_eq!(init_done.h_pre3, resp_done.h_pre3);
        assert_ne!(init_done.h_pre2, init_done.h_pre3);
        assert_eq!(init_done.peer_bind.device_id, bob.device_id());
        assert_eq!(resp_done.peer_bind.device_id, alice.device_id());

        let ik = &init_done.session_keys;
        let rk = &resp_done.session_keys;
        assert_eq!(ik.ws_key_i2r, rk.ws_key_i2r);
        assert_eq!(ik.ws_key_r2i, rk.ws_key_r2i);
        assert_eq!(ik.http_master_key, rk.http_master_key);
        assert_eq!(ik.http_mac_key, rk.http_mac_key);
        assert_eq!(ik.session_id, rk.session_id);
        assert_eq!(ik.final_handshake_hash, rk.final_handshake_hash);
        assert_ne!(ik.ws_key_i2r, ik.ws_key_r2i);
    }

    #[test]
    fn identity_bind_rejects_tampered_h_pre_kx_gen_and_forged_sig() {
        let alice = DeviceIdentity::from_seeds([0xA1; 32], [0xA2; 32]);
        let mallory = DeviceIdentity::from_seeds([0xB1; 32], [0xB2; 32]);
        let group_id = "npg_testgroup1234567890123456";
        let h_pre = [0x5Au8; 32];
        let channel_gen = 42u64;

        let valid_bind = sign_l1_identity_bind(&alice, &h_pre, group_id, channel_gen, 3, vec![]);
        assert!(verify_l1_identity_bind(
            &valid_bind,
            &h_pre,
            group_id,
            channel_gen,
            alice.kx_public(),
            alice.sign_public(),
            alice.kx_public()
        )
        .is_ok());

        // 1. Tampered h_pre
        let mut bad_h_pre = h_pre;
        bad_h_pre[0] ^= 0x01;
        assert!(matches!(
            verify_l1_identity_bind(
                &valid_bind,
                &bad_h_pre,
                group_id,
                channel_gen,
                alice.kx_public(),
                alice.sign_public(),
                alice.kx_public()
            ),
            Err(NoiseError::IdentityMismatch(_))
        ));

        // 2. Mismatched kx_public (MITM / substituted static key)
        assert!(matches!(
            verify_l1_identity_bind(
                &valid_bind,
                &h_pre,
                group_id,
                channel_gen,
                mallory.kx_public(),
                alice.sign_public(),
                alice.kx_public()
            ),
            Err(NoiseError::IdentityMismatch(_))
        ));

        // 3. Mismatched channel_generation
        assert!(matches!(
            verify_l1_identity_bind(
                &valid_bind,
                &h_pre,
                group_id,
                channel_gen + 1,
                alice.kx_public(),
                alice.sign_public(),
                alice.kx_public()
            ),
            Err(NoiseError::IdentityMismatch(_))
        ));

        // 4. Forged Ed25519 signature (signed by Mallory claiming to be Alice)
        let mut forged = valid_bind.clone();
        forged.ed25519_sig[0] ^= 0xFF;
        assert!(matches!(
            verify_l1_identity_bind(
                &forged,
                &h_pre,
                group_id,
                channel_gen,
                alice.kx_public(),
                alice.sign_public(),
                alice.kx_public()
            ),
            Err(NoiseError::IdentityMismatch(_))
        ));

        // 5. DeviceId / signPublicKey mismatch
        assert!(matches!(
            verify_l1_identity_bind(
                &valid_bind,
                &h_pre,
                group_id,
                channel_gen,
                alice.kx_public(),
                mallory.sign_public(),
                alice.kx_public()
            ),
            Err(NoiseError::IdentityMismatch(_))
        ));
    }

    #[test]
    fn handshake_rejects_channel_generation_mismatch_and_tampered_h_pre2_h_pre3() {
        let alice = DeviceIdentity::from_seeds([0x51; 32], [0x52; 32]);
        let bob = DeviceIdentity::from_seeds([0x61; 32], [0x62; 32]);
        let group_id = "npg_bbbbbbbbbbbbbbbbbbbbbbbbbb";

        // Channel generation mismatch causes prologue mismatch -> Msg 2 decryption fails
        let mut init_gen1 = L1HandshakeInitiator::new(alice.clone(), group_id, 1, 1, vec![]);
        let mut resp_gen2 = L1HandshakeResponder::new(bob.clone(), group_id, 2, 1, vec![]);
        let msg1 = init_gen1.write_msg1().unwrap();
        let msg2 = resp_gen2.process_msg1_and_write_msg2(&msg1).unwrap();
        let err = init_gen1
            .read_msg2(&msg2, |_| {
                Some(PeerRosterKey {
                    sign_public: *bob.sign_public(),
                    kx_public: *bob.kx_public(),
                })
            })
            .unwrap_err();
        assert_eq!(err, NoiseError::DecryptionFailed);

        // Low-level handshake where responder signs wrong h_pre2 -> Initiator rejects with IdentityMismatch
        let prologue = build_l1_prologue(group_id, 5);
        let mut raw_init = NoiseXxHandshake::new_initiator(*alice.kx_secret(), &prologue);
        let mut raw_resp = NoiseXxHandshake::new_responder(*bob.kx_secret(), &prologue);
        let m1 = raw_init.write_message_1(&[]).unwrap();
        raw_resp.read_message_1(&m1).unwrap();
        let (m2, _) = raw_resp
            .write_message_2_with_hook(|h_pre2| {
                let mut wrong = *h_pre2;
                wrong[31] ^= 0x01;
                let bad_bind = sign_l1_identity_bind(&bob, &wrong, group_id, 5, 1, vec![]);
                Ok(serde_json::to_vec(&bad_bind).unwrap())
            })
            .unwrap();
        let m2_out = raw_init.read_message_2(&m2).unwrap();
        let parsed: L1IdentityBind = serde_json::from_slice(&m2_out.payload).unwrap();
        assert!(matches!(
            verify_l1_identity_bind(
                &parsed,
                &m2_out.h_pre2,
                group_id,
                5,
                &m2_out.remote_static,
                bob.sign_public(),
                bob.kx_public()
            ),
            Err(NoiseError::IdentityMismatch(_))
        ));

        // Low-level handshake where initiator signs wrong h_pre3 -> Responder rejects with IdentityMismatch
        let mut raw_init2 = NoiseXxHandshake::new_initiator(*alice.kx_secret(), &prologue);
        let mut raw_resp2 = NoiseXxHandshake::new_responder(*bob.kx_secret(), &prologue);
        let m1b = raw_init2.write_message_1(&[]).unwrap();
        raw_resp2.read_message_1(&m1b).unwrap();
        let (m2b, _) = raw_resp2
            .write_message_2_with_hook(|h_pre2| {
                let good_bind = sign_l1_identity_bind(&bob, h_pre2, group_id, 5, 1, vec![]);
                Ok(serde_json::to_vec(&good_bind).unwrap())
            })
            .unwrap();
        let _ = raw_init2.read_message_2(&m2b).unwrap();
        let (m3b, _, _) = raw_init2
            .write_message_3_with_hook(|h_pre3| {
                let mut wrong = *h_pre3;
                wrong[0] ^= 0x80;
                let bad_bind = sign_l1_identity_bind(&alice, &wrong, group_id, 5, 1, vec![]);
                Ok(serde_json::to_vec(&bad_bind).unwrap())
            })
            .unwrap();
        let m3_out = raw_resp2.read_message_3(&m3b).unwrap();
        let parsed3: L1IdentityBind = serde_json::from_slice(&m3_out.payload).unwrap();
        assert!(matches!(
            verify_l1_identity_bind(
                &parsed3,
                &m3_out.h_pre3,
                group_id,
                5,
                &m3_out.remote_static,
                alice.sign_public(),
                alice.kx_public()
            ),
            Err(NoiseError::IdentityMismatch(_))
        ));
    }

    #[test]
    fn handshake_rejects_low_order_ephemeral_point() {
        let alice = DeviceIdentity::from_seeds([0x71; 32], [0x72; 32]);
        let bob = DeviceIdentity::from_seeds([0x81; 32], [0x82; 32]);
        let mut resp = NoiseXxHandshake::new_responder(*bob.kx_secret(), b"prologue");
        // Craft Msg 1 with all-zero 32-byte ephemeral public key
        let bad_msg1 = vec![0u8; 32];
        resp.read_message_1(&bad_msg1).unwrap();
        assert_eq!(resp.write_message_2(&[]).unwrap_err(), NoiseError::LowOrderDhPoint);
        let _ = alice;
    }
}

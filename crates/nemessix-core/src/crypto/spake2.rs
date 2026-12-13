//! Pure-Rust RFC 9382 SPAKE2-P256, Pairing v4 Key Schedule, `HelloAck` & `JoinIntent`
//! signatures, signed `npp4://v4/...` Invite URI codec, and `EphemeralTokenStateMachine`
//! (RFC-004 v2.1 §2.3.1, §4.3, §4.3.1, §4.4, R2-AG-06).

use base64::engine::general_purpose::URL_SAFE_NO_PAD;
use base64::Engine;
use chacha20poly1305::aead::{Aead, Payload};
use chacha20poly1305::{ChaCha20Poly1305, KeyInit, Nonce};
use hkdf::Hkdf;
use hmac::{Hmac, Mac};
use p256::elliptic_curve::sec1::{FromEncodedPoint, ToEncodedPoint};
use p256::elliptic_curve::{Field, Group, PrimeField};
use p256::{AffinePoint, EncodedPoint, FieldBytes, ProjectivePoint, Scalar};
use rand_core::{OsRng, RngCore};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

use crate::canonical::{sha256_bytes, CanonicalError, CanonicalReader, CanonicalWriter};
use crate::crypto::identity::{ed25519_sign, ed25519_verify_strict, verify_device_id};

type HmacSha256 = Hmac<Sha256>;

/// RFC 9382 §4 P-256 compressed SEC1 generator point `M`.
/// Hex: `02886e2f97ace46e55ba9dd7242579f2993b64e16ef3dcab95afd497333d8fa12f`.
pub const RFC9382_P256_M_COMPRESSED: [u8; 33] = [
    0x02, 0x88, 0x6e, 0x2f, 0x97, 0xac, 0xe4, 0x6e, 0x55, 0xba, 0x9d, 0xd7, 0x24, 0x25, 0x79, 0xf2,
    0x99, 0x3b, 0x64, 0xe1, 0x6e, 0xf3, 0xdc, 0xab, 0x95, 0xaf, 0xd4, 0x97, 0x33, 0x3d, 0x8f, 0xa1,
    0x2f,
];

/// RFC 9382 §4 P-256 compressed SEC1 generator point `N`.
/// Hex: `03d8bbd6c639c62937b04d997f38c3770719c629d7014d49a24b4f98baa1292b49`.
pub const RFC9382_P256_N_COMPRESSED: [u8; 33] = [
    0x03, 0xd8, 0xbb, 0xd6, 0xc6, 0x39, 0xc6, 0x29, 0x37, 0xb0, 0x4d, 0x99, 0x7f, 0x38, 0xc3, 0x77,
    0x07, 0x19, 0xc6, 0x29, 0xd7, 0x01, 0x4d, 0x49, 0xa2, 0x4b, 0x4f, 0x98, 0xba, 0xa1, 0x29, 0x2b,
    0x49,
];

pub const SPAKE2_W_SALT_PREFIX: &[u8] = b"np-v4-w";
pub const SPAKE2_W_HKDF_INFO: &[u8] = b"NemessixPaste-v4-SPAKE2-w";
pub const CONFIRM_INITIATOR_INFO: &[u8] = b"nemessixpaste-v4-spake2-confirm-initiator";
pub const CONFIRM_ACCEPTOR_INFO: &[u8] = b"nemessixpaste-v4-spake2-confirm-acceptor";
pub const HANDSHAKE_AEAD_INFO: &[u8] = b"nemessixpaste-v4-spake2-handshake-aead";
pub const COMMIT_RECEIPT_INFO: &[u8] = b"nemessixpaste-v4-spake2-commit-receipt";

pub const PAIR_ACK_DOMAIN: &str = "np-v4-pair-ack";
pub const PAIR_CTX_DOMAIN: &str = "np-v4-pair-ctx";
pub const PAIR_PROV_DOMAIN: &str = "np-v4-pair-prov";
pub const HELLO_ACK_DOMAIN: &str = "np-v4-hello-ack";
pub const JOIN_INTENT_DOMAIN: &str = "NemessixPaste-JoinIntent-v4";
pub const INVITE_SIG_DOMAIN: &str = "np-v4-invite-sig";
pub const INVITE_URI_BIN_DOMAIN: &str = "np-v4-invite-uri-bin";
pub const INVITE_TOKEN_COMMITMENT_PREFIX: &[u8] = b"np-v4-invite-tok";

pub const INVITE_URI_PREFIX: &str = "npp4://v4/";
pub const INVITE_URI_REDACTED: &str = "npp4://v4/<REDACTED>";

pub const DEVICE_CONTEXT_NONCE: [u8; 12] = [0x01, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];
pub const PROVISION_ENVELOPE_NONCE: [u8; 12] = [0x02, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0];

pub const PROTOCOL_VERSION_V4: u32 = 4;
pub const DEFAULT_APPROVAL_TIMEOUT_MS: u64 = 60_000;
pub const DEFAULT_TOKEN_TTL_MS: u64 = 180_000;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Spake2Error {
    ZeroScalar,
    ZeroPasswordScalar,
    InvalidPointEncoding,
    PointNotOnCurve,
    IdentityPoint,
    ConfirmationFailed,
    ReceiptMacFailed,
    AeadFailed,
    SignatureVerificationFailed,
    DeviceIdMismatch,
    UnsupportedProtocolVersion(u32),
    Canonical(CanonicalError),
    InvalidInviteUri(&'static str),
    InviteExpired,
    JoinIntentExpired,
    JoinIntentSessionMismatch(&'static str),
    TokenCommitmentMismatch,
    InvalidJoinMode(String),
    InvalidFieldLength {
        field: &'static str,
        expected: usize,
        actual: usize,
    },
}

impl std::fmt::Display for Spake2Error {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::ZeroScalar => write!(f, "SPAKE2 ephemeral scalar must be non-zero"),
            Self::ZeroPasswordScalar => write!(f, "SPAKE2 derived password scalar w must be non-zero"),
            Self::InvalidPointEncoding => {
                write!(f, "expected 65-byte uncompressed SEC1 P-256 point (0x04 || X || Y)")
            }
            Self::PointNotOnCurve => write!(f, "SEC1 point is not on P-256 curve"),
            Self::IdentityPoint => write!(f, "SPAKE2 rejected identity (point at infinity)"),
            Self::ConfirmationFailed => write!(f, "SPAKE2 key confirmation MAC mismatch"),
            Self::ReceiptMacFailed => write!(f, "SPAKE2 commit receipt MAC mismatch"),
            Self::AeadFailed => write!(f, "SPAKE2 handshake AEAD encryption/decryption failed"),
            Self::SignatureVerificationFailed => {
                write!(f, "Ed25519 signature verification failed")
            }
            Self::DeviceIdMismatch => {
                write!(f, "deviceId does not match self-certifying Ed25519 public key")
            }
            Self::UnsupportedProtocolVersion(v) => {
                write!(f, "unsupported protocol version: expected 4, got {v}")
            }
            Self::Canonical(e) => write!(f, "canonical encoding error: {e}"),
            Self::InvalidInviteUri(msg) => write!(f, "invalid npp4://v4/ invite URI: {msg}"),
            Self::InviteExpired => write!(f, "signed invite has expired"),
            Self::JoinIntentExpired => write!(f, "JoinIntent has expired"),
            Self::JoinIntentSessionMismatch(field) => {
                write!(f, "JoinIntent live pairing session mismatch: {field}")
            }
            Self::TokenCommitmentMismatch => {
                write!(f, "invite token commitment does not match joinMode/ephemeralJoinToken")
            }
            Self::InvalidJoinMode(m) => write!(f, "unknown joinMode: {m:?}"),
            Self::InvalidFieldLength {
                field,
                expected,
                actual,
            } => write!(
                f,
                "invalid length for field {field}: expected {expected} bytes, got {actual}"
            ),
        }
    }
}

impl std::error::Error for Spake2Error {}

impl From<CanonicalError> for Spake2Error {
    fn from(value: CanonicalError) -> Self {
        Self::Canonical(value)
    }
}

/// Exact big-endian 48-byte unsigned integer modulo P-256 curve order `n` (zero bias, constant time).
///
/// Splits the 384-bit big-endian integer `X` into two 192-bit halves `hi = X >> 192` and
/// `lo = X mod 2^192`. Since `2^192 < n_P256`, both `hi`, `lo`, and `2^192` are strictly
/// canonical `p256::Scalar` values, so `hi * 2^192 + lo` computes `OS2IP(bytes) mod n_P256`
/// identically to full multiprecision division without branches or bias.
pub fn reduce_wide_48_mod_n(bytes: &[u8; 48]) -> Scalar {
    let mut hi_buf = Zeroizing::new([0u8; 32]);
    let mut lo_buf = Zeroizing::new([0u8; 32]);
    hi_buf[8..32].copy_from_slice(&bytes[0..24]);
    lo_buf[8..32].copy_from_slice(&bytes[24..48]);

    let mut shift_buf = [0u8; 32];
    // Byte index 7 = 0x01 in 32-byte big-endian is 2^(24 * 8) = 2^192 < n_P256.
    shift_buf[7] = 1;

    let hi = Option::<Scalar>::from(Scalar::from_repr(*FieldBytes::from_slice(&*hi_buf)))
        .expect("192-bit value is strictly less than P-256 curve order n");
    let lo = Option::<Scalar>::from(Scalar::from_repr(*FieldBytes::from_slice(&*lo_buf)))
        .expect("192-bit value is strictly less than P-256 curve order n");
    let shift_192 = Option::<Scalar>::from(Scalar::from_repr(*FieldBytes::from_slice(&shift_buf)))
        .expect("2^192 is strictly less than P-256 curve order n");

    hi * shift_192 + lo
}

/// Derive SPAKE2 scalar `w` per RFC-004 v2.1 §4.3.1:
/// - `salt = SHA-256(b"np-v4-w" || session_id[16] || a_device_id.as_bytes())`
/// - `okm48 = HKDF-SHA256(salt, ikm = secret_input, info = b"NemessixPaste-v4-SPAKE2-w", L = 48)`
/// - `w = OS2IP(okm48) mod n_P256`
///
/// Rejects `w == 0` with `Spake2Error::ZeroPasswordScalar`.
pub fn derive_spake2_w(
    secret_input: &[u8],
    session_id: &[u8; 16],
    a_device_id: &str,
) -> Result<Scalar, Spake2Error> {
    let mut hasher = Sha256::new();
    hasher.update(SPAKE2_W_SALT_PREFIX);
    hasher.update(session_id);
    hasher.update(a_device_id.as_bytes());
    let salt: [u8; 32] = hasher.finalize().into();

    let hk = Hkdf::<Sha256>::new(Some(&salt), secret_input);
    let mut okm48 = Zeroizing::new([0u8; 48]);
    hk.expand(SPAKE2_W_HKDF_INFO, &mut *okm48)
        .expect("48-byte HKDF-SHA256 output is always valid");

    let w = reduce_wide_48_mod_n(&okm48);
    if bool::from(w.is_zero()) {
        return Err(Spake2Error::ZeroPasswordScalar);
    }
    Ok(w)
}

/// Decode RFC 9382 §4 P-256 generator point `M`.
pub fn generator_m() -> ProjectivePoint {
    decode_compressed_generator(&RFC9382_P256_M_COMPRESSED)
}

/// Decode RFC 9382 §4 P-256 generator point `N`.
pub fn generator_n() -> ProjectivePoint {
    decode_compressed_generator(&RFC9382_P256_N_COMPRESSED)
}

fn decode_compressed_generator(sec1_compressed: &[u8; 33]) -> ProjectivePoint {
    let ep = EncodedPoint::from_bytes(sec1_compressed)
        .expect("hardcoded RFC 9382 generator must be valid SEC1");
    let affine = Option::<AffinePoint>::from(AffinePoint::from_encoded_point(&ep))
        .expect("hardcoded RFC 9382 generator must lie on P-256");
    let point = ProjectivePoint::from(affine);
    assert!(
        !bool::from(point.is_identity()),
        "RFC 9382 generator cannot be identity"
    );
    point
}

fn generate_nonzero_scalar() -> Scalar {
    let mut wide = Zeroizing::new([0u8; 48]);
    loop {
        OsRng.fill_bytes(&mut *wide);
        let s = reduce_wide_48_mod_n(&wide);
        if !bool::from(s.is_zero()) {
            return s;
        }
    }
}

fn encode_uncompressed_point(point: &ProjectivePoint) -> Result<[u8; 65], Spake2Error> {
    if bool::from(point.is_identity()) {
        return Err(Spake2Error::IdentityPoint);
    }
    let encoded = point.to_affine().to_encoded_point(false);
    let bytes = encoded.as_bytes();
    if bytes.len() != 65 || bytes[0] != 0x04 {
        return Err(Spake2Error::InvalidPointEncoding);
    }
    let mut out = [0u8; 65];
    out.copy_from_slice(bytes);
    Ok(out)
}

fn decode_uncompressed_point(bytes: &[u8]) -> Result<ProjectivePoint, Spake2Error> {
    if bytes.len() != 65 || bytes[0] != 0x04 {
        return Err(Spake2Error::InvalidPointEncoding);
    }
    let ep = EncodedPoint::from_bytes(bytes).map_err(|_| Spake2Error::InvalidPointEncoding)?;
    let affine = Option::<AffinePoint>::from(AffinePoint::from_encoded_point(&ep))
        .ok_or(Spake2Error::PointNotOnCurve)?;
    let point = ProjectivePoint::from(affine);
    if bool::from(point.is_identity()) {
        return Err(Spake2Error::IdentityPoint);
    }
    Ok(point)
}

/// Build the RFC 9382 §3.3 transcript `TT`:
/// `u64_le(len(id_a)) || id_a || u64_le(len(id_b)) || id_b || u64_le(len(pA)) || pA ||
///  u64_le(len(pB)) || pB || u64_le(len(K)) || K || u64_le(len(w_bytes)) || w_bytes`
pub fn build_rfc9382_transcript(
    id_a: &[u8],
    id_b: &[u8],
    pa: &[u8],
    pb: &[u8],
    k: &[u8],
    w_bytes: &[u8],
) -> Vec<u8> {
    let total = 6 * 8 + id_a.len() + id_b.len() + pa.len() + pb.len() + k.len() + w_bytes.len();
    let mut out = Vec::with_capacity(total);
    for field in [id_a, id_b, pa, pb, k, w_bytes] {
        out.extend_from_slice(&(field.len() as u64).to_le_bytes());
        out.extend_from_slice(field);
    }
    out
}

fn hkdf_expand_32(salt: &[u8], ikm: &[u8], info: &[u8]) -> [u8; 32] {
    let hk = Hkdf::<Sha256>::new(Some(salt), ikm);
    let mut out = [0u8; 32];
    hk.expand(info, &mut out)
        .expect("32-byte HKDF-SHA256 output is always valid");
    out
}

fn hmac_sha256_32(key: &[u8; 32], data: &[u8]) -> [u8; 32] {
    let mut mac = <HmacSha256 as Mac>::new_from_slice(key)
        .expect("HMAC-SHA256 accepts any key length");
    mac.update(data);
    mac.finalize().into_bytes().into()
}

fn canonical_pair_binding(domain: &str, session_id: &[u8; 16], transcript_hash: &[u8; 32]) -> Vec<u8> {
    let mut w = CanonicalWriter::new(domain);
    w.write_bytes(1, session_id)
        .expect("fixed 16-byte session_id fits u32");
    w.write_bytes(2, transcript_hash)
        .expect("fixed 32-byte transcript_hash fits u32");
    w.finish()
}

/// Derived Pairing v4 SPAKE2 session keys & MACs (§4.3.1).
/// All secret keys are automatically zeroized on drop.
#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct Spake2SessionKeys {
    spake_transcript_hash: [u8; 32],
    ke: [u8; 16],
    ka: [u8; 16],
    confirm_b_key: [u8; 32],
    confirm_a_key: [u8; 32],
    confirm_b: [u8; 32],
    confirm_a: [u8; 32],
    handshake_aead: [u8; 32],
    receipt_key: [u8; 32],
    receipt_mac: [u8; 32],
}

impl std::fmt::Debug for Spake2SessionKeys {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Spake2SessionKeys")
            .field("spake_transcript_hash", &hex::encode(self.spake_transcript_hash))
            .finish_non_exhaustive()
    }
}

impl Spake2SessionKeys {
    /// Derive the full RFC-004 v2.1 §4.3.1 key schedule from the RFC 9382 transcript `TT`
    /// and `session_id`.
    pub fn derive_from_transcript(session_id: &[u8; 16], transcript: &[u8]) -> Self {
        let spake_transcript_hash = sha256_bytes(transcript);
        let mut ke = [0u8; 16];
        let mut ka = [0u8; 16];
        ke.copy_from_slice(&spake_transcript_hash[0..16]);
        ka.copy_from_slice(&spake_transcript_hash[16..32]);

        let confirm_b_key = hkdf_expand_32(&spake_transcript_hash, &ka, CONFIRM_INITIATOR_INFO);
        let confirm_a_key = hkdf_expand_32(&spake_transcript_hash, &ka, CONFIRM_ACCEPTOR_INFO);
        let confirm_b = hmac_sha256_32(&confirm_b_key, &spake_transcript_hash);
        let confirm_a = hmac_sha256_32(&confirm_a_key, &spake_transcript_hash);

        let handshake_aead = hkdf_expand_32(&spake_transcript_hash, &ke, HANDSHAKE_AEAD_INFO);
        let receipt_key = hkdf_expand_32(&spake_transcript_hash, &ke, COMMIT_RECEIPT_INFO);
        let ack_preimage = canonical_pair_binding(PAIR_ACK_DOMAIN, session_id, &spake_transcript_hash);
        let receipt_mac = hmac_sha256_32(&receipt_key, &ack_preimage);

        Self {
            spake_transcript_hash,
            ke,
            ka,
            confirm_b_key,
            confirm_a_key,
            confirm_b,
            confirm_a,
            handshake_aead,
            receipt_key,
            receipt_mac,
        }
    }

    pub fn spake_transcript_hash(&self) -> &[u8; 32] {
        &self.spake_transcript_hash
    }

    pub fn ke(&self) -> &[u8; 16] {
        &self.ke
    }

    pub fn ka(&self) -> &[u8; 16] {
        &self.ka
    }

    pub fn confirm_b_key(&self) -> &[u8; 32] {
        &self.confirm_b_key
    }

    pub fn confirm_a_key(&self) -> &[u8; 32] {
        &self.confirm_a_key
    }

    pub fn confirm_b(&self) -> &[u8; 32] {
        &self.confirm_b
    }

    pub fn confirm_a(&self) -> &[u8; 32] {
        &self.confirm_a
    }

    pub fn handshake_aead_key(&self) -> &[u8; 32] {
        &self.handshake_aead
    }

    pub fn receipt_key(&self) -> &[u8; 32] {
        &self.receipt_key
    }

    pub fn receipt_mac(&self) -> &[u8; 32] {
        &self.receipt_mac
    }

    /// Constant-time verification of Initiator (B) confirmation MAC `confirmB`.
    pub fn verify_confirm_b(&self, peer_confirm_b: &[u8]) -> Result<(), Spake2Error> {
        if peer_confirm_b.len() == 32 && bool::from(self.confirm_b.ct_eq(peer_confirm_b)) {
            Ok(())
        } else {
            Err(Spake2Error::ConfirmationFailed)
        }
    }

    /// Constant-time verification of Acceptor (A) confirmation MAC `confirmA`.
    pub fn verify_confirm_a(&self, peer_confirm_a: &[u8]) -> Result<(), Spake2Error> {
        if peer_confirm_a.len() == 32 && bool::from(self.confirm_a.ct_eq(peer_confirm_a)) {
            Ok(())
        } else {
            Err(Spake2Error::ConfirmationFailed)
        }
    }

    /// Constant-time verification of Initiator (B) commit receipt MAC `receiptMac`.
    pub fn verify_receipt_mac(&self, peer_receipt_mac: &[u8]) -> Result<(), Spake2Error> {
        if peer_receipt_mac.len() == 32 && bool::from(self.receipt_mac.ct_eq(peer_receipt_mac)) {
            Ok(())
        } else {
            Err(Spake2Error::ReceiptMacFailed)
        }
    }

    /// Encrypt `B -> A` device context payload with `handshakeAead` (Nonce `0x01 || 0*11`).
    pub fn encrypt_device_context(
        &self,
        session_id: &[u8; 16],
        plaintext: &[u8],
    ) -> Result<Vec<u8>, Spake2Error> {
        encrypt_device_context(
            &self.handshake_aead,
            session_id,
            &self.spake_transcript_hash,
            plaintext,
        )
    }

    /// Decrypt `B -> A` device context payload with `handshakeAead` (Nonce `0x01 || 0*11`).
    pub fn decrypt_device_context(
        &self,
        session_id: &[u8; 16],
        ciphertext: &[u8],
    ) -> Result<Vec<u8>, Spake2Error> {
        decrypt_device_context(
            &self.handshake_aead,
            session_id,
            &self.spake_transcript_hash,
            ciphertext,
        )
    }

    /// Encrypt `A -> B` provision envelope payload with `handshakeAead` (Nonce `0x02 || 0*11`).
    pub fn encrypt_provision_envelope(
        &self,
        session_id: &[u8; 16],
        plaintext: &[u8],
    ) -> Result<Vec<u8>, Spake2Error> {
        encrypt_provision_envelope(
            &self.handshake_aead,
            session_id,
            &self.spake_transcript_hash,
            plaintext,
        )
    }

    /// Decrypt `A -> B` provision envelope payload with `handshakeAead` (Nonce `0x02 || 0*11`).
    pub fn decrypt_provision_envelope(
        &self,
        session_id: &[u8; 16],
        ciphertext: &[u8],
    ) -> Result<Vec<u8>, Spake2Error> {
        decrypt_provision_envelope(
            &self.handshake_aead,
            session_id,
            &self.spake_transcript_hash,
            ciphertext,
        )
    }
}

/// Encrypt `B -> A` device context using ChaCha20-Poly1305:
/// - Nonce = `[0x01, 0,0,0,0,0,0,0,0,0,0,0]`
/// - AAD = `Canonical("np-v4-pair-ctx", 1:session_id, 2:spake_transcript_hash)`
pub fn encrypt_device_context(
    handshake_aead_key: &[u8; 32],
    session_id: &[u8; 16],
    spake_transcript_hash: &[u8; 32],
    plaintext: &[u8],
) -> Result<Vec<u8>, Spake2Error> {
    let cipher = ChaCha20Poly1305::new(handshake_aead_key.into());
    let aad = canonical_pair_binding(PAIR_CTX_DOMAIN, session_id, spake_transcript_hash);
    cipher
        .encrypt(
            Nonce::from_slice(&DEVICE_CONTEXT_NONCE),
            Payload {
                msg: plaintext,
                aad: &aad,
            },
        )
        .map_err(|_| Spake2Error::AeadFailed)
}

/// Decrypt `B -> A` device context using ChaCha20-Poly1305.
pub fn decrypt_device_context(
    handshake_aead_key: &[u8; 32],
    session_id: &[u8; 16],
    spake_transcript_hash: &[u8; 32],
    ciphertext: &[u8],
) -> Result<Vec<u8>, Spake2Error> {
    let cipher = ChaCha20Poly1305::new(handshake_aead_key.into());
    let aad = canonical_pair_binding(PAIR_CTX_DOMAIN, session_id, spake_transcript_hash);
    cipher
        .decrypt(
            Nonce::from_slice(&DEVICE_CONTEXT_NONCE),
            Payload {
                msg: ciphertext,
                aad: &aad,
            },
        )
        .map_err(|_| Spake2Error::AeadFailed)
}

/// Encrypt `A -> B` provision envelope using ChaCha20-Poly1305:
/// - Nonce = `[0x02, 0,0,0,0,0,0,0,0,0,0,0]`
/// - AAD = `Canonical("np-v4-pair-prov", 1:session_id, 2:spake_transcript_hash)`
pub fn encrypt_provision_envelope(
    handshake_aead_key: &[u8; 32],
    session_id: &[u8; 16],
    spake_transcript_hash: &[u8; 32],
    plaintext: &[u8],
) -> Result<Vec<u8>, Spake2Error> {
    let cipher = ChaCha20Poly1305::new(handshake_aead_key.into());
    let aad = canonical_pair_binding(PAIR_PROV_DOMAIN, session_id, spake_transcript_hash);
    cipher
        .encrypt(
            Nonce::from_slice(&PROVISION_ENVELOPE_NONCE),
            Payload {
                msg: plaintext,
                aad: &aad,
            },
        )
        .map_err(|_| Spake2Error::AeadFailed)
}

/// Decrypt `A -> B` provision envelope using ChaCha20-Poly1305.
pub fn decrypt_provision_envelope(
    handshake_aead_key: &[u8; 32],
    session_id: &[u8; 16],
    spake_transcript_hash: &[u8; 32],
    ciphertext: &[u8],
) -> Result<Vec<u8>, Spake2Error> {
    let cipher = ChaCha20Poly1305::new(handshake_aead_key.into());
    let aad = canonical_pair_binding(PAIR_PROV_DOMAIN, session_id, spake_transcript_hash);
    cipher
        .decrypt(
            Nonce::from_slice(&PROVISION_ENVELOPE_NONCE),
            Payload {
                msg: ciphertext,
                aad: &aad,
            },
        )
        .map_err(|_| Spake2Error::AeadFailed)
}

/// SPAKE2-P256 Initiator state (Pairing v4 Device B — plays RFC 9382 Party A with `M`, `x`, `pA`).
/// Ephemeral scalar `x` and password scalar `w` are zeroized on drop.
#[derive(Zeroize, ZeroizeOnDrop)]
pub struct Spake2Initiator {
    w: Scalar,
    x: Scalar,
    #[zeroize(skip)]
    p_a: [u8; 65],
    #[zeroize(skip)]
    session_id: [u8; 16],
    #[zeroize(skip)]
    b_device_id: String,
    #[zeroize(skip)]
    a_device_id: String,
}

impl std::fmt::Debug for Spake2Initiator {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Spake2Initiator")
            .field("b_device_id", &self.b_device_id)
            .field("a_device_id", &self.a_device_id)
            .finish_non_exhaustive()
    }
}

impl Spake2Initiator {
    /// Start a new SPAKE2-P256 Initiator (Device B) handshake with fresh random ephemeral `x`.
    pub fn new(
        secret_input: &[u8],
        session_id: [u8; 16],
        b_device_id: impl Into<String>,
        a_device_id: impl Into<String>,
    ) -> Result<Self, Spake2Error> {
        let a_id = a_device_id.into();
        let w = derive_spake2_w(secret_input, &session_id, &a_id)?;
        let b_id = b_device_id.into();
        loop {
            let x = generate_nonzero_scalar();
            match Self::from_scalar(w, x, session_id, b_id.clone(), a_id.clone()) {
                Ok(state) => return Ok(state),
                Err(Spake2Error::IdentityPoint) => continue,
                Err(err) => return Err(err),
            }
        }
    }

    /// Deterministic constructor from explicit scalars `w` and `x` (for RFC 9382 & cross-language test vectors).
    pub fn from_scalar(
        w: Scalar,
        x: Scalar,
        session_id: [u8; 16],
        b_device_id: impl Into<String>,
        a_device_id: impl Into<String>,
    ) -> Result<Self, Spake2Error> {
        if bool::from(w.is_zero()) {
            return Err(Spake2Error::ZeroPasswordScalar);
        }
        if bool::from(x.is_zero()) {
            return Err(Spake2Error::ZeroScalar);
        }
        let pa_point = generator_m() * w + ProjectivePoint::GENERATOR * x;
        let p_a = encode_uncompressed_point(&pa_point)?;
        Ok(Self {
            w,
            x,
            p_a,
            session_id,
            b_device_id: b_device_id.into(),
            a_device_id: a_device_id.into(),
        })
    }

    /// Public share `pA = w * M + x * G` (65-byte uncompressed SEC1).
    pub fn public_share(&self) -> &[u8; 65] {
        &self.p_a
    }

    /// Compute shared point `K = x * (pB - w * N)` (65-byte uncompressed SEC1),
    /// rejecting invalid/identity peer points and identity `K`.
    pub fn compute_shared_point(&self, p_b_bytes: &[u8]) -> Result<[u8; 65], Spake2Error> {
        let pb_point = decode_uncompressed_point(p_b_bytes)?;
        let unblinded = pb_point - (generator_n() * self.w);
        if bool::from(unblinded.is_identity()) {
            return Err(Spake2Error::IdentityPoint);
        }
        let k_point = unblinded * self.x;
        encode_uncompressed_point(&k_point)
    }

    /// Finish handshake with Acceptor's `pB`, returning the derived session keys and zeroizing `x`/`w`.
    pub fn finish(self, p_b_bytes: &[u8]) -> Result<Spake2SessionKeys, Spake2Error> {
        let k_bytes = Zeroizing::new(self.compute_shared_point(p_b_bytes)?);
        let w_bytes: Zeroizing<[u8; 32]> = Zeroizing::new(self.w.to_bytes().into());
        let mut tt = build_rfc9382_transcript(
            self.b_device_id.as_bytes(),
            self.a_device_id.as_bytes(),
            &self.p_a,
            p_b_bytes,
            &*k_bytes,
            &*w_bytes,
        );
        let keys = Spake2SessionKeys::derive_from_transcript(&self.session_id, &tt);
        tt.zeroize();
        Ok(keys)
    }
}

/// SPAKE2-P256 Acceptor state (Pairing v4 Device A — plays RFC 9382 Party B with `N`, `y`, `pB`).
/// Ephemeral scalar `y` and password scalar `w` are zeroized on drop.
#[derive(Zeroize, ZeroizeOnDrop)]
pub struct Spake2Acceptor {
    w: Scalar,
    y: Scalar,
    #[zeroize(skip)]
    p_b: [u8; 65],
    #[zeroize(skip)]
    session_id: [u8; 16],
    #[zeroize(skip)]
    b_device_id: String,
    #[zeroize(skip)]
    a_device_id: String,
}

impl std::fmt::Debug for Spake2Acceptor {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Spake2Acceptor")
            .field("b_device_id", &self.b_device_id)
            .field("a_device_id", &self.a_device_id)
            .finish_non_exhaustive()
    }
}

impl Spake2Acceptor {
    /// Start a new SPAKE2-P256 Acceptor (Device A) handshake with fresh random ephemeral `y`.
    pub fn new(
        secret_input: &[u8],
        session_id: [u8; 16],
        b_device_id: impl Into<String>,
        a_device_id: impl Into<String>,
    ) -> Result<Self, Spake2Error> {
        let a_id = a_device_id.into();
        let w = derive_spake2_w(secret_input, &session_id, &a_id)?;
        let b_id = b_device_id.into();
        loop {
            let y = generate_nonzero_scalar();
            match Self::from_scalar(w, y, session_id, b_id.clone(), a_id.clone()) {
                Ok(state) => return Ok(state),
                Err(Spake2Error::IdentityPoint) => continue,
                Err(err) => return Err(err),
            }
        }
    }

    /// Deterministic constructor from explicit scalars `w` and `y` (for RFC 9382 & cross-language test vectors).
    pub fn from_scalar(
        w: Scalar,
        y: Scalar,
        session_id: [u8; 16],
        b_device_id: impl Into<String>,
        a_device_id: impl Into<String>,
    ) -> Result<Self, Spake2Error> {
        if bool::from(w.is_zero()) {
            return Err(Spake2Error::ZeroPasswordScalar);
        }
        if bool::from(y.is_zero()) {
            return Err(Spake2Error::ZeroScalar);
        }
        let pb_point = generator_n() * w + ProjectivePoint::GENERATOR * y;
        let p_b = encode_uncompressed_point(&pb_point)?;
        Ok(Self {
            w,
            y,
            p_b,
            session_id,
            b_device_id: b_device_id.into(),
            a_device_id: a_device_id.into(),
        })
    }

    /// Public share `pB = w * N + y * G` (65-byte uncompressed SEC1).
    pub fn public_share(&self) -> &[u8; 65] {
        &self.p_b
    }

    /// Compute shared point `K = y * (pA - w * M)` (65-byte uncompressed SEC1),
    /// rejecting invalid/identity peer points and identity `K`.
    pub fn compute_shared_point(&self, p_a_bytes: &[u8]) -> Result<[u8; 65], Spake2Error> {
        let pa_point = decode_uncompressed_point(p_a_bytes)?;
        let unblinded = pa_point - (generator_m() * self.w);
        if bool::from(unblinded.is_identity()) {
            return Err(Spake2Error::IdentityPoint);
        }
        let k_point = unblinded * self.y;
        encode_uncompressed_point(&k_point)
    }

    /// Finish handshake with Initiator's `pA`, returning the derived session keys and zeroizing `y`/`w`.
    pub fn finish(self, p_a_bytes: &[u8]) -> Result<Spake2SessionKeys, Spake2Error> {
        let k_bytes = Zeroizing::new(self.compute_shared_point(p_a_bytes)?);
        let w_bytes: Zeroizing<[u8; 32]> = Zeroizing::new(self.w.to_bytes().into());
        let mut tt = build_rfc9382_transcript(
            self.b_device_id.as_bytes(),
            self.a_device_id.as_bytes(),
            p_a_bytes,
            &self.p_b,
            &*k_bytes,
            &*w_bytes,
        );
        let keys = Spake2SessionKeys::derive_from_transcript(&self.session_id, &tt);
        tt.zeroize();
        Ok(keys)
    }
}

// ---------------------------------------------------------------------------
// HelloAck Signature A_sig (§4.3.1)
// ---------------------------------------------------------------------------

/// Pairing v4 `HelloAck` signed payload (Acceptor A signs with `IK_sign_A` to produce `A_sig`).
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct HelloAckPayload {
    pub session_id: [u8; 16],
    pub a_device_id: String,
    pub a_group_id: String,
    pub a_kx_pub: [u8; 32],
    pub p_b: Vec<u8>,
    pub nonce_a: [u8; 16],
    pub nonce_b: [u8; 16],
    pub b_device_id: String,
    pub b_sign_pub: [u8; 32],
    pub b_kx_pub: [u8; 32],
    pub p_a: Vec<u8>,
    pub a_roster_head_hashes: Vec<String>,
    pub expires_at_ms: u64,
}

impl HelloAckPayload {
    /// Deterministic `CanonicalWriter v4` preimage for `HelloAck` signature `A_sig`:
    /// `Canonical("np-v4-hello-ack", 1:session_id, 2:a_device_id, 3:a_group_id, 4:a_kx_pub,
    ///  5:p_b, 6:nonce_a, 7:nonce_b, 8:b_device_id, 9:b_sign_pub, 10:b_kx_pub, 11:p_a,
    ///  12:sorted(a_roster_head_hashes), 13:u64_be(expires_at_ms))`
    pub fn canonical_bytes(&self) -> Vec<u8> {
        let mut w = CanonicalWriter::new(HELLO_ACK_DOMAIN);
        w.write_bytes(1, &self.session_id)
            .and_then(|w| w.write_str(2, &self.a_device_id))
            .and_then(|w| w.write_str(3, &self.a_group_id))
            .and_then(|w| w.write_bytes(4, &self.a_kx_pub))
            .and_then(|w| w.write_bytes(5, &self.p_b))
            .and_then(|w| w.write_bytes(6, &self.nonce_a))
            .and_then(|w| w.write_bytes(7, &self.nonce_b))
            .and_then(|w| w.write_str(8, &self.b_device_id))
            .and_then(|w| w.write_bytes(9, &self.b_sign_pub))
            .and_then(|w| w.write_bytes(10, &self.b_kx_pub))
            .and_then(|w| w.write_bytes(11, &self.p_a))
            .and_then(|w| w.write_sorted_str_list(12, &self.a_roster_head_hashes))
            .and_then(|w| w.write_u64_be(13, self.expires_at_ms))
            .expect("HelloAckPayload canonical serialization cannot overflow");
        w.finish()
    }

    /// Sign this `HelloAckPayload` with Acceptor A's Ed25519 secret key.
    pub fn sign(&self, a_sign_secret: &[u8; 32]) -> [u8; 64] {
        ed25519_sign(a_sign_secret, &self.canonical_bytes())
    }

    /// Verify `A_sig`, self-certifying device IDs for A and B, and 65-byte SEC1 lengths for `pA`/`pB`.
    pub fn verify(&self, a_sign_pub: &[u8; 32], sig: &[u8]) -> Result<(), Spake2Error> {
        if !verify_device_id(&self.a_device_id, a_sign_pub)
            || !verify_device_id(&self.b_device_id, &self.b_sign_pub)
        {
            return Err(Spake2Error::DeviceIdMismatch);
        }
        if self.p_a.len() != 65 || self.p_b.len() != 65 {
            return Err(Spake2Error::InvalidPointEncoding);
        }
        let sig_arr: [u8; 64] = sig
            .try_into()
            .map_err(|_| Spake2Error::SignatureVerificationFailed)?;
        ed25519_verify_strict(a_sign_pub, &self.canonical_bytes(), &sig_arr)
            .map_err(|_| Spake2Error::SignatureVerificationFailed)
    }
}

// ---------------------------------------------------------------------------
// MemberRole & JoinIntent (§2.3.1 & §4.3.1)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum MemberRole {
    Admin,
    Member,
}

impl MemberRole {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Admin => "ADMIN",
            Self::Member => "MEMBER",
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct JoinIntent {
    pub protocol_version: u32,
    pub group_id: String,
    pub inviter_device_id: String,
    pub inviter_sign_pub: [u8; 32],
    pub target_device_id: String,
    pub target_sign_pub: [u8; 32],
    pub target_kx_pub: [u8; 32],
    pub requested_role: MemberRole,
    pub session_id: [u8; 16],
    pub nonce_a: [u8; 16],
    pub nonce_b: [u8; 16],
    pub spake_transcript_hash: [u8; 32],
    pub roster_head_hashes: Vec<String>,
    pub expires_at_ms: u64,
    pub display_name: String,
    pub platform: String,
    pub member_acceptance_sig: Vec<u8>,
}

/// Expected live SPAKE2 pairing session context required to validate a `JoinIntent`
/// during an active pairing handshake (prevents cross-session `JoinIntent` transplants and replay).
#[derive(Debug, Clone, Copy)]
pub struct LivePairingSessionContext<'a> {
    pub expected_group_id: &'a str,
    pub expected_inviter_device_id: &'a str,
    pub expected_inviter_sign_pub: &'a [u8; 32],
    pub expected_session_id: &'a [u8; 16],
    pub expected_nonce_a: &'a [u8; 16],
    pub expected_nonce_b: &'a [u8; 16],
    pub expected_spake_transcript_hash: &'a [u8; 32],
    pub now_ms: u64,
}

impl JoinIntent {
    /// Deterministic `CanonicalWriter v4` preimage for `JoinIntent` (§2.3.1 / §4.3.1):
    /// `Canonical("NemessixPaste-JoinIntent-v4", 1:u32_be(protocol_version), 2:group_id,
    ///  3:inviter_device_id, 4:inviter_sign_pub, 5:target_device_id, 6:target_sign_pub,
    ///  7:target_kx_pub, 8:requested_role.as_str(), 9:session_id, 10:nonce_a, 11:nonce_b,
    ///  12:spake_transcript_hash, 13:sorted(roster_head_hashes), 14:u64_be(expires_at_ms),
    ///  15:display_name, 16:platform)`
    pub fn canonical_bytes(&self) -> Result<Vec<u8>, Spake2Error> {
        let mut w = CanonicalWriter::new(JOIN_INTENT_DOMAIN);
        w.write_u32_be(1, self.protocol_version)?;
        w.write_str(2, &self.group_id)?;
        w.write_str(3, &self.inviter_device_id)?;
        w.write_bytes(4, &self.inviter_sign_pub)?;
        w.write_str(5, &self.target_device_id)?;
        w.write_bytes(6, &self.target_sign_pub)?;
        w.write_bytes(7, &self.target_kx_pub)?;
        w.write_str(8, self.requested_role.as_str())?;
        w.write_bytes(9, &self.session_id)?;
        w.write_bytes(10, &self.nonce_a)?;
        w.write_bytes(11, &self.nonce_b)?;
        w.write_bytes(12, &self.spake_transcript_hash)?;
        w.write_sorted_str_list(13, &self.roster_head_hashes)?;
        w.write_u64_be(14, self.expires_at_ms)?;
        w.write_str(15, &self.display_name)?;
        w.write_str(16, &self.platform)?;
        Ok(w.finish())
    }

    /// Sign this `JoinIntent` with the joining device's Ed25519 secret key.
    pub fn sign(&mut self, target_sign_secret: &[u8; 32]) -> Result<(), Spake2Error> {
        let preimage = self.canonical_bytes()?;
        let sig = ed25519_sign(target_sign_secret, &preimage);
        self.member_acceptance_sig = sig.to_vec();
        Ok(())
    }

    /// Verify `protocol_version == 4`, self-certifying inviter & target device IDs,
    /// and strict RFC 8032 Ed25519 `member_acceptance_sig` ONLY.
    ///
    /// **Historical DAG replay only:** This method intentionally skips live expiry
    /// (`expires_at_ms`) and live SPAKE2 session context bindings (`group_id`,
    /// `inviter_device_id`, `inviter_sign_pub`, `session_id`, `nonce_a`, `nonce_b`,
    /// `spake_transcript_hash`). Live pairing verification MUST call
    /// [`JoinIntent::verify_against_session`].
    pub fn verify_historical_signature_only(&self) -> Result<(), Spake2Error> {
        if self.protocol_version != PROTOCOL_VERSION_V4 {
            return Err(Spake2Error::UnsupportedProtocolVersion(
                self.protocol_version,
            ));
        }
        if !verify_device_id(&self.inviter_device_id, &self.inviter_sign_pub)
            || !verify_device_id(&self.target_device_id, &self.target_sign_pub)
        {
            return Err(Spake2Error::DeviceIdMismatch);
        }
        let sig: [u8; 64] = self
            .member_acceptance_sig
            .as_slice()
            .try_into()
            .map_err(|_| Spake2Error::SignatureVerificationFailed)?;
        let preimage = self.canonical_bytes()?;
        ed25519_verify_strict(&self.target_sign_pub, &preimage, &sig)
            .map_err(|_| Spake2Error::SignatureVerificationFailed)
    }

    /// Strictly verify this `JoinIntent` against a live SPAKE2 pairing session context.
    ///
    /// Checks:
    /// 1. [`JoinIntent::verify_historical_signature_only`] (version, device IDs, strict Ed25519 sig);
    /// 2. Exact `group_id` and `inviter_device_id` match;
    /// 3. Constant-time match of `inviter_sign_pub`, `session_id`, `nonce_a`, `nonce_b`, and
    ///    `spake_transcript_hash`;
    /// 4. Live expiry (`ctx.now_ms <= self.expires_at_ms`).
    pub fn verify_against_session(
        &self,
        ctx: &LivePairingSessionContext<'_>,
    ) -> Result<(), Spake2Error> {
        self.verify_historical_signature_only()?;

        if self.group_id != ctx.expected_group_id {
            return Err(Spake2Error::JoinIntentSessionMismatch("group_id"));
        }
        if self.inviter_device_id != ctx.expected_inviter_device_id {
            return Err(Spake2Error::JoinIntentSessionMismatch("inviter_device_id"));
        }
        if !bool::from(self.inviter_sign_pub.ct_eq(ctx.expected_inviter_sign_pub)) {
            return Err(Spake2Error::JoinIntentSessionMismatch("inviter_sign_pub"));
        }
        if !bool::from(self.session_id.ct_eq(ctx.expected_session_id)) {
            return Err(Spake2Error::JoinIntentSessionMismatch("session_id"));
        }
        if !bool::from(self.nonce_a.ct_eq(ctx.expected_nonce_a)) {
            return Err(Spake2Error::JoinIntentSessionMismatch("nonce_a"));
        }
        if !bool::from(self.nonce_b.ct_eq(ctx.expected_nonce_b)) {
            return Err(Spake2Error::JoinIntentSessionMismatch("nonce_b"));
        }
        if !bool::from(
            self.spake_transcript_hash
                .ct_eq(ctx.expected_spake_transcript_hash),
        ) {
            return Err(Spake2Error::JoinIntentSessionMismatch(
                "spake_transcript_hash",
            ));
        }
        if ctx.now_ms > self.expires_at_ms {
            return Err(Spake2Error::JoinIntentExpired);
        }

        Ok(())
    }
}

// ---------------------------------------------------------------------------
// Signed `npp4://v4/...` Invite URI Codec (§4.4)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum JoinMode {
    PinRequired,
    OneTimeTokenConfirm,
    OneTimeTokenUnattended,
}

impl JoinMode {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::PinRequired => "PIN_REQUIRED",
            Self::OneTimeTokenConfirm => "ONE_TIME_TOKEN_CONFIRM",
            Self::OneTimeTokenUnattended => "ONE_TIME_TOKEN_UNATTENDED",
        }
    }

    pub fn parse_str(s: &str) -> Result<Self, Spake2Error> {
        match s {
            "PIN_REQUIRED" => Ok(Self::PinRequired),
            "ONE_TIME_TOKEN_CONFIRM" => Ok(Self::OneTimeTokenConfirm),
            "ONE_TIME_TOKEN_UNATTENDED" => Ok(Self::OneTimeTokenUnattended),
            other => Err(Spake2Error::InvalidJoinMode(other.to_string())),
        }
    }
}

#[derive(Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SignedInvite {
    pub version: u32,
    pub session_id: [u8; 16],
    pub group_id: String,
    pub inviter_device_id: String,
    pub inviter_sign_pub: [u8; 32],
    pub inviter_name: String,
    pub endpoints: Vec<String>,
    pub relay_hint: Option<String>,
    pub join_mode: JoinMode,
    pub token_commitment: Option<[u8; 32]>,
    pub expires_at_ms: u64,
    pub inviter_signature: Vec<u8>,
    pub ephemeral_join_token: Option<[u8; 16]>,
}

impl std::fmt::Debug for SignedInvite {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("SignedInvite")
            .field("version", &self.version)
            .field("session_id", &hex::encode(self.session_id))
            .field("group_id", &self.group_id)
            .field("inviter_device_id", &self.inviter_device_id)
            .field("inviter_sign_pub", &hex::encode(self.inviter_sign_pub))
            .field("inviter_name", &self.inviter_name)
            .field("endpoints", &self.endpoints)
            .field("relay_hint", &self.relay_hint)
            .field("join_mode", &self.join_mode)
            .field("expires_at_ms", &self.expires_at_ms)
            .field(
                "ephemeral_join_token",
                &self.ephemeral_join_token.map(|_| "<REDACTED>"),
            )
            .finish_non_exhaustive()
    }
}

/// Compute invite token commitment (§4.4):
/// `SHA-256(b"np-v4-invite-tok" || session_id[16] || token[16])`.
pub fn compute_token_commitment(session_id: &[u8; 16], token: &[u8; 16]) -> [u8; 32] {
    let mut hasher = Sha256::new();
    hasher.update(INVITE_TOKEN_COMMITMENT_PREFIX);
    hasher.update(session_id);
    hasher.update(token);
    hasher.finalize().into()
}

fn write_invite_signed_fields(
    w: &mut CanonicalWriter,
    invite: &SignedInvite,
    token_commitment: Option<&[u8; 32]>,
) -> Result<(), CanonicalError> {
    w.write_u32_be(1, invite.version)?;
    w.write_bytes(2, &invite.session_id)?;
    w.write_str(3, &invite.group_id)?;
    w.write_str(4, &invite.inviter_device_id)?;
    w.write_bytes(5, &invite.inviter_sign_pub)?;
    w.write_str(6, &invite.inviter_name)?;
    w.write_str_list(7, &invite.endpoints)?;
    w.write_opt_str(8, invite.relay_hint.as_deref())?;
    w.write_str(9, invite.join_mode.as_str())?;
    w.write_opt_bytes(10, token_commitment.map(|c| c.as_slice()))?;
    w.write_u64_be(11, invite.expires_at_ms)?;
    Ok(())
}

fn verify_invite_mode_and_token(
    join_mode: JoinMode,
    session_id: &[u8; 16],
    token_commitment: Option<&[u8; 32]>,
    ephemeral_join_token: Option<&[u8; 16]>,
) -> Result<(), Spake2Error> {
    match join_mode {
        JoinMode::PinRequired => {
            if token_commitment.is_some() || ephemeral_join_token.is_some() {
                return Err(Spake2Error::TokenCommitmentMismatch);
            }
            Ok(())
        }
        JoinMode::OneTimeTokenConfirm | JoinMode::OneTimeTokenUnattended => {
            let (Some(commitment), Some(token)) = (token_commitment, ephemeral_join_token) else {
                return Err(Spake2Error::TokenCommitmentMismatch);
            };
            let expected = compute_token_commitment(session_id, token);
            if bool::from(commitment.ct_eq(&expected)) {
                Ok(())
            } else {
                Err(Spake2Error::TokenCommitmentMismatch)
            }
        }
    }
}

/// Sign and encode a `SignedInvite` into an `npp4://v4/<base64url>` URI (§4.4).
///
/// Validates version (`4`), self-certifying `inviter_device_id`, and `join_mode` / token
/// consistency (automatically computing `token_commitment` if `None` when an
/// `ephemeral_join_token` is supplied in a token mode).
pub fn encode_signed_invite(
    invite: &SignedInvite,
    inviter_sign_secret: &[u8; 32],
) -> Result<String, Spake2Error> {
    if invite.version != PROTOCOL_VERSION_V4 {
        return Err(Spake2Error::UnsupportedProtocolVersion(invite.version));
    }
    if !verify_device_id(&invite.inviter_device_id, &invite.inviter_sign_pub) {
        return Err(Spake2Error::DeviceIdMismatch);
    }

    let resolved_commitment = match invite.join_mode {
        JoinMode::PinRequired => {
            verify_invite_mode_and_token(
                invite.join_mode,
                &invite.session_id,
                invite.token_commitment.as_ref(),
                invite.ephemeral_join_token.as_ref(),
            )?;
            None
        }
        JoinMode::OneTimeTokenConfirm | JoinMode::OneTimeTokenUnattended => {
            let token = invite
                .ephemeral_join_token
                .as_ref()
                .ok_or(Spake2Error::TokenCommitmentMismatch)?;
            let computed = compute_token_commitment(&invite.session_id, token);
            if let Some(provided) = invite.token_commitment.as_ref() {
                if !bool::from(provided.ct_eq(&computed)) {
                    return Err(Spake2Error::TokenCommitmentMismatch);
                }
            }
            Some(computed)
        }
    };

    // Sign canonical fields 1..11 under domain "np-v4-invite-sig".
    let mut sig_writer = CanonicalWriter::new(INVITE_SIG_DOMAIN);
    write_invite_signed_fields(&mut sig_writer, invite, resolved_commitment.as_ref())?;
    let sig_preimage = sig_writer.finish();
    let signature = ed25519_sign(inviter_sign_secret, &sig_preimage);

    // Verify that `inviter_sign_secret` matches `invite.inviter_sign_pub` so we never emit invalid URIs.
    ed25519_verify_strict(&invite.inviter_sign_pub, &sig_preimage, &signature)
        .map_err(|_| Spake2Error::SignatureVerificationFailed)?;

    // Encode full wire frame under domain "np-v4-invite-uri-bin" (fields 1..13).
    let mut uri_writer = CanonicalWriter::new(INVITE_URI_BIN_DOMAIN);
    write_invite_signed_fields(&mut uri_writer, invite, resolved_commitment.as_ref())?;
    uri_writer.write_bytes(12, &signature)?;
    uri_writer.write_opt_bytes(
        13,
        invite.ephemeral_join_token.as_ref().map(|t| t.as_slice()),
    )?;
    let raw = uri_writer.finish();

    Ok(format!("{INVITE_URI_PREFIX}{}", URL_SAFE_NO_PAD.encode(raw)))
}

fn read_fixed_bytes<const N: usize>(
    slice: &[u8],
    field: &'static str,
) -> Result<[u8; N], Spake2Error> {
    slice.try_into().map_err(|_| Spake2Error::InvalidFieldLength {
        field,
        expected: N,
        actual: slice.len(),
    })
}

/// Decode and strictly verify an `npp4://v4/...` signed invite URI (§4.4).
///
/// Checks prefix, base64url, canonical frame structure (exact 13 fields), `version == 4`,
/// self-certifying `inviter_device_id`, strict Ed25519 signature over fields 1..11,
/// expiry (`now_ms <= expires_at_ms`), `join_mode` / token consistency, and constant-time
/// `token_commitment` equality.
pub fn decode_and_verify_invite(uri: &str, now_ms: u64) -> Result<SignedInvite, Spake2Error> {
    let encoded = uri
        .strip_prefix(INVITE_URI_PREFIX)
        .ok_or(Spake2Error::InvalidInviteUri("missing npp4://v4/ prefix"))?;
    if encoded.is_empty() {
        return Err(Spake2Error::InvalidInviteUri("empty invite payload"));
    }

    let raw = URL_SAFE_NO_PAD
        .decode(encoded)
        .map_err(|_| Spake2Error::InvalidInviteUri("invalid base64url payload"))?;

    let reader = CanonicalReader::parse(&raw, INVITE_URI_BIN_DOMAIN)?;
    if reader.field_count() != 13 {
        return Err(Spake2Error::InvalidInviteUri(
            "canonical invite frame must contain exactly 13 fields",
        ));
    }

    let version = reader.get_u32_be(1)?;
    if version != PROTOCOL_VERSION_V4 {
        return Err(Spake2Error::UnsupportedProtocolVersion(version));
    }

    let session_id: [u8; 16] = read_fixed_bytes(reader.get_bytes(2)?, "session_id")?;
    let group_id = reader.get_str(3)?.to_string();
    let inviter_device_id = reader.get_str(4)?.to_string();
    let inviter_sign_pub: [u8; 32] = read_fixed_bytes(reader.get_bytes(5)?, "inviter_sign_pub")?;
    let inviter_name = reader.get_str(6)?.to_string();
    let endpoints = reader.get_str_list(7)?;
    let relay_hint = reader.get_opt_str(8)?.map(ToOwned::to_owned);
    let join_mode = JoinMode::parse_str(reader.get_str(9)?)?;
    let token_commitment: Option<[u8; 32]> = match reader.get_opt_bytes(10)? {
        None => None,
        Some(bytes) => Some(read_fixed_bytes(bytes, "token_commitment")?),
    };
    let expires_at_ms = reader.get_u64_be(11)?;
    let sig_arr: [u8; 64] = read_fixed_bytes(reader.get_bytes(12)?, "inviter_signature")?;
    let ephemeral_join_token: Option<[u8; 16]> = match reader.get_opt_bytes(13)? {
        None => None,
        Some(bytes) => Some(read_fixed_bytes(bytes, "ephemeral_join_token")?),
    };

    if !verify_device_id(&inviter_device_id, &inviter_sign_pub) {
        return Err(Spake2Error::DeviceIdMismatch);
    }

    let invite = SignedInvite {
        version,
        session_id,
        group_id,
        inviter_device_id,
        inviter_sign_pub,
        inviter_name,
        endpoints,
        relay_hint,
        join_mode,
        token_commitment,
        expires_at_ms,
        inviter_signature: sig_arr.to_vec(),
        ephemeral_join_token,
    };

    // Verify inviter Ed25519 signature over canonical fields 1..11.
    let mut sig_writer = CanonicalWriter::new(INVITE_SIG_DOMAIN);
    write_invite_signed_fields(&mut sig_writer, &invite, invite.token_commitment.as_ref())?;
    ed25519_verify_strict(&invite.inviter_sign_pub, &sig_writer.finish(), &sig_arr)
        .map_err(|_| Spake2Error::SignatureVerificationFailed)?;

    if now_ms > invite.expires_at_ms {
        return Err(Spake2Error::InviteExpired);
    }

    verify_invite_mode_and_token(
        invite.join_mode,
        &invite.session_id,
        invite.token_commitment.as_ref(),
        invite.ephemeral_join_token.as_ref(),
    )?;

    Ok(invite)
}

fn is_invite_token_char(b: u8) -> bool {
    b.is_ascii_alphanumeric()
        || matches!(b, b'-' | b'_' | b'=' | b'+' | b'/' | b'.' | b'~' | b'%')
}

/// Redact any `npp4://v4/<token>` invite URI in logs/diagnostics to `npp4://v4/<REDACTED>`.
/// Idempotent when applied repeatedly.
pub fn redact_invite_uris(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(idx) = rest.find(INVITE_URI_PREFIX) {
        out.push_str(&rest[..idx]);
        let after_prefix = &rest[idx + INVITE_URI_PREFIX.len()..];
        if let Some(after_redacted) = after_prefix.strip_prefix("<REDACTED>") {
            out.push_str(INVITE_URI_REDACTED);
            rest = after_redacted;
            continue;
        }
        let token_len = after_prefix
            .as_bytes()
            .iter()
            .take_while(|&&b| is_invite_token_char(b))
            .count();
        if token_len > 0 {
            out.push_str(INVITE_URI_REDACTED);
            rest = &after_prefix[token_len..];
        } else {
            out.push_str(INVITE_URI_PREFIX);
            rest = after_prefix;
        }
    }
    out.push_str(rest);
    out
}

// ---------------------------------------------------------------------------
// EphemeralTokenStateMachine (§4.4, R2-AG-06)
// ---------------------------------------------------------------------------

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum TokenConsumeReason {
    Delivered,
    RejectedOrRevoked,
    Expired,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum TokenState {
    Active,
    PendingApproval {
        claimant_id: String,
        entered_at_ms: u64,
        approval_deadline_ms: u64,
    },
    Consumed {
        reason: TokenConsumeReason,
    },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TokenError {
    /// HTTP 410 `PAIRING_INVITE_CONSUMED`.
    InviteConsumed,
    /// HTTP 429 `PAIRING_APPROVAL_BUSY`.
    ApprovalBusy,
    ClaimantMismatch,
    InvalidMode,
}

impl TokenError {
    pub fn http_status(&self) -> u16 {
        match self {
            Self::InviteConsumed => 410,
            Self::ApprovalBusy => 429,
            Self::ClaimantMismatch => 409,
            Self::InvalidMode => 400,
        }
    }

    pub fn error_code(&self) -> &'static str {
        match self {
            Self::InviteConsumed => "PAIRING_INVITE_CONSUMED",
            Self::ApprovalBusy => "PAIRING_APPROVAL_BUSY",
            Self::ClaimantMismatch => "PAIRING_CLAIMANT_MISMATCH",
            Self::InvalidMode => "PAIRING_INVALID_MODE",
        }
    }
}

impl std::fmt::Display for TokenError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "{} (HTTP {})", self.error_code(), self.http_status())
    }
}

impl std::error::Error for TokenError {}

/// Single-use ephemeral join token state machine preventing premature consumption on
/// concurrent probes (`429 PAIRING_APPROVAL_BUSY`) and enforcing 60s approval timeout revert
/// and permanent consumption (`410 PAIRING_INVITE_CONSUMED`) on delivery, rejection, or expiry.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EphemeralTokenStateMachine {
    mode: JoinMode,
    created_at_ms: u64,
    expires_at_ms: u64,
    approval_timeout_ms: u64,
    state: TokenState,
}

impl EphemeralTokenStateMachine {
    /// Create a state machine with default TTL (`180_000 ms`) and approval timeout (`60_000 ms`).
    pub fn new(mode: JoinMode, created_at_ms: u64) -> Result<Self, TokenError> {
        Self::with_config(
            mode,
            created_at_ms,
            created_at_ms.saturating_add(DEFAULT_TOKEN_TTL_MS),
            DEFAULT_APPROVAL_TIMEOUT_MS,
        )
    }

    /// Create a state machine with custom `expires_at_ms` and `approval_timeout_ms`.
    pub fn with_config(
        mode: JoinMode,
        created_at_ms: u64,
        expires_at_ms: u64,
        approval_timeout_ms: u64,
    ) -> Result<Self, TokenError> {
        if mode == JoinMode::PinRequired {
            return Err(TokenError::InvalidMode);
        }
        Ok(Self {
            mode,
            created_at_ms,
            expires_at_ms,
            approval_timeout_ms,
            state: TokenState::Active,
        })
    }

    pub fn mode(&self) -> JoinMode {
        self.mode
    }

    pub fn created_at_ms(&self) -> u64 {
        self.created_at_ms
    }

    pub fn expires_at_ms(&self) -> u64 {
        self.expires_at_ms
    }

    pub fn approval_timeout_ms(&self) -> u64 {
        self.approval_timeout_ms
    }

    /// Compute the effective state at `now_ms` without mutating internal state.
    pub fn state_at(&self, now_ms: u64) -> TokenState {
        match &self.state {
            TokenState::Consumed { reason } => TokenState::Consumed { reason: *reason },
            TokenState::Active => {
                if now_ms > self.expires_at_ms {
                    TokenState::Consumed {
                        reason: TokenConsumeReason::Expired,
                    }
                } else {
                    TokenState::Active
                }
            }
            TokenState::PendingApproval {
                claimant_id,
                entered_at_ms,
                approval_deadline_ms,
            } => {
                if now_ms > self.expires_at_ms {
                    TokenState::Consumed {
                        reason: TokenConsumeReason::Expired,
                    }
                } else if now_ms >= *approval_deadline_ms {
                    TokenState::Active
                } else {
                    TokenState::PendingApproval {
                        claimant_id: claimant_id.clone(),
                        entered_at_ms: *entered_at_ms,
                        approval_deadline_ms: *approval_deadline_ms,
                    }
                }
            }
        }
    }

    fn advance(&mut self, now_ms: u64) {
        self.state = self.state_at(now_ms);
    }

    /// Transition `Active -> PendingApproval` for `OneTimeTokenConfirm` mode.
    /// Concurrent probes while pending return `Err(TokenError::ApprovalBusy)` (HTTP 429)
    /// without consuming the token.
    pub fn begin_approval(
        &mut self,
        claimant_id: impl Into<String>,
        now_ms: u64,
    ) -> Result<u64, TokenError> {
        if self.mode != JoinMode::OneTimeTokenConfirm {
            return Err(TokenError::InvalidMode);
        }
        self.advance(now_ms);
        match self.state {
            TokenState::Consumed { .. } => Err(TokenError::InviteConsumed),
            TokenState::PendingApproval { .. } => Err(TokenError::ApprovalBusy),
            TokenState::Active => {
                let approval_deadline_ms = now_ms.saturating_add(self.approval_timeout_ms);
                self.state = TokenState::PendingApproval {
                    claimant_id: claimant_id.into(),
                    entered_at_ms: now_ms,
                    approval_deadline_ms,
                };
                Ok(approval_deadline_ms)
            }
        }
    }

    /// Release only the matching reservation after a failed roster commit.
    /// This does not extend the original expiry or revive consumed tokens.
    pub fn cancel_approval(&mut self, claimant_id: &str, now_ms: u64) -> Result<(), TokenError> {
        self.check_approval(claimant_id, now_ms)?;
        self.state = TokenState::Active;
        Ok(())
    }

    /// Consume the matching reservation after the roster commit succeeds.
    pub fn approve_and_consume(
        &mut self,
        claimant_id: &str,
        now_ms: u64,
    ) -> Result<(), TokenError> {
        self.check_approval(claimant_id, now_ms)?;
        self.state = TokenState::Consumed {
            reason: TokenConsumeReason::Delivered,
        };
        Ok(())
    }

    fn check_approval(&mut self, claimant_id: &str, now_ms: u64) -> Result<(), TokenError> {
        if self.mode != JoinMode::OneTimeTokenConfirm {
            return Err(TokenError::InvalidMode);
        }
        self.advance(now_ms);
        match &self.state {
            TokenState::Consumed { .. } => Err(TokenError::InviteConsumed),
            TokenState::PendingApproval { claimant_id: current, .. } if current == claimant_id => Ok(()),
            _ => Err(TokenError::ClaimantMismatch),
        }
    }

    /// Permanently consume the token (`RejectedOrRevoked`) on user rejection or inviter revocation.
    pub fn reject_or_revoke(&mut self, now_ms: u64) -> Result<(), TokenError> {
        self.advance(now_ms);
        if matches!(self.state, TokenState::Consumed { .. }) {
            return Err(TokenError::InviteConsumed);
        }
        self.state = TokenState::Consumed {
            reason: TokenConsumeReason::RejectedOrRevoked,
        };
        Ok(())
    }

    /// Permanently consume the token (`Delivered`) in `OneTimeTokenUnattended` mode.
    pub fn consume_unattended(&mut self, now_ms: u64) -> Result<(), TokenError> {
        if self.mode != JoinMode::OneTimeTokenUnattended {
            return Err(TokenError::InvalidMode);
        }
        self.advance(now_ms);
        match self.state {
            TokenState::Consumed { .. } => Err(TokenError::InviteConsumed),
            TokenState::PendingApproval { .. } => Err(TokenError::ApprovalBusy),
            TokenState::Active => {
                self.state = TokenState::Consumed {
                    reason: TokenConsumeReason::Delivered,
                };
                Ok(())
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::crypto::identity::{group_id_from_bytes, DeviceIdentity};

    fn scalar_from_hex(hex_str: &str) -> Scalar {
        let bytes = hex::decode(hex_str).expect("valid hex scalar");
        assert_eq!(bytes.len(), 32);
        Option::<Scalar>::from(Scalar::from_repr(*FieldBytes::from_slice(&bytes)))
            .expect("scalar must be canonical mod n")
    }

    #[test]
    fn reduce_wide_48_mod_n_exact_boundaries() {
        // 0 -> 0
        let z = reduce_wide_48_mod_n(&[0u8; 48]);
        assert_eq!(hex::encode(z.to_bytes()), "00".repeat(32));

        // n_P256 -> 0
        let n_hex = "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551";
        let mut buf = [0u8; 48];
        buf[16..48].copy_from_slice(&hex::decode(n_hex).unwrap());
        assert_eq!(
            hex::encode(reduce_wide_48_mod_n(&buf).to_bytes()),
            "00".repeat(32)
        );

        // n_P256 - 1 -> n_P256 - 1
        let mut buf_nm1 = buf;
        buf_nm1[47] -= 1;
        assert_eq!(
            hex::encode(reduce_wide_48_mod_n(&buf_nm1).to_bytes()),
            "ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632550"
        );

        // n_P256 + 1 -> 1
        let mut buf_np1 = buf;
        buf_np1[47] += 1;
        assert_eq!(
            hex::encode(reduce_wide_48_mod_n(&buf_np1).to_bytes()),
            format!("{}01", "00".repeat(31))
        );

        // 2^192 -> 2^192
        let mut buf_2_192 = [0u8; 48];
        buf_2_192[23] = 1;
        assert_eq!(
            hex::encode(reduce_wide_48_mod_n(&buf_2_192).to_bytes()),
            "0000000000000001000000000000000000000000000000000000000000000000"
        );

        // 2^256 -> 2^256 - n_P256
        let mut buf_2_256 = [0u8; 48];
        buf_2_256[15] = 1;
        assert_eq!(
            hex::encode(reduce_wide_48_mod_n(&buf_2_256).to_bytes()),
            "00000000ffffffff00000000000000004319055258e8617b0c46353d039cdaaf"
        );

        // 2^384 - 1 -> (2^384 - 1) mod n_P256
        let buf_max = [0xFFu8; 48];
        assert_eq!(
            hex::encode(reduce_wide_48_mod_n(&buf_max).to_bytes()),
            "431905529c0166ce652e96b7ccca0a99679b73e19ad16947f01cf013fc632550"
        );
    }

    #[test]
    fn rfc9382_official_p256_test_vectors_exact_match() {
        // Official RFC 9382 Appendix B (draft Appendix A) SPAKE2-P256-SHA256-HKDF-HMAC test vectors
        struct Vector {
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
            Vector {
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
            Vector {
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
            Vector {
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
            assert_eq!(
                keys_init.spake_transcript_hash(),
                keys_acc.spake_transcript_hash()
            );
            assert_eq!(keys_init.confirm_b(), keys_acc.confirm_b());
            assert_eq!(keys_init.confirm_a(), keys_acc.confirm_a());
            assert_eq!(keys_init.handshake_aead_key(), keys_acc.handshake_aead_key());
            assert_eq!(keys_init.receipt_mac(), keys_acc.receipt_mac());
        }
    }

    #[test]
    fn full_pairing_v4_spake2_roundtrip_pin_and_ephemeral_token() {
        let dev_a = DeviceIdentity::from_seeds([0x11; 32], [0x12; 32]);
        let dev_b = DeviceIdentity::from_seeds([0x21; 32], [0x22; 32]);
        let session_id = [0x55; 16];

        // 1. 6-digit PIN mode
        let pin = b"482917";
        let init = Spake2Initiator::new(pin, session_id, dev_b.device_id(), dev_a.device_id()).unwrap();
        let acc = Spake2Acceptor::new(pin, session_id, dev_b.device_id(), dev_a.device_id()).unwrap();
        let pa = *init.public_share();
        let pb = *acc.public_share();

        let keys_b = init.finish(&pb).unwrap();
        let keys_a = acc.finish(&pa).unwrap();

        assert!(keys_a.verify_confirm_b(keys_b.confirm_b()).is_ok());
        assert!(keys_b.verify_confirm_a(keys_a.confirm_a()).is_ok());
        assert!(keys_a.verify_receipt_mac(keys_b.receipt_mac()).is_ok());

        // Bidirectional handshakeAead roundtrip
        let ctx_plain = b"{\"displayName\":\"MacBook Pro\",\"platform\":\"macOS\"}";
        let ctx_ct = keys_b.encrypt_device_context(&session_id, ctx_plain).unwrap();
        assert_eq!(
            keys_a.decrypt_device_context(&session_id, &ctx_ct).unwrap(),
            ctx_plain
        );
        // Cross-direction decryption with wrong nonce/AAD MUST fail
        assert_eq!(
            keys_a
                .decrypt_provision_envelope(&session_id, &ctx_ct)
                .unwrap_err(),
            Spake2Error::AeadFailed
        );

        let prov_plain = b"sealed-gsk-and-roster-bundle";
        let prov_ct = keys_a
            .encrypt_provision_envelope(&session_id, prov_plain)
            .unwrap();
        assert_eq!(
            keys_b
                .decrypt_provision_envelope(&session_id, &prov_ct)
                .unwrap(),
            prov_plain
        );
        // Wrong session_id in AAD MUST fail
        let mut wrong_sid = session_id;
        wrong_sid[0] ^= 0x01;
        assert_eq!(
            keys_b
                .decrypt_provision_envelope(&wrong_sid, &prov_ct)
                .unwrap_err(),
            Spake2Error::AeadFailed
        );

        // 2. 16-byte ephemeralJoinToken mode
        let token = [0x9Bu8; 16];
        let init2 =
            Spake2Initiator::new(&token, session_id, dev_b.device_id(), dev_a.device_id()).unwrap();
        let acc2 =
            Spake2Acceptor::new(&token, session_id, dev_b.device_id(), dev_a.device_id()).unwrap();
        let pa2 = *init2.public_share();
        let pb2 = *acc2.public_share();
        let keys_b2 = init2.finish(&pb2).unwrap();
        let keys_a2 = acc2.finish(&pa2).unwrap();
        assert!(keys_a2.verify_confirm_b(keys_b2.confirm_b()).is_ok());
        assert!(keys_b2.verify_confirm_a(keys_a2.confirm_a()).is_ok());
        assert!(keys_a2.verify_receipt_mac(keys_b2.receipt_mac()).is_ok());
    }

    #[test]
    fn wrong_pin_and_tampered_macs_rejected() {
        let dev_a = DeviceIdentity::from_seeds([0x31; 32], [0x32; 32]);
        let dev_b = DeviceIdentity::from_seeds([0x41; 32], [0x42; 32]);
        let session_id = [0x77; 16];

        let init =
            Spake2Initiator::new(b"123456", session_id, dev_b.device_id(), dev_a.device_id())
                .unwrap();
        let acc = Spake2Acceptor::new(b"654321", session_id, dev_b.device_id(), dev_a.device_id())
            .unwrap();
        let pa = *init.public_share();
        let pb = *acc.public_share();
        let keys_b = init.finish(&pb).unwrap();
        let keys_a = acc.finish(&pa).unwrap();

        assert_eq!(
            keys_a.verify_confirm_b(keys_b.confirm_b()).unwrap_err(),
            Spake2Error::ConfirmationFailed
        );
        assert_eq!(
            keys_b.verify_confirm_a(keys_a.confirm_a()).unwrap_err(),
            Spake2Error::ConfirmationFailed
        );
        assert_eq!(
            keys_a.verify_receipt_mac(keys_b.receipt_mac()).unwrap_err(),
            Spake2Error::ReceiptMacFailed
        );

        // Matching PIN, but tampered confirmB / confirmA / receiptMac
        let init_ok =
            Spake2Initiator::new(b"123456", session_id, dev_b.device_id(), dev_a.device_id())
                .unwrap();
        let acc_ok =
            Spake2Acceptor::new(b"123456", session_id, dev_b.device_id(), dev_a.device_id())
                .unwrap();
        let pa_ok = *init_ok.public_share();
        let pb_ok = *acc_ok.public_share();
        let kb = init_ok.finish(&pb_ok).unwrap();
        let ka = acc_ok.finish(&pa_ok).unwrap();

        let mut bad_cb = *kb.confirm_b();
        bad_cb[0] ^= 0x80;
        assert_eq!(
            ka.verify_confirm_b(&bad_cb).unwrap_err(),
            Spake2Error::ConfirmationFailed
        );

        let mut bad_ca = *ka.confirm_a();
        bad_ca[31] ^= 0x01;
        assert_eq!(
            kb.verify_confirm_a(&bad_ca).unwrap_err(),
            Spake2Error::ConfirmationFailed
        );

        let mut bad_rmac = *kb.receipt_mac();
        bad_rmac[15] ^= 0xFF;
        assert_eq!(
            ka.verify_receipt_mac(&bad_rmac).unwrap_err(),
            Spake2Error::ReceiptMacFailed
        );
    }

    #[test]
    fn invalid_off_curve_and_identity_points_rejected() {
        let dev_a = DeviceIdentity::from_seeds([0x51; 32], [0x52; 32]);
        let dev_b = DeviceIdentity::from_seeds([0x61; 32], [0x62; 32]);
        let session_id = [0x88; 16];

        let init =
            Spake2Initiator::new(b"999999", session_id, dev_b.device_id(), dev_a.device_id())
                .unwrap();
        let acc = Spake2Acceptor::new(b"999999", session_id, dev_b.device_id(), dev_a.device_id())
            .unwrap();

        // Compressed SEC1 (33B) rejected
        assert_eq!(
            init.compute_shared_point(&RFC9382_P256_N_COMPRESSED)
                .unwrap_err(),
            Spake2Error::InvalidPointEncoding
        );
        // Identity SEC1 (0x00) rejected
        assert_eq!(
            init.compute_shared_point(&[0x00]).unwrap_err(),
            Spake2Error::InvalidPointEncoding
        );
        // Off-curve 65-byte point rejected
        let mut tampered_pb = *acc.public_share();
        tampered_pb[64] ^= 0x01;
        assert_eq!(
            init.compute_shared_point(&tampered_pb).unwrap_err(),
            Spake2Error::PointNotOnCurve
        );
        let mut tampered_pa = *init.public_share();
        tampered_pa[10] ^= 0x01;
        assert_eq!(
            acc.compute_shared_point(&tampered_pa).unwrap_err(),
            Spake2Error::PointNotOnCurve
        );

        // Crafted pB = w * N forces K = x * (pB - w*N) = x * O = O (identity) -> MUST reject!
        let w = derive_spake2_w(b"999999", &session_id, dev_a.device_id()).unwrap();
        let evil_pb = encode_uncompressed_point(&(generator_n() * w)).unwrap();
        assert_eq!(
            init.compute_shared_point(&evil_pb).unwrap_err(),
            Spake2Error::IdentityPoint
        );

        // Crafted pA = w * M forces K = y * (pA - w*M) = O (identity) -> MUST reject!
        let evil_pa = encode_uncompressed_point(&(generator_m() * w)).unwrap();
        assert_eq!(
            acc.compute_shared_point(&evil_pa).unwrap_err(),
            Spake2Error::IdentityPoint
        );

        // Zero ephemeral scalar rejected
        assert_eq!(
            Spake2Initiator::from_scalar(w, Scalar::ZERO, session_id, "b", "a").unwrap_err(),
            Spake2Error::ZeroScalar
        );
        assert_eq!(
            Spake2Acceptor::from_scalar(w, Scalar::ZERO, session_id, "b", "a").unwrap_err(),
            Spake2Error::ZeroScalar
        );

        // Zero password scalar w rejected
        assert_eq!(
            Spake2Initiator::from_scalar(Scalar::ZERO, Scalar::ONE, session_id, "b", "a")
                .unwrap_err(),
            Spake2Error::ZeroPasswordScalar
        );
        assert_eq!(
            Spake2Acceptor::from_scalar(Scalar::ZERO, Scalar::ONE, session_id, "b", "a")
                .unwrap_err(),
            Spake2Error::ZeroPasswordScalar
        );
    }

    #[test]
    fn hello_ack_signature_and_tamper_rejection() {
        let dev_a = DeviceIdentity::from_seeds([0xA1; 32], [0xA2; 32]);
        let dev_b = DeviceIdentity::from_seeds([0xB1; 32], [0xB2; 32]);
        let session_id = [0x10; 16];
        let init =
            Spake2Initiator::new(b"112233", session_id, dev_b.device_id(), dev_a.device_id())
                .unwrap();
        let acc = Spake2Acceptor::new(b"112233", session_id, dev_b.device_id(), dev_a.device_id())
            .unwrap();

        let mut payload = HelloAckPayload {
            session_id,
            a_device_id: dev_a.device_id().to_string(),
            a_group_id: group_id_from_bytes(&[0x33; 16]),
            a_kx_pub: *dev_a.kx_public(),
            p_b: acc.public_share().to_vec(),
            nonce_a: [0x11; 16],
            nonce_b: [0x22; 16],
            b_device_id: dev_b.device_id().to_string(),
            b_sign_pub: *dev_b.sign_public(),
            b_kx_pub: *dev_b.kx_public(),
            p_a: init.public_share().to_vec(),
            a_roster_head_hashes: vec!["head_z".into(), "head_a".into()],
            expires_at_ms: 1_700_000_000_000,
        };

        let sig = payload.sign(dev_a.sign_secret());
        assert!(payload.verify(dev_a.sign_public(), &sig).is_ok());

        // Order of roster_head_hashes is canonicalized (sorted), so reordering still verifies
        let mut reordered = payload.clone();
        reordered.a_roster_head_hashes.reverse();
        assert!(reordered.verify(dev_a.sign_public(), &sig).is_ok());

        // Tampering any field invalidates A_sig
        payload.expires_at_ms += 1;
        assert_eq!(
            payload.verify(dev_a.sign_public(), &sig).unwrap_err(),
            Spake2Error::SignatureVerificationFailed
        );
    }

    #[test]
    fn join_intent_sign_verify_and_transcript_hash_flip_rejected() {
        let dev_a = DeviceIdentity::from_seeds([0xC1; 32], [0xC2; 32]);
        let dev_b = DeviceIdentity::from_seeds([0xD1; 32], [0xD2; 32]);
        let dev_other = DeviceIdentity::from_seeds([0xE1; 32], [0xE2; 32]);
        let group_id = group_id_from_bytes(&[0x44; 16]);
        let other_group_id = group_id_from_bytes(&[0x45; 16]);

        let mut intent = JoinIntent {
            protocol_version: 4,
            group_id: group_id.clone(),
            inviter_device_id: dev_a.device_id().to_string(),
            inviter_sign_pub: *dev_a.sign_public(),
            target_device_id: dev_b.device_id().to_string(),
            target_sign_pub: *dev_b.sign_public(),
            target_kx_pub: *dev_b.kx_public(),
            requested_role: MemberRole::Member,
            session_id: [0x21; 16],
            nonce_a: [0x22; 16],
            nonce_b: [0x23; 16],
            spake_transcript_hash: [0xEE; 32],
            roster_head_hashes: vec!["h2".into(), "h1".into()],
            expires_at_ms: 1_800_000_000_000,
            display_name: "Workstation".into(),
            platform: "linux".into(),
            member_acceptance_sig: Vec::new(),
        };
        intent.sign(dev_b.sign_secret()).unwrap();
        assert!(intent.verify_historical_signature_only().is_ok());

        let live_ctx = LivePairingSessionContext {
            expected_group_id: &group_id,
            expected_inviter_device_id: dev_a.device_id(),
            expected_inviter_sign_pub: dev_a.sign_public(),
            expected_session_id: &[0x21; 16],
            expected_nonce_a: &[0x22; 16],
            expected_nonce_b: &[0x23; 16],
            expected_spake_transcript_hash: &[0xEE; 32],
            now_ms: 1_800_000_000_000,
        };
        assert!(intent.verify_against_session(&live_ctx).is_ok());

        // Expired live session rejected (now_ms > expires_at_ms)
        let expired_ctx = LivePairingSessionContext {
            now_ms: 1_800_000_000_001,
            ..live_ctx
        };
        assert_eq!(
            intent.verify_against_session(&expired_ctx).unwrap_err(),
            Spake2Error::JoinIntentExpired
        );

        // Cross-session transplant: wrong spake_transcript_hash
        let wrong_transcript = [0xEF; 32];
        assert_eq!(
            intent
                .verify_against_session(&LivePairingSessionContext {
                    expected_spake_transcript_hash: &wrong_transcript,
                    ..live_ctx
                })
                .unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("spake_transcript_hash")
        );

        // Cross-session transplant: wrong session_id
        let wrong_sid = [0x29; 16];
        assert_eq!(
            intent
                .verify_against_session(&LivePairingSessionContext {
                    expected_session_id: &wrong_sid,
                    ..live_ctx
                })
                .unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("session_id")
        );

        // Cross-session transplant: wrong nonce_a
        let wrong_na = [0x2A; 16];
        assert_eq!(
            intent
                .verify_against_session(&LivePairingSessionContext {
                    expected_nonce_a: &wrong_na,
                    ..live_ctx
                })
                .unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("nonce_a")
        );

        // Cross-session transplant: wrong nonce_b
        let wrong_nb = [0x2B; 16];
        assert_eq!(
            intent
                .verify_against_session(&LivePairingSessionContext {
                    expected_nonce_b: &wrong_nb,
                    ..live_ctx
                })
                .unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("nonce_b")
        );

        // Cross-session transplant: wrong group_id
        assert_eq!(
            intent
                .verify_against_session(&LivePairingSessionContext {
                    expected_group_id: &other_group_id,
                    ..live_ctx
                })
                .unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("group_id")
        );

        // Cross-session transplant: wrong inviter_device_id
        assert_eq!(
            intent
                .verify_against_session(&LivePairingSessionContext {
                    expected_inviter_device_id: dev_other.device_id(),
                    expected_inviter_sign_pub: dev_other.sign_public(),
                    ..live_ctx
                })
                .unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("inviter_device_id")
        );

        // Cross-session transplant: wrong inviter_sign_pub
        assert_eq!(
            intent
                .verify_against_session(&LivePairingSessionContext {
                    expected_inviter_sign_pub: dev_other.sign_public(),
                    ..live_ctx
                })
                .unwrap_err(),
            Spake2Error::JoinIntentSessionMismatch("inviter_sign_pub")
        );

        // Flip 1 bit of spake_transcript_hash -> MUST reject signature
        let mut flipped = intent.clone();
        flipped.spake_transcript_hash[0] ^= 0x01;
        assert_eq!(
            flipped.verify_historical_signature_only().unwrap_err(),
            Spake2Error::SignatureVerificationFailed
        );

        // Wrong protocol version -> MUST reject
        let mut wrong_ver = intent.clone();
        wrong_ver.protocol_version = 3;
        assert_eq!(
            wrong_ver.verify_historical_signature_only().unwrap_err(),
            Spake2Error::UnsupportedProtocolVersion(3)
        );
    }

    #[test]
    fn signed_invite_uri_encode_decode_tamper_expiry_and_redaction() {
        let inviter = DeviceIdentity::from_seeds([0x71; 32], [0x72; 32]);
        let session_id = [0x99; 16];
        let token = [0x4Du8; 16];
        let commitment = compute_token_commitment(&session_id, &token);

        let invite = SignedInvite {
            version: 4,
            session_id,
            group_id: group_id_from_bytes(&[0x73; 16]),
            inviter_device_id: inviter.device_id().to_string(),
            inviter_sign_pub: *inviter.sign_public(),
            inviter_name: "Alice Mac".into(),
            endpoints: vec!["192.168.1.10:49321".into(), "10.0.0.5:49321".into()],
            relay_hint: Some("wss://relay.example.invalid".into()),
            join_mode: JoinMode::OneTimeTokenConfirm,
            token_commitment: Some(commitment),
            expires_at_ms: 10_000,
            inviter_signature: Vec::new(),
            ephemeral_join_token: Some(token),
        };

        let uri = encode_signed_invite(&invite, inviter.sign_secret()).unwrap();
        assert!(uri.starts_with(INVITE_URI_PREFIX));

        // Valid decode at boundary timestamp
        let decoded = decode_and_verify_invite(&uri, 10_000).unwrap();
        assert_eq!(decoded.version, 4);
        assert_eq!(decoded.session_id, session_id);
        assert_eq!(decoded.group_id, invite.group_id);
        assert_eq!(decoded.endpoints, invite.endpoints);
        assert_eq!(decoded.relay_hint, invite.relay_hint);
        assert_eq!(decoded.join_mode, JoinMode::OneTimeTokenConfirm);
        assert_eq!(decoded.token_commitment, Some(commitment));
        assert_eq!(decoded.ephemeral_join_token, Some(token));

        // Expiry rejection
        assert_eq!(
            decode_and_verify_invite(&uri, 10_001).unwrap_err(),
            Spake2Error::InviteExpired
        );

        // 1-byte tamper in raw binary payload MUST fail verification
        let raw_b64 = uri.strip_prefix(INVITE_URI_PREFIX).unwrap();
        let mut raw = URL_SAFE_NO_PAD.decode(raw_b64).unwrap();
        // Flip a byte inside the inviter_name / payload area
        let mid = raw.len() / 2;
        raw[mid] ^= 0x01;
        let tampered_uri = format!("{INVITE_URI_PREFIX}{}", URL_SAFE_NO_PAD.encode(&raw));
        assert!(decode_and_verify_invite(&tampered_uri, 5_000).is_err());

        // PIN_REQUIRED mode roundtrip (no token / no commitment)
        let pin_invite = SignedInvite {
            join_mode: JoinMode::PinRequired,
            token_commitment: None,
            ephemeral_join_token: None,
            ..invite.clone()
        };
        let pin_uri = encode_signed_invite(&pin_invite, inviter.sign_secret()).unwrap();
        let decoded_pin = decode_and_verify_invite(&pin_uri, 5_000).unwrap();
        assert_eq!(decoded_pin.join_mode, JoinMode::PinRequired);
        assert!(decoded_pin.ephemeral_join_token.is_none());

        // Redaction test (multiple URIs + JSON + idempotency)
        let log_line = format!("pairing with uri=\"{uri}\" fallback=({pin_uri}) ok");
        let redacted = redact_invite_uris(&log_line);
        assert_eq!(
            redacted,
            "pairing with uri=\"npp4://v4/<REDACTED>\" fallback=(npp4://v4/<REDACTED>) ok"
        );
        assert_eq!(redact_invite_uris(&redacted), redacted);

        // Debug redacts ephemeral_join_token
        let dbg = format!("{decoded:?}");
        assert!(!dbg.contains(&hex::encode(token)));
        assert!(dbg.contains("<REDACTED>"));
    }

    #[test]
    fn ephemeral_token_state_machine_full_lifecycle() {
        let t0 = 1_000_000u64;
        let mut sm = EphemeralTokenStateMachine::new(JoinMode::OneTimeTokenConfirm, t0).unwrap();
        assert_eq!(sm.state_at(t0), TokenState::Active);

        // ACTIVE -> PENDING_APPROVAL
        let deadline = sm.begin_approval("npd_claimant_1", t0 + 1_000).unwrap();
        assert_eq!(deadline, t0 + 1_000 + DEFAULT_APPROVAL_TIMEOUT_MS);

        // Concurrent probe gets HTTP 429 PAIRING_APPROVAL_BUSY without consuming
        let err = sm
            .begin_approval("npd_claimant_2", t0 + 2_000)
            .unwrap_err();
        assert_eq!(err, TokenError::ApprovalBusy);
        assert_eq!(err.http_status(), 429);
        assert_eq!(err.error_code(), "PAIRING_APPROVAL_BUSY");

        // Wrong claimant cannot consume
        assert_eq!(
            sm.approve_and_consume("npd_claimant_2", t0 + 3_000)
                .unwrap_err(),
            TokenError::ClaimantMismatch
        );

        // 60s timeout reverts PENDING_APPROVAL -> ACTIVE (token NOT burned!)
        assert_eq!(sm.state_at(deadline), TokenState::Active);

        // Subsequent claimant can now enter PENDING_APPROVAL and complete VerifyAck
        let _d2 = sm.begin_approval("npd_claimant_2", deadline + 500).unwrap();
        sm.approve_and_consume("npd_claimant_2", deadline + 2_000)
            .unwrap();
        assert_eq!(
            sm.state_at(deadline + 2_000),
            TokenState::Consumed {
                reason: TokenConsumeReason::Delivered
            }
        );

        // After consumption, all further probes get HTTP 410 PAIRING_INVITE_CONSUMED
        let err_consumed = sm
            .begin_approval("npd_claimant_3", deadline + 3_000)
            .unwrap_err();
        assert_eq!(err_consumed, TokenError::InviteConsumed);
        assert_eq!(err_consumed.http_status(), 410);
        assert_eq!(err_consumed.error_code(), "PAIRING_INVITE_CONSUMED");

        // Reject / revoke consumes permanently -> 410
        let mut sm_rej =
            EphemeralTokenStateMachine::new(JoinMode::OneTimeTokenConfirm, t0).unwrap();
        sm_rej.begin_approval("npd_claimant_a", t0 + 100).unwrap();
        sm_rej.reject_or_revoke(t0 + 200).unwrap();
        assert_eq!(
            sm_rej.state_at(t0 + 200),
            TokenState::Consumed {
                reason: TokenConsumeReason::RejectedOrRevoked
            }
        );
        assert_eq!(
            sm_rej.begin_approval("npd_claimant_b", t0 + 300).unwrap_err(),
            TokenError::InviteConsumed
        );

        // TTL expiry -> 410
        let mut sm_exp =
            EphemeralTokenStateMachine::new(JoinMode::OneTimeTokenConfirm, t0).unwrap();
        let after_ttl = t0 + DEFAULT_TOKEN_TTL_MS + 1;
        assert_eq!(
            sm_exp.state_at(after_ttl),
            TokenState::Consumed {
                reason: TokenConsumeReason::Expired
            }
        );
        assert_eq!(
            sm_exp.begin_approval("npd_late", after_ttl).unwrap_err(),
            TokenError::InviteConsumed
        );

        // Unattended mode consumes immediately on first delivery, rejects second with 410
        let mut sm_unatt =
            EphemeralTokenStateMachine::new(JoinMode::OneTimeTokenUnattended, t0).unwrap();
        assert_eq!(
            sm_unatt.begin_approval("npd_x", t0 + 10).unwrap_err(),
            TokenError::InvalidMode
        );
        sm_unatt.consume_unattended(t0 + 10).unwrap();
        assert_eq!(
            sm_unatt.consume_unattended(t0 + 20).unwrap_err(),
            TokenError::InviteConsumed
        );

        // PinRequired cannot construct an EphemeralTokenStateMachine
        assert_eq!(
            EphemeralTokenStateMachine::new(JoinMode::PinRequired, t0).unwrap_err(),
            TokenError::InvalidMode
        );
    }
}

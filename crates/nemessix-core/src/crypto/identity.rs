//! Self-certifying device identities, Ed25519/X25519 primitives, and privacy-preserving
//! `machineHint` derivation (RFC-004 v2.1 §2.1).
//!
//! - `deviceId = "npd_" || Base32Lower(SHA-256("nemessixpaste-device-id-v4" || IK_sign_pub)[0..16])`
//! - `machineHint = Hex(HMAC-SHA256(groupHintKey, "np-v4-mhint" || osHardwareUuid)[0..8])`
//!   with immediate `zeroize` of raw `osHardwareUuid` in memory.

use ed25519_dalek::{Signature, Signer, SigningKey, VerifyingKey};
use hmac::{Hmac, Mac};
use rand_core::{OsRng, RngCore};
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;
use x25519_dalek::{PublicKey as X25519PublicKey, StaticSecret as X25519StaticSecret};
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

type HmacSha256 = Hmac<Sha256>;

pub const DEVICE_ID_DOMAIN: &[u8] = b"nemessixpaste-device-id-v4";
pub const MACHINE_HINT_DOMAIN: &[u8] = b"np-v4-mhint";
pub const DEVICE_ID_PREFIX: &str = "npd_";
pub const GROUP_ID_PREFIX: &str = "npg_";

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum IdentityError {
    InvalidPublicKey,
    InvalidSignature,
    LowOrderDhPoint,
    DeviceIdMismatch,
}

impl std::fmt::Display for IdentityError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::InvalidPublicKey => write!(f, "invalid Ed25519/X25519 public key"),
            Self::InvalidSignature => write!(f, "Ed25519 signature verification failed"),
            Self::LowOrderDhPoint => write!(f, "X25519 DH produced all-zero low-order shared secret"),
            Self::DeviceIdMismatch => write!(f, "deviceId does not match self-certifying signPublicKey"),
        }
    }
}

impl std::error::Error for IdentityError {}

/// Complete long-term device identity (`IK_sign` + `IK_kx` + self-certifying `deviceId`).
/// Private keys are zeroized on drop.
#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct DeviceIdentity {
    sign_secret: [u8; 32],
    kx_secret: [u8; 32],
    #[zeroize(skip)]
    sign_public: [u8; 32],
    #[zeroize(skip)]
    kx_public: [u8; 32],
    #[zeroize(skip)]
    device_id: String,
}

impl std::fmt::Debug for DeviceIdentity {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("DeviceIdentity")
            .field("device_id", &self.device_id)
            .field("sign_public", &hex::encode(self.sign_public))
            .field("kx_public", &hex::encode(self.kx_public))
            .finish_non_exhaustive()
    }
}

impl DeviceIdentity {
    /// Generate a fresh random Ed25519 + X25519 device identity using OS CSPRNG.
    pub fn generate() -> Self {
        let mut sign_seed = Zeroizing::new([0u8; 32]);
        let mut kx_seed = Zeroizing::new([0u8; 32]);
        OsRng.fill_bytes(&mut *sign_seed);
        OsRng.fill_bytes(&mut *kx_seed);
        Self::from_seeds(*sign_seed, *kx_seed)
    }

    /// Deterministically derive a `DeviceIdentity` from explicit 32-byte Ed25519 and X25519 seeds.
    pub fn from_seeds(sign_secret: [u8; 32], kx_secret: [u8; 32]) -> Self {
        let signing_key = SigningKey::from_bytes(&sign_secret);
        let sign_public = signing_key.verifying_key().to_bytes();

        let x_static = X25519StaticSecret::from(kx_secret);
        let kx_public = X25519PublicKey::from(&x_static).to_bytes();

        let device_id = derive_device_id(&sign_public);
        Self {
            sign_secret,
            kx_secret,
            sign_public,
            kx_public,
            device_id,
        }
    }

    pub fn device_id(&self) -> &str {
        &self.device_id
    }

    pub fn sign_public(&self) -> &[u8; 32] {
        &self.sign_public
    }

    pub fn kx_public(&self) -> &[u8; 32] {
        &self.kx_public
    }

    pub fn sign_secret(&self) -> &[u8; 32] {
        &self.sign_secret
    }

    pub fn kx_secret(&self) -> &[u8; 32] {
        &self.kx_secret
    }

    /// Sign arbitrary message bytes (callers must pass `CanonicalWriter v4` bytes).
    pub fn sign(&self, message: &[u8]) -> [u8; 64] {
        ed25519_sign(&self.sign_secret, message)
    }

    /// Perform X25519 Diffie-Hellman with a peer public key, rejecting low-order points.
    pub fn dh(&self, peer_kx_pub: &[u8; 32]) -> Result<Zeroizing<[u8; 32]>, IdentityError> {
        x25519_dh(&self.kx_secret, peer_kx_pub)
    }
}

/// RFC 4648 lowercase unpadded Base32 encoding.
pub fn base32_lower_nopad(input: &[u8]) -> String {
    const ALPHABET: &[u8; 32] = b"abcdefghijklmnopqrstuvwxyz234567";
    let mut out = String::with_capacity((input.len() * 8).div_ceil(5));
    let mut acc: u32 = 0;
    let mut bits: u32 = 0;
    for &b in input {
        acc = (acc << 8) | u32::from(b);
        bits += 8;
        while bits >= 5 {
            bits -= 5;
            let idx = ((acc >> bits) & 0x1F) as usize;
            out.push(ALPHABET[idx] as char);
        }
    }
    if bits > 0 {
        let idx = ((acc << (5 - bits)) & 0x1F) as usize;
        out.push(ALPHABET[idx] as char);
    }
    out
}

/// Derive self-certifying `deviceId` (30 chars: `"npd_"` + 26 lowercase Base32 chars).
///
/// `deviceId = "npd_" || Base32Lower(SHA-256("nemessixpaste-device-id-v4" || IK_sign_pub)[0..16])`
pub fn derive_device_id(sign_pub: &[u8; 32]) -> String {
    let mut hasher = Sha256::new();
    hasher.update(DEVICE_ID_DOMAIN);
    hasher.update(sign_pub);
    let digest = hasher.finalize();
    format!("{DEVICE_ID_PREFIX}{}", base32_lower_nopad(&digest[..16]))
}

/// Verify that `device_id` matches `derive_device_id(sign_pub)`.
pub fn verify_device_id(device_id: &str, sign_pub: &[u8; 32]) -> bool {
    let expected = derive_device_id(sign_pub);
    device_id.len() == expected.len()
        && bool::from(device_id.as_bytes().ct_eq(expected.as_bytes()))
}

/// Generate a fresh random `groupId` (30 chars: `"npg_"` + 26 lowercase Base32 chars).
pub fn generate_group_id() -> String {
    let mut raw = [0u8; 16];
    OsRng.fill_bytes(&mut raw);
    format!("{GROUP_ID_PREFIX}{}", base32_lower_nopad(&raw))
}

/// Derive a 30-char `groupId` deterministically from 16 bytes (for testing/vectors).
pub fn group_id_from_bytes(raw: &[u8; 16]) -> String {
    format!("{GROUP_ID_PREFIX}{}", base32_lower_nopad(raw))
}

/// Generate a fresh 32-byte random `groupHintKey`.
pub fn generate_group_hint_key() -> Zeroizing<[u8; 32]> {
    let mut key = Zeroizing::new([0u8; 32]);
    OsRng.fill_bytes(&mut *key);
    key
}

/// Compute privacy-preserving `machineHint` (16 lowercase hex chars) and **immediately zeroize**
/// the raw `os_hardware_uuid` buffer before returning (RFC-004 §2.1, AG-001).
///
/// `machineHint = Hex(HMAC-SHA256(groupHintKey, "np-v4-mhint" || osHardwareUuid)[0..8])`
pub fn compute_machine_hint(group_hint_key: &[u8; 32], os_hardware_uuid: &mut Vec<u8>) -> String {
    let mut mac = <HmacSha256 as Mac>::new_from_slice(group_hint_key)
        .expect("HMAC-SHA256 accepts any key length");
    mac.update(MACHINE_HINT_DOMAIN);
    mac.update(os_hardware_uuid.as_slice());
    let tag = mac.finalize().into_bytes();

    // Immediately zeroize and clear raw OS hardware UUID (never persist/log/propagate).
    os_hardware_uuid.zeroize();
    os_hardware_uuid.clear();

    hex::encode(&tag[..8])
}

/// Compute Ed25519 signature over `message`.
pub fn ed25519_sign(secret: &[u8; 32], message: &[u8]) -> [u8; 64] {
    let signing_key = SigningKey::from_bytes(secret);
    signing_key.sign(message).to_bytes()
}

/// Verify Ed25519 signature over `message` with strict RFC 8032 / canonical verification.
pub fn ed25519_verify(
    public_key: &[u8; 32],
    message: &[u8],
    signature: &[u8; 64],
) -> Result<(), IdentityError> {
    ed25519_verify_strict(public_key, message, signature)
}

/// Strict RFC 8032 Ed25519 verification rejecting small-order / non-canonical encodings.
pub fn ed25519_verify_strict(
    public_key: &[u8; 32],
    message: &[u8],
    signature: &[u8; 64],
) -> Result<(), IdentityError> {
    let vk = VerifyingKey::from_bytes(public_key).map_err(|_| IdentityError::InvalidPublicKey)?;
    let sig = Signature::from_bytes(signature);
    vk.verify_strict(message, &sig)
        .map_err(|_| IdentityError::InvalidSignature)
}

/// Returns `true` if `pub_key` is all-zero or any RFC 7748 low-order / torsion Curve25519 point.
///
/// Uses constant-time multiplication by a fixed clamped scalar (`[0x09; 32]`): every low-order
/// Curve25519/twist point (orders 1, 2, 4, 8, including non-canonical encodings `p`, `p + 1`, etc.)
/// maps to the all-zero output `[0u8; 32]`.
pub fn is_low_order_x25519_public_key(pub_key: &[u8; 32]) -> bool {
    let is_zero = pub_key.ct_eq(&[0u8; 32]);
    let probe = X25519StaticSecret::from([0x09u8; 32]);
    let shared = Zeroizing::new(probe.diffie_hellman(&X25519PublicKey::from(*pub_key)).to_bytes());
    let dh_is_zero = shared.ct_eq(&[0u8; 32]);
    bool::from(is_zero | dh_is_zero)
}

/// Compute X25519 shared secret and reject all-zero (low-order / non-contributory) outputs.
pub fn x25519_dh(
    secret: &[u8; 32],
    peer_pub: &[u8; 32],
) -> Result<Zeroizing<[u8; 32]>, IdentityError> {
    let sk = X25519StaticSecret::from(*secret);
    let pk = X25519PublicKey::from(*peer_pub);
    let shared = sk.diffie_hellman(&pk);
    let out = Zeroizing::new(shared.to_bytes());
    let is_zero = bool::from(out.ct_eq(&[0u8; 32]));
    if is_zero {
        return Err(IdentityError::LowOrderDhPoint);
    }
    Ok(out)
}

/// Derive X25519 public key from a 32-byte private key.
pub fn x25519_public_from_secret(secret: &[u8; 32]) -> [u8; 32] {
    let sk = X25519StaticSecret::from(*secret);
    X25519PublicKey::from(&sk).to_bytes()
}

/// Generate a fresh random X25519 keypair `(secret, public)`.
pub fn generate_x25519_keypair() -> (Zeroizing<[u8; 32]>, [u8; 32]) {
    let mut secret = Zeroizing::new([0u8; 32]);
    OsRng.fill_bytes(&mut *secret);
    let pub_key = x25519_public_from_secret(&secret);
    (secret, pub_key)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn device_id_is_30_chars_and_self_certifying() {
        let id = DeviceIdentity::from_seeds([0x11; 32], [0x22; 32]);
        assert!(id.device_id().starts_with("npd_"));
        assert_eq!(id.device_id().len(), 30);
        assert!(verify_device_id(id.device_id(), id.sign_public()));

        let mut tampered_pub = *id.sign_public();
        tampered_pub[0] ^= 0x01;
        assert!(!verify_device_id(id.device_id(), &tampered_pub));
    }

    #[test]
    fn machine_hint_is_16_hex_and_zeroizes_uuid_immediately() {
        let key = [0x42u8; 32];
        let mut uuid = b"550E8400-E29B-41D4-A716-446655440000".to_vec();
        let hint = compute_machine_hint(&key, &mut uuid);
        assert_eq!(hint.len(), 16);
        assert!(hint.chars().all(|c| c.is_ascii_hexdigit() && !c.is_ascii_uppercase()));
        assert!(uuid.is_empty());

        // Same key + same UUID yields deterministic identical hint
        let mut uuid2 = b"550E8400-E29B-41D4-A716-446655440000".to_vec();
        let hint2 = compute_machine_hint(&key, &mut uuid2);
        assert_eq!(hint, hint2);

        // Different key yields different hint
        let mut uuid3 = b"550E8400-E29B-41D4-A716-446655440000".to_vec();
        let hint3 = compute_machine_hint(&[0x43u8; 32], &mut uuid3);
        assert_ne!(hint, hint3);
    }

    #[test]
    fn x25519_rejects_all_zero_low_order_point() {
        let sk = [0x09u8; 32];
        assert_eq!(
            x25519_dh(&sk, &[0u8; 32]).unwrap_err(),
            IdentityError::LowOrderDhPoint
        );
    }

    #[test]
    fn ed25519_sign_and_verify_strict() {
        let id = DeviceIdentity::generate();
        let msg = b"canonical message";
        let sig = id.sign(msg);
        assert!(ed25519_verify(id.sign_public(), msg, &sig).is_ok());
        assert!(ed25519_verify_strict(id.sign_public(), msg, &sig).is_ok());
        assert!(ed25519_verify(id.sign_public(), b"tampered", &sig).is_err());
        assert!(ed25519_verify_strict(id.sign_public(), b"tampered", &sig).is_err());
    }

    #[test]
    fn ed25519_verify_rejects_small_order_keys_and_malleable_signatures() {
        let msg = b"small-order-and-malleability-test";

        // 1. Identity point (order 1): [1, 0, ..., 0] with R = identity, S = 0
        // Non-strict Ed25519 verification would accept 0*B == O + k*O, strict MUST reject.
        let mut identity_pt = [0u8; 32];
        identity_pt[0] = 1;
        let mut sig_id = [0u8; 64];
        sig_id[..32].copy_from_slice(&identity_pt);
        assert!(ed25519_verify(&identity_pt, msg, &sig_id).is_err());
        assert!(ed25519_verify_strict(&identity_pt, msg, &sig_id).is_err());

        // 2. Order-2 point (0, -1 mod p): [0xec, 0xff, ..., 0xff, 0x7f]
        let mut order2_pt = [0xffu8; 32];
        order2_pt[0] = 0xec;
        order2_pt[31] = 0x7f;
        let mut sig_order2 = [0u8; 64];
        sig_order2[..32].copy_from_slice(&order2_pt);
        assert!(ed25519_verify(&order2_pt, msg, &sig_order2).is_err());
        assert!(ed25519_verify(&order2_pt, msg, &sig_id).is_err());

        // 3. Malleable / non-canonical S: S' = S + L (Ed25519 group order L in little-endian)
        let id = DeviceIdentity::from_seeds([0x42; 32], [0x43; 32]);
        let valid_sig = id.sign(msg);
        assert!(ed25519_verify(id.sign_public(), msg, &valid_sig).is_ok());

        const ED25519_ORDER_L: [u8; 32] = [
            0xed, 0xd3, 0xf5, 0x5c, 0x1a, 0x63, 0x12, 0x58, 0xd6, 0x9c, 0xf7, 0xa2, 0xde, 0xf9,
            0xde, 0x14, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x10,
        ];
        let mut malleable_sig = valid_sig;
        let mut carry = 0u16;
        for i in 0..32 {
            let sum = u16::from(malleable_sig[32 + i]) + u16::from(ED25519_ORDER_L[i]) + carry;
            malleable_sig[32 + i] = (sum & 0xFF) as u8;
            carry = sum >> 8;
        }
        assert_eq!(carry, 0, "S + L fits in 256 bits since S < L < 2^253");
        assert_eq!(
            ed25519_verify(id.sign_public(), msg, &malleable_sig).unwrap_err(),
            IdentityError::InvalidSignature
        );

        // 4. Small-order R component rejected
        let mut small_r_sig = valid_sig;
        small_r_sig[..32].copy_from_slice(&identity_pt);
        assert_eq!(
            ed25519_verify(id.sign_public(), msg, &small_r_sig).unwrap_err(),
            IdentityError::InvalidSignature
        );
    }

    #[test]
    fn low_order_x25519_public_keys_detected() {
        let low_order_hex = [
            "0000000000000000000000000000000000000000000000000000000000000000", // 0
            "0100000000000000000000000000000000000000000000000000000000000000", // 1 (order 4)
            "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800", // order 8
            "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157", // order 8
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f", // p - 1 (order 2)
            "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f", // p (= 0)
            "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f", // p + 1 (= 1)
            "0000000000000000000000000000000000000000000000000000000000000080", // 0 with MSB set
        ];
        for h in low_order_hex {
            let pt: [u8; 32] = hex::decode(h).unwrap().try_into().unwrap();
            assert!(
                is_low_order_x25519_public_key(&pt),
                "expected low-order detection for {h}"
            );
        }

        // Valid X25519 public keys must NOT be flagged
        let mut basepoint = [0u8; 32];
        basepoint[0] = 9;
        assert!(!is_low_order_x25519_public_key(&basepoint));

        let id = DeviceIdentity::from_seeds([0x11; 32], [0x22; 32]);
        assert!(!is_low_order_x25519_public_key(id.kx_public()));
    }
}

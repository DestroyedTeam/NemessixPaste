//! NemessixPaste Shared Rust Core (`nemessix-core`).
//!
//! Single source of truth across macOS, Windows, Linux (and future iOS/Android/Web) for:
//! - (`text-core`) Two-stage offline Big Bang tokenization, flat-RTFD/RTF/HTML extraction,
//!   `CompositePasteItem` IR, IM XML codecs, P1-P6 paste profile planning, hashing & media;
//! - (`sync-core`) Pure-Rust RFC-004 v2.1 SyncGroup v4 cryptographic & protocol core:
//!   `CanonicalWriter v4`, Ed25519/X25519 self-certifying identities, RFC 9382 SPAKE2-P256,
//!   `Noise_XX_25519_ChaChaPoly_SHA256` with pre-payload `h_pre` identity binding,
//!   WS/HTTP AEAD + 256-bit anti-replay + response truncation guard, GSK/CEK/Manifest AEAD,
//!   causal DAG `SignedGroupRoster` (`compile_roster`), multi-channel routing & `channelGeneration`
//!   arbitration, and `(groupId, originDeviceId)` sliding high-watermark deduplication;
//! - Panic-safe C-ABI (`ffi`) for JVM JNA / native consumers.

#[cfg(feature = "text-core")]
pub mod bigbang;
#[cfg(feature = "text-core")]
pub mod composite;
#[cfg(feature = "text-core")]
pub mod extract;
#[cfg(feature = "text-core")]
pub mod fs_hash;
#[cfg(feature = "text-core")]
pub mod media;

#[cfg(feature = "sync-core")]
pub mod canonical;
#[cfg(feature = "sync-core")]
pub mod crypto;
#[cfg(feature = "sync-core")]
pub mod group;
#[cfg(feature = "sync-core")]
pub mod net;
#[cfg(feature = "sync-core")]
pub mod sync;

pub mod ffi;

pub const CORE_VERSION: &str = env!("CARGO_PKG_VERSION");

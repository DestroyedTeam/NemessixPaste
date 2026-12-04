//! NemessixPaste Shared Rust Core (`nemessix-core`).
//!
//! Single source of truth across macOS, Windows, Linux (and future iOS/Android/Web) for:
//! - Two-stage offline Big Bang tokenization (deterministic entity pre-pass + CJK/EN POS)
//!   and FTS5 search token generation;
//! - Cross-platform sub-item extraction & synthesis (`com.apple.flat-rtfd` v3 with page-alignment,
//!   streaming RTF `\pict`, HTML `data:`/`<svg>`/safe `file://`);
//! - Unified `CompositePasteItem` IR, WeChat/QQ RichEdit XML codecs, and `P1-P6` target-aware
//!   paste profile planning;
//! - Panic-safe C-ABI (`ffi`) for JVM JNA / native consumers.

pub mod bigbang;
pub mod composite;
pub mod extract;
pub mod ffi;
pub mod fs_hash;
pub mod media;

pub const CORE_VERSION: &str = env!("CARGO_PKG_VERSION");

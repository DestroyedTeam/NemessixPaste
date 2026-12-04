//! Fast header-only image probing and pure-Rust thumbnail generation.

pub mod probe;
pub mod thumbnail;

pub use probe::{probe_image_bytes, probe_image_file, ImageProbeResult};
pub use thumbnail::{generate_thumbnail, ThumbnailRequest, ThumbnailResult};

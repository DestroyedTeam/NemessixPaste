//! Header-only image dimension and format probing without full pixel decoding.
//!
//! Matches `DesktopImageHandler.readSize` semantics by returning stored pixel
//! dimensions (no JPEG EXIF orientation swap) while avoiding pixel-buffer allocation.

use imagesize::{Compression, ImageType};
use serde::{Deserialize, Serialize};
use std::fs::File;
use std::io::{BufRead, BufReader, Cursor, Seek};
use std::path::Path;

/// Probed image metadata extracted strictly from container/format headers.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ImageProbeResult {
    pub width: u32,
    pub height: u32,
    pub format: String,
    pub mime_type: String,
    pub file_size_bytes: Option<u64>,
}

/// Probes an image file on disk using buffered header reads without decoding pixels.
pub fn probe_image_file(path: &Path) -> Result<ImageProbeResult, String> {
    let file =
        File::open(path).map_err(|e| format!("failed to open image '{}': {e}", path.display()))?;
    let file_size = file
        .metadata()
        .map_err(|e| format!("failed to read metadata for '{}': {e}", path.display()))?
        .len();
    let reader = BufReader::with_capacity(16 * 1024, file);
    probe_reader(reader, Some(file_size))
}

/// Probes an in-memory image buffer or header slice without decoding pixels.
pub fn probe_image_bytes(bytes: &[u8]) -> Result<ImageProbeResult, String> {
    if bytes.len() < 12 {
        return Err(format!(
            "image data too short to probe: {} bytes (minimum 12)",
            bytes.len()
        ));
    }
    probe_reader(Cursor::new(bytes), None)
}

fn probe_reader<R: BufRead + Seek>(
    mut reader: R,
    file_size_bytes: Option<u64>,
) -> Result<ImageProbeResult, String> {
    // Keep cursor position intact between `reader_type` and `image_type.reader_size`:
    // WebP's parser reads the VP8/VP8L/VP8X FourCC immediately after the 12-byte header.
    let image_type = imagesize::reader_type(&mut reader)
        .map_err(|e| format!("failed to identify image format: {e}"))?;
    let size = image_type
        .reader_size(&mut reader)
        .map_err(|e| format!("failed to read image dimensions: {e}"))?;

    let width = u32::try_from(size.width)
        .map_err(|_| format!("image width exceeds u32 range: {}", size.width))?;
    let raw_height = u32::try_from(size.height)
        .map_err(|_| format!("image height exceeds u32 range: {}", size.height))?;
    // Top-down BMPs store a negative signed 32-bit height in BITMAPINFOHEADER.
    let height = if matches!(image_type, ImageType::Bmp) && (raw_height as i32) < 0 {
        (raw_height as i32).unsigned_abs()
    } else {
        raw_height
    };

    if width == 0 || height == 0 {
        return Err(format!(
            "invalid image dimensions: {}x{} (must be non-zero)",
            width, height
        ));
    }

    let (format, mime_type) = format_and_mime(image_type);
    Ok(ImageProbeResult {
        width,
        height,
        format: format.to_string(),
        mime_type: mime_type.to_string(),
        file_size_bytes,
    })
}

fn format_and_mime(image_type: ImageType) -> (&'static str, &'static str) {
    match image_type {
        ImageType::Jpeg => ("jpeg", "image/jpeg"),
        ImageType::Png => ("png", "image/png"),
        ImageType::Webp => ("webp", "image/webp"),
        ImageType::Gif => ("gif", "image/gif"),
        ImageType::Bmp => ("bmp", "image/bmp"),
        ImageType::Heif(Compression::Av1) => ("avif", "image/avif"),
        ImageType::Heif(_) => ("heif", "image/heic"),
        ImageType::Psd => ("psd", "image/vnd.adobe.photoshop"),
        ImageType::Tiff => ("tiff", "image/tiff"),
        ImageType::Ico => ("ico", "image/x-icon"),
        ImageType::Jxl => ("jxl", "image/jxl"),
        ImageType::Qoi => ("qoi", "image/qoi"),
        ImageType::Exr => ("exr", "image/x-exr"),
        ImageType::Hdr => ("hdr", "image/vnd.radiance"),
        ImageType::Dds => ("dds", "image/vnd-ms.dds"),
        ImageType::Ktx2 => ("ktx2", "image/ktx2"),
        ImageType::Pnm => ("pnm", "image/x-portable-anymap"),
        ImageType::Tga => ("tga", "image/x-tga"),
        ImageType::Ilbm => ("ilbm", "image/x-ilbm"),
        ImageType::Aseprite => ("aseprite", "application/octet-stream"),
        ImageType::Farbfeld => ("farbfeld", "application/octet-stream"),
        ImageType::Vtf => ("vtf", "application/octet-stream"),
        _ => ("unknown", "application/octet-stream"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;
    use std::path::PathBuf;
    use std::sync::atomic::{AtomicU64, Ordering};

    static TEST_COUNTER: AtomicU64 = AtomicU64::new(0);

    fn make_png_header(width: u32, height: u32) -> Vec<u8> {
        let mut out = Vec::with_capacity(33);
        out.extend_from_slice(b"\x89PNG\r\n\x1a\n");
        out.extend_from_slice(&13u32.to_be_bytes());
        out.extend_from_slice(b"IHDR");
        out.extend_from_slice(&width.to_be_bytes());
        out.extend_from_slice(&height.to_be_bytes());
        out.extend_from_slice(&[8, 6, 0, 0, 0, 0, 0, 0, 0]);
        out
    }

    fn make_jpeg_header(width: u16, height: u16) -> Vec<u8> {
        let mut out = Vec::new();
        // SOI
        out.extend_from_slice(&[0xFF, 0xD8]);
        // APP0 JFIF segment (length = 16: 2 length bytes + 14 payload bytes)
        out.extend_from_slice(&[0xFF, 0xE0, 0x00, 0x10]);
        out.extend_from_slice(b"JFIF\0\x01\x01\x00\x00\x01\x00\x01\x00\x00");
        // SOF0 baseline DCT segment
        out.extend_from_slice(&[0xFF, 0xC0, 0x00, 0x0B, 0x08]);
        out.extend_from_slice(&height.to_be_bytes());
        out.extend_from_slice(&width.to_be_bytes());
        out.extend_from_slice(&[0x03, 0x01, 0x11, 0x00]);
        out
    }

    fn make_gif_header(width: u16, height: u16) -> Vec<u8> {
        let mut out = Vec::with_capacity(13);
        out.extend_from_slice(b"GIF89a");
        out.extend_from_slice(&width.to_le_bytes());
        out.extend_from_slice(&height.to_le_bytes());
        out.extend_from_slice(&[0x00, 0x00, 0x00]);
        out
    }

    fn make_bmp_header(width: u32, height: i32) -> Vec<u8> {
        let mut out = Vec::with_capacity(26);
        out.extend_from_slice(b"BM");
        out.extend_from_slice(&[0u8; 12]);
        out.extend_from_slice(&40u32.to_le_bytes());
        out.extend_from_slice(&width.to_le_bytes());
        out.extend_from_slice(&(height as u32).to_le_bytes());
        out
    }

    fn make_webp_vp8x_header(width: u32, height: u32) -> Vec<u8> {
        let wm1 = width - 1;
        let hm1 = height - 1;
        let mut out = Vec::with_capacity(30);
        out.extend_from_slice(b"RIFF");
        out.extend_from_slice(&22u32.to_le_bytes());
        out.extend_from_slice(b"WEBP");
        out.extend_from_slice(b"VP8X");
        out.extend_from_slice(&10u32.to_le_bytes());
        out.extend_from_slice(&[0u8; 4]);
        out.extend_from_slice(&[wm1 as u8, (wm1 >> 8) as u8, (wm1 >> 16) as u8]);
        out.extend_from_slice(&[hm1 as u8, (hm1 >> 8) as u8, (hm1 >> 16) as u8]);
        out
    }

    fn make_webp_vp8l_header(width: u32, height: u32) -> Vec<u8> {
        let packed = ((width - 1) & 0x3FFF) | (((height - 1) & 0x3FFF) << 14);
        let mut out = Vec::with_capacity(25);
        out.extend_from_slice(b"RIFF");
        out.extend_from_slice(&17u32.to_le_bytes());
        out.extend_from_slice(b"WEBP");
        out.extend_from_slice(b"VP8L");
        out.extend_from_slice(&5u32.to_le_bytes());
        out.push(0x2F);
        out.extend_from_slice(&packed.to_le_bytes());
        out
    }

    fn make_webp_vp8_header(width: u16, height: u16) -> Vec<u8> {
        let mut out = Vec::with_capacity(30);
        out.extend_from_slice(b"RIFF");
        out.extend_from_slice(&22u32.to_le_bytes());
        out.extend_from_slice(b"WEBP");
        out.extend_from_slice(b"VP8 ");
        out.extend_from_slice(&10u32.to_le_bytes());
        out.extend_from_slice(&[0x00, 0x00, 0x00, 0x9D, 0x01, 0x2A]);
        out.extend_from_slice(&width.to_le_bytes());
        out.extend_from_slice(&height.to_le_bytes());
        out
    }

    #[test]
    fn test_probe_png_bytes_and_file() {
        let png = make_png_header(640, 480);
        let res = probe_image_bytes(&png).expect("probe png bytes");
        assert_eq!(
            res,
            ImageProbeResult {
                width: 640,
                height: 480,
                format: "png".to_string(),
                mime_type: "image/png".to_string(),
                file_size_bytes: None,
            }
        );

        let seq = TEST_COUNTER.fetch_add(1, Ordering::Relaxed);
        let path: PathBuf = std::env::temp_dir().join(format!(
            "nemessix_probe_test_{}_{}.png",
            std::process::id(),
            seq
        ));
        fs::write(&path, &png).expect("write temp png");
        let file_res = probe_image_file(&path);
        let _ = fs::remove_file(&path);
        let file_res = file_res.expect("probe png file");
        assert_eq!(file_res.width, 640);
        assert_eq!(file_res.height, 480);
        assert_eq!(file_res.format, "png");
        assert_eq!(file_res.mime_type, "image/png");
        assert_eq!(file_res.file_size_bytes, Some(png.len() as u64));
    }

    #[test]
    fn test_probe_jpeg_header() {
        let jpg = make_jpeg_header(1920, 1080);
        let res = probe_image_bytes(&jpg).expect("probe jpeg");
        assert_eq!(res.width, 1920);
        assert_eq!(res.height, 1080);
        assert_eq!(res.format, "jpeg");
        assert_eq!(res.mime_type, "image/jpeg");
        assert_eq!(res.file_size_bytes, None);
    }

    #[test]
    fn test_probe_gif_header() {
        let gif = make_gif_header(320, 240);
        let res = probe_image_bytes(&gif).expect("probe gif");
        assert_eq!(res.width, 320);
        assert_eq!(res.height, 240);
        assert_eq!(res.format, "gif");
        assert_eq!(res.mime_type, "image/gif");
    }

    #[test]
    fn test_probe_bmp_header_bottom_up_and_top_down() {
        let bmp = make_bmp_header(800, 600);
        let res = probe_image_bytes(&bmp).expect("probe bmp");
        assert_eq!(res.width, 800);
        assert_eq!(res.height, 600);
        assert_eq!(res.format, "bmp");
        assert_eq!(res.mime_type, "image/bmp");

        let top_down = make_bmp_header(800, -600);
        let res_td = probe_image_bytes(&top_down).expect("probe top-down bmp");
        assert_eq!(res_td.width, 800);
        assert_eq!(res_td.height, 600);
    }

    #[test]
    fn test_probe_webp_variants() {
        let vp8x = make_webp_vp8x_header(1024, 768);
        let r1 = probe_image_bytes(&vp8x).expect("probe webp vp8x");
        assert_eq!(r1.width, 1024);
        assert_eq!(r1.height, 768);
        assert_eq!(r1.format, "webp");
        assert_eq!(r1.mime_type, "image/webp");

        let vp8l = make_webp_vp8l_header(512, 384);
        let r2 = probe_image_bytes(&vp8l).expect("probe webp vp8l");
        assert_eq!(r2.width, 512);
        assert_eq!(r2.height, 384);
        assert_eq!(r2.format, "webp");

        let vp8 = make_webp_vp8_header(400, 300);
        let r3 = probe_image_bytes(&vp8).expect("probe webp vp8");
        assert_eq!(r3.width, 400);
        assert_eq!(r3.height, 300);
        assert_eq!(r3.format, "webp");
    }

    #[test]
    fn test_probe_rejects_invalid_and_zero_dimensions() {
        assert!(probe_image_bytes(b"").is_err());
        assert!(probe_image_bytes(b"short").is_err());
        assert!(probe_image_bytes(b"not an image header at all").is_err());
        assert!(probe_image_bytes(&make_png_header(0, 100)).is_err());
        assert!(probe_image_bytes(&make_png_header(100, 0)).is_err());
    }
}

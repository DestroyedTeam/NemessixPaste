//! Pure-Rust image thumbnail generation and Java-compatible `meta.properties` writer.
//!
//! Matches `DesktopThumbnailLoader.defaultSave` short-side scaling and metadata format
//! with atomic temporary-file writes.

use image::imageops::FilterType;
use image::{ImageFormat, ImageReader};
use serde::{Deserialize, Serialize};
use std::fs::{self, File};
use std::io::{BufWriter, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};

const MAX_THUMBNAIL_LONG_SIDE: u64 = 4096;
static TMP_COUNTER: AtomicU64 = AtomicU64::new(0);

fn default_short_side() -> u32 {
    200
}

/// Request payload for `generate_thumbnail`.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ThumbnailRequest {
    pub source_path: String,
    pub dest_path: String,
    #[serde(default)]
    pub meta_path: Option<String>,
    #[serde(default = "default_short_side")]
    pub target_short_side: u32,
}

/// Output dimensions and source byte size produced by `generate_thumbnail`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct ThumbnailResult {
    pub original_width: u32,
    pub original_height: u32,
    pub thumbnail_width: u32,
    pub thumbnail_height: u32,
    pub file_size_bytes: u64,
}

/// Decodes `req.source_path`, resizes to match the short-side thumbnail contract,
/// writes the PNG atomically to `req.dest_path`, and optionally writes Java
/// `Properties`-compatible metadata (`size=...`, `dimensions=W x H`) to `req.meta_path`.
pub fn generate_thumbnail(req: &ThumbnailRequest) -> Result<ThumbnailResult, String> {
    if req.source_path.is_empty() {
        return Err("source_path must not be empty".to_string());
    }
    if req.dest_path.is_empty() {
        return Err("dest_path must not be empty".to_string());
    }

    let src = Path::new(&req.source_path);
    let dest = Path::new(&req.dest_path);

    let file_size_bytes = fs::metadata(src)
        .map_err(|e| format!("failed to stat source image '{}': {e}", src.display()))?
        .len();

    let img = ImageReader::open(src)
        .map_err(|e| format!("failed to open source image '{}': {e}", src.display()))?
        .with_guessed_format()
        .map_err(|e| format!("failed to guess image format for '{}': {e}", src.display()))?
        .decode()
        .map_err(|e| format!("failed to decode image '{}': {e}", src.display()))?;

    let orig_w = img.width();
    let orig_h = img.height();
    if orig_w == 0 || orig_h == 0 {
        return Err(format!(
            "source image '{}' has invalid dimensions {}x{}",
            src.display(),
            orig_w,
            orig_h
        ));
    }

    let (thumb_w, thumb_h) = compute_thumbnail_dimensions(orig_w, orig_h, req.target_short_side);
    let resized = img.resize_exact(thumb_w, thumb_h, FilterType::Triangle);

    ensure_parent_dir(dest)?;
    let tmp_png = make_atomic_temp_path(dest);
    let write_res = (|| -> Result<(), String> {
        let file = File::create(&tmp_png).map_err(|e| {
            format!(
                "failed to create temp thumbnail '{}': {e}",
                tmp_png.display()
            )
        })?;
        let mut writer = BufWriter::new(file);
        resized
            .write_to(&mut writer, ImageFormat::Png)
            .map_err(|e| format!("failed to encode thumbnail PNG: {e}"))?;
        writer
            .flush()
            .map_err(|e| format!("failed to flush temp thumbnail '{}': {e}", tmp_png.display()))?;
        Ok(())
    })();

    if let Err(err) = write_res {
        let _ = fs::remove_file(&tmp_png);
        return Err(err);
    }
    atomic_rename(&tmp_png, dest)?;

    if let Some(ref mp) = req.meta_path {
        if !mp.is_empty() {
            let meta_dest = Path::new(mp);
            ensure_parent_dir(meta_dest)?;
            let meta_content = format!("size={file_size_bytes}\ndimensions={orig_w} x {orig_h}\n");
            write_text_atomic(meta_dest, &meta_content)?;
        }
    }

    Ok(ThumbnailResult {
        original_width: orig_w,
        original_height: orig_h,
        thumbnail_width: thumb_w,
        thumbnail_height: thumb_h,
        file_size_bytes,
    })
}

pub(crate) fn compute_thumbnail_dimensions(
    orig_w: u32,
    orig_h: u32,
    target_short_side: u32,
) -> (u32, u32) {
    let target = target_short_side.max(1);
    if orig_w <= orig_h {
        let thumb_h = ((target as u64 * orig_h as u64) / orig_w as u64)
            .clamp(1, MAX_THUMBNAIL_LONG_SIDE) as u32;
        (target, thumb_h)
    } else {
        let thumb_w = ((target as u64 * orig_w as u64) / orig_h as u64)
            .clamp(1, MAX_THUMBNAIL_LONG_SIDE) as u32;
        (thumb_w, target)
    }
}

fn ensure_parent_dir(path: &Path) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent).map_err(|e| {
                format!(
                    "failed to create parent directory '{}': {e}",
                    parent.display()
                )
            })?;
        }
    }
    Ok(())
}

fn make_atomic_temp_path(dest: &Path) -> PathBuf {
    let pid = std::process::id();
    let seq = TMP_COUNTER.fetch_add(1, Ordering::Relaxed);
    let mut os = dest.as_os_str().to_os_string();
    os.push(format!(".tmp.{pid}.{seq}"));
    PathBuf::from(os)
}

fn write_text_atomic(dest: &Path, content: &str) -> Result<(), String> {
    let tmp = make_atomic_temp_path(dest);
    let write_res = (|| -> Result<(), String> {
        let mut file = File::create(&tmp)
            .map_err(|e| format!("failed to create temp metadata '{}': {e}", tmp.display()))?;
        file.write_all(content.as_bytes())
            .map_err(|e| format!("failed to write temp metadata '{}': {e}", tmp.display()))?;
        file.flush()
            .map_err(|e| format!("failed to flush temp metadata '{}': {e}", tmp.display()))?;
        Ok(())
    })();

    if let Err(err) = write_res {
        let _ = fs::remove_file(&tmp);
        return Err(err);
    }
    atomic_rename(&tmp, dest)
}

fn atomic_rename(tmp: &Path, dest: &Path) -> Result<(), String> {
    match fs::rename(tmp, dest) {
        Ok(()) => Ok(()),
        Err(first_err) => {
            #[cfg(windows)]
            {
                if dest.exists() {
                    let _ = fs::remove_file(dest);
                    if fs::rename(tmp, dest).is_ok() {
                        return Ok(());
                    }
                }
            }
            let _ = fs::remove_file(tmp);
            Err(format!(
                "failed to move '{}' into '{}': {first_err}",
                tmp.display(),
                dest.display()
            ))
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::media::probe::probe_image_file;
    use image::{Rgba, RgbaImage};

    static TEST_DIR_COUNTER: AtomicU64 = AtomicU64::new(0);

    struct TempDirGuard {
        path: PathBuf,
    }

    impl TempDirGuard {
        fn new(label: &str) -> Self {
            let seq = TEST_DIR_COUNTER.fetch_add(1, Ordering::Relaxed);
            let path = std::env::temp_dir().join(format!(
                "nemessix_thumb_test_{}_{}_{}",
                std::process::id(),
                seq,
                label
            ));
            let _ = fs::remove_dir_all(&path);
            fs::create_dir_all(&path).expect("create temp test dir");
            Self { path }
        }
    }

    impl Drop for TempDirGuard {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.path);
        }
    }

    fn write_synthetic_png(path: &Path, width: u32, height: u32) {
        let img = RgbaImage::from_pixel(width, height, Rgba([0x33, 0x77, 0xBB, 0xFF]));
        img.save_with_format(path, ImageFormat::Png)
            .expect("save synthetic png");
    }

    #[test]
    fn test_landscape_600x400_thumbnail_and_meta() {
        let dir = TempDirGuard::new("landscape");
        let src = dir.path.join("src_600x400.png");
        let dest = dir.path.join("nested/out/thumb.png");
        let meta = dir.path.join("nested/meta/meta.properties");
        write_synthetic_png(&src, 600, 400);

        let expected_src_size = fs::metadata(&src).expect("stat src").len();
        let res = generate_thumbnail(&ThumbnailRequest {
            source_path: src.to_string_lossy().into_owned(),
            dest_path: dest.to_string_lossy().into_owned(),
            meta_path: Some(meta.to_string_lossy().into_owned()),
            target_short_side: 200,
        })
        .expect("generate 600x400 thumbnail");

        assert_eq!(
            res,
            ThumbnailResult {
                original_width: 600,
                original_height: 400,
                thumbnail_width: 300,
                thumbnail_height: 200,
                file_size_bytes: expected_src_size,
            }
        );

        let probed = probe_image_file(&dest).expect("probe output thumbnail");
        assert_eq!(probed.width, 300);
        assert_eq!(probed.height, 200);
        assert_eq!(probed.format, "png");

        let meta_text = fs::read_to_string(&meta).expect("read meta.properties");
        assert_eq!(
            meta_text,
            format!("size={expected_src_size}\ndimensions=600 x 400\n")
        );
    }

    #[test]
    fn test_portrait_300x900_thumbnail_and_meta() {
        let dir = TempDirGuard::new("portrait");
        let src = dir.path.join("src_300x900.png");
        let dest = dir.path.join("thumb_portrait.png");
        let meta = dir.path.join("portrait.properties");
        write_synthetic_png(&src, 300, 900);

        let expected_src_size = fs::metadata(&src).expect("stat src").len();
        let res = generate_thumbnail(&ThumbnailRequest {
            source_path: src.to_string_lossy().into_owned(),
            dest_path: dest.to_string_lossy().into_owned(),
            meta_path: Some(meta.to_string_lossy().into_owned()),
            target_short_side: 200,
        })
        .expect("generate 300x900 thumbnail");

        assert_eq!(res.original_width, 300);
        assert_eq!(res.original_height, 900);
        assert_eq!(res.thumbnail_width, 200);
        assert_eq!(res.thumbnail_height, 600);
        assert_eq!(res.file_size_bytes, expected_src_size);

        let probed = probe_image_file(&dest).expect("probe portrait thumbnail");
        assert_eq!(probed.width, 200);
        assert_eq!(probed.height, 600);
        assert_eq!(probed.format, "png");

        let meta_text = fs::read_to_string(&meta).expect("read portrait meta");
        assert_eq!(
            meta_text,
            format!("size={expected_src_size}\ndimensions=300 x 900\n")
        );
    }

    #[test]
    fn test_dimension_clamping_and_defaults() {
        assert_eq!(compute_thumbnail_dimensions(600, 400, 200), (300, 200));
        assert_eq!(compute_thumbnail_dimensions(300, 900, 200), (200, 600));
        assert_eq!(compute_thumbnail_dimensions(10_000, 10, 200), (4096, 200));
        assert_eq!(compute_thumbnail_dimensions(10, 10_000, 200), (200, 4096));
        assert_eq!(compute_thumbnail_dimensions(100, 100, 0), (1, 1));

        let req: ThumbnailRequest =
            serde_json::from_str(r#"{"sourcePath":"/a.png","destPath":"/b.png"}"#)
                .expect("deserialize ThumbnailRequest");
        assert_eq!(req.target_short_side, 200);
        assert!(req.meta_path.is_none());
    }
}

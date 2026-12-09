//! P1-P6 Target-Aware Paste Profile Planner.
//!
//! Maps `(TargetOs, foregroundAppName, optional windowTitle/urlHost, CompositeContentSummary)`
//! into a conflict-free projection profile (`P1..P6`) so NemessixPaste never triggers
//! Discord/Slack double-uploads, WeChat/QQ `CF_HDROP` text-drop hijacks, or browser `file://`
//! red-X images.

use serde::{Deserialize, Serialize};

use super::CompositeContentSummary;

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum TargetOs {
    Macos,
    Windows,
    Linux,
    WebExtension,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum TargetAppFamily {
    AndroidEmulator,
    PlainTerminalOrCode,
    WeChat,
    QqNtqq,
    FeishuLark,
    WeCom,
    DingTalk,
    Discord,
    Telegram,
    Slack,
    BrowserRichEditor,
    BrowserAttachmentSocial, // X / Twitter, Bilibili Dynamic/Column, WeChat OA fragile
    MicrosoftWord,
    WpsOffice,
    AppleNotesOrPages,
    LibreOffice,
    Typora,
    Obsidian,
    FileManager,
    Generic,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum PasteProfile {
    /// P1: Plain text only.
    P1PlainText,
    /// P2: Lossless single bitmap only (NO CF_HDROP / public.file-url / text/plain!).
    P2SingleImageBitmap,
    /// P3: Disk-materialized file list only (NO bitmap / HTML!).
    P3FileBatch,
    /// P4: Web/Electron rich HTML with bounded `data:image` + plain text fallback (NO file://, NO webarchive, NO CF_HDROP).
    P4WebRichInline,
    /// P5: Desktop Office / Apple TextKit rich doc (`RTF \pict` + `HTML data:image` + macOS `flat-rtfd` for Apple apps).
    P5NativeDocRich,
    /// P6: Attachment-separated sequential paste (or Windows native WeChat/QQ RichEdit XML when enabled).
    P6SplitOrNativeIm,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum PasteDeliveryMode {
    /// Single atomic clipboard write + paste keystroke.
    AtomicSinglePaste,
    /// Windows native IM RichEdit XML atomic paste (requires materialized local image paths).
    NativeImXmlAtomic,
    /// Ordered sequential steps (e.g., Text block -> Media/File batch -> Text block).
    SequentialSteps,
    /// Must delegate from Chrome Extension to Desktop Native Messaging Host (video/audio/PDF/multi-file).
    DelegateToDesktopHost,
    /// Nexus Droid Interop v1 Unix-domain-socket delivery.
    NexusDroidInterop,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PastePlanRequest {
    pub os: TargetOs,
    pub app_name: Option<String>,
    pub window_title: Option<String>,
    pub force_plain_text: bool,
    pub allow_native_im_xml: bool,
    pub content: CompositeContentSummary,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PastePlan {
    pub target_family: TargetAppFamily,
    pub profile: PasteProfile,
    pub delivery_mode: PasteDeliveryMode,
    pub emit_flat_rtfd: bool,
    pub emit_rtf_pict: bool,
    pub emit_html_data_uri: bool,
    pub emit_bitmap_image: bool,
    pub emit_file_list: bool,
    pub emit_plain_text: bool,
    pub emit_markdown_text: bool,
    pub max_inline_image_bytes: usize,
    pub warning: Option<String>,
}

pub fn classify_target_app(app_name: Option<&str>, window_title: Option<&str>) -> TargetAppFamily {
    let app = app_name.unwrap_or("").to_ascii_lowercase();
    let title = window_title.unwrap_or("").to_ascii_lowercase();

    // Official Android Emulator/QEMU processes are commonly unbundled on macOS. Keep the
    // classifier deliberately path/name based so the synthesized `unbundled.<name>` identity
    // and bundled Android Studio emulator variants take the same Interop v1 route.
    let emulator_name = app.strip_prefix("unbundled.").unwrap_or(&app);
    if emulator_name.starts_with("qemu-system-")
        || emulator_name == "emulator"
        || app.contains("com.android.emulator")
        || app.contains("android emulator")
        || title.contains("android emulator")
    {
        return TargetAppFamily::AndroidEmulator;
    }

    if app.contains("wechat") || app.contains("weixin") || app.contains("微信") {
        if app.contains("work") || app.contains("wecom") || app.contains("企业微信") {
            return TargetAppFamily::WeCom;
        }
        return TargetAppFamily::WeChat;
    }
    if app.contains("wxwork") || app.contains("wecom") || app.contains("企业微信") {
        return TargetAppFamily::WeCom;
    }
    if app == "qq"
        || app == "qq.exe"
        || app.contains("ntqq")
        || app.contains("tencent qq")
        || app.ends_with("\\qq.exe")
        || app.ends_with("/qq.exe")
        || app.ends_with("/qq")
    {
        return TargetAppFamily::QqNtqq;
    }
    if app.contains("feishu") || app.contains("lark") || app.contains("飞书") {
        return TargetAppFamily::FeishuLark;
    }
    if app.contains("dingtalk") || app.contains("钉钉") {
        return TargetAppFamily::DingTalk;
    }
    if app.contains("discord") {
        return TargetAppFamily::Discord;
    }
    if app.contains("telegram") {
        return TargetAppFamily::Telegram;
    }
    if app.contains("slack") {
        return TargetAppFamily::Slack;
    }
    if app.contains("microsoft word") || app.contains("winword") || app == "word" {
        return TargetAppFamily::MicrosoftWord;
    }
    if app.contains("wps") || app.contains("kingsoft") {
        return TargetAppFamily::WpsOffice;
    }
    if app.contains("notes") || app.contains("pages") || app.contains("textedit") || app.contains("备忘录") {
        return TargetAppFamily::AppleNotesOrPages;
    }
    if app.contains("libreoffice") || app.contains("soffice") {
        return TargetAppFamily::LibreOffice;
    }
    if app.contains("typora") {
        return TargetAppFamily::Typora;
    }
    if app.contains("obsidian") {
        return TargetAppFamily::Obsidian;
    }
    if app.contains("finder") || app.contains("explorer") || app.contains("nautilus") || app.contains("dolphin") {
        return TargetAppFamily::FileManager;
    }
    if app.contains("terminal")
        || app.contains("iterm")
        || app.contains("warp")
        || app.contains("alacritty")
        || app.contains("kitty")
        || app.contains("wezterm")
        || app.contains("windowsterminal")
        || app.contains("cmd.exe")
        || app.contains("powershell")
        || app.contains("code")
        || app.contains("cursor")
        || app.contains("intellij")
        || app.contains("idea")
        || app.contains("zed")
    {
        return TargetAppFamily::PlainTerminalOrCode;
    }
    if app.contains("chrome")
        || app.contains("edge")
        || app.contains("safari")
        || app.contains("firefox")
        || app.contains("vivaldi")
        || app.contains("arc")
        || app.contains("brave")
        || app.contains("chromium")
        || app.contains("notion")
    {
        if title.contains("bilibili")
            || title.contains("哔哩哔哩")
            || title.contains("x.com")
            || title.contains("twitter")
            || title.contains("mp.weixin.qq.com")
            || title.contains("微信公众平台")
            || title.contains("discord")
            || title.contains("telegram")
        {
            return TargetAppFamily::BrowserAttachmentSocial;
        }
        return TargetAppFamily::BrowserRichEditor;
    }

    TargetAppFamily::Generic
}

/// Resolve the optimal conflict-free `PastePlan` (`P1-P6`) for a given target and content mix.
pub fn plan_paste(req: &PastePlanRequest) -> PastePlan {
    let family = classify_target_app(req.app_name.as_deref(), req.window_title.as_deref());
    let c = req.content;

    if family == TargetAppFamily::AndroidEmulator {
        return PastePlan {
            target_family: family,
            profile: PasteProfile::P6SplitOrNativeIm,
            delivery_mode: PasteDeliveryMode::NexusDroidInterop,
            emit_flat_rtfd: false,
            emit_rtf_pict: false,
            emit_html_data_uri: false,
            emit_bitmap_image: c.image_count > 0,
            emit_file_list: c.file_count > 0,
            emit_plain_text: c.has_text,
            emit_markdown_text: false,
            max_inline_image_bytes: 0,
            warning: None,
        };
    }

    // Explicit plain-text paste always yields P1.
    if req.force_plain_text || family == TargetAppFamily::PlainTerminalOrCode && c.image_count == 0 && c.file_count == 0 {
        return PastePlan {
            target_family: family,
            profile: PasteProfile::P1PlainText,
            delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
            emit_flat_rtfd: false,
            emit_rtf_pict: false,
            emit_html_data_uri: false,
            emit_bitmap_image: false,
            emit_file_list: false,
            emit_plain_text: true,
            emit_markdown_text: false,
            max_inline_image_bytes: 0,
            warning: None,
        };
    }

    // Web Extension hard boundary: cannot write files/video/audio/PDF directly via Async Clipboard API.
    if req.os == TargetOs::WebExtension && (c.file_count > 0 || c.image_count > 1) {
        return PastePlan {
            target_family: family,
            profile: PasteProfile::P3FileBatch,
            delivery_mode: PasteDeliveryMode::DelegateToDesktopHost,
            emit_flat_rtfd: false,
            emit_rtf_pict: false,
            emit_html_data_uri: false,
            emit_bitmap_image: false,
            emit_file_list: true,
            emit_plain_text: false,
            emit_markdown_text: false,
            max_inline_image_bytes: 0,
            warning: Some("Browser Async Clipboard API cannot write multi-file or non-image media; delegating to desktop host.".into()),
        };
    }

    // Pure text only (no images, no files).
    if c.image_count == 0 && c.file_count == 0 {
        return match family {
            TargetAppFamily::MicrosoftWord
            | TargetAppFamily::WpsOffice
            | TargetAppFamily::AppleNotesOrPages
            | TargetAppFamily::LibreOffice => PastePlan {
                target_family: family,
                profile: PasteProfile::P5NativeDocRich,
                delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
                emit_flat_rtfd: req.os == TargetOs::Macos && family == TargetAppFamily::AppleNotesOrPages,
                emit_rtf_pict: true,
                emit_html_data_uri: true,
                emit_bitmap_image: false,
                emit_file_list: false,
                emit_plain_text: true,
                emit_markdown_text: false,
                max_inline_image_bytes: 0,
                warning: None,
            },
            TargetAppFamily::BrowserRichEditor | TargetAppFamily::FeishuLark | TargetAppFamily::Typora => PastePlan {
                target_family: family,
                profile: PasteProfile::P4WebRichInline,
                delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
                emit_flat_rtfd: false,
                emit_rtf_pict: false,
                emit_html_data_uri: true,
                emit_bitmap_image: false,
                emit_file_list: false,
                emit_plain_text: true,
                emit_markdown_text: false,
                max_inline_image_bytes: 0,
                warning: None,
            },
            _ => PastePlan {
                target_family: family,
                profile: PasteProfile::P1PlainText,
                delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
                emit_flat_rtfd: false,
                emit_rtf_pict: false,
                emit_html_data_uri: false,
                emit_bitmap_image: false,
                emit_file_list: false,
                emit_plain_text: true,
                emit_markdown_text: false,
                max_inline_image_bytes: 0,
                warning: None,
            },
        };
    }

    // Pure single image (no text, no files) -> P2 SINGLE_IMAGE_BITMAP (unless FileManager needs P3!).
    if !c.has_text && c.image_count == 1 && c.file_count == 0 {
        if family == TargetAppFamily::FileManager {
            return PastePlan {
                target_family: family,
                profile: PasteProfile::P3FileBatch,
                delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
                emit_flat_rtfd: false,
                emit_rtf_pict: false,
                emit_html_data_uri: false,
                emit_bitmap_image: false,
                emit_file_list: true,
                emit_plain_text: false,
                emit_markdown_text: false,
                max_inline_image_bytes: 0,
                warning: None,
            };
        }
        // CRITICAL: Emit ONLY bitmap (NO CF_HDROP / public.file-url / text/plain) to eliminate
        // Discord / Slack / Chrome duplicate uploads and WeChat/Telegram filename leakage!
        return PastePlan {
            target_family: family,
            profile: PasteProfile::P2SingleImageBitmap,
            delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
            emit_flat_rtfd: false,
            emit_rtf_pict: false,
            emit_html_data_uri: false,
            emit_bitmap_image: true,
            emit_file_list: false,
            emit_plain_text: false,
            emit_markdown_text: false,
            max_inline_image_bytes: 0,
            warning: None,
        };
    }

    // Pure media/file batch (no text, N images or files) -> P3 FILE_BATCH.
    if !c.has_text {
        return PastePlan {
            target_family: family,
            profile: PasteProfile::P3FileBatch,
            delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
            emit_flat_rtfd: false,
            emit_rtf_pict: false,
            emit_html_data_uri: false,
            emit_bitmap_image: false,
            emit_file_list: true,
            emit_plain_text: false,
            emit_markdown_text: false,
            max_inline_image_bytes: 0,
            warning: None,
        };
    }

    // Mixed Text + Non-Image Files (Video / Audio / PDF) -> HARD OS BOUNDARY:
    // Only Apple Notes/Pages on macOS supports inline attachments via flat-rtfd;
    // every other app MUST use P6 SequentialSteps (never mix CF_HDROP + text atomically!).
    if c.file_count > 0 {
        if req.os == TargetOs::Macos && family == TargetAppFamily::AppleNotesOrPages {
            return PastePlan {
                target_family: family,
                profile: PasteProfile::P5NativeDocRich,
                delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
                emit_flat_rtfd: true,
                emit_rtf_pict: true,
                emit_html_data_uri: false,
                emit_bitmap_image: false,
                emit_file_list: false,
                emit_plain_text: true,
                emit_markdown_text: false,
                max_inline_image_bytes: 0,
                warning: None,
            };
        }
        return PastePlan {
            target_family: family,
            profile: PasteProfile::P6SplitOrNativeIm,
            delivery_mode: PasteDeliveryMode::SequentialSteps,
            emit_flat_rtfd: false,
            emit_rtf_pict: false,
            emit_html_data_uri: false,
            emit_bitmap_image: false,
            emit_file_list: true,
            emit_plain_text: true,
            emit_markdown_text: family == TargetAppFamily::Obsidian,
            max_inline_image_bytes: 0,
            warning: Some("Mixed text and non-image files cannot be pasted atomically into this app; delivering sequentially.".into()),
        };
    }

    // Mixed Text + Images (the core user scenario!)
    match family {
        // Kept explicit for exhaustiveness even though AndroidEmulator returns through the
        // Interop v1 fast path above.
        TargetAppFamily::AndroidEmulator => PastePlan {
            target_family: family,
            profile: PasteProfile::P6SplitOrNativeIm,
            delivery_mode: PasteDeliveryMode::NexusDroidInterop,
            emit_flat_rtfd: false,
            emit_rtf_pict: false,
            emit_html_data_uri: false,
            emit_bitmap_image: c.image_count > 0,
            emit_file_list: c.file_count > 0,
            emit_plain_text: c.has_text,
            emit_markdown_text: false,
            max_inline_image_bytes: 0,
            warning: None,
        },
        TargetAppFamily::AppleNotesOrPages => PastePlan {
            target_family: family,
            profile: PasteProfile::P5NativeDocRich,
            delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
            emit_flat_rtfd: req.os == TargetOs::Macos,
            emit_rtf_pict: true,
            emit_html_data_uri: true,
            emit_bitmap_image: false,
            emit_file_list: false,
            emit_plain_text: true,
            emit_markdown_text: false,
            max_inline_image_bytes: 16 * 1024 * 1024,
            warning: None,
        },
        TargetAppFamily::MicrosoftWord
        | TargetAppFamily::WpsOffice
        | TargetAppFamily::LibreOffice => PastePlan {
            target_family: family,
            profile: PasteProfile::P5NativeDocRich,
            delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
            // Never rely on Apple flat-rtfd for WPS/Word/LibreOffice — emit standard RTF \pict + HTML data:image!
            emit_flat_rtfd: false,
            emit_rtf_pict: true,
            emit_html_data_uri: true,
            emit_bitmap_image: false,
            emit_file_list: false,
            emit_plain_text: true,
            emit_markdown_text: false,
            max_inline_image_bytes: 16 * 1024 * 1024,
            warning: None,
        },
        TargetAppFamily::FeishuLark
        | TargetAppFamily::BrowserRichEditor
        | TargetAppFamily::Typora => PastePlan {
            target_family: family,
            profile: PasteProfile::P4WebRichInline,
            delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
            emit_flat_rtfd: false,
            emit_rtf_pict: false,
            emit_html_data_uri: true,
            emit_bitmap_image: false,
            emit_file_list: false,
            emit_plain_text: true,
            emit_markdown_text: false,
            max_inline_image_bytes: 8 * 1024 * 1024,
            warning: None,
        },
        TargetAppFamily::WeChat | TargetAppFamily::QqNtqq => {
            if req.os == TargetOs::Windows && req.allow_native_im_xml {
                PastePlan {
                    target_family: family,
                    profile: PasteProfile::P6SplitOrNativeIm,
                    delivery_mode: PasteDeliveryMode::NativeImXmlAtomic,
                    emit_flat_rtfd: false,
                    emit_rtf_pict: false,
                    emit_html_data_uri: false,
                    emit_bitmap_image: false,
                    emit_file_list: false,
                    emit_plain_text: true,
                    emit_markdown_text: false,
                    max_inline_image_bytes: 0,
                    warning: None,
                }
            } else {
                PastePlan {
                    target_family: family,
                    profile: PasteProfile::P6SplitOrNativeIm,
                    delivery_mode: PasteDeliveryMode::SequentialSteps,
                    emit_flat_rtfd: false,
                    emit_rtf_pict: false,
                    emit_html_data_uri: false,
                    emit_bitmap_image: true,
                    emit_file_list: false,
                    emit_plain_text: true,
                    emit_markdown_text: false,
                    max_inline_image_bytes: 0,
                    warning: None,
                }
            }
        }
        TargetAppFamily::WeCom
        | TargetAppFamily::DingTalk
        | TargetAppFamily::Discord
        | TargetAppFamily::Telegram
        | TargetAppFamily::Slack
        | TargetAppFamily::BrowserAttachmentSocial
        | TargetAppFamily::Obsidian => PastePlan {
            target_family: family,
            profile: PasteProfile::P6SplitOrNativeIm,
            delivery_mode: PasteDeliveryMode::SequentialSteps,
            emit_flat_rtfd: false,
            emit_rtf_pict: false,
            emit_html_data_uri: false,
            emit_bitmap_image: true,
            emit_file_list: false,
            emit_plain_text: true,
            emit_markdown_text: family == TargetAppFamily::Obsidian,
            max_inline_image_bytes: 0,
            warning: None,
        },
        TargetAppFamily::PlainTerminalOrCode => PastePlan {
            target_family: family,
            profile: PasteProfile::P1PlainText,
            delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
            emit_flat_rtfd: false,
            emit_rtf_pict: false,
            emit_html_data_uri: false,
            emit_bitmap_image: false,
            emit_file_list: false,
            emit_plain_text: true,
            emit_markdown_text: false,
            max_inline_image_bytes: 0,
            warning: Some("Terminal/code editor only accepts plain text; embedded images omitted.".into()),
        },
        TargetAppFamily::FileManager => PastePlan {
            target_family: family,
            profile: PasteProfile::P3FileBatch,
            delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
            emit_flat_rtfd: false,
            emit_rtf_pict: false,
            emit_html_data_uri: false,
            emit_bitmap_image: false,
            emit_file_list: true,
            emit_plain_text: false,
            emit_markdown_text: false,
            max_inline_image_bytes: 0,
            warning: None,
        },
        TargetAppFamily::Generic => PastePlan {
            target_family: family,
            profile: PasteProfile::P4WebRichInline,
            delivery_mode: PasteDeliveryMode::AtomicSinglePaste,
            emit_flat_rtfd: false,
            emit_rtf_pict: true,
            emit_html_data_uri: true,
            emit_bitmap_image: false,
            emit_file_list: false,
            emit_plain_text: true,
            emit_markdown_text: false,
            max_inline_image_bytes: 8 * 1024 * 1024,
            warning: None,
        },
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn content(has_text: bool, image_count: usize, file_count: usize) -> CompositeContentSummary {
        CompositeContentSummary {
            has_text,
            image_count,
            file_count,
            link_count: 0,
            total_blocks: 1 + image_count + file_count,
        }
    }

    #[test]
    fn classifies_unbundled_and_bundled_android_emulator_targets() {
        for name in [
            "unbundled.qemu-system-aarch64",
            "unbundled.qemu-system-x86_64",
            "unbundled.emulator",
            "com.android.emulator",
            "Android Emulator",
        ] {
            assert_eq!(
                classify_target_app(Some(name), None),
                TargetAppFamily::AndroidEmulator,
                "target {name}"
            );
        }
    }

    #[test]
    fn android_emulator_uses_interop_for_text_images_files_and_composite() {
        for (has_text, images, files) in [(true, 0, 0), (false, 1, 0), (false, 0, 2), (true, 2, 1)] {
            let plan = plan_paste(&PastePlanRequest {
                os: TargetOs::Macos,
                app_name: Some("unbundled.qemu-system-aarch64".into()),
                window_title: None,
                force_plain_text: false,
                allow_native_im_xml: false,
                content: content(has_text, images, files),
            });
            assert_eq!(plan.target_family, TargetAppFamily::AndroidEmulator);
            assert_eq!(plan.delivery_mode, PasteDeliveryMode::NexusDroidInterop);
            assert_eq!(plan.emit_plain_text, has_text);
            assert_eq!(plan.emit_bitmap_image, images > 0);
            assert_eq!(plan.emit_file_list, files > 0);
        }
    }
}

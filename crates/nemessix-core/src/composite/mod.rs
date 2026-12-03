//! Unified `CompositePasteItem` intermediate representation (IR) and cross-OS projections.

pub mod im_xml;
pub mod paste_profile;

use base64::Engine as _;
use serde::{Deserialize, Serialize};
use std::collections::HashMap;

use crate::extract::flat_rtfd::write_flat_rtfd;
use crate::extract::rtf_pict::{encode_rtf_pict, escape_rtf_text};
use crate::extract::sanitize_filename;

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum CompositeBlock {
    Text {
        text: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        html_fragment: Option<String>,
    },
    Image {
        asset_id: String,
        file_name: String,
        mime_type: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        width: Option<u32>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        height: Option<u32>,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        alt: Option<String>,
    },
    Link {
        url: String,
        #[serde(default, skip_serializing_if = "Option::is_none")]
        title: Option<String>,
    },
    File {
        asset_id: String,
        file_name: String,
        mime_type: String,
        size_bytes: u64,
    },
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CompositeDocument {
    pub version: u32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub title: Option<String>,
    pub blocks: Vec<CompositeBlock>,
}

impl CompositeDocument {
    pub fn new(blocks: Vec<CompositeBlock>) -> Self {
        Self {
            version: 1,
            title: None,
            blocks,
        }
    }

    pub fn summary(&self) -> CompositeContentSummary {
        let mut text_blocks = 0usize;
        let mut image_blocks = 0usize;
        let mut link_blocks = 0usize;
        let mut file_blocks = 0usize;
        for b in &self.blocks {
            match b {
                CompositeBlock::Text { text, .. } if !text.trim().is_empty() => text_blocks += 1,
                CompositeBlock::Text { .. } => {}
                CompositeBlock::Image { .. } => image_blocks += 1,
                CompositeBlock::Link { .. } => link_blocks += 1,
                CompositeBlock::File { .. } => file_blocks += 1,
            }
        }
        CompositeContentSummary {
            has_text: text_blocks > 0 || link_blocks > 0,
            image_count: image_blocks,
            file_count: file_blocks,
            link_count: link_blocks,
            total_blocks: self.blocks.len(),
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CompositeContentSummary {
    pub has_text: bool,
    pub image_count: usize,
    pub file_count: usize,
    pub link_count: usize,
    pub total_blocks: usize,
}

fn escape_html(s: &str) -> String {
    let mut out = String::with_capacity(s.len() + 16);
    for c in s.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            '\n' => out.push_str("<br/>"),
            _ => out.push(c),
        }
    }
    out
}

/// Project a `CompositeDocument` to plain text (universal P1 fallback).
pub fn project_plain_text(doc: &CompositeDocument) -> String {
    let mut parts = Vec::new();
    for b in &doc.blocks {
        match b {
            CompositeBlock::Text { text, .. } => {
                if !text.is_empty() {
                    parts.push(text.clone());
                }
            }
            CompositeBlock::Link { url, title } => {
                if let Some(t) = title.as_deref().filter(|t| !t.is_empty() && *t != url) {
                    parts.push(format!("{t} ({url})"));
                } else {
                    parts.push(url.clone());
                }
            }
            CompositeBlock::Image { alt, file_name, .. } => {
                if let Some(a) = alt.as_deref().filter(|a| !a.is_empty()) {
                    parts.push(format!("[Image: {a}]"));
                } else {
                    parts.push(format!("[Image: {file_name}]"));
                }
            }
            CompositeBlock::File { file_name, .. } => {
                parts.push(format!("[File: {file_name}]"));
            }
        }
    }
    parts.join("\n")
}

/// Project a `CompositeDocument` to Markdown (for Obsidian, Typora, VS Code).
pub fn project_markdown(
    doc: &CompositeDocument,
    asset_paths: &HashMap<String, String>,
) -> String {
    let mut parts = Vec::new();
    for b in &doc.blocks {
        match b {
            CompositeBlock::Text { text, .. } => {
                if !text.is_empty() {
                    parts.push(text.clone());
                }
            }
            CompositeBlock::Link { url, title } => {
                let label = title.as_deref().filter(|t| !t.is_empty()).unwrap_or(url);
                parts.push(format!("[{label}]({url})"));
            }
            CompositeBlock::Image {
                asset_id,
                file_name,
                alt,
                ..
            } => {
                let path = asset_paths
                    .get(asset_id)
                    .map(String::as_str)
                    .unwrap_or(file_name);
                let label = alt.as_deref().unwrap_or(file_name);
                parts.push(format!("![{label}]({path})"));
            }
            CompositeBlock::File {
                asset_id,
                file_name,
                ..
            } => {
                let path = asset_paths
                    .get(asset_id)
                    .map(String::as_str)
                    .unwrap_or(file_name);
                parts.push(format!("[{file_name}]({path})"));
            }
        }
    }
    parts.join("\n\n")
}

/// Project a `CompositeDocument` to self-contained HTML with bounded `data:image/...;base64`
/// (for P4 `WEB_RICH_INLINE` and P5 `NATIVE_DOC_RICH` HTML fallback).
pub fn project_html_inline(
    doc: &CompositeDocument,
    asset_bytes: &HashMap<String, Vec<u8>>,
    max_inline_image_bytes: usize,
) -> String {
    let b64 = base64::engine::general_purpose::STANDARD;
    let mut budget_used = 0usize;
    let mut body = String::from("<!--StartFragment--><div>");

    for b in &doc.blocks {
        match b {
            CompositeBlock::Text {
                text,
                html_fragment,
            } => {
                if let Some(frag) = html_fragment.as_deref().filter(|f| !f.trim().is_empty()) {
                    body.push_str("<div>");
                    body.push_str(frag);
                    body.push_str("</div>");
                } else {
                    body.push_str("<p>");
                    body.push_str(&escape_html(text));
                    body.push_str("</p>");
                }
            }
            CompositeBlock::Link { url, title } => {
                let label = title.as_deref().filter(|t| !t.is_empty()).unwrap_or(url);
                body.push_str(&format!(
                    r#"<p><a href="{}">{}</a></p>"#,
                    escape_html(url),
                    escape_html(label)
                ));
            }
            CompositeBlock::Image {
                asset_id,
                file_name,
                mime_type,
                alt,
                ..
            } => {
                if let Some(bytes) = asset_bytes.get(asset_id) {
                    if budget_used.saturating_add(bytes.len()) <= max_inline_image_bytes {
                        budget_used += bytes.len();
                        let encoded = b64.encode(bytes);
                        let alt_txt = escape_html(alt.as_deref().unwrap_or(file_name));
                        body.push_str(&format!(
                            r#"<p><img src="data:{};base64,{}" alt="{}" /></p>"#,
                            escape_html(mime_type),
                            encoded,
                            alt_txt
                        ));
                    } else {
                        body.push_str(&format!(
                            "<p>[Image omitted (exceeded inline budget): {}]</p>",
                            escape_html(file_name)
                        ));
                    }
                }
            }
            CompositeBlock::File { file_name, .. } => {
                body.push_str(&format!("<p>[Attachment: {}]</p>", escape_html(file_name)));
            }
        }
    }

    body.push_str("</div><!--EndFragment-->");
    body
}

/// Project a `CompositeDocument` to standard cross-OS RTF with inline `\pict` (`\pngblip`/`\jpegblip`)
/// for Microsoft Word, WPS Office, LibreOffice, and macOS apps (P5).
pub fn project_rtf_with_pict(
    doc: &CompositeDocument,
    asset_bytes: &HashMap<String, Vec<u8>>,
) -> String {
    let mut rtf = String::from("{\\rtf1\\ansi\\ansicpg65001\\deff0{\\fonttbl{\\f0 Helvetica;}}\\uc1\n");
    for (idx, b) in doc.blocks.iter().enumerate() {
        if idx > 0 {
            rtf.push_str("\\par\n");
        }
        match b {
            CompositeBlock::Text { text, .. } => {
                rtf.push_str(&escape_rtf_text(text));
            }
            CompositeBlock::Link { url, title } => {
                let label = title.as_deref().filter(|t| !t.is_empty()).unwrap_or(url);
                rtf.push_str(&format!(
                    "{{\\field{{\\*\\fldinst HYPERLINK \"{}\"}}{{\\fldrslt {}}}}}",
                    escape_rtf_text(url),
                    escape_rtf_text(label)
                ));
            }
            CompositeBlock::Image {
                asset_id,
                width,
                height,
                file_name,
                ..
            } => {
                if let Some(bytes) = asset_bytes.get(asset_id) {
                    if let Some(pict) = encode_rtf_pict(bytes, *width, *height) {
                        rtf.push_str(&pict);
                    } else {
                        rtf.push_str(&escape_rtf_text(&format!("[Image: {file_name}]")));
                    }
                }
            }
            CompositeBlock::File { file_name, .. } => {
                rtf.push_str(&escape_rtf_text(&format!("[Attachment: {file_name}]")));
            }
        }
    }
    rtf.push('}');
    rtf
}

/// Project a `CompositeDocument` to Apple `com.apple.flat-rtfd` binary format (for macOS Notes/Pages/TextEdit).
pub fn project_flat_rtfd(
    doc: &CompositeDocument,
    asset_bytes: &HashMap<String, Vec<u8>>,
) -> Vec<u8> {
    let mut txt_rtf = String::from("{\\rtf1\\ansi\\ansicpg65001\\deff0{\\fonttbl{\\f0 Helvetica;}}\\uc1\n");
    let mut files: Vec<(String, Vec<u8>)> = Vec::new();

    for (idx, b) in doc.blocks.iter().enumerate() {
        if idx > 0 {
            txt_rtf.push_str("\\par\n");
        }
        match b {
            CompositeBlock::Text { text, .. } => {
                txt_rtf.push_str(&escape_rtf_text(text));
            }
            CompositeBlock::Link { url, title } => {
                let label = title.as_deref().filter(|t| !t.is_empty()).unwrap_or(url);
                txt_rtf.push_str(&format!(
                    "{{\\field{{\\*\\fldinst HYPERLINK \"{}\"}}{{\\fldrslt {}}}}}",
                    escape_rtf_text(url),
                    escape_rtf_text(label)
                ));
            }
            CompositeBlock::Image {
                asset_id,
                file_name,
                ..
            }
            | CompositeBlock::File {
                asset_id,
                file_name,
                ..
            } => {
                if let Some(bytes) = asset_bytes.get(asset_id) {
                    let unique_name = format!(
                        "{}_{}",
                        idx + 1,
                        sanitize_filename(file_name, &format!("asset-{idx}.bin"))
                    );
                    txt_rtf.push_str(&format!("{{\\NeXTGraphic {} \\width0 \\height0}}¬", unique_name));
                    files.push((unique_name, bytes.clone()));
                }
            }
        }
    }
    txt_rtf.push('}');

    let refs: Vec<(&str, &[u8])> = files
        .iter()
        .map(|(n, b)| (n.as_str(), b.as_slice()))
        .collect();
    write_flat_rtfd(&txt_rtf, &refs)
}

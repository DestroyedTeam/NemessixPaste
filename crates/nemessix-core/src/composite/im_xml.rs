//! WeChat (`WeChat_RichEdit_Format`) & QQ (`QQ_Unicode_RichEdit_Format`) RichEdit XML codecs.
//!
//! Enables lossless extraction of ordered text + local-cache image paths copied from Windows/Qt
//! WeChat and QQ, as well as emitting valid RichEdit XML back into Windows WeChat/QQ when
//! disk-materialized images are available.

use quick_xml::events::Event;
use quick_xml::Reader;
use serde::{Deserialize, Serialize};

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ImXmlDialect {
    WeChat,
    Qq,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "kind", rename_all = "SCREAMING_SNAKE_CASE")]
pub enum ImRichElement {
    Text { text: String },
    Image { file_path: String },
    Emoji { shortcut: String },
    Mention { display: String, user_id: Option<String> },
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ImRichDocument {
    pub dialect: ImXmlDialect,
    pub elements: Vec<ImRichElement>,
}

/// Parse either `WeChat_RichEdit_Format` or `QQ_Unicode_RichEdit_Format` XML into ordered elements.
/// Accepts UTF-8 or UTF-16LE (common in Windows `QQ_Unicode_RichEdit_Format` HGLOBAL buffers).
pub fn parse_im_richedit_bytes(bytes: &[u8]) -> Result<ImRichDocument, String> {
    let xml = decode_utf8_or_utf16(bytes)?;
    parse_im_richedit_xml(&xml)
}

fn decode_utf8_or_utf16(bytes: &[u8]) -> Result<String, String> {
    if bytes.is_empty() {
        return Err("empty RichEdit XML buffer".into());
    }
    // UTF-16LE BOM or null-interleaved ASCII `<` (`0x3c 0x00`)
    let looks_utf16le = (bytes.len() >= 2 && bytes[0] == 0xFF && bytes[1] == 0xFE)
        || (bytes.len() >= 4 && bytes[0] == b'<' && bytes[1] == 0);
    if looks_utf16le {
        let start = if bytes.len() >= 2 && bytes[0] == 0xFF && bytes[1] == 0xFE {
            2
        } else {
            0
        };
        let u16s: Vec<u16> = bytes[start..]
            .chunks_exact(2)
            .map(|c| u16::from_le_bytes([c[0], c[1]]))
            .take_while(|&u| u != 0)
            .collect();
        return String::from_utf16(&u16s).map_err(|e| format!("invalid UTF-16LE XML: {e}"));
    }
    let trimmed = bytes.split(|&b| b == 0).next().unwrap_or(bytes);
    Ok(String::from_utf8_lossy(trimmed).to_string())
}

pub fn parse_im_richedit_xml(xml: &str) -> Result<ImRichDocument, String> {
    let dialect = if xml.contains("QQRichEditFormat") {
        ImXmlDialect::Qq
    } else if xml.contains("WeChatRichEditFormat") {
        ImXmlDialect::WeChat
    } else {
        return Err("unrecognized IM RichEdit XML root element".into());
    };

    let mut reader = Reader::from_str(xml);
    reader.config_mut().trim_text(false);
    let mut elements = Vec::new();
    let mut current_type: Option<String> = None;
    let mut current_text = String::new();
    let mut current_filepath: Option<String> = None;
    let mut current_shortcut: Option<String> = None;
    let mut current_wxid: Option<String> = None;
    let mut inside_edit_element = false;

    loop {
        match reader.read_event() {
            Ok(Event::Start(ref e)) | Ok(Event::Empty(ref e)) => {
                let is_empty = matches!(
                    std::str::from_utf8(e.name().as_ref()),
                    Ok(_)
                );
                let _ = is_empty;
                let tag_name = String::from_utf8_lossy(e.name().as_ref()).to_string();
                if tag_name.eq_ignore_ascii_case("EditElement") {
                    current_type = None;
                    current_text.clear();
                    current_filepath = None;
                    current_shortcut = None;
                    current_wxid = None;
                    for attr in e.attributes().flatten() {
                        let key = String::from_utf8_lossy(attr.key.as_ref()).to_ascii_lowercase();
                        let val = attr
                            .unescape_value()
                            .map(|v| v.to_string())
                            .unwrap_or_else(|_| String::from_utf8_lossy(&attr.value).to_string());
                        match key.as_str() {
                            "type" => current_type = Some(val),
                            "filepath" | "path" => current_filepath = Some(val),
                            "shortcut" | "name" => current_shortcut = Some(val),
                            "wxid" | "uid" => current_wxid = Some(val),
                            "text" => current_text = val,
                            _ => {}
                        }
                    }
                    // For self-closing `<EditElement .../>`, flush immediately.
                    if matches!(xml_event_is_empty(xml, reader.buffer_position()), true)
                        || current_filepath.is_some()
                        || current_shortcut.is_some()
                    {
                        flush_element(
                            &mut elements,
                            current_type.as_deref(),
                            &current_text,
                            current_filepath.as_deref(),
                            current_shortcut.as_deref(),
                            current_wxid.as_deref(),
                        );
                        inside_edit_element = false;
                    } else {
                        inside_edit_element = true;
                    }
                }
            }
            Ok(Event::CData(ref e)) => {
                if inside_edit_element {
                    current_text.push_str(&String::from_utf8_lossy(e.as_ref()));
                }
            }
            Ok(Event::Text(ref e)) => {
                if inside_edit_element {
                    let raw = String::from_utf8_lossy(e.as_ref());
                    if let Ok(unescaped) = quick_xml::escape::unescape(&raw) {
                        current_text.push_str(&unescaped);
                    } else {
                        current_text.push_str(&raw);
                    }
                }
            }
            Ok(Event::End(ref e)) => {
                let tag_name = String::from_utf8_lossy(e.name().as_ref()).to_string();
                if tag_name.eq_ignore_ascii_case("EditElement") && inside_edit_element {
                    flush_element(
                        &mut elements,
                        current_type.as_deref(),
                        &current_text,
                        current_filepath.as_deref(),
                        current_shortcut.as_deref(),
                        current_wxid.as_deref(),
                    );
                    inside_edit_element = false;
                }
            }
            Ok(Event::Eof) => break,
            Err(e) => return Err(format!("XML parse error: {e}")),
            _ => {}
        }
    }

    Ok(ImRichDocument { dialect, elements })
}

fn xml_event_is_empty(xml: &str, pos: u64) -> bool {
    let idx = (pos as usize).min(xml.len());
    let prefix = &xml[..idx];
    prefix.trim_end().ends_with("/>")
}

fn flush_element(
    out: &mut Vec<ImRichElement>,
    elem_type: Option<&str>,
    text: &str,
    filepath: Option<&str>,
    shortcut: Option<&str>,
    wxid: Option<&str>,
) {
    match elem_type.unwrap_or("0") {
        "1" => {
            if let Some(fp) = filepath.filter(|s| !s.is_empty()) {
                out.push(ImRichElement::Image {
                    file_path: fp.to_string(),
                });
            }
        }
        "2" => {
            if let Some(sc) = shortcut.filter(|s| !s.is_empty()) {
                out.push(ImRichElement::Emoji {
                    shortcut: sc.to_string(),
                });
            }
        }
        "9" => {
            out.push(ImRichElement::Mention {
                display: text.to_string(),
                user_id: wxid.map(str::to_string),
            });
        }
        _ => {
            if !text.is_empty() {
                out.push(ImRichElement::Text {
                    text: text.to_string(),
                });
            }
        }
    }
}

fn escape_xml_attr(s: &str) -> String {
    s.replace('&', "&amp;")
        .replace('<', "&lt;")
        .replace('>', "&gt;")
        .replace('"', "&quot;")
        .replace('\'', "&apos;")
}

/// Emit `WeChat_RichEdit_Format` or `QQ_Unicode_RichEdit_Format` XML for Windows native paste.
pub fn emit_im_richedit_xml(doc: &ImRichDocument) -> String {
    let mut out = String::new();
    match doc.dialect {
        ImXmlDialect::WeChat => out.push_str("<WeChatRichEditFormat>"),
        ImXmlDialect::Qq => out.push_str("<QQRichEditFormat><Info version=\"1001\"/>"),
    }

    for elem in &doc.elements {
        match elem {
            ImRichElement::Text { text } => {
                // Safe CDATA handling (split any embedded `]]>`)
                let safe_cdata = text.replace("]]>", "]]]]><![CDATA[>");
                out.push_str(&format!(
                    "<EditElement type=\"0\"><![CDATA[{safe_cdata}]]></EditElement>"
                ));
            }
            ImRichElement::Image { file_path } => {
                out.push_str(&format!(
                    "<EditElement type=\"1\" filepath=\"{}\"/>",
                    escape_xml_attr(file_path)
                ));
            }
            ImRichElement::Emoji { shortcut } => {
                out.push_str(&format!(
                    "<EditElement type=\"2\" shortcut=\"{}\"/>",
                    escape_xml_attr(shortcut)
                ));
            }
            ImRichElement::Mention { display, user_id } => {
                let safe_cdata = display.replace("]]>", "]]]]><![CDATA[>");
                if let Some(uid) = user_id {
                    out.push_str(&format!(
                        "<EditElement type=\"9\" wxid=\"{}\"><![CDATA[{safe_cdata}]]></EditElement>",
                        escape_xml_attr(uid)
                    ));
                } else {
                    out.push_str(&format!(
                        "<EditElement type=\"0\"><![CDATA[{safe_cdata}]]></EditElement>"
                    ));
                }
            }
        }
    }

    match doc.dialect {
        ImXmlDialect::WeChat => out.push_str("</WeChatRichEditFormat>"),
        ImXmlDialect::Qq => out.push_str("</QQRichEditFormat>"),
    }
    out
}

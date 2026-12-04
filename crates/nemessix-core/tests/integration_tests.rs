use base64::Engine as _;
use nemessix_core::bigbang::{
    build_search_tokens, rejoin_tokens, tokenize_big_bang, ChipCategory, EntityKind, RejoinMode,
    TokenGranularity, TokenizeOptions,
};
use nemessix_core::composite::im_xml::{
    emit_im_richedit_xml, parse_im_richedit_bytes, ImRichDocument, ImRichElement, ImXmlDialect,
};
use nemessix_core::composite::paste_profile::{
    plan_paste, PasteDeliveryMode, PastePlanRequest, PasteProfile, TargetAppFamily, TargetOs,
};
use nemessix_core::composite::{
    project_flat_rtfd, project_html_inline, project_markdown, project_plain_text,
    project_rtf_with_pict, CompositeBlock, CompositeContentSummary, CompositeDocument,
};
use nemessix_core::extract::flat_rtfd::{parse_flat_rtfd, write_flat_rtfd};
use nemessix_core::extract::html_assets::{
    extract_html_assets, parse_safe_file_uri, rewrite_html_for_web_inline, HtmlAssetSource,
};
use nemessix_core::extract::rtf_pict::{extract_rtf_pictures, wrap_dib_as_bmp};
use std::collections::HashMap;

const TINY_PNG: &[u8] = &[
    0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a, 0x00, 0x00, 0x00, 0x0d, 0x49, 0x48, 0x44,
    0x52, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01, 0x08, 0x06, 0x00, 0x00, 0x00, 0x1f,
    0x15, 0xc4, 0x89, 0x00, 0x00, 0x00, 0x0a, 0x49, 0x44, 0x41, 0x54, 0x78, 0x9c, 0x63, 0x00,
    0x01, 0x00, 0x00, 0x05, 0x00, 0x01, 0x0d, 0x0a, 0x2d, 0xb4, 0x00, 0x00, 0x00, 0x00, 0x49,
    0x45, 0x4e, 0x44, 0xae, 0x42, 0x60, 0x82,
];

#[test]
fn bigbang_preserves_structured_entities_and_pos_tags_chinese_english() {
    let text = "您的验证码：849201，顺丰单号 SF1234567890123，请访问 https://github.com/DestroyedTeam/NemessixPaste 查看 getPasteItem 和 ¥199.00！";
    let res = tokenize_big_bang(text, &TokenizeOptions::default());

    let find = |needle: &str| res.tokens.iter().find(|t| t.text == needle).cloned();
    let otp = find("849201").expect("OTP intact");
    assert_eq!(otp.entity_kind, Some(EntityKind::OtpCode));
    assert_eq!(otp.category, ChipCategory::CodeNumber);

    let tracking = find("SF1234567890123").expect("tracking intact");
    assert_eq!(tracking.entity_kind, Some(EntityKind::TrackingNumber));

    let url = find("https://github.com/DestroyedTeam/NemessixPaste").expect("URL intact");
    assert_eq!(url.entity_kind, Some(EntityKind::Url));
    assert_eq!(url.category, ChipCategory::LinkPath);

    let ident = find("getPasteItem").expect("camelCase identifier intact");
    assert_eq!(ident.entity_kind, Some(EntityKind::CodeIdentifier));

    let price = find("¥199.00").expect("currency intact");
    assert_eq!(price.entity_kind, Some(EntityKind::Currency));

    // Sub-split toggle breaks `getPasteItem` into `get`, `Paste`, `Item`
    let split_res = tokenize_big_bang(
        "调用 getPasteItem 函数",
        &TokenizeOptions {
            granularity: TokenGranularity::Word,
            sub_split_identifiers: true,
            hide_punctuation: true,
        },
    );
    let words: Vec<&str> = split_res.tokens.iter().map(|t| t.text.as_str()).collect();
    assert!(words.contains(&"get"));
    assert!(words.contains(&"Paste"));
    assert!(words.contains(&"Item"));

    // Search token exporter preserves URL + emits sub-parts for identifiers
    let fts = build_search_tokens(text);
    assert!(fts.contains("https://github.com/DestroyedTeam/NemessixPaste"));
    assert!(fts.contains("getPasteItem"));
    assert!(fts.contains("Paste"));
    assert!(fts.contains("849201"));
}

#[test]
fn bigbang_smart_rejoin_preserves_contiguous_slice_and_formats_discontinuous() {
    let text = "Hello   world，测试 NemessixPaste v0.2.0！";
    let res = tokenize_big_bang(text, &TokenizeOptions::default());
    // Contiguous selection of "Hello" and "world" preserves original triple space!
    let hi = res.tokens.iter().position(|t| t.text == "Hello").unwrap();
    let wo = res.tokens.iter().position(|t| t.text == "world").unwrap();
    assert_eq!(wo, hi + 1);
    assert_eq!(
        rejoin_tokens(text, &res.tokens, &[hi, wo], RejoinMode::Smart),
        "Hello   world"
    );

    // Discontinuous selection adds CJK/EN spacing cleanly
    let test_idx = res.tokens.iter().position(|t| t.text == "测试").unwrap();
    let ver_idx = res.tokens.iter().position(|t| t.text == "v0.2.0").unwrap();
    assert_eq!(
        rejoin_tokens(text, &res.tokens, &[test_idx, ver_idx], RejoinMode::Smart),
        "测试 v0.2.0"
    );
}

#[test]
fn flat_rtfd_round_trip_and_page_aligned_large_payload() {
    // 1. Standard inline write + parse round-trip
    let rtf = "{\\rtf1 Hello {\\NeXTGraphic second.png \\width0} then {\\NeXTGraphic first.png \\width0}}";
    let stream = write_flat_rtfd(rtf, &[("first.png", TINY_PNG), ("second.png", TINY_PNG)]);
    let parsed = parse_flat_rtfd(&stream).expect("parse flat-rtfd");
    assert_eq!(parsed.rtf_text.as_deref(), Some(rtf));
    assert_eq!(parsed.attachments.len(), 2);
    // Visual order follows TXT.rtf `\NeXTGraphic` order (`second.png` before `first.png`)!
    assert_eq!(parsed.attachments[0].display_name, "second.png");
    assert_eq!(parsed.attachments[1].display_name, "first.png");
    assert_eq!(
        base64::engine::general_purpose::STANDARD
            .decode(&parsed.attachments[0].data_base64)
            .unwrap(),
        TINY_PNG
    );

    // 2. Synthetic Apple Silicon >= 16 KiB page-aligned payload (w1 == 0x80000000) + symlink skip!
    let large_payload = vec![0xABu8; 20_000];
    let padding_len = 100usize;
    let mut leaf_large = Vec::new();
    leaf_large.extend_from_slice(&1u32.to_le_bytes());
    leaf_large.extend_from_slice(&0x8000_0000u32.to_le_bytes());
    leaf_large.extend_from_slice(&(large_payload.len() as u32).to_le_bytes());
    leaf_large.extend_from_slice(&(padding_len as u32).to_le_bytes());
    leaf_large.extend_from_slice(&vec![0u8; padding_len]);
    leaf_large.extend_from_slice(&large_payload);

    let mut leaf_symlink = Vec::new();
    leaf_symlink.extend_from_slice(&1u32.to_le_bytes());
    leaf_symlink.extend_from_slice(&11u32.to_le_bytes());
    leaf_symlink.extend_from_slice(b"/etc/passwd");

    // Build "." stat table with large.png (kind=0) and evil_link (kind=4)
    let mut dot_blob = Vec::new();
    dot_blob.extend_from_slice(&2u32.to_le_bytes());
    for name in ["large.png", "evil_link"] {
        dot_blob.extend_from_slice(&(name.len() as u32).to_le_bytes());
        dot_blob.extend_from_slice(name.as_bytes());
    }
    dot_blob.extend_from_slice(&16u32.to_le_bytes());
    dot_blob.extend_from_slice(&16u32.to_le_bytes());
    // stat 0: regular file (kind=0)
    dot_blob.extend_from_slice(&[0u8; 16]);
    // stat 1: symlink (kind=4 at bytes 8..12)
    dot_blob.extend_from_slice(&0u32.to_le_bytes());
    dot_blob.extend_from_slice(&0o120777u32.to_le_bytes());
    dot_blob.extend_from_slice(&4u32.to_le_bytes());
    dot_blob.extend_from_slice(&0u32.to_le_bytes());

    let mut leaf_dot = Vec::new();
    leaf_dot.extend_from_slice(&1u32.to_le_bytes());
    leaf_dot.extend_from_slice(&(dot_blob.len() as u32).to_le_bytes());
    leaf_dot.extend_from_slice(&dot_blob);

    let entries: Vec<(&str, &[u8])> = vec![
        (".", &leaf_dot),
        ("large.png", &leaf_large),
        ("evil_link", &leaf_symlink),
    ];
    let mut page_stream = Vec::new();
    page_stream.extend_from_slice(b"rtfd\0\0\0\0");
    page_stream.extend_from_slice(&3u32.to_le_bytes());
    page_stream.extend_from_slice(&(entries.len() as u32).to_le_bytes());
    for (name, _) in &entries {
        page_stream.extend_from_slice(&(name.len() as u32).to_le_bytes());
        page_stream.extend_from_slice(name.as_bytes());
    }
    for (_, payload) in &entries {
        page_stream.extend_from_slice(&(payload.len() as u32).to_le_bytes());
    }
    for (_, payload) in &entries {
        page_stream.extend_from_slice(payload);
    }

    let parsed_large = parse_flat_rtfd(&page_stream).expect("parse page-aligned rtfd");
    assert_eq!(parsed_large.skipped_symlinks, 1);
    assert_eq!(parsed_large.attachments.len(), 1);
    assert_eq!(parsed_large.attachments[0].size_bytes, 20_000);
    assert_eq!(
        base64::engine::general_purpose::STANDARD
            .decode(&parsed_large.attachments[0].data_base64)
            .unwrap(),
        large_payload
    );
}

#[test]
fn rtf_pict_dedups_shppict_handles_bin_and_wraps_dib_as_bmp() {
    let hex_png: String = TINY_PNG.iter().map(|b| format!("{:02x}", b)).collect();
    // Word-style shppict + nonshppict duplicate pair -> must return only 1 PNG!
    let rtf_dup = format!(
        "{{\\rtf1 {{\\*\\shppict{{\\pict\\pngblip\\picw1\\pich1 {hex_png}}}}}{{\\nonshppict{{\\pict\\pngblip {hex_png}}}}}}}"
    );
    let pics = extract_rtf_pictures(rtf_dup.as_bytes());
    assert_eq!(pics.len(), 1);
    assert_eq!(pics[0].extension, "png");
    assert_eq!(pics[0].size_bytes, TINY_PNG.len());

    // `\binN` binary stream inside `\pict`
    let mut rtf_bin = Vec::new();
    rtf_bin.extend_from_slice(format!("{{\\rtf1 {{\\pict\\pngblip\\bin{} ", TINY_PNG.len()).as_bytes());
    rtf_bin.extend_from_slice(TINY_PNG);
    rtf_bin.extend_from_slice(b"}}");
    let pics_bin = extract_rtf_pictures(&rtf_bin);
    assert_eq!(pics_bin.len(), 1);
    assert_eq!(pics_bin[0].size_bytes, TINY_PNG.len());

    // DIB wrapping prepends valid 14-byte BITMAPFILEHEADER ("BM")
    let mut dib = vec![0u8; 44];
    dib[0..4].copy_from_slice(&40u32.to_le_bytes()); // biSize = 40
    dib[14..16].copy_from_slice(&24u16.to_le_bytes()); // 24bpp
    let bmp = wrap_dib_as_bmp(&dib).expect("bmp");
    assert_eq!(&bmp[0..2], b"BM");
    assert_eq!(bmp.len(), 58);
}

#[test]
fn html_extractor_rejects_unc_and_rewrites_safe_images() {
    assert_eq!(
        parse_safe_file_uri("file:///C:/Users/demo/pic%201.png").as_deref(),
        Some("C:/Users/demo/pic 1.png")
    );
    assert_eq!(
        parse_safe_file_uri("file://evil-smb-server/share/steal.png"),
        None
    );

    let b64_png = base64::engine::general_purpose::STANDARD.encode(TINY_PNG);
    let html = format!(
        r#"<div><img src="data:image/png;base64,{b64_png}"/><img src="file:///tmp/a.png"/><img src="file://smb-host/x/b.png"/><svg width="10" height="10"><circle r="5"/></svg><a href="https://example.com">Example</a></div>"#
    );
    let assets = extract_html_assets(&html);
    assert!(assets.iter().any(|a| matches!(a.source, HtmlAssetSource::DataUri)));
    assert!(assets.iter().any(|a| matches!(a.source, HtmlAssetSource::LocalFile) && a.local_path.as_deref() == Some("/tmp/a.png")));
    assert!(!assets.iter().any(|a| a.local_path.as_deref().unwrap_or("").contains("smb-host")));
    assert!(assets.iter().any(|a| matches!(a.source, HtmlAssetSource::InlineSvg)));
    assert!(assets.iter().any(|a| matches!(a.source, HtmlAssetSource::Hyperlink) && a.remote_url.as_deref() == Some("https://example.com")));

    let mut replacements = HashMap::new();
    replacements.insert(
        "file:///tmp/a.png".to_string(),
        format!("data:image/png;base64,{b64_png}"),
    );
    let rewritten = rewrite_html_for_web_inline(&html, &replacements, 1024 * 1024);
    assert!(!rewritten.contains("file://"));
    assert!(rewritten.contains("data:image/png;base64,"));
}

#[test]
fn empirical_windows_libreoffice_picprop_richedit_wmf_and_cf_html_sourceurl() {
    // 1. LibreOffice Writer 26.8: nested `{\*\picprop ...}` inside `{\pict ...}` before `\pngblip`
    let hex_png: String = TINY_PNG.iter().map(|b| format!("{:02x}", b)).collect();
    let lo_rtf = format!(
        "{{\\rtf1 {{\\pict{{\\*\\picprop{{\\sp{{\\sn wzName}}{{\\sv AlphaSample}}}}}}\\picscalex100\\picw1\\pich1\\pngblip {hex_png}}}}}"
    );
    let lo_pics = extract_rtf_pictures(lo_rtf.as_bytes());
    assert_eq!(lo_pics.len(), 1);
    assert_eq!(lo_pics[0].extension, "png");
    assert_eq!(lo_pics[0].size_bytes, TINY_PNG.len());

    // 2. Windows native RichEdit: `{\pict\wmetafile8 ...}` wrapping META_STRETCHDIB (0x0F43) 24-bit DIB
    let mut dib = vec![0u8; 44];
    dib[0..4].copy_from_slice(&40u32.to_le_bytes()); // biSize
    dib[4..8].copy_from_slice(&1i32.to_le_bytes()); // biWidth = 1
    dib[8..12].copy_from_slice(&1i32.to_le_bytes()); // biHeight = 1
    dib[12..14].copy_from_slice(&1u16.to_le_bytes()); // biPlanes
    dib[14..16].copy_from_slice(&24u16.to_le_bytes()); // biBitCount = 24
    dib[40..44].copy_from_slice(&[0x00, 0x00, 0xFF, 0x00]); // 1 red BGR pixel + pad

    let rec_len_bytes = 28 + dib.len();
    let rec_words = (rec_len_bytes / 2) as u32;
    let mut wmf = Vec::new();
    // 18-byte standard WMF METAHEADER (type=1 memory, headerSize=9 words, version=0x0300)
    wmf.extend_from_slice(&1u16.to_le_bytes());
    wmf.extend_from_slice(&9u16.to_le_bytes());
    wmf.extend_from_slice(&0x0300u16.to_le_bytes());
    wmf.extend_from_slice(&((18 + rec_len_bytes + 6) / 2).to_le_bytes()[0..4]);
    wmf.extend_from_slice(&0u16.to_le_bytes());
    wmf.extend_from_slice(&rec_words.to_le_bytes());
    wmf.extend_from_slice(&0u16.to_le_bytes());
    // META_STRETCHDIB record (0x0F43)
    wmf.extend_from_slice(&rec_words.to_le_bytes());
    wmf.extend_from_slice(&0x0F43u16.to_le_bytes());
    wmf.extend_from_slice(&[0u8; 22]); // rop + usage + 8 i16 coords
    wmf.extend_from_slice(&dib);
    // META_EOF record
    wmf.extend_from_slice(&3u32.to_le_bytes());
    wmf.extend_from_slice(&0x0000u16.to_le_bytes());

    let hex_wmf: String = wmf.iter().map(|b| format!("{:02x}", b)).collect();
    let re_rtf = format!("{{\\rtf1 {{\\pict\\wmetafile8\\picw1\\pich1 {hex_wmf}}}}}");
    let re_pics = extract_rtf_pictures(re_rtf.as_bytes());
    assert_eq!(re_pics.len(), 1);
    assert_eq!(re_pics[0].extension, "bmp");
    assert_eq!(re_pics[0].mime_type, "image/bmp");
    let decoded_bmp = base64::engine::general_purpose::STANDARD
        .decode(&re_pics[0].data_base64)
        .unwrap();
    assert_eq!(&decoded_bmp[0..2], b"BM");

    // 3. Edge/Chrome CF_HTML with relative `<img src="sample-alpha.png">` resolved via `SourceURL:`
    let cf_html = concat!(
        "Version:1.0\r\n",
        "StartHTML:0000000100\r\n",
        "SourceURL:file:///C:/Users/Demo/mixed-fileuri.html\r\n",
        "<html><body><img src=\"sample-alpha.png\"/><img src=\"../escape.png\"/></body></html>"
    );
    let cf_assets = extract_html_assets(cf_html);
    assert_eq!(cf_assets.len(), 1, "Traversal ../escape.png must be rejected");
    assert!(matches!(cf_assets[0].source, HtmlAssetSource::LocalFile));
    assert_eq!(
        cf_assets[0].local_path.as_deref(),
        Some("C:/Users/Demo/sample-alpha.png")
    );
}

#[test]
fn wechat_and_qq_richedit_xml_round_trip() {
    let wechat_xml = r#"<WeChatRichEditFormat><EditElement type="0"><![CDATA[你好，看这张图]]></EditElement><EditElement type="1" filepath="C:\Users\Demo\WeChat Files\img1.png"/><EditElement type="9" wxid="wxid_123"><![CDATA[@张三]]></EditElement></WeChatRichEditFormat>"#;
    let parsed = parse_im_richedit_bytes(wechat_xml.as_bytes()).expect("parse wechat xml");
    assert_eq!(parsed.dialect, ImXmlDialect::WeChat);
    assert_eq!(parsed.elements.len(), 3);
    assert_eq!(
        parsed.elements[1],
        ImRichElement::Image {
            file_path: r"C:\Users\Demo\WeChat Files\img1.png".into()
        }
    );

    let reemitted = emit_im_richedit_xml(&ImRichDocument {
        dialect: ImXmlDialect::Qq,
        elements: vec![
            ImRichElement::Text { text: "测试".into() },
            ImRichElement::Image {
                file_path: r"C:\Temp\a.png".into(),
            },
        ],
    });
    assert!(reemitted.contains("<QQRichEditFormat><Info version=\"1001\"/>"));
    let parsed_qq = parse_im_richedit_bytes(reemitted.as_bytes()).expect("parse qq xml");
    assert_eq!(parsed_qq.dialect, ImXmlDialect::Qq);
    assert_eq!(parsed_qq.elements.len(), 2);
}

#[test]
fn paste_profile_planner_prevents_double_upload_and_text_loss() {
    // 1. Single image into Discord -> P2 bitmap ONLY (no file list!)
    let p_discord = plan_paste(&PastePlanRequest {
        os: TargetOs::Macos,
        app_name: Some("Discord".into()),
        window_title: None,
        force_plain_text: false,
        allow_native_im_xml: true,
        content: CompositeContentSummary {
            has_text: false,
            image_count: 1,
            file_count: 0,
            link_count: 0,
            total_blocks: 1,
        },
    });
    assert_eq!(p_discord.profile, PasteProfile::P2SingleImageBitmap);
    assert!(p_discord.emit_bitmap_image);
    assert!(!p_discord.emit_file_list);

    // 2. Mixed text + image into Feishu -> P4 Web Rich Inline (atomic)
    let p_feishu = plan_paste(&PastePlanRequest {
        os: TargetOs::Windows,
        app_name: Some("Feishu.exe".into()),
        window_title: None,
        force_plain_text: false,
        allow_native_im_xml: true,
        content: CompositeContentSummary {
            has_text: true,
            image_count: 2,
            file_count: 0,
            link_count: 0,
            total_blocks: 3,
        },
    });
    assert_eq!(p_feishu.profile, PasteProfile::P4WebRichInline);
    assert_eq!(p_feishu.delivery_mode, PasteDeliveryMode::AtomicSinglePaste);
    assert!(p_feishu.emit_html_data_uri);

    // 3. Mixed text + image into Windows WeChat -> P6 NativeImXmlAtomic
    let p_wechat_win = plan_paste(&PastePlanRequest {
        os: TargetOs::Windows,
        app_name: Some("WeChat.exe".into()),
        window_title: None,
        force_plain_text: false,
        allow_native_im_xml: true,
        content: CompositeContentSummary {
            has_text: true,
            image_count: 1,
            file_count: 0,
            link_count: 0,
            total_blocks: 2,
        },
    });
    assert_eq!(p_wechat_win.profile, PasteProfile::P6SplitOrNativeIm);
    assert_eq!(p_wechat_win.delivery_mode, PasteDeliveryMode::NativeImXmlAtomic);

    // 4. Mixed text + image into macOS WPS -> P5 NativeDocRich with RTF \pict (NOT flat-rtfd!)
    let p_wps = plan_paste(&PastePlanRequest {
        os: TargetOs::Macos,
        app_name: Some("WPS Office".into()),
        window_title: None,
        force_plain_text: false,
        allow_native_im_xml: true,
        content: CompositeContentSummary {
            has_text: true,
            image_count: 1,
            file_count: 0,
            link_count: 0,
            total_blocks: 2,
        },
    });
    assert_eq!(p_wps.target_family, TargetAppFamily::WpsOffice);
    assert_eq!(p_wps.profile, PasteProfile::P5NativeDocRich);
    assert!(!p_wps.emit_flat_rtfd);
    assert!(p_wps.emit_rtf_pict);

    // 5. Mixed text + video into Chrome -> P6 SequentialSteps
    let p_video = plan_paste(&PastePlanRequest {
        os: TargetOs::Linux,
        app_name: Some("Google Chrome".into()),
        window_title: None,
        force_plain_text: false,
        allow_native_im_xml: true,
        content: CompositeContentSummary {
            has_text: true,
            image_count: 0,
            file_count: 1,
            link_count: 0,
            total_blocks: 2,
        },
    });
    assert_eq!(p_video.profile, PasteProfile::P6SplitOrNativeIm);
    assert_eq!(p_video.delivery_mode, PasteDeliveryMode::SequentialSteps);
}

#[test]
fn composite_document_projects_to_all_formats() {
    let doc = CompositeDocument::new(vec![
        CompositeBlock::Text {
            text: "项目报告截图：".into(),
            html_fragment: None,
        },
        CompositeBlock::Image {
            asset_id: "img1".into(),
            file_name: "shot.png".into(),
            mime_type: "image/png".into(),
            width: Some(1),
            height: Some(1),
            alt: Some("demo".into()),
        },
        CompositeBlock::Link {
            url: "https://github.com/DestroyedTeam/NemessixPaste".into(),
            title: Some("NemessixPaste".into()),
        },
    ]);
    let mut assets = HashMap::new();
    assets.insert("img1".to_string(), TINY_PNG.to_vec());
    let mut paths = HashMap::new();
    paths.insert("img1".to_string(), "./assets/shot.png".to_string());

    assert!(project_plain_text(&doc).contains("项目报告截图："));
    assert!(project_markdown(&doc, &paths).contains("![demo](./assets/shot.png)"));
    assert!(project_html_inline(&doc, &assets, 1024 * 1024).contains("data:image/png;base64,"));

    let rtf = project_rtf_with_pict(&doc, &assets);
    assert!(rtf.contains("\\pngblip"));
    assert_eq!(extract_rtf_pictures(rtf.as_bytes()).len(), 1);

    let rtfd = project_flat_rtfd(&doc, &assets);
    let reparsed = parse_flat_rtfd(&rtfd).expect("reparse projected flat-rtfd");
    assert_eq!(reparsed.attachments.len(), 1);
    assert!(reparsed.attachments[0].display_name.ends_with("shot.png"));
}

#[test]
fn bigbang_exhaustive_entities_multilingual_emoji_and_utf16_offsets() {
    let text = concat!(
        "请核对：URL https://nemessix.dev/docs?q=1&lang=zh，",
        "邮箱 ops@nemessix.dev，路径 /Users/demo/notes.md，",
        "IP 192.168.10.42，UUID 550e8400-e29b-41d4-a716-446655440000，",
        "MAC aa:bb:cc:dd:ee:ff，颜色 #0A84FF，提交 35fea78e，",
        "时间 2026-12-03T20:15:00Z，验证码 619204，快递 SF9876543210123，",
        "电话 +86 138-0013-8000，版本 v0.2.0，金额 ¥299.50，",
        "提醒 @vincent #vNext，接口 fetchUserProfile 和 snake_case_val！",
        "日本語テスト 한국어 家庭👨‍👩‍👧‍👦 🇨🇳"
    );

    // 1. Word granularity + exact UTF-8 & UTF-16 offset verification on every token
    let word_res = tokenize_big_bang(text, &TokenizeOptions::default());
    assert!(word_res.tokens.len() > 25);
    let utf16_units: Vec<u16> = text.encode_utf16().collect();
    for tok in &word_res.tokens {
        assert_eq!(
            &text[tok.byte_start..tok.byte_end],
            tok.text.as_str(),
            "UTF-8 byte slice mismatch for token {:?}",
            tok
        );
        let decoded_u16 = String::from_utf16(&utf16_units[tok.utf16_start..tok.utf16_end])
            .expect("valid UTF-16 slice");
        assert_eq!(
            decoded_u16, tok.text,
            "UTF-16 slice mismatch for token {:?}",
            tok
        );
    }

    let has_entity = |kind: EntityKind, needle: &str| {
        word_res
            .tokens
            .iter()
            .any(|t| t.entity_kind == Some(kind) && t.text.contains(needle))
    };
    assert!(has_entity(EntityKind::Url, "https://nemessix.dev/docs?q=1&lang=zh"));
    assert!(has_entity(EntityKind::Email, "ops@nemessix.dev"));
    assert!(has_entity(EntityKind::FilePath, "/Users/demo/notes.md"));
    assert!(has_entity(EntityKind::IpAddress, "192.168.10.42"));
    assert!(has_entity(
        EntityKind::Uuid,
        "550e8400-e29b-41d4-a716-446655440000"
    ));
    assert!(has_entity(EntityKind::MacAddress, "aa:bb:cc:dd:ee:ff"));
    assert!(has_entity(EntityKind::HexColor, "#0A84FF"));
    assert!(has_entity(EntityKind::IsoDateTime, "2026-12-03T20:15:00Z"));
    assert!(has_entity(EntityKind::OtpCode, "619204"));
    assert!(has_entity(EntityKind::TrackingNumber, "SF9876543210123"));
    assert!(has_entity(EntityKind::SemVer, "v0.2.0"));
    assert!(has_entity(EntityKind::Currency, "¥299.50"));
    assert!(has_entity(EntityKind::Mention, "@vincent"));
    assert!(has_entity(EntityKind::Hashtag, "#vNext"));
    assert!(has_entity(EntityKind::CodeIdentifier, "fetchUserProfile"));
    assert!(has_entity(EntityKind::CodeIdentifier, "snake_case_val"));

    // 2. Char (grapheme-cluster) mode keeps multi-codepoint ZWJ family & flag emojis intact!
    let char_res = tokenize_big_bang(
        "家庭👨‍👩‍👧‍👦🇨🇳AB",
        &TokenizeOptions {
            granularity: TokenGranularity::Char,
            sub_split_identifiers: false,
            hide_punctuation: false,
        },
    );
    let graphemes: Vec<&str> = char_res.tokens.iter().map(|t| t.text.as_str()).collect();
    assert_eq!(graphemes, vec!["家", "庭", "👨‍👩‍👧‍👦", "🇨🇳", "A", "B"]);
}

#[test]
fn bigbang_all_four_rejoin_modes_out_of_order_and_toggle_combinations() {
    let text = "调用 getPasteItem、parse_html_assets 与 v0.2.0！";
    let res = tokenize_big_bang(
        text,
        &TokenizeOptions {
            granularity: TokenGranularity::Word,
            sub_split_identifiers: true,
            hide_punctuation: true,
        },
    );
    assert!(res.tokens.iter().all(|t| !t.is_punctuation));
    let words: Vec<&str> = res.tokens.iter().map(|t| t.text.as_str()).collect();
    assert!(words.contains(&"Paste"));
    assert!(words.contains(&"html"));
    assert!(words.contains(&"assets"));

    let i_call = res.tokens.iter().position(|t| t.text == "调用").unwrap();
    let i_paste = res.tokens.iter().position(|t| t.text == "Paste").unwrap();
    let i_ver = res.tokens.iter().position(|t| t.text == "v0.2.0").unwrap();

    // Out-of-order + duplicate + out-of-bounds indices must normalize cleanly.
    let messy = &[i_ver, i_call, i_paste, i_call, 9999];
    assert_eq!(
        rejoin_tokens(text, &res.tokens, messy, RejoinMode::Smart),
        "调用 Paste v0.2.0"
    );
    assert_eq!(
        rejoin_tokens(text, &res.tokens, messy, RejoinMode::Space),
        "调用 Paste v0.2.0"
    );
    assert_eq!(
        rejoin_tokens(text, &res.tokens, messy, RejoinMode::Newline),
        "调用\nPaste\nv0.2.0"
    );
    assert_eq!(
        rejoin_tokens(text, &res.tokens, messy, RejoinMode::Raw),
        "调用Pastev0.2.0"
    );
    assert_eq!(rejoin_tokens(text, &res.tokens, &[], RejoinMode::Smart), "");
}

#[test]
fn bigbang_long_multi_paragraph_document_stability() {
    let para = "NemessixPaste v0.2.0 支持跨平台图文混排、大爆炸拆词、验证码 849201 提取以及 https://github.com/DestroyedTeam/NemessixPaste 链接识别。\n\n";
    let long_doc = para.repeat(45); // ~5,400 chars across 45 paragraphs
    let res = tokenize_big_bang(&long_doc, &TokenizeOptions::default());
    assert!(res.tokens.len() > 400);
    for tok in &res.tokens {
        assert_eq!(&long_doc[tok.byte_start..tok.byte_end], tok.text.as_str());
    }
    let fts = build_search_tokens(&long_doc);
    assert!(fts.contains("849201"));
    assert!(fts.contains("https://github.com/DestroyedTeam/NemessixPaste"));
}

#[test]
fn extractors_malformed_truncated_and_security_inputs_never_panic() {
    // Malformed / truncated flat-rtfd headers
    assert!(parse_flat_rtfd(b"").is_err());
    assert!(parse_flat_rtfd(b"not-rtfd-magic").is_err());
    assert!(parse_flat_rtfd(b"rtfd\0\0\0\0\x03\x00\x00\x00\xff\xff\xff\x7f").is_err());

    // Malformed RTF with unbalanced braces & odd hex & huge \bin
    let bad_rtfs: &[&[u8]] = &[
        b"",
        b"{\\rtf1 {\\pict\\pngblip zzzz",
        b"{\\rtf1 {\\pict\\pngblip\\bin999999999 abc}}",
        b"{\\rtf1 {\\pict\\wmetafile8 010203}}",
        b"{\\rtf1 {\\pict\\dibitmap 00}}",
    ];
    for sample in bad_rtfs {
        let _ = extract_rtf_pictures(sample);
    }

    // HTML security + budget checks: reject ALL Windows UNC variants (2/4/5-slash, backslash, localhost/\\, percent-encoded)
    for unc in [
        "file://10.0.0.1/share/a.png",
        "file:////evil-server/share/ntlm.png",
        "file://///evil-server/share/ntlm.png",
        "file:///\\\\evil-server\\share\\ntlm.png",
        "file://localhost/\\\\evil-server\\share\\ntlm.png",
        "file:///%5c%5cevil-server%5cshare%5cntlm.png",
        "file:///%2f%2fevil-server/share/ntlm.png",
        "file:/\\\\evil-server\\share\\ntlm.png",
        "http://example.com/a.png",
    ] {
        assert_eq!(
            parse_safe_file_uri(unc),
            None,
            "UNC/non-local URI must be rejected: {unc}"
        );
    }
    let unc_html = r#"<img src="file:////evil-server/share/ntlm.png"/><img src="file:///\\evil-server\share\a.png"/>"#;
    assert!(
        extract_html_assets(unc_html).is_empty(),
        "UNC <img> assets must not be extracted as LOCAL_FILE"
    );
    let huge_replacement = format!("data:image/png;base64,{}", "A".repeat(4096));
    let mut reps = HashMap::new();
    reps.insert("file:///tmp/big.png".to_string(), huge_replacement);
    let html = r#"<img src="file:///tmp/big.png"/>"#;
    let bounded = rewrite_html_for_web_inline(html, &reps, 512);
    assert!(
        !bounded.contains("data:image/png;base64,AAAA"),
        "Inline image exceeding byte budget must not be inlined"
    );

    // IM XML malformed + UTF-16LE BOM + entity escaping round-trip
    assert!(parse_im_richedit_bytes(b"").is_err());
    assert!(parse_im_richedit_bytes(b"<UnknownRoot><Foo/></UnknownRoot>").is_err());
    let special_doc = ImRichDocument {
        dialect: ImXmlDialect::WeChat,
        elements: vec![
            ImRichElement::Text {
                text: "a < b & c > \"d\" 'e'".into(),
            },
            ImRichElement::Image {
                file_path: r"C:\Users\Demo\a&b.png".into(),
            },
        ],
    };
    let emitted_wc = emit_im_richedit_xml(&special_doc);
    let mut utf16le_bom = vec![0xFFu8, 0xFEu8];
    for unit in emitted_wc.encode_utf16() {
        utf16le_bom.extend_from_slice(&unit.to_le_bytes());
    }
    let reparsed_u16 = parse_im_richedit_bytes(&utf16le_bom).expect("parse UTF-16LE BOM WeChat XML");
    assert_eq!(reparsed_u16.dialect, ImXmlDialect::WeChat);
    assert_eq!(reparsed_u16.elements.len(), 2);
}

#[test]
fn paste_profile_exhaustive_three_os_matrix() {
    let single_img = CompositeContentSummary {
        has_text: false,
        image_count: 1,
        file_count: 0,
        link_count: 0,
        total_blocks: 1,
    };
    let mixed_text_img = CompositeContentSummary {
        has_text: true,
        image_count: 1,
        file_count: 0,
        link_count: 0,
        total_blocks: 2,
    };
    let multi_files = CompositeContentSummary {
        has_text: false,
        image_count: 0,
        file_count: 3,
        link_count: 0,
        total_blocks: 3,
    };

    // 1. Force plain text always yields P1 across all OSes
    for os in [TargetOs::Macos, TargetOs::Windows, TargetOs::Linux] {
        let p = plan_paste(&PastePlanRequest {
            os,
            app_name: Some("WeChat".into()),
            window_title: None,
            force_plain_text: true,
            allow_native_im_xml: true,
            content: mixed_text_img.clone(),
        });
        assert_eq!(p.profile, PasteProfile::P1PlainText);
        assert!(p.emit_plain_text);
        assert!(!p.emit_bitmap_image && !p.emit_file_list && !p.emit_html_data_uri);
    }

    // 2. Single image into Discord / Slack / Telegram across 3 OSes -> P2 bitmap only (no file-list double-upload!)
    for (os, app) in [
        (TargetOs::Macos, "Slack"),
        (TargetOs::Windows, "Discord.exe"),
        (TargetOs::Linux, "telegram-desktop"),
    ] {
        let p = plan_paste(&PastePlanRequest {
            os,
            app_name: Some(app.into()),
            window_title: None,
            force_plain_text: false,
            allow_native_im_xml: true,
            content: single_img.clone(),
        });
        assert_eq!(p.profile, PasteProfile::P2SingleImageBitmap);
        assert!(p.emit_bitmap_image);
        assert!(!p.emit_file_list);
    }

    // 3. Multi-file batch into Finder / Explorer / Nautilus -> P3 file list only
    for (os, app) in [
        (TargetOs::Macos, "Finder"),
        (TargetOs::Windows, "explorer.exe"),
        (TargetOs::Linux, "org.gnome.Nautilus"),
    ] {
        let p = plan_paste(&PastePlanRequest {
            os,
            app_name: Some(app.into()),
            window_title: None,
            force_plain_text: false,
            allow_native_im_xml: true,
            content: multi_files.clone(),
        });
        assert_eq!(p.profile, PasteProfile::P3FileBatch);
        assert!(p.emit_file_list);
        assert!(!p.emit_bitmap_image);
    }

    // 4. Apple Notes on macOS -> P5 with flat-rtfd enabled; LibreOffice on Linux -> P5 with RTF \pict (no flat-rtfd)
    let p_notes = plan_paste(&PastePlanRequest {
        os: TargetOs::Macos,
        app_name: Some("Notes".into()),
        window_title: None,
        force_plain_text: false,
        allow_native_im_xml: true,
        content: mixed_text_img.clone(),
    });
    assert_eq!(p_notes.profile, PasteProfile::P5NativeDocRich);
    assert!(p_notes.emit_flat_rtfd);

    let p_lo_linux = plan_paste(&PastePlanRequest {
        os: TargetOs::Linux,
        app_name: Some("soffice.bin".into()),
        window_title: None,
        force_plain_text: false,
        allow_native_im_xml: true,
        content: mixed_text_img.clone(),
    });
    assert_eq!(p_lo_linux.profile, PasteProfile::P5NativeDocRich);
    assert!(!p_lo_linux.emit_flat_rtfd);
    assert!(p_lo_linux.emit_rtf_pict);

    // 5. Windows QQ with allow_native_im_xml=false gracefully degrades to SequentialSteps
    let p_qq_seq = plan_paste(&PastePlanRequest {
        os: TargetOs::Windows,
        app_name: Some("QQ.exe".into()),
        window_title: None,
        force_plain_text: false,
        allow_native_im_xml: false,
        content: mixed_text_img.clone(),
    });
    assert_eq!(p_qq_seq.profile, PasteProfile::P6SplitOrNativeIm);
    assert_eq!(p_qq_seq.delivery_mode, PasteDeliveryMode::SequentialSteps);

    // 6. WebExtension with local file attachments delegates to Desktop Native Messaging Host
    let p_ext = plan_paste(&PastePlanRequest {
        os: TargetOs::WebExtension,
        app_name: Some("Chrome".into()),
        window_title: None,
        force_plain_text: false,
        allow_native_im_xml: false,
        content: multi_files,
    });
    assert_eq!(p_ext.delivery_mode, PasteDeliveryMode::DelegateToDesktopHost);
}

#[test]
fn bigbang_100kb_mixed_text_stress_is_fast_and_offset_exact() {
    let chunk = concat!(
        "2026-12-04T20:15:00Z [INFO] NemessixPaste sync_engine_worker ",
        "处理剪贴板记录 id=849201，URL https://github.com/DestroyedTeam/NemessixPaste/pull/29?ref=main&ok=1 ",
        "联系 ops@nemessix.dev 路径 /Users/demo/project/src/InspectorAnalysisCache.kt ",
        "提交 35fea78e 版本 v0.2.1 金额 ¥199.50 IP 192.168.10.42 ",
        "json={\"key\":\"camelCaseIdentifier\",\"snake_case_flag\":true}\n"
    );
    let huge_text = chunk.repeat(400); // > 120 KB UTF-8, dense entities & CJK
    assert!(huge_text.len() > 100_000);

    // Warm once so Jieba dictionary load time is excluded from throughput measurement.
    let _ = tokenize_big_bang("预热 warmup", &TokenizeOptions::default());

    let start = std::time::Instant::now();
    let res = tokenize_big_bang(&huge_text, &TokenizeOptions::default());
    let elapsed = start.elapsed();

    assert!(res.tokens.len() > 5_000);
    assert!(
        elapsed.as_secs_f64() < 5.0,
        "100KB Big Bang tokenization took too long: {:?}",
        elapsed
    );
    for tok in &res.tokens {
        assert_eq!(&huge_text[tok.byte_start..tok.byte_end], tok.text.as_str());
    }

    // Search token indexing caps scan window cleanly on huge pastes without panicking on UTF-8 boundaries.
    let fts_start = std::time::Instant::now();
    let fts = build_search_tokens(&huge_text);
    assert!(fts_start.elapsed().as_secs_f64() < 5.0);
    assert!(fts.contains("849201"));
    assert!(fts.contains("camelCaseIdentifier"));
    assert!(fts.contains("https://github.com/DestroyedTeam/NemessixPaste/pull/29?ref=main&ok=1"));
}

#[test]
fn ffi_v2_raw_byte_and_media_hash_exports_round_trip_and_guard_nulls() {
    use nemessix_core::ffi::*;
    use std::ffi::{CStr, CString};

    unsafe fn take_json(ptr: *mut std::os::raw::c_char) -> serde_json::Value {
        assert!(!ptr.is_null(), "FFI response pointer must never be null");
        let s = CStr::from_ptr(ptr).to_str().unwrap().to_string();
        nemessix_core_free_string(ptr);
        serde_json::from_str(&s).expect("valid JSON envelope")
    }

    unsafe {
        // 1. Null-pointer safety with non-zero length returns ok=false without crashing
        let err_env = take_json(nemessix_core_analyze_rtf_bytes(std::ptr::null(), 10, std::ptr::null()));
        assert_eq!(err_env["ok"], false);

        // 2. Streaming RTF raw-byte FFI with fused Big Bang + background color + pict
        let hex_png: String = TINY_PNG.iter().map(|b| format!("{:02x}", b)).collect();
        let rtf = format!(
            "{{\\rtf1\\ansi{{\\colortbl;\\red240\\green245\\blue250;}}\\cb1 Hello \\u20320?\\u22909? {{\\pict\\pngblip {hex_png}}}}}"
        );
        let opts = CString::new(r#"{"includePictures":true,"includeBackgroundColor":true,"bigBangMaxChars":256}"#).unwrap();
        let rtf_env = take_json(nemessix_core_analyze_rtf_bytes(
            rtf.as_ptr(),
            rtf.len() as u64,
            opts.as_ptr(),
        ));
        assert_eq!(rtf_env["ok"], true);
        assert!(rtf_env["data"]["plainText"].as_str().unwrap().contains("你好"));
        assert_eq!(rtf_env["data"]["pictures"].as_array().unwrap().len(), 1);
        assert_eq!(rtf_env["data"]["backgroundArgb"].as_i64(), Some(0xFFF0_F5FAu32 as i32 as i64));
        assert!(rtf_env["data"]["bigBang"]["tokens"].as_array().unwrap().len() >= 2);

        // 3. Flat-RTFD raw-byte fused analysis FFI
        let rtfd = write_flat_rtfd(
            "{\\rtf1\\ansi Fused RTFD \\u27979?\\u35797?}",
            &[("pic.png", TINY_PNG)],
        );
        let rtfd_opts = CString::new(r#"{"bigBangMaxChars":256}"#).unwrap();
        let rtfd_env = take_json(nemessix_core_analyze_flat_rtfd_bytes(
            rtfd.as_ptr(),
            rtfd.len() as u64,
            rtfd_opts.as_ptr(),
        ));
        assert_eq!(rtfd_env["ok"], true);
        assert!(rtfd_env["data"]["plainText"].as_str().unwrap().contains("测试"));
        assert_eq!(rtfd_env["data"]["attachments"].as_array().unwrap().len(), 1);
        assert!(rtfd_env["data"]["bigBang"].is_object());

        // 4. HTML streaming analysis + sanitize + charset decode FFI
        let html = r#"<html><body style="background-color:#112233;"><p style="text-indent:2em;color:red;">Hello&nbsp;Rust</p></body></html>"#;
        let html_opts = CString::new(r#"{"maxPlainChars":64,"includeBackgroundColor":true,"bigBangMaxChars":64}"#).unwrap();
        let html_env = take_json(nemessix_core_analyze_html_bytes(
            html.as_ptr(),
            html.len() as u64,
            html_opts.as_ptr(),
        ));
        assert_eq!(html_env["ok"], true);
        assert_eq!(html_env["data"]["plainText"].as_str(), Some("Hello\u{00a0}Rust"));
        assert_eq!(html_env["data"]["backgroundArgb"].as_i64(), Some(0xFF11_2233u32 as i32 as i64));

        let san_env = take_json(nemessix_core_sanitize_html_rich_text(html.as_ptr(), html.len() as u64));
        assert_eq!(san_env["ok"], true);
        assert!(!san_env["data"].as_str().unwrap().contains("text-indent"));

        let dec_env = take_json(nemessix_core_decode_html_bytes(
            html.as_ptr(),
            html.len() as u64,
            std::ptr::null(),
        ));
        assert_eq!(dec_env["ok"], true);
        assert_eq!(dec_env["data"]["text"].as_str(), Some(html));

        // 5. File hash, FileInfoTree, size limit, image probe, and thumbnail FFI
        let tmp_dir = std::env::temp_dir().join(format!("nemessix_ffi_v2_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&tmp_dir);
        std::fs::create_dir_all(&tmp_dir).unwrap();
        let txt_path = tmp_dir.join("hello.txt");
        std::fs::write(&txt_path, b"test").unwrap();

        let txt_c = CString::new(txt_path.to_str().unwrap()).unwrap();
        let hash_env = take_json(nemessix_core_hash_file(txt_c.as_ptr(), 0));
        assert_eq!(hash_env["ok"], true);
        assert_eq!(
            hash_env["data"]["hash"].as_str(),
            Some("2e9715792ae84f8c71471d75ace36b46")
        );

        let tree_req = CString::new(
            serde_json::json!({ "path": tmp_dir.to_str().unwrap() }).to_string(),
        )
        .unwrap();
        let tree_env = take_json(nemessix_core_build_file_info_tree(tree_req.as_ptr()));
        assert_eq!(tree_env["ok"], true);
        assert_eq!(tree_env["data"]["type"], "dir");
        assert_eq!(tree_env["data"]["size"], 4);

        let probe_env = take_json(nemessix_core_probe_image_bytes(
            TINY_PNG.as_ptr(),
            TINY_PNG.len() as u64,
        ));
        assert_eq!(probe_env["ok"], true);
        assert_eq!(probe_env["data"]["width"], 1);
        assert_eq!(probe_env["data"]["height"], 1);
        assert_eq!(probe_env["data"]["format"], "png");

        let png_path = tmp_dir.join("sample.png");
        let thumb_path = tmp_dir.join("thumb.png");
        let meta_path = tmp_dir.join("meta.properties");
        std::fs::write(&png_path, TINY_PNG).unwrap();
        let thumb_req = CString::new(
            serde_json::json!({
                "sourcePath": png_path.to_str().unwrap(),
                "destPath": thumb_path.to_str().unwrap(),
                "metaPath": meta_path.to_str().unwrap(),
                "targetShortSide": 200
            })
            .to_string(),
        )
        .unwrap();
        let thumb_env = take_json(nemessix_core_generate_thumbnail(thumb_req.as_ptr()));
        assert_eq!(thumb_env["ok"], true);
        assert_eq!(thumb_env["data"]["thumbnailWidth"], 200);
        assert_eq!(thumb_env["data"]["thumbnailHeight"], 200);
        assert!(thumb_path.is_file());
        assert!(std::fs::read_to_string(&meta_path).unwrap().contains("dimensions=1 x 1"));

        let _ = std::fs::remove_dir_all(&tmp_dir);
    }
}

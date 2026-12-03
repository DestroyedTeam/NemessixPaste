#!/usr/bin/env swift
// Unified macOS NSPasteboard forensic probe for NemessixPaste.
// Captures every NSPasteboardItem and UTI type on NSPasteboard.general into
// a standardized JSON report (and optional raw payload directory).

import AppKit
import Foundation

struct FormatDump: Encodable {
    let type: String
    let byteLength: Int
    let sha256Prefix: String
    let magicHex: String
    let utf8Preview: String?
    let rawFile: String?
}

struct ItemDump: Encodable {
    let index: Int
    let types: [String]
    let formats: [FormatDump]
}

struct ProbeReport: Encodable {
    let schema: String
    let os: String
    let label: String
    let capturedAtUtc: String
    let changeCount: Int
    let frontmostApp: String?
    let topLevelTypes: [String]
    let itemCount: Int
    let items: [ItemDump]
}

func sha256PrefixHex(_ data: Data) -> String {
    // Simple deterministic FNV-1a 64-bit hex fingerprint (no CommonCrypto import needed).
    var hash: UInt64 = 0xcbf29ce484222325
    for byte in data {
        hash ^= UInt64(byte)
        hash = hash &* 0x100000001b3
    }
    return String(format: "%016llx", hash)
}

func sanitizeFilename(_ input: String) -> String {
    let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "._-"))
    return String(input.unicodeScalars.map { allowed.contains($0) ? Character($0) : "_" })
}

func isLikelyTextType(_ uti: String) -> Bool {
    let lower = uti.lowercased()
    return lower.contains("text")
        || lower.contains("html")
        || lower.contains("rtf") && !lower.contains("rtfd")
        || lower.contains("xml")
        || lower.contains("url")
        || lower.contains("string")
        || lower.contains("json")
        || lower.contains("wechat")
        || lower.contains("qq")
        || lower.contains("lark")
        || lower.contains("feishu")
        || lower.contains("chromium")
        || lower.contains("vscode")
}

var label = "capture"
var outPath: String? = nil
var dumpDir: String? = nil
var previewLimit = 4096

var args = Array(CommandLine.arguments.dropFirst())
var idx = 0
while idx < args.count {
    switch args[idx] {
    case "--label":
        if idx + 1 < args.count { label = args[idx + 1]; idx += 2 } else { idx += 1 }
    case "--out":
        if idx + 1 < args.count { outPath = args[idx + 1]; idx += 2 } else { idx += 1 }
    case "--dump-dir":
        if idx + 1 < args.count { dumpDir = args[idx + 1]; idx += 2 } else { idx += 1 }
    case "--preview-limit":
        if idx + 1 < args.count, let v = Int(args[idx + 1]) { previewLimit = v; idx += 2 } else { idx += 1 }
    default:
        idx += 1
    }
}

if let dir = dumpDir {
    try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
}

let pb = NSPasteboard.general
let changeCount = pb.changeCount
let topTypes = (pb.types ?? []).map { $0.rawValue }
let frontApp = NSWorkspace.shared.frontmostApplication?.localizedName
let pbItems = pb.pasteboardItems ?? []

var dumpedItems: [ItemDump] = []
for (itemIndex, pbItem) in pbItems.enumerated() {
    let itemTypes = pbItem.types.map { $0.rawValue }
    var formatDumps: [FormatDump] = []
    for typeObj in pbItem.types {
        let typeName = typeObj.rawValue
        let data = pbItem.data(forType: typeObj) ?? Data()
        let magicHex = data.prefix(16).map { String(format: "%02x", $0) }.joined()
        var preview: String? = nil
        if isLikelyTextType(typeName) || (data.count > 0 && data.count <= previewLimit) {
            if let str = String(data: data.prefix(previewLimit), encoding: .utf8) {
                preview = str
            } else if let str16 = String(data: data.prefix(previewLimit), encoding: .utf16) {
                preview = str16
            }
        }
        var rawFile: String? = nil
        if let dir = dumpDir, !data.isEmpty {
            let fname = "item\(itemIndex)_\(sanitizeFilename(typeName)).bin"
            let full = (dir as NSString).appendingPathComponent(fname)
            try? data.write(to: URL(fileURLWithPath: full))
            rawFile = fname
        }
        formatDumps.append(FormatDump(
            type: typeName,
            byteLength: data.count,
            sha256Prefix: sha256PrefixHex(data),
            magicHex: magicHex,
            utf8Preview: preview,
            rawFile: rawFile
        ))
    }
    dumpedItems.append(ItemDump(index: itemIndex, types: itemTypes, formats: formatDumps))
}

let iso = ISO8601DateFormatter()
let report = ProbeReport(
    schema: "nemessixpaste.clipboard-probe.v1",
    os: "macos",
    label: label,
    capturedAtUtc: iso.string(from: Date()),
    changeCount: changeCount,
    frontmostApp: frontApp,
    topLevelTypes: topTypes,
    itemCount: dumpedItems.count,
    items: dumpedItems
)

let encoder = JSONEncoder()
encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
let jsonData = try encoder.encode(report)
if let out = outPath {
    try jsonData.write(to: URL(fileURLWithPath: out))
} else {
    FileHandle.standardOutput.write(jsonData)
    FileHandle.standardOutput.write(Data("\n".utf8))
}

import AppKit
import Foundation
import CryptoKit

let fixtureURL = URL(fileURLWithPath: CommandLine.arguments[1])
let fixture = try JSONSerialization.jsonObject(with: Data(contentsOf: fixtureURL)) as! [String: Any]
let png = Data(base64Encoded: fixture["png_base64"] as! String)!
let expectedHash = fixture["png_sha256"] as! String
precondition(SHA256.hash(data: png).map { String(format: "%02x", $0) }.joined() == expectedHash)
let text = fixture["plain"] as! String
let html = fixture["html"] as! String
let rtf = fixture["rtf"] as! String
let generalBefore = NSPasteboard.general.changeCount
let directory = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: false)
let file = directory.appendingPathComponent("NP-QA-native-snapshot.txt")
try Data(text.utf8).write(to: file)
defer { try? FileManager.default.removeItem(at: directory) }
var results: [[String: Any]] = []

func item(_ values: [(NSPasteboard.PasteboardType, Data)]) -> NSPasteboardItem {
    let value = NSPasteboardItem()
    for (type, data) in values { precondition(value.setData(data, forType: type)) }
    return value
}
func read(_ board: NSPasteboard, _ type: String, generation: Int? = nil) -> (Data?, Int32) {
    var size: Int32 = 0
    let pointer = copyNativePasteboardBinary(board, expectedChangeCount: generation ?? board.changeCount,
                                            nativeType: type, size: &size)
    guard let pointer else { return (nil, size) }
    defer { free(pointer) }
    return (Data(bytes: pointer, count: Int(size)), size)
}
func check(_ name: String, _ values: [NSPasteboardItem],
           _ verify: (NSPasteboard) -> (Bool, String)) {
    let board = NSPasteboard.withUniqueName()
    defer { board.clearContents(); board.releaseGlobally() }
    precondition(board.writeObjects(values))
    let result = verify(board)
    results.append(["case": name, "pass": result.0, "observed": result.1])
}
func exact(_ board: NSPasteboard, _ type: String, _ expected: Data) -> (Bool, String) {
    let (value, status) = read(board, type)
    return (value == expected, "bytes=\(value?.count.description ?? "nil") status=\(status)")
}
let fileData = Data(file.absoluteString.utf8)
check("png_alone", [item([(.png, png)])]) { exact($0, "public.png", png) }
check("same_item_file_and_png", [item([(.fileURL, fileData), (.png, png)])]) { exact($0, "public.png", png) }
check("same_item_body_file_png_html_rtf",
      [item([(.fileURL, fileData), (.png, png), (.string, Data(text.utf8)),
             (.html, Data(html.utf8)), (.rtf, Data(rtf.utf8))])]) { exact($0, "public.png", png) }
check("separate_image_and_file", [item([(.png, png)]), item([(.fileURL, fileData)])]) { exact($0, "public.png", png) }
check("file_envelope_kept", [item([(.fileURL, fileData), (.png, png)])]) {
    let (data, status) = read($0, "com.destroyedteam.nemessixpaste.file-urls-v1")
    let urls = data.flatMap { try? JSONSerialization.jsonObject(with: $0) as? [String] }
    return (urls == [file.absoluteString], "urls=\(urls?.count.description ?? "nil") status=\(status)")
}
check("text_bytes_kept", [item([(.string, Data(text.utf8)), (.fileURL, fileData), (.png, png)])]) {
    exact($0, "public.utf8-plain-text", Data(text.utf8))
}
check("html_bytes_kept", [item([(.html, Data(html.utf8)), (.fileURL, fileData), (.png, png)])]) {
    exact($0, "public.html", Data(html.utf8))
}
check("multiple_image_items_still_rejected", [item([(.png, png)]), item([(.png, png)])]) {
    let (data, status) = read($0, "public.png")
    return (data == nil && status == -3, "nil=\(data == nil) status=\(status)")
}
check("stale_generation_still_rejected", [item([(.png, png)])]) {
    let (data, status) = read($0, "public.png", generation: $0.changeCount - 1)
    return (data == nil && status == -2, "nil=\(data == nil) status=\(status)")
}
check("unknown_type_still_rejected", [item([(.png, png)])]) {
    let (data, status) = read($0, "com.nemessixpaste.qa.unknown")
    return (data == nil && status == -1, "nil=\(data == nil) status=\(status)")
}
check("missing_png_stays_absent", [item([(.string, Data(text.utf8))])]) {
    let (data, status) = read($0, "public.png")
    return (data == nil && status == 0, "nil=\(data == nil) status=\(status)")
}
check("invalid_file_url_still_rejected", [item([(.fileURL, Data("https://example.invalid/not-a-local-file".utf8))])]) {
    let (data, status) = read($0, "com.destroyedteam.nemessixpaste.file-urls-v1")
    return (data == nil && status == -7, "nil=\(data == nil) status=\(status)")
}
let failed = results.filter { !($0["pass"] as! Bool) }.count
let output: [String: Any] = ["tests": results.count, "failures": failed, "cases": results,
                             "general_clipboard_count_before": generalBefore,
                             "general_clipboard_count_after": NSPasteboard.general.changeCount,
                             "named_pasteboards_only": true]
let data = try JSONSerialization.data(withJSONObject: output, options: [.prettyPrinted, .sortedKeys])
print(String(data: data, encoding: .utf8)!)
exit(failed == 0 ? 0 : 1)


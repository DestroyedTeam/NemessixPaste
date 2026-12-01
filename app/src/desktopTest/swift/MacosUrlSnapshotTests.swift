import AppKit

// Native tests use a unique private pasteboard, never the user's general clipboard.
@main
struct MacosUrlSnapshotTests {
    static func main() {
        let board = NSPasteboard.withUniqueName()
        defer { board.releaseGlobally() }
        let fixtures = [
            "https://example.invalid/pay?q=a%20b&item=1#section",
            "https://example.invalid/?literal=&amp;&numeric=&#38;&encoded=%26amp%3B",
            "https://example.invalid/?a=1&&b=2&trailing=",
            "https://example.invalid/中文?q=你好&other=世界"
        ]
        var checks = 0
        for url in fixtures {
            for text in [nil, "Anchor title", "https://different.invalid/", url] as [String?] {
                board.clearContents()
                let item = NSPasteboardItem()
                item.setString(url, forType: .URL)
                if let text { item.setString(text, forType: .string) }
                assert(board.writeObjects([item]))
                let generation = board.changeCount
                assert(nativePasteboardUrl(board, expectedChangeCount: generation) == url)
                assert(nativePasteboardUrl(board, expectedChangeCount: generation - 1) == nil)
                board.clearContents()
                assert(nativePasteboardUrl(board, expectedChangeCount: generation) == nil)
                checks += 3
            }
        }
        board.clearContents()
        let text = NSPasteboardItem()
        text.setString("https://not-a-native-url.invalid/", forType: .string)
        assert(board.writeObjects([text]))
        assert(nativePasteboardUrl(board, expectedChangeCount: board.changeCount) == nil)
        board.clearContents()
        let first = NSPasteboardItem(), second = NSPasteboardItem()
        first.setString(fixtures[0], forType: .URL)
        second.setString(fixtures[1], forType: .URL)
        assert(board.writeObjects([first, second]))
        assert(nativePasteboardUrl(board, expectedChangeCount: board.changeCount) == nil)
        print("Native URL snapshot: \(checks + 2) assertions passed on a private pasteboard")
    }
}

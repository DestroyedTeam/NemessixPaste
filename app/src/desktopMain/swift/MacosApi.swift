import AppKit
import ApplicationServices
import Cocoa
import CoreGraphics
import ImageIO
import Network
import QuickLookThumbnailing
import QuartzCore
import Security
import Vision
import Darwin

private let nexusInteropMaxResponseBytes = 64 * 1024

private func trustedNexusInteropSocket(_ path: String) -> Bool {
    let url = URL(fileURLWithPath: path)
    let parentPath = url.deletingLastPathComponent().path
    var parent = stat()
    var socket = stat()
    guard lstat(parentPath, &parent) == 0,
          (parent.st_mode & S_IFMT) == S_IFDIR,
          parent.st_uid == geteuid(),
          (parent.st_mode & 0o022) == 0,
          lstat(path, &socket) == 0,
          (socket.st_mode & S_IFMT) == S_IFSOCK,
          socket.st_uid == geteuid(),
          (socket.st_mode & 0o777) == 0o600 else { return false }
    return true
}

private func withUnixSocketAddress<T>(_ path: String, _ body: (UnsafePointer<sockaddr>, socklen_t) -> T?) -> T? {
    var address = sockaddr_un()
    address.sun_family = sa_family_t(AF_UNIX)
    let bytes = Array(path.utf8) + [0]
    let capacity = MemoryLayout.size(ofValue: address.sun_path)
    guard bytes.count <= capacity else { return nil }
    _ = withUnsafeMutableBytes(of: &address.sun_path) { destination in
        bytes.withUnsafeBytes { source in
            memcpy(destination.baseAddress, source.baseAddress, bytes.count)
        }
    }
    return withUnsafePointer(to: &address) { addressPointer in
        addressPointer.withMemoryRebound(to: sockaddr.self, capacity: 1) {
            body($0, socklen_t(MemoryLayout<sockaddr_un>.size))
        }
    }
}

private func waitForNexusSocket(_ fd: Int32, events: Int16, timeoutMillis: Int32) -> Int16? {
    var descriptor = pollfd(fd: fd, events: events, revents: 0)
    while true {
        let result = poll(&descriptor, 1, timeoutMillis)
        if result > 0 { return descriptor.revents }
        if result == 0 { return nil }
        if errno != EINTR { return nil }
    }
}

/// Native, fail-closed UDS transport used by the production macOS client. The JVM test seam keeps
/// the socket path injectable, while this helper enforces peer UID and native atomic I/O in the app.
@_cdecl("deliverNexusDroidInteropV1")
public func deliverNexusDroidInteropV1(
    socketPath: UnsafePointer<CChar>,
    requestJson: UnsafePointer<CChar>,
    statusOut: UnsafeMutablePointer<Int32>
) -> UnsafePointer<CChar>? {
    statusOut.pointee = 3
    let path = String(cString: socketPath)
    guard trustedNexusInteropSocket(path) else {
        var socket = stat()
        statusOut.pointee = lstat(path, &socket) != 0 && errno == ENOENT ? 1 : 2
        return nil
    }
    let request = Array(String(cString: requestJson).utf8) + [10]
    let fd = socket(AF_UNIX, SOCK_STREAM, 0)
    guard fd >= 0 else { return nil }
    defer { close(fd) }
    var noSigPipe: Int32 = 1
    guard setsockopt(fd, SOL_SOCKET, SO_NOSIGPIPE, &noSigPipe, socklen_t(MemoryLayout<Int32>.size)) == 0 else { return nil }

    let flags = fcntl(fd, F_GETFL, 0)
    guard flags >= 0, fcntl(fd, F_SETFL, flags | O_NONBLOCK) == 0 else { return nil }
    var connectError: Int32 = 0
    let connected: Bool? = withUnixSocketAddress(path) { address, length in
        let result = connect(fd, address, length)
        if result == 0 { return true }
        let initialError = errno
        guard initialError == EINPROGRESS else {
            connectError = initialError
            return false
        }
        guard let revents = waitForNexusSocket(fd, events: Int16(POLLOUT), timeoutMillis: 500) else {
            connectError = ETIMEDOUT
            return false
        }
        guard (revents & (Int16(POLLOUT) | Int16(POLLERR) | Int16(POLLHUP))) != 0 else {
            connectError = ETIMEDOUT
            return false
        }
        var errorCode: Int32 = 0
        var errorLength = socklen_t(MemoryLayout<Int32>.size)
        guard getsockopt(fd, SOL_SOCKET, SO_ERROR, &errorCode, &errorLength) == 0 else {
            connectError = errno
            return false
        }
        if errorCode != 0 {
            connectError = errorCode
            return false
        }
        return true
    }
    guard connected == true else {
        statusOut.pointee = (connectError == ENOENT || connectError == ECONNREFUSED) ? 1 : 3
        return nil
    }

    var peerUid: uid_t = 0
    var peerGid: gid_t = 0
    guard getpeereid(fd, &peerUid, &peerGid) == 0, peerUid == geteuid() else {
        statusOut.pointee = 2
        return nil
    }

    var offset = 0
    let writeDeadline = DispatchTime.now().uptimeNanoseconds + 1_000_000_000
    while offset < request.count {
        let sent: Int = request.withUnsafeBytes { raw in
            send(fd, raw.baseAddress!.advanced(by: offset), request.count - offset, 0)
        }
        if sent > 0 {
            offset += sent
        } else if sent < 0 && errno == EINTR {
            continue
        } else if sent < 0 && (errno == EAGAIN || errno == EWOULDBLOCK) {
            guard DispatchTime.now().uptimeNanoseconds < writeDeadline,
                  waitForNexusSocket(fd, events: Int16(POLLOUT), timeoutMillis: 50) != nil else { return nil }
        } else {
            return nil
        }
    }
    guard shutdown(fd, SHUT_WR) == 0 else { return nil }

    var response = Data()
    let deadline = DispatchTime.now().uptimeNanoseconds + 8_000_000_000
    var buffer = [UInt8](repeating: 0, count: 4096)
    while response.count < nexusInteropMaxResponseBytes && DispatchTime.now().uptimeNanoseconds < deadline {
        guard let revents = waitForNexusSocket(
            fd,
            events: Int16(POLLIN) | Int16(POLLHUP) | Int16(POLLERR),
            timeoutMillis: 250
        ) else { continue }
        let count = recv(fd, &buffer, min(buffer.count, nexusInteropMaxResponseBytes - response.count), 0)
        if count > 0 {
            response.append(contentsOf: buffer[0..<count])
            if let newline = response.firstIndex(of: 10) {
                response = response.prefix(upTo: newline)
                break
            }
        } else if count == 0 {
            break
        } else if (revents & (Int16(POLLHUP) | Int16(POLLERR))) != 0 {
            break
        } else if errno == EINTR {
            continue
        } else if errno != EAGAIN && errno != EWOULDBLOCK {
            return nil
        }
    }
    guard !response.isEmpty else { return nil }
    statusOut.pointee = 0
    response.append(0)
    return response.withUnsafeBytes { raw in
        UnsafePointer<CChar>(strdup(raw.baseAddress!.assumingMemoryBound(to: CChar.self)))
    }
}

/// Live hardware modifier bitmask from `CGEventSource.flagsState(.combinedSessionState)`.
/// `libuiohook` latches its own static `current_modifiers` mask on macOS and can stay stuck
/// (for example `maskShift` after a Secure Input prompt) long after the key was released.
/// The JVM shortcut listener cross-checks every candidate shortcut against this authoritative
/// WindowServer state so a stale hook bit can never hijack a physical `Cmd+V` or defeat
/// synthetic paste suppression.
///
/// Layout (stable ABI, keep in sync with `MacAppUtils.decodeLiveModifierFamilyMask`):
///   bit 0 = Shift, bit 1 = Control, bit 2 = Option, bit 3 = Command,
///   bit 4 = Caps Lock, bit 5 = Function, bit 6 = Numeric Pad.
@_cdecl("getCurrentModifierFlags")
public func getCurrentModifierFlags() -> Int32 {
    let flags = CGEventSource.flagsState(.combinedSessionState)
    var mask: Int32 = 0
    if flags.contains(.maskShift) {
        mask |= 1 << 0
    }
    if flags.contains(.maskControl) {
        mask |= 1 << 1
    }
    if flags.contains(.maskAlternate) {
        mask |= 1 << 2
    }
    if flags.contains(.maskCommand) {
        mask |= 1 << 3
    }
    if flags.contains(.maskAlphaShift) {
        mask |= 1 << 4
    }
    if flags.contains(.maskSecondaryFn) {
        mask |= 1 << 5
    }
    if flags.contains(.maskNumericPad) {
        mask |= 1 << 6
    }
    return mask
}

@_cdecl("isReduceMotionEnabled")
public func isReduceMotionEnabled() -> Bool {
    if Thread.isMainThread {
        return NSWorkspace.shared.accessibilityDisplayShouldReduceMotion
    }

    return DispatchQueue.main.sync {
        NSWorkspace.shared.accessibilityDisplayShouldReduceMotion
    }
}

@_cdecl("getPasteboardChangeCount")
public func getPasteboardChangeCount(currentChangeCount: Int,
                                     isRemote: UnsafeMutablePointer<Bool>,
                                     isNemessixPaste: UnsafeMutablePointer<Bool>,
                                     isNexusDroidOrigin: UnsafeMutablePointer<Bool>,
                                     isConcealed: UnsafeMutablePointer<Bool>) -> Int {
    let pasteboard = NSPasteboard.general
    let newChangeCount = pasteboard.changeCount

    isRemote.pointee = false
    isNemessixPaste.pointee = false
    isNexusDroidOrigin.pointee = false
    isConcealed.pointee = false

    if newChangeCount != currentChangeCount, let items = pasteboard.pasteboardItems {
        for item in items {
            for type in item.types {
                if [
                    "org.nspasteboard.ConcealedType",
                    "org.nspasteboard.TransientType",
                    "org.nspasteboard.AutoGeneratedType",
                    "com.agilebits.onepassword",
                    "com.typeit4me.clipping",
                    "de.petermaurer.TransientPasteboardType",
                ].contains(type.rawValue) {
                    isConcealed.pointee = true
                } else if type.rawValue == "com.apple.is-remote-clipboard" {
                    isRemote.pointee = true
                } else if type.rawValue == "com.destroyedteam.nemessixpaste" {
                    isNemessixPaste.pointee = true
                } else if type.rawValue == "dev.nexus.paste.origin" {
                    isNemessixPaste.pointee = true
                } else if type.rawValue == "dev.nexus.droid.origin" {
                    isNexusDroidOrigin.pointee = true
                }
            }
        }
    }
    return newChangeCount
}

// MARK: - Lazy file pasteboard support (NSPasteboardItemDataProvider)

// Read the original URL string, not NSURL/AWT's HTML-converted representation.
// A single-item, change-count-bound snapshot prevents borrowing another item's URL
// or mixing a new clipboard generation into an older AWT Transferable.
@_cdecl("copyPasteboardUrl")
public func copyPasteboardUrl(expectedChangeCount: Int32) -> UnsafePointer<CChar>? {
    guard let url = nativePasteboardUrl(NSPasteboard.general, expectedChangeCount: Int(expectedChangeCount)) else {
        return nil
    }
    return UnsafePointer<CChar>(strdup(url))
}

func nativePasteboardUrl(_ pasteboard: NSPasteboard, expectedChangeCount: Int) -> String? {
    guard pasteboard.changeCount == Int(expectedChangeCount),
          let items = pasteboard.pasteboardItems, items.count == 1,
          let url = items[0].string(forType: .URL),
          !url.isEmpty, !url.contains("\0"),
          pasteboard.changeCount == Int(expectedChangeCount) else { return nil }
    return url
}

// Raw pixels/RTFD are not equivalent to AWT's logical-point image or its plain-text fallback.
// Keep this bounded and generation-pinned; never silently flatten an ambiguous/oversized snapshot.
@_cdecl("copyPasteboardBinary")
public func copyPasteboardBinary(expectedChangeCount: Int32,
                                 nativeType: UnsafePointer<CChar>,
                                 size: UnsafeMutablePointer<Int32>) -> UnsafeMutableRawPointer? {
    copyNativePasteboardBinary(NSPasteboard.general, expectedChangeCount: Int(expectedChangeCount),
                              nativeType: String(cString: nativeType), size: size)
}

func copyNativePasteboardBinary(_ pasteboard: NSPasteboard, expectedChangeCount: Int,
                               nativeType: String, size: UnsafeMutablePointer<Int32>) -> UnsafeMutableRawPointer? {
    size.pointee = 0
    let fileListType = "com.destroyedteam.nemessixpaste.file-urls-v1"
    let allowed = ["public.png", "public.tiff", "com.apple.flat-rtfd", "public.utf8-plain-text", "public.html", fileListType, "dev.nexus.droid.origin", "com.destroyedteam.nemessixpaste", "dev.nexus.paste.origin"]
    guard allowed.contains(nativeType) else { size.pointee = -1; return nil }
    guard pasteboard.changeCount == expectedChangeCount else { size.pointee = -2; return nil }
    guard let items = pasteboard.pasteboardItems else { return nil }
    if nativeType == fileListType {
        return copyNativePasteboardFileUrls(items, pasteboard: pasteboard,
                                           expectedChangeCount: expectedChangeCount, size: size)
    }
    let type = NSPasteboard.PasteboardType(nativeType)
    let matches = items.filter { $0.types.contains(type) }
    if nativeType != "dev.nexus.droid.origin" {
        guard matches.count <= 1 else { size.pointee = -3; return nil }
    }
    // Co-located image bytes can be an icon, body image, or another representation.
    // Keep the raw, generation-pinned bytes: a file URL does not make them expendable.
    // Presentation must not infer an extra attachment merely from this co-location.
    let data: Data
    if let item = matches.first {
        guard let value = item.data(forType: type) else { size.pointee = -4; return nil }
        data = value
    } else if nativeType == "public.utf8-plain-text" {
        // Some producers offer only flat RTFD. Derive a searchable preview/plain fallback,
        // never the transport payload: the opaque RTFD bytes remain authoritative.
        let richItems = items.filter { $0.types.contains(.rtfd) }
        guard richItems.count <= 1 else { size.pointee = -3; return nil }
        guard let raw = richItems.first?.data(forType: .rtfd), raw.count <= 64 * 1024 * 1024,
              let rich = NSAttributedString(rtfd: raw, documentAttributes: nil),
              let value = rich.string.data(using: .utf8) else { return nil }
        data = value
    } else {
        return nil
    }
    let maxData = nativeType == "dev.nexus.droid.origin" ? 4096 : 64 * 1024 * 1024
    guard data.count <= maxData else { size.pointee = -5; return nil }
    guard pasteboard.changeCount == expectedChangeCount else { size.pointee = -2; return nil }
    guard let result = malloc(max(data.count, 1)) else { size.pointee = -6; return nil }
    data.copyBytes(to: result.assumingMemoryBound(to: UInt8.self), count: data.count)
    size.pointee = Int32(data.count)
    return result
}

// Internal snapshot envelope, not a new clipboard UTI. AWT can omit file items after an
// image in a multi-item pasteboard; freeze all actual file URLs before async collection.
private func copyNativePasteboardFileUrls(_ items: [NSPasteboardItem], pasteboard: NSPasteboard,
                                         expectedChangeCount: Int, size: UnsafeMutablePointer<Int32>) -> UnsafeMutableRawPointer? {
    var urls: [String] = []
    var seen = Set<String>()
    var byteCount = 0
    for item in items where item.types.contains(.fileURL) {
        guard let value = item.string(forType: .fileURL), !value.contains("\0"),
              let url = URL(string: value), url.isFileURL,
              ((url.host ?? "").isEmpty || url.host?.lowercased() == "localhost"),
              url.query == nil, url.fragment == nil, !url.path.isEmpty, !url.path.contains("\0") else {
            size.pointee = -7; return nil
        }
        if seen.insert(value).inserted {
            urls.append(value)
            byteCount += value.utf8.count
            guard urls.count <= 1024, byteCount <= 8 * 1024 * 1024 else { size.pointee = -5; return nil }
        }
    }
    guard !urls.isEmpty else { return nil }
    guard let data = try? JSONSerialization.data(withJSONObject: urls), data.count <= 8 * 1024 * 1024 else {
        size.pointee = -5; return nil
    }
    guard pasteboard.changeCount == expectedChangeCount else { size.pointee = -2; return nil }
    guard let result = malloc(max(data.count, 1)) else { size.pointee = -6; return nil }
    data.copyBytes(to: result.assumingMemoryBound(to: UInt8.self), count: data.count)
    size.pointee = Int32(data.count)
    return result
}

private var provideDataCallCount: Int32 = 0
private var activeProviders: [LazyFilePasteboardProvider] = []

class LazyFilePasteboardProvider: NSObject, NSPasteboardItemDataProvider {
    private let pathProvider: () -> String?

    init(pathProvider: @escaping () -> String?) {
        self.pathProvider = pathProvider
        super.init()
    }

    func pasteboard(_ pasteboard: NSPasteboard?, item: NSPasteboardItem, provideDataForType type: NSPasteboard.PasteboardType) {
        if type == .fileURL, let path = pathProvider() {
            provideDataCallCount += 1
            let url = URL(fileURLWithPath: path)
            item.setString(url.absoluteString, forType: .fileURL)
        }
    }

    func pasteboardFinishedWithDataProvider(_ pasteboard: NSPasteboard) {
    }
}

private let nemessixPasteOriginType = NSPasteboard.PasteboardType("com.destroyedteam.nemessixpaste")
private let nexusPasteOriginType = NSPasteboard.PasteboardType("dev.nexus.paste.origin")
private let nexusDroidOriginType = NSPasteboard.PasteboardType("dev.nexus.droid.origin")

/// Adds stable family markers without replacing the producer's native representations. This is
/// intentionally a separate operation from AWT publication so text, images, files, and lazy file
/// providers all receive the same rename-compatible markers.
@_cdecl("markPasteboardOriginMarkers")
public func markPasteboardOriginMarkers(expectedChangeCount: Int32) -> Int32 {
    let pasteboard = NSPasteboard.general
    let expected = expectedChangeCount < 0 ? pasteboard.changeCount : Int(expectedChangeCount)
    guard pasteboard.changeCount == expected else { return 0 }
    guard !(pasteboard.pasteboardItems?.isEmpty ?? true),
          pasteboard.changeCount == expected,
          pasteboard.addTypes([nemessixPasteOriginType, nexusPasteOriginType], owner: nil) != 0,
          pasteboard.setData(Data(), forType: nemessixPasteOriginType),
          pasteboard.setData(Data(), forType: nexusPasteOriginType) else { return 0 }
    return pasteboard.changeCount == expected ? 1 : 0
}

/// Test seam for exercising generation-pinned native pasteboard reads with arbitrary UTIs.
@_cdecl("writePasteboardTestData")
public func writePasteboardTestData(
    nativeType: UnsafePointer<CChar>,
    data: UnsafePointer<CChar>,
    itemCount: Int32
) -> Int32 {
    guard itemCount > 0 else { return -1 }
    let type = NSPasteboard.PasteboardType(String(cString: nativeType))
    let value = Data(String(cString: data).utf8)
    let items = (0..<Int(itemCount)).map { _ in
        let item = NSPasteboardItem()
        item.setData(value, forType: type)
        return item
    }
    let pasteboard = NSPasteboard.general
    pasteboard.clearContents()
    guard pasteboard.writeObjects(items) else { return -1 }
    return Int32(pasteboard.changeCount)
}

@_cdecl("writeFilesToPasteboard")
public func writeFilesToPasteboard(
    count: Int32,
    resolver: @convention(c) (Int32, UnsafeMutablePointer<CChar>, Int32) -> Int32
) -> Int {
    guard count > 0 else { return -1 }

    let pasteboard = NSPasteboard.general
    pasteboard.clearContents()

    activeProviders.removeAll()

    var items: [NSPasteboardItem] = []
    for i: Int32 in 0..<count {
        let index = i
        let pathProvider = { () -> String? in
            let bufferSize: Int32 = 4096
            let buffer = UnsafeMutablePointer<CChar>.allocate(capacity: Int(bufferSize))
            defer { buffer.deallocate() }
            let length = resolver(index, buffer, bufferSize)
            guard length >= 0 else { return nil }
            return String(cString: buffer)
        }
        let provider = LazyFilePasteboardProvider(pathProvider: pathProvider)
        activeProviders.append(provider)

        let item = NSPasteboardItem()
        // Lazy: data is provided via callback only when the pasteboard consumer reads it
        item.setDataProvider(provider, forTypes: [.fileURL])
        // Eager: mark as NemessixPaste to prevent self-consumption in the polling loop
        item.setData(Data(), forType: nemessixPasteOriginType)
        item.setData(Data(), forType: nexusPasteOriginType)
        items.append(item)
    }

    let success = pasteboard.writeObjects(items)
    return success ? pasteboard.changeCount : -1
}

private func synthesizedBundleIdentifier(for application: NSRunningApplication) -> String {
    let executable = application.executableURL?.lastPathComponent
        ?? application.localizedName
        ?? "process"
    let sanitized = executable
        .lowercased()
        .unicodeScalars
        .map { scalar in
            (scalar.value >= 0x61 && scalar.value <= 0x7A) ||
                (scalar.value >= 0x30 && scalar.value <= 0x39) ||
                scalar.value == 0x2E || scalar.value == 0x2D || scalar.value == 0x5F
                ? String(scalar)
                : "_"
        }
        .joined()
        .trimmingCharacters(in: CharacterSet(charactersIn: "._-"))
    return "unbundled.\(sanitized.isEmpty ? "process" : sanitized)"
}

private func stableBundleIdentifier(for application: NSRunningApplication) -> String {
    let bundleIdentifier = application.bundleIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
    return bundleIdentifier.isEmpty ? synthesizedBundleIdentifier(for: application) : bundleIdentifier
}

@_cdecl("getProvideDataCallCount")
public func getProvideDataCallCount() -> Int32 {
    return provideDataCallCount
}

@_cdecl("resetProvideDataCallCount")
public func resetProvideDataCallCount() {
    provideDataCallCount = 0
}

@_cdecl("getPassword")
public func getPassword(service: UnsafePointer<CChar>, account: UnsafePointer<CChar>) -> UnsafePointer<CChar>? {
    let serviceString = String(cString: service)
    let accountString = String(cString: account)

    let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: serviceString,
        kSecAttrAccount as String: accountString,
        kSecReturnData as String: kCFBooleanTrue!,
        kSecMatchLimit as String: kSecMatchLimitOne
    ]

    var item: CFTypeRef?
    let status = SecItemCopyMatching(query as CFDictionary, &item)

    guard status == errSecSuccess else {
        if status != errSecItemNotFound {
            NSLog("NemessixPaste Keychain read failed with OSStatus %d", status)
        }
        return nil
    }

    if let data = item as? Data, let password = String(data: data, encoding: .utf8) {
        return UnsafePointer<CChar>(strdup(password))
    }

    return nil
}

@_cdecl("setPassword")
public func setPassword(service: UnsafePointer<CChar>, account: UnsafePointer<CChar>, password: UnsafePointer<CChar>) -> Bool {
    let serviceString = String(cString: service)
    let accountString = String(cString: account)
    let passwordString = String(cString: password)

    let passwordData = passwordString.data(using: .utf8)!

    let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: serviceString,
        kSecAttrAccount as String: accountString,
        kSecValueData as String: passwordData,
        kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlocked
    ]

    // Try to add the item to the keychain
    let status = SecItemAdd(query as CFDictionary, nil)

    if status == errSecDuplicateItem {
        // Entry already exists, update it instead
        let searchQuery: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: serviceString,
            kSecAttrAccount as String: accountString
        ]
        let updateFields: [String: Any] = [
            kSecValueData as String: passwordData
        ]
        let updateStatus = SecItemUpdate(searchQuery as CFDictionary, updateFields as CFDictionary)
        return updateStatus == errSecSuccess
    }

    return status == errSecSuccess
}

@_cdecl("updatePassword")
public func updatePassword(service: UnsafePointer<CChar>, account: UnsafePointer<CChar>, newPassword: UnsafePointer<CChar>) -> Bool {
    let serviceString = String(cString: service)
    let accountString = String(cString: account)
    let newPasswordString = String(cString: newPassword)

    let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: serviceString,
        kSecAttrAccount as String: accountString
    ]

    let updateFields: [String: Any] = [
        kSecValueData as String: newPasswordString.data(using: .utf8)!
    ]

    let status = SecItemUpdate(query as CFDictionary, updateFields as CFDictionary)

    return status == errSecSuccess
}

@_cdecl("deletePassword")
public func deletePassword(service: UnsafePointer<CChar>, account: UnsafePointer<CChar>) -> Bool {
    let serviceString = String(cString: service)
    let accountString = String(cString: account)

    let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: serviceString,
        kSecAttrAccount as String: accountString
    ]

    let status = SecItemDelete(query as CFDictionary)

    return status == errSecSuccess
}

@_cdecl("getComputerName")
public func getComputerName() -> UnsafePointer<CChar>? {
    if let computerName = Host.current().localizedName {
        return UnsafePointer<CChar>(strdup(computerName))
    }
    return nil
}

@_cdecl("getHardwareUUID")
public func getHardwareUUID() -> UnsafePointer<CChar>? {
    if let uuid = IOPlatformUUID() {
        return UnsafePointer<CChar>(strdup(uuid))
    }
    return nil
}

private func IOPlatformUUID() -> String? {
    let platformExpert = IOServiceGetMatchingService(kIOMasterPortDefault,
                                                     IOServiceMatching("IOPlatformExpertDevice"))
    defer { IOObjectRelease(platformExpert) }

    guard platformExpert != 0 else { return nil }
    guard let serialNumberAsCFString = IORegistryEntryCreateCFProperty(platformExpert,
                                                                       "IOPlatformUUID" as CFString,
                                                                       kCFAllocatorDefault,
                                                                       0).takeRetainedValue() as? String else { return nil }
    return serialNumberAsCFString
}

@_cdecl("saveAppIcon")
public func saveAppIcon(bundleIdentifier: UnsafePointer<CChar>, path: UnsafePointer<CChar>) {
    let bundleIdentifierString = String(cString: bundleIdentifier)
    let filePath = String(cString: path)

    if let app = NSRunningApplication.runningApplications(withBundleIdentifier: bundleIdentifierString).first {
        if let icon = app.icon, let tiffData = icon.tiffRepresentation {
            let bitmapImage = NSBitmapImageRep(data: tiffData)
            if let data = bitmapImage?.representation(using: .png, properties: [:]) {
                do {
                    try data.write(to: URL(fileURLWithPath: filePath))
                } catch {
                    print("Failed to write icon data to file: \(error)")
                }
            }
        }
    }
}

@_cdecl("mainToBack")
public func mainToBack(
    appName: UnsafePointer<CChar>
) {
    let appNameString = String(cString: appName)
    DispatchQueue.main.async {
        _ = hideWindowAndActivateApp(hideTitle: "NemessixPaste", appName: appNameString)
    }
}

@_cdecl("mainToBackForProcess")
public func mainToBackForProcess(processIdentifier: Int64) {
    DispatchQueue.main.async {
        _ = hideWindowAndActivateApp(hideTitle: "NemessixPaste", processIdentifier: pid_t(processIdentifier))
    }
}

@_cdecl("mainToBackAndPasteForProcess")
public func mainToBackAndPasteForProcess(
    processIdentifier: Int64,
    keyCodesPointer: UnsafePointer<Int32>,
    count: Int
) {
    let keyCodes = Array(UnsafeBufferPointer(start: keyCodesPointer, count: count))
    DispatchQueue.main.async {
        guard let targetPid = hideWindowAndActivateApp(hideTitle: "NemessixPaste", processIdentifier: pid_t(processIdentifier)) else { return }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) {
            guard NSWorkspace.shared.frontmostApplication?.processIdentifier == targetPid else { return }
            keyCodes.withUnsafeBufferPointer { buffer in
                guard let baseAddress = buffer.baseAddress else { return }
                simulatePasteCommand(keyCodesPointer: baseAddress, count: buffer.count)
            }
        }
    }
}

@_cdecl("mainToBackAndPaste")
public func mainToBack(
    appName: UnsafePointer<CChar>,
    keyCodesPointer: UnsafePointer<Int32>,
    count: Int
) {
    let appNameString = String(cString: appName)
    let keyCodes = Array(UnsafeBufferPointer(start: keyCodesPointer, count: count))
    DispatchQueue.main.async {
        _ = hideWindowAndActivateApp(hideTitle: "NemessixPaste", appName: appNameString)

        DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) {
            keyCodes.withUnsafeBufferPointer { buffer in
                guard let baseAddress = buffer.baseAddress else { return }
                simulatePasteCommand(keyCodesPointer: baseAddress, count: buffer.count)
            }
        }
    }
}

private let capturedFocusMetadataVersion: Int32 = 1
private let capturedFocusAXTimeout: Float = 0.15
private let capturedFocusTransitionQueue = DispatchQueue(
    label: "com.destroyedteam.nemessixpaste.focus-target",
    qos: .userInteractive
)

private func currentEpochMilliseconds() -> Int64 {
    Int64((Date().timeIntervalSince1970 * 1_000.0).rounded(.down))
}

private struct FrontmostApplicationRecord: @unchecked Sendable {
    let application: NSRunningApplication
    let activatedAtEpochMillis: Int64
}

/**
 * AppKit-main observer that continuously retains the exact frontmost NSRunningApplication. The
 * hotkey path reads only this lock-protected reference; it never synchronously enters AppKit.
 */
private final class FrontmostApplicationMonitor: @unchecked Sendable {
    private let lock = NSLock()
    private var recentApplications: [FrontmostApplicationRecord] = []
    private var observer: NSObjectProtocol?

    func start() {
        if Thread.isMainThread {
            installOnMain()
        } else {
            DispatchQueue.main.async { self.installOnMain() }
        }
    }

    func snapshot(
        atEpochMillis requestedAtEpochMillis: Int64,
        excludingBundleIdentifier: String
    ) -> NSRunningApplication? {
        guard requestedAtEpochMillis > 0 else { return nil }
        lock.lock()
        defer { lock.unlock() }
        // Select the application that was known to be frontmost at invocation, never merely the
        // newest non-self application in history. A self activation strictly after the JVM timestamp
        // is the shelf taking focus and is ignored; self at/before invocation fails closed.
        guard let record = recentApplications.reversed().first(where: {
            $0.activatedAtEpochMillis <= requestedAtEpochMillis && !$0.application.isTerminated
        }) else { return nil }
        let application = record.application
        guard excludingBundleIdentifier.isEmpty ||
                application.bundleIdentifier != excludingBundleIdentifier
        else { return nil }
        return application
    }

    private func update(_ application: NSRunningApplication?) {
        guard let application = application else { return }
        lock.lock()
        // Keep repeated activations of the same process: request-time lookup needs the historical
        // activation boundary, not merely one mutable record per PID.
        recentApplications.removeAll { $0.application.isTerminated }
        recentApplications.append(
            FrontmostApplicationRecord(
                application: application,
                activatedAtEpochMillis: currentEpochMilliseconds()
            )
        )
        if recentApplications.count > 16 {
            recentApplications.removeFirst(recentApplications.count - 16)
        }
        lock.unlock()
    }

    private func installOnMain() {
        precondition(Thread.isMainThread)
        update(NSWorkspace.shared.frontmostApplication)
        guard observer == nil else { return }
        observer = NSWorkspace.shared.notificationCenter.addObserver(
            forName: NSWorkspace.didActivateApplicationNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            let application = notification.userInfo?[NSWorkspace.applicationUserInfoKey]
                as? NSRunningApplication
            self?.update(application)
        }
    }
}

private let frontmostApplicationMonitor = FrontmostApplicationMonitor()

@_cdecl("startSearchFocusTargetMonitor")
public func startSearchFocusTargetMonitor() {
    frontmostApplicationMonitor.start()
}

/**
 * One exact invocation target. NSRunningApplication is retained directly, so an application with
 * several processes sharing a bundle identifier can never be substituted by a later `.first`.
 * AX references are written and consumed only on capturedFocusTransitionQueue.
 */
private final class CapturedSearchFocusTarget: @unchecked Sendable {
    let token: Int64
    let application: NSRunningApplication
    let bundleIdentifier: String
    let localizedName: String
    let processIdentifier: pid_t
    let windowIdentifier: String
    var axApplication: AXUIElement?
    var focusedWindow: AXUIElement?
    var focusedElement: AXUIElement?
    var generation: Int64 = 0

    init(token: Int64, application: NSRunningApplication) {
        self.token = token
        self.application = application
        self.bundleIdentifier = stableBundleIdentifier(for: application)
        self.localizedName = application.localizedName ?? self.bundleIdentifier
        self.processIdentifier = application.processIdentifier
        // This is the stable public registry identity for the retained AXUIElement. It is never
        // derived from a mutable window title and remains unique even if kAXIdentifier is absent.
        self.windowIdentifier = "ax-window:\(application.processIdentifier):\(token)"
    }

    var encodedMetadata: String {
        [
            String(capturedFocusMetadataVersion),
            String(token),
            String(processIdentifier),
            encodeCapturedFocusMetadata(bundleIdentifier),
            encodeCapturedFocusMetadata(localizedName),
            encodeCapturedFocusMetadata(windowIdentifier)
        ].joined(separator: "|")
    }
}

private func encodeCapturedFocusMetadata(_ value: String) -> String {
    Data(value.utf8).base64EncodedString()
}

private final class CapturedSearchFocusRegistry: @unchecked Sendable {
    private let lock = NSLock()
    private var nextToken: Int64 = 0
    private var targets: [Int64: CapturedSearchFocusTarget] = [:]

    func capture(_ application: NSRunningApplication) -> CapturedSearchFocusTarget? {
        guard !application.isTerminated,
              application.processIdentifier > 0
        else { return nil }

        lock.lock()
        defer { lock.unlock() }
        guard nextToken < Int64.max else { return nil }
        nextToken += 1
        let target = CapturedSearchFocusTarget(token: nextToken, application: application)
        targets[target.token] = target
        return target
    }

    func bind(token: Int64, generation: Int64) -> Bool {
        guard token > 0, generation > 0 else { return false }
        lock.lock()
        defer { lock.unlock() }
        guard let target = targets[token] else { return false }
        if generation >= target.generation {
            target.generation = generation
        }
        return target.generation == generation
    }

    func target(token: Int64, generation: Int64) -> CapturedSearchFocusTarget? {
        lock.lock()
        defer { lock.unlock() }
        guard let target = targets[token], target.generation == generation else { return nil }
        return target
    }

    func isRegistered(_ target: CapturedSearchFocusTarget, generation: Int64? = nil) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard targets[target.token] === target else { return false }
        return generation == nil || target.generation == generation
    }

    func release(token: Int64) -> Bool {
        guard token > 0 else { return false }
        lock.lock()
        defer { lock.unlock() }
        return targets.removeValue(forKey: token) != nil
    }

    func count() -> Int32 {
        lock.lock()
        defer { lock.unlock() }
        return Int32(targets.count)
    }
}

private let capturedSearchFocusRegistry = CapturedSearchFocusRegistry()

private func copiedAXElement(_ element: AXUIElement, attribute: CFString) -> AXUIElement? {
    var value: CFTypeRef?
    guard AXUIElementCopyAttributeValue(element, attribute, &value) == .success,
          let value = value,
          CFGetTypeID(value) == AXUIElementGetTypeID()
    else { return nil }
    return unsafeBitCast(value, to: AXUIElement.self)
}

private func isAXElementAlive(_ element: AXUIElement) -> Bool {
    var role: CFTypeRef?
    return AXUIElementCopyAttributeValue(element, kAXRoleAttribute as CFString, &role) == .success
}

private func configureCapturedAXTimeout(_ element: AXUIElement) -> Bool {
    AXUIElementSetMessagingTimeout(element, capturedFocusAXTimeout) == .success
}

private func axElement(
    _ element: AXUIElement,
    belongsTo window: AXUIElement,
    canContinue: () -> Bool = { true }
) -> Bool {
    guard canContinue(),
          isAXElementAlive(element),
          canContinue(),
          let owningWindow = copiedAXElement(element, attribute: kAXWindowAttribute as CFString),
          canContinue()
    else { return false }
    return CFEqual(owningWindow, window)
}

private func captureAccessibilityTarget(_ target: CapturedSearchFocusTarget) {
    let canContinue = { capturedSearchFocusRegistry.isRegistered(target) }
    guard canContinue() else { return }
    let application = AXUIElementCreateApplication(target.processIdentifier)
    guard canContinue(), configureCapturedAXTimeout(application), canContinue() else { return }

    var focusedWindow = copiedAXElement(application, attribute: kAXFocusedWindowAttribute as CFString)
    guard canContinue() else { return }
    if let window = focusedWindow,
       (!configureCapturedAXTimeout(window) || !canContinue())
    {
        focusedWindow = nil
    }

    guard canContinue() else { return }
    var focusedElement = copiedAXElement(application, attribute: kAXFocusedUIElementAttribute as CFString)
    guard canContinue() else { return }
    if let element = focusedElement,
       (!configureCapturedAXTimeout(element) ||
           !canContinue() ||
           focusedWindow.map({
               !axElement(element, belongsTo: $0, canContinue: canContinue)
           }) != false)
    {
        focusedElement = nil
    }

    // Focused-window and focused-element reads are separate AX messages. Re-read the window so a
    // transition between those messages cannot produce a mismatched target pair.
    if let window = focusedWindow {
        guard canContinue() else { return }
        let confirmedWindow = copiedAXElement(application, attribute: kAXFocusedWindowAttribute as CFString)
        guard canContinue() else { return }
        if confirmedWindow == nil || !CFEqual(confirmedWindow!, window) {
            focusedWindow = nil
            focusedElement = nil
        }
    } else {
        focusedElement = nil
    }
    guard canContinue() else { return }
    target.axApplication = application
    target.focusedWindow = focusedWindow
    target.focusedElement = focusedElement
}

@_cdecl("captureSearchFocusTarget")
public func captureSearchFocusTarget(
    excludedBundleIdentifier: UnsafePointer<CChar>,
    requestedAtEpochMillis: Int64,
    leasedTargetToken: UnsafeMutablePointer<Int64>?
) -> UnsafePointer<CChar>? {
    // Kotlin invokes this on IO. The retained history also makes the capture race-proof if the
    // NemessixPaste shelf became frontmost before this worker ran: its own bundle is excluded.
    leasedTargetToken?.pointee = 0
    let excludedBundle = String(cString: excludedBundleIdentifier)
    let snapshotStartedAt = DispatchTime.now().uptimeNanoseconds
    let application = frontmostApplicationMonitor.snapshot(
        atEpochMillis: requestedAtEpochMillis,
        excludingBundleIdentifier: excludedBundle
    )
    let snapshotNanos = DispatchTime.now().uptimeNanoseconds - snapshotStartedAt
    if snapshotNanos > 5_000_000 {
        NSLog("NemessixPaste retained focus snapshot took %.1f ms", Double(snapshotNanos) / 1_000_000.0)
    }
    guard let application = application,
          let target = capturedSearchFocusRegistry.capture(application)
    else { return nil }
    capturedFocusTransitionQueue.async {
        captureAccessibilityTarget(target)
    }
    // The out-of-band token lets the JVM release the lease even if versioned metadata decoding
    // fails. It is written before strdup so allocation failure is covered as well.
    leasedTargetToken?.pointee = target.token
    return UnsafePointer<CChar>(strdup(target.encodedMetadata))
}

@_cdecl("bindSearchFocusTarget")
public func bindSearchFocusTarget(_ targetToken: Int64, generation: Int64) -> Int32 {
    capturedSearchFocusRegistry.bind(token: targetToken, generation: generation) ? 1 : 0
}

@_cdecl("releaseSearchFocusTarget")
public func releaseSearchFocusTarget(_ targetToken: Int64) -> Int32 {
    capturedSearchFocusRegistry.release(token: targetToken) ? 1 : 0
}

@_cdecl("getSearchFocusTargetCount")
public func getSearchFocusTargetCount() -> Int32 {
    capturedSearchFocusRegistry.count()
}

private let focusRestoreFailed: Int32 = 0
private let focusRestoreExact: Int32 = 1
private let focusRestoreApplicationOnly: Int32 = 2
private let focusRestoreCancelled: Int32 = 3
private let focusRestoreTimedOut: Int32 = 4

private final class FocusRestoreCompletion: @unchecked Sendable {
    private let lock = NSLock()
    private let semaphore = DispatchSemaphore(value: 0)
    private var status: Int32?

    func isWaiting() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return status == nil
    }

    @discardableResult
    func complete(_ value: Int32) -> Bool {
        lock.lock()
        guard status == nil else {
            lock.unlock()
            return false
        }
        status = value
        lock.unlock()
        semaphore.signal()
        return true
    }

    func wait(timeoutMillis: Int32) -> Int32 {
        let timeout = max(1, Int(timeoutMillis))
        if semaphore.wait(timeout: .now() + .milliseconds(timeout)) == .timedOut {
            _ = complete(focusRestoreTimedOut)
        }
        lock.lock()
        defer { lock.unlock() }
        return status ?? focusRestoreFailed
    }
}

private func activateCapturedApplication(_ target: CapturedSearchFocusTarget) -> Bool {
    precondition(Thread.isMainThread)
    guard !target.application.isTerminated else { return false }
    return target.application.isActive ||
        target.application.activate(options: [.activateIgnoringOtherApps])
}

/** Runs only on capturedFocusTransitionQueue. */
private func restoreCapturedAccessibilityFocus(
    _ target: CapturedSearchFocusTarget,
    requireFocusedElement: Bool,
    verifyImmediately: Bool = true,
    canContinue: () -> Bool
) -> Bool {
    guard canContinue(),
          let application = target.axApplication,
          let window = target.focusedWindow,
          isAXElementAlive(window),
          canContinue()
    else { return false }

    // Public AX ordering contract: unminimize -> focused window -> raise -> focused element.
    // Some roles do not expose kAXMinimized; unsupported is intentionally non-fatal.
    _ = AXUIElementSetAttributeValue(
        window,
        kAXMinimizedAttribute as CFString,
        kCFBooleanFalse
    )
    guard canContinue() else { return false }
    let focusedWindowStatus = AXUIElementSetAttributeValue(
        application,
        kAXFocusedWindowAttribute as CFString,
        window
    )
    // Some Chromium/ChatGPT AX attributes are read-only when already focused.
    // Accept an exact readback in that case, never a different window/control.
    guard canContinue(),
          focusedWindowStatus == .success || capturedAccessibilityWindowIsCurrent(target, canContinue: canContinue)
    else { return false }
    _ = AXUIElementPerformAction(window, kAXRaiseAction as CFString)
    guard canContinue() else { return false }

    if requireFocusedElement {
        guard let element = target.focusedElement,
              axElement(element, belongsTo: window, canContinue: canContinue),
              canContinue(),
              (AXUIElementSetAttributeValue(
                  element,
                  kAXFocusedAttribute as CFString,
                  kCFBooleanTrue
              ) == .success || capturedAccessibilityFocusIsCurrent(
                  target,
                  requireFocusedElement: true,
                  canContinue: canContinue
              )),
              canContinue()
        else { return false }
    } else if let element = target.focusedElement,
              axElement(element, belongsTo: window, canContinue: canContinue),
              canContinue()
    {
        _ = AXUIElementSetAttributeValue(
            element,
            kAXFocusedAttribute as CFString,
            kCFBooleanTrue
        )
        guard canContinue() else { return false }
    }
    // AX setters acknowledge the request, not the target application's run-loop
    // completion. The paste path verifies exact focus after its stabilization
    // interval, immediately before the single injection; an eager read here can
    // cancel the first paste just before ChatGPT has applied the focus request.
    return !verifyImmediately || capturedAccessibilityFocusIsCurrent(
        target,
        requireFocusedElement: requireFocusedElement,
        canContinue: canContinue
    )
}

/** Non-mutating exact-window validation; runs only on capturedFocusTransitionQueue. */
private func capturedAccessibilityWindowIsCurrent(
    _ target: CapturedSearchFocusTarget,
    canContinue: () -> Bool = { true }
) -> Bool {
    guard canContinue(),
          let application = target.axApplication,
          let window = target.focusedWindow,
          isAXElementAlive(window),
          canContinue(),
          let currentWindow = copiedAXElement(
              application,
              attribute: kAXFocusedWindowAttribute as CFString
          ),
          canContinue()
    else { return false }
    return CFEqual(currentWindow, window)
}

/** Exact paste validation includes the original focused control, not merely its window. */
private func capturedAccessibilityFocusIsCurrent(
    _ target: CapturedSearchFocusTarget,
    requireFocusedElement: Bool,
    canContinue: () -> Bool = { true }
) -> Bool {
    guard capturedAccessibilityWindowIsCurrent(target, canContinue: canContinue) else { return false }
    guard requireFocusedElement else { return true }
    guard canContinue(),
          let application = target.axApplication,
          let window = target.focusedWindow,
          let element = target.focusedElement,
          axElement(element, belongsTo: window, canContinue: canContinue),
          canContinue(),
          let currentElement = copiedAXElement(
              application,
              attribute: kAXFocusedUIElementAttribute as CFString
          ),
          canContinue()
    else { return false }
    return CFEqual(currentElement, element)
}

/**
 * Non-mutating window-level validation for paste safety; runs only on capturedFocusTransitionQueue.
 * If a window was captured, verifies that window is still alive and that focus has not moved to a
 * different window of the same process. Apps that do not expose AX windows or focused sub-elements
 * (e.g., Qt/WeChat or custom webview hosts) still pass as long as the exact process is frontmost.
 */
private func capturedPasteTargetWindowMatches(
    _ target: CapturedSearchFocusTarget,
    canContinue: () -> Bool = { true }
) -> Bool {
    guard canContinue() else { return false }
    guard let window = target.focusedWindow else {
        // No AX window was captured at recall time; rely on strict frontmostPID verification.
        return true
    }
    guard isAXElementAlive(window), canContinue() else { return false }
    guard let application = target.axApplication else { return true }
    if let currentWindow = copiedAXElement(
        application,
        attribute: kAXFocusedWindowAttribute as CFString
    ) {
        guard canContinue() else { return false }
        return CFEqual(currentWindow, window)
    }
    // Some apps transiently fail AXFocusedWindow reads right after activation while still alive.
    return canContinue()
}

private func capturedTargetIsCurrent(
    _ target: CapturedSearchFocusTarget,
    generation: Int64
) -> Bool {
    capturedSearchFocusRegistry.isRegistered(target, generation: generation) &&
        windowFocusGenerationGate.isLatest(generation) &&
        !target.application.isTerminated
}

@_cdecl("restoreSearchFocusTarget")
public func restoreSearchFocusTarget(
    _ targetToken: Int64,
    generation: Int64,
    timeoutMillis: Int32
) -> Int32 {
    // Kotlin invokes this from Dispatchers.IO. AppKit never waits on AX; each main-queue step hands
    // control back to the serial AX transition queue before a bounded accessibility operation.
    guard !Thread.isMainThread,
          let target = capturedSearchFocusRegistry.target(token: targetToken, generation: generation)
    else { return focusRestoreFailed }
    let completion = FocusRestoreCompletion()
    capturedFocusTransitionQueue.async {
        guard completion.isWaiting(), capturedTargetIsCurrent(target, generation: generation) else {
            _ = completion.complete(focusRestoreCancelled)
            return
        }
        DispatchQueue.main.async {
            guard completion.isWaiting(), capturedTargetIsCurrent(target, generation: generation) else {
                _ = completion.complete(focusRestoreCancelled)
                return
            }
            let activated = activateCapturedApplication(target)
            capturedFocusTransitionQueue.async {
                guard completion.isWaiting(), capturedTargetIsCurrent(target, generation: generation) else {
                    _ = completion.complete(focusRestoreCancelled)
                    return
                }
                guard activated else {
                    _ = completion.complete(focusRestoreFailed)
                    return
                }
                // Escape may fall back to exact-process activation if the captured window closed.
                let canContinue = {
                    completion.isWaiting() &&
                        capturedTargetIsCurrent(target, generation: generation)
                }
                let status = restoreCapturedAccessibilityFocus(
                    target,
                    requireFocusedElement: false,
                    canContinue: canContinue
                )
                    ? focusRestoreExact
                    : focusRestoreApplicationOnly
                _ = completion.complete(status)
            }
        }
    }
    return completion.wait(timeoutMillis: timeoutMillis)
}

private let searchPasteFailed: Int32 = 0
private let searchPasteSucceeded: Int32 = 1
private let searchPasteCancelled: Int32 = 2
private let searchPasteTimedOut: Int32 = 3

/** One blocking JNA caller, completed exactly once by its AppKit paste operation or timeout. */
private final class SearchPasteCompletion: @unchecked Sendable {
    private let lock = NSLock()
    private let semaphore = DispatchSemaphore(value: 0)
    // 0 = waiting for AppKit/delay, -1 = injection claimed, positive = terminal ABI status.
    private var state: Int32 = 0

    func isWaiting() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return state == 0
    }

    func completeWaiting(_ status: Int32) -> Bool {
        lock.lock()
        guard state == 0 else {
            lock.unlock()
            return false
        }
        state = status
        lock.unlock()
        semaphore.signal()
        return true
    }

    func claimInjection() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard state == 0 else { return false }
        state = -1
        return true
    }

    func completeInjection(_ status: Int32) {
        lock.lock()
        guard state == -1 else {
            lock.unlock()
            return
        }
        state = status
        lock.unlock()
        semaphore.signal()
    }

    func wait(timeoutMillis: Int32) -> Int32 {
        let boundedTimeout = max(1, Int(timeoutMillis))
        if semaphore.wait(timeout: .now() + .milliseconds(boundedTimeout)) == .timedOut {
            if completeWaiting(searchPasteTimedOut) {
                return searchPasteTimedOut
            }
            // Injection has already been atomically claimed. CGEvent posting is synchronous and
            // short. Keep even this final wait bounded so a JNA caller can never strand an IO
            // worker if an unexpected native failure occurs after the claim.
            _ = semaphore.wait(timeout: .now() + .milliseconds(75))
        }

        lock.lock()
        defer { lock.unlock() }
        // A claimed injection is the linearization point. If CGEvent delivery itself outlives the
        // final 75 ms acknowledgement allowance, report the committed paste rather than a false
        // failure that could make the caller retry and paste twice.
        return state == -1 ? searchPasteSucceeded : (state > 0 ? state : searchPasteFailed)
    }
}

/**
 * Process-wide ownership for one native paste attempt. Request ids are monotonic tombstones, just
 * like focus generations: a cancellation that wins before the blocking JNA call starts prevents
 * that late call from registering itself and posting keys.
 */
private final class SearchPasteRequestGate: @unchecked Sendable {
    private let lock = NSLock()
    private var highWatermark: Int64 = 0
    private var activeRequest: Int64 = 0
    private var activeGeneration: Int64 = 0
    private var activeCompletion: SearchPasteCompletion?
    private var activePhase: Int32 = 0
    private var activeInjectionClaimed = false

    func begin(
        request: Int64,
        generation: Int64,
        completion: SearchPasteCompletion
    ) -> Bool {
        guard request > 0, generation > 0 else { return false }
        lock.lock()
        defer { lock.unlock() }

        guard request > highWatermark, activeRequest == 0 else { return false }
        // Fixed lock order is request -> focus everywhere. A stale generation must not advance the
        // request watermark or evict a newer generation's active paste request.
        guard windowFocusGenerationGate.isLatest(generation) else { return false }
        highWatermark = request
        activeRequest = request
        activeGeneration = generation
        activeCompletion = completion
        activePhase = 1
        activeInjectionClaimed = false
        return true
    }

    func isActive(request: Int64, generation: Int64) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return activeRequest == request && activeGeneration == generation
    }

    func markRestored(request: Int64, generation: Int64) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard activeRequest == request, activeGeneration == generation else { return false }
        activePhase = 2
        return true
    }

    func phase(request: Int64) -> Int32 {
        lock.lock()
        defer { lock.unlock() }
        return activeRequest == request ? activePhase : 0
    }

    /**
     * Atomically commits one injection without holding either native gate during CGEvent posting.
     * A cancellation returning success therefore won before this claim and no later event may be
     * posted; a cancellation losing to this claim returns false because delivery is committed.
     * Lock order is request -> focus -> completion throughout this type.
     */
    func claimInjection(
        request: Int64,
        generation: Int64,
    ) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        guard activeRequest == request,
              activeGeneration == generation,
              !activeInjectionClaimed,
              windowFocusGenerationGate.isLatest(generation),
              let completion = activeCompletion,
              completion.claimInjection()
        else { return false }
        activeInjectionClaimed = true
        activePhase = 3
        return true
    }

    func finish(request: Int64) {
        lock.lock()
        defer { lock.unlock() }
        guard activeRequest == request else { return }
        activeRequest = 0
        activeGeneration = 0
        activeCompletion = nil
        activePhase = 0
        activeInjectionClaimed = false
    }

    func cancel(request: Int64) -> SearchPasteCompletion? {
        guard request > 0 else { return nil }
        lock.lock()
        defer { lock.unlock() }

        if request > highWatermark {
            highWatermark = request
        }
        guard activeRequest == request else { return nil }
        // The injection claim is the point of no return. Returning nil makes cancellation's public
        // result honest and, critically, prevents a caller from observing successful cancellation
        // before a process-directed event is posted outside this lock.
        guard !activeInjectionClaimed else { return nil }
        activeRequest = 0
        activeGeneration = 0
        let completion = activeCompletion
        activeCompletion = nil
        activePhase = 0
        activeInjectionClaimed = false
        return completion
    }
}

private let searchPasteRequestGate = SearchPasteRequestGate()

@_cdecl("cancelSearchPasteRequest")
public func cancelSearchPasteRequest(_ request: Int64) -> Int32 {
    let completion = searchPasteRequestGate.cancel(request: request)
    // Signal outside the request lock. A claimed injection is not cancellable and returns 0.
    _ = completion?.completeWaiting(searchPasteCancelled)
    return completion == nil ? 0 : 1
}

@_cdecl("getSearchPasteRequestPhase")
public func getSearchPasteRequestPhase(_ request: Int64) -> Int32 {
    searchPasteRequestGate.phase(request: request)
}

@_cdecl("searchToBackAndPaste")
public func searchToBackAndPaste(
    targetToken: Int64,
    keyCodesPointer: UnsafePointer<Int32>,
    count: Int,
    generation: Int64,
    request: Int64,
    timeoutMillis: Int32
) -> Int32 {
    // This API intentionally blocks until the actual delayed paste is posted. Kotlin must invoke
    // it only from its IO dispatcher; returning here prevents an accidental AppKit-main deadlock.
    guard !Thread.isMainThread, count > 0 else { return searchPasteFailed }

    let keyCodes = Array(UnsafeBufferPointer(start: keyCodesPointer, count: count))
    let completion = SearchPasteCompletion()
    guard let target = capturedSearchFocusRegistry.target(
        token: targetToken,
        generation: generation
    ) else { return searchPasteCancelled }
    guard searchPasteRequestGate.begin(
        request: request,
        generation: generation,
        completion: completion
    ) else {
        return searchPasteCancelled
    }
    capturedFocusTransitionQueue.async {
        let canContinue = {
            completion.isWaiting() &&
                searchPasteRequestGate.isActive(request: request, generation: generation) &&
                capturedTargetIsCurrent(target, generation: generation)
        }
        // Strict app/window liveness check: if a specific window was captured and has since closed,
        // fail closed rather than pasting into a substitute window. Do NOT require an AX focused
        // sub-element here: Qt/WeChat and some Electron/webview inputs do not expose a stable
        // writable AXFocusedUIElement.
        guard canContinue() else {
            _ = completion.completeWaiting(searchPasteCancelled)
            return
        }
        if let focusedWindow = target.focusedWindow, !isAXElementAlive(focusedWindow) {
            NSLog("NemessixPaste search paste cancelled: captured window closed pid=%d", target.processIdentifier)
            _ = completion.completeWaiting(searchPasteCancelled)
            return
        }

        DispatchQueue.main.async {
            guard completion.isWaiting(),
                  searchPasteRequestGate.isActive(request: request, generation: generation),
                  capturedTargetIsCurrent(target, generation: generation)
            else {
                _ = completion.completeWaiting(searchPasteCancelled)
                return
            }
            let activated = activateCapturedApplication(target)
            capturedFocusTransitionQueue.async {
                guard canContinue(), activated else {
                    NSLog("NemessixPaste search paste cancelled: activate failed pid=%d", target.processIdentifier)
                    _ = completion.completeWaiting(searchPasteCancelled)
                    return
                }
                if let window = target.focusedWindow {
                    guard isAXElementAlive(window), canContinue() else {
                        NSLog("NemessixPaste search paste cancelled: window closed during restore pid=%d", target.processIdentifier)
                        _ = completion.completeWaiting(searchPasteCancelled)
                        return
                    }
                    _ = restoreCapturedAccessibilityFocus(
                        target,
                        requireFocusedElement: false,
                        verifyImmediately: false,
                        canContinue: canContinue
                    )
                }
                guard searchPasteRequestGate.markRestored(request: request, generation: generation) else {
                    _ = completion.completeWaiting(searchPasteCancelled)
                    return
                }

                // Poll briefly off AppKit main until the captured process is confirmed frontmost
                // (and its captured window, if any, is current), allowing both fast native apps
                // and slower Electron/Qt apps to settle before a single HID Cmd+V injection.
                let pollDeadline = DispatchTime.now() + .milliseconds(500)
                let initialDelayMillis = 150
                let pollStepMillis = 25

                func verifyAndPost() {
                    guard canContinue() else {
                        _ = completion.completeWaiting(searchPasteCancelled)
                        return
                    }
                    DispatchQueue.main.async {
                        let frontmostPID = NSWorkspace.shared.frontmostApplication?.processIdentifier ?? 0
                        capturedFocusTransitionQueue.async {
                            guard canContinue() else {
                                _ = completion.completeWaiting(searchPasteCancelled)
                                return
                            }
                            let frontmostReady = frontmostPID == target.processIdentifier
                            let windowReady = frontmostReady && capturedPasteTargetWindowMatches(target, canContinue: canContinue)
                            if !windowReady {
                                if DispatchTime.now() < pollDeadline && canContinue() {
                                    capturedFocusTransitionQueue.asyncAfter(deadline: .now() + .milliseconds(pollStepMillis)) {
                                        verifyAndPost()
                                    }
                                    return
                                }
                                NSLog(
                                    "NemessixPaste search paste cancelled: target not frontmost targetPid=%d frontmostPid=%d",
                                    target.processIdentifier,
                                    frontmostPID
                                )
                                _ = completion.completeWaiting(searchPasteCancelled)
                                return
                            }
                            keyCodes.withUnsafeBufferPointer { buffer in
                                guard let baseAddress = buffer.baseAddress else {
                                    _ = completion.completeWaiting(searchPasteFailed)
                                    return
                                }
                                guard let events = makePasteCommandEvents(
                                    keyCodesPointer: baseAddress,
                                    count: buffer.count
                                ) else {
                                    _ = completion.completeWaiting(searchPasteFailed)
                                    return
                                }
                                guard searchPasteRequestGate.claimInjection(
                                    request: request,
                                    generation: generation
                                ) else {
                                    _ = completion.completeWaiting(searchPasteCancelled)
                                    return
                                }
                                // No request/generation lock is held during CoreGraphics delivery.
                                // The atomic claim above linearizes this post against cancellation.
                                let pasted = postPasteCommand(
                                    events,
                                    targetPID: target.processIdentifier
                                )
                                completion.completeInjection(
                                    pasted ? searchPasteSucceeded : searchPasteFailed
                                )
                            }
                        }
                    }
                }

                capturedFocusTransitionQueue.asyncAfter(deadline: .now() + .milliseconds(initialDelayMillis)) {
                    verifyAndPost()
                }
            }
        }
    }
    let status = completion.wait(timeoutMillis: timeoutMillis)
    searchPasteRequestGate.finish(request: request)
    return status
}

@_cdecl("searchToBackAndControlVPaste")
public func searchToBackAndControlVPaste(
    targetToken: Int64,
    generation: Int64,
    request: Int64,
    timeoutMillis: Int32
) -> Int32 {
    let keyCodes: [Int32] = [59, 9]
    return keyCodes.withUnsafeBufferPointer { buffer in
        guard let baseAddress = buffer.baseAddress else { return searchPasteFailed }
        return searchToBackAndPaste(
            targetToken: targetToken,
            keyCodesPointer: baseAddress,
            count: buffer.count,
            generation: generation,
            request: request,
            timeoutMillis: timeoutMillis
        )
    }
}

private func hideWindowAndActivateApp(hideTitle: String, appName: String) -> pid_t? {
    let windows = NSApplication.shared.windows
    for window in windows {
        if window.title == hideTitle {
            if NSApp.isActive {
                window.orderBack(nil)
                NSApp.hide(nil)
            }
            break
        }
    }

    return activateApp(appName: appName)
}

private func hideWindowAndActivateApp(hideTitle: String, processIdentifier: pid_t) -> pid_t? {
    let windows = NSApplication.shared.windows
    for window in windows where window.title == hideTitle {
        if NSApp.isActive {
            window.orderBack(nil)
            NSApp.hide(nil)
        }
        break
    }
    return activateApp(processIdentifier: processIdentifier)
}

private func activateApp(appName: String) -> pid_t? {
    let apps = NSRunningApplication.runningApplications(withBundleIdentifier: appName)
    if let app = apps.first {
        let accepted = app.isActive || app.activate(options: [.activateIgnoringOtherApps])
        return accepted ? app.processIdentifier : nil
    }
    return nil
}

private func activateApp(processIdentifier: pid_t) -> pid_t? {
    guard processIdentifier > 0,
          let app = NSRunningApplication(processIdentifier: processIdentifier) else { return nil }
    let accepted = app.isActive || app.activate(options: [.activateIgnoringOtherApps])
    return accepted ? app.processIdentifier : nil
}

@_cdecl("isSearchPasteTargetCurrent")
public func isSearchPasteTargetCurrent(
    _ targetToken: Int64,
    generation: Int64,
    timeoutMillis: Int32
) -> Int32 {
    guard !Thread.isMainThread,
          let target = capturedSearchFocusRegistry.target(token: targetToken, generation: generation)
    else { return 0 }
    let completion = FocusRestoreCompletion()
    DispatchQueue.main.async {
        let frontmostPID = NSWorkspace.shared.frontmostApplication?.processIdentifier ?? 0
        capturedFocusTransitionQueue.async {
            let exact =
                completion.isWaiting() &&
                capturedTargetIsCurrent(target, generation: generation) &&
                frontmostPID == target.processIdentifier &&
                capturedPasteTargetWindowMatches(
                    target,
                    canContinue: {
                        completion.isWaiting() &&
                            capturedTargetIsCurrent(target, generation: generation)
                    }
                )
            _ = completion.complete(exact ? focusRestoreExact : focusRestoreCancelled)
        }
    }
    return completion.wait(timeoutMillis: timeoutMillis) == focusRestoreExact ? 1 : 0
}

@_cdecl("setWindowLevelPopUpMenu")
public func setWindowLevelPopUpMenu(_ rawPtr: UnsafeRawPointer?) {
    guard let rawPtr = rawPtr else { return }

    let window = Unmanaged<NSWindow>.fromOpaque(rawPtr).takeUnretainedValue()

    DispatchQueue.main.async {
        if window.windowNumber <= 0 {
            return
        }

        let popUpMenuLevel = CGWindowLevelForKey(.popUpMenuWindow)
        window.level = NSWindow.Level(rawValue: Int(popUpMenuLevel))
        window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
    }
}

@_cdecl("configureFloatingGuideWindow")
public func configureFloatingGuideWindow(_ rawPtr: UnsafeRawPointer?) {
    guard let rawPtr = rawPtr else { return }

    let window = Unmanaged<NSWindow>.fromOpaque(rawPtr).takeUnretainedValue()

    DispatchQueue.main.async {
        if window.windowNumber <= 0 {
            return
        }

        // Float above normal System Settings windows while remaining below Touch ID / password
        // authorization sheets, and never hide when System Settings becomes the active app.
        window.level = .floating
        window.hidesOnDeactivate = false
        window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        window.isOpaque = false
        window.backgroundColor = .clear
        window.hasShadow = true
        window.orderFrontRegardless()
    }
}

#if arch(arm64)
@available(macOS 26.0, *)
private func makeLiquidGlass(frame: NSRect) -> NSView {
    let glassView = NSGlassEffectView(frame: frame)
    glassView.autoresizingMask = [.width, .height]
    return glassView
}
#endif

private func makeFallbackShelfMaterial(frame: NSRect) -> NSView {
    let blurView = NSVisualEffectView(frame: frame)
    blurView.autoresizingMask = [.width, .height]
    blurView.blendingMode = .behindWindow
    blurView.material = .popover
    blurView.state = .active
    return blurView
}

private func makeOpaqueShelfMaterial(frame: NSRect, isDark: Bool) -> NSView {
    let solidView = NSView(frame: frame)
    solidView.autoresizingMask = [.width, .height]
    solidView.wantsLayer = true
    solidView.layer?.backgroundColor = (
        isDark
            ? NSColor(srgbRed: 0.105, green: 0.11, blue: 0.125, alpha: 1.0)
            : NSColor(srgbRed: 0.965, green: 0.97, blue: 0.98, alpha: 1.0)
    ).cgColor
    return solidView
}

private func applyShelfTopShape(_ view: NSView) {
    view.wantsLayer = true
    view.layer?.cornerRadius = 22.0
    view.layer?.cornerCurve = .continuous
    // The shelf is flush with the display bottom: only the two exposed top corners are rounded.
    view.layer?.maskedCorners = [.layerMinXMaxYCorner, .layerMaxXMaxYCorner]
    view.layer?.masksToBounds = true
}

@_cdecl("applyNativeShelfMaterial")
public func applyNativeShelfMaterial(_ rawPtr: UnsafeRawPointer?, _ isDarkValue: Int32) {
    guard let rawPtr = rawPtr else { return }
    let window = Unmanaged<NSWindow>.fromOpaque(rawPtr).takeUnretainedValue()

    DispatchQueue.main.async {
        if window.windowNumber <= 0 {
            return
        }

        let isDark = isDarkValue != 0
        window.appearance = NSAppearance(named: isDark ? .darkAqua : .aqua)

        window.isOpaque = false
        window.backgroundColor = .clear
        window.hasShadow = true
        window.titleVisibility = .hidden
        window.titlebarAppearsTransparent = true
        window.styleMask.insert(.fullSizeContentView)
        window.setAccessibilityIdentifier("nemessix.shelf.window")
        window.setAccessibilityLabel("NemessixPaste clipboard history")

        guard let contentView = window.contentView,
              let containerView = contentView.superview
        else {
            return
        }

        contentView.wantsLayer = true
        contentView.layer?.backgroundColor = NSColor.clear.cgColor
        contentView.setAccessibilityIdentifier("nemessix.shelf.surface")
        applyShelfTopShape(contentView)

        let materialIdentifier = NSUserInterfaceItemIdentifier("NemessixPasteShelfMaterial")
        containerView.subviews
            .filter { $0.identifier == materialIdentifier }
            .forEach { $0.removeFromSuperview() }

        let materialView: NSView
        if NSWorkspace.shared.accessibilityDisplayShouldReduceTransparency {
            // Reduced Transparency is an opaque semantic equivalent, never translucent text or a
            // second Compose blur layer.
            materialView = makeOpaqueShelfMaterial(frame: containerView.bounds, isDark: isDark)
        } else {
            #if arch(arm64)
            if #available(macOS 26.0, *) {
                materialView = makeLiquidGlass(frame: containerView.bounds)
            } else {
                materialView = makeFallbackShelfMaterial(frame: containerView.bounds)
            }
            #else
            materialView = makeFallbackShelfMaterial(frame: containerView.bounds)
            #endif
        }

        materialView.identifier = materialIdentifier
        materialView.setAccessibilityElement(false)
        applyShelfTopShape(materialView)
        containerView.addSubview(materialView, positioned: .below, relativeTo: contentView)
    }
}

@_cdecl("getCurrentActiveAppInfo")
public func getCurrentActiveAppInfo() -> UnsafePointer<CChar>? {
    if let currentApp = NSWorkspace.shared.frontmostApplication {
        let bundleIdentifier = stableBundleIdentifier(for: currentApp)
        let localizedName = currentApp.localizedName ?? bundleIdentifier
        return UnsafePointer<CChar>(strdup("\(bundleIdentifier)\n\(localizedName)"))
    }
    return nil
}

@_cdecl("getRunningApplications")
public func getRunningApplications() -> UnsafePointer<CChar>? {
    let apps = NSWorkspace.shared.runningApplications
    var result = [String]()
    for app in apps {
        guard app.activationPolicy == .regular else { continue }
        let bundleId = stableBundleIdentifier(for: app)
        let name = app.localizedName ?? bundleId
        result.append("\(bundleId)\n\(name)")
    }
    if result.isEmpty { return nil }
    return UnsafePointer<CChar>(strdup(result.joined(separator: "\n\n")))
}

// Switches the activation policy only; returns whether it changed. Callers decide
// whether to re-activate (switching to .accessory deactivates an active app).
private func applyActivationPolicy(showDockIcon: Bool) -> Bool {
    let app = NSApplication.shared
    let targetPolicy: NSApplication.ActivationPolicy = showDockIcon ? .regular : .accessory
    if app.activationPolicy() != targetPolicy {
        app.setActivationPolicy(targetPolicy)
        return true
    }
    return false
}

// Keep these flags aligned with MacWindowFocusStatus on the JVM side. Returning
// the observed AppKit state (instead of merely queueing work) lets the caller
// distinguish "ordered but not focused" from a confirmed activation.
private let windowFocusVisible: Int32 = 1
private let windowFocusKey: Int32 = 1 << 1
private let windowFocusAppActive: Int32 = 1 << 2
private let windowFocusCancelled: Int32 = 1 << 3

// Process-wide monotonic generation state. The lock protects only these two integers; it is never
// held while AppKit runs. A retired generation is a tombstone and can never be activated again.
private final class WindowFocusGenerationGate: @unchecked Sendable {
    private let lock = NSLock()
    private var highWatermark: Int64 = 0
    private var activeGeneration: Int64 = 0

    func activate(_ generation: Int64) -> Int32 {
        guard generation > 0 else { return 0 }
        lock.lock()
        defer { lock.unlock() }

        if generation < highWatermark {
            return 0
        }
        if generation == highWatermark {
            return activeGeneration == generation ? 1 : 0
        }

        highWatermark = generation
        activeGeneration = generation
        return 1
    }

    // Returns true when this generation is the current high-watermark (including a previously
    // retired tombstone). A future cancel advances the watermark so a late activate cannot revive it.
    func retire(_ generation: Int64) -> Bool {
        guard generation > 0 else { return false }
        lock.lock()
        defer { lock.unlock() }

        if generation < highWatermark {
            return false
        }
        if generation > highWatermark {
            highWatermark = generation
        }
        activeGeneration = 0
        return true
    }

    func isActive(_ generation: Int64) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return generation > 0 && activeGeneration == generation
    }

    // Explicit restore/paste is allowed after the generation has been retired, but only while no
    // newer recall has advanced the process-wide watermark.
    func isLatest(_ generation: Int64) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return generation > 0 && highWatermark == generation
    }

}

private let windowFocusGenerationGate = WindowFocusGenerationGate()

// A separate generation lease for the one AppKit-main ordering turn established when a recall is
// committed. Window-gained-focus may finish the regular focus request early, but it must not cancel
// this lease: an older restore that already crossed its generation check can still be inside
// NSRunningApplication.activate. The queued B turn runs after that restore and makes B final.
private final class WindowFocusOrderingGate: @unchecked Sendable {
    private let lock = NSLock()
    private var highWatermark: Int64 = 0
    private var activeGeneration: Int64 = 0
    private var completedGeneration: Int64 = 0

    func activate(_ generation: Int64) -> Bool {
        guard generation > 0 else { return false }
        lock.lock()
        defer { lock.unlock() }
        if generation < highWatermark { return false }
        if generation == highWatermark { return activeGeneration == generation }
        highWatermark = generation
        activeGeneration = generation
        return true
    }

    func isActive(_ generation: Int64) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        return generation > 0 && activeGeneration == generation
    }

    func complete(_ generation: Int64) {
        lock.lock()
        defer { lock.unlock() }
        if activeGeneration == generation {
            activeGeneration = 0
            completedGeneration = max(completedGeneration, generation)
        }
    }

    func latestCompletion() -> Int64 {
        lock.lock()
        defer { lock.unlock() }
        return completedGeneration
    }

    func retire(_ generation: Int64) {
        guard generation > 0 else { return }
        lock.lock()
        defer { lock.unlock() }
        if generation < highWatermark { return }
        if generation > highWatermark { highWatermark = generation }
        activeGeneration = 0
    }
}

private let windowFocusOrderingGate = WindowFocusOrderingGate()

private func currentWindowFocusStatus(_ window: NSWindow) -> Int32 {
    var status: Int32 = 0
    if window.isVisible {
        status |= windowFocusVisible
    }
    if window.isKeyWindow {
        status |= windowFocusKey
    }
    if NSApplication.shared.isActive {
        status |= windowFocusAppActive
    }
    return status
}

private func showAndFocusWindow(_ window: NSWindow, showDockIcon: Bool) -> Int32 {
    guard window.windowNumber > 0 else { return 0 }

    let app = NSApplication.shared
    _ = applyActivationPolicy(showDockIcon: showDockIcon)
    app.activate(ignoringOtherApps: true)

    if window.isMiniaturized {
        window.deminiaturize(nil)
    }
    window.makeKeyAndOrderFront(nil)
    window.orderFrontRegardless()
    window.makeKey()

    return currentWindowFocusStatus(window)
}

private final class BoundedMainQueueCompletion: @unchecked Sendable {
    private let lock = NSLock()
    private let semaphore = DispatchSemaphore(value: 0)
    // 0 waiting, 1 running, 2 complete, 3 timed out before start.
    private var state: Int32 = 0
    private var result: Int32 = 0

    func runIfWaiting(_ operation: () -> Int32) {
        lock.lock()
        guard state == 0 else {
            lock.unlock()
            return
        }
        state = 1
        lock.unlock()

        let value = operation()
        lock.lock()
        result = value
        state = 2
        lock.unlock()
        semaphore.signal()
    }

    func wait(timeoutMillis: Int32) -> Int32 {
        let boundedMillis = max(1, min(Int(timeoutMillis), 250))
        if semaphore.wait(timeout: .now() + .milliseconds(boundedMillis)) == .success {
            lock.lock()
            defer { lock.unlock() }
            return result
        }
        lock.lock()
        if state == 0 { state = 3 }
        lock.unlock()
        return 0
    }
}

private func runOnMainThreadBounded(
    timeoutMillis: Int32,
    operation: @escaping () -> Int32
) -> Int32 {
    if Thread.isMainThread { return operation() }
    let completion = BoundedMainQueueCompletion()
    DispatchQueue.main.async { completion.runIfWaiting(operation) }
    return completion.wait(timeoutMillis: timeoutMillis)
}

// One AppKit turn keeps the still-visible editor from becoming key when the shelf leaves.
// The caller waits on IO only. If AppKit stalls, keep the guarded turn ahead of AWT's hide
// and target activation, but release the caller after the same bounded wait as focus ordering.
@_cdecl("orderOutSearchWindows")
public func orderOutSearchWindows(
    _ generation: Int64,
    bubbleWindowTitle: UnsafePointer<CChar>,
    searchWindowTitle: UnsafePointer<CChar>,
    timeoutMillis: Int32
) -> Int32 {
    guard windowFocusGenerationGate.isLatest(generation) else { return 0 }
    let bubbleTitle = String(cString: bubbleWindowTitle)
    let searchTitle = String(cString: searchWindowTitle)
    func orderOut() {
        guard windowFocusGenerationGate.isLatest(generation) else { return }
        let windows = NSApplication.shared.windows
        windows.first(where: { $0.title == bubbleTitle })?.orderOut(nil)
        windows.first(where: { $0.title == searchTitle })?.orderOut(nil)
    }
    if Thread.isMainThread {
        orderOut()
        return 1
    }
    let done = DispatchSemaphore(value: 0)
    DispatchQueue.main.async {
        orderOut()
        done.signal()
    }
    let deadline = DispatchTime.now() + .milliseconds(max(1, min(Int(timeoutMillis), 250)))
    return done.wait(timeout: deadline) == .success ? 1 : 0
}

@_cdecl("activateWindowFocusGeneration")
public func activateWindowFocusGeneration(_ generation: Int64) -> Int32 {
    windowFocusGenerationGate.activate(generation)
}

@_cdecl("retireWindowFocusGeneration")
public func retireWindowFocusGeneration(_ generation: Int64) -> Int32 {
    windowFocusOrderingGate.retire(generation)
    return windowFocusGenerationGate.retire(generation) ? 1 : 0
}

@_cdecl("completeWindowFocusGeneration")
public func completeWindowFocusGeneration(_ generation: Int64) -> Int32 {
    windowFocusGenerationGate.retire(generation) ? 1 : 0
}

@_cdecl("enqueueSearchWindowFocusOrdering")
public func enqueueSearchWindowFocusOrdering(
    _ generation: Int64,
    windowTitle: UnsafePointer<CChar>,
    showDockIcon: Int32
) -> Int32 {
    guard windowFocusGenerationGate.isActive(generation),
          windowFocusOrderingGate.activate(generation)
    else { return 0 }

    let title = String(cString: windowTitle)
    capturedFocusTransitionQueue.async {
        guard windowFocusOrderingGate.isActive(generation),
              windowFocusGenerationGate.isLatest(generation)
        else {
            windowFocusOrderingGate.complete(generation)
            return
        }
        DispatchQueue.main.async {
            defer { windowFocusOrderingGate.complete(generation) }
            guard windowFocusOrderingGate.isActive(generation),
                  windowFocusGenerationGate.isLatest(generation)
            else { return }

            // B first passes the serial AX transition queue, then enters AppKit main. Any A that
            // had begun an AX focus mutation finishes before this turn; an A queued later sees B's
            // generation watermark and fails closed. The coordinator still owns readiness retries.
            guard let window = NSApplication.shared.windows.first(where: { $0.title == title }),
                  window.windowNumber > 0
            else { return }
            _ = showAndFocusWindow(window, showDockIcon: showDockIcon != 0)
        }
    }
    return 1
}

@_cdecl("isWindowFocusOrderingGenerationActive")
public func isWindowFocusOrderingGenerationActive(_ generation: Int64) -> Int32 {
    windowFocusOrderingGate.isActive(generation) ? 1 : 0
}

@_cdecl("getLastCompletedWindowFocusOrderingGeneration")
public func getLastCompletedWindowFocusOrderingGeneration() -> Int64 {
    windowFocusOrderingGate.latestCompletion()
}

@_cdecl("drainWindowFocusMainQueue")
public func drainWindowFocusMainQueue(_ timeoutMillis: Int32) -> Int32 {
    // This ABI is IO-only and has one shared hard deadline. Two queue round-trips cover the known
    // transition -> AppKit -> transition chains without ever using unbounded DispatchQueue.sync.
    guard !Thread.isMainThread, timeoutMillis > 0 else { return 0 }
    let deadline = DispatchTime.now() + .milliseconds(Int(timeoutMillis))

    func awaitTurn(on queue: DispatchQueue) -> Bool {
        let semaphore = DispatchSemaphore(value: 0)
        queue.async { semaphore.signal() }
        return semaphore.wait(timeout: deadline) == .success
    }

    guard awaitTurn(on: capturedFocusTransitionQueue),
          awaitTurn(on: DispatchQueue.main),
          awaitTurn(on: capturedFocusTransitionQueue),
          awaitTurn(on: DispatchQueue.main)
    else { return 0 }
    return 1
}

@_cdecl("isWindowFocusGenerationLatest")
public func isWindowFocusGenerationLatest(_ generation: Int64) -> Int32 {
    windowFocusGenerationGate.isLatest(generation) ? 1 : 0
}

@_cdecl("bringWindowToFront")
public func bringWindowToFront(
    _ rawPtr: UnsafeRawPointer?,
    showDockIcon: Int32,
    generation: Int64,
    timeoutMillis: Int32
) -> Int32 {
    guard windowFocusGenerationGate.isActive(generation) else {
        return windowFocusCancelled
    }
    guard let rawPtr = rawPtr else { return 0 }
    // Retain an immutable native snapshot for the bounded async hop. The Compose owner stays on the
    // JVM target too, while windowNumber is revalidated on AppKit main to close the dispose race.
    let window = Unmanaged<NSWindow>.fromOpaque(rawPtr).takeUnretainedValue()
    return runOnMainThreadBounded(timeoutMillis: timeoutMillis) {
        guard windowFocusGenerationGate.isActive(generation) else {
            return windowFocusCancelled
        }
        guard window.windowNumber > 0 else { return 0 }
        let popUpMenuLevel = CGWindowLevelForKey(.popUpMenuWindow)
        window.level = NSWindow.Level(rawValue: Int(popUpMenuLevel))
        window.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary]
        return showAndFocusWindow(window, showDockIcon: showDockIcon != 0)
    }
}

@_cdecl("bringToFront")
public func bringToFront(windowTitle: UnsafePointer<CChar>, showDockIcon: Int32) {
    let title = String(cString: windowTitle)
    DispatchQueue.main.async {
        let app = NSApplication.shared
        let windows = app.windows
        for window in windows {
            if window.title == title {
                _ = showAndFocusWindow(window, showDockIcon: showDockIcon != 0)
                break
            }
        }
    }
}

@_cdecl("setDockIconVisibility")
public func setDockIconVisibility(
    showDockIcon: Int32,
    preserveActivation: Int32,
    mainWindowTitle: UnsafePointer<CChar>
) {
    let title = String(cString: mainWindowTitle)
    DispatchQueue.main.async {
        // Hiding MainWindow can race AWT's asynchronous orderOut. Order it out on AppKit's
        // serialized queue before demoting to .accessory so the policy change cannot leave a
        // visible settings window without a Dock icon.
        if showDockIcon == 0 && preserveActivation == 0 {
            NSApplication.shared.windows
                .first(where: { $0.title == title })?
                .orderOut(nil)
        }

        // A config toggle while MainWindow remains visible may cause the policy switch itself to
        // deactivate an active app. Re-activate only for that preserving path. A close/paste
        // demotion must never steal focus from SearchWindow, BubbleWindow, or the paste target.
        let wasActive = NSApp.isActive
        if applyActivationPolicy(showDockIcon: showDockIcon != 0) &&
            preserveActivation != 0 &&
            wasActive {
            NSApplication.shared.activate(ignoringOtherApps: true)
        }
    }
}

@_cdecl("simulatePasteCommand")
public func simulatePasteCommand(keyCodesPointer: UnsafePointer<Int32>, count: Int) {
    let checkOptionPrompt = kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String
    let axOptions = [checkOptionPrompt: false] as CFDictionary
    guard AXIsProcessTrustedWithOptions(axOptions) else {
        NSLog(
            "NemessixPaste simulatePasteCommand aborted: Accessibility permission missing (AXIsProcessTrusted=false)"
        )
        return
    }
    guard let events = makePasteCommandEvents(keyCodesPointer: keyCodesPointer, count: count) else {
        return
    }
    for event in events {
        event.post(tap: .cghidEventTap)
    }
}

/** Builds the complete balanced key sequence before any event is emitted. */
private func makePasteCommandEvents(
    keyCodesPointer: UnsafePointer<Int32>,
    count: Int
) -> [CGEvent]? {
    guard count > 0 else { return nil }
    // Use .privateState so lingering physical modifiers (e.g., Shift from the recall shortcut or
    // mouse-button state from a double-click) never contaminate the synthetic Cmd+V flags.
    let source = CGEventSource(stateID: .privateState)
    let keyCodes = Array(UnsafeBufferPointer(start: keyCodesPointer, count: count))
    guard keyCodes.allSatisfy({ $0 >= 0 && $0 <= Int32(UInt16.max) }) else { return nil }
    var flags = CGEventFlags()
    for keyCode in keyCodes {
        switch keyCode {
        case 55:  // Command key
            flags.insert(.maskCommand)
        case 56:  // Shift key
            flags.insert(.maskShift)
        case 58:  // Option key
            flags.insert(.maskAlternate)
        case 59:  // Control key
            flags.insert(.maskControl)
        default:
            break
        }
    }

    var events: [CGEvent] = []
    events.reserveCapacity(keyCodes.count * 2)
    for keyCode in keyCodes {
        guard let keyDown = CGEvent(
            keyboardEventSource: source,
            virtualKey: CGKeyCode(UInt16(keyCode)),
            keyDown: true
        ) else { return nil }
        keyDown.flags = flags
        events.append(keyDown)
    }
    for keyCode in keyCodes.reversed() {
        guard let keyUp = CGEvent(
            keyboardEventSource: source,
            virtualKey: CGKeyCode(UInt16(keyCode)),
            keyDown: false
        ) else { return nil }
        keyUp.flags = []
        events.append(keyUp)
    }
    return events
}

/**
 * Posts balanced Cmd+V events via the HID event tap after verifying frontmost process/window
 * identity. CGEvent.postToPid bypasses WindowServer HID translation and modifier state, causing
 * Electron/Chromium, Qt/WeChat, and custom Cocoa inputs to silently drop synthetic paste chords.
 * Runs off AppKit main so the 8 ms hold between key-downs and key-ups never stalls UI dispatch.
 *
 * Accessibility (`AXIsProcessTrusted`) is re-checked immediately before delivery. A revoked grant
 * makes WindowServer drop every posted keystroke without any error, so reporting success here
 * would surface `status=events_posted` while nothing was pasted. Returning `false` maps to
 * `searchPasteFailed`, letting the JVM restore focus and prompt the user instead.
 */
private func postPasteCommand(_ events: [CGEvent], targetPID: pid_t) -> Bool {
    guard targetPID > 0, !events.isEmpty else { return false }
    let checkOptionPrompt = kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String
    let axOptions = [checkOptionPrompt: false] as CFDictionary
    guard AXIsProcessTrustedWithOptions(axOptions) else {
        NSLog(
            "NemessixPaste paste aborted: Accessibility permission missing (AXIsProcessTrusted=false) targetPid=%d",
            targetPID
        )
        return false
    }
    let half = events.count / 2
    for index in 0..<half {
        events[index].post(tap: .cghidEventTap)
    }
    if !Thread.isMainThread {
        usleep(8_000)
    }
    for index in half..<events.count {
        events[index].post(tap: .cghidEventTap)
    }
    return true
}

@_cdecl("simulatePasteCommandForGeneration")
public func simulatePasteCommandForGeneration(
    targetToken: Int64,
    keyCodesPointer: UnsafePointer<Int32>,
    count: Int,
    generation: Int64,
    request: Int64,
    timeoutMillis: Int32
) -> Int32 {
    guard !Thread.isMainThread, count > 0 else { return searchPasteCancelled }
    let keyCodes = Array(UnsafeBufferPointer(start: keyCodesPointer, count: count))
    let completion = SearchPasteCompletion()
    guard let target = capturedSearchFocusRegistry.target(
        token: targetToken,
        generation: generation
    ) else { return searchPasteCancelled }
    guard searchPasteRequestGate.begin(
        request: request,
        generation: generation,
        completion: completion
    ) else {
        return searchPasteCancelled
    }
    DispatchQueue.main.async {
        let frontmostPID = NSWorkspace.shared.frontmostApplication?.processIdentifier ?? 0
        capturedFocusTransitionQueue.async {
            guard completion.isWaiting(),
                  searchPasteRequestGate.isActive(request: request, generation: generation),
                  capturedTargetIsCurrent(target, generation: generation),
                  frontmostPID == target.processIdentifier,
                  capturedPasteTargetWindowMatches(
                      target,
                      canContinue: {
                          completion.isWaiting() &&
                              searchPasteRequestGate.isActive(
                                  request: request,
                                  generation: generation
                              ) &&
                              capturedTargetIsCurrent(target, generation: generation)
                      }
                  )
            else {
                _ = completion.completeWaiting(searchPasteCancelled)
                return
            }
            keyCodes.withUnsafeBufferPointer { buffer in
                guard let baseAddress = buffer.baseAddress else {
                    _ = completion.completeWaiting(searchPasteFailed)
                    return
                }
                guard let events = makePasteCommandEvents(
                    keyCodesPointer: baseAddress,
                    count: buffer.count
                ) else {
                    _ = completion.completeWaiting(searchPasteFailed)
                    return
                }
                guard searchPasteRequestGate.claimInjection(
                    request: request,
                    generation: generation
                ) else {
                    _ = completion.completeWaiting(searchPasteCancelled)
                    return
                }
                let pasted = postPasteCommand(events, targetPID: target.processIdentifier)
                completion.completeInjection(pasted ? searchPasteSucceeded : searchPasteFailed)
            }
        }
    }
    let pasted = completion.wait(timeoutMillis: timeoutMillis)
    searchPasteRequestGate.finish(request: request)
    return pasted
}

/// Android Emulator windows interpret the host paste chord as Ctrl+V, not macOS Cmd+V. Keep this
/// fixed and independent of the user's macOS paste shortcut so the fallback cannot accidentally
/// inject a Command event into QEMU.
@_cdecl("simulateControlVPasteForGeneration")
public func simulateControlVPasteForGeneration(
    targetToken: Int64,
    generation: Int64,
    request: Int64,
    timeoutMillis: Int32
) -> Int32 {
    let keyCodes: [Int32] = [59, 9] // Control, V
    return keyCodes.withUnsafeBufferPointer { buffer in
        guard let baseAddress = buffer.baseAddress else { return searchPasteFailed }
        return simulatePasteCommandForGeneration(
            targetToken: targetToken,
            keyCodesPointer: baseAddress,
            count: buffer.count,
            generation: generation,
            request: request,
            timeoutMillis: timeoutMillis,
        )
    }
}

@_cdecl("checkAccessibilityPermissions")
public func checkAccessibilityPermissions() -> Bool {
    let checkOptionPrompt = kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String
    let options = [checkOptionPrompt: false] as CFDictionary
    let accessEnabled = AXIsProcessTrustedWithOptions(options)

    return accessEnabled
}

@_cdecl("requestAccessibilityPermissions")
public func requestAccessibilityPermissions() -> Bool {
    let checkOptionPrompt = kAXTrustedCheckOptionPrompt.takeUnretainedValue() as String
    let options = [checkOptionPrompt: true] as CFDictionary
    return AXIsProcessTrustedWithOptions(options)
}

@_cdecl("checkInputMonitoringPermissions")
public func checkInputMonitoringPermissions() -> Bool {
    return CGPreflightListenEventAccess()
}

@_cdecl("requestInputMonitoringPermissions")
public func requestInputMonitoringPermissions() -> Bool {
    return CGRequestListenEventAccess()
}

@_cdecl("revealAppBundleInFinder")
public func revealAppBundleInFinder() -> Bool {
    let bundleURL = Bundle.main.bundleURL
    let targetURL: URL
    if bundleURL.pathExtension.lowercased() == "app" && FileManager.default.fileExists(atPath: bundleURL.path) {
        targetURL = bundleURL
    } else {
        let installedURL = URL(fileURLWithPath: "/Applications/NemessixPaste.app")
        guard FileManager.default.fileExists(atPath: installedURL.path) else {
            return false
        }
        targetURL = installedURL
    }
    DispatchQueue.main.async {
        NSWorkspace.shared.activateFileViewerSelecting([targetURL])
    }
    return true
}

@_cdecl("getSystemSettingsWindowBounds")
public func getSystemSettingsWindowBounds() -> UnsafePointer<CChar>? {
    let settingsApps = NSRunningApplication.runningApplications(
        withBundleIdentifier: "com.apple.systempreferences"
    )
    let settingsPids = Set(settingsApps.map(\.processIdentifier))
    guard !settingsPids.isEmpty else { return nil }

    guard let windowInfoList = CGWindowListCopyWindowInfo(
        [.optionOnScreenOnly, .excludeDesktopElements],
        kCGNullWindowID
    ) as? [[String: Any]] else {
        return nil
    }

    var bestBounds: CGRect?
    var bestArea: CGFloat = 0

    for info in windowInfoList {
        guard let pid = info[kCGWindowOwnerPID as String] as? Int32,
              settingsPids.contains(pid),
              let layer = info[kCGWindowLayer as String] as? Int,
              layer == 0,
              let boundsDict = info[kCGWindowBounds as String] as? NSDictionary
        else {
            continue
        }

        var rect = CGRect.zero
        guard CGRectMakeWithDictionaryRepresentation(boundsDict, &rect),
              rect.width >= 400,
              rect.height >= 300
        else {
            continue
        }

        let area = rect.width * rect.height
        if area > bestArea {
            bestArea = area
            bestBounds = rect
        }
    }

    guard let rect = bestBounds else { return nil }
    let encoded = "\(Int(rect.origin.x.rounded())),\(Int(rect.origin.y.rounded())),\(Int(rect.size.width.rounded())),\(Int(rect.size.height.rounded()))"
    return UnsafePointer<CChar>(strdup(encoded))
}

@_cdecl("saveIconByExt")
public func saveIconByExt(ext: UnsafePointer<CChar>, path: UnsafePointer<CChar>) {
    let extString = String(cString: ext)
    let filePath = String(cString: path)

    let icon = NSWorkspace.shared.icon(forFileType: extString)
    if let tiffData = icon.tiffRepresentation {
        let bitmapImage = NSBitmapImageRep(data: tiffData)
        if let data = bitmapImage?.representation(using: .png, properties: [:]) {
            do {
                try data.write(to: URL(fileURLWithPath: filePath))
            } catch {
                print("Failed to write icon data to file: \(error)")
            }
        }
    }
}

@_cdecl("createThumbnail")
public func createThumbnail(
    originalImagePath: UnsafePointer<CChar>,
    thumbnailImagePath: UnsafePointer<CChar>,
    metadataPath: UnsafePointer<CChar>
) -> Bool {
    let originalImagePathString = String(cString: originalImagePath)
    let thumbnailImagePathString = String(cString: thumbnailImagePath)
    let metadataPathString = String(cString: metadataPath)

    guard let imageSource = CGImageSourceCreateWithURL(URL(fileURLWithPath: originalImagePathString) as CFURL, nil),
          let originalImage = CGImageSourceCreateImageAtIndex(imageSource, 0, nil) else {
        return false
    }

    let originalWidth = originalImage.width
    let originalHeight = originalImage.height

    // Check if the file size can be obtained, return false if it can't
    guard let fileSize = try? FileManager.default.attributesOfItem(atPath: originalImagePathString)[.size] as? Int64 else {
        return false
    }

    let thumbnailWidth: Int
    let thumbnailHeight: Int

    if originalWidth <= originalHeight {
        thumbnailWidth = 200
        thumbnailHeight = 200 * originalHeight / originalWidth
    } else {
        thumbnailWidth = 200 * originalWidth / originalHeight
        thumbnailHeight = 200
    }

    let thumbnailRect = CGRect(x: 0, y: 0, width: thumbnailWidth, height: thumbnailHeight)

    guard let colorSpace = originalImage.colorSpace,
          let context = CGContext(data: nil,
                                  width: thumbnailWidth,
                                  height: thumbnailHeight,
                                  bitsPerComponent: 8,
                                  bytesPerRow: 0,
                                  space: colorSpace,
                                  bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue) else {
        return false
    }

    context.interpolationQuality = .high
    context.draw(originalImage, in: thumbnailRect)

    guard let thumbnailImage = context.makeImage() else {
        return false
    }

    let thumbnailUrl = URL(fileURLWithPath: thumbnailImagePathString)
    guard let destination = CGImageDestinationCreateWithURL(thumbnailUrl as CFURL, kUTTypePNG, 1, nil) else {
        return false
    }

    CGImageDestinationAddImage(destination, thumbnailImage, nil)

    guard CGImageDestinationFinalize(destination) else {
        return false
    }

    // Save metadata
    let metadata = """
    size=\(fileSize)
    dimensions=\(originalWidth) x \(originalHeight)
    """

    do {
        try metadata.write(toFile: metadataPathString, atomically: true, encoding: .utf8)
    } catch {
        return false
    }

    return true
}

@_cdecl("createVideoThumbnail")
public func createVideoThumbnail(
    videoPath: UnsafePointer<CChar>,
    thumbnailPath: UnsafePointer<CChar>
) -> Bool {
    let videoUrl = URL(fileURLWithPath: String(cString: videoPath))
    let thumbnailUrl = URL(fileURLWithPath: String(cString: thumbnailPath))
    // Write into a sibling temp file and atomically rename on success so concurrent
    // readers never observe a partial PNG, and a callback that completes after our
    // 10s timeout cannot leave an orphaned thumbnail at the final path.
    let tempUrl = thumbnailUrl.deletingLastPathComponent()
        .appendingPathComponent(".\(UUID().uuidString).tmp")

    let request = QLThumbnailGenerator.Request(
        fileAt: videoUrl,
        size: CGSize(width: 200, height: 200),
        scale: 1.0,
        representationTypes: .thumbnail
    )

    let semaphore = DispatchSemaphore(value: 0)
    var success = false

    QLThumbnailGenerator.shared.generateBestRepresentation(for: request) { thumbnail, _ in
        defer { semaphore.signal() }
        guard let thumbnail = thumbnail, thumbnail.type == .thumbnail else { return }
        guard let destination = CGImageDestinationCreateWithURL(
            tempUrl as CFURL,
            "public.png" as CFString,
            1,
            nil
        ) else { return }
        CGImageDestinationAddImage(destination, thumbnail.cgImage, nil)
        success = CGImageDestinationFinalize(destination)
    }

    if semaphore.wait(timeout: .now() + .seconds(10)) == .timedOut {
        // Callback may still be writing tempUrl; clean it up after a generous grace period.
        DispatchQueue.global().asyncAfter(deadline: .now() + .seconds(20)) {
            try? FileManager.default.removeItem(at: tempUrl)
        }
        return false
    }

    guard success else {
        try? FileManager.default.removeItem(at: tempUrl)
        return false
    }

    do {
        if FileManager.default.fileExists(atPath: thumbnailUrl.path) {
            _ = try FileManager.default.replaceItemAt(thumbnailUrl, withItemAt: tempUrl)
        } else {
            try FileManager.default.moveItem(at: tempUrl, to: thumbnailUrl)
        }
        return true
    } catch {
        try? FileManager.default.removeItem(at: tempUrl)
        return false
    }
}

// MARK: - Native macOS status item

private var trayStatusItem: NSStatusItem?
private var trayMenu: NSMenu?
private var trayMenuCallback: (@convention(c) (Int32) -> Void)?
private var trayLeftClickCallback: (@convention(c) () -> Void)?
private var trayMenuHandlers: [TrayMenuActionHandler] = []
private var trayMenuItems: [Int32: NSMenuItem] = [:]

private final class TrayMenuActionHandler: NSObject {
    let itemId: Int32

    init(itemId: Int32) {
        self.itemId = itemId
    }

    @objc func menuItemClicked(_ sender: NSMenuItem) {
        trayMenuCallback?(itemId)
    }
}

private final class TrayStatusItemHandler: NSObject {
    @objc func statusItemClicked(_ sender: Any?) {
        let event = NSApp.currentEvent
        let shouldOpenMenu =
            event?.type == .rightMouseUp ||
            event?.modifierFlags.contains(.control) == true

        if shouldOpenMenu,
           let statusItem = trayStatusItem,
           let button = statusItem.button,
           let menu = trayMenu {
            // Assign the menu only for this click. A permanent menu would make
            // AppKit consume left clicks before the primary action can run.
            statusItem.menu = menu
            button.performClick(nil)
            statusItem.menu = nil
        } else {
            trayLeftClickCallback?()
        }
    }
}

private var trayStatusItemHandler: TrayStatusItemHandler?

@_cdecl("trayInit")
public func trayInit(
    iconData: UnsafePointer<UInt8>,
    iconDataLength: Int32,
    tooltip: UnsafePointer<CChar>,
    statusItemIdentifier: UnsafePointer<CChar>,
    leftClickCallback: @escaping @convention(c) () -> Void
) -> Int32 {
    return autoreleasepool {
        if !Thread.isMainThread {
            var result: Int32 = 0
            DispatchQueue.main.sync {
                result = trayInit(
                    iconData: iconData,
                    iconDataLength: iconDataLength,
                    tooltip: tooltip,
                    statusItemIdentifier: statusItemIdentifier,
                    leftClickCallback: leftClickCallback
                )
            }
            return result
        }

        if let existingStatusItem = trayStatusItem {
            NSStatusBar.system.removeStatusItem(existingStatusItem)
        }

        let tooltipString = String(cString: tooltip)
        let identifierString = String(cString: statusItemIdentifier)
        let statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.squareLength)

        trayStatusItem = statusItem
        trayLeftClickCallback = leftClickCallback

        guard let button = statusItem.button else {
            NSStatusBar.system.removeStatusItem(statusItem)
            trayStatusItem = nil
            trayLeftClickCallback = nil
            return 0
        }

        let data = Data(bytes: iconData, count: Int(iconDataLength))
        guard let image = NSImage(data: data) else {
            NSStatusBar.system.removeStatusItem(statusItem)
            trayStatusItem = nil
            trayLeftClickCallback = nil
            return 0
        }

        image.size = NSSize(width: 20, height: 20)
        image.isTemplate = true
        image.accessibilityDescription = tooltipString
        button.image = image
        button.imagePosition = .imageOnly
        button.imageScaling = .scaleProportionallyDown
        button.toolTip = tooltipString

        // Bartender and VoiceOver must not have to infer identity from an
        // untitled, image-only button. Keep both AppKit and AX identifiers.
        button.identifier = NSUserInterfaceItemIdentifier(identifierString)
        button.setAccessibilityElement(true)
        button.setAccessibilityLabel(tooltipString)
        button.setAccessibilityIdentifier(identifierString)
        button.setAccessibilityHelp(tooltipString)

        trayMenu = NSMenu(title: tooltipString)
        trayMenuItems.removeAll()
        trayMenuHandlers.removeAll()

        let handler = TrayStatusItemHandler()
        trayStatusItemHandler = handler
        button.action = #selector(TrayStatusItemHandler.statusItemClicked(_:))
        button.target = handler
        button.sendAction(on: [.leftMouseUp, .rightMouseUp])

        return 1
    }
}

@_cdecl("traySetCallback")
public func traySetCallback(callback: @escaping @convention(c) (Int32) -> Void) {
    trayMenuCallback = callback
}

@_cdecl("trayAddMenuItem")
public func trayAddMenuItem(
    itemId: Int32,
    title: UnsafePointer<CChar>,
    enabled: Int32
) {
    autoreleasepool {
        if !Thread.isMainThread {
            DispatchQueue.main.sync {
                trayAddMenuItem(itemId: itemId, title: title, enabled: enabled)
            }
            return
        }

        let menuItem = NSMenuItem(
            title: String(cString: title),
            action: nil,
            keyEquivalent: ""
        )
        menuItem.isEnabled = enabled != 0

        let handler = TrayMenuActionHandler(itemId: itemId)
        trayMenuHandlers.append(handler)
        menuItem.target = handler
        menuItem.action = #selector(TrayMenuActionHandler.menuItemClicked(_:))

        trayMenuItems[itemId] = menuItem
        trayMenu?.addItem(menuItem)
    }
}

@_cdecl("trayAddSeparator")
public func trayAddSeparator() {
    autoreleasepool {
        if !Thread.isMainThread {
            DispatchQueue.main.sync {
                trayAddSeparator()
            }
            return
        }
        trayMenu?.addItem(NSMenuItem.separator())
    }
}

@_cdecl("trayUpdateMenuItem")
public func trayUpdateMenuItem(
    itemId: Int32,
    title: UnsafePointer<CChar>,
    enabled: Int32
) {
    autoreleasepool {
        if !Thread.isMainThread {
            DispatchQueue.main.sync {
                trayUpdateMenuItem(itemId: itemId, title: title, enabled: enabled)
            }
            return
        }

        guard let menuItem = trayMenuItems[itemId] else { return }
        menuItem.title = String(cString: title)
        menuItem.isEnabled = enabled != 0
    }
}

@_cdecl("trayCleanup")
public func trayCleanup() {
    autoreleasepool {
        if !Thread.isMainThread {
            DispatchQueue.main.sync {
                trayCleanup()
            }
            return
        }

        if let statusItem = trayStatusItem {
            NSStatusBar.system.removeStatusItem(statusItem)
        }
        trayStatusItem = nil
        trayStatusItemHandler = nil
        trayMenu = nil
        trayMenuItems.removeAll()
        trayMenuHandlers.removeAll()
        trayMenuCallback = nil
        trayLeftClickCallback = nil
    }
}

// MARK: - Network state monitor

private var networkPathMonitor: NWPathMonitor?
private var networkStateCallback: (@convention(c) () -> Void)?
private let networkMonitorQueue = DispatchQueue(label: "com.destroyedteam.nemessixpaste.networkStateMonitor")

@_cdecl("startNetworkStateMonitor")
public func startNetworkStateMonitor(callback: @escaping @convention(c) () -> Void) {
    // All access to the two globals is funnelled through networkMonitorQueue — the
    // same queue NWPathMonitor delivers updates on — so the callback read in the
    // update handler never races the writes from start/stop (called on JNA threads).
    networkMonitorQueue.async {
        // Replace any existing monitor so repeated start calls don't leak.
        networkPathMonitor?.cancel()
        networkStateCallback = callback

        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { _ in
            // NWPathMonitor fires an initial update on start (free cold-start signal)
            // and again on every interface up/down, IP change, or reachability change.
            networkStateCallback?()
        }
        monitor.start(queue: networkMonitorQueue)
        networkPathMonitor = monitor
    }
}

@_cdecl("stopNetworkStateMonitor")
public func stopNetworkStateMonitor() {
    networkMonitorQueue.async {
        networkPathMonitor?.cancel()
        networkPathMonitor = nil
        networkStateCallback = nil
    }
}

// MARK: - Native Apple Vision OCR (zero-bundle offline CJK + Latin OCR)

@_cdecl("recognizeTextInImage")
public func recognizeTextInImage(imagePath: UnsafePointer<CChar>) -> UnsafePointer<CChar>? {
    let pathStr = String(cString: imagePath)
    let url = URL(fileURLWithPath: pathStr)
    guard FileManager.default.fileExists(atPath: pathStr) else {
        return nil
    }
    let request = VNRecognizeTextRequest()
    request.recognitionLevel = .accurate
    request.usesLanguageCorrection = true
    if #available(macOS 13.0, *) {
        request.automaticallyDetectsLanguage = true
    }
    request.recognitionLanguages = ["zh-Hans", "zh-Hant", "en-US", "ja-JP", "ko-KR"]

    let handler = VNImageRequestHandler(url: url, options: [:])
    do {
        try handler.perform([request])
    } catch {
        return nil
    }
    guard let observations = request.results, !observations.isEmpty else {
        return UnsafePointer<CChar>(strdup(""))
    }
    let lines = observations.compactMap { $0.topCandidates(1).first?.string }
    let joined = lines.joined(separator: "\n")
    return UnsafePointer<CChar>(strdup(joined))
}

package com.destroyedteam.nemessixpaste.platform.macos

import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createFilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.parseNexusDroidOrigin
import com.destroyedteam.nemessixpaste.paste.sanitizeAvdName
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.utils.DesktopRtfUtils
import com.sun.jna.ptr.IntByReference
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.system.measureTimeMillis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@EnabledOnOs(OS.MAC)
class NexusDroidInteropTest {

    @Test
    fun `interop v1 delivers text image files and composite through a real unix socket`() {
        for ((kind, text, paths) in listOf(
            Triple("text", "中文 UTF-8", emptyList()),
            Triple("image", null, listOf("/tmp/one.png", "/tmp/two.webp")),
            Triple("files", null, listOf("/tmp/app.apk", "/tmp/report.pdf")),
            Triple("composite", "正文", listOf("/tmp/image.png", "/tmp/file.pdf")),
        )) {
            withMockSocket { socketPath, received ->
                val result =
                    NexusDroidInterop.deliverAt(
                        socketPath,
                        targetPid = 66531L,
                        payload = NexusDroidInteropPayload(kind, text, paths),
                    )
                assertEquals(NexusDroidInteropResult.DELIVERED, result)
                val request = received.get(2, TimeUnit.SECONDS)
                val json = Json.parseToJsonElement(request).jsonObject
                assertEquals("nexus.paste.interop.v1", json["schema"]?.jsonPrimitive?.content)
                assertNotNull(json["requestId"])
                assertEquals("dev.nexus.paste", json["sourceApp"]?.jsonPrimitive?.content)
                assertTrue(request.contains("\"sourceApp\":\"dev.nexus.paste\""))
                assertTrue(request.contains("\"targetPid\":66531"))
                assertTrue(request.contains("\"explicitUserTrigger\":true"))
                assertTrue(request.contains("\"kind\":\"$kind\""))
                assertEquals("ask", json["apkInstallPolicy"]?.jsonPrimitive?.content)
                assertEquals(0, json["clearGuestClipboardAfterSec"]?.jsonPrimitive?.int)
                assertNotNull(json["filePaths"])
                text?.let {
                    assertTrue(request.contains(it))
                } ?: assertFalse(json.containsKey("text"))
                paths.forEach { assertTrue(request.contains(it)) }
            }
        }
    }

    @Test
    fun `fallback response and unavailable socket fail closed`() {
        withMockSocket(response = "{\"status\":\"fallback\"}\n") { socketPath, _ ->
            assertEquals(
                NexusDroidInteropResult.FALLBACK,
                NexusDroidInterop.deliverAt(
                    socketPath,
                    7L,
                    NexusDroidInteropPayload("text", "fallback", emptyList()),
                ),
            )
        }
        val missingDirectory = createTempDirectory("nexus-droid-missing")
        try {
            val missing = missingDirectory.resolve("interop.sock")
            assertEquals(
                NexusDroidInteropResult.FALLBACK,
                NexusDroidInterop.deliverAt(
                    missing,
                    7L,
                    NexusDroidInteropPayload("text", "missing", emptyList()),
                ),
            )
        } finally {
            Files.deleteIfExists(missingDirectory.resolve("interop.sock"))
            Files.deleteIfExists(missingDirectory)
        }
    }

    @Test
    fun `native pollhup without newline completes promptly and trims trailing bytes`() {
        val elapsed =
            measureTimeMillis {
                withMockSocket(response = "{\"status\":\"delivered\"}") { socketPath, _ ->
                    assertEquals(
                        NexusDroidInteropResult.DELIVERED,
                        NexusDroidInterop.deliverAt(
                            socketPath,
                            7L,
                            NexusDroidInteropPayload("text", "hup", emptyList()),
                        ),
                    )
                }
            }
        assertTrue(elapsed < 500, "POLLHUP response took ${elapsed}ms")

        withMockSocket(response = "{\"status\":\"delivered\"}\nextra garbage") { socketPath, _ ->
            assertEquals(
                NexusDroidInteropResult.DELIVERED,
                NexusDroidInterop.deliverAt(
                    socketPath,
                    7L,
                    NexusDroidInteropPayload("text", "trim", emptyList()),
                ),
            )
        }
    }

    @Test
    fun `permissive and symlink sockets are security rejected before connect`() {
        withMockSocket { socketPath, received ->
            Files.setPosixFilePermissions(
                socketPath,
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE, PosixFilePermission.GROUP_READ),
            )
            val status = IntByReference()
            assertNull(MacosApi.INSTANCE.deliverNexusDroidInteropV1(socketPath.toString(), "{}", status))
            assertEquals(2, status.value)
            assertFalse(received.isDone)
        }

        withMockSocket { socketPath, received ->
            val link = socketPath.resolveSibling("interop-link.sock")
            Files.createSymbolicLink(link, socketPath)
            try {
                val status = IntByReference()
                assertNull(MacosApi.INSTANCE.deliverNexusDroidInteropV1(link.toString(), "{}", status))
                assertEquals(2, status.value)
                assertFalse(received.isDone)
            } finally {
                Files.deleteIfExists(link)
            }
        }
    }

    @Test
    fun `payload classification deduplicates finder echoes and preserves composite kinds`() {
        val root = createTempDirectory("nexus-droid-payload").toFile()
        val image = root.resolve("photo.png").apply { writeBytes(byteArrayOf(1)) }
        val apk = root.resolve("app.apk").apply { writeBytes(byteArrayOf(2)) }
        val pdf = root.resolve("report.pdf").apply { writeBytes(byteArrayOf(3)) }
        val provider = mockk<UserDataPathProvider>(relaxed = true)
        every { provider.resolve(any(), any(), any(), any()) } answers {
            firstArg<okio.Path>().resolve(secondArg<String>())
        }

        fun data(vararg items: PasteItem) =
            PasteData(
                id = 42L,
                appInstanceId = "interop-test",
                pasteAppearItem = items.firstOrNull(),
                pasteCollection = PasteCollection(items.drop(1)),
                pasteType = 0,
                size = 1L,
                hash = "hash",
                pasteState = PasteState.LOADED,
            )

        fun files(vararg file: File) =
            createFilesPasteItem(
                basePath = root.absolutePath,
                relativePathList = file.map { it.name },
                fileInfoTreeMap = file.associate { it.name to SingleFileInfoTree(1L, it.name) },
            )

        fun images(vararg file: File) =
            createImagesPasteItem(
                basePath = root.absolutePath,
                relativePathList = file.map { it.name },
                fileInfoTreeMap = file.associate { it.name to SingleFileInfoTree(1L, it.name) },
            )
        try {
            val url = "https://example.invalid/a"
            assertEquals(
                url,
                NexusDroidInterop
                    .payloadFor(
                        data(createTextPasteItem(text = url), createUrlPasteItem(url = url)),
                        provider,
                    )?.text,
            )
            assertEquals(
                "files",
                NexusDroidInterop
                    .payloadFor(
                        data(createTextPasteItem(text = "app.apk\nreport.pdf"), files(apk, pdf)),
                        provider,
                    )?.kind,
            )
            assertEquals(
                "files",
                NexusDroidInterop
                    .payloadFor(
                        data(createTextPasteItem(text = Path.of(apk.absolutePath).toUri().toString()), files(apk)),
                        provider,
                    )?.kind,
            )
            assertEquals("files", NexusDroidInterop.payloadFor(data(images(image), files(apk)), provider)?.kind)
            assertEquals(
                "composite",
                NexusDroidInterop
                    .payloadFor(
                        data(createTextPasteItem(text = "caption"), images(image)),
                        provider,
                    )?.kind,
            )
            assertEquals(null, NexusDroidInterop.payloadFor(data(files(root.resolve("missing.pdf"))), provider))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `stale owner-only socket reports unavailable instead of timeout`() {
        val directory = createTempDirectory("nexus-droid-stale")
        val socketPath = directory.resolve("interop.sock")
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        try {
            server.bind(UnixDomainSocketAddress.of(socketPath))
            Files.setPosixFilePermissions(
                socketPath,
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
            )
        } finally {
            server.close()
        }
        try {
            val status = IntByReference()
            assertNull(MacosApi.INSTANCE.deliverNexusDroidInteropV1(socketPath.toString(), "{}", status))
            assertEquals(1, status.value)
        } finally {
            Files.deleteIfExists(socketPath)
            Files.deleteIfExists(directory)
        }
    }

    @Test
    fun `nexus droid origin parsing is strict and icon-safe`() {
        val parsed = parseNexusDroidOrigin("{\"avdName\":\"Pixel \\\"API\\\"\",\"kind\":\"text\",\"ts\":7}")
        assertNotNull(parsed)
        assertEquals("Pixel \"API\"", parsed.avdName)
        assertEquals("text", parsed.kind)
        assertNotNull(parseNexusDroidOrigin("""{"avdName":"Pixel"}"""))
        assertNull(parseNexusDroidOrigin("not-json"))

        val sanitized = sanitizeAvdName("../../etc/passwd\u0000\u202Ebad\u2066name")
        assertNotNull(sanitized)
        assertEquals("etcpasswdbadname", sanitized)
        assertTrue(sanitized.length <= 64)
        assertFalse(sanitized.contains('/'))
        assertFalse(sanitized.contains('\\'))
        assertFalse(sanitized.contains(".."))
        assertFalse("Nexus Droid · $sanitized".contains('/'))
        assertFalse("Nexus Droid · $sanitized".contains('\\'))
        assertFalse("Nexus Droid · $sanitized".contains(".."))
    }

    @Test
    fun `unbundled emulator identities classify as android emulator`() {
        assertTrue(MacAppUtils.isAndroidEmulatorIdentifier("unbundled.qemu-system-aarch64"))
        assertTrue(MacAppUtils.isAndroidEmulatorIdentifier("unbundled.qemu-system-x86_64"))
        assertTrue(MacAppUtils.isAndroidEmulatorIdentifier("com.android.emulator"))
        assertTrue(MacAppUtils.isAndroidEmulatorIdentifier("unbundled.emulator"))
        assertTrue(MacAppUtils.isAndroidEmulatorIdentifier("qemu-system-aarch64"))
        assertFalse(MacAppUtils.isAndroidEmulatorIdentifier("com.apple.Safari"))
        assertFalse(MacAppUtils.isAndroidEmulatorIdentifier("unbundled.python3"))
        assertTrue(MacFocusRestoreStatus.restored(1))
        assertTrue(MacFocusRestoreStatus.restored(2))
        assertFalse(MacFocusRestoreStatus.restored(0))
        assertFalse(MacFocusRestoreStatus.restored(3))
        assertFalse(MacFocusRestoreStatus.restored(4))
    }

    @Test
    fun `cli candidate resolves trusted symlink to canonical binary and executes verified real path`() {
        val root = createTempDirectory("nexus-droid-cli-symlink")
        try {
            val secureDirPerms = PosixFilePermissions.fromString("rwxr-xr-x")
            Files.setPosixFilePermissions(root, secureDirPerms)
            val tempHome = Files.createDirectories(root.resolve("home"))
            Files.setPosixFilePermissions(tempHome, secureDirPerms)
            val localDir = Files.createDirectories(tempHome.resolve(".local"))
            Files.setPosixFilePermissions(localDir, secureDirPerms)
            val localBin = Files.createDirectories(localDir.resolve("bin"))
            Files.setPosixFilePermissions(localBin, secureDirPerms)

            val trustedApp = Files.createDirectories(root.resolve("Applications/Nexus Droid.app"))
            Files.setPosixFilePermissions(root.resolve("Applications"), secureDirPerms)
            Files.setPosixFilePermissions(trustedApp, secureDirPerms)
            val contentsDir = Files.createDirectories(trustedApp.resolve("Contents"))
            Files.setPosixFilePermissions(contentsDir, secureDirPerms)
            val resourcesDir = Files.createDirectories(contentsDir.resolve("Resources"))
            Files.setPosixFilePermissions(resourcesDir, secureDirPerms)
            val appBin = Files.createDirectories(resourcesDir.resolve("bin"))
            Files.setPosixFilePermissions(appBin, secureDirPerms)

            val capturedInvokedPath = root.resolve("invoked-path.txt")
            val capturedStdin = root.resolve("stdin.json")
            val realBinary = appBin.resolve("nexus-droid")
            Files.writeString(
                realBinary,
                """
                #!/bin/sh
                printf '%s' "${'$'}0" > "${capturedInvokedPath.toAbsolutePath()}"
                cat > "${capturedStdin.toAbsolutePath()}"
                printf '{"status":"delivered"}\n'
                """.trimIndent() + "\n",
            )
            Files.setPosixFilePermissions(realBinary, secureDirPerms)

            val symlinkCandidate = localBin.resolve("nexus-droid")
            Files.createSymbolicLink(symlinkCandidate, realBinary)

            val resolved =
                NexusDroidInterop.resolveVerifiedCliBinary(
                    candidates = listOf(symlinkCandidate),
                    trustedPrefixes = listOf(trustedApp, localDir),
                    userHome = tempHome,
                )
            assertEquals(realBinary.toRealPath(), resolved)

            val result =
                NexusDroidInterop.deliverViaCli(
                    targetPid = 4242L,
                    payload = NexusDroidInteropPayload(kind = "text", text = "hello-symlink", filePaths = emptyList()),
                    candidates = listOf(symlinkCandidate),
                    trustedPrefixes = listOf(trustedApp, localDir),
                    userHome = tempHome,
                )
            assertEquals(NexusDroidInteropResult.DELIVERED, result)
            assertEquals(realBinary.toRealPath().toString(), Files.readString(capturedInvokedPath))
            val deliveredJson = Json.parseToJsonElement(Files.readString(capturedStdin)).jsonObject
            assertEquals("nexus.paste.interop.v1", deliveredJson["schema"]?.jsonPrimitive?.content)
            assertEquals("hello-symlink", deliveredJson["text"]?.jsonPrimitive?.content)
            assertEquals(4242, deliveredJson["targetPid"]?.jsonPrimitive?.int)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `cli candidate rejects untrusted symlink target traversal broken link and unsafe permissions`() {
        val root = createTempDirectory("nexus-droid-cli-reject")
        try {
            val securePerms = PosixFilePermissions.fromString("rwxr-xr-x")
            val nonExecPerms = PosixFilePermissions.fromString("rw-r--r--")
            val groupWritablePerms = PosixFilePermissions.fromString("rwxrwxr-x")
            Files.setPosixFilePermissions(root, securePerms)

            val tempHome = Files.createDirectories(root.resolve("home"))
            Files.setPosixFilePermissions(tempHome, securePerms)
            val localDir = Files.createDirectories(tempHome.resolve(".local"))
            Files.setPosixFilePermissions(localDir, securePerms)
            val localBin = Files.createDirectories(localDir.resolve("bin"))
            Files.setPosixFilePermissions(localBin, securePerms)

            val trustedApp = Files.createDirectories(root.resolve("Applications/Nexus Droid.app"))
            Files.setPosixFilePermissions(root.resolve("Applications"), securePerms)
            Files.setPosixFilePermissions(trustedApp, securePerms)
            val trustedBin = Files.createDirectories(trustedApp.resolve("bin"))
            Files.setPosixFilePermissions(trustedBin, securePerms)

            val untrustedDir = Files.createDirectories(root.resolve("untrusted"))
            Files.setPosixFilePermissions(untrustedDir, securePerms)
            val untrustedBinary = untrustedDir.resolve("nexus-droid")
            Files.writeString(untrustedBinary, "#!/bin/sh\necho '{\"status\":\"delivered\"}'\n")
            Files.setPosixFilePermissions(untrustedBinary, securePerms)

            val spoofedPrefixDir = Files.createDirectories(root.resolve("Applications/Nexus Droid.app.evil"))
            Files.setPosixFilePermissions(spoofedPrefixDir, securePerms)
            val spoofedBinary = spoofedPrefixDir.resolve("nexus-droid")
            Files.writeString(spoofedBinary, "#!/bin/sh\necho '{\"status\":\"delivered\"}'\n")
            Files.setPosixFilePermissions(spoofedBinary, securePerms)

            // 1. Broken symlink -> rejected
            val brokenLink = localBin.resolve("broken-nexus-droid")
            Files.createSymbolicLink(brokenLink, trustedBin.resolve("does-not-exist"))
            assertNull(
                NexusDroidInterop.resolveVerifiedCliBinary(
                    candidates = listOf(brokenLink),
                    trustedPrefixes = listOf(trustedApp, localDir),
                    userHome = tempHome,
                ),
            )

            // 2. Direct symlink to untrusted target -> rejected
            val untrustedLink = localBin.resolve("untrusted-nexus-droid")
            Files.createSymbolicLink(untrustedLink, untrustedBinary)
            assertNull(
                NexusDroidInterop.resolveVerifiedCliBinary(
                    candidates = listOf(untrustedLink),
                    trustedPrefixes = listOf(trustedApp, localDir),
                    userHome = tempHome,
                ),
            )
            assertEquals(
                NexusDroidInteropResult.FALLBACK,
                NexusDroidInterop.deliverViaCli(
                    targetPid = 99L,
                    payload = NexusDroidInteropPayload("text", "blocked", emptyList()),
                    candidates = listOf(untrustedLink),
                    trustedPrefixes = listOf(trustedApp, localDir),
                    userHome = tempHome,
                ),
            )

            // 3. Relative path-traversal symlink escaping trusted prefix -> rejected
            val traversalLink = localBin.resolve("traversal-nexus-droid")
            Files.createSymbolicLink(traversalLink, Path.of("../../../untrusted/nexus-droid"))
            assertNull(
                NexusDroidInterop.resolveVerifiedCliBinary(
                    candidates = listOf(traversalLink),
                    trustedPrefixes = listOf(trustedApp, localDir),
                    userHome = tempHome,
                ),
            )

            // 4. Sibling prefix-collision directory (`Nexus Droid.app.evil`) -> rejected
            val spoofedLink = localBin.resolve("spoofed-nexus-droid")
            Files.createSymbolicLink(spoofedLink, spoofedBinary)
            assertNull(
                NexusDroidInterop.resolveVerifiedCliBinary(
                    candidates = listOf(spoofedLink),
                    trustedPrefixes = listOf(trustedApp, localDir),
                    userHome = tempHome,
                ),
            )

            // 5. Non-executable regular file inside trusted prefix -> rejected
            val nonExecBinary = trustedBin.resolve("non-exec-nexus-droid")
            Files.writeString(nonExecBinary, "not executable")
            Files.setPosixFilePermissions(nonExecBinary, nonExecPerms)
            val nonExecLink = localBin.resolve("non-exec-link")
            Files.createSymbolicLink(nonExecLink, nonExecBinary)
            assertNull(
                NexusDroidInterop.resolveVerifiedCliBinary(
                    candidates = listOf(nonExecLink),
                    trustedPrefixes = listOf(trustedApp, localDir),
                    userHome = tempHome,
                ),
            )

            // 6. Group-writable executable inside trusted prefix -> rejected
            val writableBinary = trustedBin.resolve("writable-nexus-droid")
            Files.writeString(writableBinary, "#!/bin/sh\nexit 0\n")
            Files.setPosixFilePermissions(writableBinary, groupWritablePerms)
            val writableLink = localBin.resolve("writable-link")
            Files.createSymbolicLink(writableLink, writableBinary)
            assertNull(
                NexusDroidInterop.resolveVerifiedCliBinary(
                    candidates = listOf(writableLink),
                    trustedPrefixes = listOf(trustedApp, localDir),
                    userHome = tempHome,
                ),
            )

            // 7. World-writable parent directory -> rejected even for secure target binary
            val secureTargetBinary = trustedBin.resolve("secure-nexus-droid")
            Files.writeString(secureTargetBinary, "#!/bin/sh\nexit 0\n")
            Files.setPosixFilePermissions(secureTargetBinary, securePerms)
            val worldWritableDir = Files.createDirectories(localDir.resolve("world-bin"))
            Files.setPosixFilePermissions(worldWritableDir, PosixFilePermissions.fromString("rwxrwxrwx"))
            val worldDirLink = worldWritableDir.resolve("nexus-droid")
            Files.createSymbolicLink(worldDirLink, secureTargetBinary)
            assertNull(
                NexusDroidInterop.resolveVerifiedCliBinary(
                    candidates = listOf(worldDirLink),
                    trustedPrefixes = listOf(trustedApp, localDir),
                    userHome = tempHome,
                ),
            )

            // 8. Directory mode/gid policy: allow Homebrew admin/wheel 0775, reject staff 0775 and any 0777
            assertTrue(NexusDroidInterop.isTrustedDirectoryModeAndGid(0b111_101_101, 20L))
            assertTrue(NexusDroidInterop.isTrustedDirectoryModeAndGid(0b111_111_101, 0L))
            assertTrue(NexusDroidInterop.isTrustedDirectoryModeAndGid(0b111_111_101, 80L))
            assertFalse(NexusDroidInterop.isTrustedDirectoryModeAndGid(0b111_111_101, 20L))
            assertFalse(NexusDroidInterop.isTrustedDirectoryModeAndGid(0b111_111_101, null))
            assertFalse(NexusDroidInterop.isTrustedDirectoryModeAndGid(0b111_111_111, 80L))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test
    fun `payloadFor extracts plain text fallback for pure HTML and pure RTF when PasteText is absent`() {
        val root = createTempDirectory("nexus-droid-rich-fallback").toFile()
        val image = root.resolve("inline.png").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val provider = mockk<UserDataPathProvider>(relaxed = true)
        every { provider.resolve(any(), any(), any(), any()) } answers {
            firstArg<okio.Path>().resolve(secondArg<String>())
        }

        fun data(vararg items: PasteItem) =
            PasteData(
                id = 88L,
                appInstanceId = "interop-rich-test",
                pasteAppearItem = items.firstOrNull(),
                pasteCollection = PasteCollection(items.drop(1)),
                pasteType = items.firstOrNull()?.getPasteType()?.type ?: 0,
                size = 1L,
                hash = "hash",
                pasteState = PasteState.LOADED,
            )

        try {
            // Pure HTML without PasteText sibling -> clean plain text with entities decoded
            val htmlPayload =
                NexusDroidInterop.payloadFor(
                    data(createHtmlPasteItem(html = "<p>Hello <b>Nexus</b> &amp; world</p>")),
                    provider,
                )
            assertEquals(
                NexusDroidInteropPayload(
                    kind = "text",
                    text = "Hello Nexus & world",
                    filePaths = emptyList(),
                ),
                htmlPayload,
            )

            // Pure RTF without PasteText sibling -> clean plain text without RTF control words
            val rtfBytes = "{\\rtf1\\ansi Hello RTF}".encodeToByteArray()
            val rtfPayload =
                NexusDroidInterop.payloadFor(
                    data(createRtfPasteItem(rtf = "{\\rtf1\\ansi Hello RTF}")),
                    provider,
                )
            assertEquals(
                NexusDroidInteropPayload(
                    kind = "text",
                    text = "Hello RTF",
                    filePaths = emptyList(),
                ),
                rtfPayload,
            )

            // Verify Swing RTFEditorKit fallback path strips synthetic trailing newline even when
            // nativeTextExtractor is installed but returns null, while preserving native newlines.
            val savedNativeHook = DesktopRtfUtils.nativeTextExtractor
            try {
                DesktopRtfUtils.nativeTextExtractor = null
                assertEquals("Hello RTF", NexusDroidInterop.extractRtfPlainTextViaSharedUtils(rtfBytes))

                DesktopRtfUtils.nativeTextExtractor = { null }
                assertEquals("Hello RTF", NexusDroidInterop.extractRtfPlainTextViaSharedUtils(rtfBytes))

                DesktopRtfUtils.nativeTextExtractor = { "Native line\n" }
                assertEquals("Native line\n", NexusDroidInterop.extractRtfPlainTextViaSharedUtils(rtfBytes))
            } finally {
                DesktopRtfUtils.nativeTextExtractor = savedNativeHook
            }

            // Explicit PasteText sibling still wins without duplicating HTML/RTF fallback text
            val explicitPayload =
                NexusDroidInterop.payloadFor(
                    data(
                        createHtmlPasteItem(html = "<p>Rich HTML</p>"),
                        createTextPasteItem(text = "Explicit plain text"),
                    ),
                    provider,
                )
            assertEquals("Explicit plain text", explicitPayload?.text)

            // Pure HTML + image without PasteText sibling -> composite payload
            val imageItem =
                createImagesPasteItem(
                    basePath = root.absolutePath,
                    relativePathList = listOf(image.name),
                    fileInfoTreeMap = mapOf(image.name to SingleFileInfoTree(3L, image.name)),
                )
            val compositeHtmlPayload =
                NexusDroidInterop.payloadFor(
                    data(createHtmlPasteItem(html = "<p>Rich caption</p>"), imageItem),
                    provider,
                )
            assertEquals("composite", compositeHtmlPayload?.kind)
            assertEquals("Rich caption", compositeHtmlPayload?.text)
            assertEquals(listOf(image.absolutePath), compositeHtmlPayload?.filePaths)

            // Blank HTML / image-only HTML / blank RTF without files fail closed to null
            assertNull(
                NexusDroidInterop.payloadFor(
                    data(createHtmlPasteItem(html = "<p>   </p>")),
                    provider,
                ),
            )
            assertNull(
                NexusDroidInterop.payloadFor(
                    data(createHtmlPasteItem(html = "<p><img src='https://example.invalid/a.png'></p>")),
                    provider,
                ),
            )
            assertNull(
                NexusDroidInterop.payloadFor(
                    data(createRtfPasteItem(rtf = "{\\rtf1\\ansi   }")),
                    provider,
                ),
            )
        } finally {
            root.deleteRecursively()
        }
    }

    private fun withMockSocket(
        response: String = "{\"status\":\"delivered\"}\n",
        block: (Path, java.util.concurrent.CompletableFuture<String>) -> Unit,
    ) {
        val directory = createTempDirectory("nexus-droid-interop")
        val socketPath = directory.resolve("interop.sock")
        val received = java.util.concurrent.CompletableFuture<String>()
        val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)
        server.bind(UnixDomainSocketAddress.of(socketPath))
        Files.setPosixFilePermissions(
            socketPath,
            setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
        )
        val executor = Executors.newSingleThreadExecutor()
        executor.submit {
            server.use { listener ->
                listener.accept().use { client ->
                    val bytes = ByteArray(64 * 1024)
                    var count = 0
                    val one = ByteBuffer.allocate(1)
                    while (count < bytes.size) {
                        one.clear()
                        val n = client.read(one)
                        if (n < 0) break
                        if (n == 0) continue
                        one.flip()
                        val value = one.get()
                        if (value == '\n'.code.toByte()) break
                        bytes[count++] = value
                    }
                    received.complete(bytes.copyOf(count).toString(Charsets.UTF_8))
                    client.write(ByteBuffer.wrap(response.toByteArray(Charsets.UTF_8)))
                }
            }
        }
        try {
            block(socketPath, received)
        } finally {
            executor.shutdownNow()
            executor.awaitTermination(2, TimeUnit.SECONDS)
            Files.deleteIfExists(socketPath)
            Files.deleteIfExists(directory)
        }
    }
}

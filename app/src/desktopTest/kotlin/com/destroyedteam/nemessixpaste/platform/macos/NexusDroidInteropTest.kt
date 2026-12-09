package com.destroyedteam.nemessixpaste.platform.macos

import com.destroyedteam.nemessixpaste.paste.PasteCollection
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteState
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createFilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.parseNexusDroidOrigin
import com.destroyedteam.nemessixpaste.paste.sanitizeAvdName
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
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

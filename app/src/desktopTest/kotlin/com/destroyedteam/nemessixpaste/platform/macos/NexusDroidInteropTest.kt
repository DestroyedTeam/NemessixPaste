package com.destroyedteam.nemessixpaste.platform.macos

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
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
                text?.let { assertTrue(request.contains(it)) }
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
        val missing = createTempDirectory("nexus-droid-missing").resolve("interop.sock")
        assertEquals(
            NexusDroidInteropResult.FALLBACK,
            NexusDroidInterop.deliverAt(
                missing,
                7L,
                NexusDroidInteropPayload("text", "missing", emptyList()),
            ),
        )
    }

    @Test
    fun `unbundled emulator identities classify as android emulator`() {
        assertTrue(MacAppUtils.isAndroidEmulatorIdentifier("unbundled.qemu-system-aarch64"))
        assertTrue(MacAppUtils.isAndroidEmulatorIdentifier("unbundled.qemu-system-x86_64"))
        assertTrue(MacAppUtils.isAndroidEmulatorIdentifier("com.android.emulator"))
        assertTrue(MacAppUtils.isAndroidEmulatorIdentifier("unbundled.emulator"))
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

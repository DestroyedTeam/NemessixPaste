package com.destroyedteam.nemessixpaste.platform.macos

import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteImages
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.PasteUrl
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.UUID

internal data class NexusDroidInteropPayload(
    val kind: String,
    val text: String?,
    val filePaths: List<String>,
)

internal enum class NexusDroidInteropResult {
    DELIVERED,
    FALLBACK,
}

/** Strict, bounded client for the bilateral Nexus Droid Interop v1 Unix socket. */
internal object NexusDroidInterop {
    private const val SCHEMA = "nexus.paste.interop.v1"
    private const val CONNECT_TIMEOUT_MILLIS = 1_500L
    private const val MAX_RESPONSE_BYTES = 64 * 1024
    private val json = Json { ignoreUnknownKeys = true }
    private val socketPath: Path
        get() = Path.of(System.getProperty("user.home"), "Library", "Application Support", "NexusDroid", "interop.sock")

    @Serializable
    private data class Request(
        val schema: String,
        val requestId: String,
        val sourceApp: String,
        val targetPid: Long,
        val explicitUserTrigger: Boolean,
        val kind: String,
        val text: String? = null,
        val filePaths: List<String> = emptyList(),
        val apkInstallPolicy: String = "ask",
        val clearGuestClipboardAfterSec: Int = 0,
    )

    fun payloadFor(
        pasteData: PasteData,
        userDataPathProvider: UserDataPathProvider,
    ): NexusDroidInteropPayload? {
        val items = pasteData.getPasteAppearItems()
        val text =
            items
                .mapNotNull { item ->
                    when (item) {
                        is PasteText -> item.text
                        is PasteUrl -> item.url
                        else -> null
                    }
                }.filter { it.isNotEmpty() }
                .joinToString("\n")
                .ifEmpty { null }
        val filePaths =
            items
                .filterIsInstance<PasteFiles>()
                .flatMap { it.getFilePaths(userDataPathProvider) }
                .map { it.toString() }
                .distinct()
        val hasImages = items.any { it is PasteImages }
        val kind =
            when {
                text != null && (filePaths.isNotEmpty() || hasImages) -> "composite"
                text != null -> "text"
                hasImages -> "image"
                filePaths.isNotEmpty() -> "files"
                else -> return null
            }
        return NexusDroidInteropPayload(kind = kind, text = text, filePaths = filePaths)
    }

    fun deliver(
        targetPid: Long,
        payload: NexusDroidInteropPayload,
    ): NexusDroidInteropResult = deliverAt(socketPath, targetPid, payload)

    internal fun deliverAt(
        path: Path,
        targetPid: Long,
        payload: NexusDroidInteropPayload,
    ): NexusDroidInteropResult {
        if (!isTrustedSocket(path)) return NexusDroidInteropResult.FALLBACK
        val request =
            Request(
                schema = SCHEMA,
                requestId = UUID.randomUUID().toString(),
                sourceApp = "dev.nexus.paste",
                targetPid = targetPid,
                explicitUserTrigger = true,
                kind = payload.kind,
                text = payload.text,
                filePaths = payload.filePaths,
            )
        val encoded = (json.encodeToString(Request.serializer(), request) + "\n").toByteArray(Charsets.UTF_8)
        val deadline = System.nanoTime() + CONNECT_TIMEOUT_MILLIS * 1_000_000L
        return runCatching {
            SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
                channel.configureBlocking(false)
                val address = UnixDomainSocketAddress.of(path)
                channel.connect(address)
                while (!channel.finishConnect()) {
                    if (System.nanoTime() >= deadline) return@runCatching NexusDroidInteropResult.FALLBACK
                    Thread.sleep(5)
                }
                writeFully(channel, encoded, deadline)
                val response = readResponse(channel, deadline)
                val status =
                    response?.let {
                        runCatching {
                            json
                                .parseToJsonElement(it)
                                .jsonObject["status"]
                                ?.jsonPrimitive
                                ?.content
                        }.getOrNull()
                            ?: runCatching {
                                json
                                    .parseToJsonElement(
                                        it,
                                    ).jsonObject["outcome"]
                                    ?.jsonPrimitive
                                    ?.content
                            }.getOrNull()
                    }
                if (status.equals("delivered", ignoreCase = true)) {
                    NexusDroidInteropResult.DELIVERED
                } else {
                    NexusDroidInteropResult.FALLBACK
                }
            }
        }.getOrDefault(NexusDroidInteropResult.FALLBACK)
    }

    private fun isTrustedSocket(path: Path): Boolean {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) return false
        val permissions =
            runCatching { Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS) }.getOrNull()
                ?: return false
        val ownerOnly = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
        if (permissions != ownerOnly) return false
        val socketUid =
            runCatching {
                (
                    Files.getAttribute(
                        path,
                        "unix:uid",
                        LinkOption.NOFOLLOW_LINKS,
                    ) as Number
                ).toLong()
            }.getOrNull()
                ?: return false
        val currentUid =
            runCatching {
                (
                    Files.getAttribute(
                        Path.of(System.getProperty("user.home")),
                        "unix:uid",
                        LinkOption.NOFOLLOW_LINKS,
                    ) as Number
                ).toLong()
            }.getOrNull() ?: return false
        return socketUid == currentUid
    }

    private fun writeFully(
        channel: SocketChannel,
        bytes: ByteArray,
        deadline: Long,
    ) {
        val buffer = ByteBuffer.wrap(bytes)
        while (buffer.hasRemaining()) {
            if (channel.write(buffer) == 0) {
                if (System.nanoTime() >= deadline) error("Interop v1 socket write timed out")
                Thread.sleep(5)
            }
        }
    }

    private fun readResponse(
        channel: SocketChannel,
        deadline: Long,
    ): String? {
        val bytes = ByteArray(MAX_RESPONSE_BYTES)
        var count = 0
        val one = ByteBuffer.allocate(1)
        while (count < bytes.size && System.nanoTime() < deadline) {
            one.clear()
            val read = channel.read(one)
            if (read < 0) break
            if (read == 0) {
                Thread.sleep(5)
                continue
            }
            one.flip()
            val value = one.get()
            if (value == '\n'.code.toByte()) break
            bytes[count++] = value
        }
        return count.takeIf { it > 0 }?.let { bytes.copyOf(it).toString(Charsets.UTF_8) }
    }
}

package com.destroyedteam.nemessixpaste.platform.macos

import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.composite.CompositeClipboardService
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteImages
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.PasteUrl
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import java.util.UUID
import java.util.concurrent.TimeUnit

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
    private const val CONNECT_TIMEOUT_MILLIS = 500L
    private const val READ_TIMEOUT_MILLIS = 8_000L
    private const val MAX_RESPONSE_BYTES = 64 * 1024
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            explicitNulls = false
        }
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
        val rawText =
            buildList {
                items.forEach { item ->
                    when (item) {
                        is PasteText -> add(item.text)
                        is PasteUrl -> add(item.url)
                        else -> Unit
                    }
                }
            }.filter(String::isNotEmpty).distinct()
        val imagePaths =
            items
                .filterIsInstance<PasteImages>()
                .flatMap { it.getFilePaths(userDataPathProvider) }
                .map { it.toString() }
                .filter(::isRegularFile)
                .distinct()
        val regularFilePaths =
            items
                .filterIsInstance<PasteFiles>()
                .filterNot { it is PasteImages }
                .flatMap { it.getFilePaths(userDataPathProvider) }
                .map { it.toString() }
                .filter(::isRegularFile)
                .distinct()
        val filePaths = (imagePaths + regularFilePaths).distinct()
        val filenames = filePaths.map { File(it).name }.toSet()
        val textValues = rawText.filterNot { it.trim() in filenames }
        val text = textValues.joinToString("\n").ifEmpty { null }
        val explicitComposite =
            items.any {
                it.extraInfo?.containsKey(CompositeClipboardService.COMPOSITE_DOCUMENT_V1) ==
                    true
            }
        val hasImages = imagePaths.isNotEmpty()
        val hasRegularFiles = regularFilePaths.isNotEmpty()
        val kind =
            when {
                text != null && (filePaths.isNotEmpty() || explicitComposite) -> "composite"
                text != null -> "text"
                hasImages -> "image"
                hasRegularFiles -> "files"
                else -> return null
            }
        return NexusDroidInteropPayload(kind = kind, text = text, filePaths = filePaths)
    }

    private fun isRegularFile(path: String): Boolean =
        runCatching { Files.isRegularFile(Path.of(path), LinkOption.NOFOLLOW_LINKS) }.getOrDefault(false)

    fun deliver(
        targetPid: Long,
        payload: NexusDroidInteropPayload,
    ): NexusDroidInteropResult {
        val requestJson = json.encodeToString(Request.serializer(), requestFor(targetPid, payload))
        val nativeResponse =
            runCatching {
                MacosApi.getString(MacosApi.INSTANCE.deliverNexusDroidInteropV1(socketPath.toString(), requestJson))
            }.getOrNull()
        if (nativeResponse != null) {
            val nativeStatus = statusFrom(nativeResponse)
            return if (nativeStatus.equals("delivered", ignoreCase = true)) {
                NexusDroidInteropResult.DELIVERED
            } else {
                NexusDroidInteropResult.FALLBACK
            }
        }
        val outcome = deliverRequest(socketPath, targetPid, payload)
        if (outcome == SocketOutcome.UNAVAILABLE) {
            return deliverViaCli(targetPid, payload)
        }
        return if (outcome == SocketOutcome.DELIVERED) {
            NexusDroidInteropResult.DELIVERED
        } else {
            NexusDroidInteropResult.FALLBACK
        }
    }

    internal fun deliverAt(
        path: Path,
        targetPid: Long,
        payload: NexusDroidInteropPayload,
    ): NexusDroidInteropResult =
        when (deliverRequest(path, targetPid, payload)) {
            SocketOutcome.DELIVERED -> NexusDroidInteropResult.DELIVERED
            SocketOutcome.EXPLICIT_FALLBACK, SocketOutcome.UNAVAILABLE -> NexusDroidInteropResult.FALLBACK
        }

    private enum class SocketOutcome { DELIVERED, EXPLICIT_FALLBACK, UNAVAILABLE }

    private fun deliverRequest(
        path: Path,
        targetPid: Long,
        payload: NexusDroidInteropPayload,
    ): SocketOutcome {
        if (!isTrustedSocket(path)) return SocketOutcome.UNAVAILABLE
        val request = requestFor(targetPid, payload)
        val encoded = (json.encodeToString(Request.serializer(), request) + "\n").toByteArray(Charsets.UTF_8)
        val connectDeadline = System.nanoTime() + CONNECT_TIMEOUT_MILLIS * 1_000_000L
        return runCatching {
            SocketChannel.open(StandardProtocolFamily.UNIX).use { channel ->
                channel.configureBlocking(false)
                val address = UnixDomainSocketAddress.of(path)
                if (!channel.connect(address)) {
                    while (!channel.finishConnect()) {
                        if (System.nanoTime() >= connectDeadline) return@runCatching SocketOutcome.UNAVAILABLE
                        Thread.sleep(5)
                    }
                }
                writeFully(channel, encoded, connectDeadline)
                channel.shutdownOutput()
                val response = readResponse(channel, System.nanoTime() + READ_TIMEOUT_MILLIS * 1_000_000L)
                val status = response?.let(::statusFrom)
                if (status.equals("delivered", ignoreCase = true)) {
                    SocketOutcome.DELIVERED
                } else {
                    SocketOutcome.EXPLICIT_FALLBACK
                }
            }
        }.getOrDefault(SocketOutcome.UNAVAILABLE)
    }

    private fun requestFor(
        targetPid: Long,
        payload: NexusDroidInteropPayload,
    ): Request =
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

    private fun statusFrom(response: String): String? =
        runCatching {
            json
                .parseToJsonElement(response)
                .jsonObject["status"]
                ?.jsonPrimitive
                ?.content
        }.getOrNull()
            ?: runCatching {
                json
                    .parseToJsonElement(
                        response,
                    ).jsonObject["outcome"]
                    ?.jsonPrimitive
                    ?.content
            }.getOrNull()

    private fun isTrustedSocket(path: Path): Boolean {
        val parent = path.parent ?: return false
        if (Files.isSymbolicLink(parent) || !Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) return false
        val parentAttrs =
            runCatching { Files.readAttributes(parent, "unix:uid,mode", LinkOption.NOFOLLOW_LINKS) }.getOrNull()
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
            }.getOrNull()
                ?: return false
        val parentMode = (parentAttrs["mode"] as? Number)?.toInt() ?: 0
        if ((parentAttrs["uid"] as? Number)?.toLong() != currentUid || (parentMode and 18) != 0) return false
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) return false
        val socketAttrs =
            runCatching { Files.readAttributes(path, "unix:uid,mode", LinkOption.NOFOLLOW_LINKS) }.getOrNull()
                ?: return false
        val socketMode = (socketAttrs["mode"] as? Number)?.toInt() ?: return false
        if ((socketMode and 0xF000) != 0xC000 || (socketMode and 0x1FF) != 384) return false
        val permissions =
            runCatching { Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS) }.getOrNull()
                ?: return false
        val ownerOnly = setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE)
        if (permissions != ownerOnly) return false
        val socketUid = (socketAttrs["uid"] as? Number)?.toLong() ?: return false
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

    private fun deliverViaCli(
        targetPid: Long,
        payload: NexusDroidInteropPayload,
    ): NexusDroidInteropResult {
        val request = requestFor(targetPid, payload)
        val encoded = (json.encodeToString(Request.serializer(), request) + "\n").toByteArray(Charsets.UTF_8)
        val userUid =
            runCatching {
                (
                    Files.getAttribute(
                        Path.of(System.getProperty("user.home")),
                        "unix:uid",
                        LinkOption.NOFOLLOW_LINKS,
                    ) as Number
                ).toLong()
            }.getOrNull()
        val binary =
            listOf("~/.local/bin/nexus-droid", "/opt/homebrew/bin/nexus-droid", "/usr/local/bin/nexus-droid")
                .map {
                    if (it.startsWith(
                            "~/",
                        )
                    ) {
                        Path.of(System.getProperty("user.home"), it.substring(2))
                    } else {
                        Path.of(it)
                    }
                }.firstOrNull { candidate ->
                    runCatching {
                        Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS) &&
                            !Files.isSymbolicLink(candidate) &&
                            Files.isExecutable(candidate) &&
                            (
                                (
                                    Files.getAttribute(
                                        candidate,
                                        "unix:uid",
                                        LinkOption.NOFOLLOW_LINKS,
                                    ) as Number
                                ).toLong() ==
                                    userUid ||
                                    (
                                        Files.getAttribute(
                                            candidate,
                                            "unix:uid",
                                            LinkOption.NOFOLLOW_LINKS,
                                        ) as Number
                                    ).toLong() ==
                                    0L
                            ) &&
                            (
                                (
                                    Files.getAttribute(
                                        candidate,
                                        "unix:mode",
                                        LinkOption.NOFOLLOW_LINKS,
                                    ) as Number
                                ).toInt() and
                                    18
                            ) ==
                            0
                    }.getOrDefault(false)
                } ?: return NexusDroidInteropResult.FALLBACK
        return runCatching {
            val process =
                ProcessBuilder(binary.toString(), "interop-deliver", "--pid", targetPid.toString(), "--stdin-json")
                    .redirectErrorStream(false)
                    .start()
            process.outputStream.use {
                it.write(encoded)
                it.flush()
            }
            if (!process.waitFor(5, TimeUnit.SECONDS)) {
                process.destroyForcibly()
                return@runCatching NexusDroidInteropResult.FALLBACK
            }
            val stdout =
                process.inputStream
                    .bufferedReader(Charsets.UTF_8)
                    .readText()
                    .take(64 * 1024)
            val status =
                runCatching {
                    json
                        .parseToJsonElement(
                            stdout,
                        ).jsonObject["status"]
                        ?.jsonPrimitive
                        ?.content
                }.getOrNull()
            if (process.exitValue() == 0 &&
                status.equals("delivered", ignoreCase = true)
            ) {
                NexusDroidInteropResult.DELIVERED
            } else {
                NexusDroidInteropResult.FALLBACK
            }
        }.getOrDefault(NexusDroidInteropResult.FALLBACK)
    }
}

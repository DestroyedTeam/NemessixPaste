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
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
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
        val fileUris = filePaths.map { Path.of(it).toUri().toString() }.toSet()
        val filenames = filePaths.map { File(it).name }.toSet()
        val explicitComposite =
            items.any {
                it.extraInfo?.containsKey(CompositeClipboardService.COMPOSITE_DOCUMENT_V1) ==
                    true
            }
        val textValues =
            rawText.filterNot { candidate ->
                if (explicitComposite) return@filterNot false
                val lines = candidate.lines().map(String::trim).filter(String::isNotEmpty)
                lines.isNotEmpty() &&
                    lines.all { line ->
                        line in filenames ||
                            line in filePaths ||
                            line in fileUris
                    }
            }
        val text = textValues.joinToString("\n").ifEmpty { null }
        val hasImages = imagePaths.isNotEmpty()
        val hasRegularFiles = regularFilePaths.isNotEmpty()
        val kind =
            when {
                text != null && (filePaths.isNotEmpty() || explicitComposite) -> "composite"
                text != null -> "text"
                hasImages && !hasRegularFiles -> "image"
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
        val status =
            com.sun.jna.ptr
                .IntByReference(3)
        val nativeResponse =
            runCatching {
                MacosApi.getString(
                    MacosApi.INSTANCE.deliverNexusDroidInteropV1(socketPath.toString(), requestJson, status),
                )
            }.getOrNull()
        if (status.value == 0 && nativeResponse != null) {
            val nativeStatus = statusFrom(nativeResponse)
            return if (nativeStatus.equals("delivered", ignoreCase = true)) {
                NexusDroidInteropResult.DELIVERED
            } else {
                NexusDroidInteropResult.FALLBACK
            }
        }
        if (status.value == 1) {
            return deliverViaCli(targetPid, payload)
        }
        return NexusDroidInteropResult.FALLBACK
    }

    internal fun deliverAt(
        path: Path,
        targetPid: Long,
        payload: NexusDroidInteropPayload,
    ): NexusDroidInteropResult {
        val request = requestFor(targetPid, payload)
        val status =
            com.sun.jna.ptr
                .IntByReference(3)
        val response =
            runCatching {
                MacosApi.getString(
                    MacosApi.INSTANCE.deliverNexusDroidInteropV1(
                        path.toString(),
                        json.encodeToString(Request.serializer(), request),
                        status,
                    ),
                )
            }.getOrNull()
        return if (status.value == 0 &&
            response != null &&
            statusFrom(response).equals("delivered", ignoreCase = true)
        ) {
            NexusDroidInteropResult.DELIVERED
        } else {
            NexusDroidInteropResult.FALLBACK
        }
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
                            0 &&
                            candidate.parent?.let { parent ->
                                runCatching {
                                    (
                                        Files.getAttribute(parent, "unix:mode", LinkOption.NOFOLLOW_LINKS) as Number
                                    ).toInt() and 18
                                }.getOrDefault(18) == 0
                            } == true
                    }.getOrDefault(false)
                } ?: return NexusDroidInteropResult.FALLBACK
        return runCatching {
            val process =
                ProcessBuilder(binary.toString(), "interop-deliver", "--pid", targetPid.toString(), "--stdin-json")
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
            val executor = Executors.newSingleThreadExecutor()
            try {
                val stdoutFuture: Future<String> =
                    executor.submit<String> {
                        process.inputStream.use { input ->
                            val output = ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            var remaining = MAX_RESPONSE_BYTES
                            while (remaining > 0) {
                                val read = input.read(buffer, 0, minOf(buffer.size, remaining))
                                if (read < 0) break
                                output.write(buffer, 0, read)
                                remaining -= read
                            }
                            output.toByteArray().toString(Charsets.UTF_8)
                        }
                    }
                process.outputStream.use {
                    it.write(encoded)
                    it.flush()
                }
                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                    process.destroyForcibly()
                    stdoutFuture.cancel(true)
                    return@runCatching NexusDroidInteropResult.FALLBACK
                }
                val stdout = runCatching { stdoutFuture.get(1, TimeUnit.SECONDS) }.getOrDefault("")
                val status = statusFrom(stdout)
                if (process.exitValue() == 0 && status.equals("delivered", ignoreCase = true)) {
                    NexusDroidInteropResult.DELIVERED
                } else {
                    NexusDroidInteropResult.FALLBACK
                }
            } finally {
                executor.shutdownNow()
            }
        }.getOrDefault(NexusDroidInteropResult.FALLBACK)
    }
}

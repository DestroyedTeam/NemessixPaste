package com.destroyedteam.nemessixpaste.platform.macos

import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.composite.CompositeClipboardService
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteHtml
import com.destroyedteam.nemessixpaste.paste.item.PasteImages
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteRtf
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.PasteUrl
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import com.destroyedteam.nemessixpaste.utils.DesktopRtfUtils
import com.destroyedteam.nemessixpaste.utils.getHtmlUtils
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.swing.text.DefaultStyledDocument
import javax.swing.text.rtf.RTFEditorKit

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
    private const val GROUP_WRITE_MASK = 0b010_000
    private const val OTHER_WRITE_MASK = 0b000_010
    private const val GROUP_OR_OTHER_WRITE_MASK = GROUP_WRITE_MASK or OTHER_WRITE_MASK
    private const val MACOS_WHEEL_GID = 0L
    private const val MACOS_ADMIN_GID = 80L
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
        val directText =
            buildList {
                items.forEach { item ->
                    when (item) {
                        is PasteText -> add(item.text)
                        is PasteUrl -> add(item.url)
                        else -> Unit
                    }
                }
            }.filter(String::isNotEmpty).distinct()
        val rawText =
            if (directText.isNotEmpty()) {
                directText
            } else {
                listOfNotNull(extractRichTextFallback(items))
            }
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

    private fun extractRichTextFallback(items: List<PasteItem>): String? {
        for (item in items) {
            when (item) {
                is PasteHtml -> extractHtmlPlainText(item)?.let { return it }
                is PasteRtf -> extractRtfPlainText(item)?.let { return it }
                else -> Unit
            }
        }
        return null
    }

    private fun extractHtmlPlainText(item: PasteHtml): String? {
        val plain =
            if (NemessixCoreBridge.isAvailable) {
                NemessixCoreBridge
                    .analyzeHtml(item.html)
                    .getOrNull()
                    ?.plainText
                    ?: getHtmlUtils().getHtmlText(item.html)
            } else {
                getHtmlUtils().getHtmlText(item.html)
            }
        return plain?.takeIf(String::isNotBlank)
    }

    private fun extractRtfPlainText(item: PasteRtf): String? {
        if (item is RtfPasteItem) {
            val rtfdBytes = DesktopRtfTypePlugin.resolveRtfdBytes(item)
            if (rtfdBytes != null && NemessixCoreBridge.isAvailable) {
                NemessixCoreBridge
                    .analyzeFlatRtfd(rtfdBytes)
                    .getOrNull()
                    ?.plainText
                    ?.takeIf(String::isNotBlank)
                    ?.let { return it }
            }
            val rtfBytes = DesktopRtfTypePlugin.resolveTransportBytes(item)
            if (NemessixCoreBridge.isAvailable) {
                NemessixCoreBridge
                    .analyzeRtf(rtfBytes)
                    .getOrNull()
                    ?.plainText
                    ?.takeIf(String::isNotBlank)
                    ?.let { return it }
            }
            return extractRtfPlainTextViaSharedUtils(rtfBytes)
        }
        val rtfBytes = item.rtf.encodeToByteArray()
        if (NemessixCoreBridge.isAvailable) {
            NemessixCoreBridge
                .analyzeRtf(rtfBytes)
                .getOrNull()
                ?.plainText
                ?.takeIf(String::isNotBlank)
                ?.let { return it }
        }
        return extractRtfPlainTextViaSharedUtils(rtfBytes)
    }

    internal fun extractRtfPlainTextViaSharedUtils(rtfBytes: ByteArray): String? {
        DesktopRtfUtils.nativeTextExtractor?.invoke(rtfBytes)?.let { nativeText ->
            return nativeText.takeIf(String::isNotBlank)
        }
        val swingText =
            runCatching {
                val doc = DefaultStyledDocument()
                RTFEditorKit().read(ByteArrayInputStream(rtfBytes), doc, 0)
                doc.getText(0, doc.length)
            }.getOrNull() ?: return null
        return swingText.removeSuffix("\n").takeIf(String::isNotBlank)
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

    internal fun defaultCliCandidates(userHome: Path = Path.of(System.getProperty("user.home"))): List<Path> =
        listOf(
            userHome.resolve(".local/bin/nexus-droid"),
            Path.of("/opt/homebrew/bin/nexus-droid"),
            Path.of("/usr/local/bin/nexus-droid"),
            Path.of("/Applications/Nexus Droid.app/Contents/Resources/bin/nexus-droid"),
        )

    internal fun defaultTrustedCliPrefixes(userHome: Path = Path.of(System.getProperty("user.home"))): List<Path> =
        listOf(
            Path.of("/Applications/Nexus Droid.app"),
            userHome.resolve("Applications/Nexus Droid.app"),
            userHome.resolve(".local"),
            Path.of("/opt/homebrew"),
            Path.of("/usr/local"),
        )

    internal fun resolveVerifiedCliBinary(
        candidates: List<Path> = defaultCliCandidates(),
        trustedPrefixes: List<Path> = defaultTrustedCliPrefixes(),
        userHome: Path = Path.of(System.getProperty("user.home")),
    ): Path? {
        val userUid = readUnixUid(userHome)
        val canonicalTrustedPrefixes =
            trustedPrefixes.mapNotNull { prefix ->
                runCatching { prefix.toRealPath() }.getOrNull()
            }
        if (canonicalTrustedPrefixes.isEmpty()) return null

        return candidates.firstNotNullOfOrNull { candidate ->
            verifyCliCandidate(
                candidate = candidate,
                canonicalTrustedPrefixes = canonicalTrustedPrefixes,
                userUid = userUid,
            )
        }
    }

    private fun verifyCliCandidate(
        candidate: Path,
        canonicalTrustedPrefixes: List<Path>,
        userUid: Long?,
    ): Path? =
        runCatching {
            if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) return null
            if (!isTrustedUnixOwner(candidate, userUid)) return null
            val candidateParent = candidate.parent ?: return null
            if (!isTrustedSecureDirectory(candidateParent, userUid)) return null

            val realPath = candidate.toRealPath()
            if (!Files.isRegularFile(realPath, LinkOption.NOFOLLOW_LINKS)) return null
            if (Files.isSymbolicLink(realPath)) return null
            if (!Files.isExecutable(realPath)) return null
            if (!isTrustedUnixOwner(realPath, userUid)) return null
            if (!isNotGroupOrWorldWritable(realPath)) return null
            val realParent = realPath.parent ?: return null
            if (!isTrustedSecureDirectory(realParent, userUid)) return null
            val withinTrustedPrefix =
                canonicalTrustedPrefixes.any { prefix ->
                    realPath != prefix && realPath.startsWith(prefix)
                }
            if (!withinTrustedPrefix) return null
            realPath
        }.getOrNull()

    private fun readUnixUid(path: Path): Long? =
        runCatching {
            (Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS) as Number).toLong()
        }.getOrNull()

    private fun readUnixGid(path: Path): Long? =
        runCatching {
            (Files.getAttribute(path, "unix:gid", LinkOption.NOFOLLOW_LINKS) as Number).toLong()
        }.getOrNull()

    private fun isTrustedUnixOwner(
        path: Path,
        userUid: Long?,
    ): Boolean {
        val uid = readUnixUid(path) ?: return false
        return uid == 0L || (userUid != null && uid == userUid)
    }

    private fun isNotGroupOrWorldWritable(path: Path): Boolean =
        runCatching {
            val mode = (Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS) as Number).toInt()
            (mode and GROUP_OR_OTHER_WRITE_MASK) == 0
        }.getOrDefault(false)

    internal fun isTrustedDirectoryModeAndGid(
        mode: Int,
        gid: Long?,
    ): Boolean {
        if ((mode and OTHER_WRITE_MASK) != 0) return false
        if ((mode and GROUP_WRITE_MASK) != 0) {
            return gid == MACOS_WHEEL_GID || gid == MACOS_ADMIN_GID
        }
        return true
    }

    private fun isTrustedSecureDirectory(
        dir: Path,
        userUid: Long?,
    ): Boolean {
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return false
        if (!isTrustedUnixOwner(dir, userUid)) return false
        val mode =
            runCatching {
                (Files.getAttribute(dir, "unix:mode", LinkOption.NOFOLLOW_LINKS) as Number).toInt()
            }.getOrNull() ?: return false
        return isTrustedDirectoryModeAndGid(mode, readUnixGid(dir))
    }

    internal fun deliverViaCli(
        targetPid: Long,
        payload: NexusDroidInteropPayload,
        candidates: List<Path> = defaultCliCandidates(),
        trustedPrefixes: List<Path> = defaultTrustedCliPrefixes(),
        userHome: Path = Path.of(System.getProperty("user.home")),
    ): NexusDroidInteropResult {
        val binary =
            resolveVerifiedCliBinary(
                candidates = candidates,
                trustedPrefixes = trustedPrefixes,
                userHome = userHome,
            ) ?: return NexusDroidInteropResult.FALLBACK
        val request = requestFor(targetPid, payload)
        val encoded = (json.encodeToString(Request.serializer(), request) + "\n").toByteArray(Charsets.UTF_8)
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

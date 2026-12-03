package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.platform.linux.LinuxClipboardTargetPolicy
import com.destroyedteam.nemessixpaste.platform.linux.api.X11ClipboardReader
import io.github.oshai.kotlinlogging.KotlinLogging
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap

/**
 * Lightweight [Transferable] backed by bytes already read directly from X11
 * via [X11ClipboardReader] (ICCCM `INCR` up to 64 MiB), bypassing OpenJDK's
 * `sun.awt.X11.XSelection` entirely for pure-image clipboard items so AWT can
 * neither truncate at 4 MB nor wedge the clipboard owner mid-`INCR`.
 */
internal class LinuxDirectBytesTransferable(
    mimeType: String,
    private val bytes: ByteArray,
) : Transferable {

    private val flavor = LinuxClipboardTargetPolicy.createCanonicalImageInputStreamFlavor(mimeType)

    override fun getTransferDataFlavors(): Array<DataFlavor> = arrayOf(flavor)

    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = this.flavor.equals(flavor)

    override fun getTransferData(flavor: DataFlavor): Any {
        if (!isDataFlavorSupported(flavor)) {
            throw UnsupportedFlavorException(flavor)
        }
        return ByteArrayInputStream(bytes)
    }
}

/**
 * Pure in-memory [Transferable] built directly from an allowlisted
 * [X11ClipboardReader.AllowlistedClipboardSnapshot] without ever touching
 * OpenJDK AWT's `systemClipboard.getContents(null)`.
 *
 * Because AWT's `ClipboardTransferable` eagerly fetches every X11 `TARGETS`
 * atom in its constructor, bypassing it completely eliminates:
 *  - Qt6/Wayland stalls on unknown custom MIME targets,
 *  - Qt6's 12-format `image/...` transcode explosion,
 *  - GNOME Files ephemeral `application/vnd.portal.*` token reads, and
 *  - Firefox ESR `\uXXXX`-escaped bare `text/plain` reads.
 */
internal class LinuxDirectSnapshotTransferable(
    snapshot: X11ClipboardReader.AllowlistedClipboardSnapshot,
) : Transferable {

    private val flavorData = LinkedHashMap<DataFlavor, () -> Any>()

    init {
        if (snapshot.files.isNotEmpty()) {
            val filesCopy = snapshot.files.toList()
            flavorData[DataFlavor.javaFileListFlavor] = { filesCopy }
        }
        if (snapshot.imageMime != null && snapshot.imageBytes != null) {
            val imageFlavor = LinuxClipboardTargetPolicy.createCanonicalImageInputStreamFlavor(snapshot.imageMime)
            val bytes = snapshot.imageBytes
            flavorData[imageFlavor] = { ByteArrayInputStream(bytes) }
        }
        snapshot.htmlBytes?.let { htmlBytes ->
            val knownCharset =
                htmlBytes.charsetName?.let { name ->
                    runCatching { Charset.forName(name) }.getOrNull()
                }
            val decodedHtml = HtmlClipboardDecoder.decode(htmlBytes.bytes, knownCharset)
            val htmlFlavor = DataFlavor("text/html; class=java.lang.String", "text/html")
            flavorData[htmlFlavor] = { decodedHtml }
        }
        if (snapshot.rtfMime != null && snapshot.rtfBytes != null) {
            val normalizedRtf = LinuxClipboardTargetPolicy.baseMimeType(snapshot.rtfMime)
            val rtfFlavor = DataFlavor("$normalizedRtf; class=java.io.InputStream", normalizedRtf)
            val bytes = snapshot.rtfBytes
            flavorData[rtfFlavor] = { ByteArrayInputStream(bytes) }
        }
        snapshot.plainText?.let { text ->
            flavorData[DataFlavor.stringFlavor] = { text }
        }
    }

    override fun getTransferDataFlavors(): Array<DataFlavor> = flavorData.keys.toTypedArray()

    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = flavorData.keys.any { it.equals(flavor) }

    override fun getTransferData(flavor: DataFlavor): Any {
        val entry = flavorData.entries.firstOrNull { it.key.equals(flavor) } ?: throw UnsupportedFlavorException(flavor)
        return entry.value.invoke()
    }
}

/**
 * Wraps an AWT clipboard [Transferable] on Linux to enforce empirical clipboard
 * hardening and recover payloads broken by OpenJDK's X11 `INCR` handling:
 *  1. Strict MIME allowlist + ephemeral XDG Portal token exclusion
 *     (`application/vnd.portal.files`, `application/vnd.portal.filetransfer`),
 *     preventing unknown custom targets from stalling Qt6/Wayland owners or
 *     leaking single-use portal handles.
 *  2. Single canonical `image/...` flavor selection by priority
 *     (`image/png > image/jpeg > image/webp > image/tiff > image/bmp`),
 *     avoiding Qt6's 12-format image explosion (`xpm`/`ppm`/`bmp`/etc.).
 *  3. Recovery from OpenJDK's `sun.awt.X11.XSelection.MAX_LENGTH` (4,000,000-byte)
 *     truncation and `"INCR data is missed."` [IOException]s.
 *  4. Zero-roundtrip serving of [preloadedTargets] captured cleanly before AWT
 *     touches the clipboard owner.
 *
 * Normal payloads below [TRUNCATION_PROBE_THRESHOLD_BYTES] with no preloaded
 * target incur zero extra X11 round-trips.
 */
internal class LinuxLargePayloadTransferable(
    private val delegate: Transferable,
    preloadedTargets: Map<String, ByteArray> = emptyMap(),
    private val rawTargetReader: (String) -> ByteArray? = X11ClipboardReader::readClipboardTarget,
) : Transferable {

    private val recoveredTargets =
        ConcurrentHashMap<String, ByteArray>().apply {
            preloadedTargets.forEach { (key, value) ->
                val base = LinuxClipboardTargetPolicy.baseMimeType(key)
                val canonical = if (base == "image/jpg") "image/jpeg" else base
                if (LinuxClipboardTargetPolicy.isAllowedX11Target(canonical)) {
                    put(canonical, value)
                }
            }
        }

    private val allowedFlavors: List<DataFlavor> by lazy {
        LinuxClipboardTargetPolicy.filterTransferableFlavors(
            delegateFlavors = delegate.transferDataFlavors,
            preloadedImageMimes = recoveredTargets.keys,
        )
    }

    override fun getTransferDataFlavors(): Array<DataFlavor> = allowedFlavors.toTypedArray()

    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = allowedFlavors.any { it.equals(flavor) }

    override fun getTransferData(flavor: DataFlavor): Any {
        if (!isDataFlavorSupported(flavor)) {
            throw UnsupportedFlavorException(flavor)
        }
        val rawMimeType = LinuxClipboardTargetPolicy.flavorBaseMime(flavor)
        val mimeType = if (rawMimeType == "image/jpg") "image/jpeg" else rawMimeType
        if (InputStream::class.java.isAssignableFrom(flavor.representationClass)) {
            recoveredTargets[mimeType]?.let { preloaded ->
                return ByteArrayInputStream(preloaded)
            }
        }
        val data =
            try {
                delegate.getTransferData(flavor)
            } catch (e: IOException) {
                recoverAfterIoFailure(flavor, mimeType, e)?.let { return it }
                throw e
            }
        if (data is InputStream && mimeType in RECOVERABLE_STREAM_MIMES) {
            val awtBytes = data.use { it.readBytes() }
            if (awtBytes.size < TRUNCATION_PROBE_THRESHOLD_BYTES) {
                return ByteArrayInputStream(awtBytes)
            }
            val recovered = recoverTarget(mimeType)
            if (recovered != null && recovered.size > awtBytes.size) {
                logger.info {
                    "Recovered X11 truncated '$mimeType' payload via INCR: " +
                        "awtBytes=${awtBytes.size} fullBytes=${recovered.size}"
                }
                return ByteArrayInputStream(recovered)
            }
            return ByteArrayInputStream(awtBytes)
        }
        if (data is String && isPlainTextStringFlavor(flavor)) {
            val utf8Bytes = data.encodeToByteArray()
            if (utf8Bytes.size >= TRUNCATION_PROBE_THRESHOLD_BYTES) {
                val recovered = recoverPlainTextTarget()
                if (recovered != null && recovered.size > utf8Bytes.size) {
                    logger.info {
                        "Recovered X11 truncated plain text via INCR: " +
                            "awtBytes=${utf8Bytes.size} fullBytes=${recovered.size}"
                    }
                    return recovered.toString(Charsets.UTF_8)
                }
            }
        }
        return data
    }

    private fun recoverAfterIoFailure(
        flavor: DataFlavor,
        mimeType: String,
        cause: IOException,
    ): Any? {
        if (mimeType in RECOVERABLE_STREAM_MIMES &&
            InputStream::class.java.isAssignableFrom(flavor.representationClass)
        ) {
            val recovered = recoverTarget(mimeType)
            if (recovered != null) {
                logger.info {
                    "Recovered failed X11 AWT '$mimeType' transfer (${cause.message}) " +
                        "via direct INCR: fullBytes=${recovered.size}"
                }
                return ByteArrayInputStream(recovered)
            }
        }
        if (isPlainTextStringFlavor(flavor)) {
            val recovered = recoverPlainTextTarget()
            if (recovered != null) {
                logger.info {
                    "Recovered failed X11 AWT plain-text transfer (${cause.message}) " +
                        "via direct INCR: fullBytes=${recovered.size}"
                }
                return recovered.toString(Charsets.UTF_8)
            }
        }
        return null
    }

    private fun isPlainTextStringFlavor(flavor: DataFlavor): Boolean =
        flavor.representationClass == String::class.java &&
            (flavor == DataFlavor.stringFlavor || (flavor.primaryType == "text" && flavor.subType == "plain"))

    private fun recoverPlainTextTarget(): ByteArray? =
        recoverTarget("UTF8_STRING")
            ?: recoverTarget("text/plain;charset=utf-8")
            ?: recoverTarget("text/plain")

    private fun recoverTarget(targetName: String): ByteArray? {
        if (!LinuxClipboardTargetPolicy.isAllowedX11Target(targetName)) {
            return null
        }
        return recoveredTargets[targetName] ?: rawTargetReader(targetName)?.also { recoveredTargets[targetName] = it }
    }

    companion object {
        private val logger = KotlinLogging.logger {}

        // OpenJDK sun.awt.X11.XSelection.MAX_LENGTH is 1,000,000 32-bit units
        // (4,000,000 bytes). Probe slightly below 4,000,000 to catch exact-cap
        // truncation with zero overhead on normal payloads.
        internal const val TRUNCATION_PROBE_THRESHOLD_BYTES = 3_990_000

        private val RECOVERABLE_STREAM_MIMES =
            setOf(
                "image/png",
                "image/jpeg",
                "image/webp",
                "image/tiff",
                "image/bmp",
                "text/rtf",
                "application/rtf",
            )
    }
}

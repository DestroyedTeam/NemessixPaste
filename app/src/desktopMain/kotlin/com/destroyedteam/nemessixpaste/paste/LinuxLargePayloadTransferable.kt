package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.platform.linux.api.X11ClipboardReader
import io.github.oshai.kotlinlogging.KotlinLogging
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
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

    private val flavor = DataFlavor("$mimeType; class=java.io.InputStream", mimeType)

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
 * Wraps an AWT clipboard [Transferable] on Linux to recover payloads broken by
 * OpenJDK's X11 `INCR` handling:
 *  1. Silent truncation at OpenJDK's hardcoded `sun.awt.X11.XSelection.MAX_LENGTH`
 *     (`1,000,000` 32-bit units = `4,000,000` bytes).
 *  2. Failed AWT `INCR` reads that throw `IOException` (such as
 *     `"INCR data is missed."`) from `ClipboardTransferable.getTransferData`.
 *  3. Pre-captured lossless target bytes ([preloadedTargets]) read cleanly
 *     before AWT touches the clipboard owner (preventing AWT from wedging
 *     single-transfer owners like `xclip` on >4 MiB `INCR` payloads).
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
            preloadedTargets.forEach { (key, value) -> put(key.lowercase(), value) }
        }

    override fun getTransferDataFlavors(): Array<DataFlavor> = delegate.transferDataFlavors

    override fun isDataFlavorSupported(flavor: DataFlavor): Boolean = delegate.isDataFlavorSupported(flavor)

    override fun getTransferData(flavor: DataFlavor): Any {
        val mimeType = "${flavor.primaryType}/${flavor.subType}".lowercase()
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

    private fun recoverTarget(targetName: String): ByteArray? =
        recoveredTargets[targetName] ?: rawTargetReader(targetName)?.also { recoveredTargets[targetName] = it }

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
                "image/tiff",
                "image/gif",
                "image/bmp",
                "text/rtf",
                "application/rtf",
            )
    }
}

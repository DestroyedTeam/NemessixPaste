package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.SystemFlavorMap
import java.awt.datatransfer.Transferable
import java.io.File
import java.net.URI

/** Native binary formats must be frozen before the queued collector touches AWT's point-sized image. */
internal class MacosNativeTransferable(
    private val delegate: Transferable,
    private val image: ByteArray? = null,
    private val imageFlavor: DataFlavor = PNG_FLAVOR,
    private val rtfd: ByteArray? = null,
    private val rtfdText: String? = null,
    private val html: ByteArray? = null,
    private val files: List<File>? = null,
) : Transferable {
    private val flavors =
        buildList {
            delegate.transferDataFlavors.forEach { flavor ->
                // AWT may expose only the 1x image even on a Retina screen. Do not collect this
                // lossy alternate alongside the authoritative PNG/TIFF from that same generation.
                if (image != null && flavor.primaryType == "image") return@forEach
                if (rtfd != null && flavor.isMimeTypeEqual("text/rtf")) return@forEach
                if (html != null && flavor.isMimeTypeEqual("text/html")) return@forEach
                if (files != null && flavor == DataFlavor.javaFileListFlavor) return@forEach
                add(flavor)
            }
            if (image != null) add(imageFlavor)
            if (rtfd != null) add(RTFD_FLAVOR)
            if (html != null) add(HTML_FLAVOR)
            if (files != null) add(DataFlavor.javaFileListFlavor)
            if (rtfdText != null && none { it == DataFlavor.stringFlavor }) add(DataFlavor.stringFlavor)
        }.distinct().toTypedArray()

    override fun getTransferDataFlavors(): Array<DataFlavor> = flavors.copyOf()

    override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor in flavors

    internal fun isFrozenImage(flavor: DataFlavor): Boolean = image != null && flavor == imageFlavor

    override fun getTransferData(flavor: DataFlavor): Any =
        when {
            image != null && flavor == imageFlavor -> image.inputStream()
            rtfd != null && flavor == RTFD_FLAVOR -> rtfd.inputStream()
            html != null && flavor == HTML_FLAVOR -> html.inputStream()
            files != null && flavor == DataFlavor.javaFileListFlavor -> files.toList()
            rtfdText != null && flavor == DataFlavor.stringFlavor -> rtfdText
            else -> delegate.getTransferData(flavor)
        }

    companion object {
        const val RTFD_ID = "application/x-nemessixpaste-rtfd"
        const val NATIVE_RTFD = "com.apple.flat-rtfd"
        const val HTML_ID = "application/x-nemessixpaste-html"
        const val NATIVE_FILE_URLS = "com.destroyedteam.nemessixpaste.file-urls-v1"
        val HTML_FLAVOR = DataFlavor("$HTML_ID;class=java.io.InputStream", HTML_ID)
        val RTFD_FLAVOR = DataFlavor("$RTFD_ID;class=java.io.InputStream", RTFD_ID)
        val PNG_FLAVOR = DataFlavor("image/png;class=java.io.InputStream", "image/png")
        val TIFF_FLAVOR = DataFlavor("image/tiff;class=java.io.InputStream", "image/tiff")

        /** Process-local mapping, not a global setting or a private dynamic UTI understood only by Java. */
        fun registerNativeFormats() {
            val map = SystemFlavorMap.getDefaultFlavorMap() as SystemFlavorMap
            map.setNativesForFlavor(RTFD_FLAVOR, arrayOf(NATIVE_RTFD))
            map.setFlavorsForNative(NATIVE_RTFD, arrayOf(RTFD_FLAVOR))
            map.setNativesForFlavor(PNG_FLAVOR, arrayOf("PNG"))
            // An application/* stream bypasses AWT text EOL/terminator conversion while
            // still publishing AppKit's normal HTML type, not a Java-only dynamic UTI.
            map.setNativesForFlavor(HTML_FLAVOR, arrayOf("HTML"))
            // OpenJDK's imageToPlatformBytes returns TIFF for every Image target. Do not
            // advertise those TIFF bytes as PNG/JPEG. Our explicit PNG stream carries PNG.
            map.setNativesForFlavor(DataFlavor.imageFlavor, arrayOf("TIFF"))
        }

        fun capture(
            delegate: Transferable,
            expectedChangeCount: Int,
        ): Transferable {
            fun binary(type: String): ByteArray? {
                val size = IntByReference()
                val ptr = MacosApi.INSTANCE.copyPasteboardBinary(expectedChangeCount, type, size)
                check(size.value >= 0) { "Native clipboard snapshot rejected ($type, status=${size.value})" }
                return ptr?.let {
                    try {
                        it.getByteArray(0, size.value)
                    } finally {
                        Native.free(Pointer.nativeValue(it))
                    }
                }
            }
            val png = binary("public.png")
            val tiff = if (png == null) binary("public.tiff") else null
            val rtfd = binary(NATIVE_RTFD)
            val html = binary("public.html")
            val files =
                binary(NATIVE_FILE_URLS)?.let { bytes ->
                    Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonArray.map { entry ->
                        val uri = URI(entry.jsonPrimitive.content)
                        require(
                            uri.scheme.equals("file", ignoreCase = true) && uri.query == null && uri.fragment == null,
                        )
                        require(uri.host.isNullOrEmpty() || uri.host.equals("localhost", ignoreCase = true))
                        require(!uri.path.isNullOrEmpty() && '\u0000' !in uri.path)
                        File(uri.path)
                    }
                }
            val plain = if (rtfd != null) binary("public.utf8-plain-text")?.toString(Charsets.UTF_8) else null
            val remote = IntByReference()
            val own = IntByReference()
            check(MacosApi.INSTANCE.getPasteboardChangeCount(expectedChangeCount, remote, own) == expectedChangeCount) {
                "Clipboard changed while freezing native representations"
            }
            return if (png != null || tiff != null || rtfd != null || html != null || files != null) {
                MacosNativeTransferable(
                    delegate,
                    png ?: tiff,
                    if (png !=
                        null
                    ) {
                        PNG_FLAVOR
                    } else {
                        TIFF_FLAVOR
                    },
                    rtfd,
                    plain,
                    html,
                    files,
                )
            } else {
                delegate
            }
        }
    }
}

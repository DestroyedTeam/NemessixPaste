package com.destroyedteam.nemessixpaste.platform.linux

import com.destroyedteam.nemessixpaste.paste.LinuxDirectBytesTransferable
import com.destroyedteam.nemessixpaste.paste.LinuxDirectSnapshotTransferable
import com.destroyedteam.nemessixpaste.paste.LinuxLargePayloadTransferable
import com.destroyedteam.nemessixpaste.paste.LinuxPasteboardService
import com.destroyedteam.nemessixpaste.paste.LocalOnlyFlavor
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavors
import com.destroyedteam.nemessixpaste.platform.linux.api.X11ClipboardReader
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LinuxClipboardHardeningTest {

    @Test
    fun `Qt6 12-format image explosion selects ONLY ONE canonical image by strict priority`() {
        val qt6Targets =
            listOf(
                "image/xpm",
                "image/xbm",
                "image/ppm",
                "image/pgm",
                "image/pbm",
                "image/jpg",
                "image/jpeg",
                "image/jfif",
                "image/ico",
                "image/cur",
                "image/bmp",
                "image/png",
                "application/x-telegram-internal-stall",
                "application/x-wechat-lazy-stall",
                "application/x-td-field",
                "application/x-qt-windows-mime;value=\"WeChat_RichEdit_Format\"",
                "application/x-qt-image",
                "text/plain;charset=utf-8",
                "text/html",
                "text/plain",
            )

        assertEquals(
            "image/png" to "image/png",
            LinuxClipboardTargetPolicy.selectPreferredImageAtom(qt6Targets),
        )

        val filtered = LinuxClipboardTargetPolicy.filterAllowedTargets(qt6Targets)
        val imageTargets = filtered.filter { it.startsWith("image/") }
        assertEquals(listOf("image/png"), imageTargets)
        assertTrue("text/plain;charset=utf-8" in filtered)
        assertTrue("text/html" in filtered)
        assertTrue("text/plain" in filtered)
        assertFalse(filtered.any { it.startsWith("application/x-telegram") })
        assertFalse(filtered.any { it.startsWith("application/x-wechat") })
        assertFalse(filtered.any { it.startsWith("application/x-qt") })
        assertFalse(filtered.any { it == "application/x-td-field" })
    }

    @Test
    fun `canonical image priority strictly follows png over jpeg over webp over tiff over bmp`() {
        val jpegCase = listOf("image/bmp", "image/tiff", "image/webp", "image/jpeg", "image/xpm")
        assertEquals(
            "image/jpeg" to "image/jpeg",
            LinuxClipboardTargetPolicy.selectPreferredImageAtom(jpegCase),
        )

        val jpgAliasCase = listOf("image/bmp", "image/webp", "image/jpg", "image/ppm")
        assertEquals(
            "image/jpeg" to "image/jpg",
            LinuxClipboardTargetPolicy.selectPreferredImageAtom(jpgAliasCase),
        )

        val webpCase = listOf("image/bmp", "image/tiff", "image/webp", "image/ico")
        assertEquals(
            "image/webp" to "image/webp",
            LinuxClipboardTargetPolicy.selectPreferredImageAtom(webpCase),
        )

        val tiffCase = listOf("image/bmp", "image/tiff", "image/xpm")
        assertEquals(
            "image/tiff" to "image/tiff",
            LinuxClipboardTargetPolicy.selectPreferredImageAtom(tiffCase),
        )

        val bmpCase = listOf("image/xpm", "image/ppm", "image/bmp", "application/x-qt-image")
        assertEquals(
            "image/bmp" to "image/bmp",
            LinuxClipboardTargetPolicy.selectPreferredImageAtom(bmpCase),
        )

        assertEquals(
            listOf("image/png", "image/jpeg", "image/webp", "image/tiff", "image/bmp"),
            LinuxPasteboardService.PREFERRED_DIRECT_IMAGE_TARGETS,
        )
    }

    @Test
    fun `ephemeral GNOME portal tokens are filtered out and never allowed or persisted`() {
        val nautilusTargets =
            listOf(
                "text/plain;charset=utf-8",
                "text/uri-list",
                "application/vnd.portal.files",
                "application/vnd.portal.filetransfer",
                "x-special/gnome-copied-files",
            )

        assertTrue(LinuxClipboardTargetPolicy.isEphemeralPortalTarget("application/vnd.portal.files"))
        assertTrue(LinuxClipboardTargetPolicy.isEphemeralPortalTarget("application/vnd.portal.filetransfer"))
        assertFalse(LinuxClipboardTargetPolicy.isAllowedX11Target("application/vnd.portal.files"))
        assertFalse(LinuxClipboardTargetPolicy.isAllowedX11Target("application/vnd.portal.filetransfer"))
        assertNull(X11ClipboardReader.readClipboardTarget("application/vnd.portal.files"))
        assertNull(X11ClipboardReader.readClipboardTarget("application/vnd.portal.filetransfer"))
        assertNull(X11ClipboardReader.readClipboardTarget("application/x-wechat-lazy-stall"))

        val filtered = LinuxClipboardTargetPolicy.filterAllowedTargets(nautilusTargets)
        assertEquals(
            listOf("text/plain;charset=utf-8", "text/uri-list", "x-special/gnome-copied-files"),
            filtered,
        )

        // Pure portal-only selection yields empty allowed targets so service ignores it completely.
        val portalOnly = listOf("application/vnd.portal.files", "application/vnd.portal.filetransfer")
        assertTrue(LinuxClipboardTargetPolicy.filterAllowedTargets(portalOnly).isEmpty())

        // File list + thumbnail image never preloads the thumbnail image.
        assertNull(
            LinuxClipboardTargetPolicy.selectPreferredImageAtom(nautilusTargets + "image/png"),
        )
    }

    @Test
    fun `LinuxLargePayloadTransferable blocks custom, portal, and redundant image flavors without hitting delegate`() {
        val pngFlavor = DataFlavor("image/png; class=java.io.InputStream", "image/png")
        val jpegFlavor = DataFlavor("image/jpeg; class=java.io.InputStream", "image/jpeg")
        val bmpFlavor = DataFlavor("image/bmp; class=java.io.InputStream", "image/bmp")
        val xpmFlavor = DataFlavor("image/xpm; class=java.io.InputStream", "image/xpm")
        val ppmFlavor = DataFlavor("image/ppm; class=java.io.InputStream", "image/ppm")
        val portalFilesFlavor = DataFlavor("application/vnd.portal.files; class=java.io.InputStream", "portal files")
        val portalTransferFlavor =
            DataFlavor("application/vnd.portal.filetransfer; class=java.io.InputStream", "portal transfer")
        val stalledCustomFlavor =
            DataFlavor("application/x-telegram-internal-stall; class=java.io.InputStream", "td stall")
        val qtCustomFlavor =
            DataFlavor("application/x-td-field; class=java.io.InputStream", "td field")
        val htmlFlavor = DataFlavor.selectionHtmlFlavor
        val textFlavor = DataFlavor.stringFlavor

        val expectedPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)
        val invokedFlavors = mutableListOf<DataFlavor>()

        val delegate =
            object : Transferable {
                private val flavors =
                    arrayOf(
                        xpmFlavor,
                        ppmFlavor,
                        bmpFlavor,
                        jpegFlavor,
                        pngFlavor,
                        DataFlavor.imageFlavor,
                        stalledCustomFlavor,
                        qtCustomFlavor,
                        portalFilesFlavor,
                        portalTransferFlavor,
                        htmlFlavor,
                        textFlavor,
                    )

                override fun getTransferDataFlavors(): Array<DataFlavor> = flavors

                override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor in flavors

                override fun getTransferData(flavor: DataFlavor): Any {
                    invokedFlavors.add(flavor)
                    return when (flavor) {
                        stalledCustomFlavor, qtCustomFlavor -> error("Stalled custom target must never be read!")
                        portalFilesFlavor, portalTransferFlavor -> error("Ephemeral portal token must never be read!")
                        xpmFlavor, ppmFlavor, bmpFlavor, jpegFlavor, DataFlavor.imageFlavor ->
                            error("Redundant image flavor must never be read when image/png won!")
                        pngFlavor -> ByteArrayInputStream(expectedPng)
                        htmlFlavor -> "<p>Qt6 Mixed</p>"
                        textFlavor -> "Qt6 Mixed"
                        else -> throw UnsupportedFlavorException(flavor)
                    }
                }
            }

        val wrapped =
            LinuxLargePayloadTransferable(
                delegate = delegate,
                preloadedTargets = mapOf("image/png" to expectedPng),
                rawTargetReader = { error("Should not call X11 reader for preloaded/blocked flavors") },
            )

        val exposed = wrapped.transferDataFlavors.toList()
        assertEquals(listOf(pngFlavor, htmlFlavor, textFlavor), exposed)

        assertTrue(wrapped.isDataFlavorSupported(pngFlavor))
        assertTrue(wrapped.isDataFlavorSupported(htmlFlavor))
        assertTrue(wrapped.isDataFlavorSupported(textFlavor))
        assertFalse(wrapped.isDataFlavorSupported(jpegFlavor))
        assertFalse(wrapped.isDataFlavorSupported(bmpFlavor))
        assertFalse(wrapped.isDataFlavorSupported(xpmFlavor))
        assertFalse(wrapped.isDataFlavorSupported(ppmFlavor))
        assertFalse(wrapped.isDataFlavorSupported(DataFlavor.imageFlavor))
        assertFalse(wrapped.isDataFlavorSupported(stalledCustomFlavor))
        assertFalse(wrapped.isDataFlavorSupported(qtCustomFlavor))
        assertFalse(wrapped.isDataFlavorSupported(portalFilesFlavor))
        assertFalse(wrapped.isDataFlavorSupported(portalTransferFlavor))

        // Blocked flavors reject immediately without touching delegate.
        assertFailsWith<UnsupportedFlavorException> { wrapped.getTransferData(stalledCustomFlavor) }
        assertFailsWith<UnsupportedFlavorException> { wrapped.getTransferData(portalFilesFlavor) }
        assertFailsWith<UnsupportedFlavorException> { wrapped.getTransferData(portalTransferFlavor) }
        assertFailsWith<UnsupportedFlavorException> { wrapped.getTransferData(xpmFlavor) }
        assertFailsWith<UnsupportedFlavorException> { wrapped.getTransferData(bmpFlavor) }

        // Preloaded PNG serves directly without hitting delegate; text & HTML work cleanly.
        val actualPng = assertIs<InputStream>(wrapped.getTransferData(pngFlavor)).use { it.readBytes() }
        assertContentEquals(expectedPng, actualPng)
        assertEquals("<p>Qt6 Mixed</p>", wrapped.getTransferData(htmlFlavor))
        assertEquals("Qt6 Mixed", wrapped.getTransferData(textFlavor))
        assertEquals(listOf(htmlFlavor, textFlavor), invokedFlavors)
    }

    @Test
    fun `LinuxLargePayloadTransferable keeps LocalOnly, RTF, and Nautilus files while dropping portal tokens`() {
        val rtfFlavor = DataFlavor("text/rtf; class=java.io.InputStream", "text/rtf")
        val appRtfFlavor = DataFlavor("application/rtf; class=java.io.InputStream", "application/rtf")
        val portalFilesFlavor = DataFlavor("application/vnd.portal.files; class=java.io.InputStream", "portal files")
        val loInternalFlavor =
            DataFlavor("application/x-libreoffice-internal-id-9999; class=java.io.InputStream", "lo internal")
        val files = listOf(File("/tmp/readme note.txt"))

        val delegate =
            object : Transferable {
                private val flavors =
                    arrayOf(
                        LocalOnlyFlavor,
                        DataFlavor.javaFileListFlavor,
                        PasteDataFlavors.URI_LIST_STRING_FLAVOR,
                        PasteDataFlavors.GNOME_COPIED_FILES_FLAVOR,
                        rtfFlavor,
                        appRtfFlavor,
                        portalFilesFlavor,
                        loInternalFlavor,
                    )

                override fun getTransferDataFlavors(): Array<DataFlavor> = flavors

                override fun isDataFlavorSupported(flavor: DataFlavor?): Boolean = flavor in flavors

                override fun getTransferData(flavor: DataFlavor): Any =
                    when (flavor) {
                        LocalOnlyFlavor -> true
                        DataFlavor.javaFileListFlavor -> files
                        else -> ByteArrayInputStream(ByteArray(0))
                    }
            }

        val wrapped = LinuxLargePayloadTransferable(delegate)
        val exposed = wrapped.transferDataFlavors.toList()
        assertTrue(LocalOnlyFlavor in exposed)
        assertTrue(DataFlavor.javaFileListFlavor in exposed)
        assertTrue(PasteDataFlavors.URI_LIST_STRING_FLAVOR in exposed)
        assertTrue(PasteDataFlavors.GNOME_COPIED_FILES_FLAVOR in exposed)
        assertTrue(rtfFlavor in exposed)
        assertTrue(appRtfFlavor in exposed)
        assertFalse(portalFilesFlavor in exposed)
        assertFalse(loInternalFlavor in exposed)
    }

    @Test
    fun `pure image detection handles Qt6 custom targets and direct transferable maps webp and bmp`() {
        val qt6PureImageTargets =
            listOf(
                "image/xpm",
                "image/ppm",
                "image/bmp",
                "image/png",
                "application/x-qt-image",
                "application/x-td-field",
                "application/x-wechat-lazy-stall",
            )
        assertTrue(LinuxPasteboardService.isPureImageSelection(qt6PureImageTargets))
        assertFalse(LinuxPasteboardService.isPureImageSelection(qt6PureImageTargets + "text/html"))
        assertFalse(LinuxPasteboardService.isPureImageSelection(qt6PureImageTargets + "text/uri-list"))

        val webpDirect = LinuxDirectBytesTransferable("image/webp", byteArrayOf(0x52, 0x49, 0x46, 0x46))
        val webpFlavor = webpDirect.transferDataFlavors.single()
        assertEquals("image/webp", "${webpFlavor.primaryType}/${webpFlavor.subType}")
        assertEquals("image", webpFlavor.humanPresentableName)

        val bmpDirect = LinuxDirectBytesTransferable("image/bmp", byteArrayOf(0x42, 0x4D))
        val bmpFlavor = bmpDirect.transferDataFlavors.single()
        assertEquals("image/bmp", "${bmpFlavor.primaryType}/${bmpFlavor.subType}")
        assertEquals("image", bmpFlavor.humanPresentableName)
    }

    @Test
    fun `X11ClipboardReader SelectionNotify target matcher rejects cross-contaminated stale replies`() {
        assertTrue(
            X11ClipboardReader.isMatchingSelectionNotify(
                eventSelection = 100L,
                eventTarget = 200L,
                expectedSelection = 100L,
                expectedTarget = 200L,
            ),
        )
        assertFalse(
            X11ClipboardReader.isMatchingSelectionNotify(
                eventSelection = 100L,
                eventTarget = 199L,
                expectedSelection = 100L,
                expectedTarget = 200L,
            ),
        )
        assertFalse(
            X11ClipboardReader.isMatchingSelectionNotify(
                eventSelection = 99L,
                eventTarget = 200L,
                expectedSelection = 100L,
                expectedTarget = 200L,
            ),
        )
        assertFalse(
            X11ClipboardReader.isMatchingSelectionNotify(
                eventSelection = null,
                eventTarget = 200L,
                expectedSelection = 100L,
                expectedTarget = 200L,
            ),
        )
    }

    @Test
    fun `plain text priority prefers UTF-8 over Firefox ASCII-escaped text plain and parses Nautilus URIs`() {
        val firefoxTargets =
            listOf(
                "text/x-moz-url-priv",
                "text/plain",
                "STRING",
                "TEXT",
                "COMPOUND_TEXT",
                "UTF8_STRING",
                "text/plain;charset=utf-8",
                "text/html",
            )
        assertEquals(
            "text/plain;charset=utf-8",
            LinuxClipboardTargetPolicy.selectPreferredPlainTextAtom(firefoxTargets),
        )
        assertEquals(
            "UTF8_STRING",
            LinuxClipboardTargetPolicy.selectPreferredPlainTextAtom(listOf("STRING", "text/plain", "UTF8_STRING")),
        )

        val uriBytes =
            "file:///tmp/readme%20note.txt\r\nfile:///tmp/%E6%B5%8B%E8%AF%95%2001.md"
                .encodeToByteArray()
        val parsed = LinuxClipboardTargetPolicy.parseFileListTarget("text/uri-list", uriBytes)
        assertEquals(
            listOf(File("/tmp/readme note.txt"), File("/tmp/测试 01.md")),
            parsed,
        )

        val gnomeBytes =
            "copy\nfile:///tmp/readme%20note.txt\nfile:///tmp/shot.png"
                .encodeToByteArray()
        val gnomeParsed =
            LinuxClipboardTargetPolicy.parseFileListTarget("x-special/gnome-copied-files", gnomeBytes)
        assertEquals(
            listOf(File("/tmp/readme note.txt"), File("/tmp/shot.png")),
            gnomeParsed,
        )
    }

    @Test
    fun `LinuxDirectSnapshotTransferable exposes canonical flavors without touching AWT`() {
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A)
        val rtfBytes = "{\\rtf1\\ansi Hello}".encodeToByteArray()
        val snapshot =
            X11ClipboardReader.AllowlistedClipboardSnapshot(
                imageMime = "image/png",
                imageBytes = pngBytes,
                htmlBytes = X11ClipboardReader.HtmlBytes("<p>中文</p>".encodeToByteArray(), "UTF-8"),
                rtfMime = "text/rtf",
                rtfBytes = rtfBytes,
                plainText = "中文内容",
            )
        val direct = LinuxDirectSnapshotTransferable(snapshot)
        val flavors = direct.transferDataFlavors.toList()
        assertEquals(4, flavors.size)
        assertEquals(
            listOf("image/png", "text/html", "text/rtf", "Unicode String"),
            flavors.map { it.humanPresentableName },
        )
        val readPng = assertIs<InputStream>(direct.getTransferData(flavors[0])).use { it.readBytes() }
        assertContentEquals(pngBytes, readPng)
        assertEquals("<p>中文</p>", direct.getTransferData(flavors[1]))
        val readRtf = assertIs<InputStream>(direct.getTransferData(flavors[2])).use { it.readBytes() }
        assertContentEquals(rtfBytes, readRtf)
        assertEquals("中文内容", direct.getTransferData(DataFlavor.stringFlavor))
    }

    @Test
    fun `isLocalOnlyTarget recognizes OpenJDK JAVA_DATAFLAVOR encoded X11 atom and bare MIME`() {
        assertTrue(
            LinuxClipboardTargetPolicy.isLocalOnlyTarget(
                "JAVA_DATAFLAVOR:application/x-local-only-flavor; class=java.lang.Boolean",
            ),
        )
        assertTrue(
            LinuxClipboardTargetPolicy.isLocalOnlyTarget(
                "java_dataflavor:application/x-local-only-flavor;class=java.lang.Boolean",
            ),
        )
        assertTrue(
            LinuxClipboardTargetPolicy.isLocalOnlyTarget("application/x-local-only-flavor"),
        )
        assertTrue(
            LinuxClipboardTargetPolicy.isLocalOnlyTarget(
                "application/x-local-only-flavor; class=java.lang.Boolean",
            ),
        )
        assertFalse(LinuxClipboardTargetPolicy.isLocalOnlyTarget("UTF8_STRING"))
        assertFalse(LinuxClipboardTargetPolicy.isLocalOnlyTarget("text/html;charset=UTF-8"))
        assertFalse(
            LinuxClipboardTargetPolicy.isLocalOnlyTarget(
                "JAVA_DATAFLAVOR:application/x-java-serialized-object; class=java.lang.String",
            ),
        )
    }
}

package com.destroyedteam.nemessixpaste.core.nativecore

import com.destroyedteam.nemessixpaste.presist.DirFileInfoTree
import com.destroyedteam.nemessixpaste.presist.SingleFileInfoTree
import com.destroyedteam.nemessixpaste.utils.DesktopFileUtils
import com.destroyedteam.nemessixpaste.utils.DesktopRtfUtils
import com.destroyedteam.nemessixpaste.utils.HtmlUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import okio.Path.Companion.toOkioPath
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.Properties
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class NemessixCoreV2OffloadTest {

    private val codecsUtils = getCodecsUtils()

    @Test
    fun `raw byte pointer FFI analyzes RTF and flat-RTFD with CJK, color, pictures, and fused Big Bang`() {
        assertTrue(NemessixCoreBridge.isAvailable)

        val pngBytes = createSyntheticPngBytes(width = 64, height = 32)
        val hexPng = pngBytes.joinToString("") { "%02x".format(it) }
        val rtfBytes =
            (
                "{\\rtf1\\ansi{\\colortbl;\\red240\\green245\\blue250;}" +
                    "\\cb1 Hello \\u20320?\\u22909? https://nemessix.dev " +
                    "{\\pict\\pngblip $hexPng}}"
            ).encodeToByteArray()

        val analyzed =
            NemessixCoreBridge
                .analyzeRtf(
                    rtfBytes = rtfBytes,
                    options =
                        RtfAnalyzeOptions(
                            includePictures = true,
                            includeBackgroundColor = true,
                            includeSearchTokens = true,
                            bigBangMaxChars = 256,
                        ),
                ).getOrThrow()

        assertTrue(analyzed.plainText.contains("Hello 你好"))
        assertTrue(analyzed.plainText.contains("https://nemessix.dev"))
        assertEquals(0xFFF0F5FA.toInt(), analyzed.backgroundArgb)
        assertEquals(1, analyzed.pictures.size)
        assertEquals("png", analyzed.pictures[0].extension)
        assertEquals(pngBytes.size, analyzed.pictures[0].sizeBytes)
        assertNotNull(analyzed.searchTokens)
        assertTrue(analyzed.bigBang?.tokens?.any { it.entityKind == EntityKind.URL } == true)

        // Shared DesktopRtfUtils hook accelerates via Rust without Swing RTFEditorKit
        NemessixCoreBridge.installSharedAccelerators()
        assertNotNull(DesktopRtfUtils.nativeTextExtractor)
        assertTrue(DesktopRtfUtils.getText(rtfBytes)?.contains("你好") == true)
    }

    @Test
    fun `streaming HTML analysis, color, sanitize, and charset decode match desktop contracts`() {
        assertTrue(NemessixCoreBridge.isAvailable)

        val hugeAttr = "A".repeat(128 * 1024)
        val html =
            "<html><head><title>Ignored</title><style>body{}</style></head>" +
                "<body style=\"background-color: #112233;\">" +
                "<img src=\"data:image/png;base64,$hugeAttr\"/>" +
                "<div style=\"text-indent: 2em; mso-text-indent: 1em; color: red;\">Line1<br>Line2</div>" +
                "<script>secret()</script><span hidden>secret2</span></body></html>"

        val bounded =
            NemessixCoreBridge
                .analyzeHtml(
                    html = html,
                    options =
                        HtmlAnalyzeOptions(
                            maxPlainChars = 5,
                            includeBackgroundColor = true,
                            bigBangMaxChars = 64,
                        ),
                ).getOrThrow()
        assertEquals(0xFF112233.toInt(), bounded.backgroundArgb)
        assertEquals("Line1", bounded.plainText.trim())
        assertTrue(bounded.totalPlainChars > 5)
        assertTrue(bounded.truncated)

        val sanitized = NemessixCoreBridge.sanitizeHtmlRichText(html).getOrThrow()
        assertFalse(sanitized.contains("text-indent: 2em"))
        assertTrue(sanitized.contains("mso-text-indent: 1em"))
        assertTrue(sanitized.contains("color: red"))

        // Verify shared HtmlUtils hooks accelerate cleanly
        NemessixCoreBridge.installSharedAccelerators()
        assertEquals(
            "a\tb\nc\td",
            HtmlUtils.getPlainTextForPaste("<table><tr><td>a</td><td>b</td></tr><tr><td>c</td><td>d</td></tr></table>"),
        )

        // Verify Big5 statistical charset decoding in Rust (without icu4j!)
        val big5Text = "<html><body><p>繁體中文內容偵測測試，這是一段較長的文字以便編碼偵測器判斷。</p></body></html>"
        val decoded =
            NemessixCoreBridge
                .decodeHtmlBytes(big5Text.toByteArray(Charset.forName("Big5")))
                .getOrThrow()
        assertEquals(big5Text, decoded.text)
    }

    @Test
    fun `streaming Rust MurmurHash3, FileInfoTree, and total size limit match Kotlin bit-for-bit`() {
        assertTrue(NemessixCoreBridge.isAvailable)

        val tempDir = Files.createTempDirectory("nemessix-v2-hash").toFile()
        try {
            val subDir = File(tempDir, "nested").apply { mkdirs() }
            val emptyDir = File(tempDir, "empty").apply { mkdirs() }
            val fileA = File(tempDir, "a.txt").apply { writeBytes("test".encodeToByteArray()) }
            val fileB = File(subDir, "b.bin").apply { writeBytes(ByteArray(1025) { (it * 31).toByte() }) }
            val emptyFile = File(subDir, "empty.bin").apply { writeBytes(ByteArray(0)) }

            val rustHash = NemessixCoreBridge.hashFile(fileA.absolutePath, emptyReturnsEmpty = false).getOrThrow()
            assertEquals("2e9715792ae84f8c71471d75ace36b46", rustHash.hash)
            assertEquals(4L, rustHash.sizeBytes)

            val rustFileB = NemessixCoreBridge.hashFile(fileB.absolutePath, emptyReturnsEmpty = false).getOrThrow()
            assertEquals(codecsUtils.hash(fileB.readBytes()), rustFileB.hash)

            // FileUtils mode (emptyDirHashName=true, emptyFileEmptyHash=false)
            val rustTree =
                NemessixCoreBridge
                    .buildFileInfoTree(
                        path = tempDir.absolutePath,
                        emptyDirHashName = true,
                        emptyFileEmptyHash = false,
                        followSymlinks = true,
                    ).getOrThrow()
            assertIs<DirFileInfoTree>(rustTree)

            // Temporarily bypass native hook to compare exact Kotlin FileUtils tree parity
            val prevBuilder = DesktopFileUtils.nativeFileInfoTreeBuilder
            val prevHasher = DesktopFileUtils.nativeFileHasher
            val kotlinTree =
                try {
                    DesktopFileUtils.nativeFileInfoTreeBuilder = null
                    DesktopFileUtils.nativeFileHasher = null
                    DesktopFileUtils.getFileInfoTree(tempDir.toOkioPath())
                } finally {
                    DesktopFileUtils.nativeFileInfoTreeBuilder = prevBuilder
                    DesktopFileUtils.nativeFileHasher = prevHasher
                }

            assertEquals(kotlinTree.size, rustTree.size)
            assertEquals(kotlinTree.hash, rustTree.hash)
            assertEquals(kotlinTree.getCount(), rustTree.getCount())

            // SubItem/Composite mode (emptyDirHashName=false, emptyFileEmptyHash=true)
            val emptyTree =
                NemessixCoreBridge
                    .buildFileInfoTree(
                        path = emptyDir.absolutePath,
                        emptyDirHashName = false,
                        emptyFileEmptyHash = true,
                    ).getOrThrow()
            assertEquals("", emptyTree.hash)

            val emptyFileTree =
                NemessixCoreBridge
                    .buildFileInfoTree(
                        path = emptyFile.absolutePath,
                        emptyDirHashName = false,
                        emptyFileEmptyHash = true,
                    ).getOrThrow()
            assertIs<SingleFileInfoTree>(emptyFileTree)
            assertEquals("", emptyFileTree.hash)

            val total =
                NemessixCoreBridge
                    .calculateTotalSizeWithLimit(listOf(tempDir.absolutePath), limit = 10_000L)
                    .getOrThrow()
            assertEquals(1029L, total)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun `Rust image header probe and thumbnail generator preserve exact dimensions and metadata`() {
        assertTrue(NemessixCoreBridge.isAvailable)

        val tempDir = Files.createTempDirectory("nemessix-v2-media").toFile()
        try {
            val srcPng = File(tempDir, "landscape.png")
            srcPng.writeBytes(createSyntheticPngBytes(width = 600, height = 400))

            val probed = NemessixCoreBridge.probeImageFile(srcPng.absolutePath).getOrThrow()
            assertEquals(600, probed.width)
            assertEquals(400, probed.height)
            assertEquals("png", probed.format)
            assertEquals("image/png", probed.mimeType)
            assertEquals(srcPng.length(), probed.fileSizeBytes)

            val thumbFile = File(tempDir, "thumb_landscape.png")
            val metaFile = File(tempDir, "meta_landscape.properties")
            val thumbRes =
                NemessixCoreBridge
                    .generateThumbnail(
                        sourcePath = srcPng.absolutePath,
                        destPath = thumbFile.absolutePath,
                        metaPath = metaFile.absolutePath,
                        targetShortSide = 200,
                    ).getOrThrow()

            assertEquals(600, thumbRes.originalWidth)
            assertEquals(400, thumbRes.originalHeight)
            assertEquals(300, thumbRes.thumbnailWidth)
            assertEquals(200, thumbRes.thumbnailHeight)
            assertTrue(thumbFile.isFile)

            val probedThumb = NemessixCoreBridge.probeImageFile(thumbFile.absolutePath).getOrThrow()
            assertEquals(300, probedThumb.width)
            assertEquals(200, probedThumb.height)

            val props = Properties().apply { metaFile.inputStream().use { load(it) } }
            assertEquals("600 x 400", props.getProperty("dimensions"))
            assertEquals(srcPng.length().toString(), props.getProperty("size"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun createSyntheticPngBytes(
        width: Int,
        height: Int,
    ): ByteArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        val g = image.createGraphics()
        g.color = Color(0x33, 0x66, 0x99, 0xFF)
        g.fillRect(0, 0, width, height)
        g.dispose()
        val out = java.io.ByteArrayOutputStream()
        ImageIO.write(image, "png", out)
        return out.toByteArray()
    }
}

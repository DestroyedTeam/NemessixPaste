package com.destroyedteam.nemessixpaste.ui.paste.side.preview

import androidx.compose.ui.unit.IntSize
import com.destroyedteam.nemessixpaste.image.ImageHandler
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import java.awt.image.BufferedImage
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SidePreviewCachesTest {

    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    @Test
    fun `rich preview cache hits by content identity and misses after hash changes`() =
        runTest {
            val first = createRtfPasteItem(rtf = "cache-fixture-a-8f086e")
            val changed = createRtfPasteItem(rtf = "cache-fixture-b-8f086e")
            val reader = mockk<PasteItemReader>()
            every { reader.getText(any()) } answers
                { firstArg<com.destroyedteam.nemessixpaste.paste.item.PasteItem>().hash }

            val firstResult = SidePreviewCaches.getRichTextPreview(first, reader)
            val cachedResult = SidePreviewCaches.getRichTextPreview(first, reader)
            val changedResult = SidePreviewCaches.getRichTextPreview(changed, reader)

            assertEquals(firstResult, cachedResult)
            assertFalse(firstResult == changedResult)
            verify(exactly = 1) { reader.getText(first) }
            verify(exactly = 1) { reader.getText(changed) }
            verify(exactly = 0) { reader.getPreviewHtml(any()) }
        }

    @Test
    fun `HTML preview decodes entities once and retains code whitespace without mutating payload`() =
        runTest {
            val html = "<pre>    code\tA\n\ntrailing  &nbsp;&amp;nbsp; &lt;tag&gt; 中文</pre>"
            val item = createHtmlPasteItem(html = html)
            val reader = mockk<PasteItemReader>()
            val preview = SidePreviewCaches.getRichTextPreview(item, reader)
            val expected = "    code\tA\n\ntrailing  \u00a0&nbsp; <tag> 中文"

            assertEquals(expected, preview.previewText)
            assertEquals(expected.length, preview.charCount)
            assertEquals(html, item.html)
            assertEquals(preview, SidePreviewCaches.getRichTextPreview(item, reader))
            verify(exactly = 0) { reader.getText(any()) }
        }

    @Test
    fun `HTML preview remains bounded and does not include script content`() =
        runTest {
            val item = createHtmlPasteItem(html = "<script>not a preview</script><pre>${"x".repeat(5000)}</pre>")
            val preview = SidePreviewCaches.getRichTextPreview(item, mockk())

            assertEquals(4096, preview.previewText.length)
            assertEquals(5000, preview.charCount)
            assertEquals("x".repeat(4096), preview.previewText)
        }

    @Test
    fun `richTextPreviewWeight counts only bounded plain preview string`() {
        val preview = RichTextPreview(charCount = 7, previewText = "<b>abc</b>")

        assertEquals(10, richTextPreviewWeight(preview))
    }

    @Test
    fun `richTextPreviewWeight has minimum weight for empty derived preview`() {
        val preview = RichTextPreview(charCount = 0, previewText = "")

        assertEquals(1, richTextPreviewWeight(preview))
    }

    @Test
    fun `url shelf preview only uses an already cached render`() {
        assertTrue(shouldUseCachedUrlPreview(cachedFileExists = true))
        assertFalse(shouldUseCachedUrlPreview(cachedFileExists = false))
    }

    @Test
    fun `animated preview plays only when selected visible attentive and not scrolling`() {
        assertTrue(
            shouldPlayAnimatedPreview(
                isSearchWindowVisible = true,
                isScrolling = false,
                isCurrentItemVisible = true,
            ),
        )

        assertFalse(
            shouldPlayAnimatedPreview(
                isSearchWindowVisible = false,
                isScrolling = false,
                isCurrentItemVisible = true,
            ),
        )
        assertFalse(
            shouldPlayAnimatedPreview(
                isSearchWindowVisible = true,
                isScrolling = true,
                isCurrentItemVisible = true,
            ),
        )
        assertFalse(
            shouldPlayAnimatedPreview(
                isSearchWindowVisible = true,
                isScrolling = false,
                isCurrentItemVisible = false,
            ),
        )
        assertFalse(
            shouldPlayAnimatedPreview(
                isSearchWindowVisible = true,
                isScrolling = false,
                isCurrentItemVisible = true,
                isSelected = false,
            ),
        )
        assertFalse(
            shouldPlayAnimatedPreview(
                isSearchWindowVisible = true,
                isScrolling = false,
                isCurrentItemVisible = true,
                isReducedMotion = true,
            ),
        )
    }

    @Test
    fun `all visible rich and media previews render without selection even while scrolling`() {
        listOf(
            com.destroyedteam.nemessixpaste.paste.PasteType.URL_TYPE,
            com.destroyedteam.nemessixpaste.paste.PasteType.HTML_TYPE,
            com.destroyedteam.nemessixpaste.paste.PasteType.RTF_TYPE,
            com.destroyedteam.nemessixpaste.paste.PasteType.IMAGE_TYPE,
            com.destroyedteam.nemessixpaste.paste.PasteType.FILE_TYPE,
        ).forEach { type ->
            assertTrue(shouldComposeExpensiveSidePreview(type, true, false, true, true))
            assertFalse(shouldComposeExpensiveSidePreview(type, false, false, true, true))
            assertTrue(shouldComposeExpensiveSidePreview(type, true, true, true, true))
            assertFalse(shouldComposeExpensiveSidePreview(type, true, false, false, true))
            assertTrue(shouldComposeExpensiveSidePreview(type, true, false, true, false))
        }

        assertTrue(
            shouldComposeExpensiveSidePreview(
                com.destroyedteam.nemessixpaste.paste.PasteType.TEXT_TYPE,
                isSearchWindowVisible = false,
                isScrolling = true,
                isCurrentItemVisible = false,
                isSelected = false,
            ),
        )
    }

    @Test
    fun `animated preview compose and decoder start gates are stricter than play gate`() {
        assertTrue(
            shouldComposeAnimatedPreview(
                isSearchWindowVisible = true,
                isCurrentItemVisible = true,
            ),
        )
        assertFalse(
            shouldComposeAnimatedPreview(
                isSearchWindowVisible = true,
                isCurrentItemVisible = false,
            ),
        )

        assertTrue(
            shouldStartAnimatedDecoder(
                isSearchWindowVisible = true,
                isScrolling = false,
                isCurrentItemVisible = true,
                isSelected = true,
                isReducedMotion = false,
            ),
        )
        assertFalse(
            shouldStartAnimatedDecoder(
                isSearchWindowVisible = true,
                isScrolling = true,
                isCurrentItemVisible = true,
                isSelected = true,
                isReducedMotion = false,
            ),
        )
        assertFalse(
            shouldStartAnimatedDecoder(
                isSearchWindowVisible = true,
                isScrolling = false,
                isCurrentItemVisible = true,
                isSelected = false,
                isReducedMotion = false,
            ),
        )
        assertFalse(
            shouldStartAnimatedDecoder(
                isSearchWindowVisible = true,
                isScrolling = false,
                isCurrentItemVisible = true,
                isSelected = true,
                isReducedMotion = true,
            ),
        )
    }

    @Test
    fun `image metadata cache key includes path size and mtime`() {
        val path = "/tmp/image.png".toPath()
        val requestKey = ImagePreviewMetadataRequestKey(path, pasteHash = "content-a", pasteSize = 10L)

        val first =
            imagePreviewMetadataCacheKey(
                requestKey = requestKey,
                fileSize = 10L,
                lastModifiedAtMillis = 100L,
            )
        val same =
            imagePreviewMetadataCacheKey(
                requestKey = requestKey,
                fileSize = 10L,
                lastModifiedAtMillis = 100L,
            )
        val changedSize =
            imagePreviewMetadataCacheKey(
                requestKey = requestKey,
                fileSize = 11L,
                lastModifiedAtMillis = 100L,
            )
        val changedMtime =
            imagePreviewMetadataCacheKey(
                requestKey = requestKey,
                fileSize = 10L,
                lastModifiedAtMillis = 101L,
            )
        val changedContent =
            imagePreviewMetadataCacheKey(
                requestKey = requestKey.copy(pasteHash = "content-b"),
                fileSize = 10L,
                lastModifiedAtMillis = 100L,
            )

        assertEquals(same, first)
        assertFalse(changedSize == first)
        assertFalse(changedMtime == first)
        assertFalse(changedContent == first)
    }

    @Test
    fun `image metadata request key follows paste content at the same path`() {
        val path = "/tmp/image.png".toPath()

        val first = ImagePreviewMetadataRequestKey(path, pasteHash = "first", pasteSize = 10L)
        val changedHash = ImagePreviewMetadataRequestKey(path, pasteHash = "second", pasteSize = 10L)
        val changedSize = ImagePreviewMetadataRequestKey(path, pasteHash = "first", pasteSize = 11L)

        assertFalse(changedHash == first)
        assertFalse(changedSize == first)
    }

    @Test
    fun `image metadata cache misses when paste content changes but file metadata is identical`() =
        runTest {
            val temporaryFile = Files.createTempFile("nemessixpaste-image-metadata-cache-", ".png")
            Files.write(temporaryFile, ByteArray(16) { it.toByte() })
            val path = temporaryFile.toString().toPath()
            val imageHandler = mockk<ImageHandler<BufferedImage>>()
            val fileUtils = getFileUtils()
            coEvery { imageHandler.readSize(path) } returnsMany
                listOf(
                    IntSize(10, 10),
                    IntSize(20, 20),
                )

            try {
                val firstRequest =
                    ImagePreviewMetadataRequestKey(
                        imagePath = path,
                        pasteHash = "first-content",
                        pasteSize = 16L,
                    )
                val changedRequest = firstRequest.copy(pasteHash = "changed-content")

                val first = SidePreviewCaches.getImageMetadata(firstRequest, imageHandler, fileUtils)
                val cached = SidePreviewCaches.getImageMetadata(firstRequest, imageHandler, fileUtils)
                val changed = SidePreviewCaches.getImageMetadata(changedRequest, imageHandler, fileUtils)

                assertEquals(IntSize(10, 10), first.intSize)
                assertEquals(first, cached)
                assertEquals(IntSize(20, 20), changed.intSize)
                coVerify(exactly = 2) { imageHandler.readSize(path) }
            } finally {
                Files.deleteIfExists(temporaryFile)
            }
        }
}

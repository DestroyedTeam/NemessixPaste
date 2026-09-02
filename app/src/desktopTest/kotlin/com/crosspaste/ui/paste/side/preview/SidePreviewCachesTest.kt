package com.crosspaste.ui.paste.side.preview

import androidx.compose.ui.unit.IntSize
import com.crosspaste.image.ImageHandler
import com.crosspaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.crosspaste.paste.item.PasteItemReader
import com.crosspaste.utils.getFileUtils
import com.crosspaste.utils.getJsonUtils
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
            val first = createHtmlPasteItem(html = "<p>cache-fixture-a-8f086e</p>")
            val changed = createHtmlPasteItem(html = "<p>cache-fixture-b-8f086e</p>")
            val reader = mockk<PasteItemReader>()
            every { reader.getText(any()) } answers { firstArg<com.crosspaste.paste.item.PasteItem>().hash }
            every { reader.getPreviewHtml(any()) } answers {
                "<span>${firstArg<com.crosspaste.paste.item.PasteItem>().hash}</span>"
            }

            val firstResult = SidePreviewCaches.getRichTextPreview(first, reader)
            val cachedResult = SidePreviewCaches.getRichTextPreview(first, reader)
            val changedResult = SidePreviewCaches.getRichTextPreview(changed, reader)

            assertEquals(firstResult, cachedResult)
            assertFalse(firstResult == changedResult)
            verify(exactly = 1) { reader.getText(first) }
            verify(exactly = 1) { reader.getPreviewHtml(first) }
            verify(exactly = 1) { reader.getText(changed) }
            verify(exactly = 1) { reader.getPreviewHtml(changed) }
        }

    @Test
    fun `richTextPreviewWeight counts only derived preview strings`() {
        val preview = RichTextPreview(charCount = 7, previewHtml = "<b>abc</b>")

        assertEquals(17, richTextPreviewWeight(preview))
    }

    @Test
    fun `richTextPreviewWeight has minimum weight for empty derived preview`() {
        val preview = RichTextPreview(charCount = 0, previewHtml = null)

        assertEquals(1, richTextPreviewWeight(preview))
    }

    @Test
    fun `animated preview plays only when search visible current item visible and not scrolling`() {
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
                isReducedMotion = true,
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
            ),
        )
        assertFalse(
            shouldStartAnimatedDecoder(
                isSearchWindowVisible = true,
                isScrolling = true,
                isCurrentItemVisible = true,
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
            val temporaryFile = Files.createTempFile("crosspaste-image-metadata-cache-", ".png")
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

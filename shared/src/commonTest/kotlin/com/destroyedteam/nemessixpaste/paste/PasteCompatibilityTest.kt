package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createHtmlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createTextPasteItem
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createUrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.FilesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.ImagesPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.utils.getJsonUtils
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PasteCompatibilityTest {
    @Suppress("unused")
    private val jsonUtils = getJsonUtils()

    @Test
    fun `HTML RTF text and Link alternate formats are one textual presentation section`() {
        val data =
            history(
                createHtmlPasteItem(html = "<p>hello</p>"),
                createTextPasteItem(text = "hello"),
                createRtfPasteItem(rtf = "{\\rtf1 hello}"),
                createUrlPasteItem(url = "https://example.invalid"),
            )
        val summary = data.contentSummary()
        assertEquals(1, summary.sectionCount)
        assertFalse(summary.isMixed)
        assertEquals(4, summary.textualFormats.size)
    }

    @Test
    fun `text image and file share one history entry but have three presentation sections`() {
        val data = history(createTextPasteItem(text = "  exact\r\n"), image(), file())
        val summary = data.contentSummary()
        assertEquals(3, summary.sectionCount)
        assertTrue(summary.isMixed)
        assertEquals(1, summary.imageCount)
        assertEquals(1, summary.fileCount)
        assertEquals(57, data.id)
    }

    @Test
    fun `repeated primary representations do not double count images or files`() {
        val image = image()
        val file = file()
        val summary = history(image, image, file, file).contentSummary()
        assertEquals(1, summary.imageCount)
        assertEquals(1, summary.fileCount)
    }

    @Test
    fun `a copied directory counts as one entry not every recursive descendant`() {
        val folder = file().copy(count = 500, relativePathList = listOf("photos"))
        assertEquals(1, history(folder).contentSummary().fileCount)
    }

    @Test
    fun `path list punctuation cannot collapse different copied entries`() {
        val single = file().copy(relativePathList = listOf("a, b"))
        val pair = file().copy(relativePathList = listOf("a", "b"))
        assertEquals(3, history(single, pair).contentSummary().fileCount)
    }

    @Test
    fun `empty textual alternates do not create a phantom text section`() {
        val summary = history(image(), createTextPasteItem(text = "")).contentSummary()
        assertEquals(1, summary.sectionCount)
        assertFalse(summary.hasTextualContent)
    }

    @Test
    fun `matching image and file identities are marked ambiguous not claimed as independent parts`() {
        val summary = history(image(), file("image-fixture")).contentSummary()
        assertTrue(summary.binaryAlternatesMayOverlap)
    }

    @Test
    fun `unknown receiver preserves all kinds and never automatically converts`() {
        val data = history(createTextPasteItem(text = "exact"), image(), file())
        val before = data.toStoredJson()
        val plan = data.assessPasteCompatibility("focus-1")
        assertEquals(PasteCompatibilityStatus.UNKNOWN, plan.status)
        assertTrue(plan.canSubmitOriginal)
        assertFalse(plan.requiresChoice)
        assertTrue(plan.plainTextAvailable)
        assertEquals(before, data.toStoredJson())
    }

    @Test
    fun `text-only receiver requires explicit choice before omitting binary components`() {
        val data = history(createTextPasteItem(text = "exact"), image(), file())
        val plan = data.assessPasteCompatibility("focus-1", textOnly())
        assertEquals(PasteCompatibilityStatus.CONFIRM_PLAIN_TEXT, plan.status)
        assertEquals(setOf(PasteContentKind.IMAGE, PasteContentKind.FILE), plan.unsupportedKinds)
        assertTrue(plan.requiresChoice)
        assertFalse(plan.canSubmitOriginal)
    }

    @Test
    fun `formatting and Link conversion is also explicit for a text-only receiver`() {
        for (primary in listOf(
            createHtmlPasteItem(html = "<b>exact</b>"),
            createUrlPasteItem(url = "custom://exact"),
        )) {
            val plan = history(primary).assessPasteCompatibility("focus-1", textOnly())
            assertEquals(PasteCompatibilityStatus.CONFIRM_PLAIN_TEXT, plan.status)
            assertTrue(plan.plainTextAvailable)
        }
    }

    @Test
    fun `image-only and HTML without textual content cannot offer a fictitious text fallback`() {
        for (primary in listOf(image(), createHtmlPasteItem(html = "<img alt='' src='https://example.invalid'>"))) {
            val plan = history(primary).assessPasteCompatibility("focus-1", textOnly())
            assertEquals(PasteCompatibilityStatus.NO_COMPATIBLE_ALTERNATIVE, plan.status)
            assertFalse(plan.canSubmitOriginal)
            assertFalse(plan.plainTextAvailable)
        }
    }

    @Test
    fun `confirmed rich receiver can retain the complete aggregate without a warning`() {
        val receiver =
            ReceiverPasteCapabilities(
                "focus-1",
                ReceiverCapabilityEvidence.RECEIVER_DECLARED,
                PasteContentKind.entries.toSet(),
            )
        val plan =
            history(
                createTextPasteItem(text = "exact"),
                image(),
                file(),
            ).assessPasteCompatibility("focus-1", receiver)
        assertEquals(PasteCompatibilityStatus.COMPATIBLE, plan.status)
        assertTrue(plan.canSubmitOriginal)
        assertFalse(plan.requiresChoice)
    }

    @Test
    fun `moving to a different input session invalidates a remembered capability`() {
        val plan = history(image()).assessPasteCompatibility("focus-2", textOnly())
        assertEquals(PasteCompatibilityStatus.UNKNOWN, plan.status)
        assertTrue(plan.canSubmitOriginal)
    }

    @Test
    fun `unknown evidence cannot smuggle an accepted format claim`() {
        assertFailsWith<IllegalArgumentException> {
            ReceiverPasteCapabilities("focus-1", ReceiverCapabilityEvidence.UNKNOWN, setOf(PasteContentKind.TEXT))
        }
    }

    @Test
    fun `loading content is not a paste-ready plan`() {
        val data = history(createTextPasteItem(text = "exact")).copy(pasteState = PasteState.LOADING)
        val plan = data.assessPasteCompatibility("focus-1", textOnly())
        assertEquals(PasteCompatibilityStatus.UNAVAILABLE, plan.status)
        assertFalse(plan.canSubmitOriginal)
    }

    private fun textOnly() =
        ReceiverPasteCapabilities("focus-1", ReceiverCapabilityEvidence.USER_CONFIRMED, setOf(PasteContentKind.TEXT))

    private fun image() =
        ImagesPasteItem(
            identifiers = listOf("image/png"),
            count = 1,
            hash = "image-fixture",
            size = 8,
            basePath = null,
            fileInfoTreeMap = emptyMap(),
            relativePathList = listOf("image.png"),
        )

    private fun file(hash: String = "file-fixture") =
        FilesPasteItem(
            identifiers = listOf("application/x-java-file-list"),
            count = 1,
            hash = hash,
            size = 8,
            basePath = null,
            fileInfoTreeMap = emptyMap(),
            relativePathList = listOf("document.txt"),
        )

    private fun history(
        primary: PasteItem,
        vararg alternatives: PasteItem,
    ) = PasteData(
        id = 57,
        appInstanceId = "compatibility-fixture",
        pasteAppearItem = primary,
        pasteCollection = PasteCollection(alternatives.toList()),
        pasteType = primary.getPasteType().type,
        size = primary.size,
        hash = primary.hash,
        pasteState = PasteState.LOADED,
    )
}

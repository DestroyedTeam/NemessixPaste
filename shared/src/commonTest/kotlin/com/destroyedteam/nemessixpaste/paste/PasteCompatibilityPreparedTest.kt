package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createColorPasteItem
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

class PasteCompatibilityPreparedTest {
    @Suppress("unused")
    private val jsonBootstrap = getJsonUtils()

    @Test
    fun `prepared overload equals legacy for every family evidence and invalid state`() {
        val inputs =
            listOf(
                history(createTextPasteItem(text = "  exact\r\n")),
                history(createTextPasteItem(text = "https://example.test/")),
                history(createUrlPasteItem(url = "https://example.test/")),
                history(createHtmlPasteItem(html = "<p>html</p>")),
                history(createHtmlPasteItem(html = "<img src='unread.png'>")),
                history(createRtfPasteItem(rtf = "{\\rtf1 untouched}")),
                history(createRtfPasteItem(rtf = "{\\rtf1 untouched}"), createTextPasteItem(text = "plain")),
                history(
                    ImagesPasteItem(
                        identifiers = listOf(),
                        hash = "img",
                        size = 2,
                        count = 1,
                        basePath = "/fixture",
                        relativePathList = listOf("x.png"),
                        fileInfoTreeMap = emptyMap(),
                    ),
                ),
                history(
                    FilesPasteItem(
                        identifiers = listOf(),
                        hash = "file",
                        size = 2,
                        count = 1,
                        basePath = "/fixture",
                        relativePathList = listOf("x.pdf"),
                        fileInfoTreeMap = emptyMap(),
                    ),
                ),
                history(createColorPasteItem(color = 0x112233)),
                history(createTextPasteItem(text = "")),
                history(createTextPasteItem(text = "x")).copy(pasteState = PasteState.LOADING),
                history(createTextPasteItem(text = "x")).copy(pasteType = PasteType.URL_TYPE.type),
                history(createTextPasteItem(text = "x")).copy(pasteAppearItem = null),
            )
        val receivers =
            listOf(
                null,
                ReceiverPasteCapabilities("session", ReceiverCapabilityEvidence.UNKNOWN, emptySet()),
                ReceiverPasteCapabilities(
                    "old",
                    ReceiverCapabilityEvidence.USER_CONFIRMED,
                    setOf(PasteContentKind.TEXT),
                ),
                ReceiverPasteCapabilities(
                    "session",
                    ReceiverCapabilityEvidence.USER_CONFIRMED,
                    setOf(PasteContentKind.TEXT),
                ),
                ReceiverPasteCapabilities(
                    "session",
                    ReceiverCapabilityEvidence.RECEIVER_DECLARED,
                    PasteContentKind.entries.toSet(),
                ),
                ReceiverPasteCapabilities("session", ReceiverCapabilityEvidence.RECEIVER_DECLARED, emptySet()),
            )
        for (data in inputs) {
            for (receiver in receivers) {
                val original = data.toStoredJson()
                val legacy = data.assessPasteCompatibility("session", receiver)
                var calls = 0
                val prepared =
                    data.assessPasteCompatibility("session", receiver) {
                        calls++
                        data.asPlainTextPaste() != null
                    }
                assertEquals(legacy, prepared)
                assertEquals(if (legacy.status == PasteCompatibilityStatus.UNAVAILABLE) 0 else 1, calls)
                assertEquals(original, data.toStoredJson())
            }
        }
    }

    @Test
    fun `one lazy conversion is reused by assessment and final publication input`() {
        val data = history(createHtmlPasteItem(html = "<p>raw</p>"), createTextPasteItem(text = " \t\r\n"))
        var conversions = 0
        val plain by lazy {
            conversions++
            data.asPlainTextPaste()
        }
        val receiver =
            ReceiverPasteCapabilities(
                "session",
                ReceiverCapabilityEvidence.USER_CONFIRMED,
                setOf(PasteContentKind.TEXT),
            )
        assertEquals(
            PasteCompatibilityStatus.CONFIRM_PLAIN_TEXT,
            data
                .assessPasteCompatibility("session", receiver) {
                    plain !=
                        null
                }.status,
        )
        assertEquals(" \t\r\n", (plain?.pasteAppearItem as com.destroyedteam.nemessixpaste.paste.item.PasteText).text)
        assertEquals(1, conversions)
    }

    private fun history(
        primary: PasteItem,
        vararg alternatives: PasteItem,
    ) = PasteData(
        id = 57,
        appInstanceId = "prepared-fixture",
        pasteAppearItem = primary,
        pasteCollection = PasteCollection(alternatives.toList()),
        pasteType = primary.getPasteType().type,
        size = primary.size,
        hash = primary.hash,
        pasteState = PasteState.LOADED,
    )
}

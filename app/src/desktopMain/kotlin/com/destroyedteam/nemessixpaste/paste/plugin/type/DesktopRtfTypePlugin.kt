package com.destroyedteam.nemessixpaste.paste.plugin.type

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.destroyedteam.nemessixpaste.core.nativecore.RtfAnalyzeOptions
import com.destroyedteam.nemessixpaste.paste.MacosNativeTransferable
import com.destroyedteam.nemessixpaste.paste.PasteCollector
import com.destroyedteam.nemessixpaste.paste.PasteDataFlavor
import com.destroyedteam.nemessixpaste.paste.PasteTransferable
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.CreatePasteItemHelper.createRtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItem.Companion.updateExtraInfo
import com.destroyedteam.nemessixpaste.paste.item.PasteItemProperties.BACKGROUND
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.toPasteDataFlavor
import com.destroyedteam.nemessixpaste.utils.DesktopRtfUtils
import com.destroyedteam.nemessixpaste.utils.HtmlColorUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import com.destroyedteam.nemessixpaste.utils.getRtfUtils
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.SystemFlavorMap
import java.io.ByteArrayOutputStream
import java.io.InputStream
import javax.swing.text.rtf.RTFEditorKit

class DesktopRtfTypePlugin : RtfTypePlugin {

    companion object {
        const val RTF_ID = "text/rtf"
        const val APPLICATION_RTF_ID = "application/rtf"

        /**
         * Lossless copy of the original clipboard bytes.
         *
         * RTF is a byte-oriented format whose `\\ansicpg` declaration controls high-byte text.
         * The existing [RtfPasteItem.rtf] field remains the legacy UTF-8-decoded String used by
         * preview/search. When that conversion is lossy, keeping the raw payload in versioned
         * metadata preserves exact paste-back bytes without changing that field or the stored-data
         * schema. Valid UTF-8 needs no duplicate because encoding the legacy String is already
         * byte-exact.
         */
        const val RAW_RTF_BASE64_V1 = "rawRtfBase64V1"
        const val RAW_RTFD_BASE64_V1 = "rawRtfdBase64V1"
        const val RTFD_PREVIEW_HASH_V1 = "rtfdPreviewHashV1"
        const val RTFD_PLAIN_V1 = "rtfdPlainV1"

        internal fun resolveRtfdBytes(pasteItem: RtfPasteItem): ByteArray? =
            runCatching {
                val info = pasteItem.extraInfo ?: return null
                val encoded = info[RAW_RTFD_BASE64_V1]?.jsonPrimitive?.contentOrNull ?: return null
                // Retained metadata must not resurrect attachments after a content edit.
                if (info[RTFD_PREVIEW_HASH_V1]?.jsonPrimitive?.contentOrNull !=
                    codecsUtils.hash(pasteItem.rtf.encodeToByteArray())
                ) {
                    return null
                }
                codecsUtils.base64Decode(encoded).takeIf {
                    it.size.toLong() == pasteItem.size && codecsUtils.hash(it) == pasteItem.hash
                }
            }.getOrNull()

        val RTF_DATA_FLAVOR =
            DataFlavor(
                "text/rtf;  class=java.io.InputStream",
                "Rich Text Format",
            )

        val APPLICATION_RTF_DATA_FLAVOR =
            DataFlavor(
                "application/rtf; class=java.io.InputStream",
                APPLICATION_RTF_ID,
            )

        internal fun isApplicationRtfRegistered(): Boolean =
            runCatching {
                val map = SystemFlavorMap.getDefaultFlavorMap() as? SystemFlavorMap ?: return false
                map.getNativesForFlavor(APPLICATION_RTF_DATA_FLAVOR).contains(APPLICATION_RTF_ID)
            }.getOrDefault(false)

        private val rtfUtils = getRtfUtils()

        private val codecsUtils = getCodecsUtils()

        private val logger = KotlinLogging.logger {}

        /**
         * Resolves the bytes used by every outbound RTF path (clipboard and temporary-file open).
         *
         * Raw capture metadata is accepted only while its byte identity still matches the item.
         * Content edits retain ordinary metadata, so falling back to UTF-8 here prevents stale raw
         * bytes from overriding an edited RTF String.
         */
        internal fun resolveTransportBytes(pasteItem: RtfPasteItem): ByteArray {
            val encoded =
                runCatching {
                    pasteItem.extraInfo
                        ?.get(RAW_RTF_BASE64_V1)
                        ?.jsonPrimitive
                        ?.contentOrNull
                }.getOrNull() ?: return pasteItem.rtf.encodeToByteArray()

            return runCatching { codecsUtils.base64Decode(encoded) }
                .onFailure { error ->
                    logger.warn(error) { "Ignoring invalid $RAW_RTF_BASE64_V1 metadata" }
                }.getOrNull()
                ?.takeIf { rawBytes ->
                    // Invalid UTF-8 bytes are decoded with the replacement character, so distinct
                    // raw streams can share a preview String. Bind metadata to raw identity too.
                    rawBytes.size.toLong() == pasteItem.size &&
                        codecsUtils.hash(rawBytes) == pasteItem.hash &&
                        rawBytes.toString(Charsets.UTF_8) == pasteItem.rtf
                } ?: pasteItem.rtf.encodeToByteArray()
        }
    }

    override fun getPasteType(): PasteType = PasteType.RTF_TYPE

    override fun getIdentifiers(): List<String> = listOf(RTF_ID, APPLICATION_RTF_ID, MacosNativeTransferable.RTFD_ID)

    override fun createPrePasteItem(
        itemIndex: Int,
        identifier: String,
        pasteTransferable: PasteTransferable,
        pasteCollector: PasteCollector,
    ) {
        createRtfPasteItem(
            identifiers = listOf(identifier),
            rtf = "",
        ).let {
            pasteCollector.preCollectItem(itemIndex, this::class, it)
        }
    }

    override suspend fun doLoadRepresentation(
        transferData: Any,
        pasteId: Long,
        itemIndex: Int,
        identity: String,
        dataFlavor: PasteDataFlavor,
        dataFlavorMap: Map<String, List<PasteDataFlavor>>,
        pasteTransferable: PasteTransferable,
        pasteCollector: PasteCollector,
    ) {
        if (identity == MacosNativeTransferable.RTFD_ID && transferData is InputStream) {
            val raw = transferData.use { it.readBytes() }
            val plain =
                runCatching {
                    pasteTransferable.getTransferData(DataFlavor.stringFlavor.toPasteDataFlavor()) as? String
                }.getOrNull()
            val kit = RTFEditorKit()
            val document = kit.createDefaultDocument()
            document.insertString(0, plain.orEmpty(), null)
            val preview =
                ByteArrayOutputStream()
                    .also {
                        kit.write(
                            it,
                            document,
                            0,
                            document.length,
                        )
                    }.toString(Charsets.UTF_8)
            pasteCollector.updateCollectItem(itemIndex, this::class) { item ->
                createRtfPasteItem(
                    identifiers = item.identifiers,
                    rtf = preview,
                    rawBytes = raw,
                    extraInfo =
                        updateExtraInfo(item.extraInfo) {
                            put(RAW_RTFD_BASE64_V1, codecsUtils.base64Encode(raw))
                            put(RTFD_PREVIEW_HASH_V1, codecsUtils.hash(preview.encodeToByteArray()))
                            plain?.let { put(RTFD_PLAIN_V1, it) }
                        },
                )
            }
            return
        }
        if (transferData is InputStream) {
            val rtfBytes = transferData.use { it.readBytes() }
            val rtf = rtfBytes.toString(Charsets.UTF_8)
            // Avoid storing the same payload twice. Besides the database cost, a 55-64 MiB
            // ASCII RTF plus its Base64 duplicate exceeds the 128 MiB WebSocket logical-message
            // limit even though it passes the configured 64 MiB non-file item limit. Raw metadata
            // is necessary only when the legacy UTF-8 String cannot recreate the original bytes.
            val rawRtfBase64 =
                if (rtfBytes.contentEquals(rtf.encodeToByteArray())) {
                    null
                } else {
                    codecsUtils.base64Encode(rtfBytes)
                }
            val background =
                if (NemessixCoreBridge.isAvailable) {
                    NemessixCoreBridge
                        .analyzeRtf(
                            rtfBytes = rtfBytes,
                            options =
                                RtfAnalyzeOptions(
                                    maxPlainChars = 0,
                                    includeBackgroundColor = true,
                                ),
                        ).getOrNull()
                        ?.backgroundArgb
                        ?.let { Color(it) }
                        ?: Color.Transparent
                } else {
                    val html = rtfUtils.rtfToHtml(rtf)
                    if (html == null) {
                        // Preview derivation must not decide whether the original clipboard payload is
                        // retained. A valid producer-specific RTF stream can exceed Swing's parser even
                        // though another application can paste it correctly.
                        logger.warn { "Failed to convert RTF to HTML for pasteId=$pasteId itemIndex=$itemIndex" }
                    }
                    html?.let(HtmlColorUtils::getBackgroundColor) ?: Color.Transparent
                }
            val update: (PasteItem) -> PasteItem = { pasteItem ->
                createRtfPasteItem(
                    identifiers = pasteItem.identifiers,
                    rtf = rtf,
                    extraInfo =
                        updateExtraInfo(
                            pasteItem.extraInfo,
                            update = {
                                put(BACKGROUND, background.toArgb())
                                rawRtfBase64?.let { put(RAW_RTF_BASE64_V1, it) }
                            },
                        ),
                    rawBytes = rtfBytes,
                )
            }
            pasteCollector.updateCollectItem(itemIndex, this::class, update)
        }
    }

    override suspend fun buildTransferable(
        pasteItem: PasteItem,
        mixedCategory: Boolean,
        map: MutableMap<PasteDataFlavor, Any>,
    ) {
        pasteItem as RtfPasteItem
        resolveRtfdBytes(pasteItem)?.let { bytes ->
            map[MacosNativeTransferable.RTFD_FLAVOR.toPasteDataFlavor()] = bytes.inputStream()
            pasteItem.extraInfo?.get(RTFD_PLAIN_V1)?.jsonPrimitive?.contentOrNull?.let { plain ->
                map.putIfAbsent(DataFlavor.stringFlavor.toPasteDataFlavor(), plain)
            }
        }
        val rawBytes = resolveTransportBytes(pasteItem)
        map[RTF_DATA_FLAVOR.toPasteDataFlavor()] = rawBytes.inputStream()
        if (isApplicationRtfRegistered()) {
            map[APPLICATION_RTF_DATA_FLAVOR.toPasteDataFlavor()] = rawBytes.inputStream()
        }
        val plainTextFlavor = DataFlavor.stringFlavor.toPasteDataFlavor()
        if (!map.containsKey(plainTextFlavor)) {
            DesktopRtfUtils.getText(rawBytes)?.let { map[plainTextFlavor] = it }
        }
    }
}

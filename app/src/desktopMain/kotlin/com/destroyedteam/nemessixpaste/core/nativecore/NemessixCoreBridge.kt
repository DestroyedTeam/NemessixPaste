package com.destroyedteam.nemessixpaste.core.nativecore

import com.sun.jna.Pointer
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator
import java.util.Base64

@Serializable
enum class ChipCategory {
    LINK_PATH,
    CODE_NUMBER,
    IDENTIFIER_EN,
    NOUN_PROPER,
    VERB,
    MODIFIER,
    FUNCTION_PUNCT,
}

@Serializable
enum class EntityKind {
    URL,
    FILE_PATH,
    EMAIL,
    IP_ADDRESS,
    UUID,
    MAC_ADDRESS,
    HEX_COLOR,
    GIT_SHA,
    ISO_DATE_TIME,
    OTP_CODE,
    TRACKING_NUMBER,
    PHONE_NUMBER,
    SEM_VER,
    CURRENCY,
    MENTION,
    HASHTAG,
    CODE_IDENTIFIER,
}

@Serializable
enum class TokenGranularity {
    WORD,
    CHAR,
}

@Serializable
enum class RejoinMode {
    SMART,
    SPACE,
    NEWLINE,
    RAW,
}

@Serializable
data class TokenizeOptions(
    val granularity: TokenGranularity = TokenGranularity.WORD,
    val subSplitIdentifiers: Boolean = false,
    val hidePunctuation: Boolean = false,
)

@Serializable
data class BigBangToken(
    val index: Int,
    val text: String,
    val byteStart: Int,
    val byteEnd: Int,
    val utf16Start: Int,
    val utf16End: Int,
    val category: ChipCategory,
    val rawTag: String,
    val entityKind: EntityKind? = null,
    val isPunctuation: Boolean = false,
)

@Serializable
data class BigBangResult(
    val tokens: List<BigBangToken>,
    val categoryCounts: Map<String, Int> = emptyMap(),
)

@Serializable
enum class CoreSubItemKind {
    IMAGE,
    VIDEO,
    AUDIO,
    DOCUMENT,
    DIRECTORY,
    LINK,
    TEXT_SNIPPET,
    OTHER,
}

@Serializable
data class RtfdAttachment(
    val id: String,
    val originalName: String,
    val displayName: String,
    val mimeType: String? = null,
    val kind: CoreSubItemKind = CoreSubItemKind.OTHER,
    val sizeBytes: Int,
    val sha256: String,
    val visualOrder: Int,
    val dataBase64: String,
)

@Serializable
data class RtfdExtractResult(
    val rtfText: String? = null,
    val attachments: List<RtfdAttachment> = emptyList(),
    val skippedSymlinks: Int = 0,
)

@Serializable
data class RtfExtractedPicture(
    val id: String,
    val displayName: String,
    val mimeType: String,
    val extension: String,
    val widthPx: Int? = null,
    val heightPx: Int? = null,
    val sizeBytes: Int,
    val sha256: String,
    val dataBase64: String,
)

@Serializable
enum class HtmlAssetSource {
    DATA_URI,
    INLINE_SVG,
    LOCAL_FILE,
    REMOTE_URL,
    HYPERLINK,
}

@Serializable
data class HtmlExtractedAsset(
    val id: String,
    val source: HtmlAssetSource,
    val displayName: String,
    val mimeType: String? = null,
    val sizeBytes: Int? = null,
    val sha256: String? = null,
    val dataBase64: String? = null,
    val localPath: String? = null,
    val remoteUrl: String? = null,
    val anchorText: String? = null,
)

@Serializable
enum class ImXmlDialect {
    WE_CHAT,
    QQ,
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("kind")
sealed interface ImRichElement {
    @Serializable
    @SerialName("TEXT")
    data class Text(
        val text: String,
    ) : ImRichElement

    @Serializable
    @SerialName("IMAGE")
    data class Image(
        @SerialName("file_path")
        val filePath: String,
    ) : ImRichElement

    @Serializable
    @SerialName("EMOJI")
    data class Emoji(
        val shortcut: String,
    ) : ImRichElement

    @Serializable
    @SerialName("MENTION")
    data class Mention(
        val display: String,
        @SerialName("user_id")
        val userId: String? = null,
    ) : ImRichElement
}

@Serializable
data class ImRichDocument(
    val dialect: ImXmlDialect,
    val elements: List<ImRichElement>,
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("type")
sealed interface CompositeBlock {
    @Serializable
    @SerialName("TEXT")
    data class Text(
        val text: String,
        @SerialName("html_fragment")
        val htmlFragment: String? = null,
    ) : CompositeBlock

    @Serializable
    @SerialName("IMAGE")
    data class Image(
        @SerialName("asset_id")
        val assetId: String,
        @SerialName("file_name")
        val fileName: String,
        @SerialName("mime_type")
        val mimeType: String,
        val width: Int? = null,
        val height: Int? = null,
        val alt: String? = null,
    ) : CompositeBlock

    @Serializable
    @SerialName("LINK")
    data class Link(
        val url: String,
        val title: String? = null,
    ) : CompositeBlock

    @Serializable
    @SerialName("FILE")
    data class File(
        @SerialName("asset_id")
        val assetId: String,
        @SerialName("file_name")
        val fileName: String,
        @SerialName("mime_type")
        val mimeType: String,
        @SerialName("size_bytes")
        val sizeBytes: Long,
    ) : CompositeBlock
}

@Serializable
data class CompositeDocument(
    val version: Int = 1,
    val title: String? = null,
    val blocks: List<CompositeBlock>,
)

@Serializable
data class CompositeContentSummary(
    val hasText: Boolean,
    val imageCount: Int,
    val fileCount: Int,
    val linkCount: Int,
    val totalBlocks: Int,
)

@Serializable
enum class TargetOs {
    MACOS,
    WINDOWS,
    LINUX,
    WEB_EXTENSION,
}

@Serializable
enum class TargetAppFamily {
    PLAIN_TERMINAL_OR_CODE,
    WE_CHAT,
    QQ_NTQQ,
    FEISHU_LARK,
    WE_COM,
    DING_TALK,
    DISCORD,
    TELEGRAM,
    SLACK,
    BROWSER_RICH_EDITOR,
    BROWSER_ATTACHMENT_SOCIAL,
    MICROSOFT_WORD,
    WPS_OFFICE,
    APPLE_NOTES_OR_PAGES,
    LIBRE_OFFICE,
    TYPORA,
    OBSIDIAN,
    FILE_MANAGER,
    GENERIC,
}

@Serializable
enum class PasteProfile {
    P1_PLAIN_TEXT,
    P2_SINGLE_IMAGE_BITMAP,
    P3_FILE_BATCH,
    P4_WEB_RICH_INLINE,
    P5_NATIVE_DOC_RICH,
    P6_SPLIT_OR_NATIVE_IM,
}

@Serializable
enum class PasteDeliveryMode {
    ATOMIC_SINGLE_PASTE,
    NATIVE_IM_XML_ATOMIC,
    SEQUENTIAL_STEPS,
    DELEGATE_TO_DESKTOP_HOST,
}

@Serializable
data class PastePlanRequest(
    val os: TargetOs,
    val appName: String? = null,
    val windowTitle: String? = null,
    val forcePlainText: Boolean = false,
    val allowNativeImXml: Boolean = true,
    val content: CompositeContentSummary,
)

@Serializable
data class PastePlan(
    val targetFamily: TargetAppFamily,
    val profile: PasteProfile,
    val deliveryMode: PasteDeliveryMode,
    val emitFlatRtfd: Boolean,
    val emitRtfPict: Boolean,
    val emitHtmlDataUri: Boolean,
    val emitBitmapImage: Boolean,
    val emitFileList: Boolean,
    val emitPlainText: Boolean,
    val emitMarkdownText: Boolean,
    val maxInlineImageBytes: Int,
    val warning: String? = null,
)

@Serializable
data class ProjectCompositeRequest(
    val document: CompositeDocument,
    val assetBytesBase64: Map<String, String> = emptyMap(),
    val assetPaths: Map<String, String> = emptyMap(),
    val maxInlineImageBytes: Int = 8 * 1024 * 1024,
    val includeFlatRtfd: Boolean = false,
    val includeRtfPict: Boolean = false,
    val includeHtmlInline: Boolean = false,
    val includeMarkdown: Boolean = false,
)

@Serializable
data class ProjectCompositeResponse(
    val plainText: String,
    val markdown: String? = null,
    val htmlInline: String? = null,
    val rtfPict: String? = null,
    val flatRtfdBase64: String? = null,
)

@Serializable
private data class FfiEnvelope<T>(
    val ok: Boolean,
    val data: T? = null,
    val error: String? = null,
)

@Serializable
private data class TokenizeRequestPayload(
    val text: String,
    val options: TokenizeOptions = TokenizeOptions(),
)

@Serializable
private data class RejoinRequestPayload(
    val originalText: String,
    val tokens: List<BigBangToken>,
    val selectedIndices: List<Int>,
    val mode: RejoinMode,
)

@Serializable
private data class RewriteHtmlRequestPayload(
    val html: String,
    val srcToDataUri: Map<String, String>,
    val maxTotalDataBytes: Int,
)

/**
 * Thread-safe Kotlin bridge into the shared Rust `nemessix-core` library.
 */
object NemessixCoreBridge {

    private val logger = KotlinLogging.logger {}

    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    val isAvailable: Boolean
        get() = NemessixCoreApi.INSTANCE != null

    private fun readAndFree(
        api: NemessixCoreApi,
        ptr: Pointer?,
    ): String? {
        val nonNull = ptr ?: return null
        return try {
            nonNull.getString(0, "UTF-8")
        } finally {
            api.nemessix_core_free_string(nonNull)
        }
    }

    private inline fun <reified T> decodeEnvelope(raw: String?): Result<T> {
        if (raw == null) return Result.failure(IllegalStateException("Null response from nemessix-core"))
        return runCatching {
            val env = json.decodeFromString<FfiEnvelope<T>>(raw)
            if (env.ok && env.data != null) {
                env.data
            } else {
                throw IllegalStateException(env.error ?: "Unknown nemessix-core error")
            }
        }
    }

    private fun requireApi(): NemessixCoreApi =
        NemessixCoreApi.INSTANCE
            ?: throw UnsatisfiedLinkError("nemessix_core native library is not loaded on classpath")

    fun version(): Result<String> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<String>(readAndFree(api, api.nemessix_core_version())).getOrThrow()
        }

    fun tokenizeBigBang(
        text: String,
        options: TokenizeOptions = TokenizeOptions(),
    ): Result<BigBangResult> =
        runCatching {
            val api = requireApi()
            val req = json.encodeToString(TokenizeRequestPayload(text, options))
            decodeEnvelope<BigBangResult>(readAndFree(api, api.nemessix_core_tokenize_big_bang(req))).getOrThrow()
        }

    fun rejoinTokens(
        originalText: String,
        tokens: List<BigBangToken>,
        selectedIndices: List<Int>,
        mode: RejoinMode = RejoinMode.SMART,
    ): Result<String> =
        runCatching {
            val api = requireApi()
            val req = json.encodeToString(RejoinRequestPayload(originalText, tokens, selectedIndices, mode))
            decodeEnvelope<String>(readAndFree(api, api.nemessix_core_rejoin_tokens(req))).getOrThrow()
        }

    fun buildSearchTokens(text: String): Result<String> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<String>(readAndFree(api, api.nemessix_core_build_search_tokens(text))).getOrThrow()
        }.onFailure { e ->
            logger.debug(e) { "nemessix-core buildSearchTokens unavailable" }
        }

    fun extractFlatRtfd(rtfdBytes: ByteArray): Result<RtfdExtractResult> =
        extractFlatRtfdBase64(Base64.getEncoder().encodeToString(rtfdBytes))

    fun extractFlatRtfdBase64(rtfdBase64: String): Result<RtfdExtractResult> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<RtfdExtractResult>(
                readAndFree(api, api.nemessix_core_extract_flat_rtfd_base64(rtfdBase64)),
            ).getOrThrow()
        }

    fun extractRtfPictures(rtfBytes: ByteArray): Result<List<RtfExtractedPicture>> =
        runCatching {
            val api = requireApi()
            val b64 = Base64.getEncoder().encodeToString(rtfBytes)
            decodeEnvelope<List<RtfExtractedPicture>>(
                readAndFree(api, api.nemessix_core_extract_rtf_picts_base64(b64)),
            ).getOrThrow()
        }

    fun extractHtmlAssets(html: String): Result<List<HtmlExtractedAsset>> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<List<HtmlExtractedAsset>>(
                readAndFree(api, api.nemessix_core_extract_html_assets(html)),
            ).getOrThrow()
        }

    fun rewriteHtmlInline(
        html: String,
        srcToDataUri: Map<String, String>,
        maxTotalDataBytes: Int = 8 * 1024 * 1024,
    ): Result<String> =
        runCatching {
            val api = requireApi()
            val req = json.encodeToString(RewriteHtmlRequestPayload(html, srcToDataUri, maxTotalDataBytes))
            decodeEnvelope<String>(readAndFree(api, api.nemessix_core_rewrite_html_inline(req))).getOrThrow()
        }

    fun parseImRichEdit(rawBytes: ByteArray): Result<ImRichDocument> =
        runCatching {
            val api = requireApi()
            val b64 = Base64.getEncoder().encodeToString(rawBytes)
            val raw = readAndFree(api, api.nemessix_core_parse_im_richedit_base64(b64))
            decodeEnvelope<ImRichDocument>(raw).getOrThrow()
        }

    fun emitImRichEditXml(doc: ImRichDocument): Result<String> =
        runCatching {
            val api = requireApi()
            val req = json.encodeToString(doc)
            decodeEnvelope<String>(readAndFree(api, api.nemessix_core_emit_im_richedit_xml(req))).getOrThrow()
        }

    fun planPaste(request: PastePlanRequest): Result<PastePlan> =
        runCatching {
            val api = requireApi()
            val req = json.encodeToString(request)
            decodeEnvelope<PastePlan>(readAndFree(api, api.nemessix_core_plan_paste(req))).getOrThrow()
        }

    fun projectComposite(request: ProjectCompositeRequest): Result<ProjectCompositeResponse> =
        runCatching {
            val api = requireApi()
            val req = json.encodeToString(request)
            decodeEnvelope<ProjectCompositeResponse>(
                readAndFree(api, api.nemessix_core_project_composite(req)),
            ).getOrThrow()
        }
}

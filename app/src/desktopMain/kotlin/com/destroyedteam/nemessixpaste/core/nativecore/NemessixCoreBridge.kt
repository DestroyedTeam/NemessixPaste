package com.destroyedteam.nemessixpaste.core.nativecore

import com.destroyedteam.nemessixpaste.presist.FileInfoTree
import com.destroyedteam.nemessixpaste.utils.DesktopFileUtils
import com.destroyedteam.nemessixpaste.utils.DesktopRtfUtils
import com.destroyedteam.nemessixpaste.utils.HtmlUtils
import com.sun.jna.Pointer
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonClassDiscriminator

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
    ANDROID_EMULATOR,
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
    NEXUS_DROID_INTEROP,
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
data class RtfAnalyzeOptions(
    val maxPlainChars: Int? = null,
    val includePictures: Boolean = false,
    val includeBackgroundColor: Boolean = false,
    val includeSearchTokens: Boolean = false,
    val bigBangMaxChars: Int? = null,
    val bigBangOptions: TokenizeOptions? = null,
)

@Serializable
data class RtfAnalyzeResult(
    val plainText: String = "",
    val totalPlainChars: Int = 0,
    val truncated: Boolean = false,
    val backgroundArgb: Int? = null,
    val pictures: List<RtfExtractedPicture> = emptyList(),
    val searchTokens: String? = null,
    val bigBang: BigBangResult? = null,
    val bigBangAnalyzedText: String? = null,
)

@Serializable
data class FlatRtfdAnalyzeResult(
    val rtfText: String? = null,
    val plainText: String = "",
    val totalPlainChars: Int = 0,
    val truncated: Boolean = false,
    val backgroundArgb: Int? = null,
    val attachments: List<RtfdAttachment> = emptyList(),
    val skippedSymlinks: Int = 0,
    val bigBang: BigBangResult? = null,
    val bigBangAnalyzedText: String? = null,
)

@Serializable
data class HtmlAnalyzeOptions(
    val maxPlainChars: Int? = null,
    val includeBackgroundColor: Boolean = false,
    val includeAssets: Boolean = false,
    val includeSearchTokens: Boolean = false,
    val bigBangMaxChars: Int? = null,
    val bigBangOptions: TokenizeOptions? = null,
)

@Serializable
data class HtmlAnalyzeResult(
    val plainText: String = "",
    val totalPlainChars: Int = 0,
    val truncated: Boolean = false,
    val backgroundArgb: Int? = null,
    val assets: List<HtmlExtractedAsset> = emptyList(),
    val searchTokens: String? = null,
    val bigBang: BigBangResult? = null,
    val bigBangAnalyzedText: String? = null,
)

@Serializable
data class DecodedHtmlResult(
    val text: String,
    val detectedCharset: String,
    val source: String,
)

@Serializable
data class FileHashResult(
    val hash: String,
    val sizeBytes: Long,
)

@Serializable
data class ImageProbeResult(
    val width: Int,
    val height: Int,
    val format: String,
    val mimeType: String,
    val fileSizeBytes: Long? = null,
)

@Serializable
data class ThumbnailResult(
    val originalWidth: Int,
    val originalHeight: Int,
    val thumbnailWidth: Int,
    val thumbnailHeight: Int,
    val fileSizeBytes: Long,
)

@Serializable
private data class FileInfoTreeRequestPayload(
    val path: String,
    val emptyDirHashName: Boolean = true,
    val emptyFileEmptyHash: Boolean = false,
    val unreadableFallbackNameSize: Boolean = false,
    val followSymlinks: Boolean = false,
)

@Serializable
private data class TotalSizeRequestPayload(
    val paths: List<String>,
    val limit: Long,
)

@Serializable
private data class ThumbnailRequestPayload(
    val sourcePath: String,
    val destPath: String,
    val metaPath: String? = null,
    val targetShortSide: Int = 200,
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

    init {
        installSharedAccelerators()
    }

    /**
     * Installs native Rust fast-paths into `shared` utilities (`DesktopRtfUtils`,
     * `DesktopFileUtils`, `HtmlUtils`) when the native core library is loaded.
     * Safe to invoke multiple times.
     */
    fun installSharedAccelerators() {
        if (!isAvailable) return
        DesktopRtfUtils.nativeTextExtractor = { bytes ->
            analyzeRtf(bytes).getOrNull()?.plainText
        }
        DesktopFileUtils.nativeFileHasher = { path ->
            hashFile(path, emptyReturnsEmpty = false).getOrNull()?.hash
        }
        DesktopFileUtils.nativeFileInfoTreeBuilder = { path ->
            buildFileInfoTree(
                path = path,
                emptyDirHashName = true,
                emptyFileEmptyHash = false,
                followSymlinks = true,
            ).getOrNull()
        }
        DesktopFileUtils.nativeTotalSizeWithLimit = { paths, limit ->
            calculateTotalSizeWithLimit(paths, limit).getOrNull()
        }
        HtmlUtils.nativePlainTextForPasteExtractor = { html ->
            analyzeHtml(html).getOrNull()?.plainText
        }
        HtmlUtils.nativeRichTextSanitizer = { html ->
            sanitizeHtmlRichText(html).getOrNull()
        }
    }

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
            ?: throw UnsatisfiedLinkError(
                buildString {
                    append("nemessix_core native library is not loaded on classpath")
                    NemessixCoreApi.LOAD_ERROR_SUMMARY?.let {
                        append(": ")
                        append(it)
                    }
                },
            )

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
        runCatching {
            val api = requireApi()
            decodeEnvelope<RtfdExtractResult>(
                readAndFree(api, api.nemessix_core_extract_flat_rtfd_bytes(rtfdBytes, rtfdBytes.size.toLong())),
            ).getOrThrow()
        }

    fun analyzeFlatRtfd(
        rtfdBytes: ByteArray,
        options: RtfAnalyzeOptions = RtfAnalyzeOptions(),
    ): Result<FlatRtfdAnalyzeResult> =
        runCatching {
            val api = requireApi()
            val optsJson = json.encodeToString(options)
            decodeEnvelope<FlatRtfdAnalyzeResult>(
                readAndFree(
                    api,
                    api.nemessix_core_analyze_flat_rtfd_bytes(rtfdBytes, rtfdBytes.size.toLong(), optsJson),
                ),
            ).getOrThrow()
        }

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
            decodeEnvelope<List<RtfExtractedPicture>>(
                readAndFree(api, api.nemessix_core_extract_rtf_picts_bytes(rtfBytes, rtfBytes.size.toLong())),
            ).getOrThrow()
        }

    fun analyzeRtf(
        rtfBytes: ByteArray,
        options: RtfAnalyzeOptions = RtfAnalyzeOptions(),
    ): Result<RtfAnalyzeResult> =
        runCatching {
            val api = requireApi()
            val optsJson = json.encodeToString(options)
            decodeEnvelope<RtfAnalyzeResult>(
                readAndFree(api, api.nemessix_core_analyze_rtf_bytes(rtfBytes, rtfBytes.size.toLong(), optsJson)),
            ).getOrThrow()
        }

    fun extractHtmlAssets(html: String): Result<List<HtmlExtractedAsset>> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<List<HtmlExtractedAsset>>(
                readAndFree(api, api.nemessix_core_extract_html_assets(html)),
            ).getOrThrow()
        }

    fun decodeHtmlBytes(
        bytes: ByteArray,
        knownCharset: String? = null,
    ): Result<DecodedHtmlResult> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<DecodedHtmlResult>(
                readAndFree(api, api.nemessix_core_decode_html_bytes(bytes, bytes.size.toLong(), knownCharset)),
            ).getOrThrow()
        }

    fun analyzeHtml(
        html: String,
        options: HtmlAnalyzeOptions = HtmlAnalyzeOptions(),
    ): Result<HtmlAnalyzeResult> =
        runCatching {
            val api = requireApi()
            val bytes = html.encodeToByteArray()
            val optsJson = json.encodeToString(options)
            decodeEnvelope<HtmlAnalyzeResult>(
                readAndFree(api, api.nemessix_core_analyze_html_bytes(bytes, bytes.size.toLong(), optsJson)),
            ).getOrThrow()
        }

    fun sanitizeHtmlRichText(html: String): Result<String> =
        runCatching {
            val api = requireApi()
            val bytes = html.encodeToByteArray()
            decodeEnvelope<String>(
                readAndFree(api, api.nemessix_core_sanitize_html_rich_text(bytes, bytes.size.toLong())),
            ).getOrThrow()
        }

    fun hashFile(
        path: String,
        emptyReturnsEmpty: Boolean = false,
    ): Result<FileHashResult> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<FileHashResult>(
                readAndFree(api, api.nemessix_core_hash_file(path, if (emptyReturnsEmpty) 1 else 0)),
            ).getOrThrow()
        }

    fun buildFileInfoTree(
        path: String,
        emptyDirHashName: Boolean = true,
        emptyFileEmptyHash: Boolean = false,
        unreadableFallbackNameSize: Boolean = false,
        followSymlinks: Boolean = false,
    ): Result<FileInfoTree> =
        runCatching {
            val api = requireApi()
            val req =
                json.encodeToString(
                    FileInfoTreeRequestPayload(
                        path = path,
                        emptyDirHashName = emptyDirHashName,
                        emptyFileEmptyHash = emptyFileEmptyHash,
                        unreadableFallbackNameSize = unreadableFallbackNameSize,
                        followSymlinks = followSymlinks,
                    ),
                )
            decodeEnvelope<FileInfoTree>(
                readAndFree(api, api.nemessix_core_build_file_info_tree(req)),
            ).getOrThrow()
        }

    fun calculateTotalSizeWithLimit(
        paths: List<String>,
        limit: Long,
    ): Result<Long> =
        runCatching {
            val api = requireApi()
            val req = json.encodeToString(TotalSizeRequestPayload(paths = paths, limit = limit))
            decodeEnvelope<Long>(
                readAndFree(api, api.nemessix_core_calculate_total_size_with_limit(req)),
            ).getOrThrow()
        }

    fun probeImageFile(path: String): Result<ImageProbeResult> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<ImageProbeResult>(
                readAndFree(api, api.nemessix_core_probe_image_file(path)),
            ).getOrThrow()
        }

    fun probeImageBytes(bytes: ByteArray): Result<ImageProbeResult> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<ImageProbeResult>(
                readAndFree(api, api.nemessix_core_probe_image_bytes(bytes, bytes.size.toLong())),
            ).getOrThrow()
        }

    fun generateThumbnail(
        sourcePath: String,
        destPath: String,
        metaPath: String? = null,
        targetShortSide: Int = 200,
    ): Result<ThumbnailResult> =
        runCatching {
            val api = requireApi()
            val req =
                json.encodeToString(
                    ThumbnailRequestPayload(
                        sourcePath = sourcePath,
                        destPath = destPath,
                        metaPath = metaPath,
                        targetShortSide = targetShortSide,
                    ),
                )
            decodeEnvelope<ThumbnailResult>(
                readAndFree(api, api.nemessix_core_generate_thumbnail(req)),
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
            val raw = readAndFree(api, api.nemessix_core_parse_im_richedit_bytes(rawBytes, rawBytes.size.toLong()))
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

    // -----------------------------------------------------------------------
    // SyncGroup v4 (`sync-core`) M1A FFI bridge wrappers
    // -----------------------------------------------------------------------

    fun syncGenerateIdentity(): Result<SyncGeneratedIdentity> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<SyncGeneratedIdentity>(
                readAndFree(api, api.nemessix_core_sync_generate_identity()),
            ).getOrThrow()
        }

    fun syncDeriveDeviceId(signPublicKeyB64: String): Result<String> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<String>(
                readAndFree(api, api.nemessix_core_sync_derive_device_id(signPublicKeyB64)),
            ).getOrThrow()
        }

    fun syncComputeMachineHint(
        groupHintKeyB64: String,
        osHardwareUuidB64: String,
    ): Result<String> =
        runCatching {
            val api = requireApi()
            val req =
                json.encodeToString(
                    SyncMachineHintRequest(
                        groupHintKeyB64 = groupHintKeyB64,
                        osHardwareUuidB64 = osHardwareUuidB64,
                    ),
                )
            decodeEnvelope<String>(
                readAndFree(api, api.nemessix_core_sync_compute_machine_hint(req)),
            ).getOrThrow()
        }

    fun syncEncodeInvite(request: SyncEncodeInviteRequest): Result<String> =
        runCatching {
            val api = requireApi()
            val req = json.encodeToString(request)
            decodeEnvelope<String>(
                readAndFree(api, api.nemessix_core_sync_encode_invite(req)),
            ).getOrThrow()
        }

    fun syncDecodeVerifyInvite(
        uri: String,
        nowMs: Long,
    ): Result<SyncDecodedInvite> =
        runCatching {
            val api = requireApi()
            val req = json.encodeToString(SyncDecodeInviteRequest(uri = uri, nowMs = nowMs))
            decodeEnvelope<SyncDecodedInvite>(
                readAndFree(api, api.nemessix_core_sync_decode_verify_invite(req)),
            ).getOrThrow()
        }

    fun syncRedactInviteUris(text: String): Result<String> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<String>(
                readAndFree(api, api.nemessix_core_sync_redact_invite_uris(text)),
            ).getOrThrow()
        }

    fun syncCompileRosterRawJson(requestJson: String): Result<String> =
        runCatching {
            val api = requireApi()
            readAndFree(api, api.nemessix_core_sync_compile_roster(requestJson))
                ?: error("nemessix_core_sync_compile_roster returned null pointer")
        }

    fun syncClassifyLocalRoute(requestJson: String): Result<SyncClassifyRouteResult> =
        runCatching {
            val api = requireApi()
            decodeEnvelope<SyncClassifyRouteResult>(
                readAndFree(api, api.nemessix_core_sync_classify_local_route(requestJson)),
            ).getOrThrow()
        }

    fun syncAdvanceWatermark(request: SyncAdvanceWatermarkRequest): Result<SyncAdvanceWatermarkResult> =
        runCatching {
            val api = requireApi()
            val req = json.encodeToString(request)
            decodeEnvelope<SyncAdvanceWatermarkResult>(
                readAndFree(api, api.nemessix_core_sync_advance_watermark(req)),
            ).getOrThrow()
        }
}

@Serializable
data class SyncGeneratedIdentity(
    val deviceId: String,
    val signPublicKeyB64: String,
    val kxPublicKeyB64: String,
    val signSecretKeyB64: String,
    val kxSecretKeyB64: String,
)

@Serializable
data class SyncMachineHintRequest(
    val groupHintKeyB64: String,
    val osHardwareUuidB64: String,
)

@Serializable
data class SyncEncodeInviteRequest(
    val sessionIdB64: String,
    val groupId: String,
    val inviterDeviceId: String,
    val inviterSignPubB64: String,
    val inviterSignSecretB64: String,
    val inviterName: String,
    val endpoints: List<String>,
    val relayHint: String? = null,
    val joinMode: String,
    val expiresAtMs: Long,
    val ephemeralJoinTokenB64: String? = null,
)

@Serializable
data class SyncDecodeInviteRequest(
    val uri: String,
    val nowMs: Long,
)

@Serializable
data class SyncDecodedInvite(
    val version: Int,
    val sessionIdB64: String,
    val groupId: String,
    val inviterDeviceId: String,
    val inviterSignPubB64: String,
    val inviterName: String,
    val endpoints: List<String>,
    val relayHint: String? = null,
    val joinMode: String,
    val expiresAtMs: Long,
    val hasEphemeralToken: Boolean,
)

@Serializable
data class SyncClassifyRouteResult(
    val tier: String,
    val priorityWeight: Int,
    val connectTimeoutMs: Long,
    val probeTimeoutMs: Long,
    val staggerDelayMs: Long? = null,
    val excluded: Boolean,
)

@Serializable
data class SyncAdvanceWatermarkRequest(
    val groupId: String,
    val originDeviceId: String,
    val highSeq: Long = 0,
    val seenBitmapB64: String? = null,
    val originSeq: Long,
)

@Serializable
data class SyncAdvanceWatermarkResult(
    val verdict: String,
    val highSeq: Long,
    val seenBitmapB64: String,
)

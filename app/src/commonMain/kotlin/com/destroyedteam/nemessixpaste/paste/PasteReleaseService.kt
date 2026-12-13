package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.Database
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfoDao
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteItemProperties
import com.destroyedteam.nemessixpaste.paste.item.PasteItemReader
import com.destroyedteam.nemessixpaste.paste.item.PasteText
import com.destroyedteam.nemessixpaste.paste.item.PasteUrl
import com.destroyedteam.nemessixpaste.paste.item.bindItem
import com.destroyedteam.nemessixpaste.paste.plugin.process.DiscardOversizedNonFilePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.process.PasteProcessPlugin
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.FilesIndex
import com.destroyedteam.nemessixpaste.presist.buildFilesIndexForReceive
import com.destroyedteam.nemessixpaste.presist.validateFileTransferMetadata
import com.destroyedteam.nemessixpaste.sync.FilePullService
import com.destroyedteam.nemessixpaste.sync.PastePullCursorManager
import com.destroyedteam.nemessixpaste.syncv4.dedup.CausalEchoGuard
import com.destroyedteam.nemessixpaste.task.TaskBuilder
import com.destroyedteam.nemessixpaste.task.TaskSubmitter
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.StripedMutex
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.atomicfu.atomic
import kotlinx.atomicfu.update
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.ExperimentalTime

data class PushPrepareResult(
    val pasteId: Long,
    val filesIndex: FilesIndex,
    val needIcon: Boolean,
    val chunkSize: Long = FilePullService.CHUNK_SIZE,
) {
    val chunkCount: Int get() = filesIndex.getChunkCount()
}

class PasteReleaseService(
    private val commonConfigManager: CommonConfigManager,
    private val currentPaste: CurrentPaste,
    private val database: Database,
    private val notificationManager: NotificationManager,
    private val pasteDao: PasteDao,
    private val pasteItemReader: PasteItemReader,
    private val pasteProcessPlugins: List<PasteProcessPlugin>,
    private val pastePullCursorManager: PastePullCursorManager,
    private val searchContentService: SearchContentService,
    private val syncRuntimeInfoDao: SyncRuntimeInfoDao,
    private val taskSubmitter: TaskSubmitter,
    private val userDataPathProvider: UserDataPathProvider,
    private val nowMillis: () -> Long = { DateUtils.nowEpochMilliseconds() },
    private val causalEchoGuard: CausalEchoGuard? = null,
) {

    companion object {
        private val fileUtils = getFileUtils()
        private const val DISCARD_PUSH_PREPARED_ATTEMPTS = 3
        private val DISCARD_PUSH_PREPARED_RETRY_DELAY = 50.milliseconds

        // Burst events need no second sync; a later intentional re-copy still
        // reuses its history id but syncs again. This is NOT a dedup age cutoff.
        val IMAGE_DEDUP_WINDOW = 5.seconds

        // Prefix used by explicit Nexus Droid clipboard origin metadata
        // (dev.nexus.droid.origin -> "Nexus Droid · <AVD>").
        const val NEXUS_DROID_SOURCE_PREFIX = "Nexus Droid · "

        // Window within which a delayed Nexus Droid origin event can upgrade
        // an earlier fallback/emulator-attributed capture of the identical payload.
        val NEXUS_DROID_SOURCE_UPGRADE_WINDOW = 15.seconds

        internal fun isExplicitNexusDroidSource(source: String?): Boolean {
            if (source == null || !source.startsWith(NEXUS_DROID_SOURCE_PREFIX)) {
                return false
            }
            return source.substring(NEXUS_DROID_SOURCE_PREFIX.length).isNotBlank()
        }

        internal fun isUpgradeableFallbackOrEmulatorSource(source: String?): Boolean {
            val normalized = source?.trim()?.lowercase()
            if (normalized.isNullOrEmpty()) {
                return true
            }
            if (normalized == "nemessixpaste" || normalized == "dev.nexus.paste") {
                return true
            }
            val executable = normalized.removePrefix("unbundled.")
            return executable.startsWith("qemu-system-") ||
                executable == "emulator" ||
                normalized.contains("com.android.emulator") ||
                normalized.contains("com.google.android.emulator") ||
                normalized.contains("android emulator")
        }

        internal fun shouldUpgradeLocalDedupSource(
            existingSource: String?,
            incomingSource: String?,
            existingCreateTime: Long,
            incomingCreateTime: Long,
            maxWindowMillis: Long = NEXUS_DROID_SOURCE_UPGRADE_WINDOW.inWholeMilliseconds,
        ): Boolean {
            if (maxWindowMillis < 0L) {
                return false
            }
            if (!isExplicitNexusDroidSource(incomingSource)) {
                return false
            }
            if (!isUpgradeableFallbackOrEmulatorSource(existingSource)) {
                return false
            }
            val deltaMillis = abs(incomingCreateTime - existingCreateTime)
            return deltaMillis in 0L..maxWindowMillis
        }

        // Short window to suppress clipboard echoes when a Wayland/XWayland
        // bridge or external clipboard manager strips LocalOnlyFlavor after we
        // write a local-only (e.g. synced remote) payload to the OS clipboard.
        val LOCAL_ONLY_ECHO_WINDOW = 5.seconds
        private const val MAX_RECENT_SELF_WRITES = 16
        private const val MAX_RECENT_REMOTE_ARRIVALS = 64

        // Matches a single-line file:// URI pointing into NemessixPaste's internal managed
        // media/file store on Linux (.nemessixpaste), macOS (Application Support/NemessixPaste),
        // or Windows (AppData/Local/NemessixPaste). Leaked when an older peer or clipboard
        // manager strips LocalOnlyFlavor and turns text/uri-list into UTF8_STRING/URL text.
        private val INTERNAL_MANAGED_MEDIA_URI_REGEX =
            Regex(
                pattern =
                    """^file://.*/\.?nemessixpaste[^/]*/(?:images|files|videos)/[^/]+/\d{4}-\d{2}-\d{2}/\d+/[^/]+$""",
                option = RegexOption.IGNORE_CASE,
            )

        internal fun isInternalManagedMediaFileUri(
            raw: String,
            localUserDataRoot: String? = null,
        ): Boolean {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.contains('\n') || trimmed.contains('\r')) {
                return false
            }
            if (!trimmed.startsWith("file://", ignoreCase = true)) {
                return false
            }
            val normalized = trimmed.replace('\\', '/').replace("%20", " ")
            if (INTERNAL_MANAGED_MEDIA_URI_REGEX.matches(normalized)) {
                return true
            }
            val root =
                localUserDataRoot
                    ?.trim()
                    ?.replace('\\', '/')
                    ?.trimEnd('/')
                    ?.takeIf { it.isNotEmpty() }
                    ?: return false
            val afterScheme = normalized.substringAfter("://")
            val uriPath =
                if (afterScheme.startsWith("localhost/", ignoreCase = true)) {
                    afterScheme.substring("localhost".length)
                } else {
                    afterScheme
                }
            val rootNorm = if (root.startsWith("/")) root else "/$root"
            if (!uriPath.startsWith("$rootNorm/", ignoreCase = true)) {
                return false
            }
            val relative = uriPath.substring(rootNorm.length + 1)
            return relative.startsWith("images/", ignoreCase = true) ||
                relative.startsWith("files/", ignoreCase = true) ||
                relative.startsWith("videos/", ignoreCase = true)
        }
    }

    private data class RecentLocalOnlySelfWrite(
        val token: Long,
        val pasteType: Int,
        val hash: String,
        val expiresAtMs: Long,
    )

    private data class RecentRemoteArrival(
        val pasteId: Long,
        val arrivedAtMs: Long,
    )

    private val logger = KotlinLogging.logger {}

    private val localContentDedupMutex = StripedMutex()

    private val nextSelfWriteToken = atomic(0L)
    private val recentSelfWrites = atomic<List<RecentLocalOnlySelfWrite>>(emptyList())
    private val recentRemoteArrivals = atomic<List<RecentRemoteArrival>>(emptyList())

    fun recordLocalOnlySelfWrite(
        pasteType: Int,
        hash: String,
    ): Long {
        if (hash.isBlank()) return 0L
        val now = nowMillis()
        val token = nextSelfWriteToken.incrementAndGet()
        val expiresAtMs = now + LOCAL_ONLY_ECHO_WINDOW.inWholeMilliseconds
        recentSelfWrites.update { current ->
            val active = current.filter { it.expiresAtMs > now }
            (active + RecentLocalOnlySelfWrite(token, pasteType, hash, expiresAtMs))
                .takeLast(MAX_RECENT_SELF_WRITES)
        }
        return token
    }

    fun removeLocalOnlySelfWrite(token: Long) {
        if (token <= 0L) return
        recentSelfWrites.update { current -> current.filterNot { it.token == token } }
    }

    private fun isRecentLocalOnlySelfWrite(
        pasteType: Int,
        hash: String,
    ): Boolean {
        if (hash.isBlank()) return false
        val now = nowMillis()
        var matched = false
        recentSelfWrites.update { current ->
            val active = current.filter { it.expiresAtMs > now }
            matched = active.any { it.pasteType == pasteType && it.hash == hash }
            active
        }
        return matched
    }

    private fun hasActiveRecentLocalOnlySelfWrite(): Boolean {
        val now = nowMillis()
        var activeAny = false
        recentSelfWrites.update { current ->
            val active = current.filter { it.expiresAtMs > now }
            activeAny = active.isNotEmpty()
            active
        }
        return activeAny
    }

    private fun clearRecentLocalOnlySelfWrites() {
        recentSelfWrites.value = emptyList()
    }

    private fun isInternalManagedMediaUriItem(
        item: PasteItem?,
        localUserDataRoot: String? = null,
    ): Boolean =
        when (item) {
            is PasteUrl -> isInternalManagedMediaFileUri(item.url, localUserDataRoot)
            is PasteText -> isInternalManagedMediaFileUri(item.text, localUserDataRoot)
            else -> false
        }

    private fun isLocalInternalManagedRefFile(
        item: PasteItem,
        localUserDataRoot: String?,
    ): Boolean {
        if (item !is PasteFiles || !item.isRefFiles()) return false
        val basePath = item.basePath?.replace('\\', '/') ?: return false
        val root =
            localUserDataRoot
                ?.trim()
                ?.replace('\\', '/')
                ?.trimEnd('/')
                ?.takeIf { it.isNotEmpty() }
                ?: return false
        if (!basePath.startsWith("$root/", ignoreCase = true)) return false
        val relative = basePath.substring(root.length + 1)
        return relative.startsWith("images/", ignoreCase = true) ||
            relative.startsWith("files/", ignoreCase = true) ||
            relative.startsWith("videos/", ignoreCase = true)
    }

    private fun recordRecentRemoteArrival(pasteId: Long) {
        val now = nowMillis()
        val minKeepMs = now - IMAGE_DEDUP_WINDOW.inWholeMilliseconds * 2
        recentRemoteArrivals.update { current ->
            (current.filter { it.arrivedAtMs >= minKeepMs } + RecentRemoteArrival(pasteId, now))
                .takeLast(MAX_RECENT_REMOTE_ARRIVALS)
        }
    }

    private fun recentRemoteArrivalTime(pasteId: Long): Long? =
        recentRemoteArrivals.value.lastOrNull { it.pasteId == pasteId }?.arrivedAtMs

    @OptIn(ExperimentalTime::class)
    private fun TaskBuilder.markDeleteSameHash(
        newPasteDataId: Long,
        newPasteDataType: Int,
        newPasteDataHash: String,
    ) {
        if (newPasteDataHash.isEmpty()) {
            return
        }

        val newest = pasteDao.getLoadedPasteDataBlock(newPasteDataId) ?: return
        // Never reclaim binary resources still used by older render/sync tasks.
        // Local binary dedup below discards only the new, unconsumed resources.
        val items = newest.getPasteAppearItems()
        if (items.any { it is PasteFiles }) return
        val identity = PastePayloadIdentity(userDataPathProvider)
        val idList =
            pasteDao
                .getSameHashPasteDataIds(newPasteDataHash, newPasteDataType, newPasteDataId)
                .filter { oldId ->
                    val old = pasteDao.getLoadedPasteDataBlock(oldId)
                    old != null &&
                        old.remote == newest.remote &&
                        old.appInstanceId == newest.appInstanceId &&
                        identity.matches(old, items)
                }
        if (idList.isNotEmpty()) {
            database.transaction {
                database.pasteDatabaseQueries.markDeletePasteData(idList)
                addDeletePasteTasks(idList)
            }
        }
    }

    suspend fun releaseLocalPasteData(
        id: Long,
        pasteItems: List<PasteItem>,
        targetAppInstanceIds: Set<String>?,
    ) = withContext(ioDispatcher) {
        pasteDao.getLoadingPasteData(id)?.let { pasteData ->
            var pasteAppearItems = pasteItems
            for (pastePlugin in pasteProcessPlugins) {
                pasteAppearItems =
                    runCatching {
                        pastePlugin.process(
                            pasteData.getPasteCoordinate(),
                            pasteAppearItems,
                            pasteData.source,
                        )
                    }.getOrElse { e ->
                        // A failing plugin must not leave the row stuck in loading state;
                        // skip its transformation and continue with the current items.
                        logger.warn(e) {
                            "Paste process plugin ${pastePlugin::class.simpleName} failed, id=$id"
                        }
                        pasteAppearItems
                    }
            }

            if (pasteAppearItems.isEmpty()) {
                pasteDao.markDeletePasteData(id)
                return@let
            }

            val size = pasteAppearItems.sumOf { it.size }
            val maxFileSize =
                pasteAppearItems
                    .filter { it is PasteFiles }
                    .maxByOrNull { it.size }
                    ?.size ?: 0
            // first item as pasteAppearItem
            // remaining items as pasteContent
            val firstItem: PasteItem = pasteAppearItems.first()
            val remainingItems: List<PasteItem> = pasteAppearItems.drop(1)

            val hash = firstItem.hash
            val pasteType = firstItem.getPasteType()

            if (!pasteData.remote && hash.isNotEmpty()) {
                val localUserDataRoot = runCatching { userDataPathProvider.getUserDataPath().toString() }.getOrNull()
                val isSelfWriteEcho =
                    isRecentLocalOnlySelfWrite(pasteType.type, hash) ||
                        (
                            causalEchoGuard?.shouldSuppressAsEcho(
                                hasOsNativeSelfWriteMarker = false,
                                pasteType = pasteType.type,
                                contentSha256 = hash,
                            ) == true
                        ) ||
                        (
                            hasActiveRecentLocalOnlySelfWrite() &&
                                (
                                    isInternalManagedMediaUriItem(firstItem, localUserDataRoot) ||
                                        isLocalInternalManagedRefFile(firstItem, localUserDataRoot)
                                )
                        )
                if (isSelfWriteEcho) {
                    logger.info {
                        "Suppressing clipboard echo matching recent local-only self-write " +
                            "(type=${pasteType.type}, hash=${hash.take(12)}); discarding capture id=$id"
                    }
                    taskSubmitter.submit {
                        database.transaction {
                            writeLoadedRow(firstItem, remainingItems, size, hash, pasteType, id, null)
                            if (database.pasteDatabaseQueries.change().executeAsOne() > 0) {
                                database.pasteDatabaseQueries.markDeletePasteData(listOf(id))
                                addDeletePasteTasks(listOf(id))
                            }
                        }
                    }
                    return@let
                }
                clearRecentLocalOnlySelfWrites()
            }

            val change =
                if (!pasteData.remote && hash.isNotEmpty()) {
                    releaseLocalDeduped(
                        pasteData,
                        firstItem,
                        remainingItems,
                        size,
                        hash,
                        pasteType,
                        id,
                        maxFileSize,
                        targetAppInstanceIds,
                    ) ?: return@let
                } else {
                    persistLoaded(pasteData, firstItem, remainingItems, size, hash, pasteType, id)
                }

            if (change) {
                currentPaste.setPasteId(id)
                taskSubmitter.submit {
                    addRenderingTask(id, pasteType)
                    // Skip syncing items already from another device (would cause sync loops).
                    // Empty target set = every peer filtered out (e.g. Apple Universal Clipboard
                    // items skip Apple peers).
                    val hasValidSyncTargets = targetAppInstanceIds == null || targetAppInstanceIds.isNotEmpty()
                    if (!pasteData.remote && hasValidSyncTargets) {
                        addSyncTask(id, maxFileSize, pasteData.appInstanceId, targetAppInstanceIds)
                    }

                    if (pasteType.isFile() || pasteType.isImage()) {
                        if ((firstItem as PasteFiles).isRefFiles()) {
                            markDeleteSameHash(id, pasteType.type, hash)
                        }
                    } else {
                        markDeleteSameHash(id, pasteType.type, hash)
                    }
                }
            }
        }
    }

    /**
     * Single writer of the updatePasteDataToLoaded statement so the normal
     * release and the duplicate-discard transaction cannot drift apart when
     * fields are added. Must be called inside a transaction.
     */
    private fun writeLoadedRow(
        firstItem: PasteItem,
        remainingItems: List<PasteItem>,
        size: Long,
        hash: String,
        pasteType: PasteType,
        id: Long,
        pasteSearchContent: String?,
    ) {
        database.pasteDatabaseQueries.updatePasteDataToLoaded(
            pasteAppearItem = firstItem.toStoredJson(),
            pasteCollection = PasteCollection(remainingItems).toStoredJson(),
            pasteType = pasteType.type.toLong(),
            pasteSearchContent = pasteSearchContent,
            size = size,
            hash = hash,
            id = id,
        )
    }

    private fun persistLoaded(
        pasteData: PasteData,
        firstItem: PasteItem,
        remainingItems: List<PasteItem>,
        size: Long,
        hash: String,
        pasteType: PasteType,
        id: Long,
    ): Boolean =
        database.transactionWithResult {
            writeLoadedRow(
                firstItem = firstItem,
                remainingItems = remainingItems,
                size = size,
                hash = hash,
                pasteType = pasteType,
                id = id,
                pasteSearchContent =
                    searchContentService.createSearchContent(
                        pasteData.source,
                        pasteItemReader.getSearchContent(firstItem),
                    ),
            )
            database.pasteDatabaseQueries.change().executeAsOne() > 0
        }

    /**
     * Reuse a fully matching local payload regardless of age, without losing its
     * favorite/tags or resource ownership. Probe and commit share a striped lock
     * so parallel clipboard consumers cannot both miss an uncommitted peer.
     * Persist final new paths BEFORE marking the duplicate deleted (#2693).
     * Do not render/sync that discarded id; a re-copy syncs the kept id instead.
     */
    private suspend fun releaseLocalDeduped(
        pasteData: PasteData,
        firstItem: PasteItem,
        remainingItems: List<PasteItem>,
        size: Long,
        hash: String,
        pasteType: PasteType,
        id: Long,
        maxFileSize: Long,
        targetAppInstanceIds: Set<String>?,
    ): Boolean? =
        localContentDedupMutex.withLock("${pasteData.appInstanceId}:${pasteType.type}:$hash") {
            val items = listOf(firstItem) + remainingItems
            val identity = PastePayloadIdentity(userDataPathProvider)
            var beforeId = Long.MAX_VALUE
            // Bound collision-bucket scanning too. On exhaustion, preserve the new
            // capture rather than blocking a consumer or guessing equivalence.
            for (attempt in 0 until 128) {
                val kept =
                    pasteDao
                        .getLocalLoadedPasteCandidates(
                            hash,
                            pasteType.type,
                            pasteData.appInstanceId,
                            beforeId,
                            id,
                        ).firstOrNull() ?: break
                if (kept.id >= beforeId) break
                beforeId = kept.id
                if (identity.matches(kept, items)) {
                    val upgradedSearchContent =
                        if (
                            shouldUpgradeLocalDedupSource(
                                existingSource = kept.source,
                                incomingSource = pasteData.source,
                                existingCreateTime = kept.createTime,
                                incomingCreateTime = pasteData.createTime,
                            )
                        ) {
                            searchContentService.createSearchContent(
                                pasteData.source,
                                pasteItemReader.getSearchContent(firstItem),
                            )
                        } else {
                            null
                        }
                    var reused = false
                    var upgradedSourceFrom: String? = null
                    var sourceUpgraded = false
                    taskSubmitter.submit {
                        database.transaction {
                            // Editing/deletion may race the IO probe. Recheck the
                            // complete stored payload under the write transaction.
                            val current = pasteDao.getLoadedPasteDataBlock(kept.id)
                            if (current != null &&
                                !current.remote &&
                                current.appInstanceId == pasteData.appInstanceId &&
                                current.hash == kept.hash &&
                                current.size == kept.size &&
                                current.pasteAppearItem?.toStoredJson() == kept.pasteAppearItem?.toStoredJson() &&
                                current.pasteCollection.toStoredJson() == kept.pasteCollection.toStoredJson()
                            ) {
                                writeLoadedRow(firstItem, remainingItems, size, hash, pasteType, id, null)
                                if (database.pasteDatabaseQueries.change().executeAsOne() > 0) {
                                    database.pasteDatabaseQueries.markDeletePasteData(listOf(id))
                                    val nextCreateTime = maxOf(current.createTime, pasteData.createTime)
                                    val canUpgradeSource =
                                        upgradedSearchContent != null &&
                                            shouldUpgradeLocalDedupSource(
                                                existingSource = current.source,
                                                incomingSource = pasteData.source,
                                                existingCreateTime = current.createTime,
                                                incomingCreateTime = pasteData.createTime,
                                            )
                                    if (canUpgradeSource) {
                                        database.pasteDatabaseQueries.updateCreateTimeAndSource(
                                            time = nextCreateTime,
                                            source = pasteData.source,
                                            pasteSearchContent = upgradedSearchContent,
                                            id = current.id,
                                        )
                                        upgradedSourceFrom = current.source
                                        sourceUpgraded = true
                                    } else {
                                        database.pasteDatabaseQueries.updateCreateTime(
                                            time = nextCreateTime,
                                            id = current.id,
                                        )
                                    }
                                    addDeletePasteTasks(listOf(id))
                                    val hasTargets = targetAppInstanceIds == null || targetAppInstanceIds.isNotEmpty()
                                    if (hasTargets &&
                                        pasteData.createTime - current.createTime >
                                        IMAGE_DEDUP_WINDOW.inWholeMilliseconds
                                    ) {
                                        addSyncTask(
                                            current.id,
                                            maxFileSize,
                                            current.appInstanceId,
                                            targetAppInstanceIds,
                                        )
                                    }
                                    reused = true
                                }
                            }
                        }
                    }
                    if (reused) {
                        if (sourceUpgraded) {
                            logger.info {
                                "Reusing identical local payload id=${kept.id} and upgrading source " +
                                    "from=${upgradedSourceFrom ?: "<null>"} to=${pasteData.source}; " +
                                    "discarding new capture id=$id"
                            }
                        } else {
                            logger.info {
                                "Reusing identical local payload id=${kept.id}; discarding new capture id=$id"
                            }
                        }
                        currentPaste.setPasteId(kept.id)
                        return@withLock null
                    }
                }
            }
            persistLoaded(pasteData, firstItem, remainingItems, size, hash, pasteType, id)
        }

    /**
     * Shared file-paste landing pad for both directions of remote receive:
     * pull ([releaseRemotePasteData]) and push ([releaseRemotePasteDataForPush]).
     *
     * Creates the LOADING row, computes `syncToDownload`, rebinds the items to the
     * new PasteCoordinate, and writes the storage paths. Returns the bound
     * PasteData (with the freshly-assigned id) or null when the input has no
     * [PasteFiles] item — defensive guard, file-type pastes should always carry one.
     */
    private suspend fun bindFilePasteForReceive(pasteData: PasteData): PasteData? {
        val pasteFiles = pasteData.getPasteItem(PasteFiles::class) ?: return null

        userDataPathProvider.validateReceivePaths(pasteData.appInstanceId, pasteFiles)

        val id = pasteDao.createPasteData(pasteData, PasteState.LOADING)

        val fileSize = pasteFiles.size
        val maxBackupFileSize =
            fileUtils.bytesSize(
                commonConfigManager.getCurrentConfig().maxBackupFileSize,
            )

        val syncToDownload =
            fileSize > maxBackupFileSize ||
                pasteData.pasteAppearItem
                    ?.extraInfo
                    ?.get(PasteItemProperties.SYNC_TO_DOWNLOAD)
                    ?.jsonPrimitive
                    ?.booleanOrNull == true

        val pasteCoordinate = pasteData.getPasteCoordinate(id)
        val newPasteAppearItem =
            pasteData.pasteAppearItem?.bindItem(pasteCoordinate, syncToDownload)
        val newPasteCollection =
            pasteData.pasteCollection.bindItems(pasteCoordinate, syncToDownload)
        val newPasteData =
            pasteData.copy(
                id = id,
                pasteAppearItem = newPasteAppearItem,
                pasteCollection = newPasteCollection,
            )

        pasteDao.updateFilePath(newPasteData)
        return newPasteData
    }

    /**
     * Remote pastes bypass the plugin pipeline (they are persisted as-is), so the
     * non-file size limit is enforced here. The whole paste is skipped instead of
     * degrading flavors: the remote PasteData's hash/pasteType/searchContent are
     * already assembled, and dropping individual items would break the
     * hash-content consistency that markDeleteSameHash dedup relies on. The
     * sender keeps the full data, so nothing is lost.
     */
    private suspend fun discardOversizedRemoteNonFilePaste(pasteData: PasteData): Boolean {
        val maxSize = fileUtils.bytesSize(commonConfigManager.getCurrentConfig().maxNonFilePasteSize)
        val oversized =
            pasteData.getPasteAppearItems().any {
                DiscardOversizedNonFilePlugin.isNonFilePasteType(it.getPasteType()) && it.size > maxSize
            }
        if (!oversized) {
            return false
        }
        logger.info {
            "Discard oversized remote non-file paste from ${pasteData.appInstanceId}: " +
                "size=${pasteData.size}, limit=$maxSize"
        }
        pastePullCursorManager.persistDiscardedMaxCreateTime(
            appInstanceId = pasteData.appInstanceId,
            createTime = pasteData.createTime,
        )
        val deviceName =
            syncRuntimeInfoDao
                .getSyncRuntimeInfo(pasteData.appInstanceId)
                ?.getDeviceDisplayName()
                ?: pasteData.appInstanceId
        notificationManager.sendNotification(
            title = { it.getText("remote_non_file_paste_discarded_too_large", deviceName) },
            messageType = MessageType.Warning,
        )
        return true
    }

    /**
     * Discard (not fail) a remote file paste whose metadata violates the
     * transfer resource limits. The pull cursor has already advanced past the
     * batch this paste arrived in, so propagating a failure would abort
     * [releaseRemotePasteDataList] and silently drop unrelated pastes pulled in
     * the same round — including pastes from other devices.
     */
    private suspend fun discardInvalidRemoteFilePaste(
        pasteData: PasteData,
        cause: Throwable,
    ) {
        logger.warn(cause) {
            "Discard invalid remote file paste from ${pasteData.appInstanceId}: " +
                "createTime=${pasteData.createTime}"
        }
        pastePullCursorManager.persistDiscardedMaxCreateTime(
            appInstanceId = pasteData.appInstanceId,
            createTime = pasteData.createTime,
        )
        val deviceName =
            syncRuntimeInfoDao
                .getSyncRuntimeInfo(pasteData.appInstanceId)
                ?.getDeviceDisplayName()
                ?: pasteData.appInstanceId
        notificationManager.sendNotification(
            title = { it.getText("remote_file_paste_discarded_invalid", deviceName) },
            messageType = MessageType.Warning,
        )
    }

    /**
     * Discards a remote URL/Text payload whose entire content is a `file://` URI
     * pointing into another device's internal NemessixPaste managed storage
     * (e.g. `file:///home/.../.nemessixpaste/images/...png`). Such URIs can never
     * resolve across machines and are leaked when an unpatched peer or X11/Wayland
     * clipboard bridge flattens `text/uri-list` into plain text — overwriting the
     * user's live image clipboard with a broken path string.
     */
    private suspend fun discardInternalManagedMediaUriEcho(pasteData: PasteData): Boolean {
        val primaryItem = pasteData.pasteAppearItem ?: pasteData.getPasteAppearItems().firstOrNull()
        if (!isInternalManagedMediaUriItem(primaryItem)) {
            return false
        }
        logger.warn {
            "Discarding leaked internal NemessixPaste file URI from ${pasteData.appInstanceId} " +
                "(type=${pasteData.pasteType}, source=${pasteData.source})"
        }
        pastePullCursorManager.persistDiscardedMaxCreateTime(
            appInstanceId = pasteData.appInstanceId,
            createTime = pasteData.createTime,
        )
        return true
    }

    /**
     * Suppresses a remote echo of a payload we already captured locally (or
     * received from another peer) moments earlier — for example when an older
     * peer or a VM shared-clipboard bridge bounces a copy right back with a
     * different `appInstanceId` / `source`.
     */
    private suspend fun discardRecentCrossDeviceEcho(pasteData: PasteData): Boolean {
        // Skip only generic FILE_TYPE; IMAGE_TYPE echoes (e.g. from VM shared clipboard
        // or unpatched peers) carry their content hash before file pull and must be
        // discarded here before scheduling redundant file transfer or clobbering clipboard.
        if (pasteData.getType().isFile() || pasteData.hash.isBlank()) {
            return false
        }
        val windowMs = IMAGE_DEDUP_WINDOW.inWholeMilliseconds
        val now = nowMillis()
        val matched =
            pasteDao
                .getSameHashPasteDataIds(pasteData.hash, pasteData.pasteType, -1L)
                .any { existingId ->
                    val existing = pasteDao.getLoadedPasteDataBlock(existingId) ?: return@any false
                    if (existing.appInstanceId == pasteData.appInstanceId) return@any false
                    if (existing.hash != pasteData.hash || existing.pasteType != pasteData.pasteType) return@any false
                    val withinWindow =
                        if (!existing.remote) {
                            // Use local wall clock against our own local capture so
                            // cross-machine clock skew cannot defeat echo suppression.
                            abs(now - existing.createTime) <= windowMs
                        } else {
                            // Prefer local reception timestamp so clock skew between two
                            // remote peers (Peer B -> Peer A -> Peer C echo) cannot slip through.
                            val arrivedAt = recentRemoteArrivalTime(existing.id)
                            if (arrivedAt != null) {
                                abs(now - arrivedAt) <= windowMs
                            } else {
                                abs(pasteData.createTime - existing.createTime) <= windowMs
                            }
                        }
                    withinWindow
                }
        if (!matched) {
            return false
        }
        logger.info {
            "Discarding cross-device clipboard echo from ${pasteData.appInstanceId} " +
                "(type=${pasteData.pasteType}, hash=${pasteData.hash.take(12)}, source=${pasteData.source})"
        }
        pastePullCursorManager.persistDiscardedMaxCreateTime(
            appInstanceId = pasteData.appInstanceId,
            createTime = pasteData.createTime,
        )
        return true
    }

    suspend fun releaseRemotePasteData(
        pasteData: PasteData,
        tryWritePasteboard: (PasteData) -> Unit,
    ): Result<Unit> {
        return runCatching {
            if (discardOversizedRemoteNonFilePaste(pasteData)) {
                return@runCatching
            }
            if (discardInternalManagedMediaUriEcho(pasteData)) {
                return@runCatching
            }
            if (discardRecentCrossDeviceEcho(pasteData)) {
                return@runCatching
            }
            val remotePasteDataId = pasteData.id
            val isFileType = pasteData.isFileType()
            if (isFileType) {
                try {
                    validateFileTransferMetadata(pasteData)
                } catch (e: IllegalArgumentException) {
                    discardInvalidRemoteFilePaste(pasteData, e)
                    return@runCatching
                }
            }
            val existIconFile: Boolean? =
                pasteData.source?.let {
                    fileUtils.existFile(userDataPathProvider.resolveIconPath(pasteData.appInstanceId, it))
                }

            taskSubmitter.submit {
                val id: Long =
                    if (!isFileType) {
                        val newId = pasteDao.createPasteData(pasteData, PasteState.LOADED)
                        recordRecentRemoteArrival(newId)
                        markDeleteSameHash(newId, pasteData.pasteType, pasteData.hash)
                        addRenderingTask(newId, pasteData.getType())
                        tryWritePasteboard(pasteData)
                        newId
                    } else {
                        val newPasteData =
                            bindFilePasteForReceive(pasteData) ?: run {
                                logger.warn {
                                    "File-type paste from ${pasteData.appInstanceId} has no PasteFiles item, skipping"
                                }
                                return@submit
                            }
                        addPullFileTask(newPasteData.id, remotePasteDataId)
                        addRelaySyncTask(newPasteData.id, newPasteData.appInstanceId)
                        newPasteData.id
                    }

                existIconFile?.let {
                    addPullIconTask(id, it)
                }
            }
        }.onFailure { e ->
            logger.error(e) { "Release remote paste data failed" }
        }
    }

    suspend fun releaseRemotePasteDataList(
        pasteDataList: List<PasteData>,
        releaseLast: suspend (PasteData) -> Result<Unit?>,
    ): Result<Unit?> {
        if (pasteDataList.isEmpty()) return Result.success(null)

        for (index in 0 until pasteDataList.lastIndex) {
            releaseRemotePasteData(pasteDataList[index]) { _ -> }
                .onFailure { return Result.failure(it) }
        }

        return releaseLast(pasteDataList.last())
    }

    suspend fun releaseRemotePasteDataWithFile(
        id: Long,
        tryWritePasteboard: (PasteData) -> Unit,
    ): Result<Unit> =
        withContext(ioDispatcher) {
            runCatching {
                taskSubmitter.submit {
                    database
                        .transactionWithResult {
                            database.pasteDatabaseQueries.updatePasteDataStateToLoadedIfLoading(id)
                            if (database.pasteDatabaseQueries.change().executeAsOne() > 0) {
                                pasteDao.getNoDeletePasteDataBlock(id)
                            } else {
                                null
                            }
                        }?.let {
                            recordRecentRemoteArrival(id)
                            markDeleteSameHash(id, it.pasteType, it.hash)
                            addRelaySyncTask(id, it.appInstanceId)
                            tryWritePasteboard(it)
                        }
                }
            }.onFailure { e ->
                logger.error(e) { "Release remote paste data with file failed" }
            }
        }

    /**
     * Push-mode counterpart of [releaseRemotePasteData] for file-type pastes.
     *
     * Synchronously creates a LOADING PasteData, binds destination paths and builds
     * the FilesIndex describing the slots that incoming chunk uploads will fill. The
     * caller is expected to attach the FilesIndex to a push session so chunk lookups
     * go through the session. Side effects mirror the file-type branch of
     * [releaseRemotePasteData]: a relay-sync task is scheduled so other peers will
     * eventually receive the paste, and a pull-icon task is queued when the source
     * app icon isn't already cached locally. Returns null when the paste is not a
     * file type or storage binding fails — callers should treat that as a rejection.
     */
    suspend fun releaseRemotePasteDataForPush(pasteData: PasteData): PushPrepareResult? =
        withContext(ioDispatcher) {
            if (!pasteData.isFileType()) {
                logger.warn { "releaseRemotePasteDataForPush: paste is not a file type (${pasteData.getType()})" }
                return@withContext null
            }
            runCatching {
                validateFileTransferMetadata(pasteData)
                val existIconFile: Boolean? =
                    pasteData.source?.let {
                        fileUtils.existFile(userDataPathProvider.resolveIconPath(pasteData.appInstanceId, it))
                    }

                val newPasteData =
                    bindFilePasteForReceive(pasteData) ?: run {
                        logger.warn { "releaseRemotePasteDataForPush: paste has no PasteFiles item" }
                        return@runCatching null
                    }
                val id = newPasteData.id

                val filesIndex =
                    buildFilesIndexForReceive(newPasteData, userDataPathProvider, FilePullService.CHUNK_SIZE)
                if (filesIndex.getChunkCount() <= 0) {
                    logger.warn { "releaseRemotePasteDataForPush: empty filesIndex for pasteId=$id" }
                    pasteDao.markDeletePasteData(id)
                    return@runCatching null
                }

                taskSubmitter.submit {
                    addRelaySyncTask(id, newPasteData.appInstanceId)
                    existIconFile?.let { addPullIconTask(id, it) }
                }

                PushPrepareResult(
                    pasteId = id,
                    filesIndex = filesIndex,
                    needIcon = existIconFile == false,
                )
            }.onFailure { e ->
                logger.error(e) { "releaseRemotePasteDataForPush failed" }
            }.getOrNull()
        }

    /**
     * Rolls back a successful [releaseRemotePasteDataForPush] whose prepared
     * paste could not be attached to a push session. Mirrors the session-expiry path in
     * [com.destroyedteam.nemessixpaste.sync.PushSessionManager.sweepExpired]: marking the
     * LOADING row deleted lets the regular delete pipeline reclaim the
     * preallocated file slots.
     */
    suspend fun discardPushPrepared(pasteId: Long): Result<Unit> =
        withContext(NonCancellable) {
            var lastFailure: Throwable? = null
            repeat(DISCARD_PUSH_PREPARED_ATTEMPTS) { attempt ->
                val result = pasteDao.markDeletePasteData(pasteId)
                if (result.isSuccess) return@withContext result
                lastFailure = result.exceptionOrNull()
                if (attempt < DISCARD_PUSH_PREPARED_ATTEMPTS - 1) {
                    delay(DISCARD_PUSH_PREPARED_RETRY_DELAY)
                }
            }
            Result.failure(lastFailure ?: IllegalStateException("Failed to discard prepared paste $pasteId"))
        }
}

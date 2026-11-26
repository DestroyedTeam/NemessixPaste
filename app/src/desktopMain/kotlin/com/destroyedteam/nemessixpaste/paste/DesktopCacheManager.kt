package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.presist.FilesIndex
import com.github.benmanes.caffeine.cache.Caffeine
import com.github.benmanes.caffeine.cache.LoadingCache
import com.github.benmanes.caffeine.cache.Scheduler
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.concurrent.TimeUnit

class DesktopCacheManager(
    override val pasteDao: PasteDao,
    override val userDataPathProvider: UserDataPathProvider,
) : CacheManager {

    private val logger = KotlinLogging.logger {}

    private val filesIndexCache: LoadingCache<Long, FilesIndex?> =
        Caffeine
            .newBuilder()
            .maximumWeight(16L * 1024 * 1024)
            .weigher<Long, FilesIndex> { _, index -> filesIndexCacheWeight(index) }
            .expireAfterWrite(5, TimeUnit.MINUTES)
            .expireAfterAccess(1, TimeUnit.MINUTES)
            .scheduler(Scheduler.systemScheduler())
            .build(::loadKey)

    override suspend fun getFilesIndex(id: Long): FilesIndex? =
        runCatching {
            filesIndexCache.get(id)
        }.onFailure { e ->
            logger.warn(e) { "getFilesIndex failed: $id" }
        }.getOrNull()
}

/** Conservative retained metadata estimate; file payload bytes are never cached here. */
private fun filesIndexCacheWeight(index: FilesIndex?): Int {
    if (index == null) return 1
    var weight = 64L
    for (chunkIndex in 0 until index.getChunkCount()) {
        val chunk = index.getChunk(chunkIndex) ?: continue
        weight += 64L + chunk.fileChunks.size * 8L
        for (file in chunk.fileChunks) {
            // Count shared path strings again rather than underestimating a large index.
            weight += 192L + file.path.toString().length * 2L
            if (weight >= Int.MAX_VALUE) return Int.MAX_VALUE
        }
    }
    return weight.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
}

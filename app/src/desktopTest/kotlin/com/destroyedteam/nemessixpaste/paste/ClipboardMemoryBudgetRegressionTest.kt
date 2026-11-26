package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.presist.FileChunk
import com.destroyedteam.nemessixpaste.presist.FilesChunk
import com.destroyedteam.nemessixpaste.presist.FilesIndex
import com.github.benmanes.caffeine.cache.LoadingCache
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ClipboardMemoryBudgetRegressionTest {
    private fun fixture(): Pair<DesktopCacheManager, LoadingCache<Long, FilesIndex?>> {
        val manager = DesktopCacheManager(mockk(relaxed = true), mockk(relaxed = true))
        val field = DesktopCacheManager::class.java.getDeclaredField("filesIndexCache")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val cache = field.get(manager) as LoadingCache<Long, FilesIndex?>
        return manager to cache
    }

    private fun index(
        entries: Int,
        nameLength: Int = 300,
    ): FilesIndex {
        val path = ("/qa/" + "x".repeat(nameLength)).toPath()
        return FilesIndex(List(entries) { FilesChunk(listOf(FileChunk(0, 1, path))) })
    }

    @Test
    fun `file index cache has a byte budget rather than a thousand unweighted entries`() {
        val (_, cache) = fixture()
        val policy = cache.policy().eviction().orElseThrow()
        assertTrue(policy.isWeighted)
        assertTrue(policy.maximum in 1..16L * 1024 * 1024)
    }

    @Test
    fun `one oversized metadata index is usable but never retained in the cache`() {
        val (_, cache) = fixture()
        val large = index(8000, 1200)
        cache.put(1, large)
        cache.cleanUp()
        assertNull(cache.getIfPresent(1))
        assertEquals(8000, large.getChunkCount())
    }

    @Test
    fun `many individually small indexes are evicted under total metadata pressure`() {
        val (_, cache) = fixture()
        repeat(100) { cache.put(it.toLong(), index(500)) }
        cache.cleanUp()
        assertTrue(cache.estimatedSize() in 1..99)
    }

    @Test
    fun `unused index metadata expires after at most one minute of inactivity`() {
        val (_, cache) = fixture()
        val expiration = cache.policy().expireAfterAccess()
        assertTrue(expiration.isPresent)
        assertTrue(expiration.orElseThrow().getExpiresAfter(TimeUnit.SECONDS) in 1..60)
    }

    @Test
    fun `frequently used metadata retains the existing five minute freshness ceiling`() {
        val (_, cache) = fixture()
        val expiration = cache.policy().expireAfterWrite()
        assertTrue(expiration.isPresent)
        assertEquals(5, expiration.orElseThrow().getExpiresAfter(TimeUnit.MINUTES))
    }

    @Test
    fun `a normal cached file index still serves the original chunk without file IO`() =
        runTest {
            val (manager, cache) = fixture()
            val small = index(1)
            cache.put(7, small)
            val result = manager.getFilesIndex(7)
            assertSame(small, result)
            assertNotNull(result?.getChunk(0))
            assertEquals(1, result.getChunkCount())
        }
}

package com.destroyedteam.nemessixpaste

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DesktopMemoryPolicyTest {
    @Test
    fun `large heaps cannot grow the image cache beyond 64 MiB`() {
        assertEquals(64L * 1024L * 1024L, desktopImageMemoryCacheBytes(8L * 1024L * 1024L * 1024L))
        assertEquals(64L * 1024L * 1024L, desktopImageMemoryCacheBytes(Long.MAX_VALUE))
    }

    @Test
    fun `small heaps reserve no more than one eighth for images`() {
        assertEquals(16L * 1024L * 1024L, desktopImageMemoryCacheBytes(128L * 1024L * 1024L))
        assertTrue(desktopImageMemoryCacheBytes(64L * 1024L * 1024L) <= 8L * 1024L * 1024L)
    }

    @Test
    fun `invalid heap sizes fail explicitly`() {
        assertFailsWith<IllegalArgumentException> { desktopImageMemoryCacheBytes(0) }
        assertFailsWith<IllegalArgumentException> { desktopImageMemoryCacheBytes(-1) }
    }
}

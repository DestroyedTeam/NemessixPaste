package com.destroyedteam.nemessixpaste

/** A shared image cache budget, never a percentage that silently replaces a byte cap. */
internal fun desktopImageMemoryCacheBytes(maxHeapBytes: Long): Long {
    require(maxHeapBytes > 0) { "Heap budget must be positive" }
    return (maxHeapBytes / 8L).coerceIn(1L, 64L * 1024L * 1024L)
}

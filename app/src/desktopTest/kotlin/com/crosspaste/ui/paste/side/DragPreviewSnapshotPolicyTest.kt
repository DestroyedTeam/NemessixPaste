package com.crosspaste.ui.paste.side

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DragPreviewSnapshotPolicyTest {

    private val first =
        DragPreviewSnapshotKey(
            pasteId = 1L,
            pasteHash = "first",
            pasteSize = 10L,
            pasteState = 1,
            pasteSearchContent = "first",
            index = 0,
            selected = true,
        )
    private val changed = first.copy(pasteHash = "changed")

    @Test
    fun `scrolling never records and every non-scrolling redraw refreshes the snapshot`() {
        assertFalse(shouldRecordDragPreview(isScrolling = true))
        assertTrue(shouldRecordDragPreview(isScrolling = false))

        // A child can redraw after an async preview load without changing the paste key.
        // The next stable draw must record again instead of keeping the first placeholder.
        assertTrue(shouldRecordDragPreview(isScrolling = false))
    }

    @Test
    fun `drag decoration rejects stale content key`() {
        assertTrue(
            canDrawRecordedDragPreview(
                hasRecordedLayer = true,
                recordedKey = first,
                currentKey = first,
            ),
        )
        assertFalse(
            canDrawRecordedDragPreview(
                hasRecordedLayer = true,
                recordedKey = first,
                currentKey = changed,
            ),
        )
        assertFalse(
            canDrawRecordedDragPreview(
                hasRecordedLayer = false,
                recordedKey = first,
                currentKey = first,
            ),
        )
    }
}

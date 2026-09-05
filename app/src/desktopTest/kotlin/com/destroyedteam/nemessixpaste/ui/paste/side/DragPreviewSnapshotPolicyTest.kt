package com.destroyedteam.nemessixpaste.ui.paste.side

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DragPreviewSnapshotPolicyTest {

    @Test
    fun `recall render never prepares drag payload before pointer hover`() {
        assertFalse(
            shouldPrepareDragTransferable(
                isHovered = false,
                hasPreparedTransferable = false,
            ),
        )
    }

    @Test
    fun `hover prepares at most one drag payload`() {
        assertTrue(
            shouldPrepareDragTransferable(
                isHovered = true,
                hasPreparedTransferable = false,
            ),
        )
        assertFalse(
            shouldPrepareDragTransferable(
                isHovered = true,
                hasPreparedTransferable = true,
            ),
        )
    }
}

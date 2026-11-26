package com.destroyedteam.nemessixpaste.ui.contextmenu

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ContextMenuPresentationTest {
    @Test
    fun `hidden or new presentation cannot render an old popup even if hidden frame was skipped`() {
        val opened = ContextMenuPresentation("search", 4, true)
        assertTrue(contextMenuBelongsToPresentation(opened.identity, opened))
        assertFalse(contextMenuBelongsToPresentation(opened.identity, opened.copy(visible = false)))
        assertFalse(contextMenuBelongsToPresentation(opened.identity, opened.copy(generation = 5)))
        assertFalse(contextMenuBelongsToPresentation(opened.identity, opened.copy(window = "main")))
    }

    @Test
    fun `same presentation and ownerless editor retain the existing menu behavior`() {
        val owner = ContextMenuPresentation("main", 2, true)
        assertTrue(contextMenuBelongsToPresentation(owner.identity, owner.copy()))
        assertTrue(contextMenuBelongsToPresentation(null, null))
    }
}

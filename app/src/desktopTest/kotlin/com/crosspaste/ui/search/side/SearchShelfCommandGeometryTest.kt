package com.crosspaste.ui.search.side

import kotlin.test.Test
import kotlin.test.assertEquals

class SearchShelfCommandGeometryTest {

    @Test
    fun `direction A command controls stay bound to frozen 1800 width reference`() {
        assertEquals(402f, SearchShelfCommandGeometry.searchStart.value)
        assertEquals(470f, SearchShelfCommandGeometry.searchWidth.value)
        assertEquals(892f, SearchShelfCommandGeometry.sortStart.value)
        assertEquals(992f, SearchShelfCommandGeometry.typeStart.value)
        assertEquals(1066f, SearchShelfCommandGeometry.tagStart.value)
        assertEquals(1136f, SearchShelfCommandGeometry.settingsStart.value)
        assertEquals(1176f, SearchShelfCommandGeometry.statusStart.value)
        assertEquals(1318f, SearchShelfCommandGeometry.hintStart.value)
    }
}

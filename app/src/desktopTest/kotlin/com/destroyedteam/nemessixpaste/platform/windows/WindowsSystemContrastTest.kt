package com.destroyedteam.nemessixpaste.platform.windows

import androidx.compose.ui.graphics.Color
import com.sun.jna.Native
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WindowsSystemContrastTest {
    private val colors =
        mapOf(
            5 to 0x000000,
            8 to 0xFFFFFF,
            13 to 0xFDB4D6,
            14 to 0x2B2B2B,
            15 to 0x302010,
            18 to 0x32EEFF,
            17 to 0xA6A6A6,
            26 to 0xFF8080,
        )

    @Test
    fun `HIGHCONTRASTON is a flag bit not equality with the complete mask`() {
        assertTrue(isWindowsHighContrast(0x007F))
        assertTrue(isWindowsHighContrast(0x0001))
        assertFalse(isWindowsHighContrast(0x007E))
        assertFalse(isWindowsHighContrast(0))
    }

    @Test
    fun `COLORREF is BGR ordered and zero is valid black`() {
        assertEquals(Color(0xFF123456), colorRefToColor(0x00563412))
        assertEquals(Color.Black, colorRefToColor(0))
        assertEquals(1f, colorRefToColor(0xFF123456.toInt()).alpha)
    }

    @Test
    fun `all eight roles are read into one complete immutable snapshot`() {
        val reads = mutableListOf<Int>()
        val actual =
            readStableWindowsContrast({ true }) { index ->
                reads += index
                colors.getValue(index)
            }!!
        assertEquals(listOf(5, 8, 13, 14, 15, 18, 17, 26).repeatTwice(), reads)
        assertEquals(Color(0xFFD6B4FD), actual.highlight)
        assertEquals(Color(0xFF2B2B2B), actual.highlightText)
        assertEquals(Color(0xFF102030), actual.buttonFace)
        assertEquals(Color(0xFFFFEE32), actual.buttonText)
        assertEquals(Color(0xFFA6A6A6), actual.grayText)
        assertEquals(Color(0xFF8080FF), actual.hotlight)
    }

    @Test
    fun `off mode does not read colors or manufacture a preset`() {
        assertNull(readStableWindowsContrast({ false }) { error("No color reads when disabled") })
    }

    @Test
    fun `preference transition during read is rejected rather than published as off`() {
        var flags = 0
        assertFailsWith<IllegalStateException> {
            readStableWindowsContrast({ flags++ == 0 }, colors::getValue)
        }
    }

    @Test
    fun `palette change with the same enabled flag rejects mixed snapshots`() {
        var reads = 0
        assertFailsWith<IllegalStateException> {
            readStableWindowsContrast({ true }) { index ->
                val old = colors.getValue(index)
                if (reads++ < 8) old else old xor 0xFFFFFF
            }
        }
    }

    @Test
    fun `API failure is distinct from the valid off state`() {
        assertFailsWith<IllegalStateException> {
            readStableWindowsContrast({ error("SPI failed") }, colors::getValue)
        }
    }

    @Test
    fun `HIGHCONTRAST structure includes the native pointer alignment and cbSize`() {
        val structure = HighContrastSettings()
        assertEquals(if (Native.POINTER_SIZE == 8) 16 else 12, structure.size())
        assertEquals(structure.size(), structure.cbSize)
    }

    @Test
    fun `failed post releases latch and the next system event can queue a refresh`() {
        val queued = AtomicBoolean(false)
        var attempts = 0
        val failed =
            postWindowsContrastRefresh(queued) {
                attempts++
                false
            }
        assertTrue(failed.isFailure)
        assertFalse(queued.get())
        val recovered =
            postWindowsContrastRefresh(queued) {
                attempts++
                true
            }
        assertEquals(true, recovered.getOrThrow())
        assertTrue(queued.get())
        assertEquals(2, attempts)
    }

    @Test
    fun `posting exception rolls back latch and preserves the reported error`() {
        val queued = AtomicBoolean(false)
        val error = IllegalStateException("injected PostMessageW failure")
        val failed = postWindowsContrastRefresh(queued) { throw error }
        assertSame(error, failed.exceptionOrNull())
        assertFalse(queued.get())
        assertEquals(true, postWindowsContrastRefresh(queued) { true }.getOrThrow())
    }

    @Test
    fun `successfully queued refresh is deduplicated until the delivered message is consumed`() {
        val queued = AtomicBoolean(false)
        var attempts = 0
        val post = {
            attempts++
            true
        }
        assertEquals(true, postWindowsContrastRefresh(queued, post).getOrThrow())
        repeat(3) {
            assertEquals(false, postWindowsContrastRefresh(queued, post).getOrThrow())
        }
        assertEquals(1, attempts)
        queued.set(false)
        assertEquals(true, postWindowsContrastRefresh(queued, post).getOrThrow())
        assertEquals(2, attempts)
    }

    private fun <T> List<T>.repeatTwice() = this + this
}

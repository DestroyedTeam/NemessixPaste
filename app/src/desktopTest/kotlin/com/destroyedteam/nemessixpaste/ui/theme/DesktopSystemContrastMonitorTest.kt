package com.destroyedteam.nemessixpaste.ui.theme

import androidx.compose.ui.graphics.Color
import com.destroyedteam.nemessixpaste.platform.Platform
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DesktopSystemContrastMonitorTest {
    @Test
    fun `non Windows platforms never invoke the native backend factory`() {
        for (name in listOf(Platform.MACOS, Platform.LINUX, Platform.UNKNOWN_OS, Platform.ANDROID)) {
            assertSame(
                NoSystemContrastSource,
                createDesktopSystemContrastSource(
                    Platform(name, "aarch64", 64, "test"),
                ) {
                    error("Windows loaded on $name")
                },
            )
        }
    }

    @Test
    fun `Windows alone instantiates the injected provider`() {
        var calls = 0
        assertSame(
            NoSystemContrastSource,
            createDesktopSystemContrastSource(Platform(Platform.WINDOWS, "aarch64", 64, "test")) {
                calls++
                NoSystemContrastSource
            },
        )
        assertEquals(1, calls)
    }

    @Test
    fun `same flag changed colors are emitted and duplicate snapshots are suppressed`() {
        val fake = FakeBackend()
        val monitor = DesktopSystemContrastMonitor { fake }
        try {
            assertTrue(fake.started.await(5, TimeUnit.SECONDS))
            val first = contrastFixture()
            fake.publish(first)
            assertSame(first, monitor.palette.value)
            fake.publish(first.copy())
            assertSame(first, monitor.palette.value)
            val second = first.copy(highlight = Color(0xFF663399))
            fake.publish(second)
            assertSame(second, monitor.palette.value)
            fake.publish(null)
            assertNull(monitor.palette.value)
        } finally {
            monitor.close()
        }
    }

    @Test
    fun `close is idempotent and ignores late queued callbacks`() {
        val fake = FakeBackend()
        val monitor = DesktopSystemContrastMonitor { fake }
        assertTrue(fake.started.await(5, TimeUnit.SECONDS))
        val first = contrastFixture()
        fake.publish(first)
        monitor.close()
        monitor.close()
        fake.publish(first.copy(highlight = Color.Green))
        assertSame(first, monitor.palette.value)
        assertEquals(1, fake.closes.get())
    }

    @Test
    fun `close racing delayed factory creation prevents observe and releases the new backend`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val fake = FakeBackend()
        val monitor =
            DesktopSystemContrastMonitor {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
                fake
            }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        monitor.close()
        release.countDown()
        assertTrue(fake.closed.await(5, TimeUnit.SECONDS))
        assertEquals(1L, fake.started.count)
        assertEquals(1, fake.closes.get())
    }

    @Test
    fun `backend error retains last complete state and releases listener`() {
        val closed = CountDownLatch(1)
        val first = contrastFixture()
        val monitor =
            DesktopSystemContrastMonitor {
                object : SystemContrastBackend {
                    override fun observe(publish: (SystemContrastPalette?) -> Unit) {
                        publish(first)
                        throw IOException("injected listener failure")
                    }

                    override fun close() {
                        closed.countDown()
                    }
                }
            }
        assertTrue(closed.await(5, TimeUnit.SECONDS))
        assertSame(first, monitor.palette.value)
        monitor.close()
    }

    private class FakeBackend : SystemContrastBackend {
        val started = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val closes = AtomicInteger()
        lateinit var publish: (SystemContrastPalette?) -> Unit

        override fun observe(publish: (SystemContrastPalette?) -> Unit) {
            this.publish = publish
            started.countDown()
            closed.await(5, TimeUnit.SECONDS)
        }

        override fun close() {
            closes.incrementAndGet()
            closed.countDown()
        }
    }
}

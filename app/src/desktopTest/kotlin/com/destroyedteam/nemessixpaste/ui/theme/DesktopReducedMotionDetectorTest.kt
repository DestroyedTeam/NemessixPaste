package com.destroyedteam.nemessixpaste.ui.theme

import com.destroyedteam.nemessixpaste.desktopUiModule
import com.destroyedteam.nemessixpaste.platform.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DesktopReducedMotionDetectorTest {

    @Test
    fun `explicit test profile overrides the operating system`() {
        val reader =
            DesktopReducedMotionPreferenceReader(
                platform = platform(Platform.WINDOWS),
                systemProperty = { "true" },
                windowsAnimationsEnabled = { error("OS reader must not run") },
            )

        assertTrue(reader.read() == true)
    }

    @Test
    fun `windows disabled client animations maps to reduced motion`() {
        val reduced =
            DesktopReducedMotionPreferenceReader(
                platform = platform(Platform.WINDOWS),
                systemProperty = { null },
                windowsAnimationsEnabled = { false },
            )
        val animated =
            DesktopReducedMotionPreferenceReader(
                platform = platform(Platform.WINDOWS),
                systemProperty = { null },
                windowsAnimationsEnabled = { true },
            )

        assertTrue(reduced.read() == true)
        assertFalse(animated.read() == true)
    }

    @Test
    fun `linux gnome and kde preferences map to reduced motion`() {
        val gnome =
            DesktopReducedMotionPreferenceReader(
                platform = platform(Platform.LINUX),
                systemProperty = { null },
                commandRunner = { command ->
                    if (command.first() == "gsettings") "false\n" else null
                },
            )
        val kde =
            DesktopReducedMotionPreferenceReader(
                platform = platform(Platform.LINUX),
                systemProperty = { null },
                commandRunner = { command ->
                    if (command.first() == "kreadconfig6") "0\n" else null
                },
            )

        assertTrue(gnome.read() == true)
        assertTrue(kde.read() == true)
    }

    @Test
    fun `unknown values do not invent a preference`() {
        assertNull(parseReducedMotionOverride("maybe"))
        assertNull(parseDesktopBoolean("not-set"))
        assertTrue(parseDesktopBoolean("'true'") == true)
    }

    @Test
    fun `detector keeps last known value when a refresh becomes unavailable`() =
        runTest {
            var next: Boolean? = true
            val detector =
                DesktopReducedMotionDetector(
                    reader = ReducedMotionPreferenceReader { next },
                    dispatcher = Dispatchers.Unconfined,
                )

            detector.refresh()
            assertTrue(detector.reducedMotion.value)

            next = null
            detector.refresh()
            assertTrue(detector.reducedMotion.value)
        }

    @Test
    fun `desktop module binds the reader interface used by the detector`() {
        val application =
            koinApplication {
                modules(
                    module { single { platform(Platform.LINUX) } },
                    desktopUiModule(),
                )
            }
        try {
            assertNotNull(application.koin.get<DesktopReducedMotionDetector>())
        } finally {
            application.close()
        }
    }

    private fun platform(name: String): Platform =
        Platform(
            name = name,
            arch = "test",
            bitMode = 64,
            version = "test",
        )
}

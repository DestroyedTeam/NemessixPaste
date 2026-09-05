package com.destroyedteam.nemessixpaste.bootstrap

import com.destroyedteam.nemessixpaste.net.LanBypassProxySelector
import com.destroyedteam.nemessixpaste.ui.AwtExceptionHandler
import io.github.oshai.kotlinlogging.KotlinLogging
import okio.Path.Companion.toOkioPath
import java.net.ProxySelector
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.FileTime
import java.nio.file.attribute.PosixFilePermissions
import java.time.Duration
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DesktopBootstrapTest {

    private var originalProxySelector: ProxySelector? = null
    private var originalAwtHandlerProperty: String? = null
    private var originalJNativeHookLibraryPath: String? = null
    private var originalUncaughtHandler: Thread.UncaughtExceptionHandler? = null

    @BeforeTest
    fun snapshotProcessState() {
        originalProxySelector = ProxySelector.getDefault()
        originalAwtHandlerProperty = System.getProperty("sun.awt.exception.handler")
        originalJNativeHookLibraryPath = System.getProperty(JNATIVEHOOK_LIBRARY_PATH_PROPERTY)
        originalUncaughtHandler = Thread.getDefaultUncaughtExceptionHandler()
    }

    @AfterTest
    fun restoreProcessState() {
        ProxySelector.setDefault(originalProxySelector)
        originalAwtHandlerProperty?.let { System.setProperty("sun.awt.exception.handler", it) }
            ?: System.clearProperty("sun.awt.exception.handler")
        originalJNativeHookLibraryPath?.let { System.setProperty(JNATIVEHOOK_LIBRARY_PATH_PROPERTY, it) }
            ?: System.clearProperty(JNATIVEHOOK_LIBRARY_PATH_PROPERTY)
        Thread.setDefaultUncaughtExceptionHandler(originalUncaughtHandler)
    }

    @Test
    fun `preStart installs LanBypassProxySelector wrapper`() {
        DesktopBootstrap.preStart(KotlinLogging.logger {})

        val selector = ProxySelector.getDefault()
        assertNotNull(selector, "ProxySelector.getDefault() should not be null after preStart")
        assertTrue(
            selector is LanBypassProxySelector,
            "Expected LanBypassProxySelector, got ${selector::class.java.name}",
        )
    }

    @Test
    fun `preStart sets AWT EDT exception handler system property`() {
        System.clearProperty("sun.awt.exception.handler")

        DesktopBootstrap.preStart(KotlinLogging.logger {})

        assertEquals(
            AwtExceptionHandler::class.java.name,
            System.getProperty("sun.awt.exception.handler"),
        )
    }

    @Test
    fun `preStart installs a default uncaught exception handler`() {
        Thread.setDefaultUncaughtExceptionHandler(null)

        DesktopBootstrap.preStart(KotlinLogging.logger {})

        assertNotNull(
            Thread.getDefaultUncaughtExceptionHandler(),
            "Default uncaught exception handler should be installed",
        )
    }

    @Test
    fun `preStart is idempotent for ProxySelector wrapping`() {
        DesktopBootstrap.preStart(KotlinLogging.logger {})
        val first = ProxySelector.getDefault()

        DesktopBootstrap.preStart(KotlinLogging.logger {})
        val second = ProxySelector.getDefault()

        // LanBypassProxySelector.install() is documented as idempotent —
        // the wrapper should not be nested on a second call.
        assertEquals(
            first,
            second,
            "Repeated preStart calls should not stack additional ProxySelector wrappers",
        )
    }

    @Test
    fun `JNativeHook library path uses a unique private session directory`() {
        val userPath = Files.createTempDirectory("jnativehookUserPath")

        try {
            val firstLibraryPath = configureJNativeHookLibraryPath(userPath.toOkioPath())
            val secondLibraryPath = configureJNativeHookLibraryPath(userPath.toOkioPath())
            val expectedBase = userPath.resolve("cache/jnativehook")

            assertNotEquals(firstLibraryPath, secondLibraryPath)
            assertEquals(expectedBase, firstLibraryPath.toNioPath().parent)
            assertEquals(expectedBase, secondLibraryPath.toNioPath().parent)
            assertTrue(firstLibraryPath.name.startsWith(JNATIVEHOOK_SESSION_DIRECTORY_PREFIX))
            assertTrue(secondLibraryPath.name.startsWith(JNATIVEHOOK_SESSION_DIRECTORY_PREFIX))
            assertEquals(secondLibraryPath.toString(), System.getProperty(JNATIVEHOOK_LIBRARY_PATH_PROPERTY))
            assertTrue(Files.isDirectory(firstLibraryPath.toNioPath(), LinkOption.NOFOLLOW_LINKS))
            assertTrue(Files.isWritable(firstLibraryPath.toNioPath()))
            assertTrue(
                Files.isRegularFile(
                    firstLibraryPath.toNioPath().resolve(JNATIVEHOOK_SESSION_OWNER_FILE),
                    LinkOption.NOFOLLOW_LINKS,
                ),
            )
            if (expectedBase.fileSystem.supportedFileAttributeViews().contains("posix")) {
                assertEquals(
                    PosixFilePermissions.fromString("rwx------"),
                    Files.getPosixFilePermissions(firstLibraryPath.toNioPath()),
                )
                assertEquals(
                    PosixFilePermissions.fromString("rw-------"),
                    Files.getPosixFilePermissions(
                        firstLibraryPath.toNioPath().resolve(JNATIVEHOOK_SESSION_OWNER_FILE),
                    ),
                )
            }
        } finally {
            userPath.toFile().deleteRecursively()
        }
    }

    @Test
    fun `stale JNativeHook cleanup ignores live owners symlinks and unrelated directories`() {
        val baseDirectory = Files.createTempDirectory("jnativehookCleanup")
        val outsideDirectory = Files.createTempDirectory("jnativehookOutside")
        val now = Instant.parse("2026-09-03T00:00:00Z")
        val oldTime = FileTime.from(now.minus(Duration.ofDays(8)))

        try {
            val staleDirectory = Files.createDirectory(baseDirectory.resolve("session-stale"))
            Files.writeString(staleDirectory.resolve(JNATIVEHOOK_SESSION_OWNER_FILE), Long.MAX_VALUE.toString())
            Files.setLastModifiedTime(staleDirectory, oldTime)

            val liveDirectory = Files.createDirectory(baseDirectory.resolve("session-live"))
            Files.writeString(
                liveDirectory.resolve(JNATIVEHOOK_SESSION_OWNER_FILE),
                ProcessHandle.current().pid().toString(),
            )
            Files.setLastModifiedTime(liveDirectory, oldTime)

            val unrelatedDirectory = Files.createDirectory(baseDirectory.resolve("do-not-delete"))
            Files.setLastModifiedTime(unrelatedDirectory, oldTime)

            val symlink = baseDirectory.resolve("session-symlink")
            val symlinkCreated =
                runCatching {
                    Files.createSymbolicLink(symlink, outsideDirectory)
                    true
                }.getOrDefault(false)

            assertEquals(
                1,
                cleanupStaleJNativeHookSessionDirectories(
                    baseDirectory = baseDirectory,
                    now = now,
                    staleAfter = Duration.ofDays(7),
                ),
            )
            assertFalse(Files.exists(staleDirectory, LinkOption.NOFOLLOW_LINKS))
            assertTrue(Files.isDirectory(liveDirectory, LinkOption.NOFOLLOW_LINKS))
            assertTrue(Files.isDirectory(unrelatedDirectory, LinkOption.NOFOLLOW_LINKS))
            if (symlinkCreated) {
                assertTrue(Files.isSymbolicLink(symlink))
                assertTrue(Files.isDirectory(outsideDirectory))
            }
        } finally {
            baseDirectory.toFile().deleteRecursively()
            outsideDirectory.toFile().deleteRecursively()
        }
    }
}

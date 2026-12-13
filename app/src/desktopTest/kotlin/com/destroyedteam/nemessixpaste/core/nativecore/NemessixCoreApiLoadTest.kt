package com.destroyedteam.nemessixpaste.core.nativecore

import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NemessixCoreApiLoadTest {
    @Test
    fun `expectedNemessixCoreResourcePath maps desktop architectures to JNA paths`() {
        assertEquals(
            "linux-aarch64/libnemessix_core.so",
            expectedNemessixCoreResourcePath("Linux", "aarch64"),
        )
        assertEquals(
            "linux-x86-64/libnemessix_core.so",
            expectedNemessixCoreResourcePath("Linux", "amd64"),
        )
        assertEquals(
            "darwin-aarch64/libnemessix_core.dylib",
            expectedNemessixCoreResourcePath("Mac OS X", "aarch64"),
        )
        assertEquals(
            "win32-x86-64/nemessix_core.dll",
            expectedNemessixCoreResourcePath("Windows 11", "amd64"),
        )
    }

    @Test
    fun `loadNemessixCoreApi reports structured diagnostic message on UnsatisfiedLinkError`() {
        var loggedMessage: String? = null
        var loggedThrowable: Throwable? = null
        val linkError =
            UnsatisfiedLinkError(
                "Unable to load library 'nemessix_core': linux-aarch64/libnemessix_core.so not found",
            )

        val result =
            loadNemessixCoreApi(
                osName = "Linux",
                osArch = "aarch64",
                jnaLibraryPath = "/opt/nemessixpaste/lib/runtime/lib",
                onError = { msg, err ->
                    loggedMessage = msg
                    loggedThrowable = err
                },
                loader = { throw linkError },
            )

        assertNull(result.api)
        assertSame(linkError, result.failure)
        assertSame(linkError, loggedThrowable)
        val diag = requireNotNull(result.diagnosticMessage)
        assertEquals(diag, loggedMessage)
        assertTrue(diag.contains("os.name=Linux"))
        assertTrue(diag.contains("os.arch=aarch64"))
        assertTrue(diag.contains("expectedResource=linux-aarch64/libnemessix_core.so"))
        assertTrue(diag.contains("jna.library.path=/opt/nemessixpaste/lib/runtime/lib"))
        assertTrue(diag.contains("UnsatisfiedLinkError"))
    }

    @Test
    fun `loadNemessixCoreApi succeeds cleanly without invoking error callback`() {
        val fakeApi = mockk<NemessixCoreApi>(relaxed = true)
        var errorCalled = false

        val result =
            loadNemessixCoreApi(
                osName = "Linux",
                osArch = "aarch64",
                onError = { _, _ -> errorCalled = true },
                loader = { fakeApi },
            )

        assertSame(fakeApi, result.api)
        assertNull(result.failure)
        assertNull(result.diagnosticMessage)
        assertTrue(!errorCalled)
    }
}

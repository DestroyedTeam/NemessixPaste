package com.destroyedteam.nemessixpaste.cli.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class UserDataDirOverrideTest {

    private val env = NativePlatformPathProvider.USER_DATA_DIR_ENV

    @OptIn(ExperimentalForeignApi::class)
    private fun withEnvOverride(
        value: String?,
        block: () -> Unit,
    ) {
        val original = platform.posix.getenv(env)?.toKString()
        setOrUnset(env, value)
        try {
            block()
        } finally {
            setOrUnset(env, original)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun setOrUnset(
        name: String,
        value: String?,
    ) {
        if (value == null) {
            platform.posix.unsetenv(name)
        } else {
            platform.posix.setenv(name, value, 1)
        }
    }

    @Test
    fun envOverrideReplacesThePlatformDefault() {
        withEnvOverride("/tmp/nemessixpaste-dev-user") {
            assertEquals(
                "/tmp/nemessixpaste-dev-user".toPath(),
                createNativePlatformPathProvider().getDefaultUserDataPath(),
            )
        }
    }

    @Test
    fun blankOverrideIsIgnored() {
        withEnvOverride("  ") {
            assertNotEquals(
                "  ".toPath(),
                createNativePlatformPathProvider().getDefaultUserDataPath(),
            )
        }
    }

    @Test
    fun withoutTheEnvThePlatformDefaultIsUsed() {
        withEnvOverride(null) {
            val path = createNativePlatformPathProvider().getDefaultUserDataPath().toString()
            assertEquals(true, path.contains("NemessixPaste") || path.contains(".nemessixpaste"))
        }
    }
}

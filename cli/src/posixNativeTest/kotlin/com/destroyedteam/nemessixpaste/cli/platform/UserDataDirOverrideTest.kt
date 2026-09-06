package com.destroyedteam.nemessixpaste.cli.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class UserDataDirOverrideTest {

    private val env = NativePlatformPathProvider.USER_DATA_DIR_ENV
    private val legacyEnv = NativePlatformPathProvider.LEGACY_USER_DATA_DIR_ENV

    @OptIn(ExperimentalForeignApi::class)
    private fun withEnvOverrides(
        value: String?,
        legacyValue: String?,
        block: () -> Unit,
    ) {
        val original = platform.posix.getenv(env)?.toKString()
        val originalLegacy = platform.posix.getenv(legacyEnv)?.toKString()
        setOrUnset(env, value)
        setOrUnset(legacyEnv, legacyValue)
        try {
            block()
        } finally {
            setOrUnset(env, original)
            setOrUnset(legacyEnv, originalLegacy)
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
        withEnvOverrides("/tmp/nemessixpaste-dev-user", null) {
            assertEquals(
                "/tmp/nemessixpaste-dev-user".toPath(),
                createNativePlatformPathProvider().getDefaultUserDataPath(),
            )
        }
    }

    @Test
    fun legacyEnvOverrideRemainsCompatible() {
        withEnvOverrides(null, "/tmp/nemessixpaste-legacy-dev-user") {
            assertEquals(
                "/tmp/nemessixpaste-legacy-dev-user".toPath(),
                createNativePlatformPathProvider().getDefaultUserDataPath(),
            )
        }
    }

    @Test
    fun blankOverrideIsIgnored() {
        withEnvOverrides("  ", null) {
            assertNotEquals(
                "  ".toPath(),
                createNativePlatformPathProvider().getDefaultUserDataPath(),
            )
        }
    }

    @Test
    fun withoutTheEnvThePlatformDefaultIsUsed() {
        withEnvOverrides(null, null) {
            val path = createNativePlatformPathProvider().getDefaultUserDataPath().toString()
            assertEquals(true, path.contains("NemessixPaste") || path.contains(".nemessixpaste"))
        }
    }
}

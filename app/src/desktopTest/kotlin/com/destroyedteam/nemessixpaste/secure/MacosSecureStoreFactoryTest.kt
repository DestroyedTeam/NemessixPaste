package com.destroyedteam.nemessixpaste.secure

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MacosSecureStoreFactoryTest {

    @Test
    fun `reads only the NemessixPaste keychain service`() {
        val values =
            mapOf(
                ("nemessixpaste-PRODUCTION-id" to "me") to "primary",
                ("other-PRODUCTION-id" to "me") to "unrelated",
            )
        val reads = mutableListOf<String>()

        val resolved =
            resolveKeychainPassword(
                service = "nemessixpaste-PRODUCTION-id",
                account = "me",
                getPassword = { service, account ->
                    reads += service
                    values[service to account]
                },
            )

        assertEquals("primary", resolved)
        assertEquals(listOf("nemessixpaste-PRODUCTION-id"), reads)
    }

    @Test
    fun `missing NemessixPaste keychain credential returns null`() {
        val resolved =
            resolveKeychainPassword(
                service = "nemessixpaste-PRODUCTION-id",
                account = "me",
                getPassword = { _, _ -> null },
            )

        assertNull(resolved)
    }

    @Test
    fun `encrypted identity resolver unlocks only from NemessixPaste keychain service`() =
        runBlocking {
            val reads = mutableListOf<String>()

            val resolved =
                resolveKeychainValue(
                    service = "nemessixpaste-PRODUCTION-id",
                    account = "me",
                    getPassword = { service, _ ->
                        reads += service
                        "working-primary"
                    },
                    resolvePassword = { _, password -> password },
                )

            assertEquals(
                Triple("nemessixpaste-PRODUCTION-id", "working-primary", "working-primary"),
                resolved,
            )
            assertEquals(listOf("nemessixpaste-PRODUCTION-id"), reads)
        }

    @Test
    fun `encrypted identity resolver returns null when primary credential cannot decrypt`() =
        runBlocking {
            val resolved =
                resolveKeychainValue(
                    service = "nemessixpaste-PRODUCTION-id",
                    account = "me",
                    getPassword = { _, _ -> "stale-primary" },
                    resolvePassword = { _, _ -> null },
                )

            assertNull(resolved)
        }
}

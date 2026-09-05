package com.destroyedteam.nemessixpaste.secure

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MacosSecureStoreFactoryTest {

    @Test
    fun `primary keychain credential wins without touching legacy item`() {
        val values = mutableMapOf(("nemessixpaste-PRODUCTION-id" to "me") to "primary")
        var writes = 0

        val resolved =
            resolvePasswordWithLegacyMigration(
                primaryService = "nemessixpaste-PRODUCTION-id",
                legacyService = "crosspaste-PRODUCTION-id",
                account = "me",
                getPassword = { service, account -> values[service to account] },
                setPassword = { service, account, password ->
                    writes += 1
                    values[service to account] = password
                    true
                },
            )

        assertEquals("primary", resolved)
        assertEquals(0, writes)
    }

    @Test
    fun `legacy keychain credential is imported and read back`() {
        val values = mutableMapOf(("crosspaste-PRODUCTION-id" to "me") to "legacy")

        val resolved =
            resolvePasswordWithLegacyMigration(
                primaryService = "nemessixpaste-PRODUCTION-id",
                legacyService = "crosspaste-PRODUCTION-id",
                account = "me",
                getPassword = { service, account -> values[service to account] },
                setPassword = { service, account, password ->
                    values[service to account] = password
                    true
                },
            )

        assertEquals("legacy", resolved)
        assertEquals("legacy", values["nemessixpaste-PRODUCTION-id" to "me"])
        assertEquals("legacy", values["crosspaste-PRODUCTION-id" to "me"])
    }

    @Test
    fun `failed import keeps using intact legacy credential for current launch`() {
        val values = mutableMapOf(("crosspaste-PRODUCTION-id" to "me") to "legacy")

        val resolved =
            resolvePasswordWithLegacyMigration(
                primaryService = "nemessixpaste-PRODUCTION-id",
                legacyService = "crosspaste-PRODUCTION-id",
                account = "me",
                getPassword = { service, account -> values[service to account] },
                setPassword = { _, _, _ -> false },
            )

        assertEquals("legacy", resolved)
        assertNull(values["nemessixpaste-PRODUCTION-id" to "me"])
        assertEquals("legacy", values["crosspaste-PRODUCTION-id" to "me"])
    }

    @Test
    fun `missing primary and legacy credentials returns null`() {
        val resolved =
            resolvePasswordWithLegacyMigration(
                primaryService = "nemessixpaste-PRODUCTION-id",
                legacyService = "crosspaste-PRODUCTION-id",
                account = "me",
                getPassword = { _, _ -> null },
                setPassword = { _, _, _ -> error("must not write") },
            )

        assertNull(resolved)
    }

    @Test
    fun `encrypted identity resolver reads legacy only after primary fails`() =
        runBlocking {
            val values =
                mapOf(
                    ("nemessixpaste-PRODUCTION-id" to "me") to "stale-primary",
                    ("crosspaste-PRODUCTION-id" to "me") to "working-legacy",
                )
            val reads = mutableListOf<String>()

            val resolved =
                resolveKeychainValueWithLegacyFallback(
                    primaryService = "nemessixpaste-PRODUCTION-id",
                    legacyService = "crosspaste-PRODUCTION-id",
                    account = "me",
                    getPassword = { service, account ->
                        reads += service
                        values[service to account]
                    },
                    resolvePassword = { _, password -> password.takeIf { it == "working-legacy" } },
                )

            assertEquals(
                Triple("crosspaste-PRODUCTION-id", "working-legacy", "working-legacy"),
                resolved,
            )
            assertEquals(
                listOf("nemessixpaste-PRODUCTION-id", "crosspaste-PRODUCTION-id"),
                reads,
            )
        }

    @Test
    fun `encrypted identity resolver never reads legacy after primary succeeds`() =
        runBlocking {
            val reads = mutableListOf<String>()

            val resolved =
                resolveKeychainValueWithLegacyFallback(
                    primaryService = "nemessixpaste-PRODUCTION-id",
                    legacyService = "crosspaste-PRODUCTION-id",
                    account = "me",
                    getPassword = { service, _ ->
                        reads += service
                        when (service) {
                            "nemessixpaste-PRODUCTION-id" -> "working-primary"
                            else -> error("legacy must not be read")
                        }
                    },
                    resolvePassword = { _, password -> password },
                )

            assertEquals(
                Triple("nemessixpaste-PRODUCTION-id", "working-primary", "working-primary"),
                resolved,
            )
            assertEquals(listOf("nemessixpaste-PRODUCTION-id"), reads)
        }
}

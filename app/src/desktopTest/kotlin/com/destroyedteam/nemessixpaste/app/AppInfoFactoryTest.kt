package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.config.AppMetadataRepository
import com.destroyedteam.nemessixpaste.pairing.v3.PairingCapabilityFlag
import io.mockk.every
import io.mockk.mockk
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals

class AppInfoFactoryTest {
    @Test
    fun explicitPreviewVersionIsIdenticalInBetaAndProduction() {
        val properties =
            Properties().apply {
                setProperty("version", "0.0.1")
                setProperty("prerelease", "preview.1")
                setProperty("revision", "24f9ca85")
            }
        for (env in listOf(AppEnv.PRODUCTION, AppEnv.BETA)) {
            assertEquals("0.0.1-preview.1", DesktopAppInfoFactory.getVersion(env, properties))
        }
        assertEquals("0.0.1-preview.1-dev", DesktopAppInfoFactory.getVersion(AppEnv.DEVELOPMENT, properties))
        assertEquals("0.0.1-preview.1-test", DesktopAppInfoFactory.getVersion(AppEnv.TEST, properties))
        properties.remove("prerelease")
        assertEquals("0.0.1", DesktopAppInfoFactory.getVersion(AppEnv.PRODUCTION, properties))
        assertEquals("0.0.1-beta", DesktopAppInfoFactory.getVersion(AppEnv.BETA, properties))
    }

    @Test
    fun createAppInfo_usesRuntimePairingCapability() {
        val appMetadataRepository = mockk<AppMetadataRepository>()
        every { appMetadataRepository.appInstanceId } returns "test-instance"

        val appInfo =
            DesktopAppInfoFactory(
                appMetadataRepository,
                PairingCapabilityFlag(advertisedPairingVersion = 3),
            ).createAppInfo()

        assertEquals(3, appInfo.pairingVersion)
    }

    @Test
    fun testAppVersion() {
        val version =
            DesktopAppInfoFactory.getVersion(
                AppEnv.PRODUCTION,
                properties =
                    run {
                        val properties = Properties()
                        properties.setProperty("version", "1.0.0")
                        properties
                    },
            )

        assertEquals("1.0.0", version)

        val versionWithBeta =
            DesktopAppInfoFactory.getVersion(
                AppEnv.PRODUCTION,
                properties =
                    run {
                        val properties = Properties()
                        properties.setProperty("version", "1.0.0")
                        properties.setProperty("prerelease", "beta.0")
                        properties
                    },
            )

        assertEquals("1.0.0-beta.0", versionWithBeta)

        val versionWithBeta2 =
            DesktopAppInfoFactory.getVersion(
                AppEnv.PRODUCTION,
                properties =
                    run {
                        val properties = Properties()
                        properties.setProperty("version", "1.0.0")
                        properties.setProperty("prerelease", "beta.2")
                        properties
                    },
            )

        assertEquals("1.0.0-beta.2", versionWithBeta2)

        val versionWithBetaNull =
            DesktopAppInfoFactory.getVersion(
                AppEnv.PRODUCTION,
                properties =
                    run {
                        val properties = Properties()
                        properties.setProperty("version", "99.99.99")
                        properties
                    },
            )

        assertEquals("99.99.99", versionWithBetaNull)

        val unknownVersion =
            DesktopAppInfoFactory.getVersion(
                AppEnv.PRODUCTION,
                properties =
                    run {
                        null
                    },
            )

        assertEquals("Unknown", unknownVersion)
    }
}

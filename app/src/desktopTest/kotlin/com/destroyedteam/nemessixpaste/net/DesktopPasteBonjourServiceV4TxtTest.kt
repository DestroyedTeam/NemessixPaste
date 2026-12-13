package com.destroyedteam.nemessixpaste.net

import com.destroyedteam.nemessixpaste.app.EndpointInfoFactory
import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import com.destroyedteam.nemessixpaste.sync.NearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.SyncTestFixtures
import com.destroyedteam.nemessixpaste.syncv4.discovery.LocalPairingV4Beacon
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopPasteBonjourServiceV4TxtTest {

    @Test
    fun buildTxtRecordDictPublishesV4IdWithoutPairingBeaconInNormalMode() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val service =
            DesktopPasteBonjourService(
                appInfo = SyncTestFixtures.createAppInfo(appInstanceId = "app-normal-001"),
                endpointInfoFactory = mockk<EndpointInfoFactory>(relaxed = true),
                nearbyDeviceManager = mockk<NearbyDeviceManager>(relaxed = true),
                networkInterfaceService = TestNetworkInterfaceService(emptyList()),
                scope = scope,
                localV4DeviceIdProvider = { "npd_normal_mode_001" },
            )
        try {
            val syncInfo = SyncTestFixtures.createSyncInfo(appInstanceId = "app-normal-001")
            val txt = invokeBuildTxtRecordDict(service, syncInfo)

            assertEquals("npd_normal_mode_001", txt[DesktopPasteBonjourService.TXT_PAIRING_V4_ID])
            assertFalse(DesktopPasteBonjourService.TXT_PAIRING_V4_TAG in txt)
            assertFalse(DesktopPasteBonjourService.TXT_PAIRING_V4_DEV in txt)
            assertFalse(DesktopPasteBonjourService.TXT_PAIRING_V4_FP in txt)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun buildTxtRecordDictIncludesPairingBeaconFieldsWhenBeaconActive() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val service =
            DesktopPasteBonjourService(
                appInfo = SyncTestFixtures.createAppInfo(appInstanceId = "app-beacon-001"),
                endpointInfoFactory = mockk<EndpointInfoFactory>(relaxed = true),
                nearbyDeviceManager = mockk<NearbyDeviceManager>(relaxed = true),
                networkInterfaceService = TestNetworkInterfaceService(emptyList()),
                scope = scope,
                localV4DeviceIdProvider = { "npd_normal_mode_001" },
            )
        try {
            val beacon =
                LocalPairingV4Beacon(
                    p4Tag = "a1b2c3d4",
                    deviceName = "Studio MacBook Pro",
                    deviceId = "npd_beacon_001",
                    signPubFingerprint = "9F12A3B4",
                )
            service.setPairingV4Beacon(beacon)

            val syncInfo = SyncTestFixtures.createSyncInfo(appInstanceId = "app-beacon-001")
            val txt = invokeBuildTxtRecordDict(service, syncInfo)

            assertTrue(DesktopPasteBonjourService.TXT_PAIRING_V4_TAG in txt)
            assertTrue(DesktopPasteBonjourService.TXT_PAIRING_V4_DEV in txt)
            assertTrue(DesktopPasteBonjourService.TXT_PAIRING_V4_ID in txt)
            assertTrue(DesktopPasteBonjourService.TXT_PAIRING_V4_FP in txt)
            assertEquals("a1b2c3d4", txt[DesktopPasteBonjourService.TXT_PAIRING_V4_TAG])
            assertEquals("Studio MacBook Pro", txt[DesktopPasteBonjourService.TXT_PAIRING_V4_DEV])
            assertEquals("npd_beacon_001", txt[DesktopPasteBonjourService.TXT_PAIRING_V4_ID])
            assertEquals("9F12A3B4", txt[DesktopPasteBonjourService.TXT_PAIRING_V4_FP])
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun buildTxtRecordDictReflectsRotatedLocalV4DeviceIdImmediately() {
        var currentV4DeviceId = "npd_normal_mode_001"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val service =
            DesktopPasteBonjourService(
                appInfo = SyncTestFixtures.createAppInfo(appInstanceId = "app-rotate-001"),
                endpointInfoFactory = mockk<EndpointInfoFactory>(relaxed = true),
                nearbyDeviceManager = mockk<NearbyDeviceManager>(relaxed = true),
                networkInterfaceService = TestNetworkInterfaceService(emptyList()),
                scope = scope,
                localV4DeviceIdProvider = { currentV4DeviceId },
            )
        try {
            val syncInfo = SyncTestFixtures.createSyncInfo(appInstanceId = "app-rotate-001")
            assertEquals("npd_normal_mode_001", invokeBuildTxtRecordDict(service, syncInfo)["v4id"])

            currentV4DeviceId = "npd_rotated_002"
            val rotatedTxt = invokeBuildTxtRecordDict(service, syncInfo)

            assertEquals("npd_rotated_002", rotatedTxt[DesktopPasteBonjourService.TXT_PAIRING_V4_ID])
            assertFalse(DesktopPasteBonjourService.TXT_PAIRING_V4_TAG in rotatedTxt)
            assertFalse(DesktopPasteBonjourService.TXT_PAIRING_V4_DEV in rotatedTxt)
            assertFalse(DesktopPasteBonjourService.TXT_PAIRING_V4_FP in rotatedTxt)
        } finally {
            scope.cancel()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun invokeBuildTxtRecordDict(
        service: DesktopPasteBonjourService,
        syncInfo: SyncInfo,
    ): Map<String, String> {
        val method =
            DesktopPasteBonjourService::class.java.getDeclaredMethod(
                "buildTxtRecordDict",
                SyncInfo::class.java,
            )
        method.isAccessible = true
        return method.invoke(service, syncInfo) as Map<String, String>
    }
}

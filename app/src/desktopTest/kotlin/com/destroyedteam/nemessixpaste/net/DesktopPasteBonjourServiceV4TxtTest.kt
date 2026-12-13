package com.destroyedteam.nemessixpaste.net

import com.destroyedteam.nemessixpaste.app.EndpointInfoFactory
import com.destroyedteam.nemessixpaste.db.sync.HostInfo
import com.destroyedteam.nemessixpaste.dto.sync.SyncInfo
import com.destroyedteam.nemessixpaste.sync.NearbyDeviceManager
import com.destroyedteam.nemessixpaste.sync.SyncTestFixtures
import com.destroyedteam.nemessixpaste.syncv4.discovery.LocalPairingV4Beacon
import com.destroyedteam.nemessixpaste.syncv4.discovery.MdnsPairingV4BeaconRegistry
import com.destroyedteam.nemessixpaste.utils.TxtRecordUtils
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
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

    @Test
    fun parseRemovedHostFromServiceNameHandlesIpv4Ipv6AndRawNamesSafely() {
        assertEquals("192.168.1.50", parseRemovedHostFromServiceName("192_168_1_50"))
        assertEquals("10.0.0.1", parseRemovedHostFromServiceName("10_0_0_1"))
        assertEquals("fd00::1", parseRemovedHostFromServiceName("fd00::1"))
        assertEquals("fd00::1", parseRemovedHostFromServiceName("[fd00::1]"))
        assertEquals("fe80::1", parseRemovedHostFromServiceName("fe80::1%en0"))
        assertEquals("fd00::1", parseRemovedHostFromServiceName("fd00__1"))
        assertEquals("2001:db8::1", parseRemovedHostFromServiceName("2001_db8__1"))
        assertEquals("::1", parseRemovedHostFromServiceName("__1"))
        assertEquals(
            "2001:0db8:0000:0000:0000:0000:0000:0001",
            parseRemovedHostFromServiceName("2001_0db8_0000_0000_0000_0000_0000_0001"),
        )
        assertEquals("::ffff:192.168.1.10", parseRemovedHostFromServiceName("::ffff:192_168_1_10"))
        assertEquals("my_custom_host", parseRemovedHostFromServiceName("my_custom_host"))
        assertEquals("host_1_2", parseRemovedHostFromServiceName("host_1_2"))
    }

    @Test
    fun serviceResolvedRecordsAppInstanceV4MappingAndDualNicIpv4Ipv6Endpoints() {
        val nearby = mockk<NearbyDeviceManager>(relaxed = true)
        val registry = MdnsPairingV4BeaconRegistry()
        val listener =
            DesktopServiceListener(
                nearbyDeviceManager = nearby,
                pairingV4BeaconRegistry = registry,
                localV4DeviceIdProvider = { "npd_local_self" },
            )
        val syncInfo =
            SyncTestFixtures.createSyncInfo(
                appInstanceId = "app-dual-nic-01",
                hostInfoList =
                    listOf(
                        HostInfo(networkPrefixLength = 24, hostAddress = "10.0.0.22"),
                        HostInfo(networkPrefixLength = 64, hostAddress = "fd00::22%en0"),
                    ),
                port = 13129,
            )
        val txt =
            TxtRecordUtils.encodeToTxtRecordDict(syncInfo) +
                mapOf(
                    DesktopPasteBonjourService.TXT_PAIRING_V4_ID to "npd_peer_dual_01",
                )
        val encoded =
            ServiceInfo.create(
                "_nemessixpasteService._tcp.local.",
                "nemessixpaste@app-dual-nic-01@192_168_1_50",
                13129,
                0,
                0,
                txt,
            )
        val v4Addr = InetAddress.getByName("192.168.1.50") as Inet4Address
        val v6Addr =
            Inet6Address.getByAddress(
                null,
                InetAddress.getByName("fd00::50").address,
                2,
            )
        val expectedV6Host = normalizeMdnsHostAddress(v6Addr.hostAddress)

        val info = mockk<ServiceInfo>()
        every { info.name } returns encoded.name
        every { info.port } returns 13129
        every { info.textBytes } returns encoded.textBytes
        every { info.inet4Addresses } returns arrayOf(v4Addr)
        every { info.inet6Addresses } returns arrayOf(v6Addr)
        val event = mockk<ServiceEvent>()
        every { event.info } returns info

        listener.serviceResolved(event)

        assertEquals("npd_peer_dual_01", registry.appInstanceV4Ids.value["app-dual-nic-01"])
        assertEquals(
            setOf(
                "192.168.1.50:13129",
                "[$expectedV6Host]:13129",
                "10.0.0.22:13129",
                "[fd00::22]:13129",
            ),
            registry.knownPeerEndpoints.value["npd_peer_dual_01"],
        )
    }

    @Test
    fun serviceResolvedPrefersNonLinkLocalIpv6AndBracketsEndpointWhenNoIpv4() {
        val nearby = mockk<NearbyDeviceManager>(relaxed = true)
        val registry = MdnsPairingV4BeaconRegistry()
        val listener =
            DesktopServiceListener(
                nearbyDeviceManager = nearby,
                pairingV4BeaconRegistry = registry,
                localV4DeviceIdProvider = { "npd_local_self" },
            )
        val syncInfo =
            SyncTestFixtures.createSyncInfo(
                appInstanceId = "app-ipv6-only-01",
                hostInfoList = listOf(HostInfo(networkPrefixLength = 64, hostAddress = "fe80::99%en0")),
                port = 13129,
            )
        val txt =
            TxtRecordUtils.encodeToTxtRecordDict(syncInfo) +
                mapOf(
                    DesktopPasteBonjourService.TXT_PAIRING_V4_ID to "npd_peer_ipv6_01",
                    DesktopPasteBonjourService.TXT_PAIRING_V4_TAG to "deadbeef",
                    DesktopPasteBonjourService.TXT_PAIRING_V4_DEV to "IPv6 Mac",
                    DesktopPasteBonjourService.TXT_PAIRING_V4_FP to "ABCD1234",
                )
        val encoded =
            ServiceInfo.create(
                "_nemessixpasteService._tcp.local.",
                "nemessixpaste@app-ipv6-only-01@fd00__1",
                13129,
                0,
                0,
                txt,
            )
        val linkLocal =
            Inet6Address.getByAddress(
                null,
                InetAddress.getByName("fe80::1").address,
                1,
            )
        val globalUla =
            Inet6Address.getByAddress(
                null,
                InetAddress.getByName("fd00::1").address,
                2,
            )
        val expectedUlaHost = normalizeMdnsHostAddress(globalUla.hostAddress)
        val expectedLinkLocalHost = normalizeMdnsHostAddress(linkLocal.hostAddress)

        val info = mockk<ServiceInfo>()
        every { info.name } returns encoded.name
        every { info.port } returns 13129
        every { info.textBytes } returns encoded.textBytes
        every { info.inet4Addresses } returns emptyArray()
        every { info.inet6Addresses } returns arrayOf(linkLocal, globalUla)
        val event = mockk<ServiceEvent>()
        every { event.info } returns info

        listener.serviceResolved(event)

        val beacon = registry.activeBeacons.value.single()
        assertEquals("npd_peer_ipv6_01", beacon.deviceId)
        assertEquals(listOf("[$expectedUlaHost]:13129"), beacon.endpoints)
        assertEquals("npd_peer_ipv6_01", registry.appInstanceV4Ids.value["app-ipv6-only-01"])
        assertTrue("[$expectedUlaHost]:13129" in registry.knownPeerEndpoints.value["npd_peer_ipv6_01"].orEmpty())
        assertTrue("[$expectedLinkLocalHost]:13129" in registry.knownPeerEndpoints.value["npd_peer_ipv6_01"].orEmpty())

        // Removing the IPv6 service removes active beacon endpoint while preserving dedup caches.
        val underscoredUla = expectedUlaHost.replace(':', '_')
        val removeInfo = mockk<ServiceInfo>()
        every { removeInfo.name } returns "nemessixpaste@app-ipv6-only-01@$underscoredUla"
        every { removeInfo.textBytes } returns ByteArray(0)
        val removeEvent = mockk<ServiceEvent>()
        every { removeEvent.info } returns removeInfo

        listener.serviceRemoved(removeEvent)

        verify { nearby.removeDeviceAddress("app-ipv6-only-01", expectedUlaHost) }
        assertTrue(registry.activeBeacons.value.isEmpty())
        assertEquals("npd_peer_ipv6_01", registry.appInstanceV4Ids.value["app-ipv6-only-01"])
        assertTrue("[$expectedUlaHost]:13129" in registry.knownPeerEndpoints.value["npd_peer_ipv6_01"].orEmpty())
    }

    @Test
    fun registryTracksKnownEndpointsAcrossBeaconAndPeerEmitAndPreservesOnRemove() {
        val registry = MdnsPairingV4BeaconRegistry()
        registry.recordAppInstanceV4Mapping("app-offline-1", "npd_offline_1")
        registry.upsertBeacon(
            p4Tag = "01020304",
            deviceName = "Offline Peer",
            deviceId = "npd_offline_1",
            signPubFingerprint = "11223344",
            endpoint = "[FD00::10]:13129",
            port = 13129,
        )
        registry.emitPeerEndpoint("npd_offline_1", "192.168.50.10:13129", removed = false)
        registry.emitPeerEndpoint("npd_offline_1", "192.168.50.99:13129", removed = true)

        assertEquals(
            setOf("[fd00::10]:13129", "192.168.50.10:13129"),
            registry.knownPeerEndpoints.value["npd_offline_1"],
        )

        registry.removeEndpoint("npd_offline_1", "fd00::10")

        assertTrue(registry.activeBeacons.value.isEmpty())
        assertEquals("npd_offline_1", registry.appInstanceV4Ids.value["app-offline-1"])
        assertEquals(
            setOf("[fd00::10]:13129", "192.168.50.10:13129"),
            registry.knownPeerEndpoints.value["npd_offline_1"],
        )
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

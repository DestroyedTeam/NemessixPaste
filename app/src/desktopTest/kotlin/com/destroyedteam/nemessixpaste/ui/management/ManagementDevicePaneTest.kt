package com.destroyedteam.nemessixpaste.ui.management

import com.destroyedteam.nemessixpaste.db.sync.SyncState
import com.destroyedteam.nemessixpaste.sync.SyncTestFixtures.createSyncRuntimeInfo
import com.destroyedteam.nemessixpaste.ui.devices.DeviceGroups
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ManagementDevicePaneTest {
    @Test
    fun mapsRealIdentityAndExactDisplayNameWithoutFixturesOrWhitespaceStripping() {
        val device =
            createSyncRuntimeInfo(
                appInstanceId = "live-device-id",
                deviceName = "Real host",
                noteName = "  My Device  ",
            )
        val row = managementDeviceRow(device)
        assertEquals("live-device-id", row.id)
        assertEquals("  My Device  ", row.title)
        assertTrue(row.subtitle.startsWith(device.platform.name))
    }

    @Test
    fun fallsBackToActualDeviceNameWithoutInventingPeerOrLastSeen() {
        val row = managementDeviceRow(createSyncRuntimeInfo(deviceName = "Actual laptop"))
        assertEquals("Actual laptop", row.title)
        assertFalse(row.subtitle.contains("昨天"))
        assertFalse(row.subtitle.contains("Windows PC"))
    }

    @Test
    fun connectionInProgressIsNotConnectedOrTrusted() {
        assertEquals("正在连接", managementDeviceRow(createSyncRuntimeInfo(connectState = SyncState.CONNECTING)).status)
    }

    @Test
    fun preservesAllAttentionStatesInsteadOfCollapsingThemIntoOffline() {
        mapOf(
            SyncState.DISCONNECTED to "离线",
            SyncState.UNMATCHED to "配对错误",
            SyncState.UNVERIFIED to "待配对",
            SyncState.INCOMPATIBLE to "不兼容",
            999 to "状态未知",
        ).forEach { (state, expected) ->
            assertEquals(expected, managementDeviceRow(createSyncRuntimeInfo(connectState = state)).status)
        }
    }

    @Test
    fun connectedStatusPreservesAllSendReceiveConfigurations() {
        listOf(
            Triple(true, true, "同步正常"),
            Triple(true, false, "只推送"),
            Triple(false, true, "只接收"),
            Triple(false, false, "暂停同步"),
        ).forEach { (send, receive, expected) ->
            val device =
                createSyncRuntimeInfo(connectState = SyncState.CONNECTED, allowSend = send, allowReceive = receive)
            assertEquals(expected, managementDeviceRow(device).status)
        }
    }

    @Test
    fun configuredSyncFlagsDoNotMakeAnOfflinePeerConnected() {
        val device = createSyncRuntimeInfo(connectState = SyncState.DISCONNECTED, allowSend = true, allowReceive = true)
        assertEquals("离线", managementDeviceRow(device).status)
    }

    @Test
    fun reusedStickyGroupsKeepOfflineReprobeFromJumpingIntoOnlineList() {
        val device = createSyncRuntimeInfo(appInstanceId = "offline-peer", connectState = SyncState.DISCONNECTED)
        val initial = DeviceGroups().next(listOf(device))
        val probing = initial.next(listOf(device.copy(connectState = SyncState.CONNECTING)))
        assertEquals(listOf("offline-peer"), probing.offline.map { it.appInstanceId })
        assertTrue(probing.online.isEmpty())
    }

    @Test
    fun reusedStickyGroupsKeepConnectedReprobeVisible() {
        val device = createSyncRuntimeInfo(appInstanceId = "online-peer", connectState = SyncState.CONNECTED)
        val initial = DeviceGroups().next(listOf(device))
        val probing = initial.next(listOf(device.copy(connectState = SyncState.CONNECTING)))
        assertEquals(listOf("online-peer"), probing.online.map { it.appInstanceId })
        assertTrue(probing.offline.isEmpty())
    }
}

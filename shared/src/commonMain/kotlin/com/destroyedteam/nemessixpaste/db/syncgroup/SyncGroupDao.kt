package com.destroyedteam.nemessixpaste.db.syncgroup

import com.destroyedteam.nemessixpaste.utils.DateUtils.nowEpochMilliseconds
import kotlinx.coroutines.flow.Flow

interface SyncGroupDao {

    // Reactive streams
    fun observeActiveSyncGroup(): Flow<SyncGroupRecord?>

    fun observeMembers(groupId: String): Flow<List<GroupMemberRecord>>

    // SyncGroup
    suspend fun getActiveSyncGroup(): SyncGroupRecord?

    suspend fun upsertSyncGroup(group: SyncGroupRecord)

    suspend fun updateGroupName(
        groupId: String,
        groupName: String,
        updatedAt: Long = nowEpochMilliseconds(),
    ): Boolean

    suspend fun deleteAllSyncGroups()

    suspend fun clearAllGroupStateAtomically() {}

    suspend fun deleteSyncGroupById(groupId: String)

    // Atomic single-group invariant transitions
    suspend fun replaceActiveGroupAtomically(
        group: SyncGroupRecord,
        members: List<GroupMemberRecord>,
        events: List<GroupRosterEventRecord>,
    )

    suspend fun commitCompiledRosterAtomically(
        group: SyncGroupRecord,
        members: List<GroupMemberRecord>,
        newEvents: List<GroupRosterEventRecord>,
    )

    suspend fun commitGroupUpdateAndMarkLegacyMigrated(
        group: SyncGroupRecord,
        members: List<GroupMemberRecord>,
        newEvents: List<GroupRosterEventRecord>,
        peerDeviceId: String,
        legacyAppInstanceId: String,
        updatedAt: Long = nowEpochMilliseconds(),
    )

    suspend fun commitDedupProcessed(
        watermark: OriginWatermarkRecord,
        seenEvent: SeenSyncEventRecord,
        pruneBelowSeq: Long?,
        pasteEventIndex: PasteEventIndexRecord,
    ) {
        upsertWatermark(watermark)
        insertSeenEventIgnore(seenEvent)
        if (pruneBelowSeq != null && pruneBelowSeq > 0L) {
            pruneSeenEventsBelowSeq(
                groupId = watermark.groupId,
                originDeviceId = watermark.originDeviceId,
                minSeq = pruneBelowSeq,
            )
        }
        upsertPasteEventIndex(pasteEventIndex)
    }

    suspend fun runInTransaction(block: () -> Unit)

    // GroupMember
    suspend fun getMembersByGroupId(groupId: String): List<GroupMemberRecord>

    suspend fun getMember(
        groupId: String,
        deviceId: String,
    ): GroupMemberRecord?

    suspend fun getMemberByLegacyAppInstanceId(legacyAppInstanceId: String): GroupMemberRecord?

    suspend fun isLegacyAppInstanceMigratedToV4(legacyAppInstanceId: String): Boolean

    suspend fun upsertGroupMember(member: GroupMemberRecord)

    suspend fun markMigratedToV4(
        groupId: String,
        deviceId: String,
        legacyAppInstanceId: String,
        updatedAt: Long = nowEpochMilliseconds(),
    ): Boolean

    suspend fun updateMemberPermissions(
        groupId: String,
        deviceId: String,
        allowSend: Boolean,
        allowReceive: Boolean,
        updatedAt: Long = nowEpochMilliseconds(),
    ): Boolean

    suspend fun updateMemberNoteName(
        groupId: String,
        deviceId: String,
        noteName: String?,
        updatedAt: Long = nowEpochMilliseconds(),
    ): Boolean

    suspend fun deleteMembersByGroupId(groupId: String)

    // GroupRosterEvent
    suspend fun getRosterEventsByGroupId(groupId: String): List<GroupRosterEventRecord>

    suspend fun getRosterEventById(eventId: String): GroupRosterEventRecord?

    suspend fun getRosterEventIdsByGroupId(groupId: String): List<String>

    suspend fun insertRosterEventIgnore(event: GroupRosterEventRecord): Boolean

    suspend fun deleteRosterEventsByGroupId(groupId: String)

    // PeerEndpointHealth
    suspend fun getEndpointsByDeviceId(deviceId: String): List<PeerEndpointHealthRecord>

    suspend fun getAllEndpointHealth(): List<PeerEndpointHealthRecord>

    suspend fun upsertEndpointHealth(health: PeerEndpointHealthRecord)

    suspend fun deleteEndpointHealth(
        deviceId: String,
        endpoint: String,
    )

    suspend fun deleteEndpointsByDeviceId(deviceId: String)

    suspend fun clearQuarantineByDeviceId(deviceId: String)

    suspend fun clearAllQuarantines()

    // OriginWatermark
    suspend fun getAllWatermarksByGroupId(groupId: String): List<OriginWatermarkRecord> = emptyList()

    suspend fun getWatermark(
        groupId: String,
        originDeviceId: String,
    ): OriginWatermarkRecord?

    suspend fun upsertWatermark(watermark: OriginWatermarkRecord)

    suspend fun allocateNextOriginSeq(
        groupId: String,
        originDeviceId: String,
        updatedAtMs: Long = nowEpochMilliseconds(),
    ): Long

    suspend fun deleteWatermarksByGroupId(groupId: String)

    // SeenSyncEvent
    suspend fun existsSeenEvent(
        groupId: String,
        originDeviceId: String,
        eventId: String,
    ): Boolean

    suspend fun insertSeenEventIgnore(event: SeenSyncEventRecord): Boolean

    suspend fun pruneSeenEventsBelowSeq(
        groupId: String,
        originDeviceId: String,
        minSeq: Long,
    )

    suspend fun deleteSeenEventsByGroupId(groupId: String)

    // PasteEventIndex
    suspend fun getPasteEventByKey(
        groupId: String,
        originDeviceId: String,
        eventId: String,
    ): PasteEventIndexRecord?

    suspend fun getPasteEventByPasteDataId(pasteDataId: Long): PasteEventIndexRecord?

    suspend fun getLocalOriginPasteEventByPasteDataId(
        groupId: String,
        originDeviceId: String,
        pasteDataId: Long,
    ): PasteEventIndexRecord? =
        getPasteEventByPasteDataId(pasteDataId)?.takeIf {
            it.groupId == groupId && it.originDeviceId == originDeviceId
        }

    suspend fun getPasteEventByOriginSeq(
        groupId: String,
        originDeviceId: String,
        originSeq: Long,
    ): PasteEventIndexRecord? = null

    suspend fun getPasteEventsForOriginAboveSeq(
        groupId: String,
        originDeviceId: String,
        afterSeq: Long,
        limit: Long = 50L,
    ): List<PasteEventIndexRecord> = emptyList()

    suspend fun getCatchupPasteEventsForOrigin(
        groupId: String,
        originDeviceId: String,
        afterSeq: Long,
        minCreatedAt: Long,
        limit: Long,
    ): List<PasteEventIndexRecord> =
        getPasteEventsForOriginAboveSeq(groupId, originDeviceId, afterSeq, limit)
            .filter { it.pasteDataId != null && it.createdAt >= minCreatedAt }

    suspend fun getRecentPasteEventsByGroupId(
        groupId: String,
        limit: Long,
    ): List<PasteEventIndexRecord>

    suspend fun upsertPasteEventIndex(record: PasteEventIndexRecord)

    suspend fun updatePasteEventTransferState(
        groupId: String,
        originDeviceId: String,
        eventId: String,
        transferState: String,
        manifestJson: String? = null,
        pasteDataId: Long? = null,
    ): Boolean

    suspend fun deletePasteEventsByGroupId(groupId: String)
}

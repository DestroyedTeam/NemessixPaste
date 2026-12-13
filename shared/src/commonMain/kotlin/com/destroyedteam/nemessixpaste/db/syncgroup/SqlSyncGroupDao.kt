package com.destroyedteam.nemessixpaste.db.syncgroup

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import com.destroyedteam.nemessixpaste.Database
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SqlSyncGroupDao(
    private val database: Database,
) : SyncGroupDao {

    private val queries = database.syncGroupDatabaseQueries

    private val writeMutex = Mutex()

    override fun observeActiveSyncGroup(): Flow<SyncGroupRecord?> =
        queries
            .getActiveSyncGroup(SyncGroupRecord::mapper)
            .asFlow()
            .mapToOneOrNull(ioDispatcher)
            .distinctUntilChanged()

    override fun observeMembers(groupId: String): Flow<List<GroupMemberRecord>> =
        queries
            .getMembersByGroupId(groupId, GroupMemberRecord::mapper)
            .asFlow()
            .mapToList(ioDispatcher)
            .distinctUntilChanged()

    override suspend fun getActiveSyncGroup(): SyncGroupRecord? =
        withContext(ioDispatcher) {
            queries.getActiveSyncGroup(SyncGroupRecord::mapper).executeAsOneOrNull()
        }

    override suspend fun upsertSyncGroup(group: SyncGroupRecord) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.deleteSyncGroupsOtherThan(group.groupId)
                    upsertSyncGroupInternal(group)
                }
            }
        }
    }

    override suspend fun updateGroupName(
        groupId: String,
        groupName: String,
        updatedAt: Long,
    ): Boolean =
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transactionWithResult {
                    queries.updateGroupName(
                        groupName = groupName,
                        updatedAt = updatedAt,
                        groupId = groupId,
                    )
                    queries.change().executeAsOne() > 0
                }
            }
        }

    override suspend fun deleteAllSyncGroups() {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.deleteAllSyncGroups()
                }
            }
        }
    }

    override suspend fun deleteSyncGroupById(groupId: String) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.deleteSyncGroupById(groupId)
                }
            }
        }
    }

    override suspend fun clearAllGroupStateAtomically() {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction { clearGroupStateInTransaction() }
            }
        }
    }

    // Only group-owned metadata is reset. Keep historical PasteDataEntity rows.
    private fun clearGroupStateInTransaction() {
        queries.deleteAllRosterEvents()
        queries.deleteAllGroupMembers()
        queries.deleteAllOriginWatermarks()
        queries.deleteAllSeenSyncEvents()
        queries.deleteAllPasteEventIndexes()
        queries.deleteAllPeerEndpointHealth()
        queries.deleteAllSyncGroups()
    }

    override suspend fun replaceActiveGroupAtomically(
        group: SyncGroupRecord,
        members: List<GroupMemberRecord>,
        events: List<GroupRosterEventRecord>,
    ) {
        require(members.all { it.groupId == group.groupId }) {
            "All members in replaceActiveGroupAtomically must belong to groupId=${group.groupId}"
        }
        require(events.all { it.groupId == group.groupId }) {
            "All events in replaceActiveGroupAtomically must belong to groupId=${group.groupId}"
        }
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    clearGroupStateInTransaction()
                    upsertSyncGroupInternal(group)
                    for (member in members) {
                        upsertGroupMemberInternal(member)
                    }
                    for (event in events) {
                        insertRosterEventIgnoreInternal(event)
                    }
                }
            }
        }
    }

    override suspend fun commitCompiledRosterAtomically(
        group: SyncGroupRecord,
        members: List<GroupMemberRecord>,
        newEvents: List<GroupRosterEventRecord>,
    ) {
        require(members.all { it.groupId == group.groupId }) {
            "All members in commitCompiledRosterAtomically must belong to groupId=${group.groupId}"
        }
        require(newEvents.all { it.groupId == group.groupId }) {
            "All events in commitCompiledRosterAtomically must belong to groupId=${group.groupId}"
        }
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    commitCompiledRosterInternal(group, members, newEvents)
                }
            }
        }
    }

    override suspend fun commitGroupUpdateAndMarkLegacyMigrated(
        group: SyncGroupRecord,
        members: List<GroupMemberRecord>,
        newEvents: List<GroupRosterEventRecord>,
        peerDeviceId: String,
        legacyAppInstanceId: String,
        updatedAt: Long,
    ) {
        require(members.all { it.groupId == group.groupId }) {
            "All members in commitGroupUpdateAndMarkLegacyMigrated must belong to groupId=${group.groupId}"
        }
        require(newEvents.all { it.groupId == group.groupId }) {
            "All events in commitGroupUpdateAndMarkLegacyMigrated must belong to groupId=${group.groupId}"
        }
        require(peerDeviceId.isNotBlank()) {
            "peerDeviceId must not be blank in commitGroupUpdateAndMarkLegacyMigrated"
        }
        require(legacyAppInstanceId.isNotBlank()) {
            "legacyAppInstanceId must not be blank in commitGroupUpdateAndMarkLegacyMigrated"
        }
        require(members.any { it.deviceId == peerDeviceId }) {
            "peerDeviceId=$peerDeviceId must be present in members for commitGroupUpdateAndMarkLegacyMigrated"
        }
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    commitCompiledRosterInternal(group, members, newEvents)
                    queries.markMigratedToV4(
                        legacyAppInstanceId = legacyAppInstanceId,
                        updatedAt = updatedAt,
                        groupId = group.groupId,
                        deviceId = peerDeviceId,
                    )
                    val marked = queries.change().executeAsOne() > 0
                    check(marked) {
                        "Failed to mark peerDeviceId=$peerDeviceId as migratedToV4 " +
                            "for legacyAppInstanceId=$legacyAppInstanceId"
                    }
                }
            }
        }
    }

    override suspend fun commitDedupProcessed(
        watermark: OriginWatermarkRecord,
        seenEvent: SeenSyncEventRecord,
        pruneBelowSeq: Long?,
        pasteEventIndex: PasteEventIndexRecord,
    ) {
        require(watermark.highSeq >= 0L) {
            "OriginWatermarkRecord.highSeq must be >= 0, got ${watermark.highSeq}"
        }
        require(watermark.seenBitmap.size == OriginWatermarkRecord.BITMAP_BYTES) {
            "OriginWatermarkRecord.seenBitmap must be ${OriginWatermarkRecord.BITMAP_BYTES} bytes, " +
                "got ${watermark.seenBitmap.size}"
        }
        require(
            seenEvent.groupId == watermark.groupId &&
                seenEvent.originDeviceId == watermark.originDeviceId,
        ) {
            "SeenSyncEventRecord (${seenEvent.groupId}, ${seenEvent.originDeviceId}) must match " +
                "watermark (${watermark.groupId}, ${watermark.originDeviceId})"
        }
        require(
            pasteEventIndex.groupId == watermark.groupId &&
                pasteEventIndex.originDeviceId == watermark.originDeviceId,
        ) {
            "PasteEventIndexRecord (${pasteEventIndex.groupId}, ${pasteEventIndex.originDeviceId}) must match " +
                "watermark (${watermark.groupId}, ${watermark.originDeviceId})"
        }
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.upsertWatermark(
                        groupId = watermark.groupId,
                        originDeviceId = watermark.originDeviceId,
                        highSeq = watermark.highSeq,
                        seenBitmap = watermark.seenBitmap,
                        updatedAt = watermark.updatedAt,
                    )
                    queries.insertSeenEventIgnore(
                        groupId = seenEvent.groupId,
                        originDeviceId = seenEvent.originDeviceId,
                        eventId = seenEvent.eventId,
                        originSeq = seenEvent.originSeq,
                        receivedAt = seenEvent.receivedAt,
                    )
                    if (pruneBelowSeq != null && pruneBelowSeq > 0L) {
                        queries.pruneSeenEventsBelowSeq(
                            groupId = watermark.groupId,
                            originDeviceId = watermark.originDeviceId,
                            minSeq = pruneBelowSeq,
                        )
                    }
                    queries.upsertPasteEventIndex(
                        groupId = pasteEventIndex.groupId,
                        originDeviceId = pasteEventIndex.originDeviceId,
                        eventId = pasteEventIndex.eventId,
                        originSeq = pasteEventIndex.originSeq,
                        contentSha256 = pasteEventIndex.contentSha256,
                        canonicalImageSha256 = pasteEventIndex.canonicalImageSha256,
                        pasteDataId = pasteEventIndex.pasteDataId,
                        transferState = pasteEventIndex.transferState,
                        manifestJson = pasteEventIndex.manifestJson,
                        createdAt = pasteEventIndex.createdAt,
                    )
                }
            }
        }
    }

    override suspend fun runInTransaction(block: () -> Unit) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    block()
                }
            }
        }
    }

    override suspend fun getMembersByGroupId(groupId: String): List<GroupMemberRecord> =
        withContext(ioDispatcher) {
            queries.getMembersByGroupId(groupId, GroupMemberRecord::mapper).executeAsList()
        }

    override suspend fun getMember(
        groupId: String,
        deviceId: String,
    ): GroupMemberRecord? =
        withContext(ioDispatcher) {
            queries.getMember(groupId, deviceId, GroupMemberRecord::mapper).executeAsOneOrNull()
        }

    override suspend fun getMemberByLegacyAppInstanceId(legacyAppInstanceId: String): GroupMemberRecord? =
        withContext(ioDispatcher) {
            queries
                .getMemberByLegacyAppInstanceId(legacyAppInstanceId, GroupMemberRecord::mapper)
                .executeAsOneOrNull()
        }

    override suspend fun isLegacyAppInstanceMigratedToV4(legacyAppInstanceId: String): Boolean =
        withContext(ioDispatcher) {
            queries.isLegacyAppInstanceMigratedToV4(legacyAppInstanceId).executeAsOne()
        }

    override suspend fun upsertGroupMember(member: GroupMemberRecord) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    upsertGroupMemberInternal(member)
                }
            }
        }
    }

    override suspend fun markMigratedToV4(
        groupId: String,
        deviceId: String,
        legacyAppInstanceId: String,
        updatedAt: Long,
    ): Boolean =
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transactionWithResult {
                    queries.markMigratedToV4(
                        legacyAppInstanceId = legacyAppInstanceId,
                        updatedAt = updatedAt,
                        groupId = groupId,
                        deviceId = deviceId,
                    )
                    queries.change().executeAsOne() > 0
                }
            }
        }

    override suspend fun updateMemberPermissions(
        groupId: String,
        deviceId: String,
        allowSend: Boolean,
        allowReceive: Boolean,
        updatedAt: Long,
    ): Boolean =
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transactionWithResult {
                    queries.updateMemberPermissions(
                        allowSend = allowSend,
                        allowReceive = allowReceive,
                        updatedAt = updatedAt,
                        groupId = groupId,
                        deviceId = deviceId,
                    )
                    queries.change().executeAsOne() > 0
                }
            }
        }

    override suspend fun updateMemberNoteName(
        groupId: String,
        deviceId: String,
        noteName: String?,
        updatedAt: Long,
    ): Boolean =
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transactionWithResult {
                    queries.updateMemberNoteName(
                        noteName = noteName,
                        updatedAt = updatedAt,
                        groupId = groupId,
                        deviceId = deviceId,
                    )
                    queries.change().executeAsOne() > 0
                }
            }
        }

    override suspend fun deleteMembersByGroupId(groupId: String) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.deleteMembersByGroupId(groupId)
                }
            }
        }
    }

    override suspend fun getRosterEventsByGroupId(groupId: String): List<GroupRosterEventRecord> =
        withContext(ioDispatcher) {
            queries.getRosterEventsByGroupId(groupId, GroupRosterEventRecord::mapper).executeAsList()
        }

    override suspend fun getRosterEventById(eventId: String): GroupRosterEventRecord? =
        withContext(ioDispatcher) {
            queries.getRosterEventById(eventId, GroupRosterEventRecord::mapper).executeAsOneOrNull()
        }

    override suspend fun getRosterEventIdsByGroupId(groupId: String): List<String> =
        withContext(ioDispatcher) {
            queries.getRosterEventIdsByGroupId(groupId).executeAsList()
        }

    override suspend fun insertRosterEventIgnore(event: GroupRosterEventRecord): Boolean =
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transactionWithResult {
                    insertRosterEventIgnoreInternal(event)
                    queries.change().executeAsOne() > 0
                }
            }
        }

    override suspend fun deleteRosterEventsByGroupId(groupId: String) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.deleteRosterEventsByGroupId(groupId)
                }
            }
        }
    }

    override suspend fun getEndpointsByDeviceId(deviceId: String): List<PeerEndpointHealthRecord> =
        withContext(ioDispatcher) {
            queries.getEndpointsByDeviceId(deviceId, PeerEndpointHealthRecord::mapper).executeAsList()
        }

    override suspend fun getAllEndpointHealth(): List<PeerEndpointHealthRecord> =
        withContext(ioDispatcher) {
            queries.getAllEndpointHealth(PeerEndpointHealthRecord::mapper).executeAsList()
        }

    override suspend fun upsertEndpointHealth(health: PeerEndpointHealthRecord) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.upsertEndpointHealth(
                        deviceId = health.deviceId,
                        endpoint = health.endpoint,
                        localRouteHintTier = health.localRouteHintTier.toLong(),
                        source = health.source,
                        ewmaRttMs = health.ewmaRttMs,
                        consecutiveFailures = health.consecutiveFailures.toLong(),
                        quarantineUntil = health.quarantineUntil,
                        lastSeenAt = health.lastSeenAt,
                    )
                }
            }
        }
    }

    override suspend fun deleteEndpointHealth(
        deviceId: String,
        endpoint: String,
    ) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.deleteEndpointHealth(deviceId = deviceId, endpoint = endpoint)
                }
            }
        }
    }

    override suspend fun deleteEndpointsByDeviceId(deviceId: String) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.deleteEndpointsByDeviceId(deviceId)
                }
            }
        }
    }

    override suspend fun clearQuarantineByDeviceId(deviceId: String) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.clearQuarantineByDeviceId(deviceId)
                }
            }
        }
    }

    override suspend fun clearAllQuarantines() {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.clearAllQuarantines()
                }
            }
        }
    }

    override suspend fun getAllWatermarksByGroupId(groupId: String): List<OriginWatermarkRecord> =
        withContext(ioDispatcher) {
            queries
                .getAllWatermarksByGroupId(groupId, OriginWatermarkRecord::mapper)
                .executeAsList()
                .map(::validateWatermarkOnRead)
        }

    override suspend fun getWatermark(
        groupId: String,
        originDeviceId: String,
    ): OriginWatermarkRecord? =
        withContext(ioDispatcher) {
            queries
                .getWatermark(groupId, originDeviceId, OriginWatermarkRecord::mapper)
                .executeAsOneOrNull()
                ?.let(::validateWatermarkOnRead)
        }

    override suspend fun upsertWatermark(watermark: OriginWatermarkRecord) {
        require(watermark.highSeq >= 0L) {
            "OriginWatermarkRecord.highSeq must be >= 0, got ${watermark.highSeq}"
        }
        require(watermark.seenBitmap.size == OriginWatermarkRecord.BITMAP_BYTES) {
            "OriginWatermarkRecord.seenBitmap must be ${OriginWatermarkRecord.BITMAP_BYTES} bytes, " +
                "got ${watermark.seenBitmap.size}"
        }
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.upsertWatermark(
                        groupId = watermark.groupId,
                        originDeviceId = watermark.originDeviceId,
                        highSeq = watermark.highSeq,
                        seenBitmap = watermark.seenBitmap,
                        updatedAt = watermark.updatedAt,
                    )
                }
            }
        }
    }

    override suspend fun allocateNextOriginSeq(
        groupId: String,
        originDeviceId: String,
        updatedAtMs: Long,
    ): Long {
        require(groupId.isNotBlank()) { "groupId must not be blank" }
        require(originDeviceId.isNotBlank()) { "originDeviceId must not be blank" }
        return withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transactionWithResult {
                    val existing =
                        queries
                            .getWatermark(groupId, originDeviceId, OriginWatermarkRecord::mapper)
                            .executeAsOneOrNull()
                            ?.let(::validateWatermarkOnRead)
                    val currentHighSeq = existing?.highSeq ?: 0L
                    check(currentHighSeq < Long.MAX_VALUE) {
                        "OriginWatermark highSeq overflow for groupId=$groupId originDeviceId=$originDeviceId"
                    }
                    val nextSeq = currentHighSeq + 1L
                    val nextBitmap =
                        if (existing == null) {
                            ByteArray(OriginWatermarkRecord.BITMAP_BYTES).also {
                                it[OriginWatermarkRecord.BITMAP_BYTES - 1] = 1
                            }
                        } else {
                            shiftBigEndianBitmapLeftByOneAndSetBitZero(existing.seenBitmap)
                        }
                    queries.upsertWatermark(
                        groupId = groupId,
                        originDeviceId = originDeviceId,
                        highSeq = nextSeq,
                        seenBitmap = nextBitmap,
                        updatedAt = updatedAtMs,
                    )
                    nextSeq
                }
            }
        }
    }

    override suspend fun deleteWatermarksByGroupId(groupId: String) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.deleteWatermarksByGroupId(groupId)
                }
            }
        }
    }

    override suspend fun existsSeenEvent(
        groupId: String,
        originDeviceId: String,
        eventId: String,
    ): Boolean =
        withContext(ioDispatcher) {
            queries.existsSeenEvent(groupId, originDeviceId, eventId).executeAsOne()
        }

    override suspend fun insertSeenEventIgnore(event: SeenSyncEventRecord): Boolean =
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transactionWithResult {
                    queries.insertSeenEventIgnore(
                        groupId = event.groupId,
                        originDeviceId = event.originDeviceId,
                        eventId = event.eventId,
                        originSeq = event.originSeq,
                        receivedAt = event.receivedAt,
                    )
                    queries.change().executeAsOne() > 0
                }
            }
        }

    override suspend fun pruneSeenEventsBelowSeq(
        groupId: String,
        originDeviceId: String,
        minSeq: Long,
    ) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.pruneSeenEventsBelowSeq(
                        groupId = groupId,
                        originDeviceId = originDeviceId,
                        minSeq = minSeq,
                    )
                }
            }
        }
    }

    override suspend fun deleteSeenEventsByGroupId(groupId: String) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.deleteSeenEventsByGroupId(groupId)
                }
            }
        }
    }

    override suspend fun getPasteEventByKey(
        groupId: String,
        originDeviceId: String,
        eventId: String,
    ): PasteEventIndexRecord? =
        withContext(ioDispatcher) {
            queries
                .getPasteEventByKey(
                    groupId,
                    originDeviceId,
                    eventId,
                    PasteEventIndexRecord::mapper,
                ).executeAsOneOrNull()
        }

    override suspend fun getPasteEventByPasteDataId(pasteDataId: Long): PasteEventIndexRecord? =
        withContext(ioDispatcher) {
            queries.getPasteEventByPasteDataId(pasteDataId, PasteEventIndexRecord::mapper).executeAsOneOrNull()
        }

    override suspend fun getLocalOriginPasteEventByPasteDataId(
        groupId: String,
        originDeviceId: String,
        pasteDataId: Long,
    ): PasteEventIndexRecord? =
        withContext(ioDispatcher) {
            queries
                .getLocalOriginPasteEventByPasteDataId(
                    groupId,
                    originDeviceId,
                    pasteDataId,
                    PasteEventIndexRecord::mapper,
                ).executeAsOneOrNull()
        }

    override suspend fun getPasteEventByOriginSeq(
        groupId: String,
        originDeviceId: String,
        originSeq: Long,
    ): PasteEventIndexRecord? =
        withContext(ioDispatcher) {
            queries
                .getPasteEventByOriginSeq(
                    groupId,
                    originDeviceId,
                    originSeq,
                    PasteEventIndexRecord::mapper,
                ).executeAsOneOrNull()
        }

    override suspend fun getPasteEventsForOriginAboveSeq(
        groupId: String,
        originDeviceId: String,
        afterSeq: Long,
        limit: Long,
    ): List<PasteEventIndexRecord> =
        withContext(ioDispatcher) {
            queries
                .getPasteEventsForOriginAboveSeq(
                    groupId,
                    originDeviceId,
                    afterSeq,
                    limit,
                    PasteEventIndexRecord::mapper,
                ).executeAsList()
        }

    override suspend fun getCatchupPasteEventsForOrigin(
        groupId: String,
        originDeviceId: String,
        afterSeq: Long,
        minCreatedAt: Long,
        limit: Long,
    ): List<PasteEventIndexRecord> =
        withContext(ioDispatcher) {
            queries
                .getCatchupPasteEventsForOrigin(
                    groupId,
                    originDeviceId,
                    afterSeq,
                    minCreatedAt,
                    limit,
                    PasteEventIndexRecord::mapper,
                ).executeAsList()
        }

    override suspend fun getRecentPasteEventsByGroupId(
        groupId: String,
        limit: Long,
    ): List<PasteEventIndexRecord> =
        withContext(ioDispatcher) {
            queries
                .getRecentPasteEventsByGroupId(groupId, limit, PasteEventIndexRecord::mapper)
                .executeAsList()
        }

    override suspend fun upsertPasteEventIndex(record: PasteEventIndexRecord) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.upsertPasteEventIndex(
                        groupId = record.groupId,
                        originDeviceId = record.originDeviceId,
                        eventId = record.eventId,
                        originSeq = record.originSeq,
                        contentSha256 = record.contentSha256,
                        canonicalImageSha256 = record.canonicalImageSha256,
                        pasteDataId = record.pasteDataId,
                        transferState = record.transferState,
                        manifestJson = record.manifestJson,
                        createdAt = record.createdAt,
                    )
                }
            }
        }
    }

    override suspend fun updatePasteEventTransferState(
        groupId: String,
        originDeviceId: String,
        eventId: String,
        transferState: String,
        manifestJson: String?,
        pasteDataId: Long?,
    ): Boolean =
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transactionWithResult {
                    queries.updatePasteEventTransferState(
                        transferState = transferState,
                        manifestJson = manifestJson,
                        pasteDataId = pasteDataId,
                        groupId = groupId,
                        originDeviceId = originDeviceId,
                        eventId = eventId,
                    )
                    queries.change().executeAsOne() > 0
                }
            }
        }

    override suspend fun deletePasteEventsByGroupId(groupId: String) {
        withContext(ioDispatcher) {
            writeMutex.withLock {
                database.transaction {
                    queries.deletePasteEventsByGroupId(groupId)
                }
            }
        }
    }

    private fun commitCompiledRosterInternal(
        group: SyncGroupRecord,
        members: List<GroupMemberRecord>,
        newEvents: List<GroupRosterEventRecord>,
    ) {
        val existingByDeviceId =
            queries
                .getMembersByGroupId(group.groupId, GroupMemberRecord::mapper)
                .executeAsList()
                .associateBy { it.deviceId }

        queries.deleteSyncGroupsOtherThan(group.groupId)
        upsertSyncGroupInternal(group)

        for (event in newEvents) {
            insertRosterEventIgnoreInternal(event)
        }

        val incomingDeviceIds = HashSet<String>(members.size)
        for (member in members) {
            incomingDeviceIds.add(member.deviceId)
            val existing = existingByDeviceId[member.deviceId]
            val merged =
                if (existing != null) {
                    member.copy(
                        // Preserve local-only preferences and the monotonic v4 downgrade lock.
                        allowSend = existing.allowSend,
                        allowReceive = existing.allowReceive,
                        noteName = existing.noteName ?: member.noteName,
                        legacyAppInstanceId = existing.legacyAppInstanceId ?: member.legacyAppInstanceId,
                        migratedToV4 = existing.migratedToV4 || member.migratedToV4,
                    )
                } else {
                    member
                }
            upsertGroupMemberInternal(merged)
        }

        for (existingDeviceId in existingByDeviceId.keys) {
            if (existingDeviceId !in incomingDeviceIds) {
                queries.deleteMember(groupId = group.groupId, deviceId = existingDeviceId)
            }
        }
    }

    private fun validateWatermarkOnRead(record: OriginWatermarkRecord): OriginWatermarkRecord {
        check(record.highSeq >= 0L) {
            "Corrupt OriginWatermarkEntity row for groupId=${record.groupId} " +
                "originDeviceId=${record.originDeviceId}: highSeq=${record.highSeq} < 0"
        }
        check(record.seenBitmap.size == OriginWatermarkRecord.BITMAP_BYTES) {
            "Corrupt OriginWatermarkEntity row for groupId=${record.groupId} " +
                "originDeviceId=${record.originDeviceId}: seenBitmap length=${record.seenBitmap.size} != " +
                "${OriginWatermarkRecord.BITMAP_BYTES}"
        }
        return record
    }

    private fun shiftBigEndianBitmapLeftByOneAndSetBitZero(source: ByteArray): ByteArray {
        val result = ByteArray(OriginWatermarkRecord.BITMAP_BYTES)
        var carry = 1
        for (i in OriginWatermarkRecord.BITMAP_BYTES - 1 downTo 0) {
            val unsigned = source[i].toInt() and 0xFF
            result[i] = (((unsigned shl 1) and 0xFF) or carry).toByte()
            carry = (unsigned ushr 7) and 1
        }
        return result
    }

    private fun upsertSyncGroupInternal(group: SyncGroupRecord) {
        queries.upsertSyncGroup(
            groupId = group.groupId,
            groupName = group.groupName,
            localDeviceId = group.localDeviceId,
            epoch = group.epoch,
            activeKeyEpoch = group.activeKeyEpoch,
            activeKeyEventId = group.activeKeyEventId,
            headHashesJson = group.headHashesJson,
            compileStatus = group.compileStatus,
            activeGskEnc = group.activeGskEnc,
            groupHintKeyEnc = group.groupHintKeyEnc,
            compiledRosterJson = group.compiledRosterJson,
            updatedAt = group.updatedAt,
        )
    }

    private fun upsertGroupMemberInternal(member: GroupMemberRecord) {
        queries.upsertGroupMember(
            groupId = member.groupId,
            deviceId = member.deviceId,
            legacyAppInstanceId = member.legacyAppInstanceId,
            migratedToV4 = member.migratedToV4,
            displayName = member.displayName,
            noteName = member.noteName,
            platform = member.platform,
            role = member.role,
            state = member.state,
            signPublicKey = member.signPublicKey,
            kxPublicKey = member.kxPublicKey,
            machineHint = member.machineHint,
            addEventId = member.addEventId,
            endorsementsJson = member.endorsementsJson,
            allowSend = member.allowSend,
            allowReceive = member.allowReceive,
            updatedAt = member.updatedAt,
        )
    }

    private fun insertRosterEventIgnoreInternal(event: GroupRosterEventRecord) {
        queries.insertRosterEventIgnore(
            eventId = event.eventId,
            groupId = event.groupId,
            height = event.height,
            eventBytes = event.eventBytes,
            receivedAt = event.receivedAt,
        )
    }
}

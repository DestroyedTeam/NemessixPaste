package com.destroyedteam.nemessixpaste.syncv4.group

import com.destroyedteam.nemessixpaste.db.secure.SecureIO
import com.destroyedteam.nemessixpaste.db.sync.SyncRuntimeInfoDao
import com.destroyedteam.nemessixpaste.db.syncgroup.GroupMemberRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.GroupRosterEventRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupDao
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupRecord
import com.destroyedteam.nemessixpaste.secure.SyncSecretBox
import com.destroyedteam.nemessixpaste.syncv4.contracts.RosterSyncTransport
import com.destroyedteam.nemessixpaste.syncv4.crypto.SyncV4CryptoGateway
import com.destroyedteam.nemessixpaste.syncv4.routing.ActivePeerChannel
import com.destroyedteam.nemessixpaste.utils.DateUtils
import com.destroyedteam.nemessixpaste.utils.getCodecsUtils
import dev.whyoleg.cryptography.random.CryptographyRandom
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

@Serializable
data class GskVaultEntry(
    val gskB64: String,
    val insertedAtMs: Long,
    val authorDeviceId: String,
)

@Serializable
internal data class SealedGskVaultPayload(
    val version: Int = 1,
    val localIdentity: LocalV4Identity? = null,
    val entries: Map<String, GskVaultEntry> = emptyMap(),
)

/**
 * In-memory + serializable `(keyEpoch, keyEventId)` GSK grace vault (RFC-004 v2.1 §2.5.2, R2-AG-02).
 *
 * Keeps the active key epoch plus up to [MAX_EPOCH_DELTA] preceding epochs within the
 * [GRACE_WINDOW_MS] (5-minute) grace window, and immediately evicts any GSK whose
 * `keyEventId` is no longer present in `compiledRoster.validKeyRotations` (e.g. pruned by
 * revocation causal cut).
 */
class GskGraceVault(
    initialEntries: Map<String, GskVaultEntry> = emptyMap(),
) {
    private val entries = LinkedHashMap<String, GskVaultEntry>(initialEntries)

    fun put(
        keyEpoch: Long,
        keyEventId: String,
        gskB64: String,
        authorDeviceId: String,
        insertedAtMs: Long,
    ) {
        val k = compositeKey(keyEpoch, keyEventId)
        val existing = entries[k]
        if (existing == null || existing.gskB64 != gskB64) {
            entries[k] =
                GskVaultEntry(
                    gskB64 = gskB64,
                    insertedAtMs = existing?.insertedAtMs ?: insertedAtMs,
                    authorDeviceId = authorDeviceId,
                )
        }
    }

    fun get(
        keyEpoch: Long,
        keyEventId: String,
    ): GskVaultEntry? = entries[compositeKey(keyEpoch, keyEventId)]

    fun resolve(
        keyEpoch: Long,
        keyEventId: String,
        activeKeyEpoch: Long,
        activeKeyEventId: String,
        validKeyEventIds: Set<String>,
        nowMs: Long,
    ): String? {
        if (validKeyEventIds.isNotEmpty() && keyEventId !in validKeyEventIds) {
            entries.remove(compositeKey(keyEpoch, keyEventId))
            return null
        }
        val entry = entries[compositeKey(keyEpoch, keyEventId)] ?: return null
        if (keyEpoch == activeKeyEpoch && keyEventId == activeKeyEventId) {
            return entry.gskB64
        }
        if (activeKeyEpoch - keyEpoch > MAX_EPOCH_DELTA) {
            entries.remove(compositeKey(keyEpoch, keyEventId))
            return null
        }
        if (keyEpoch < activeKeyEpoch && nowMs - entry.insertedAtMs > GRACE_WINDOW_MS) {
            entries.remove(compositeKey(keyEpoch, keyEventId))
            return null
        }
        return entry.gskB64
    }

    fun prune(
        activeKeyEpoch: Long,
        activeKeyEventId: String,
        validKeyEventIds: Set<String>,
        nowMs: Long,
    ): Int {
        var removed = 0
        val iter = entries.entries.iterator()
        while (iter.hasNext()) {
            val (k, entry) = iter.next()
            val sep = k.indexOf(':')
            if (sep <= 0) {
                iter.remove()
                removed++
                continue
            }
            val epoch = k.substring(0, sep).toLongOrNull()
            val eventId = k.substring(sep + 1)
            if (epoch == null) {
                iter.remove()
                removed++
                continue
            }
            if (eventId !in validKeyEventIds) {
                iter.remove()
                removed++
                continue
            }
            val isActive = epoch == activeKeyEpoch && eventId == activeKeyEventId
            if (!isActive) {
                val tooOldEpoch = activeKeyEpoch - epoch > MAX_EPOCH_DELTA
                val graceExpired = epoch < activeKeyEpoch && nowMs - entry.insertedAtMs > GRACE_WINDOW_MS
                if (tooOldEpoch || graceExpired) {
                    iter.remove()
                    removed++
                }
            }
        }
        return removed
    }

    fun snapshot(): Map<String, GskVaultEntry> = entries.toMap()

    fun replaceAll(newEntries: Map<String, GskVaultEntry>) {
        entries.clear()
        entries.putAll(newEntries)
    }

    companion object {
        const val MAX_EPOCH_DELTA: Long = 2L
        const val GRACE_WINDOW_MS: Long = 300_000L

        fun compositeKey(
            keyEpoch: Long,
            keyEventId: String,
        ): String = "$keyEpoch:$keyEventId"
    }
}

@Serializable
data class RosterSyncRequest(
    val action: String, // "DIGEST" | "PUSH_EVENTS" | "PULL_MISSING"
    val groupId: String,
    val headHashes: List<String> = emptyList(),
    val eventsJson: List<String> = emptyList(),
    val knownEventIds: List<String> = emptyList(),
    val loserProofsByHash: Map<String, List<String>> = emptyMap(),
)

@Serializable
data class RosterSyncResponse(
    val ok: Boolean,
    val groupId: String,
    val headHashes: List<String> = emptyList(),
    val eventsJson: List<String> = emptyList(),
    val compileStatus: String? = null,
    val errorCode: String? = null,
    val message: String? = null,
)

/**
 * Frozen M1B `RosterSyncTransport` implementation exchanging signed roster digests & events
 * over L1 Noise_XX HTTP/WS transport (`POST /sync/v4/roster/sync`).
 */
class PeerGossipRosterTransport(
    private val sendRosterSyncRequest: suspend (peerDeviceId: String, requestJson: String) -> Result<String>,
) : RosterSyncTransport {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    override val transportId: String = "peer-gossip-l1"

    override suspend fun sendRosterDigest(
        peerDeviceId: String,
        groupId: String,
        headHashes: List<String>,
    ): Result<Unit> {
        val req =
            RosterSyncRequest(
                action = ACTION_DIGEST,
                groupId = groupId,
                headHashes = headHashes.distinct().sorted(),
            )
        return sendRosterSyncRequest(peerDeviceId, json.encodeToString(req)).mapCatching { raw ->
            val resp = json.decodeFromString<RosterSyncResponse>(raw)
            if (!resp.ok) error(resp.errorCode ?: resp.message ?: "ROSTER_DIGEST_REJECTED")
        }
    }

    override suspend fun sendRosterEvents(
        peerDeviceId: String,
        groupId: String,
        eventsJson: List<String>,
    ): Result<Unit> {
        val req =
            RosterSyncRequest(
                action = ACTION_PUSH_EVENTS,
                groupId = groupId,
                eventsJson = eventsJson,
            )
        return sendRosterSyncRequest(peerDeviceId, json.encodeToString(req)).mapCatching { raw ->
            val resp = json.decodeFromString<RosterSyncResponse>(raw)
            if (!resp.ok) error(resp.errorCode ?: resp.message ?: "ROSTER_EVENTS_REJECTED")
        }
    }

    override suspend fun requestMissingEvents(
        peerDeviceId: String,
        groupId: String,
        knownEventIds: Set<String>,
    ): Result<List<String>> {
        val req =
            RosterSyncRequest(
                action = ACTION_PULL_MISSING,
                groupId = groupId,
                knownEventIds = knownEventIds.sorted(),
            )
        return sendRosterSyncRequest(peerDeviceId, json.encodeToString(req)).mapCatching { raw ->
            val resp = json.decodeFromString<RosterSyncResponse>(raw)
            if (!resp.ok) error(resp.errorCode ?: resp.message ?: "ROSTER_PULL_FAILED")
            resp.eventsJson
        }
    }

    companion object {
        const val ACTION_DIGEST = "DIGEST"
        const val ACTION_PUSH_EVENTS = "PUSH_EVENTS"
        const val ACTION_PULL_MISSING = "PULL_MISSING"
    }
}

/**
 * Default implementation of [SyncGroupService] (RFC-004 v2.1 §§2, 3, 6.1).
 *
 * Delegates 100% of Ed25519/X25519 cryptography, `compile_roster`, `wrap_gsk_batch`,
 * `unwrap_gsk`, `select_rotation_leader`, and `choose_merge_winner` to [SyncV4CryptoGateway],
 * persists encrypted secrets via [SyncSecretBox], and enforces the single-active-group
 * invariant atomically via [SyncGroupDao].
 */
class DefaultSyncGroupService(
    private val crypto: SyncV4CryptoGateway,
    private val syncGroupDao: SyncGroupDao,
    private val secretBox: SyncSecretBox,
    private val localDeviceNameProvider: () -> String,
    private val localPlatformProvider: () -> String,
    private val defaultGroupNameProvider: () -> String = { "${localDeviceNameProvider()}'s SyncGroup" },
    private val localHardwareUuidProvider: () -> ByteArray? = { null },
    private val secureIO: SecureIO? = null,
    private val legacySyncRuntimeInfoDao: SyncRuntimeInfoDao? = null,
    private val localLegacyAppInstanceIdProvider: () -> String = { "" },
    private val onMemberRevoked: (suspend (revokedDeviceId: String) -> Unit)? = null,
    private val onRosterMutated: (suspend (groupId: String) -> Unit)? = null,
    private val onRequestLegacyUpgrade: (suspend (legacyPeer: LegacyBridgePeerView) -> Result<SyncGroupRecord>)? = null,
    private val nowMs: () -> Long = { DateUtils.nowEpochMilliseconds() },
) : SyncGroupService {
    private val logger = KotlinLogging.logger {}
    private val codecs = getCodecsUtils()
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    private val mutex = Mutex()
    var onLocalIdentityRotated: (suspend (oldDeviceId: String, newDeviceId: String) -> Unit)? = null
    private var cachedIdentity: LocalV4Identity? = null
    private var lastEventReceivedAtMs: Long = 0L
    private val gskVault = GskGraceVault()
    private val activeChannelsMap = LinkedHashMap<String, ActivePeerChannel>()

    private data class LegacyUpgradeApproval(
        val verificationCode: String,
        val expiresAtMs: Long,
    )

    private val approvedLegacyUpgrades = LinkedHashMap<String, LegacyUpgradeApproval>()
    private val pendingLegacyUpgradePrompts = LinkedHashSet<String>()

    private val _status = MutableStateFlow<SyncGroupStatusSnapshot?>(null)
    override val status: StateFlow<SyncGroupStatusSnapshot?> = _status.asStateFlow()

    override suspend fun ensureInitialized(): SyncGroupRecord = mutex.withLock { ensureInitializedLocked() }

    private suspend fun ensureInitializedLocked(): SyncGroupRecord {
        val existing = syncGroupDao.getActiveSyncGroup()
        if (existing != null) {
            loadVaultFromGroupLocked(existing)
            val validIds = extractValidKeyEventIdsFromCompiledJson(existing.compiledRosterJson)
            val effectiveGroup =
                if (validIds.isNotEmpty()) {
                    val now = nowMs()
                    val pruned =
                        gskVault.prune(
                            activeKeyEpoch = existing.activeKeyEpoch,
                            activeKeyEventId = existing.activeKeyEventId,
                            validKeyEventIds = validIds,
                            nowMs = now,
                        )
                    if (pruned > 0) {
                        val identity = getOrCreateIdentityLocked()
                        val updated =
                            existing.copy(
                                activeGskEnc = sealVaultLocked(identity),
                                updatedAt = now,
                            )
                        syncGroupDao.upsertSyncGroup(updated)
                        updated
                    } else {
                        existing
                    }
                } else {
                    existing
                }
            publishSnapshotLocked(effectiveGroup)
            return effectiveGroup
        }
        val identity = getOrCreateIdentityLocked()
        val groupId = crypto.generateGroupId().getOrThrow()
        val groupHintKeyB64 = crypto.generateGroupHintKey().getOrThrow()
        val groupName = defaultGroupNameProvider().ifBlank { "My SyncGroup" }
        val machineHint = computeLocalMachineHintOrNull(groupHintKeyB64)
        val now = nowMs()

        val wrapResp =
            crypto
                .wrapGskBatch(
                    buildJsonObject {
                        put("groupId", groupId)
                        put("newKeyEpoch", 1L)
                        put("eventHeight", 1L)
                        put("parentEventIds", JsonArray(emptyList()))
                        put("actorDeviceId", identity.deviceId)
                        put(
                            "recipients",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("deviceId", identity.deviceId)
                                        put("kxPubB64", identity.kxPublicKeyB64)
                                    },
                                )
                            },
                        )
                    }.toString(),
                ).getOrThrow()
        val initialGskB64 = wrapResp["gskB64"]!!.jsonPrimitive.content
        val keyRotationObj = wrapResp["keyRotation"]!!.jsonObject

        val genesisOp =
            buildJsonObject {
                put("type", "GENESIS")
                put("groupName", groupName)
                put("creatorDisplayName", localDeviceNameProvider().ifBlank { "NemessixPaste Device" })
                put("creatorPlatform", localPlatformProvider().ifBlank { "Desktop" })
                put("creatorSignPub", codecs.base64Decode(identity.signPublicKeyB64).toUnsignedJsonArray())
                put("creatorKxPub", codecs.base64Decode(identity.kxPublicKeyB64).toUnsignedJsonArray())
                if (machineHint != null) {
                    put("computedMachineHint", machineHint)
                } else {
                    put("computedMachineHint", JsonNull)
                }
                put("keyRotation", keyRotationObj)
            }

        val built =
            crypto
                .buildAndSignRosterEvent(
                    buildJsonObject {
                        put("groupId", groupId)
                        put("height", 1L)
                        put("parentEventIds", JsonArray(emptyList()))
                        put("actorDeviceId", identity.deviceId)
                        put("actorSignSecretB64", identity.signSecretKeyB64)
                        put("displayTimestampMs", now)
                        put("op", genesisOp)
                    }.toString(),
                ).getOrThrow()
        val genesisEventObj = built["event"]!!.jsonObject
        val genesisEventJson = genesisEventObj.toString()
        val genesisEventId = genesisEventObj["eventId"]!!.jsonPrimitive.content

        val compiled = compileEventsOrThrow(listOf(genesisEventObj), emptyMap())
        gskVault.replaceAll(emptyMap())
        gskVault.put(1L, genesisEventId, initialGskB64, identity.deviceId, now)

        val sealedVault = sealVaultLocked(identity)
        val sealedHintKey = secretBox.seal(codecs.base64Decode(groupHintKeyB64))
        val groupRecord =
            buildGroupRecord(
                compiled = compiled,
                groupNameOverride = groupName,
                localDeviceId = identity.deviceId,
                activeGskEnc = sealedVault,
                groupHintKeyEnc = sealedHintKey,
                now = now,
            )
        val memberRecords = mapCompiledMembers(groupId, compiled, emptyMap(), now)
        val receivedAtMs = nextMonotonicReceivedAtMs(groupId, now)
        val eventRecords =
            listOf(
                GroupRosterEventRecord(
                    eventId = genesisEventId,
                    groupId = groupId,
                    height = 1L,
                    eventBytes = genesisEventJson.encodeToByteArray(),
                    receivedAt = receivedAtMs,
                ),
            )

        syncGroupDao.replaceActiveGroupAtomically(groupRecord, memberRecords, eventRecords)
        publishSnapshotLocked(groupRecord)
        logger.info { "Initialized SyncGroup v4 groupId=$groupId localDeviceId=${identity.deviceId}" }
        return groupRecord
    }

    override suspend fun getLocalIdentity(): LocalV4Identity =
        mutex.withLock {
            getOrCreateIdentityLocked()
        }

    override suspend fun getActiveGroup(): SyncGroupRecord {
        val current = syncGroupDao.getActiveSyncGroup()
        return current ?: ensureInitialized()
    }

    override suspend fun getActiveMembers(): List<GroupMemberRecord> {
        val group = getActiveGroup()
        return syncGroupDao
            .getMembersByGroupId(group.groupId)
            .filter { it.state == GroupMemberRecord.STATE_ACTIVE }
    }

    override suspend fun getAllRosterEventsJson(): List<String> {
        val group = getActiveGroup()
        return syncGroupDao
            .getRosterEventsByGroupId(group.groupId)
            .map { it.eventBytes.decodeToString() }
    }

    override suspend fun isDeviceRevoked(deviceId: String): Boolean =
        mutex.withLock {
            val group = syncGroupDao.getActiveSyncGroup() ?: return@withLock false
            syncGroupDao.getMember(group.groupId, deviceId)?.state == GroupMemberRecord.STATE_REVOKED
        }

    override suspend fun resetMembershipAndRotateIdentity(reason: String): Result<SyncGroupRecord> =
        runCatching {
            val (oldDeviceId, record) = mutex.withLock { resetMembershipAndRotateIdentityLocked(reason) }
            notifyLocalIdentityRotated(oldDeviceId, record.localDeviceId)
            record
        }

    private suspend fun resetMembershipAndRotateIdentityLocked(reason: String): Pair<String, SyncGroupRecord> {
        val oldDeviceId = cachedIdentity?.deviceId ?: syncGroupDao.getActiveSyncGroup()?.localDeviceId.orEmpty()
        // Validate the replacement before discarding any persisted membership.
        val fresh = generateLocalIdentity()
        check(fresh.deviceId.isNotBlank() && fresh.deviceId != oldDeviceId) { "Identity rotation failed" }
        // Remove the stale mirror while the sealed group vault can still recover the old identity.
        secureIO?.deleteCryptPublicKey(LOCAL_V4_IDENTITY_STORAGE_KEY)
        syncGroupDao.clearAllGroupStateAtomically()
        cachedIdentity = null
        gskVault.replaceAll(emptyMap())
        activeChannelsMap.clear()
        approvedLegacyUpgrades.clear()
        pendingLegacyUpgradePrompts.clear()
        _status.value = null
        cachedIdentity = fresh
        persistIdentityMirrorLocked(fresh)
        val record = ensureInitializedLocked()
        check(record.localDeviceId == fresh.deviceId) { "Fresh SyncGroup identity mismatch" }
        logger.info { "Rotated local SyncGroup identity ($reason)" }
        return oldDeviceId to record
    }

    private suspend fun notifyLocalIdentityRotated(
        oldDeviceId: String,
        newDeviceId: String,
    ) {
        runCatching { onLocalIdentityRotated?.invoke(oldDeviceId, newDeviceId) }
            .onFailure { logger.warn(it) { "onLocalIdentityRotated callback failed" } }
    }

    override suspend fun renameGroup(newName: String): Result<Unit> =
        runCatching {
            require(newName.length <= MAX_RAW_GROUP_NAME_CHARS) {
                "Group name raw input must not exceed $MAX_RAW_GROUP_NAME_CHARS characters"
            }
            require(newName.none(::isForbiddenGroupNameChar)) {
                "Group name must not contain control or bidirectional override characters"
            }
            val trimmed = newName.trim()
            require(!hasUnpairedSurrogate(trimmed)) {
                "Group name contains invalid unpaired UTF-16 surrogate"
            }
            // Rust counts Unicode scalar values, so a surrogate pair counts once.
            require(trimmed.count { !it.isLowSurrogate() } in 1..MAX_GROUP_NAME_SCALARS) {
                "Group name must be 1..$MAX_GROUP_NAME_SCALARS characters"
            }
            val updatedRecord =
                mutex.withLock {
                    val group = requireActiveGroupLocked()
                    loadVaultFromGroupLocked(group)
                    val identity = getOrCreateIdentityLocked()
                    val events = loadRosterEventObjectsLocked(group.groupId)
                    val before = compileEventsOrThrow(events, emptyMap())
                    check(before.compileStatus == SyncGroupRecord.STATUS_CONVERGED) {
                        "Cannot rename SyncGroup while roster status is ${before.compileStatus}"
                    }
                    val parents = before.headHashes.distinct().sorted()
                    val now = nowMs()
                    val event =
                        buildSignedEvent(
                            groupId = group.groupId,
                            height = computeNextHeight(parents, events, before.epoch),
                            parentEventIds = parents,
                            identity = identity,
                            displayTimestampMs = now,
                            op =
                                buildJsonObject {
                                    put("type", "RENAME_GROUP")
                                    put("newGroupName", trimmed)
                                },
                        )
                    val compiled = compileEventsOrThrow(events + event, emptyMap())
                    commitCompiledUpdateLocked(
                        existingGroup = group,
                        identity = identity,
                        compiled = compiled,
                        newEvents = listOf(event),
                        now = now,
                        groupNameOverride = compiled.groupName,
                    )
                }
            notifyRosterMutated(updatedRecord.groupId)
        }

    override suspend fun addOrReplaceMember(
        joinIntentJson: String,
        computedMachineHint: String?,
        replaceDeviceId: String?,
    ): Result<SyncGroupRecord> =
        runCatching {
            var revokedPeerToEvict: String? = null
            val resultRecord =
                mutex.withLock {
                    val group = requireActiveGroupLocked()
                    loadVaultFromGroupLocked(group)
                    val identity = getOrCreateIdentityLocked()
                    val existingEvents = loadRosterEventObjectsLocked(group.groupId)
                    val compiledBefore = compileEventsOrThrow(existingEvents, emptyMap())

                    val joinIntentObj = json.parseToJsonElement(joinIntentJson).jsonObject
                    val targetDeviceId = joinIntentObj["targetDeviceId"]!!.jsonPrimitive.content
                    val targetKxPubBytes = joinIntentObj["targetKxPub"]!!.jsonArray.toByteArrayFromUnsigned()
                    val targetKxPubB64 = codecs.base64Encode(targetKxPubBytes)

                    val parents = compiledBefore.headHashes.distinct().sorted()
                    val nextHeight = computeNextHeight(parents, existingEvents, compiledBefore.epoch)
                    val newKeyEpoch = compiledBefore.activeKeyEpoch + 1L
                    val now = nowMs()

                    val recipients = LinkedHashMap<String, String>()
                    compiledBefore.activeMembers.forEach { m ->
                        if (replaceDeviceId == null || m.deviceId != replaceDeviceId) {
                            recipients[m.deviceId] = codecs.base64Encode(m.kxPublicKey)
                        }
                    }
                    recipients[targetDeviceId] = targetKxPubB64

                    val wrapResp =
                        wrapGskForRecipients(
                            groupId = group.groupId,
                            newKeyEpoch = newKeyEpoch,
                            eventHeight = nextHeight,
                            parentEventIds = parents,
                            actorDeviceId = identity.deviceId,
                            recipients = recipients,
                        )
                    val freshGskB64 = wrapResp["gskB64"]!!.jsonPrimitive.content
                    val keyRotationObj = wrapResp["keyRotation"]!!.jsonObject

                    val opObj =
                        if (replaceDeviceId != null) {
                            revokedPeerToEvict = replaceDeviceId
                            buildJsonObject {
                                put("type", "REPLACE_MEMBER")
                                put("joinIntent", joinIntentObj)
                                if (computedMachineHint != null) {
                                    put("computedMachineHint", computedMachineHint)
                                } else {
                                    put("computedMachineHint", JsonNull)
                                }
                                put(
                                    "revokeSpec",
                                    buildJsonObject {
                                        put("targetDeviceId", replaceDeviceId)
                                        put("reason", "REPLACED_REINSTALL")
                                        put("replacementDeviceId", targetDeviceId)
                                    },
                                )
                                put("keyRotation", keyRotationObj)
                            }
                        } else {
                            buildJsonObject {
                                put("type", "ADD_MEMBER")
                                put("joinIntent", joinIntentObj)
                                if (computedMachineHint != null) {
                                    put("computedMachineHint", computedMachineHint)
                                } else {
                                    put("computedMachineHint", JsonNull)
                                }
                                put("keyRotation", keyRotationObj)
                            }
                        }

                    val builtEvent =
                        buildSignedEvent(
                            groupId = group.groupId,
                            height = nextHeight,
                            parentEventIds = parents,
                            identity = identity,
                            displayTimestampMs = now,
                            op = opObj,
                        )
                    val newEventId = builtEvent["eventId"]!!.jsonPrimitive.content
                    val allEvents = existingEvents + builtEvent
                    val compiledAfter = compileEventsOrThrow(allEvents, emptyMap())

                    gskVault.put(newKeyEpoch, newEventId, freshGskB64, identity.deviceId, now)
                    gskVault.prune(
                        activeKeyEpoch = compiledAfter.activeKeyEpoch,
                        activeKeyEventId = compiledAfter.activeKeyEventId,
                        validKeyEventIds = compiledAfter.validKeyEventIds,
                        nowMs = now,
                    )

                    commitCompiledUpdateLocked(
                        existingGroup = group,
                        identity = identity,
                        compiled = compiledAfter,
                        newEvents = listOf(builtEvent),
                        now = now,
                    )
                }
            revokedPeerToEvict?.let { peerId ->
                runCatching { onMemberRevoked?.invoke(peerId) }
                    .onFailure { logger.warn(it) { "onMemberRevoked callback failed for replaced peer $peerId" } }
            }
            notifyRosterMutated(resultRecord.groupId)
            resultRecord
        }

    override suspend fun revokeMember(
        targetDeviceId: String,
        reason: String,
    ): Result<SyncGroupRecord> =
        runCatching {
            val normalizedReason =
                when (reason.trim().uppercase()) {
                    "COMPROMISED" -> "COMPROMISED"
                    "REPLACED_REINSTALL" -> "REPLACED_REINSTALL"
                    else -> "USER_REMOVED"
                }
            val updatedRecord =
                mutex.withLock {
                    val group = requireActiveGroupLocked()
                    loadVaultFromGroupLocked(group)
                    val identity = getOrCreateIdentityLocked()
                    require(targetDeviceId != identity.deviceId) {
                        "Local admin cannot self-revoke via revokeMember"
                    }
                    val existingEvents = loadRosterEventObjectsLocked(group.groupId)
                    val compiledBefore = compileEventsOrThrow(existingEvents, emptyMap())

                    val parents = compiledBefore.headHashes.distinct().sorted()
                    val nextHeight = computeNextHeight(parents, existingEvents, compiledBefore.epoch)
                    val newKeyEpoch = compiledBefore.activeKeyEpoch + 1L
                    val now = nowMs()

                    val recipients = LinkedHashMap<String, String>()
                    compiledBefore.activeMembers.forEach { m ->
                        if (m.deviceId != targetDeviceId) {
                            recipients[m.deviceId] = codecs.base64Encode(m.kxPublicKey)
                        }
                    }
                    require(recipients.isNotEmpty()) { "Cannot revoke the last remaining member in group" }

                    val wrapResp =
                        wrapGskForRecipients(
                            groupId = group.groupId,
                            newKeyEpoch = newKeyEpoch,
                            eventHeight = nextHeight,
                            parentEventIds = parents,
                            actorDeviceId = identity.deviceId,
                            recipients = recipients,
                        )
                    val freshGskB64 = wrapResp["gskB64"]!!.jsonPrimitive.content
                    val keyRotationObj = wrapResp["keyRotation"]!!.jsonObject

                    val revokeOp =
                        buildJsonObject {
                            put("type", "REVOKE_MEMBER")
                            put(
                                "revokeSpec",
                                buildJsonObject {
                                    put("targetDeviceId", targetDeviceId)
                                    put("reason", normalizedReason)
                                    put("replacementDeviceId", JsonNull)
                                },
                            )
                            put("keyRotation", keyRotationObj)
                        }

                    val builtEvent =
                        buildSignedEvent(
                            groupId = group.groupId,
                            height = nextHeight,
                            parentEventIds = parents,
                            identity = identity,
                            displayTimestampMs = now,
                            op = revokeOp,
                        )
                    val newEventId = builtEvent["eventId"]!!.jsonPrimitive.content
                    val compiledAfter = compileEventsOrThrow(existingEvents + builtEvent, emptyMap())

                    gskVault.put(newKeyEpoch, newEventId, freshGskB64, identity.deviceId, now)
                    gskVault.prune(
                        activeKeyEpoch = compiledAfter.activeKeyEpoch,
                        activeKeyEventId = compiledAfter.activeKeyEventId,
                        validKeyEventIds = compiledAfter.validKeyEventIds,
                        nowMs = now,
                    )

                    activeChannelsMap.remove(targetDeviceId)
                    commitCompiledUpdateLocked(
                        existingGroup = group,
                        identity = identity,
                        compiled = compiledAfter,
                        newEvents = listOf(builtEvent),
                        now = now,
                    )
                }
            // Immediately evict & close revoked peer's L1 Noise_XX sessions outside mutex!
            runCatching { onMemberRevoked?.invoke(targetDeviceId) }
                .onFailure { logger.warn(it) { "onMemberRevoked callback failed for $targetDeviceId" } }
            notifyRosterMutated(updatedRecord.groupId)
            updatedRecord
        }

    override suspend fun endorseMemberIfNeeded(targetDeviceId: String): Result<Boolean> =
        runCatching {
            var endorsedGroupId: String? = null
            val endorsed =
                mutex.withLock {
                    val group = requireActiveGroupLocked()
                    loadVaultFromGroupLocked(group)
                    val identity = getOrCreateIdentityLocked()
                    if (targetDeviceId == identity.deviceId) return@withLock false

                    val existingEvents = loadRosterEventObjectsLocked(group.groupId)
                    val compiledBefore = compileEventsOrThrow(existingEvents, emptyMap())
                    if (compiledBefore.compileStatus != SyncGroupRecord.STATUS_CONVERGED) {
                        return@withLock false
                    }

                    val localMember =
                        compiledBefore.activeMembers.firstOrNull { it.deviceId == identity.deviceId }
                            ?: return@withLock false
                    if (localMember.role != GroupMemberRecord.ROLE_ADMIN) {
                        return@withLock false
                    }

                    val targetMember =
                        compiledBefore.activeMembers.firstOrNull { it.deviceId == targetDeviceId }
                            ?: return@withLock false
                    if (targetMember.addedBy == identity.deviceId) {
                        // Cannot self-endorse own ADD_MEMBER/REPLACE_MEMBER event.
                        return@withLock false
                    }
                    val addEvent =
                        existingEvents.firstOrNull { it["eventId"]?.jsonPrimitive?.content == targetMember.addEventId }
                            ?: return@withLock false
                    val addOpType =
                        addEvent["op"]
                            ?.jsonObject
                            ?.get("type")
                            ?.jsonPrimitive
                            ?.content
                    if (addOpType != "ADD_MEMBER" && addOpType != "REPLACE_MEMBER") {
                        // GENESIS creator does not take ENDORSE_MEMBER.
                        return@withLock false
                    }
                    val alreadyEndorsed =
                        targetMember.endorsements.any {
                            it["actorDeviceId"]?.jsonPrimitive?.content == identity.deviceId &&
                                it["targetAddEventId"]?.jsonPrimitive?.content == targetMember.addEventId
                        }
                    if (alreadyEndorsed) {
                        return@withLock false
                    }

                    val parents = compiledBefore.headHashes.distinct().sorted()
                    val nextHeight = computeNextHeight(parents, existingEvents, compiledBefore.epoch)
                    val now = nowMs()

                    val endorseOp =
                        buildJsonObject {
                            put("type", "ENDORSE_MEMBER")
                            put(
                                "endorseSpec",
                                buildJsonObject {
                                    put("targetDeviceId", targetDeviceId)
                                    put("targetAddEventId", targetMember.addEventId)
                                },
                            )
                        }
                    val builtEvent =
                        buildSignedEvent(
                            groupId = group.groupId,
                            height = nextHeight,
                            parentEventIds = parents,
                            identity = identity,
                            displayTimestampMs = now,
                            op = endorseOp,
                        )
                    val compiledAfter = compileEventsOrThrow(existingEvents + builtEvent, emptyMap())
                    commitCompiledUpdateLocked(
                        existingGroup = group,
                        identity = identity,
                        compiled = compiledAfter,
                        newEvents = listOf(builtEvent),
                        now = now,
                    )
                    endorsedGroupId = group.groupId
                    true
                }
            endorsedGroupId?.let { notifyRosterMutated(it) }
            endorsed
        }

    override suspend fun ingestRemoteRosterEvents(
        eventsJson: List<String>,
        loserProofsByHash: Map<String, List<String>>,
    ): Result<SyncGroupRecord> =
        runCatching {
            val newlyRevoked = mutableListOf<String>()
            var rotatedFrom: String? = null
            val updatedRecord =
                mutex.withLock {
                    val group = requireActiveGroupLocked()
                    loadVaultFromGroupLocked(group)
                    val identity = getOrCreateIdentityLocked()
                    val now = nowMs()

                    val localEvents = loadRosterEventObjectsLocked(group.groupId)
                    val previousRevoked =
                        syncGroupDao
                            .getMembersByGroupId(group.groupId)
                            .filter { it.state == GroupMemberRecord.STATE_REVOKED }
                            .map { it.deviceId }
                            .toSet()

                    val mergedById = LinkedHashMap<String, JsonObject>()
                    localEvents.forEach { ev ->
                        val id = ev["eventId"]!!.jsonPrimitive.content
                        mergedById[id] = ev
                    }
                    val newlyAddedEvents = mutableListOf<JsonObject>()
                    for (raw in eventsJson) {
                        val ev = json.parseToJsonElement(raw).jsonObject
                        val id = ev["eventId"]?.jsonPrimitive?.content ?: continue
                        val evGroupId = ev["groupId"]?.jsonPrimitive?.content ?: continue
                        if (evGroupId != group.groupId) {
                            error("Remote roster event $id belongs to group $evGroupId, expected ${group.groupId}")
                        }
                        if (id !in mergedById) {
                            mergedById[id] = ev
                            newlyAddedEvents.add(ev)
                        }
                    }

                    val parsedLoserProofs =
                        loserProofsByHash.mapValues { (_, proofList) ->
                            proofList.map { json.parseToJsonElement(it).jsonObject }
                        }

                    val allEvents = mergedById.values.toList()
                    val compiledAfter = compileEventsOrThrow(allEvents, parsedLoserProofs)
                    if (compiledAfter.revokedMembers.any { it.deviceId == identity.deviceId }) {
                        val (oldDeviceId, fresh) = resetMembershipAndRotateIdentityLocked("SELF_REVOKED_BY_ROSTER")
                        rotatedFrom = oldDeviceId
                        return@withLock fresh
                    }

                    // Unwrap any valid key rotations containing an entry for local device.
                    unwrapAllValidRotationsForLocalLocked(
                        groupId = group.groupId,
                        identity = identity,
                        compiled = compiledAfter,
                        now = now,
                    )
                    // Immediately evict any GSK pruned/invalidated (e.g. revocation causal cut).
                    gskVault.prune(
                        activeKeyEpoch = compiledAfter.activeKeyEpoch,
                        activeKeyEventId = compiledAfter.activeKeyEventId,
                        validKeyEventIds = compiledAfter.validKeyEventIds,
                        nowMs = now,
                    )

                    compiledAfter.revokedMembers.forEach { rev ->
                        if (rev.deviceId !in previousRevoked) {
                            newlyRevoked.add(rev.deviceId)
                            activeChannelsMap.remove(rev.deviceId)
                        }
                    }

                    commitCompiledUpdateLocked(
                        existingGroup = group,
                        identity = identity,
                        compiled = compiledAfter,
                        newEvents = newlyAddedEvents,
                        now = now,
                    )
                }
            rotatedFrom?.let { notifyLocalIdentityRotated(it, updatedRecord.localDeviceId) }
            newlyRevoked.forEach { revokedId ->
                runCatching { onMemberRevoked?.invoke(revokedId) }
                    .onFailure { logger.warn(it) { "onMemberRevoked failed for ingested revocation $revokedId" } }
            }
            updatedRecord
        }

    override suspend fun maybeRunRotationLeaderConvergence(onlineAdminDeviceIds: List<String>): Result<Boolean> =
        runCatching {
            var rotatedGroupId: String? = null
            val rotated =
                mutex.withLock {
                    val group = requireActiveGroupLocked()
                    loadVaultFromGroupLocked(group)
                    val identity = getOrCreateIdentityLocked()
                    val existingEvents = loadRosterEventObjectsLocked(group.groupId)
                    val compiled = compileEventsOrThrow(existingEvents, emptyMap())

                    if (compiled.compileStatus != SyncGroupRecord.STATUS_CONVERGED) {
                        return@withLock false
                    }
                    val winningRotation =
                        compiled.validKeyRotations.firstOrNull {
                            it.keyEpoch == compiled.activeKeyEpoch && it.keyEventId == compiled.activeKeyEventId
                        }
                    val missingActiveMember =
                        compiled.needsConvergenceRotation ||
                            winningRotation == null ||
                            compiled.activeMembers.any { m -> m.deviceId !in winningRotation.wrappedGskByDevice.keys }
                    if (!missingActiveMember) {
                        return@withLock false
                    }

                    val activeAdminIds =
                        compiled.activeMembers
                            .filter { it.role == GroupMemberRecord.ROLE_ADMIN }
                            .map { it.deviceId }
                            .toSet()
                    if (identity.deviceId !in activeAdminIds) {
                        return@withLock false
                    }
                    val eligibleOnlineAdmins =
                        (onlineAdminDeviceIds + identity.deviceId)
                            .filter { it in activeAdminIds }
                            .distinct()
                    if (eligibleOnlineAdmins.isEmpty()) return@withLock false

                    val leaderResp =
                        crypto
                            .selectRotationLeader(
                                buildJsonObject {
                                    put(
                                        "onlineActiveAdmins",
                                        buildJsonArray { eligibleOnlineAdmins.forEach { add(it) } },
                                    )
                                }.toString(),
                            ).getOrThrow()
                    val schedule = leaderResp["schedule"]?.jsonArray.orEmpty()
                    val localEntry =
                        schedule
                            .firstOrNull {
                                it.jsonObject["deviceId"]?.jsonPrimitive?.content == identity.deviceId
                            }?.jsonObject
                    val rank = localEntry?.get("rank")?.jsonPrimitive?.int ?: return@withLock false
                    if (rank != 0) {
                        return@withLock false
                    }

                    val parents = compiled.headHashes.distinct().sorted()
                    val nextHeight = computeNextHeight(parents, existingEvents, compiled.epoch)
                    val newKeyEpoch = compiled.activeKeyEpoch + 1L
                    val now = nowMs()

                    val recipients = LinkedHashMap<String, String>()
                    compiled.activeMembers.forEach { m ->
                        recipients[m.deviceId] = codecs.base64Encode(m.kxPublicKey)
                    }
                    val wrapResp =
                        wrapGskForRecipients(
                            groupId = group.groupId,
                            newKeyEpoch = newKeyEpoch,
                            eventHeight = nextHeight,
                            parentEventIds = parents,
                            actorDeviceId = identity.deviceId,
                            recipients = recipients,
                        )
                    val freshGskB64 = wrapResp["gskB64"]!!.jsonPrimitive.content
                    val keyRotationObj = wrapResp["keyRotation"]!!.jsonObject

                    val rotateOp =
                        buildJsonObject {
                            put("type", "ROTATE_KEY")
                            put("keyRotation", keyRotationObj)
                        }
                    val builtEvent =
                        buildSignedEvent(
                            groupId = group.groupId,
                            height = nextHeight,
                            parentEventIds = parents,
                            identity = identity,
                            displayTimestampMs = now,
                            op = rotateOp,
                        )
                    val newEventId = builtEvent["eventId"]!!.jsonPrimitive.content
                    val compiledAfter = compileEventsOrThrow(existingEvents + builtEvent, emptyMap())

                    gskVault.put(newKeyEpoch, newEventId, freshGskB64, identity.deviceId, now)
                    gskVault.prune(
                        activeKeyEpoch = compiledAfter.activeKeyEpoch,
                        activeKeyEventId = compiledAfter.activeKeyEventId,
                        validKeyEventIds = compiledAfter.validKeyEventIds,
                        nowMs = now,
                    )

                    commitCompiledUpdateLocked(
                        existingGroup = group,
                        identity = identity,
                        compiled = compiledAfter,
                        newEvents = listOf(builtEvent),
                        now = now,
                    )
                    rotatedGroupId = group.groupId
                    true
                }
            rotatedGroupId?.let { notifyRosterMutated(it) }
            rotated
        }

    override suspend fun resolveTwoAdminConflict(keepDeviceId: String): Result<SyncGroupRecord> =
        runCatching {
            var revokedToEvict: String? = null
            val updated =
                mutex.withLock {
                    val group = requireActiveGroupLocked()
                    loadVaultFromGroupLocked(group)
                    val identity = getOrCreateIdentityLocked()
                    val existingEvents = loadRosterEventObjectsLocked(group.groupId)
                    val compiledBefore = compileEventsOrThrow(existingEvents, emptyMap())

                    val conflict =
                        compiledBefore.conflictDetail
                            ?: return@withLock group

                    val dropDeviceId =
                        when (keepDeviceId) {
                            conflict.actorA -> conflict.actorB
                            conflict.actorB -> conflict.actorA
                            else ->
                                error(
                                    "keepDeviceId=$keepDeviceId must match one of the conflicting admins " +
                                        "(${conflict.actorA}, ${conflict.actorB})",
                                )
                        }
                    revokedToEvict = dropDeviceId
                    val now = nowMs()

                    // Case 1: Local device is an uninvolved 3rd active ADMIN -> revoke dropDeviceId on top of heads.
                    val localIsThirdAdmin =
                        identity.deviceId != conflict.actorA &&
                            identity.deviceId != conflict.actorB &&
                            compiledBefore.activeMembers.any {
                                it.deviceId == identity.deviceId && it.role == GroupMemberRecord.ROLE_ADMIN
                            }
                    if (localIsThirdAdmin) {
                        val parents = compiledBefore.headHashes.distinct().sorted()
                        val nextHeight = computeNextHeight(parents, existingEvents, compiledBefore.epoch)
                        val newKeyEpoch = compiledBefore.activeKeyEpoch + 1L
                        val recipients = LinkedHashMap<String, String>()
                        compiledBefore.activeMembers.forEach { m ->
                            if (m.deviceId != dropDeviceId) {
                                recipients[m.deviceId] = codecs.base64Encode(m.kxPublicKey)
                            }
                        }
                        val wrapResp =
                            wrapGskForRecipients(
                                groupId = group.groupId,
                                newKeyEpoch = newKeyEpoch,
                                eventHeight = nextHeight,
                                parentEventIds = parents,
                                actorDeviceId = identity.deviceId,
                                recipients = recipients,
                            )
                        val freshGskB64 = wrapResp["gskB64"]!!.jsonPrimitive.content
                        val revokeOp =
                            buildJsonObject {
                                put("type", "REVOKE_MEMBER")
                                put(
                                    "revokeSpec",
                                    buildJsonObject {
                                        put("targetDeviceId", dropDeviceId)
                                        put("reason", "USER_REMOVED")
                                        put("replacementDeviceId", JsonNull)
                                    },
                                )
                                put("keyRotation", wrapResp["keyRotation"]!!.jsonObject)
                            }
                        val builtEvent =
                            buildSignedEvent(
                                groupId = group.groupId,
                                height = nextHeight,
                                parentEventIds = parents,
                                identity = identity,
                                displayTimestampMs = now,
                                op = revokeOp,
                            )
                        val compiledAfter = compileEventsOrThrow(existingEvents + builtEvent, emptyMap())
                        gskVault.put(
                            newKeyEpoch,
                            builtEvent["eventId"]!!.jsonPrimitive.content,
                            freshGskB64,
                            identity.deviceId,
                            now,
                        )
                        gskVault.prune(
                            compiledAfter.activeKeyEpoch,
                            compiledAfter.activeKeyEventId,
                            compiledAfter.validKeyEventIds,
                            now,
                        )
                        activeChannelsMap.remove(dropDeviceId)
                        return@withLock commitCompiledUpdateLocked(
                            existingGroup = group,
                            identity = identity,
                            compiled = compiledAfter,
                            newEvents = listOf(builtEvent),
                            now = now,
                        )
                    }

                    // Case 2: Pure 2-admin deadlock — prune the non-kept admin's conflicting revoke branch
                    // (the event where dropDeviceId revoked keepDeviceId and any descendants of it).
                    val dropRevokeEventId =
                        if (conflict.actorA == dropDeviceId) conflict.eventAId else conflict.eventBId
                    val excludedIds = collectDescendantsIncludingRoot(dropRevokeEventId, existingEvents)
                    val survivingEvents =
                        existingEvents.filterNot { it["eventId"]!!.jsonPrimitive.content in excludedIds }

                    val compiledResolved = compileEventsOrThrow(survivingEvents, emptyMap())
                    require(compiledResolved.compileStatus == SyncGroupRecord.STATUS_CONVERGED) {
                        "Conflict resolution did not converge to CONVERGED"
                    }

                    unwrapAllValidRotationsForLocalLocked(group.groupId, identity, compiledResolved, now)
                    gskVault.prune(
                        compiledResolved.activeKeyEpoch,
                        compiledResolved.activeKeyEventId,
                        compiledResolved.validKeyEventIds,
                        now,
                    )
                    activeChannelsMap.remove(dropDeviceId)

                    val existingReceivedAtById =
                        syncGroupDao
                            .getRosterEventsByGroupId(group.groupId)
                            .associate { it.eventId to it.receivedAt }
                    val receivedAtMs = nextMonotonicReceivedAtMs(group.groupId, now)
                    val sealedVault = sealVaultLocked(identity)
                    val updatedGroup =
                        buildGroupRecord(
                            compiled = compiledResolved,
                            groupNameOverride = compiledResolved.groupName,
                            localDeviceId = identity.deviceId,
                            activeGskEnc = sealedVault,
                            groupHintKeyEnc = group.groupHintKeyEnc,
                            now = now,
                        )
                    val existingMembers = syncGroupDao.getMembersByGroupId(group.groupId).associateBy { it.deviceId }
                    val updatedMembers = mapCompiledMembers(group.groupId, compiledResolved, existingMembers, now)
                    val survivingRecords =
                        survivingEvents.map { ev ->
                            val evId = ev["eventId"]!!.jsonPrimitive.content
                            GroupRosterEventRecord(
                                eventId = evId,
                                groupId = group.groupId,
                                height = ev["height"]!!.jsonPrimitive.long,
                                eventBytes = ev.toString().encodeToByteArray(),
                                receivedAt = existingReceivedAtById[evId]?.takeIf { it > 0L } ?: receivedAtMs,
                            )
                        }
                    syncGroupDao.replaceActiveGroupAtomically(updatedGroup, updatedMembers, survivingRecords)
                    publishSnapshotLocked(updatedGroup)
                    updatedGroup
                }
            revokedToEvict?.let { peerId ->
                runCatching { onMemberRevoked?.invoke(peerId) }
                    .onFailure { logger.warn(it) { "onMemberRevoked failed after conflict resolution for $peerId" } }
                notifyRosterMutated(updated.groupId)
            }
            updated
        }

    override suspend fun executeGroupMerge(
        remoteGroupId: String,
        remoteEventsJson: List<String>,
        remoteCoSignerDeviceId: String,
        remoteCoSignerSignPubB64: String,
        remoteCoSignatureB64: String,
        winnerGroupId: String?,
    ): Result<SyncGroupRecord> =
        runCatching {
            val mergedRecord =
                mutex.withLock {
                    val localGroup = requireActiveGroupLocked()
                    loadVaultFromGroupLocked(localGroup)
                    val identity = getOrCreateIdentityLocked()
                    val now = nowMs()

                    val localEvents = loadRosterEventObjectsLocked(localGroup.groupId)
                    val localCompiled = compileEventsOrThrow(localEvents, emptyMap())
                    val localProofHash =
                        crypto
                            .computeRosterProofHash(
                                buildJsonObject {
                                    put("events", JsonArray(localEvents))
                                }.toString(),
                            ).getOrThrow()["proofHashHex"]!!
                            .jsonPrimitive.content
                    val remoteEvents = remoteEventsJson.map { json.parseToJsonElement(it).jsonObject }
                    val remoteCompiled = compileEventsOrThrow(remoteEvents, mapOf(localProofHash to localEvents))

                    val localGenesis =
                        localCompiled.genesisEventId
                            ?: error("Local group has no genesisEventId")
                    val remoteGenesis =
                        remoteCompiled.genesisEventId
                            ?: error("Remote group $remoteGroupId has no genesisEventId")

                    val winnerSelectionObj =
                        if (!winnerGroupId.isNullOrBlank()) {
                            buildJsonObject {
                                put("mode", "EXPLICIT_DUAL_ADMIN_CHOICE")
                                put("winnerGroupId", winnerGroupId)
                            }
                        } else {
                            buildJsonObject {
                                put("mode", "NON_INTERACTIVE_GENESIS_ASC")
                            }
                        }

                    val winnerChoice =
                        crypto
                            .chooseMergeWinner(
                                buildJsonObject {
                                    put("groupAId", localGroup.groupId)
                                    put("genesisA", localGenesis)
                                    put("groupBId", remoteGroupId)
                                    put("genesisB", remoteGenesis)
                                    put("selection", winnerSelectionObj)
                                }.toString(),
                            ).getOrThrow()
                    val chosenWinnerId = winnerChoice["winnerGroupId"]!!.jsonPrimitive.content

                    val localIsWinner = chosenWinnerId == localGroup.groupId
                    val winnerEvents = if (localIsWinner) localEvents else remoteEvents
                    val loserEvents = if (localIsWinner) remoteEvents else localEvents
                    val winnerCompiled = if (localIsWinner) localCompiled else remoteCompiled
                    val loserCompiled = if (localIsWinner) remoteCompiled else localCompiled

                    val loserProofHash =
                        crypto
                            .computeRosterProofHash(
                                buildJsonObject {
                                    put("events", JsonArray(loserEvents))
                                }.toString(),
                            ).getOrThrow()["proofHashHex"]!!
                            .jsonPrimitive.content

                    val winnerProofHash =
                        crypto
                            .computeRosterProofHash(
                                buildJsonObject {
                                    put("events", JsonArray(winnerEvents))
                                }.toString(),
                            ).getOrThrow()["proofHashHex"]!!
                            .jsonPrimitive.content

                    val importedMembersJson = loserCompiled.rawMembersArray
                    val importedRevokedIds =
                        loserCompiled.revokedMembers
                            .map { it.deviceId }
                            .distinct()
                            .sorted()

                    if (localIsWinner) {
                        val parents = winnerCompiled.headHashes.distinct().sorted()
                        val nextHeight = computeNextHeight(parents, winnerEvents, winnerCompiled.epoch)
                        val newKeyEpoch = winnerCompiled.activeKeyEpoch + 1L

                        val revokedUnion =
                            (winnerCompiled.revokedMembers.map { it.deviceId } + importedRevokedIds).toSet()
                        val recipients = LinkedHashMap<String, String>()
                        winnerCompiled.activeMembers.forEach { m ->
                            if (m.deviceId !in revokedUnion) {
                                recipients[m.deviceId] = codecs.base64Encode(m.kxPublicKey)
                            }
                        }
                        loserCompiled.activeMembers.forEach { m ->
                            if (m.deviceId !in revokedUnion) {
                                recipients[m.deviceId] = codecs.base64Encode(m.kxPublicKey)
                            }
                        }

                        val wrapResp =
                            wrapGskForRecipients(
                                groupId = winnerCompiled.groupId,
                                newKeyEpoch = newKeyEpoch,
                                eventHeight = nextHeight,
                                parentEventIds = parents,
                                actorDeviceId = identity.deviceId,
                                recipients = recipients,
                            )
                        val freshGskB64 = wrapResp["gskB64"]!!.jsonPrimitive.content
                        val keyRotationObj = wrapResp["keyRotation"]!!.jsonObject

                        val mergeSpecObj =
                            buildJsonObject {
                                put("direction", "ABSORB_LOSER")
                                put("peerGroupId", loserCompiled.groupId)
                                put("peerGenesisHash", remoteGenesis)
                                put(
                                    "peerHeadHashes",
                                    buildJsonArray { loserCompiled.headHashes.sorted().forEach { add(it) } },
                                )
                                put("coSignerDeviceId", remoteCoSignerDeviceId)
                                put(
                                    "coSignerSignPub",
                                    codecs.base64Decode(remoteCoSignerSignPubB64).toUnsignedJsonArray(),
                                )
                                put("coSignature", codecs.base64Decode(remoteCoSignatureB64).toUnsignedJsonArray())
                                put("loserRosterProofHash", loserProofHash)
                                put("winnerRosterProofHash", JsonNull)
                                put("winnerSelection", winnerSelectionObj)
                                put("importedMembers", importedMembersJson)
                                put("importedRevokedIds", buildJsonArray { importedRevokedIds.forEach { add(it) } })
                            }

                        val mergeOp =
                            buildJsonObject {
                                put("type", "GROUP_MERGE")
                                put("mergeSpec", mergeSpecObj)
                                put("keyRotation", keyRotationObj)
                            }

                        val mergeEvent =
                            buildSignedEvent(
                                groupId = winnerCompiled.groupId,
                                height = nextHeight,
                                parentEventIds = parents,
                                identity = identity,
                                displayTimestampMs = now,
                                op = mergeOp,
                            )
                        val allWinnerEvents = winnerEvents + mergeEvent
                        val proofsMap = mapOf(loserProofHash to loserEvents)
                        val compiledAfter = compileEventsOrThrow(allWinnerEvents, proofsMap)

                        gskVault.put(
                            newKeyEpoch,
                            mergeEvent["eventId"]!!.jsonPrimitive.content,
                            freshGskB64,
                            identity.deviceId,
                            now,
                        )
                        gskVault.prune(
                            compiledAfter.activeKeyEpoch,
                            compiledAfter.activeKeyEventId,
                            compiledAfter.validKeyEventIds,
                            now,
                        )

                        commitCompiledUpdateLocked(
                            existingGroup = localGroup,
                            identity = identity,
                            compiled = compiledAfter,
                            newEvents = listOf(mergeEvent),
                            now = now,
                        )
                    } else {
                        // Remote group is winner: validate remote events (plus optional local redirect proof)
                        // and atomically switch active group to winner group!
                        val proofsMap =
                            mapOf(
                                loserProofHash to loserEvents,
                                winnerProofHash to winnerEvents,
                            )
                        val compiledWinner = compileEventsOrThrow(winnerEvents, proofsMap)

                        gskVault.replaceAll(emptyMap())
                        unwrapAllValidRotationsForLocalLocked(compiledWinner.groupId, identity, compiledWinner, now)
                        gskVault.prune(
                            compiledWinner.activeKeyEpoch,
                            compiledWinner.activeKeyEventId,
                            compiledWinner.validKeyEventIds,
                            now,
                        )

                        val sealedVault = sealVaultLocked(identity)
                        val newGroupRecord =
                            buildGroupRecord(
                                compiled = compiledWinner,
                                groupNameOverride = compiledWinner.groupName,
                                localDeviceId = identity.deviceId,
                                activeGskEnc = sealedVault,
                                groupHintKeyEnc = localGroup.groupHintKeyEnc,
                                now = now,
                            )
                        val existingWinnerReceivedAtById =
                            syncGroupDao
                                .getRosterEventsByGroupId(compiledWinner.groupId)
                                .associate { it.eventId to it.receivedAt }
                        val receivedAtMs = nextMonotonicReceivedAtMs(compiledWinner.groupId, now)
                        val memberRecords =
                            mapCompiledMembers(compiledWinner.groupId, compiledWinner, emptyMap(), now)
                        val eventRecords =
                            winnerEvents.map { ev ->
                                val evId = ev["eventId"]!!.jsonPrimitive.content
                                GroupRosterEventRecord(
                                    eventId = evId,
                                    groupId = compiledWinner.groupId,
                                    height = ev["height"]!!.jsonPrimitive.long,
                                    eventBytes = ev.toString().encodeToByteArray(),
                                    receivedAt = existingWinnerReceivedAtById[evId]?.takeIf { it > 0L } ?: receivedAtMs,
                                )
                            }
                        syncGroupDao.replaceActiveGroupAtomically(newGroupRecord, memberRecords, eventRecords)
                        publishSnapshotLocked(newGroupRecord)
                        newGroupRecord
                    }
                }
            notifyRosterMutated(mergedRecord.groupId)
            mergedRecord
        }

    override suspend fun signGroupMergeProposal(
        winnerGroupId: String?,
        remoteGroupId: String,
        remoteEventsJson: List<String>,
    ): Result<GroupMergeCoSigPayload> =
        runCatching {
            mutex.withLock {
                val localGroup = requireActiveGroupLocked()
                loadVaultFromGroupLocked(localGroup)
                val identity = getOrCreateIdentityLocked()
                val localEvents = loadRosterEventObjectsLocked(localGroup.groupId)
                val localCompiled = compileEventsOrThrow(localEvents, emptyMap())
                val remoteEvents = remoteEventsJson.map { json.parseToJsonElement(it).jsonObject }
                val remoteCompiled = compileEventsOrThrow(remoteEvents, emptyMap())

                val localGenesis =
                    localCompiled.genesisEventId
                        ?: error("Local group has no genesisEventId")
                val remoteGenesis =
                    remoteCompiled.genesisEventId
                        ?: error("Remote group $remoteGroupId has no genesisEventId")

                val explicitWinner = winnerGroupId?.trim()?.takeIf { it.isNotEmpty() }
                val winnerSelectionObj =
                    if (explicitWinner != null) {
                        buildJsonObject {
                            put("mode", "EXPLICIT_DUAL_ADMIN_CHOICE")
                            put("winnerGroupId", explicitWinner)
                        }
                    } else {
                        buildJsonObject {
                            put("mode", "NON_INTERACTIVE_GENESIS_ASC")
                        }
                    }

                val winnerChoice =
                    crypto
                        .chooseMergeWinner(
                            buildJsonObject {
                                put("groupAId", localGroup.groupId)
                                put("genesisA", localGenesis)
                                put("groupBId", remoteGroupId)
                                put("genesisB", remoteGenesis)
                                put("selection", winnerSelectionObj)
                            }.toString(),
                        ).getOrThrow()
                val chosenWinnerId = winnerChoice["winnerGroupId"]!!.jsonPrimitive.content
                val localIsWinner = chosenWinnerId == localGroup.groupId
                val winnerCompiled = if (localIsWinner) localCompiled else remoteCompiled
                val loserCompiled = if (localIsWinner) remoteCompiled else localCompiled
                val importedRevokedIds =
                    loserCompiled.revokedMembers
                        .map { it.deviceId }
                        .distinct()
                        .sorted()

                val coSigResp =
                    crypto
                        .signGroupMergeCosig(
                            buildJsonObject {
                                put("coSignerSignSecretB64", identity.signSecretKeyB64)
                                put("winnerGroupId", winnerCompiled.groupId)
                                put("loserGroupId", loserCompiled.groupId)
                                put(
                                    "winnerHeadHashes",
                                    buildJsonArray { winnerCompiled.headHashes.sorted().forEach { add(it) } },
                                )
                                put(
                                    "loserHeadHashes",
                                    buildJsonArray { loserCompiled.headHashes.sorted().forEach { add(it) } },
                                )
                                put("importedMembers", loserCompiled.rawMembersArray)
                                put(
                                    "importedRevokedIds",
                                    buildJsonArray { importedRevokedIds.forEach { add(it) } },
                                )
                                put("winnerSelection", winnerSelectionObj)
                            }.toString(),
                        ).getOrThrow()

                GroupMergeCoSigPayload(
                    winnerGroupId = winnerCompiled.groupId,
                    loserGroupId = loserCompiled.groupId,
                    coSignerDeviceId = identity.deviceId,
                    coSignerSignPubB64 = identity.signPublicKeyB64,
                    coSignatureB64 = coSigResp["coSignatureB64"]!!.jsonPrimitive.content,
                    localGroupId = localGroup.groupId,
                    localEventsJson = localEvents.map { it.toString() },
                )
            }
        }

    override suspend fun adoptProvisionEnvelope(
        groupName: String,
        eventsJson: List<String>,
        wrappedGskJson: String?,
        groupHintKeyB64: String,
        inviterEndpoints: List<String>,
    ): Result<SyncGroupRecord> =
        adoptProvisionEnvelope(
            groupName = groupName,
            eventsJson = eventsJson,
            wrappedGskJson = wrappedGskJson,
            groupHintKeyB64 = groupHintKeyB64,
            inviterEndpoints = inviterEndpoints,
            allowReplaceMultiMemberGroup = false,
        )

    override suspend fun adoptProvisionEnvelope(
        groupName: String,
        eventsJson: List<String>,
        wrappedGskJson: String?,
        groupHintKeyB64: String,
        inviterEndpoints: List<String>,
        allowReplaceMultiMemberGroup: Boolean,
    ): Result<SyncGroupRecord> =
        runCatching {
            mutex.withLock {
                val identity = getOrCreateIdentityLocked()
                val now = nowMs()
                require(eventsJson.isNotEmpty()) { "Provision envelope contains no roster events" }
                val eventObjects = eventsJson.map { json.parseToJsonElement(it).jsonObject }
                val compiled = compileEventsOrThrow(eventObjects, emptyMap())

                require(compiled.activeMembers.any { it.deviceId == identity.deviceId }) {
                    "Local device ${identity.deviceId} is not an ACTIVE member in provisioned roster"
                }

                // M1B-G-02: Never silently overwrite an independent multi-device group!
                val existing = syncGroupDao.getActiveSyncGroup()
                if (existing != null && existing.groupId != compiled.groupId && !allowReplaceMultiMemberGroup) {
                    val existingActiveCount =
                        syncGroupDao
                            .getMembersByGroupId(existing.groupId)
                            .count { it.state == GroupMemberRecord.STATE_ACTIVE }
                    if (existingActiveCount > 1) {
                        error(
                            "MERGE_REQUIRED: local device already belongs to independent " +
                                "multi-device group ${existing.groupId}",
                        )
                    }
                }

                gskVault.replaceAll(emptyMap())
                unwrapAllValidRotationsForLocalLocked(compiled.groupId, identity, compiled, now)

                // If provision envelope also carried an explicit wrappedGsk entry, unwrap it as fallback.
                if (!wrappedGskJson.isNullOrBlank() &&
                    gskVault.get(compiled.activeKeyEpoch, compiled.activeKeyEventId) == null
                ) {
                    val activeRot =
                        compiled.validKeyRotations.firstOrNull {
                            it.keyEpoch == compiled.activeKeyEpoch && it.keyEventId == compiled.activeKeyEventId
                        }
                    if (activeRot != null) {
                        val wrappedObj = json.parseToJsonElement(wrappedGskJson).jsonObject
                        val unwrapped =
                            crypto
                                .unwrapGsk(
                                    buildJsonObject {
                                        put("recipientKxSecretB64", identity.kxSecretKeyB64)
                                        put("groupId", compiled.groupId)
                                        put("newKeyEpoch", activeRot.keyEpoch)
                                        put("eventHeight", activeRot.height)
                                        put(
                                            "parentEventIds",
                                            buildJsonArray { activeRot.parentEventIds.forEach { add(it) } },
                                        )
                                        put("recipientDeviceId", identity.deviceId)
                                        put("actorDeviceId", activeRot.actorDeviceId)
                                        put("wrappedEntry", wrappedObj)
                                    }.toString(),
                                ).getOrThrow()
                        val gskB64 = unwrapped["gskB64"]!!.jsonPrimitive.content
                        gskVault.put(activeRot.keyEpoch, activeRot.keyEventId, gskB64, activeRot.actorDeviceId, now)
                    }
                }

                gskVault.prune(
                    activeKeyEpoch = compiled.activeKeyEpoch,
                    activeKeyEventId = compiled.activeKeyEventId,
                    validKeyEventIds = compiled.validKeyEventIds,
                    nowMs = now,
                )

                val sealedVault = sealVaultLocked(identity)
                val sealedHintKey = secretBox.seal(codecs.base64Decode(groupHintKeyB64))
                val effectiveName = groupName.ifBlank { compiled.groupName }

                val newGroupRecord =
                    buildGroupRecord(
                        compiled = compiled,
                        groupNameOverride = effectiveName,
                        localDeviceId = identity.deviceId,
                        activeGskEnc = sealedVault,
                        groupHintKeyEnc = sealedHintKey,
                        now = now,
                    )
                val existingReceivedAtById =
                    syncGroupDao
                        .getRosterEventsByGroupId(compiled.groupId)
                        .associate { it.eventId to it.receivedAt }
                val receivedAtMs = nextMonotonicReceivedAtMs(compiled.groupId, now)
                val memberRecords = mapCompiledMembers(compiled.groupId, compiled, emptyMap(), now)
                val eventRecords =
                    eventObjects.map { ev ->
                        val evId = ev["eventId"]!!.jsonPrimitive.content
                        GroupRosterEventRecord(
                            eventId = evId,
                            groupId = compiled.groupId,
                            height = ev["height"]!!.jsonPrimitive.long,
                            eventBytes = ev.toString().encodeToByteArray(),
                            receivedAt = existingReceivedAtById[evId]?.takeIf { it > 0L } ?: receivedAtMs,
                        )
                    }
                syncGroupDao.replaceActiveGroupAtomically(newGroupRecord, memberRecords, eventRecords)
                publishSnapshotLocked(newGroupRecord)
                logger.info {
                    "Adopted SyncGroup v4 provision groupId=${compiled.groupId} " +
                        "keyEpoch=${compiled.activeKeyEpoch} inviterEndpoints=${inviterEndpoints.size}"
                }
                newGroupRecord
            }
        }

    override suspend fun resolveGskForEnvelope(
        keyEpoch: Long,
        keyEventId: String,
    ): String? =
        mutex.withLock {
            val group = syncGroupDao.getActiveSyncGroup() ?: return@withLock null
            loadVaultFromGroupLocked(group)
            val validIds = extractValidKeyEventIdsFromCompiledJson(group.compiledRosterJson)
            val now = nowMs()
            val sizeBefore = gskVault.snapshot().size
            val resolved =
                gskVault.resolve(
                    keyEpoch = keyEpoch,
                    keyEventId = keyEventId,
                    activeKeyEpoch = group.activeKeyEpoch,
                    activeKeyEventId = group.activeKeyEventId,
                    validKeyEventIds = validIds,
                    nowMs = now,
                )
            val prunedCount =
                if (validIds.isNotEmpty()) {
                    gskVault.prune(
                        activeKeyEpoch = group.activeKeyEpoch,
                        activeKeyEventId = group.activeKeyEventId,
                        validKeyEventIds = validIds,
                        nowMs = now,
                    )
                } else {
                    0
                }
            if (prunedCount > 0 || gskVault.snapshot().size < sizeBefore) {
                val identity = getOrCreateIdentityLocked()
                val sealedVault = sealVaultLocked(identity)
                syncGroupDao.upsertSyncGroup(
                    group.copy(
                        activeGskEnc = sealedVault,
                        updatedAt = now,
                    ),
                )
            }
            resolved
        }

    override suspend fun getCurrentActiveGskB64(): String =
        mutex.withLock {
            val group = requireActiveGroupLocked()
            loadVaultFromGroupLocked(group)
            gskVault.get(group.activeKeyEpoch, group.activeKeyEventId)?.gskB64
                ?: error(
                    "Active GSK missing from vault for group=${group.groupId} " +
                        "epoch=${group.activeKeyEpoch} event=${group.activeKeyEventId}",
                )
        }

    override suspend fun getGroupHintKeyB64(): String =
        mutex.withLock {
            val group = requireActiveGroupLocked()
            val raw = secretBox.open(group.groupHintKeyEnc)
            codecs.base64Encode(raw)
        }

    override suspend fun isLegacyMigratedToV4(legacyAppInstanceId: String): Boolean =
        syncGroupDao.isLegacyAppInstanceMigratedToV4(legacyAppInstanceId)

    override suspend fun isLegacyBridgePeer(legacyAppInstanceId: String): Boolean {
        if (syncGroupDao.isLegacyAppInstanceMigratedToV4(legacyAppInstanceId)) {
            return false
        }
        val legacyInfo = legacySyncRuntimeInfoDao?.getSyncRuntimeInfo(legacyAppInstanceId)
        return legacyInfo != null
    }

    override suspend fun confirmLegacyV2ToV4Upgrade(
        legacyAppInstanceId: String,
        peerDeviceId: String,
        joinIntentJson: String,
    ): Result<SyncGroupRecord> =
        runCatching {
            require(legacyAppInstanceId.isNotBlank()) { "legacyAppInstanceId must not be blank" }
            require(joinIntentJson.isNotBlank()) { "joinIntentJson must not be blank" }
            val updatedGroup =
                mutex.withLock {
                    val group = requireActiveGroupLocked()
                    loadVaultFromGroupLocked(group)
                    val identity = getOrCreateIdentityLocked()
                    val existingEvents = loadRosterEventObjectsLocked(group.groupId)
                    val compiledBefore = compileEventsOrThrow(existingEvents, emptyMap())

                    val joinIntentObj = json.parseToJsonElement(joinIntentJson).jsonObject
                    val targetDeviceId = joinIntentObj["targetDeviceId"]!!.jsonPrimitive.content
                    require(peerDeviceId.isBlank() || peerDeviceId == targetDeviceId) {
                        "peerDeviceId=$peerDeviceId does not match joinIntent targetDeviceId=$targetDeviceId"
                    }
                    val targetKxPubBytes = joinIntentObj["targetKxPub"]!!.jsonArray.toByteArrayFromUnsigned()
                    val targetKxPubB64 = codecs.base64Encode(targetKxPubBytes)

                    val parents = compiledBefore.headHashes.distinct().sorted()
                    val nextHeight = computeNextHeight(parents, existingEvents, compiledBefore.epoch)
                    val newKeyEpoch = compiledBefore.activeKeyEpoch + 1L
                    val now = nowMs()

                    val recipients = LinkedHashMap<String, String>()
                    compiledBefore.activeMembers.forEach { m ->
                        recipients[m.deviceId] = codecs.base64Encode(m.kxPublicKey)
                    }
                    recipients[targetDeviceId] = targetKxPubB64

                    val wrapResp =
                        wrapGskForRecipients(
                            groupId = group.groupId,
                            newKeyEpoch = newKeyEpoch,
                            eventHeight = nextHeight,
                            parentEventIds = parents,
                            actorDeviceId = identity.deviceId,
                            recipients = recipients,
                        )
                    val freshGskB64 = wrapResp["gskB64"]!!.jsonPrimitive.content
                    val keyRotationObj = wrapResp["keyRotation"]!!.jsonObject

                    val opObj =
                        buildJsonObject {
                            put("type", "ADD_MEMBER")
                            put("joinIntent", joinIntentObj)
                            put("computedMachineHint", JsonNull)
                            put("keyRotation", keyRotationObj)
                        }

                    val builtEvent =
                        buildSignedEvent(
                            groupId = group.groupId,
                            height = nextHeight,
                            parentEventIds = parents,
                            identity = identity,
                            displayTimestampMs = now,
                            op = opObj,
                        )
                    val newEventId = builtEvent["eventId"]!!.jsonPrimitive.content
                    val compiledAfter = compileEventsOrThrow(existingEvents + builtEvent, emptyMap())

                    gskVault.put(newKeyEpoch, newEventId, freshGskB64, identity.deviceId, now)
                    gskVault.prune(
                        activeKeyEpoch = compiledAfter.activeKeyEpoch,
                        activeKeyEventId = compiledAfter.activeKeyEventId,
                        validKeyEventIds = compiledAfter.validKeyEventIds,
                        nowMs = now,
                    )

                    val sealedVault = sealVaultLocked(identity)
                    val groupRecord =
                        buildGroupRecord(
                            compiled = compiledAfter,
                            groupNameOverride = group.groupName.ifBlank { compiledAfter.groupName },
                            localDeviceId = identity.deviceId,
                            activeGskEnc = sealedVault,
                            groupHintKeyEnc = group.groupHintKeyEnc,
                            now = now,
                        )
                    val existingMembers = syncGroupDao.getMembersByGroupId(group.groupId).associateBy { it.deviceId }
                    val updatedMembers =
                        mapCompiledMembers(group.groupId, compiledAfter, existingMembers, now).map { member ->
                            if (member.deviceId == targetDeviceId) {
                                member.copy(
                                    legacyAppInstanceId = legacyAppInstanceId,
                                    migratedToV4 = true,
                                )
                            } else {
                                member
                            }
                        }
                    val receivedAtMs = nextMonotonicReceivedAtMs(group.groupId, now)
                    val newEventRecords =
                        listOf(
                            GroupRosterEventRecord(
                                eventId = newEventId,
                                groupId = group.groupId,
                                height = builtEvent["height"]!!.jsonPrimitive.long,
                                eventBytes = builtEvent.toString().encodeToByteArray(),
                                receivedAt = receivedAtMs,
                            ),
                        )
                    syncGroupDao.commitGroupUpdateAndMarkLegacyMigrated(
                        group = groupRecord,
                        members = updatedMembers,
                        newEvents = newEventRecords,
                        peerDeviceId = targetDeviceId,
                        legacyAppInstanceId = legacyAppInstanceId,
                        updatedAt = now,
                    )
                    publishSnapshotLocked(groupRecord)
                    groupRecord
                }
            notifyRosterMutated(updatedGroup.groupId)
            updatedGroup
        }

    override suspend fun buildLocalUpgradeJoinIntentJson(
        targetGroupId: String,
        inviterDeviceId: String,
        inviterSignPubB64: String,
        requestedRole: String,
    ): Result<String> =
        runCatching {
            require(targetGroupId.isNotBlank()) { "targetGroupId must not be blank" }
            require(inviterDeviceId.isNotBlank()) { "inviterDeviceId must not be blank" }
            val inviterSignPub = codecs.base64Decode(inviterSignPubB64)
            require(inviterSignPub.size == 32) { "inviterSignPubB64 must decode to 32 bytes" }

            val identity = getLocalIdentity()
            val targetSignPub = codecs.base64Decode(identity.signPublicKeyB64)
            val targetKxPub = codecs.base64Decode(identity.kxPublicKeyB64)
            val normalizedRole = if (requestedRole.trim().uppercase() == "MEMBER") "MEMBER" else "ADMIN"
            val sessionId = CryptographyRandom.nextBytes(16)
            val nonceA = CryptographyRandom.nextBytes(16)
            val nonceB = CryptographyRandom.nextBytes(16)
            val transcriptHash = CryptographyRandom.nextBytes(32)
            val rosterHeadHashes = emptyList<String>()
            val expiresAtMs = nowMs() + UPGRADE_JOIN_INTENT_TTL_MS
            val displayName = localDeviceNameProvider().ifBlank { "NemessixPaste Device" }
            val platform = localPlatformProvider().ifBlank { "Desktop" }

            val preimage =
                encodeJoinIntentCanonicalPreimage(
                    protocolVersion = 4,
                    groupId = targetGroupId,
                    inviterDeviceId = inviterDeviceId,
                    inviterSignPub = inviterSignPub,
                    targetDeviceId = identity.deviceId,
                    targetSignPub = targetSignPub,
                    targetKxPub = targetKxPub,
                    requestedRole = normalizedRole,
                    sessionId = sessionId,
                    nonceA = nonceA,
                    nonceB = nonceB,
                    spakeTranscriptHash = transcriptHash,
                    rosterHeadHashes = rosterHeadHashes,
                    expiresAtMs = expiresAtMs,
                    displayName = displayName,
                    platform = platform,
                )
            val sigB64 =
                crypto
                    .ed25519Sign(identity.signSecretKeyB64, codecs.base64Encode(preimage))
                    .getOrThrow()
            val sigBytes = codecs.base64Decode(sigB64)

            buildJsonObject {
                put("protocolVersion", 4)
                put("groupId", targetGroupId)
                put("inviterDeviceId", inviterDeviceId)
                put("inviterSignPub", inviterSignPub.toUnsignedJsonArray())
                put("targetDeviceId", identity.deviceId)
                put("targetSignPub", targetSignPub.toUnsignedJsonArray())
                put("targetKxPub", targetKxPub.toUnsignedJsonArray())
                put("requestedRole", normalizedRole)
                put("sessionId", sessionId.toUnsignedJsonArray())
                put("nonceA", nonceA.toUnsignedJsonArray())
                put("nonceB", nonceB.toUnsignedJsonArray())
                put("spakeTranscriptHash", transcriptHash.toUnsignedJsonArray())
                put("rosterHeadHashes", JsonArray(emptyList()))
                put("expiresAtMs", expiresAtMs)
                put("displayName", displayName)
                put("platform", platform)
                put("memberAcceptanceSig", sigBytes.toUnsignedJsonArray())
            }.toString()
        }

    override suspend fun initiateLegacyV2ToV4Upgrade(legacyAppInstanceId: String): Result<SyncGroupRecord> =
        runCatching {
            require(legacyAppInstanceId.isNotBlank()) { "legacyAppInstanceId must not be blank" }
            val activeGroup = ensureInitialized()
            if (syncGroupDao.isLegacyAppInstanceMigratedToV4(legacyAppInstanceId)) {
                return@runCatching activeGroup
            }
            val snapshot = reloadStatusSnapshot() ?: _status.value
            val legacyPeer =
                snapshot?.legacyPeers?.firstOrNull { it.appInstanceId == legacyAppInstanceId }
                    ?: error("Legacy peer $legacyAppInstanceId not found")
            val code =
                legacyPeer.upgradeVerificationCode?.takeIf { it.length == 6 && it.all(Char::isDigit) }
                    ?: error("Missing 6-digit upgrade verification code for $legacyAppInstanceId")
            // Explicitly record local user's 1-click confirmation so bidirectional upgrade is mutually authorized.
            approveLegacyV2ToV4Upgrade(legacyAppInstanceId, code).getOrThrow()
            val handler =
                onRequestLegacyUpgrade
                    ?: error("Legacy v2->v4 upgrade transport is not configured for $legacyAppInstanceId")
            handler(legacyPeer).getOrThrow()
        }

    override suspend fun approveLegacyV2ToV4Upgrade(
        legacyAppInstanceId: String,
        verificationCode: String,
    ): Result<Unit> =
        runCatching {
            val trimmedId = legacyAppInstanceId.trim()
            val trimmedCode = verificationCode.trim()
            require(trimmedId.isNotBlank()) { "legacyAppInstanceId must not be blank" }
            require(trimmedCode.length == 6 && trimmedCode.all(Char::isDigit)) {
                "verificationCode must be a 6-digit numeric code"
            }
            val group = ensureInitialized()
            require(!syncGroupDao.isLegacyAppInstanceMigratedToV4(trimmedId)) {
                "Legacy peer $trimmedId is already migrated to SyncGroup v4"
            }
            require(!isLegacyMigratedToV4(trimmedId)) {
                "Legacy peer $trimmedId is already migrated to SyncGroup v4"
            }
            val expected =
                expectedLegacyUpgradeVerificationCode(trimmedId)
                    ?: error("Legacy peer $trimmedId is not a paired legacy bridge peer")
            require(constantTimeStringEquals(trimmedCode, expected)) {
                "Verification code mismatch for legacy peer $trimmedId"
            }
            val now = nowMs()
            mutex.withLock {
                pruneExpiredLegacyApprovalsLocked(now)
                approvedLegacyUpgrades[trimmedId] =
                    LegacyUpgradeApproval(
                        verificationCode = expected,
                        expiresAtMs = now + LEGACY_UPGRADE_APPROVAL_TTL_MS,
                    )
                pendingLegacyUpgradePrompts.remove(trimmedId)
                publishSnapshotLocked(group)
            }
        }

    override suspend fun isLegacyV2ToV4UpgradeApproved(
        legacyAppInstanceId: String,
        verificationCode: String,
    ): Boolean =
        mutex.withLock {
            val now = nowMs()
            pruneExpiredLegacyApprovalsLocked(now)
            val approval = approvedLegacyUpgrades[legacyAppInstanceId] ?: return@withLock false
            approval.expiresAtMs >= now && constantTimeStringEquals(approval.verificationCode, verificationCode)
        }

    override suspend fun consumeApprovedLegacyV2ToV4Upgrade(
        legacyAppInstanceId: String,
        verificationCode: String,
    ): Boolean =
        mutex.withLock {
            val now = nowMs()
            pruneExpiredLegacyApprovalsLocked(now)
            val approval = approvedLegacyUpgrades[legacyAppInstanceId] ?: return@withLock false
            if (approval.expiresAtMs < now || !constantTimeStringEquals(approval.verificationCode, verificationCode)) {
                return@withLock false
            }
            approvedLegacyUpgrades.remove(legacyAppInstanceId)
            pendingLegacyUpgradePrompts.remove(legacyAppInstanceId)
            true
        }

    override suspend fun expectedLegacyUpgradeVerificationCode(legacyAppInstanceId: String): String? {
        val trimmed = legacyAppInstanceId.trim()
        if (trimmed.isBlank()) return null
        if (!isLegacyBridgePeer(trimmed) && !isLegacyMigratedToV4(trimmed)) return null
        val group = syncGroupDao.getActiveSyncGroup() ?: ensureInitialized()
        val localLegacyId = localLegacyAppInstanceIdProvider().ifBlank { group.localDeviceId }
        return computeUpgradeVerificationCode(localLegacyId, trimmed)
    }

    override suspend fun recordIncomingLegacyUpgradePrompt(
        legacyAppInstanceId: String,
        peerDeviceId: String,
    ) {
        mutex.withLock {
            pendingLegacyUpgradePrompts.add(legacyAppInstanceId)
            syncGroupDao.getActiveSyncGroup()?.let { publishSnapshotLocked(it) }
        }
        logger.info {
            "Recorded pending 1-click legacy upgrade prompt for " +
                "legacyAppInstanceId=$legacyAppInstanceId peer=$peerDeviceId"
        }
    }

    private fun pruneExpiredLegacyApprovalsLocked(now: Long) {
        val iter = approvedLegacyUpgrades.entries.iterator()
        while (iter.hasNext()) {
            if (now > iter.next().value.expiresAtMs) {
                iter.remove()
            }
        }
    }

    private fun constantTimeStringEquals(
        a: String,
        b: String,
    ): Boolean {
        val ba = a.encodeToByteArray()
        val bb = b.encodeToByteArray()
        var diff = ba.size xor bb.size
        val len = minOf(ba.size, bb.size)
        for (i in 0 until len) {
            diff = diff or (ba[i].toInt() xor bb[i].toInt())
        }
        return diff == 0
    }

    override suspend fun getLegacyAppInstanceIdForPeer(deviceId: String): String? {
        val group = syncGroupDao.getActiveSyncGroup() ?: return null
        return syncGroupDao.getMember(group.groupId, deviceId)?.legacyAppInstanceId
    }

    override fun updateActiveChannel(channel: ActivePeerChannel) {
        activeChannelsMap[channel.deviceId] = channel
        val current = _status.value ?: return
        _status.value = current.copy(activeChannels = activeChannelsMap.toMap())
    }

    override fun refreshStatusSnapshot() {
        val current = _status.value ?: return
        _status.value = current.copy(activeChannels = activeChannelsMap.toMap())
    }

    /**
     * Suspends and reloads full [SyncGroupStatusSnapshot] from SQLite (including legacy peers).
     */
    suspend fun reloadStatusSnapshot(): SyncGroupStatusSnapshot? =
        mutex.withLock {
            val group = syncGroupDao.getActiveSyncGroup() ?: return@withLock null
            publishSnapshotLocked(group)
        }

    /**
     * Signs a `GROUP_MERGE` co-signature preimage using the local admin's Ed25519 key.
     */
    suspend fun signMergeCoSignature(
        winnerGroupId: String,
        loserGroupId: String,
        winnerHeadHashes: List<String>,
        loserHeadHashes: List<String>,
        importedMembersJson: JsonArray,
        importedRevokedIds: List<String>,
        explicitWinnerGroupId: String? = null,
    ): Result<String> =
        runCatching {
            val identity = getLocalIdentity()
            val sel =
                if (!explicitWinnerGroupId.isNullOrBlank()) {
                    buildJsonObject {
                        put("mode", "EXPLICIT_DUAL_ADMIN_CHOICE")
                        put("winnerGroupId", explicitWinnerGroupId)
                    }
                } else {
                    buildJsonObject { put("mode", "NON_INTERACTIVE_GENESIS_ASC") }
                }
            val resp =
                crypto
                    .signGroupMergeCosig(
                        buildJsonObject {
                            put("coSignerSignSecretB64", identity.signSecretKeyB64)
                            put("winnerGroupId", winnerGroupId)
                            put("loserGroupId", loserGroupId)
                            put("winnerHeadHashes", buildJsonArray { winnerHeadHashes.sorted().forEach { add(it) } })
                            put("loserHeadHashes", buildJsonArray { loserHeadHashes.sorted().forEach { add(it) } })
                            put("importedMembers", importedMembersJson)
                            put(
                                "importedRevokedIds",
                                buildJsonArray { importedRevokedIds.sorted().forEach { add(it) } },
                            )
                            put("winnerSelection", sel)
                        }.toString(),
                    ).getOrThrow()
            resp["coSignatureB64"]!!.jsonPrimitive.content
        }

    private suspend fun nextMonotonicReceivedAtMs(
        groupId: String,
        floorMs: Long = 0L,
    ): Long {
        val maxExistingReceivedAtMs =
            if (groupId.isNotBlank()) {
                syncGroupDao
                    .getRosterEventsByGroupId(groupId)
                    .maxOfOrNull { it.receivedAt }
                    ?: 0L
            } else {
                0L
            }
        val next = maxOf(lastEventReceivedAtMs, nowMs(), maxExistingReceivedAtMs, floorMs, 1L)
        lastEventReceivedAtMs = next
        return next
    }

    private fun isForbiddenGroupNameChar(c: Char): Boolean =
        c.isISOControl() ||
            c in '\u202A'..'\u202E' ||
            c in '\u2066'..'\u2069' ||
            c == '\u200E' ||
            c == '\u200F' ||
            c == '\u061C'

    private fun hasUnpairedSurrogate(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return true
                i += 2
            } else if (c.isLowSurrogate()) {
                return true
            } else {
                i++
            }
        }
        return false
    }

    private suspend fun requireActiveGroupLocked(): SyncGroupRecord =
        syncGroupDao.getActiveSyncGroup()
            ?: error("SyncGroup is not initialized; call ensureInitialized() first")

    private suspend fun getOrCreateIdentityLocked(): LocalV4Identity {
        cachedIdentity?.let { return it }

        // 1. Check active SyncGroup's sealed vault first.
        val activeGroup = syncGroupDao.getActiveSyncGroup()
        if (activeGroup != null && activeGroup.activeGskEnc.isNotEmpty()) {
            val decoded = runCatching { openVaultPayload(activeGroup.activeGskEnc) }.getOrNull()
            if (decoded?.localIdentity != null) {
                cachedIdentity = decoded.localIdentity
                gskVault.replaceAll(decoded.entries)
                return decoded.localIdentity
            }
        }

        // 2. Check optional SecureIO mirror.
        val storedInSecureIo =
            secureIO?.serializedPublicKey(LOCAL_V4_IDENTITY_STORAGE_KEY)?.let { enc ->
                runCatching {
                    val plain = secretBox.open(enc).decodeToString()
                    json.decodeFromString<LocalV4Identity>(plain)
                }.getOrNull()
            }
        if (storedInSecureIo != null) {
            cachedIdentity = storedInSecureIo
            return storedInSecureIo
        }

        // 3. Generate fresh Ed25519 + X25519 + self-certifying `npd_...` identity in Rust.
        val identity = generateLocalIdentity()
        cachedIdentity = identity
        persistIdentityMirrorLocked(identity)
        return identity
    }

    private fun generateLocalIdentity(): LocalV4Identity {
        val generated = crypto.generateIdentity().getOrThrow()
        return LocalV4Identity(
            deviceId = generated["deviceId"]!!.jsonPrimitive.content,
            signPublicKeyB64 = generated["signPublicKeyB64"]!!.jsonPrimitive.content,
            kxPublicKeyB64 = generated["kxPublicKeyB64"]!!.jsonPrimitive.content,
            signSecretKeyB64 = generated["signSecretKeyB64"]!!.jsonPrimitive.content,
            kxSecretKeyB64 = generated["kxSecretKeyB64"]!!.jsonPrimitive.content,
        )
    }

    private suspend fun persistIdentityMirrorLocked(identity: LocalV4Identity) {
        secureIO?.let { io ->
            runCatching {
                val sealed = secretBox.seal(json.encodeToString(identity).encodeToByteArray())
                io.saveCryptPublicKey(LOCAL_V4_IDENTITY_STORAGE_KEY, sealed)
            }.onFailure {
                logger.warn(it) { "Failed to mirror encrypted LocalV4Identity in SecureIO" }
            }
        }
    }

    private suspend fun loadVaultFromGroupLocked(group: SyncGroupRecord) {
        if (group.activeGskEnc.isEmpty()) return
        val payload = runCatching { openVaultPayload(group.activeGskEnc) }.getOrNull() ?: return
        if (payload.localIdentity != null && cachedIdentity == null) {
            cachedIdentity = payload.localIdentity
        }
        gskVault.replaceAll(payload.entries)
    }

    private suspend fun openVaultPayload(ciphertext: ByteArray): SealedGskVaultPayload {
        val plaintext = secretBox.open(ciphertext).decodeToString()
        return json.decodeFromString<SealedGskVaultPayload>(plaintext)
    }

    private suspend fun sealVaultLocked(identity: LocalV4Identity): ByteArray {
        persistIdentityMirrorLocked(identity)
        val payload =
            SealedGskVaultPayload(
                version = 1,
                localIdentity = identity,
                entries = gskVault.snapshot(),
            )
        return secretBox.seal(json.encodeToString(payload).encodeToByteArray())
    }

    private fun computeLocalMachineHintOrNull(groupHintKeyB64: String): String? {
        val rawHwUuid = localHardwareUuidProvider()?.takeIf { it.isNotEmpty() } ?: return null
        val hwUuidB64 = codecs.base64Encode(rawHwUuid)
        rawHwUuid.fill(0)
        return crypto.computeMachineHint(groupHintKeyB64, hwUuidB64).getOrNull()
    }

    private suspend fun loadRosterEventObjectsLocked(groupId: String): List<JsonObject> =
        syncGroupDao
            .getRosterEventsByGroupId(groupId)
            .map { rec -> json.parseToJsonElement(rec.eventBytes.decodeToString()).jsonObject }

    private fun wrapGskForRecipients(
        groupId: String,
        newKeyEpoch: Long,
        eventHeight: Long,
        parentEventIds: List<String>,
        actorDeviceId: String,
        recipients: Map<String, String>,
    ): JsonObject =
        crypto
            .wrapGskBatch(
                buildJsonObject {
                    put("groupId", groupId)
                    put("newKeyEpoch", newKeyEpoch)
                    put("eventHeight", eventHeight)
                    put("parentEventIds", buildJsonArray { parentEventIds.sorted().forEach { add(it) } })
                    put("actorDeviceId", actorDeviceId)
                    put(
                        "recipients",
                        buildJsonArray {
                            recipients.entries.sortedBy { it.key }.forEach { (devId, kxPubB64) ->
                                add(
                                    buildJsonObject {
                                        put("deviceId", devId)
                                        put("kxPubB64", kxPubB64)
                                    },
                                )
                            }
                        },
                    )
                }.toString(),
            ).getOrThrow()

    private fun buildSignedEvent(
        groupId: String,
        height: Long,
        parentEventIds: List<String>,
        identity: LocalV4Identity,
        displayTimestampMs: Long,
        op: JsonObject,
    ): JsonObject {
        val built =
            crypto
                .buildAndSignRosterEvent(
                    buildJsonObject {
                        put("groupId", groupId)
                        put("height", height)
                        put("parentEventIds", buildJsonArray { parentEventIds.distinct().sorted().forEach { add(it) } })
                        put("actorDeviceId", identity.deviceId)
                        put("actorSignSecretB64", identity.signSecretKeyB64)
                        put("displayTimestampMs", displayTimestampMs)
                        put("op", op)
                    }.toString(),
                ).getOrThrow()
        return built["event"]!!.jsonObject
    }

    private fun compileEventsOrThrow(
        events: List<JsonObject>,
        loserProofs: Map<String, List<JsonObject>>,
    ): ParsedCompiledRoster {
        val req =
            buildJsonObject {
                put("events", JsonArray(events))
                if (loserProofs.isNotEmpty()) {
                    put(
                        "loserProofs",
                        buildJsonObject {
                            loserProofs.forEach { (hash, list) ->
                                put(hash, JsonArray(list))
                            }
                        },
                    )
                }
            }.toString()
        val compiledObj = crypto.compileRoster(req).getOrThrow()
        return parseCompiledRoster(compiledObj)
    }

    private fun unwrapAllValidRotationsForLocalLocked(
        groupId: String,
        identity: LocalV4Identity,
        compiled: ParsedCompiledRoster,
        now: Long,
    ) {
        for (rot in compiled.validKeyRotations) {
            if (gskVault.get(rot.keyEpoch, rot.keyEventId) != null) continue
            val wrappedEntry = rot.wrappedGskByDevice[identity.deviceId] ?: continue
            val unwrapped =
                crypto.unwrapGsk(
                    buildJsonObject {
                        put("recipientKxSecretB64", identity.kxSecretKeyB64)
                        put("groupId", groupId)
                        put("newKeyEpoch", rot.keyEpoch)
                        put("eventHeight", rot.height)
                        put("parentEventIds", buildJsonArray { rot.parentEventIds.forEach { add(it) } })
                        put("recipientDeviceId", identity.deviceId)
                        put("actorDeviceId", rot.actorDeviceId)
                        put("wrappedEntry", wrappedEntry)
                    }.toString(),
                )
            unwrapped
                .onSuccess { res ->
                    val gskB64 = res["gskB64"]!!.jsonPrimitive.content
                    gskVault.put(rot.keyEpoch, rot.keyEventId, gskB64, rot.actorDeviceId, now)
                }.onFailure { err ->
                    logger.warn(err) {
                        "Failed to unwrap GSK for epoch=${rot.keyEpoch} event=${rot.keyEventId}"
                    }
                }
        }
    }

    private suspend fun commitCompiledUpdateLocked(
        existingGroup: SyncGroupRecord,
        identity: LocalV4Identity,
        compiled: ParsedCompiledRoster,
        newEvents: List<JsonObject>,
        now: Long,
        groupNameOverride: String? = null,
    ): SyncGroupRecord {
        val sealedVault = sealVaultLocked(identity)
        val updatedGroup =
            buildGroupRecord(
                compiled = compiled,
                groupNameOverride =
                    groupNameOverride?.takeIf(String::isNotBlank)
                        ?: compiled.groupName.ifBlank { existingGroup.groupName },
                localDeviceId = identity.deviceId,
                activeGskEnc = sealedVault,
                groupHintKeyEnc = existingGroup.groupHintKeyEnc,
                now = now,
            )
        val receivedAtMs = nextMonotonicReceivedAtMs(existingGroup.groupId, now)
        val existingMembers = syncGroupDao.getMembersByGroupId(existingGroup.groupId).associateBy { it.deviceId }
        val updatedMembers = mapCompiledMembers(existingGroup.groupId, compiled, existingMembers, now)
        val newEventRecords =
            newEvents.map { ev ->
                GroupRosterEventRecord(
                    eventId = ev["eventId"]!!.jsonPrimitive.content,
                    groupId = existingGroup.groupId,
                    height = ev["height"]!!.jsonPrimitive.long,
                    eventBytes = ev.toString().encodeToByteArray(),
                    receivedAt = receivedAtMs,
                )
            }
        syncGroupDao.commitCompiledRosterAtomically(updatedGroup, updatedMembers, newEventRecords)
        publishSnapshotLocked(updatedGroup)
        return updatedGroup
    }

    private fun buildGroupRecord(
        compiled: ParsedCompiledRoster,
        groupNameOverride: String,
        localDeviceId: String,
        activeGskEnc: ByteArray,
        groupHintKeyEnc: ByteArray,
        now: Long,
    ): SyncGroupRecord =
        SyncGroupRecord(
            groupId = compiled.groupId,
            groupName = groupNameOverride.ifBlank { compiled.groupName },
            localDeviceId = localDeviceId,
            epoch = compiled.epoch,
            activeKeyEpoch = compiled.activeKeyEpoch,
            activeKeyEventId = compiled.activeKeyEventId,
            headHashesJson = json.encodeToString(compiled.headHashes),
            compileStatus = compiled.compileStatus,
            activeGskEnc = activeGskEnc,
            groupHintKeyEnc = groupHintKeyEnc,
            compiledRosterJson = compiled.rawJson.toString(),
            updatedAt = now,
        )

    private fun mapCompiledMembers(
        groupId: String,
        compiled: ParsedCompiledRoster,
        existingByDeviceId: Map<String, GroupMemberRecord>,
        now: Long,
    ): List<GroupMemberRecord> {
        val out = LinkedHashMap<String, GroupMemberRecord>()
        for (m in compiled.activeMembers) {
            val prev = existingByDeviceId[m.deviceId]
            out[m.deviceId] =
                GroupMemberRecord(
                    groupId = groupId,
                    deviceId = m.deviceId,
                    legacyAppInstanceId = prev?.legacyAppInstanceId,
                    migratedToV4 = prev?.migratedToV4 ?: false,
                    displayName = m.displayName,
                    noteName = prev?.noteName,
                    platform = m.platform,
                    role = m.role,
                    state = GroupMemberRecord.STATE_ACTIVE,
                    signPublicKey = m.signPublicKey,
                    kxPublicKey = m.kxPublicKey,
                    machineHint = m.machineHint,
                    addEventId = m.addEventId,
                    endorsementsJson = JsonArray(m.endorsements).toString(),
                    allowSend = prev?.allowSend ?: true,
                    allowReceive = prev?.allowReceive ?: true,
                    updatedAt = now,
                )
        }
        for (q in compiled.quarantinedMembers) {
            if (q.deviceId in out) continue
            val prev = existingByDeviceId[q.deviceId]
            out[q.deviceId] =
                GroupMemberRecord(
                    groupId = groupId,
                    deviceId = q.deviceId,
                    legacyAppInstanceId = prev?.legacyAppInstanceId,
                    migratedToV4 = prev?.migratedToV4 ?: false,
                    displayName = prev?.displayName ?: q.deviceId,
                    noteName = prev?.noteName,
                    platform = prev?.platform ?: "Unknown",
                    role = prev?.role ?: GroupMemberRecord.ROLE_MEMBER,
                    state = GroupMemberRecord.STATE_QUARANTINED,
                    signPublicKey = prev?.signPublicKey ?: ByteArray(0),
                    kxPublicKey = prev?.kxPublicKey ?: ByteArray(0),
                    machineHint = prev?.machineHint,
                    addEventId = q.addEventId,
                    endorsementsJson = "[]",
                    allowSend = false,
                    allowReceive = false,
                    updatedAt = now,
                )
        }
        for (r in compiled.revokedMembers) {
            if (r.deviceId in out) continue
            val prev = existingByDeviceId[r.deviceId]
            out[r.deviceId] =
                GroupMemberRecord(
                    groupId = groupId,
                    deviceId = r.deviceId,
                    legacyAppInstanceId = prev?.legacyAppInstanceId,
                    migratedToV4 = prev?.migratedToV4 ?: false,
                    displayName = prev?.displayName ?: r.deviceId,
                    noteName = prev?.noteName,
                    platform = prev?.platform ?: "Unknown",
                    role = prev?.role ?: GroupMemberRecord.ROLE_MEMBER,
                    state = GroupMemberRecord.STATE_REVOKED,
                    signPublicKey = prev?.signPublicKey ?: ByteArray(0),
                    kxPublicKey = prev?.kxPublicKey ?: ByteArray(0),
                    machineHint = prev?.machineHint,
                    addEventId = r.revokeEventId,
                    endorsementsJson = "[]",
                    allowSend = false,
                    allowReceive = false,
                    updatedAt = now,
                )
        }
        return out.values.toList()
    }

    private suspend fun publishSnapshotLocked(group: SyncGroupRecord): SyncGroupStatusSnapshot {
        val members = syncGroupDao.getMembersByGroupId(group.groupId)
        val localRole =
            members.firstOrNull { it.deviceId == group.localDeviceId }?.role
                ?: GroupMemberRecord.ROLE_ADMIN
        val headHashes =
            runCatching { json.decodeFromString<List<String>>(group.headHashesJson) }.getOrDefault(emptyList())
        val conflictInfo =
            runCatching {
                val obj = json.parseToJsonElement(group.compiledRosterJson).jsonObject
                obj["conflictDetail"]
                    ?.takeIf { it !is JsonNull }
                    ?.jsonObject
                    ?.let { cd ->
                        SyncGroupConflictInfo(
                            revokeAByBEventId = cd["eventBId"]!!.jsonPrimitive.content,
                            revokeBByAEventId = cd["eventAId"]!!.jsonPrimitive.content,
                            adminADeviceId = cd["actorA"]!!.jsonPrimitive.content,
                            adminBDeviceId = cd["actorB"]!!.jsonPrimitive.content,
                        )
                    }
            }.getOrNull()

        val localLegacyId = localLegacyAppInstanceIdProvider().ifBlank { group.localDeviceId }
        val legacyPeers =
            legacySyncRuntimeInfoDao
                ?.getAllSyncRuntimeInfos()
                ?.map { legacy ->
                    val migrated = syncGroupDao.isLegacyAppInstanceMigratedToV4(legacy.appInstanceId)
                    LegacyBridgePeerView(
                        appInstanceId = legacy.appInstanceId,
                        deviceName = legacy.getDeviceDisplayName(),
                        platform = legacy.platform.name,
                        migratedToV4 = migrated,
                        supportsV4Upgrade = !migrated,
                        upgradeVerificationCode =
                            if (!migrated) {
                                computeUpgradeVerificationCode(localLegacyId, legacy.appInstanceId)
                            } else {
                                null
                            },
                        endpoint =
                            legacy.connectHostAddress?.takeIf { it.isNotBlank() && legacy.port > 0 }?.let { host ->
                                val trimmedHost = host.trim()
                                val formattedHost =
                                    if (trimmedHost.contains(':') &&
                                        !(trimmedHost.startsWith('[') && trimmedHost.endsWith(']'))
                                    ) {
                                        "[$trimmedHost]"
                                    } else {
                                        trimmedHost
                                    }
                                "$formattedHost:${legacy.port}"
                            },
                        awaitingLocalConfirmation = !migrated && legacy.appInstanceId in pendingLegacyUpgradePrompts,
                    )
                }.orEmpty()

        val snapshot =
            SyncGroupStatusSnapshot(
                groupId = group.groupId,
                groupName = group.groupName,
                localDeviceId = group.localDeviceId,
                localRole = localRole,
                compileStatus = group.compileStatus,
                epoch = group.epoch,
                activeKeyEpoch = group.activeKeyEpoch,
                activeKeyEventId = group.activeKeyEventId,
                headHashes = headHashes,
                members = members,
                activeChannels = activeChannelsMap.toMap(),
                conflict = conflictInfo,
                legacyPeers = legacyPeers,
            )
        _status.value = snapshot
        return snapshot
    }

    private fun extractValidKeyEventIdsFromCompiledJson(compiledJson: String): Set<String> =
        runCatching {
            val obj = json.parseToJsonElement(compiledJson).jsonObject
            obj["validKeyRotations"]
                ?.jsonArray
                ?.mapNotNull { it.jsonObject["keyEventId"]?.jsonPrimitive?.contentOrNull }
                ?.toSet()
                .orEmpty()
        }.getOrDefault(emptySet())

    private fun computeNextHeight(
        parents: List<String>,
        existingEvents: List<JsonObject>,
        fallbackEpoch: Long,
    ): Long {
        if (parents.isEmpty()) return 1L
        val heightById =
            existingEvents.associate {
                it["eventId"]!!.jsonPrimitive.content to it["height"]!!.jsonPrimitive.long
            }
        val maxParentHeight = parents.maxOfOrNull { heightById[it] ?: fallbackEpoch } ?: fallbackEpoch
        return maxParentHeight + 1L
    }

    private fun collectDescendantsIncludingRoot(
        rootEventId: String,
        events: List<JsonObject>,
    ): Set<String> {
        val childrenByParent = HashMap<String, MutableList<String>>()
        for (ev in events) {
            val id = ev["eventId"]!!.jsonPrimitive.content
            val parents = ev["parentEventIds"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
            for (p in parents) {
                childrenByParent.getOrPut(p) { mutableListOf() }.add(id)
            }
        }
        val visited = LinkedHashSet<String>()
        val queue = ArrayDeque<String>()
        visited.add(rootEventId)
        queue.addLast(rootEventId)
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (child in childrenByParent[cur].orEmpty()) {
                if (visited.add(child)) {
                    queue.addLast(child)
                }
            }
        }
        return visited
    }

    private data class ParsedMember(
        val deviceId: String,
        val displayName: String,
        val platform: String,
        val role: String,
        val signPublicKey: ByteArray,
        val kxPublicKey: ByteArray,
        val machineHint: String?,
        val addEventId: String,
        val addedBy: String,
        val endorsements: List<JsonObject>,
    )

    private data class ParsedQuarantined(
        val deviceId: String,
        val addEventId: String,
        val addedBy: String,
        val reason: String,
    )

    private data class ParsedRevoked(
        val deviceId: String,
        val revokeEventId: String,
        val revokedBy: String,
        val reason: String,
    )

    private data class ParsedConflict(
        val eventAId: String,
        val actorA: String,
        val targetA: String,
        val eventBId: String,
        val actorB: String,
        val targetB: String,
    )

    private data class ParsedKeyRotation(
        val keyEpoch: Long,
        val keyEventId: String,
        val actorDeviceId: String,
        val height: Long,
        val parentEventIds: List<String>,
        val wrappedGskByDevice: Map<String, JsonObject>,
    )

    private data class ParsedCompiledRoster(
        val rawJson: JsonObject,
        val groupId: String,
        val groupName: String,
        val genesisEventId: String?,
        val compileStatus: String,
        val epoch: Long,
        val activeKeyEpoch: Long,
        val activeKeyEventId: String,
        val headHashes: List<String>,
        val rawMembersArray: JsonArray,
        val activeMembers: List<ParsedMember>,
        val quarantinedMembers: List<ParsedQuarantined>,
        val revokedMembers: List<ParsedRevoked>,
        val conflictDetail: ParsedConflict?,
        val validKeyRotations: List<ParsedKeyRotation>,
        val needsConvergenceRotation: Boolean,
    ) {
        val validKeyEventIds: Set<String> = validKeyRotations.map { it.keyEventId }.toSet()
    }

    private fun parseCompiledRoster(obj: JsonObject): ParsedCompiledRoster {
        val rawMembers = obj["members"]?.jsonArray ?: JsonArray(emptyList())
        val activeMembers =
            rawMembers.map { elem ->
                val m = elem.jsonObject
                ParsedMember(
                    deviceId = m["deviceId"]!!.jsonPrimitive.content,
                    displayName = m["displayName"]!!.jsonPrimitive.content,
                    platform = m["platform"]!!.jsonPrimitive.content,
                    role = m["role"]!!.jsonPrimitive.content,
                    signPublicKey = m["signPublicKey"]!!.jsonArray.toByteArrayFromUnsigned(),
                    kxPublicKey = m["kxPublicKey"]!!.jsonArray.toByteArrayFromUnsigned(),
                    machineHint = m["machineHint"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull,
                    addEventId = m["addEventId"]!!.jsonPrimitive.content,
                    addedBy = m["addedBy"]!!.jsonPrimitive.content,
                    endorsements = m["endorsements"]?.jsonArray?.map { it.jsonObject }.orEmpty(),
                )
            }
        val quarantined =
            obj["quarantined"]?.jsonArray.orEmpty().map { elem ->
                val q = elem.jsonObject
                ParsedQuarantined(
                    deviceId = q["deviceId"]!!.jsonPrimitive.content,
                    addEventId = q["addEventId"]!!.jsonPrimitive.content,
                    addedBy = q["addedBy"]!!.jsonPrimitive.content,
                    reason = q["reason"]!!.jsonPrimitive.content,
                )
            }
        val revoked =
            obj["revoked"]?.jsonArray.orEmpty().map { elem ->
                val r = elem.jsonObject
                ParsedRevoked(
                    deviceId = r["deviceId"]!!.jsonPrimitive.content,
                    revokeEventId = r["revokeEventId"]!!.jsonPrimitive.content,
                    revokedBy = r["revokedBy"]!!.jsonPrimitive.content,
                    reason = r["reason"]!!.jsonPrimitive.content,
                )
            }
        val conflict =
            obj["conflictDetail"]?.takeIf { it !is JsonNull }?.jsonObject?.let { cd ->
                ParsedConflict(
                    eventAId = cd["eventAId"]!!.jsonPrimitive.content,
                    actorA = cd["actorA"]!!.jsonPrimitive.content,
                    targetA = cd["targetA"]!!.jsonPrimitive.content,
                    eventBId = cd["eventBId"]!!.jsonPrimitive.content,
                    actorB = cd["actorB"]!!.jsonPrimitive.content,
                    targetB = cd["targetB"]!!.jsonPrimitive.content,
                )
            }
        val validRotations =
            obj["validKeyRotations"]?.jsonArray.orEmpty().map { elem ->
                val kr = elem.jsonObject
                val wrappedMap =
                    kr["wrappedGskByDevice"]
                        ?.jsonObject
                        ?.mapValues { (_, v) -> v.jsonObject }
                        .orEmpty()
                ParsedKeyRotation(
                    keyEpoch = kr["keyEpoch"]!!.jsonPrimitive.long,
                    keyEventId = kr["keyEventId"]!!.jsonPrimitive.content,
                    actorDeviceId = kr["actorDeviceId"]!!.jsonPrimitive.content,
                    height = kr["height"]!!.jsonPrimitive.long,
                    parentEventIds = kr["parentEventIds"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
                    wrappedGskByDevice = wrappedMap,
                )
            }

        return ParsedCompiledRoster(
            rawJson = obj,
            groupId = obj["groupId"]!!.jsonPrimitive.content,
            groupName = obj["groupName"]!!.jsonPrimitive.content,
            genesisEventId = obj["genesisEventId"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.contentOrNull,
            compileStatus = obj["compileStatus"]!!.jsonPrimitive.content,
            epoch = obj["epoch"]!!.jsonPrimitive.longOrNull ?: 1L,
            activeKeyEpoch = obj["activeKeyEpoch"]!!.jsonPrimitive.long,
            activeKeyEventId = obj["activeKeyEventId"]!!.jsonPrimitive.content,
            headHashes = obj["headHashes"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty(),
            rawMembersArray = rawMembers,
            activeMembers = activeMembers,
            quarantinedMembers = quarantined,
            revokedMembers = revoked,
            conflictDetail = conflict,
            validKeyRotations = validRotations,
            needsConvergenceRotation = obj["needsConvergenceRotation"]?.jsonPrimitive?.content == "true",
        )
    }

    private suspend fun notifyRosterMutated(groupId: String) {
        runCatching { onRosterMutated?.invoke(groupId) }
            .onFailure { logger.warn(it) { "onRosterMutated callback failed for groupId=$groupId" } }
    }

    private fun computeUpgradeVerificationCode(
        localLegacyId: String,
        peerLegacyId: String,
    ): String? {
        val input = "np-v4-upgrade|" + listOf(localLegacyId, peerLegacyId).sorted().joinToString("|")
        val digestHex = crypto.sha256Bytes(input.encodeToByteArray()).getOrNull() ?: return null
        if (digestHex.length < 6) return null
        val first3Bytes = digestHex.substring(0, 6).toIntOrNull(16) ?: return null
        return (first3Bytes % 1_000_000).toString().padStart(6, '0')
    }

    private fun encodeJoinIntentCanonicalPreimage(
        protocolVersion: Int,
        groupId: String,
        inviterDeviceId: String,
        inviterSignPub: ByteArray,
        targetDeviceId: String,
        targetSignPub: ByteArray,
        targetKxPub: ByteArray,
        requestedRole: String,
        sessionId: ByteArray,
        nonceA: ByteArray,
        nonceB: ByteArray,
        spakeTranscriptHash: ByteArray,
        rosterHeadHashes: List<String>,
        expiresAtMs: Long,
        displayName: String,
        platform: String,
    ): ByteArray {
        val out = ArrayList<Byte>(512)

        fun writeU32Be(value: Int) {
            out.add(((value ushr 24) and 0xFF).toByte())
            out.add(((value ushr 16) and 0xFF).toByte())
            out.add(((value ushr 8) and 0xFF).toByte())
            out.add((value and 0xFF).toByte())
        }

        fun writeU64Be(value: Long) {
            out.add(((value ushr 56) and 0xFF).toByte())
            out.add(((value ushr 48) and 0xFF).toByte())
            out.add(((value ushr 40) and 0xFF).toByte())
            out.add(((value ushr 32) and 0xFF).toByte())
            out.add(((value ushr 24) and 0xFF).toByte())
            out.add(((value ushr 16) and 0xFF).toByte())
            out.add(((value ushr 8) and 0xFF).toByte())
            out.add((value and 0xFF).toByte())
        }

        fun writeFieldBytes(
            fieldId: Int,
            payload: ByteArray,
        ) {
            out.add(fieldId.toByte())
            writeU32Be(payload.size)
            for (b in payload) out.add(b)
        }

        fun writeFieldStr(
            fieldId: Int,
            value: String,
        ) = writeFieldBytes(fieldId, value.encodeToByteArray())

        fun writeFieldU32(
            fieldId: Int,
            value: Int,
        ) {
            out.add(fieldId.toByte())
            writeU32Be(4)
            writeU32Be(value)
        }

        fun writeFieldU64(
            fieldId: Int,
            value: Long,
        ) {
            out.add(fieldId.toByte())
            writeU32Be(8)
            writeU64Be(value)
        }

        fun writeFieldSortedStrList(
            fieldId: Int,
            items: List<String>,
        ) {
            val sorted = items.sorted()
            val encoded = ArrayList<Byte>(4 + sorted.sumOf { 4 + it.encodeToByteArray().size })

            fun putU32(v: Int) {
                encoded.add(((v ushr 24) and 0xFF).toByte())
                encoded.add(((v ushr 16) and 0xFF).toByte())
                encoded.add(((v ushr 8) and 0xFF).toByte())
                encoded.add((v and 0xFF).toByte())
            }

            putU32(sorted.size)
            for (item in sorted) {
                val bytes = item.encodeToByteArray()
                putU32(bytes.size)
                for (b in bytes) encoded.add(b)
            }
            writeFieldBytes(fieldId, encoded.toByteArray())
        }

        val domain = JOIN_INTENT_DOMAIN.encodeToByteArray()
        writeU32Be(domain.size)
        for (b in domain) out.add(b)

        writeFieldU32(1, protocolVersion)
        writeFieldStr(2, groupId)
        writeFieldStr(3, inviterDeviceId)
        writeFieldBytes(4, inviterSignPub)
        writeFieldStr(5, targetDeviceId)
        writeFieldBytes(6, targetSignPub)
        writeFieldBytes(7, targetKxPub)
        writeFieldStr(8, requestedRole)
        writeFieldBytes(9, sessionId)
        writeFieldBytes(10, nonceA)
        writeFieldBytes(11, nonceB)
        writeFieldBytes(12, spakeTranscriptHash)
        writeFieldSortedStrList(13, rosterHeadHashes)
        writeFieldU64(14, expiresAtMs)
        writeFieldStr(15, displayName)
        writeFieldStr(16, platform)

        return out.toByteArray()
    }

    companion object {
        private const val LOCAL_V4_IDENTITY_STORAGE_KEY = "__syncgroup_v4_local_identity__"
        private const val JOIN_INTENT_DOMAIN = "NemessixPaste-JoinIntent-v4"
        private const val UPGRADE_JOIN_INTENT_TTL_MS = 300_000L
        private const val LEGACY_UPGRADE_APPROVAL_TTL_MS = 300_000L
        private const val MAX_RAW_GROUP_NAME_CHARS = 256
        private const val MAX_GROUP_NAME_SCALARS = 64

        internal fun ByteArray.toUnsignedJsonArray(): JsonArray =
            buildJsonArray {
                for (b in this@toUnsignedJsonArray) {
                    add(JsonPrimitive(b.toInt() and 0xFF))
                }
            }

        internal fun JsonArray.toByteArrayFromUnsigned(): ByteArray =
            ByteArray(size) { i ->
                (this[i].jsonPrimitive.int and 0xFF).toByte()
            }
    }
}

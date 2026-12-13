package com.destroyedteam.nemessixpaste.syncv4.routing

import com.destroyedteam.nemessixpaste.db.syncgroup.PeerEndpointHealthRecord
import com.destroyedteam.nemessixpaste.db.syncgroup.SyncGroupDao
import com.destroyedteam.nemessixpaste.syncv4.contracts.ChannelProbeMeasurement
import com.destroyedteam.nemessixpaste.syncv4.contracts.EndpointDiscoverySource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

/**
 * Local probe preference tier matching `nemessix-core::net::routing::RouteTier`.
 * Strictly derived from local OS routing metadata — NEVER from peer-advertised hints.
 */
enum class LocalRouteTier(
    val weight: Int,
    val connectTimeoutMs: Long,
    val probeTimeoutMs: Long,
    val staggerDelayMs: Long,
    val wireName: String,
) {
    TIER_1A(110, 300L, 600L, 0L, "TIER_1A"),
    TIER_1B(100, 300L, 600L, 0L, "TIER_1B"),
    TIER_2(60, 800L, 1_500L, 350L, "TIER_2"),
    TIER_3(20, 2_000L, 4_000L, 1_200L, "TIER_3"),
    EXCLUDED(0, 0L, 0L, Long.MAX_VALUE, "EXCLUDED"),
    ;

    fun isBetterThan(other: LocalRouteTier): Boolean = weight > other.weight

    companion object {
        fun fromRustTierName(name: String): LocalRouteTier =
            when (name) {
                "Tier1A", "TIER_1A" -> TIER_1A
                "Tier1B", "TIER_1B" -> TIER_1B
                "Tier2", "TIER_2" -> TIER_2
                "Tier3", "TIER_3" -> TIER_3
                else -> EXCLUDED
            }
    }
}

data class PeerCandidateEndpoint(
    val deviceId: String,
    val endpoint: String,
    val localTier: LocalRouteTier,
    val source: EndpointDiscoverySource,
    val lastSeenAtMs: Long,
)

data class EndpointBreakerState(
    val deviceId: String,
    val endpoint: String,
    var ewmaRttMs: Double? = null,
    var consecutiveFailures: Int = 0,
    var quarantineUntilMs: Long = 0L,
    var consecutiveProbeSuccesses: Int = 0,
)

enum class PeerChannelState {
    DISCONNECTED,
    PROBING,
    ACTIVE_T1,
    ACTIVE_T2,
    ACTIVE_T3,
    PROMOTING,
    FAILOVER,
}

data class ActivePeerChannel(
    val deviceId: String,
    val state: PeerChannelState,
    val tier: LocalRouteTier,
    val endpoint: String,
    val rttMs: Double?,
    val channelGeneration: Long,
    val promotedAtMs: Long,
    val drainingGenerations: Set<Long> = emptySet(),
)

data class IncomingGenerationCheck(
    val accepted: Boolean,
    val httpStatus: Int = 200,
    val errorCode: String? = null,
)

/**
 * RFC-004 v2.1 §3.1–§3.2 multi-channel routing & Make-Before-Break failback arbiter:
 * - Single-Winner Happy-Eyeballs probing (`0ms` T1A/1B -> `350ms` T2 -> `1200ms` T3) cancelling
 *   all losing probes immediately upon the first high-priority winner (closing F-14).
 * - Per-endpoint exponential circuit breaker (`10s -> 30s -> 120s -> 300s`) reset immediately
 *   on OS network change or fresh mDNS discovery.
 * - Single-Owner monotonic `channelGeneration` lease + `DRAINING` (2s) read-only drain window +
 *   hard `409 L1_STALE_CHANNEL_GEN` rejection for stale generations.
 * - Background Failback promotion requiring 2 consecutive higher-tier probes + 15s dwell
 *   hysteresis (bypassed immediately on OS network-change event for `<3s` LAN recovery!).
 */
class PeerChannelArbiterService(
    private val localDeviceId: String,
    private val probeFn: suspend (
        peerDeviceId: String,
        endpoint: String,
        timeoutMs: Long,
    ) -> Result<ChannelProbeMeasurement>,
    private val establishChannelFn: suspend (
        peerDeviceId: String,
        endpoint: String,
        channelGeneration: Long,
    ) -> Result<Unit> = { _, _, _ -> Result.success(Unit) },
    private val promoteChannelFn: suspend (
        peerDeviceId: String,
        endpoint: String,
        newGen: Long,
        oldGen: Long,
    ) -> Result<Unit> = { _, _, _, _ -> Result.success(Unit) },
    private val closeDrainedSlotFn: suspend (peerDeviceId: String, drainedGen: Long) -> Unit = { _, _ -> },
    private val nowMs: () -> Long = {
        com.destroyedteam.nemessixpaste.utils.DateUtils
            .nowEpochMilliseconds()
    },
    private val localDeviceIdProvider: () -> String = { localDeviceId },
    private val syncGroupDao: SyncGroupDao? = null,
) {
    private val mutex = Mutex()
    private val candidatesByPeer = HashMap<String, MutableMap<String, PeerCandidateEndpoint>>()
    private val liveCandidateKeys = HashSet<String>()
    private val breakers = HashMap<String, EndpointBreakerState>()
    private val primaryByPeer = HashMap<String, ActivePeerChannel>()
    private val drainingExpiryByPeer = HashMap<String, MutableMap<Long, Long>>()
    private val generationByPeer = HashMap<String, Long>()
    private val osNetworkChangeBypassUntilByPeer = HashMap<String, Long>()

    private val _activeChannels = MutableStateFlow<Map<String, ActivePeerChannel>>(emptyMap())
    val activeChannels: StateFlow<Map<String, ActivePeerChannel>> = _activeChannels.asStateFlow()

    private fun breakerKey(
        deviceId: String,
        endpoint: String,
    ): String = "$deviceId|$endpoint"

    fun isLocalChannelOwner(peerDeviceId: String): Boolean = localDeviceIdProvider() < peerDeviceId

    suspend fun loadPersistedEndpoints() {
        val dao = syncGroupDao ?: return
        runCatching { dao.clearAllQuarantines() }
            .onFailure { err -> if (err is CancellationException) throw err }
        val records =
            runCatching { dao.getAllEndpointHealth() }
                .getOrElse { err ->
                    if (err is CancellationException) throw err
                    return
                }
        mutex.withLock {
            for (record in records) {
                val tier = tierFromInt(record.localRouteHintTier)
                if (tier == LocalRouteTier.EXCLUDED) continue
                val key = breakerKey(record.deviceId, record.endpoint)
                val map = candidatesByPeer.getOrPut(record.deviceId) { LinkedHashMap() }
                val existing = map[record.endpoint]
                val supersededByLive =
                    key in liveCandidateKeys &&
                        existing != null &&
                        (
                            existing.source == EndpointDiscoverySource.MDNS ||
                                existing.source == EndpointDiscoverySource.MANUAL ||
                                existing.lastSeenAtMs >= record.lastSeenAt
                        )
                if (!supersededByLive) {
                    map[record.endpoint] =
                        PeerCandidateEndpoint(
                            deviceId = record.deviceId,
                            endpoint = record.endpoint,
                            localTier = tier,
                            source = sourceFromRecord(record.source),
                            lastSeenAtMs = record.lastSeenAt,
                        )
                }
                val state = breakers.getOrPut(key) { EndpointBreakerState(record.deviceId, record.endpoint) }
                if (state.ewmaRttMs == null && record.ewmaRttMs != null) {
                    state.ewmaRttMs = record.ewmaRttMs
                }
                if (key !in liveCandidateKeys) {
                    state.consecutiveFailures = 0
                    state.quarantineUntilMs = 0L
                }
            }
        }
    }

    suspend fun clearAllState() {
        mutex.withLock {
            candidatesByPeer.clear()
            liveCandidateKeys.clear()
            breakers.clear()
            primaryByPeer.clear()
            drainingExpiryByPeer.clear()
            generationByPeer.clear()
            osNetworkChangeBypassUntilByPeer.clear()
            _activeChannels.value = emptyMap()
        }
    }

    suspend fun upsertCandidate(candidate: PeerCandidateEndpoint) {
        if (candidate.localTier == LocalRouteTier.EXCLUDED) return
        val key = breakerKey(candidate.deviceId, candidate.endpoint)
        mutex.withLock {
            val map = candidatesByPeer.getOrPut(candidate.deviceId) { LinkedHashMap() }
            map[candidate.endpoint] = candidate
            liveCandidateKeys.add(key)
            if (candidate.source == EndpointDiscoverySource.MDNS) {
                // Fresh mDNS discovery immediately clears endpoint quarantine (RFC §3.2.2)
                breakers[key]?.let {
                    it.quarantineUntilMs = 0L
                    it.consecutiveFailures = 0
                }
            }
        }
        persistEndpointHealth(candidate.deviceId, candidate.endpoint)
    }

    suspend fun removeCandidate(
        deviceId: String,
        endpoint: String,
    ) {
        mutex.withLock {
            candidatesByPeer[deviceId]?.remove(endpoint)
            liveCandidateKeys.remove(breakerKey(deviceId, endpoint))
        }
        runCatching { syncGroupDao?.deleteEndpointHealth(deviceId, endpoint) }
            .onFailure { err -> if (err is CancellationException) throw err }
    }

    suspend fun onOsNetworkChanged() {
        val now = nowMs()
        mutex.withLock {
            breakers.values.forEach { state ->
                state.quarantineUntilMs = 0L
                state.consecutiveFailures = 0
            }
            // Exempt 15s dwell hysteresis for the next 10s so returning to LAN promotes in < 3s
            candidatesByPeer.keys.forEach { peerId ->
                osNetworkChangeBypassUntilByPeer[peerId] = now + OS_NETWORK_CHANGE_EXEMPT_WINDOW_MS
            }
            primaryByPeer.keys.forEach { peerId ->
                osNetworkChangeBypassUntilByPeer[peerId] = now + OS_NETWORK_CHANGE_EXEMPT_WINDOW_MS
            }
        }
        runCatching { syncGroupDao?.clearAllQuarantines() }
            .onFailure { err -> if (err is CancellationException) throw err }
    }

    suspend fun getBreakerState(
        deviceId: String,
        endpoint: String,
    ): EndpointBreakerState? = mutex.withLock { breakers[breakerKey(deviceId, endpoint)]?.copy() }

    suspend fun getActiveChannel(deviceId: String): ActivePeerChannel? =
        mutex.withLock {
            reapDrainingLocked(deviceId, nowMs())
            primaryByPeer[deviceId]
        }

    /**
     * Single-Winner Happy-Eyeballs connection selection (RFC §3.2.2):
     * Launches non-quarantined candidates in staggered waves (T1A/T1B at 0ms, T2 at 350ms,
     * T3 at 1200ms). The first successful probe immediately claims the round and cancels all
     * remaining in-flight probes so a late low-tier response can NEVER overwrite a fast T1 winner.
     */
    suspend fun connectBestChannel(peerDeviceId: String): ActivePeerChannel? {
        val now = nowMs()
        val eligible =
            mutex.withLock {
                candidatesByPeer[peerDeviceId]
                    ?.values
                    ?.filter { candidate ->
                        candidate.localTier != LocalRouteTier.EXCLUDED &&
                            !isQuarantinedLocked(peerDeviceId, candidate.endpoint, now)
                    }?.sortedWith(
                        compareByDescending<PeerCandidateEndpoint> { it.localTier.weight }
                            .thenBy { breakers[breakerKey(peerDeviceId, it.endpoint)]?.ewmaRttMs ?: Double.MAX_VALUE },
                    ).orEmpty()
            }
        if (eligible.isEmpty()) return null

        val winner = runSingleWinnerProbeRound(peerDeviceId, eligible) ?: return null
        val nextGen = allocateNextGeneration(peerDeviceId)
        val established = establishChannelFn(peerDeviceId, winner.first.endpoint, nextGen)
        if (established.isFailure) {
            recordEndpointFailure(peerDeviceId, winner.first.endpoint)
            return null
        }

        val promotedAt = nowMs()
        val active =
            ActivePeerChannel(
                deviceId = peerDeviceId,
                state = stateForTier(winner.first.localTier),
                tier = winner.first.localTier,
                endpoint = winner.first.endpoint,
                rttMs = winner.second.rttMs,
                channelGeneration = nextGen,
                promotedAtMs = promotedAt,
            )
        mutex.withLock {
            candidatesByPeer[peerDeviceId]?.get(winner.first.endpoint)?.let { existing ->
                candidatesByPeer[peerDeviceId]?.put(
                    winner.first.endpoint,
                    existing.copy(lastSeenAtMs = maxOf(existing.lastSeenAtMs, promotedAt)),
                )
            }
            primaryByPeer[peerDeviceId] = active
            publishChannelsLocked()
        }
        persistEndpointHealth(peerDeviceId, winner.first.endpoint)
        return active
    }

    /**
     * Background Make-Before-Break Failback check (RFC §3.2.3):
     * When currently on Tier 2 or Tier 3, probes any higher-tier non-quarantined candidate.
     * Promotes only after 2 consecutive successful probes AND 15s dwell hysteresis (bypassed
     * when triggered by an OS network-change event). Moves the old primary slot to `DRAINING`
     * for 2 seconds while immediately serving new traffic on `gen = G + 1`.
     */
    suspend fun attemptFailbackPromotion(
        peerDeviceId: String,
        scope: CoroutineScope? = null,
    ): ActivePeerChannel? {
        val now = nowMs()
        val (current, higherCandidates, bypassDwell) =
            mutex.withLock {
                reapDrainingLocked(peerDeviceId, now)
                val primary = primaryByPeer[peerDeviceId] ?: return null
                if (primary.tier == LocalRouteTier.TIER_1A) return null
                val bypass = (osNetworkChangeBypassUntilByPeer[peerDeviceId] ?: 0L) >= now
                val dwellElapsed = now - primary.promotedAtMs >= DWELL_HYSTERESIS_MS
                if (!bypass && !dwellElapsed) {
                    return null
                }
                val better =
                    candidatesByPeer[peerDeviceId]
                        ?.values
                        ?.filter { candidate ->
                            candidate.localTier.isBetterThan(primary.tier) &&
                                !isQuarantinedLocked(peerDeviceId, candidate.endpoint, now)
                        }?.sortedByDescending { it.localTier.weight }
                        .orEmpty()
                Triple(primary, better, bypass)
            }
        if (higherCandidates.isEmpty()) return null

        val best = higherCandidates.first()
        val measurement =
            withTimeoutOrNull(best.localTier.probeTimeoutMs.milliseconds) {
                probeFn(peerDeviceId, best.endpoint, best.localTier.probeTimeoutMs).getOrNull()
            }
        if (measurement == null || !measurement.authenticated) {
            recordEndpointFailure(peerDeviceId, best.endpoint)
            return null
        }

        val consecutiveSuccesses = recordEndpointSuccess(peerDeviceId, best.endpoint, measurement.rttMs)
        // Require 2 consecutive successful probes unless bypass triggered second probe back-to-back
        if (consecutiveSuccesses < REQUIRED_CONSECUTIVE_PROBES) {
            if (!bypassDwell) return null
            // On OS network-change event, perform immediate second confirmation probe to satisfy 2x rule in < 3s
            val confirm =
                withTimeoutOrNull(best.localTier.probeTimeoutMs.milliseconds) {
                    probeFn(peerDeviceId, best.endpoint, best.localTier.probeTimeoutMs).getOrNull()
                }
            if (confirm == null || !confirm.authenticated) {
                recordEndpointFailure(peerDeviceId, best.endpoint)
                return null
            }
            recordEndpointSuccess(peerDeviceId, best.endpoint, confirm.rttMs)
        }

        val newGen = allocateNextGeneration(peerDeviceId)
        val established = establishChannelFn(peerDeviceId, best.endpoint, newGen)
        if (established.isFailure) {
            recordEndpointFailure(peerDeviceId, best.endpoint)
            return null
        }
        val promoted = promoteChannelFn(peerDeviceId, best.endpoint, newGen, current.channelGeneration)
        if (promoted.isFailure) {
            recordEndpointFailure(peerDeviceId, best.endpoint)
            return null
        }

        val promoteTs = nowMs()
        val updated =
            mutex.withLock {
                val draining = drainingExpiryByPeer.getOrPut(peerDeviceId) { LinkedHashMap() }
                draining[current.channelGeneration] = promoteTs + DRAIN_TIMEOUT_MS
                val nextActive =
                    ActivePeerChannel(
                        deviceId = peerDeviceId,
                        state = stateForTier(best.localTier),
                        tier = best.localTier,
                        endpoint = best.endpoint,
                        rttMs = measurement.rttMs,
                        channelGeneration = newGen,
                        promotedAtMs = promoteTs,
                        drainingGenerations = draining.keys.toSet(),
                    )
                candidatesByPeer[peerDeviceId]?.get(best.endpoint)?.let { existing ->
                    candidatesByPeer[peerDeviceId]?.put(
                        best.endpoint,
                        existing.copy(lastSeenAtMs = maxOf(existing.lastSeenAtMs, promoteTs)),
                    )
                }
                primaryByPeer[peerDeviceId] = nextActive
                publishChannelsLocked()
                nextActive
            }
        persistEndpointHealth(peerDeviceId, best.endpoint)

        scope?.launch {
            delay(DRAIN_TIMEOUT_MS.milliseconds)
            reapAndCloseDraining(peerDeviceId)
        }
        return updated
    }

    /**
     * Immediate failover when primary channel drops or misses heartbeats:
     * quarantines the failing endpoint and reconnects to the next healthy tier (e.g. T1 -> T2).
     */
    suspend fun handlePrimaryFailure(peerDeviceId: String): ActivePeerChannel? {
        val failingEndpoint = mutex.withLock { primaryByPeer[peerDeviceId]?.endpoint }
        if (failingEndpoint != null) {
            // Two consecutive failures trigger immediate quarantine so failover moves off dead NIC
            recordEndpointFailure(peerDeviceId, failingEndpoint)
            recordEndpointFailure(peerDeviceId, failingEndpoint)
        }
        val replacement = connectBestChannel(peerDeviceId)
        if (replacement == null) {
            mutex.withLock {
                primaryByPeer.remove(peerDeviceId)
                publishChannelsLocked()
            }
        }
        return replacement
    }

    /**
     * Responder-side adoption of an owner's `CHANNEL_PROMOTE(newGen, oldGen)` frame.
     */
    suspend fun acceptOwnerPromotion(
        peerDeviceId: String,
        endpoint: String,
        localTier: LocalRouteTier,
        newGen: Long,
        rttMs: Double? = null,
    ): IncomingGenerationCheck {
        val now = nowMs()
        return mutex.withLock {
            reapDrainingLocked(peerDeviceId, now)
            val current = primaryByPeer[peerDeviceId]
            if (current != null && newGen <= current.channelGeneration) {
                return@withLock IncomingGenerationCheck(
                    accepted = false,
                    httpStatus = STALE_CHANNEL_GEN_STATUS,
                    errorCode = STALE_CHANNEL_GEN_CODE,
                )
            }
            val draining = drainingExpiryByPeer.getOrPut(peerDeviceId) { LinkedHashMap() }
            if (current != null) {
                draining[current.channelGeneration] = now + DRAIN_TIMEOUT_MS
            }
            generationByPeer[peerDeviceId] = maxOf(generationByPeer[peerDeviceId] ?: 0L, newGen)
            primaryByPeer[peerDeviceId] =
                ActivePeerChannel(
                    deviceId = peerDeviceId,
                    state = stateForTier(localTier),
                    tier = localTier,
                    endpoint = endpoint,
                    rttMs = rttMs,
                    channelGeneration = newGen,
                    promotedAtMs = now,
                    drainingGenerations = draining.keys.toSet(),
                )
            publishChannelsLocked()
            IncomingGenerationCheck(accepted = true)
        }
    }

    /**
     * Validates an incoming frame or HTTP request's `channelGeneration` against the peer's
     * active lease (RFC §3.2.3):
     * - `incomingGen == primaryGen`: accepted for both new pushes and responses.
     * - `incomingGen` in active `DRAINING` slot (`primaryGen - 1` within 2s): accepted ONLY for
     *   in-flight responses/ACKs (`isNewPush == false`), rejected with `409 L1_STALE_CHANNEL_GEN`
     *   for new pushes!
     * - Any other `incomingGen < primaryGen`: hard rejected with `409 L1_STALE_CHANNEL_GEN`.
     */
    suspend fun validateIncomingGeneration(
        peerDeviceId: String,
        incomingGen: Long,
        isNewPush: Boolean,
    ): IncomingGenerationCheck {
        val now = nowMs()
        var expired: List<Long> = emptyList()
        val check =
            mutex.withLock {
                expired = reapDrainingLocked(peerDeviceId, now)
                val primary = primaryByPeer[peerDeviceId] ?: return@withLock IncomingGenerationCheck(accepted = true)
                if (incomingGen == primary.channelGeneration) {
                    return@withLock IncomingGenerationCheck(accepted = true)
                }
                if (incomingGen > primary.channelGeneration) {
                    // Allow handshake / newer generation from owner
                    return@withLock IncomingGenerationCheck(accepted = true)
                }
                if (!isNewPush) {
                    val drainingUntil = drainingExpiryByPeer[peerDeviceId]?.get(incomingGen)
                    if (drainingUntil != null && now <= drainingUntil) {
                        return@withLock IncomingGenerationCheck(accepted = true)
                    }
                }
                IncomingGenerationCheck(
                    accepted = false,
                    httpStatus = STALE_CHANNEL_GEN_STATUS,
                    errorCode = STALE_CHANNEL_GEN_CODE,
                )
            }
        expired.forEach { gen ->
            closeDrainedSlotFn(peerDeviceId, gen)
        }
        return check
    }

    suspend fun reapAndCloseDraining(peerDeviceId: String) {
        val expired =
            mutex.withLock {
                reapDrainingLocked(peerDeviceId, nowMs())
            }
        expired.forEach { gen ->
            closeDrainedSlotFn(peerDeviceId, gen)
        }
    }

    private suspend fun runSingleWinnerProbeRound(
        peerDeviceId: String,
        orderedCandidates: List<PeerCandidateEndpoint>,
    ): Pair<PeerCandidateEndpoint, ChannelProbeMeasurement>? =
        coroutineScope {
            val winnerDeferred = CompletableDeferred<Pair<PeerCandidateEndpoint, ChannelProbeMeasurement>?>()
            val jobs = mutableListOf<Job>()

            for (candidate in orderedCandidates) {
                val job =
                    launch {
                        if (candidate.localTier.staggerDelayMs > 0L) {
                            delay(candidate.localTier.staggerDelayMs.milliseconds)
                        }
                        if (winnerDeferred.isCompleted) return@launch
                        val probeResult =
                            withTimeoutOrNull(candidate.localTier.probeTimeoutMs.milliseconds) {
                                probeFn(peerDeviceId, candidate.endpoint, candidate.localTier.probeTimeoutMs)
                            }
                        val measurement = probeResult?.getOrNull()
                        if (measurement != null && measurement.authenticated) {
                            recordEndpointSuccess(peerDeviceId, candidate.endpoint, measurement.rttMs)
                            if (winnerDeferred.complete(candidate to measurement)) {
                                // Cancel all remaining losing probes immediately
                                jobs.forEach { other ->
                                    if (other !== coroutineContext[Job]) other.cancel()
                                }
                            }
                        } else {
                            recordEndpointFailure(peerDeviceId, candidate.endpoint)
                        }
                    }
                jobs.add(job)
            }

            // Wait for either the first winner OR all probes to finish
            val allDoneWatcher =
                launch {
                    jobs.forEach { job ->
                        try {
                            job.join()
                        } catch (_: CancellationException) {
                            // Expected when winner cancelled remaining jobs
                        }
                    }
                    if (!winnerDeferred.isCompleted) {
                        winnerDeferred.complete(null)
                    }
                }

            val result = winnerDeferred.await()
            jobs.forEach { it.cancel() }
            allDoneWatcher.cancel()
            result
        }

    private suspend fun allocateNextGeneration(peerDeviceId: String): Long =
        mutex.withLock {
            val next = (generationByPeer[peerDeviceId] ?: 0L) + 1L
            generationByPeer[peerDeviceId] = next
            next
        }

    private suspend fun recordEndpointSuccess(
        deviceId: String,
        endpoint: String,
        rttMs: Double,
    ): Int {
        val now = nowMs()
        val successes =
            mutex.withLock {
                val state =
                    breakers.getOrPut(breakerKey(deviceId, endpoint)) {
                        EndpointBreakerState(deviceId, endpoint)
                    }
                state.consecutiveFailures = 0
                state.quarantineUntilMs = 0L
                state.consecutiveProbeSuccesses += 1
                state.ewmaRttMs =
                    state.ewmaRttMs?.let { prev -> prev * 0.7 + rttMs * 0.3 } ?: rttMs
                candidatesByPeer[deviceId]?.get(endpoint)?.let { existing ->
                    candidatesByPeer[deviceId]?.put(
                        endpoint,
                        existing.copy(lastSeenAtMs = maxOf(existing.lastSeenAtMs, now)),
                    )
                }
                state.consecutiveProbeSuccesses
            }
        persistEndpointHealth(deviceId, endpoint)
        return successes
    }

    private suspend fun recordEndpointFailure(
        deviceId: String,
        endpoint: String,
    ) {
        val now = nowMs()
        mutex.withLock {
            val state =
                breakers.getOrPut(breakerKey(deviceId, endpoint)) {
                    EndpointBreakerState(deviceId, endpoint)
                }
            state.consecutiveFailures += 1
            state.consecutiveProbeSuccesses = 0
            if (state.consecutiveFailures >= QUARANTINE_FAILURE_THRESHOLD) {
                val backoffMs = backoffDurationMs(state.consecutiveFailures)
                state.quarantineUntilMs = now + backoffMs
            }
        }
        persistEndpointHealth(deviceId, endpoint)
    }

    private suspend fun persistEndpointHealth(
        deviceId: String,
        endpoint: String,
    ) {
        val dao = syncGroupDao ?: return
        val record =
            mutex.withLock {
                val candidate = candidatesByPeer[deviceId]?.get(endpoint) ?: return@withLock null
                if (candidate.localTier == LocalRouteTier.EXCLUDED) return@withLock null
                val breaker = breakers[breakerKey(deviceId, endpoint)]
                PeerEndpointHealthRecord(
                    deviceId = deviceId,
                    endpoint = endpoint,
                    localRouteHintTier = candidate.localTier.weight,
                    source = sourceToRecord(candidate.source),
                    ewmaRttMs = breaker?.ewmaRttMs,
                    consecutiveFailures = breaker?.consecutiveFailures ?: 0,
                    quarantineUntil = breaker?.quarantineUntilMs ?: 0L,
                    lastSeenAt = candidate.lastSeenAtMs,
                )
            } ?: return
        runCatching { dao.upsertEndpointHealth(record) }
            .onFailure { err -> if (err is CancellationException) throw err }
    }

    private fun tierFromInt(hint: Int): LocalRouteTier =
        when (hint) {
            LocalRouteTier.TIER_1A.weight -> LocalRouteTier.TIER_1A
            LocalRouteTier.TIER_1B.weight, 1 -> LocalRouteTier.TIER_1B
            LocalRouteTier.TIER_2.weight, 2 -> LocalRouteTier.TIER_2
            LocalRouteTier.TIER_3.weight, 3 -> LocalRouteTier.TIER_3
            else -> LocalRouteTier.EXCLUDED
        }

    private fun sourceFromRecord(raw: String): EndpointDiscoverySource =
        when (raw.uppercase()) {
            PeerEndpointHealthRecord.SOURCE_MDNS -> EndpointDiscoverySource.MDNS
            PeerEndpointHealthRecord.SOURCE_MANUAL -> EndpointDiscoverySource.MANUAL
            PeerEndpointHealthRecord.SOURCE_COORD -> EndpointDiscoverySource.COORD
            else -> EndpointDiscoverySource.GOSSIP
        }

    private fun sourceToRecord(source: EndpointDiscoverySource): String =
        when (source) {
            EndpointDiscoverySource.MDNS -> PeerEndpointHealthRecord.SOURCE_MDNS
            EndpointDiscoverySource.GOSSIP -> PeerEndpointHealthRecord.SOURCE_GOSSIP
            EndpointDiscoverySource.MANUAL -> PeerEndpointHealthRecord.SOURCE_MANUAL
            EndpointDiscoverySource.COORD -> PeerEndpointHealthRecord.SOURCE_COORD
        }

    private fun isQuarantinedLocked(
        deviceId: String,
        endpoint: String,
        now: Long,
    ): Boolean {
        val state = breakers[breakerKey(deviceId, endpoint)] ?: return false
        return state.quarantineUntilMs > now
    }

    private fun reapDrainingLocked(
        peerDeviceId: String,
        now: Long,
    ): List<Long> {
        val draining = drainingExpiryByPeer[peerDeviceId] ?: return emptyList()
        val expired = draining.entries.filter { now > it.value }.map { it.key }
        if (expired.isNotEmpty()) {
            expired.forEach { draining.remove(it) }
            primaryByPeer[peerDeviceId]?.let { current ->
                primaryByPeer[peerDeviceId] = current.copy(drainingGenerations = draining.keys.toSet())
                publishChannelsLocked()
            }
        }
        return expired
    }

    private fun publishChannelsLocked() {
        _activeChannels.value = primaryByPeer.toMap()
    }

    private fun stateForTier(tier: LocalRouteTier): PeerChannelState =
        when (tier) {
            LocalRouteTier.TIER_1A, LocalRouteTier.TIER_1B -> PeerChannelState.ACTIVE_T1
            LocalRouteTier.TIER_2 -> PeerChannelState.ACTIVE_T2
            LocalRouteTier.TIER_3 -> PeerChannelState.ACTIVE_T3
            LocalRouteTier.EXCLUDED -> PeerChannelState.DISCONNECTED
        }

    companion object {
        const val DRAIN_TIMEOUT_MS = 2_000L
        const val DWELL_HYSTERESIS_MS = 15_000L
        const val OS_NETWORK_CHANGE_EXEMPT_WINDOW_MS = 10_000L
        const val REQUIRED_CONSECUTIVE_PROBES = 2
        const val QUARANTINE_FAILURE_THRESHOLD = 2
        const val STALE_CHANNEL_GEN_STATUS = 409
        const val STALE_CHANNEL_GEN_CODE = "L1_STALE_CHANNEL_GEN"

        /** Exponential per-endpoint circuit breaker backoff: 10s -> 30s -> 120s -> 300s */
        fun backoffDurationMs(consecutiveFailures: Int): Long =
            when {
                consecutiveFailures < QUARANTINE_FAILURE_THRESHOLD -> 0L
                consecutiveFailures == 2 -> 10_000L
                consecutiveFailures == 3 -> 30_000L
                consecutiveFailures == 4 -> 120_000L
                else -> 300_000L
            }
    }
}

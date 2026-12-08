package com.destroyedteam.nemessixpaste.syncv4.routing

import com.destroyedteam.nemessixpaste.syncv4.contracts.ChannelProbeMeasurement
import com.destroyedteam.nemessixpaste.syncv4.contracts.EndpointDiscoverySource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class PeerChannelArbiterVirtualTimeTest {

    @Test
    fun `single winner happy eyeballs picks T1A immediately and cancels slow T2 and blackhole`() =
        runTest {
            val probeStarted = mutableListOf<String>()
            val arbiter =
                PeerChannelArbiterService(
                    localDeviceId = "npd_aaaa",
                    probeFn = { peerId, endpoint, _ ->
                        probeStarted += endpoint
                        when (endpoint) {
                            "10.200.0.1:13129" -> {
                                delay(2.milliseconds)
                                Result.success(ChannelProbeMeasurement(peerId, endpoint, 1.4, "tag", true))
                            }
                            "100.88.12.4:13129" -> {
                                delay(80.milliseconds)
                                Result.success(ChannelProbeMeasurement(peerId, endpoint, 42.0, "tag", true))
                            }
                            else -> {
                                delay(10_000.milliseconds)
                                Result.failure(RuntimeException("blackhole"))
                            }
                        }
                    },
                    nowMs = { currentTime },
                )

            arbiter.upsertCandidate(
                PeerCandidateEndpoint(
                    "npd_bbbb",
                    "10.200.0.1:13129",
                    LocalRouteTier.TIER_1A,
                    EndpointDiscoverySource.MDNS,
                    0L,
                ),
            )
            arbiter.upsertCandidate(
                PeerCandidateEndpoint(
                    "npd_bbbb",
                    "192.168.99.200:13129",
                    LocalRouteTier.TIER_1B,
                    EndpointDiscoverySource.GOSSIP,
                    0L,
                ),
            )
            arbiter.upsertCandidate(
                PeerCandidateEndpoint(
                    "npd_bbbb",
                    "100.88.12.4:13129",
                    LocalRouteTier.TIER_2,
                    EndpointDiscoverySource.GOSSIP,
                    0L,
                ),
            )

            val active = arbiter.connectBestChannel("npd_bbbb")
            assertNotNull(active)
            assertEquals(LocalRouteTier.TIER_1A, active.tier)
            assertEquals("10.200.0.1:13129", active.endpoint)
            assertEquals(1L, active.channelGeneration)
            // Must finish in < 50ms virtual time, NEVER hitting T2 stagger (350ms) or blackhole (10s)
            assertTrue(currentTime < 50L, "Expected fast T1A win, took ${currentTime}ms")
            assertFalse("100.88.12.4:13129" in probeStarted, "T2 probe must not even launch after instant T1A win")
        }

    @Test
    fun `failover to T2 when T1A blackholes and fast make-before-break failback on OS network change`() =
        runTest {
            var lanReachable = false
            val drainedSlots = mutableListOf<Long>()
            val arbiter =
                PeerChannelArbiterService(
                    localDeviceId = "npd_aaaa",
                    probeFn = { peerId, endpoint, _ ->
                        when {
                            endpoint == "10.200.0.1:13129" && lanReachable -> {
                                delay(2.milliseconds)
                                Result.success(ChannelProbeMeasurement(peerId, endpoint, 1.5, "tag", true))
                            }
                            endpoint == "10.200.0.1:13129" && !lanReachable -> {
                                delay(2_000.milliseconds) // exceeds 600ms T1A probe timeout
                                Result.failure(RuntimeException("timeout"))
                            }
                            else -> {
                                delay(20.milliseconds)
                                Result.success(ChannelProbeMeasurement(peerId, endpoint, 18.0, "tag", true))
                            }
                        }
                    },
                    closeDrainedSlotFn = { _, gen -> drainedSlots += gen },
                    nowMs = { currentTime },
                )

            arbiter.upsertCandidate(
                PeerCandidateEndpoint(
                    "npd_bbbb",
                    "10.200.0.1:13129",
                    LocalRouteTier.TIER_1A,
                    EndpointDiscoverySource.MDNS,
                    0L,
                ),
            )
            arbiter.upsertCandidate(
                PeerCandidateEndpoint(
                    "npd_bbbb",
                    "100.88.12.4:13129",
                    LocalRouteTier.TIER_2,
                    EndpointDiscoverySource.GOSSIP,
                    0L,
                ),
            )

            // T1A is down -> falls over to T2 at ~370ms (350ms stagger + 20ms RTT), never 50s!
            val t2 = arbiter.connectBestChannel("npd_bbbb")
            assertNotNull(t2)
            assertEquals(LocalRouteTier.TIER_2, t2.tier)
            assertEquals(1L, t2.channelGeneration)
            assertTrue(currentTime < 1_000L, "Expected <1s failover to T2, got ${currentTime}ms")

            // LAN returns! Without OS network change, 15s dwell hysteresis blocks immediate promotion.
            lanReachable = true
            advanceTimeBy(1_000L)
            assertEquals(null, arbiter.attemptFailbackPromotion("npd_bbbb"))

            // OS reports network change (e.g. returned home to Wi-Fi/bridge) -> exempts 15s dwell & promotes in < 3s!
            val beforeChange = currentTime
            arbiter.onOsNetworkChanged()
            val promoted = arbiter.attemptFailbackPromotion("npd_bbbb", scope = this)
            assertNotNull(promoted)
            assertEquals(LocalRouteTier.TIER_1A, promoted.tier)
            assertEquals(2L, promoted.channelGeneration)
            assertTrue(currentTime - beforeChange < 3_000L, "Expected <3s LAN failback after OS event")

            // During 2s DRAINING window: old gen=1 allows in-flight response (isNewPush=false)
            // but MUST hard-reject new pushes with 409 L1_STALE_CHANNEL_GEN!
            val respOnOld = arbiter.validateIncomingGeneration("npd_bbbb", incomingGen = 1L, isNewPush = false)
            assertTrue(respOnOld.accepted)
            val pushOnOld = arbiter.validateIncomingGeneration("npd_bbbb", incomingGen = 1L, isNewPush = true)
            assertFalse(pushOnOld.accepted)
            assertEquals(409, pushOnOld.httpStatus)
            assertEquals("L1_STALE_CHANNEL_GEN", pushOnOld.errorCode)

            // After 2s drain timeout, old slot is reaped and even responses on gen=1 are rejected with 409!
            advanceTimeBy(2_100L)
            val respAfterDrain = arbiter.validateIncomingGeneration("npd_bbbb", incomingGen = 1L, isNewPush = false)
            assertFalse(respAfterDrain.accepted)
            assertEquals(409, respAfterDrain.httpStatus)
            assertEquals(listOf(1L), drainedSlots)
        }

    @Test
    fun `exponential circuit breaker backoff matches 10s 30s 120s 300s`() {
        assertEquals(0L, PeerChannelArbiterService.backoffDurationMs(1))
        assertEquals(10_000L, PeerChannelArbiterService.backoffDurationMs(2))
        assertEquals(30_000L, PeerChannelArbiterService.backoffDurationMs(3))
        assertEquals(120_000L, PeerChannelArbiterService.backoffDurationMs(4))
        assertEquals(300_000L, PeerChannelArbiterService.backoffDurationMs(5))
        assertEquals(300_000L, PeerChannelArbiterService.backoffDurationMs(10))
    }
}

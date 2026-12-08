package com.destroyedteam.nemessixpaste.core.nativecore

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NemessixCoreSyncM1ASmokeTest {

    @Test
    fun `exercises sync-core identity, machineHint, signed npp4 invite, routing, and watermark over JNA`() {
        assertTrue(NemessixCoreBridge.isAvailable, "nemessix_core native library must be available on test classpath")

        // 1. Self-certifying Ed25519 + X25519 identity
        val id = NemessixCoreBridge.syncGenerateIdentity().getOrThrow()
        assertTrue(id.deviceId.startsWith("npd_"))
        assertEquals(30, id.deviceId.length)
        assertEquals(id.deviceId, NemessixCoreBridge.syncDeriveDeviceId(id.signPublicKeyB64).getOrThrow())

        // 2. Deterministic privacy-preserving machineHint
        val hintKeyB64 = Base64.getEncoder().encodeToString(ByteArray(32) { 0x42 })
        val uuidB64 = Base64.getEncoder().encodeToString("550E8400-E29B-41D4-A716-446655440000".toByteArray())
        val hint1 = NemessixCoreBridge.syncComputeMachineHint(hintKeyB64, uuidB64).getOrThrow()
        val hint2 = NemessixCoreBridge.syncComputeMachineHint(hintKeyB64, uuidB64).getOrThrow()
        assertEquals(16, hint1.length)
        assertEquals(hint1, hint2)

        // 3. Signed npp4://v4/... invite round-trip, tamper rejection, expiry rejection, and redaction
        val sessionIdB64 = Base64.getEncoder().encodeToString(ByteArray(16) { 0x11 })
        val tokenB64 = Base64.getEncoder().encodeToString(ByteArray(16) { 0x77 })
        val uri =
            NemessixCoreBridge
                .syncEncodeInvite(
                    SyncEncodeInviteRequest(
                        sessionIdB64 = sessionIdB64,
                        groupId = "npg_m1asmoketestgroup000000000",
                        inviterDeviceId = id.deviceId,
                        inviterSignPubB64 = id.signPublicKeyB64,
                        inviterSignSecretB64 = id.signSecretKeyB64,
                        inviterName = "MacBook Pro",
                        endpoints = listOf("10.200.0.1:13129", "192.168.1.8:13129"),
                        joinMode = "ONE_TIME_TOKEN_CONFIRM",
                        expiresAtMs = 2_000_000_000L,
                        ephemeralJoinTokenB64 = tokenB64,
                    ),
                ).getOrThrow()
        assertTrue(uri.startsWith("npp4://v4/"))

        val decoded = NemessixCoreBridge.syncDecodeVerifyInvite(uri, nowMs = 1_500_000_000L).getOrThrow()
        assertEquals(4, decoded.version)
        assertEquals(id.deviceId, decoded.inviterDeviceId)
        assertEquals("MacBook Pro", decoded.inviterName)
        assertTrue(decoded.hasEphemeralToken)

        // Expired invite must fail closed
        assertTrue(NemessixCoreBridge.syncDecodeVerifyInvite(uri, nowMs = 2_000_000_001L).isFailure)

        // Tampered 1-character invite must fail pre-dial signature verification
        val tamperedChar = if (uri.last() == 'A') 'B' else 'A'
        val tamperedUri = uri.dropLast(1) + tamperedChar
        assertTrue(NemessixCoreBridge.syncDecodeVerifyInvite(tamperedUri, nowMs = 1_500_000_000L).isFailure)

        // Log redaction (Rubric V7)
        val redacted = NemessixCoreBridge.syncRedactInviteUris("Connect via $uri now").getOrThrow()
        assertEquals("Connect via npp4://v4/<REDACTED> now", redacted)
        assertFalse(redacted.contains(uri.removePrefix("npp4://v4/")))

        // 4. Local route classification: allow bridge .1 host IP (Tier1A=110), exclude 198.18.0.0/15 Fake-IP (Excluded=0)
        val bridgeCandidate =
            """
            {
              "device_id": "${id.deviceId}",
              "endpoint": "10.200.0.1:13129",
              "ip": "10.200.0.1",
              "prefix_len": 24,
              "interface_name": "bridge100",
              "interface_kind": "VmOrThunderboltBridge",
              "is_on_link": true,
              "enable_wan_relay": false
            }
            """.trimIndent()
        val bridgeRoute = NemessixCoreBridge.syncClassifyLocalRoute(bridgeCandidate).getOrThrow()
        assertEquals("Tier1A", bridgeRoute.tier)
        assertEquals(110, bridgeRoute.priorityWeight)
        assertEquals(300L, bridgeRoute.connectTimeoutMs)
        assertFalse(bridgeRoute.excluded)

        val fakeIpCandidate =
            """
            {
              "device_id": "${id.deviceId}",
              "endpoint": "198.18.0.55:13129",
              "ip": "198.18.0.55",
              "prefix_len": 15,
              "interface_name": "utun4",
              "interface_kind": "Tunnel",
              "is_on_link": false,
              "enable_wan_relay": false
            }
            """.trimIndent()
        val fakeIpRoute = NemessixCoreBridge.syncClassifyLocalRoute(fakeIpCandidate).getOrThrow()
        assertEquals("Excluded", fakeIpRoute.tier)
        assertEquals(0, fakeIpRoute.priorityWeight)
        assertTrue(fakeIpRoute.excluded)

        // 5. 256-bit sliding OriginWatermark over JNA
        val wm1 =
            NemessixCoreBridge
                .syncAdvanceWatermark(
                    SyncAdvanceWatermarkRequest(
                        groupId = "npg_group_a",
                        originDeviceId = id.deviceId,
                        originSeq = 300,
                    ),
                ).getOrThrow()
        assertEquals("Accepted", wm1.verdict)
        assertEquals(300L, wm1.highSeq)

        // Duplicate within window
        val wmDup =
            NemessixCoreBridge
                .syncAdvanceWatermark(
                    SyncAdvanceWatermarkRequest(
                        groupId = "npg_group_a",
                        originDeviceId = id.deviceId,
                        highSeq = wm1.highSeq,
                        seenBitmapB64 = wm1.seenBitmapB64,
                        originSeq = 300,
                    ),
                ).getOrThrow()
        assertEquals("Duplicate", wmDup.verdict)

        // Sequence strictly older than 256-bit window (300 - 44 = 256) -> permanently ExpiredReplay
        val wmExpired =
            NemessixCoreBridge
                .syncAdvanceWatermark(
                    SyncAdvanceWatermarkRequest(
                        groupId = "npg_group_a",
                        originDeviceId = id.deviceId,
                        highSeq = wm1.highSeq,
                        seenBitmapB64 = wm1.seenBitmapB64,
                        originSeq = 44,
                    ),
                ).getOrThrow()
        assertEquals("ExpiredReplay", wmExpired.verdict)

        // 6. Panic-safety guard on malformed JSON inputs (must return error envelope, never crash JVM)
        val badRoster = NemessixCoreBridge.syncCompileRosterRawJson("{not valid json").getOrThrow()
        assertTrue(badRoster.contains("\"ok\":false"))
        assertTrue(NemessixCoreBridge.syncDeriveDeviceId("not-valid-base64!!!").isFailure)
    }

    private fun hexToBytes(hex: String): ByteArray {
        check(hex.length % 2 == 0) { "Hex string length must be even" }
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    @Test
    fun `cross-verifies deterministic sync-v4-vectors json through JVM JNA bridge`() {
        val candidates =
            listOf(
                File("../crates/nemessix-core/test-vectors/sync-v4-vectors.json"),
                File("crates/nemessix-core/test-vectors/sync-v4-vectors.json"),
            )
        val vectorFile =
            candidates.firstOrNull { it.isFile }
                ?: error("sync-v4-vectors.json must exist at crates/nemessix-core/test-vectors/sync-v4-vectors.json")
        val root = Json.parseToJsonElement(vectorFile.readText()).jsonObject

        // Verify identity & machineHint vectors bit-for-bit across JVM JNA
        val identityVec = root["identity_and_machine_hint"]!!.jsonObject
        val alice = identityVec["alice"]!!.jsonObject
        val aliceSignPubB64 =
            Base64.getEncoder().encodeToString(hexToBytes(alice["expectedSignPublicKeyHex"]!!.jsonPrimitive.content))
        val expectedAliceId = alice["expectedDeviceId"]!!.jsonPrimitive.content
        assertEquals(expectedAliceId, NemessixCoreBridge.syncDeriveDeviceId(aliceSignPubB64).getOrThrow())

        val hintVec = identityVec["machineHint"]!!.jsonObject
        val groupHintKeyB64 =
            Base64.getEncoder().encodeToString(hexToBytes(hintVec["groupHintKeyHex"]!!.jsonPrimitive.content))
        val osUuidB64 =
            Base64.getEncoder().encodeToString(hintVec["osHardwareUuidUtf8"]!!.jsonPrimitive.content.toByteArray())
        val computedHint =
            NemessixCoreBridge
                .syncComputeMachineHint(
                    groupHintKeyB64 = groupHintKeyB64,
                    osHardwareUuidB64 = osUuidB64,
                ).getOrThrow()
        assertEquals(hintVec["expectedMachineHintHex"]!!.jsonPrimitive.content, computedHint)

        // Verify signed npp4://v4/... invite URI vector across JVM JNA
        val inviteVec = root["signed_invite_uri"]!!.jsonObject
        val inviteInputs = inviteVec["inputs"]!!.jsonObject
        val inviteExpected = inviteVec["expected"]!!.jsonObject
        val uri = inviteExpected["uri"]!!.jsonPrimitive.content
        val nowMs = inviteInputs["verifyNowMs"]!!.jsonPrimitive.content.toLong()
        val decoded = NemessixCoreBridge.syncDecodeVerifyInvite(uri, nowMs).getOrThrow()
        assertEquals(inviteInputs["groupId"]!!.jsonPrimitive.content, decoded.groupId)
        assertEquals(inviteInputs["inviterDeviceId"]!!.jsonPrimitive.content, decoded.inviterDeviceId)
        assertEquals(
            inviteExpected["redactedUri"]!!.jsonPrimitive.content,
            NemessixCoreBridge.syncRedactInviteUris(uri).getOrThrow(),
        )

        // Verify positive roster_dag_canonical compilation bit-for-bit across JVM JNA (M1A-CG-14)
        val rosterVec = root["roster_dag_canonical"]!!.jsonObject
        val rosterEvents = rosterVec["events"]!!.jsonArray
        val rosterExpected = rosterVec["expected"]!!.jsonObject
        val compileReq = """{"events":$rosterEvents}"""
        val compileRespRaw = NemessixCoreBridge.syncCompileRosterRawJson(compileReq).getOrThrow()
        val compileEnvelope = Json.parseToJsonElement(compileRespRaw).jsonObject
        assertTrue(
            compileEnvelope["ok"]!!.jsonPrimitive.boolean,
            "roster_dag_canonical compilation must succeed: $compileRespRaw",
        )
        val compiled = compileEnvelope["data"]!!.jsonObject
        assertEquals("CONVERGED", compiled["compileStatus"]!!.jsonPrimitive.content)
        assertEquals(
            rosterExpected["compiledStateHash"]!!.jsonPrimitive.content,
            compiled["compiledStateHash"]!!.jsonPrimitive.content,
        )
        assertEquals(
            rosterExpected["activeKeyEpoch"]!!.jsonPrimitive.long,
            compiled["activeKeyEpoch"]!!.jsonPrimitive.long,
        )
        assertEquals(
            rosterExpected["activeKeyEventId"]!!.jsonPrimitive.content,
            compiled["activeKeyEventId"]!!.jsonPrimitive.content,
        )
        assertEquals(
            rosterExpected["headHashes"]!!.jsonArray.map { it.jsonPrimitive.content },
            compiled["headHashes"]!!.jsonArray.map { it.jsonPrimitive.content },
        )
        assertEquals(
            rosterExpected["activeMemberIds"]!!.jsonArray.map { it.jsonPrimitive.content },
            compiled["members"]!!.jsonArray.map { it.jsonObject["deviceId"]!!.jsonPrimitive.content },
        )
        assertEquals(
            rosterExpected["revokedDeviceIds"]!!.jsonArray.map { it.jsonPrimitive.content },
            compiled["revoked"]!!.jsonArray.map { it.jsonObject["deviceId"]!!.jsonPrimitive.content },
        )
    }
}

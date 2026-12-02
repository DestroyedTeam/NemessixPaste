package com.destroyedteam.nemessixpaste.pairing.v3

import com.destroyedteam.nemessixpaste.dto.pairing.v3.PairingIntentV3
import com.destroyedteam.nemessixpaste.dto.pairing.v3.PairingOfferV3
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Frozen protocol vectors for the REAL v3 messages: canonical intent/offer
 * encodings, PIN context and PIN, the full transcript, its hash, the HKDF key
 * schedule, and every confirmation MAC — computed over one fixed fixture chain.
 *
 * These bytes are the interoperability contract between desktop and mobile and
 * across releases: any codec, domain-string, field-id, HKDF-label, or
 * MAC-context change fails here. Running in commonTest, they are verified
 * byte-identical on JVM, JS, and native.
 */
class PairingV3GoldenVectorTest {

    private val intent =
        PairingIntentV3(
            protocolVersion = PairingV3.PROTOCOL_VERSION,
            requestId = ByteArray(PairingV3.REQUEST_ID_SIZE) { 0x01 },
            initiatorAppInstanceId = "initiator-app",
            targetAppInstanceId = "acceptor-app",
            initiatorDisplayName = "My Phone",
            initiatorSignPublicKey = ByteArray(32) { 0x11 },
            initiatorCryptPublicKey = ByteArray(32) { 0x22 },
            initiatorNonce = ByteArray(PairingV3.NONCE_SIZE) { 0x33 },
            supportedCiphersuites = listOf(PairingV3.CIPHERSUITE_SPAKE2_P256),
            signature = ByteArray(64) { 0x44 },
        )

    private suspend fun offer(): PairingOfferV3 =
        PairingOfferV3(
            protocolVersion = PairingV3.PROTOCOL_VERSION,
            selectedCiphersuite = PairingV3.CIPHERSUITE_SPAKE2_P256,
            sessionId = ByteArray(PairingV3.SESSION_ID_SIZE) { 0x55 },
            requestHash = PairingTranscriptCodec.intentHash(intent),
            tokenGeneration = 1L,
            pinExpiresAt = 1_700_000_000_000L,
            initiatorAppInstanceId = "initiator-app",
            acceptorAppInstanceId = "acceptor-app",
            acceptorSignPublicKey = ByteArray(32) { 0x66 },
            acceptorCryptPublicKey = ByteArray(32) { 0x77 },
            acceptorNonce = ByteArray(PairingV3.NONCE_SIZE) { 0x88.toByte() },
            acceptorPakeShare = ByteArray(32) { 0x99.toByte() },
            signature = ByteArray(64) { 0xAA.toByte() },
        )

    private suspend fun transcript(): PairingTranscript {
        val offer = offer()
        return PairingTranscript(
            protocolVersion = PairingV3.PROTOCOL_VERSION,
            selectedCiphersuite = PairingV3.CIPHERSUITE_SPAKE2_P256,
            sessionId = offer.sessionId,
            tokenGeneration = 1L,
            initiatorAppInstanceId = "initiator-app",
            acceptorAppInstanceId = "acceptor-app",
            initiatorNonce = intent.initiatorNonce,
            acceptorNonce = offer.acceptorNonce,
            initiatorSignPublicKey = intent.initiatorSignPublicKey,
            initiatorCryptPublicKey = intent.initiatorCryptPublicKey,
            acceptorSignPublicKey = offer.acceptorSignPublicKey,
            acceptorCryptPublicKey = offer.acceptorCryptPublicKey,
            initiatorPakeShare = ByteArray(32) { 0xCC.toByte() },
            acceptorPakeShare = offer.acceptorPakeShare,
            intentHash = PairingTranscriptCodec.intentHash(intent),
            offerHash = PairingTranscriptCodec.offerHash(offer),
            negotiatedCapabilities = listOf("cap-a"),
        )
    }

    @Test
    fun testIntentSignaturePayloadVector() {
        assertEquals(
            "0000001f4e656d657373697850617374652d50616972696e672d76332d496e74656e74" +
                "000000000400000003010000001001010101010101010101010101010101" +
                "020000000d696e69746961746f722d617070030000000c6163636570746f722d617070" +
                "04000000084d792050686f6e65" +
                "05000000201111111111111111111111111111111111111111111111111111111111111111" +
                "060000002022222222222222222222222222222222222222222222222222222222222222" +
                "220700000010333333333333333333333333333333330800000032000000010000002a" +
                "5350414b45322d503235362d5348413235362d484b44462d5348413235362d484d41432d534841323536",
            PairingTranscriptCodec.encodeIntentSignaturePayload(intent).toHexString(),
        )
    }

    @Test
    fun testIntentHashVector() =
        runTest {
            assertEquals(
                "f180064d7dc4422d6aeb27218444e3fac9ea5f80d247039961bd1c99e9ca47e1",
                PairingTranscriptCodec.intentHash(intent).toHexString(),
            )
        }

    @Test
    fun testOfferSignaturePayloadVector() =
        runTest {
            assertEquals(
                "0000001e4e656d657373697850617374652d50616972696e672d76332d4f66666572" +
                    "000000000400000003010000002a" +
                    "5350414b45322d503235362d5348413235362d484b44462d5348413235362d484d41432d534841323536" +
                    "0200000010555555555555555555555555555555550300000020" +
                    "f180064d7dc4422d6aeb27218444e3fac9ea5f80d247039961bd1c99e9ca47e1" +
                    "0400000008000000000000000105000000080000018bcfe56800" +
                    "060000000d696e69746961746f722d617070070000000c6163636570746f722d617070" +
                    "08000000206666666666666666666666666666666666666666666666666666666666666666" +
                    "0900000020777777777777777777777777777777777777777777777777777777777777" +
                    "77770a0000001088888888888888888888888888888888" +
                    "0b000000209999999999999999999999999999999999999999999999999999999999999999",
                PairingTranscriptCodec.encodeOfferSignaturePayload(offer()).toHexString(),
            )
        }

    @Test
    fun testOfferHashVector() =
        runTest {
            assertEquals(
                "f6168fb23526008947e55b00a82bc1c1b4b0900212ca7ee355c707e92092ef85",
                PairingTranscriptCodec.offerHash(offer()).toHexString(),
            )
        }

    @Test
    fun testPinContextAndPinVector() =
        runTest {
            val pinContext =
                PairingTranscriptCodec.encodePinContext(
                    sessionId = ByteArray(PairingV3.SESSION_ID_SIZE) { 0x55 },
                    tokenGeneration = 1L,
                    acceptorAppInstanceId = "acceptor-app",
                    initiatorAppInstanceId = "initiator-app",
                    acceptorSignPublicKey = ByteArray(32) { 0x66 },
                    acceptorCryptPublicKey = ByteArray(32) { 0x77 },
                    initiatorSignPublicKey = ByteArray(32) { 0x11 },
                    initiatorCryptPublicKey = ByteArray(32) { 0x22 },
                )
            assertEquals(
                "0000001c4e656d657373697850617374652d50616972696e672d76332d50494e" +
                    "0000000004000000030100000010555555555555555555555555555555550200000008" +
                    "0000000000000001030000000c6163636570746f722d617070040000000d696e69746961746f722d617070" +
                    "05000000206666666666666666666666666666666666666666666666666666666666666666" +
                    "060000002077777777777777777777777777777777777777777777777777777777777777770700000020" +
                    "111111111111111111111111111111111111111111111111111111111111111108000000202222222222222222222222222222222222222222222222222222222222222222",
                pinContext.toHexString(),
            )

            val pin = PairingPinGenerator.derivePin(ByteArray(PairingV3.PIN_SECRET_SIZE) { 0xBB.toByte() }, pinContext)
            assertEquals("813750", pin.concatToString())
        }

    @Test
    fun testTranscriptHashVector() =
        runTest {
            assertEquals(
                "2002efea153a40178dc82b0495b78177df53b3ca1507dc7cf257482c8bb71e51",
                PairingTranscriptCodec.transcriptHash(transcript()).toHexString(),
            )
        }

    @Test
    fun testKeyScheduleAndMacVectors() =
        runTest {
            val transcriptHash = PairingTranscriptCodec.transcriptHash(transcript())
            val keys = PairingKeySchedule.deriveSessionKeys(transcriptHash, ByteArray(32) { 0xDD.toByte() })

            assertEquals(
                "34bfbbbee5384c88cfb5dd48fe24cd3959512e91155a4c1f5db1d88eab4534ca",
                keys.confirmInitiator.toHexString(),
            )
            assertEquals(
                "4a4fd54b1212ab062416203a74601322782802bd901a62d49cad3154686c2fbd",
                keys.confirmAcceptor.toHexString(),
            )
            assertEquals(
                "c3cda4dd83817645cf549c295a84401347a322b27ee032b6d6ecd754cd987ca3",
                keys.handshakeAead.toHexString(),
            )
            assertEquals(
                "5a16c8440942e0109d4ce5deaf371871ba49817bc93f670cd2d0f3a7a0333b0a",
                keys.receipt.toHexString(),
            )

            assertEquals(
                "57ce31cf270e7fb75c3e63ee21eee8f4752e6cf83081edfb86dfac04e7f91e3b",
                PairingKeySchedule.initiatorConfirmation(keys, transcriptHash).toHexString(),
            )
            assertEquals(
                "a5fb07a483005d31cf9475f75df27ccd3d4461be1ff1f254d3e33b1c178fb2cd",
                PairingKeySchedule.acceptorConfirmation(keys, transcriptHash).toHexString(),
            )
            assertEquals(
                "82b292ee2c23153dfe7c2c41f4e19d4373aa4b2e8973956516462b7f66215465",
                PairingKeySchedule.commitMac(keys, transcriptHash).toHexString(),
            )
            assertEquals(
                "d20162bc9e2db5a4a7b6278276cea1239de4beb05ca3e2d68ecb50e27e5221dd",
                PairingKeySchedule.receiptMac(keys, transcriptHash).toHexString(),
            )
        }

    @Test
    fun testFullTranscriptEncodingVector() =
        runTest {
            assertEquals(
                "000000234e656d657373697850617374652d50616972696e672d76332d5472616e736372697074" +
                    "000000000400000003010000002a" +
                    "5350414b45322d503235362d5348413235362d484b44462d5348413235362d484d41432d534841323536" +
                    "0200000010555555555555555555555555555555550300000008000000000000000104" +
                    "0000000d696e69746961746f722d617070050000000c6163636570746f722d617070" +
                    "0600000010333333333333333333333333333333330700000010" +
                    "88888888888888888888888888888888080000002011111111111111111111111111" +
                    "11111111111111111111111111111111111111" +
                    "0900000020222222222222222222222222222222222222222222222222222222222222" +
                    "22220a0000002066666666666666666666666666666666666666666666666666666666666666" +
                    "660b0000002077777777777777777777777777777777777777777777777777777777" +
                    "777777770c00000020" +
                    "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc" +
                    "0d000000209999999999999999999999999999999999999999999999999999999999999999" +
                    "0e00000020f180064d7dc4422d6aeb27218444e3fac9ea5f80d247039961bd1c99e9ca47e1" +
                    "0f00000020f6168fb23526008947e55b00a82bc1c1b4b0900212ca7ee355c707e92092ef85" +
                    "100000000d00000001000000056361702d61",
                PairingTranscriptCodec.encodeTranscript(transcript()).toHexString(),
            )
        }
}

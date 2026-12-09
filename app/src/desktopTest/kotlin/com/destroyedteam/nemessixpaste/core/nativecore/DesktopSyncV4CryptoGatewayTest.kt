package com.destroyedteam.nemessixpaste.core.nativecore

import com.sun.jna.Memory
import com.sun.jna.Pointer
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopSyncV4CryptoGatewayTest {

    @Test
    fun `reads exact length through injected API and always frees pointer`() {
        val response = "{\"ok\":true,\"data\":\"npg_fake_group\"}"
        val memory = responseMemory(response)
        val state = FakeApiState(memory, response.toByteArray().size.toLong())
        val fakeApi = fakeApi(state)

        val result = DesktopSyncV4CryptoGateway(apiProvider = { fakeApi }).generateGroupId()

        assertEquals("npg_fake_group", result.getOrThrow())
        assertEquals(listOf(16L * 1024 * 1024), state.maxBytesCalls)
        assertEquals(listOf<Pointer>(memory), state.freedPointers)
    }

    @Test
    fun `fails closed and frees pointer when bounded length is negative`() {
        val memory = responseMemory("{\"ok\":true,\"data\":\"ignored\"}")
        val state = FakeApiState(memory, -1L)
        val fakeApi = fakeApi(state)

        val result = DesktopSyncV4CryptoGateway(apiProvider = { fakeApi }).generateGroupId()

        assertTrue(result.isFailure)
        assertEquals(listOf(16L * 1024 * 1024), state.maxBytesCalls)
        assertEquals(listOf<Pointer>(memory), state.freedPointers)
    }

    private fun responseMemory(response: String): Memory {
        val bytes = response.toByteArray()
        return Memory((bytes.size + 1).toLong()).also {
            it.write(0, bytes, 0, bytes.size)
            it.setByte(bytes.size.toLong(), 0)
        }
    }

    private fun fakeApi(state: FakeApiState): NemessixCoreApi =
        Proxy.newProxyInstance(
            NemessixCoreApi::class.java.classLoader,
            arrayOf(NemessixCoreApi::class.java),
        ) { _, method, args ->
            when (method.name) {
                "nemessix_core_sync_generate_group_id" -> state.pointer
                "nemessix_core_c_str_len_bounded" -> {
                    state.maxBytesCalls += (args!![1] as Long)
                    state.lengthToReturn
                }
                "nemessix_core_free_string" -> {
                    state.freedPointers += args!![0] as Pointer
                    null
                }
                else -> error("Unexpected NemessixCoreApi method: ${method.name}")
            }
        } as NemessixCoreApi

    private class FakeApiState(
        val pointer: Memory,
        val lengthToReturn: Long,
        val maxBytesCalls: MutableList<Long> = mutableListOf(),
        val freedPointers: MutableList<Pointer> = mutableListOf(),
    )
}

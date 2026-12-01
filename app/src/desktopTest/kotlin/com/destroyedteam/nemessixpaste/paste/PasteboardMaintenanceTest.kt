package com.destroyedteam.nemessixpaste.paste

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PasteboardMaintenanceTest {
    @Test
    fun `recency database failure is logged without converting a committed write to copy failure`() =
        runTest {
            val diagnostics = mutableListOf<Exception>()
            val result =
                runCatching {
                    maintainCommittedPasteboard({ error("QA recency failure") }, diagnostics::add)
                }
            assertEquals(Unit, result.getOrThrow())
            assertEquals(1, diagnostics.size)
        }

    @Test
    fun `maintenance cancellation remains cancellation and is not retried`() =
        runTest {
            var diagnostics = 0
            assertFailsWith<CancellationException> {
                maintainCommittedPasteboard({ throw CancellationException("cancelled") }, { diagnostics++ })
            }
            assertEquals(0, diagnostics)
        }
}

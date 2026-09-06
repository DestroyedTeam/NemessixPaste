package com.destroyedteam.nemessixpaste.cli.platform

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TextStdoutTest {
    @Test
    fun rawTextPreservesMixedLineEndingsUnicodeWhitespaceAndControls() {
        val text = "  alpha\n\tbeta  \r\n\r中文 🧪\u001a\u001b[31m\n"
        val events = mutableListOf<String>()
        val bytes = mutableListOf<Byte>()
        writeTextToStdout(
            text,
            appendNewline = false,
            prepareBinary = { events += "binary" },
            write = {
                events += "write"
                bytes.addAll(it.toList())
            },
            flush = { events += "flush" },
        )
        assertEquals(listOf("binary", "write", "flush"), events)
        assertContentEquals(text.encodeToByteArray(), bytes.toByteArray())
    }

    @Test
    fun optionalNewlineIsExactlyOneLf() {
        val bytes = mutableListOf<Byte>()
        writeTextToStdout("a\r\n", true, {}, { bytes.addAll(it.toList()) }, {})
        assertContentEquals("a\r\n\n".encodeToByteArray(), bytes.toByteArray())
    }

    @Test
    fun binarySetupAndFlushFailuresAreNotReportedAsSuccess() {
        assertFailsWith<StdoutWriteException> {
            writeTextToStdout("x", false, { throw StdoutWriteException("mode") }, { error("must not write") }, {})
        }
        assertFailsWith<StdoutWriteException> {
            writeTextToStdout("x", false, {}, {}, { throw StdoutWriteException("flush") })
        }
    }
}

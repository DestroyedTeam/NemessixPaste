package com.destroyedteam.nemessixpaste.ui.base

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.destroyedteam.nemessixpaste.ui.theme.contrastFixture
import com.destroyedteam.nemessixpaste.ui.theme.contrastSelectionTransformation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StringTextFieldStateTest {
    @Test
    fun `selection and IME composition events never emit a duplicate String callback`() {
        val state = StringTextFieldState(" 你好 ")
        assertFalse(state.accept(TextFieldValue(" 你好 ", TextRange(1, 3), TextRange(1, 3))))
        assertFalse(state.accept(TextFieldValue(" 你好 ", TextRange(3), TextRange(1, 3))))
        assertTrue(state.accept(TextFieldValue(" 你好呀 ", TextRange(4), TextRange(1, 4))))
        assertFalse(state.accept(TextFieldValue(" 你好呀 ", TextRange(4), TextRange(1, 4))))
    }

    @Test
    fun `HC paint changes preserve live selection composition and whitespace`() {
        val state = StringTextFieldState("\t 测试  ")
        val editor = TextFieldValue("\t 测试  ", TextRange(2, 4), TextRange(2, 4))
        state.accept(editor)
        val first = state.synchronize(editor.text)
        contrastSelectionTransformation(first.selection, contrastFixture()).filter(first.annotatedString)
        val restored = state.synchronize(editor.text)
        contrastSelectionTransformation(restored.selection, null).filter(restored.annotatedString)
        assertEquals(editor, restored)
        assertFalse(state.accept(restored))
    }

    @Test
    fun `external String replacement clamps selection and composition without a callback`() {
        val state = StringTextFieldState("abcdef")
        state.accept(TextFieldValue("abcdef", TextRange(3, 6), TextRange(2, 6)))
        val changed = state.synchronize("a")
        assertEquals("a", changed.text)
        assertEquals(TextRange(1), changed.selection)
        assertEquals(TextRange(1), changed.composition)
        assertFalse(state.accept(changed))
    }

    @Test
    fun `parent rejection rolls back display without resetting the last String notification`() {
        val state = StringTextFieldState("old")
        assertTrue(state.accept(TextFieldValue("new", TextRange(3))))
        val rejected = state.synchronize("old")
        assertEquals("old", rejected.text)
        // Actual Compose 1.12 compares this rollback event to the last emitted "new", not display "old".
        assertTrue(state.accept(rejected.copy(selection = TextRange(1))))
        assertFalse(state.accept(rejected.copy(selection = TextRange(2))))
        assertTrue(state.accept(TextFieldValue("retry", TextRange(5))))
    }

    @Test
    fun `parent normalization and a later return to the original value are synchronized`() {
        val state = StringTextFieldState("original")
        val internal = TextFieldValue("original", TextRange(4))
        assertEquals("normalized", state.synchronize("normalized", internal).text)
        assertEquals("original", state.synchronize("original", internal).text)
        assertFalse(state.accept(internal.copy(selection = TextRange(2))))
    }

    @Test
    fun `new input always emits exact original text without trimming or normalization`() {
        val state = StringTextFieldState("")
        val text = "  https://example.test/a?x=%2F&y=1  \n\t"
        assertTrue(state.accept(TextFieldValue(text, TextRange(text.length))))
        assertEquals(text, state.editorValue.text)
        assertEquals(text, state.synchronize(text).text)
    }

    @Test
    fun `rejected or delayed parent value does not repeat the same String notification`() {
        val state = StringTextFieldState("A")
        val pending = TextFieldValue("B", TextRange(1), TextRange(0, 1))
        assertTrue(state.accept(pending))
        assertEquals("A", state.synchronize("A", pending).text)
        assertFalse(state.accept(pending))
        state.synchronize("A", pending)
        assertFalse(state.accept(pending.copy(composition = null)))
    }

    @Test
    fun `accepted and externally replaced values reset only the upstream keyed notification state`() {
        val state = StringTextFieldState("A")
        assertTrue(state.accept(TextFieldValue("B")))
        state.synchronize("B")
        assertFalse(state.accept(TextFieldValue("B", TextRange(1))))
        state.synchronize("C")
        assertFalse(state.accept(TextFieldValue("C", TextRange(1))))
        assertTrue(state.accept(TextFieldValue("B")))
    }
}

package com.destroyedteam.nemessixpaste.ui.base

import androidx.compose.ui.text.input.TextFieldValue

/** The same String facade as BasicTextField, with selection available to the color-only renderer. */
internal class StringTextFieldState(
    initial: String,
) {
    private var upstreamText = initial
    private var lastNotifiedText = initial

    var editorValue: TextFieldValue = TextFieldValue(initial)
        private set

    fun synchronize(
        text: String,
        currentEditorValue: TextFieldValue = editorValue,
    ): TextFieldValue {
        // Match BasicTextField's remember(value) lastTextValue, not the displayed editor text.
        // A parent may reject or delay an edit without resetting notification deduplication.
        if (upstreamText != text) {
            upstreamText = text
            lastNotifiedText = text
        }
        editorValue = currentEditorValue.copy(text = text)
        return editorValue
    }

    /** Selection/composition-only events must not re-run searches or write preferences. */
    fun accept(value: TextFieldValue): Boolean {
        val changed = lastNotifiedText != value.text
        lastNotifiedText = value.text
        editorValue = value
        return changed
    }
}

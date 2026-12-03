package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
import com.ibm.icu.text.BreakIterator
import java.util.Locale

class DesktopSearchContentService : SearchContentService {

    override fun createSearchContent(
        source: String?,
        searchContentList: List<String>,
    ): String {
        val tokens = mutableListOf<String>()

        source?.let {
            tokens.add(it)
        }

        for (string in searchContentList) {
            setTokens(string, tokens)
        }

        return tokens.distinct().filterNot { it.isEmpty() }.joinToString(" ")
    }

    override fun createSearchTerms(queryString: String): List<String> {
        val tokens = mutableListOf<String>()
        setTokens(queryString, tokens)
        return tokens.distinct().filterNot { it.isEmpty() }
    }

    private fun setTokens(
        string: String,
        tokens: MutableList<String>,
    ) {
        if (string.isBlank()) return
        val coreTokens = NemessixCoreBridge.buildSearchTokens(string).getOrNull()
        if (coreTokens != null) {
            coreTokens
                .split(' ')
                .asSequence()
                .map(String::trim)
                .filter { it.isNotEmpty() }
                .forEach { tokens.add(it) }
            return
        }

        // Fallback if native core library is unavailable in isolated host environments.
        val breaker = BreakIterator.getWordInstance(Locale.ROOT)
        breaker.setText(string)
        var start = breaker.first()
        var end = breaker.next()
        while (end != BreakIterator.DONE) {
            val word = string.substring(start, end).trim()
            if (word.isNotEmpty() && word.any { char -> char.isLetterOrDigit() }) {
                tokens.add(word)
            }
            start = end
            end = breaker.next()
        }
    }
}

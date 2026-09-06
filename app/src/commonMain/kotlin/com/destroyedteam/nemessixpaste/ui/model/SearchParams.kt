package com.destroyedteam.nemessixpaste.ui.model

data class SearchBaseParams(
    val pasteTypeList: List<Int>,
    val sort: Boolean,
    val tag: Long?,
    val limit: Int,
)

data class SearchParams(
    val searchTerms: List<String>,
    val pasteTypeList: List<Int>,
    val sort: Boolean,
    val tag: Long?,
    val limit: Int,
)

/** Identity of a replacement request. Page-size growth deliberately does not change it. */
data class SearchRequestFingerprint(
    val rawInput: String,
    val pasteTypeList: List<Int>,
    val sort: Boolean,
    val tag: Long?,
)

internal data class SearchRequestEnvelope(
    val fingerprint: SearchRequestFingerprint,
    val params: SearchParams,
)

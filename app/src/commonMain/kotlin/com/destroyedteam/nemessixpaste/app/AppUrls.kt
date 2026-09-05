package com.destroyedteam.nemessixpaste.app

interface AppUrls {

    /** Canonical product home. This must identify the current fork, not upstream. */
    val homeUrl: String

    /**
     * Optional base URL for a localized website that exposes `/api/meta.json`.
     * NemessixPaste currently has no such site, so callers fall back to [homeUrl]
     * instead of manufacturing invalid locale paths below the GitHub repository URL.
     */
    val localizedWebBaseUrl: String?
        get() = null

    val changeLogUrl: String

    val checkMetadataUrl: String

    val issueTrackerUrl: String

    val supportEmail: String
}

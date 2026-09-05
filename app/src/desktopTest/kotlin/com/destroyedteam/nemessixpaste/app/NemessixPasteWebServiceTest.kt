package com.destroyedteam.nemessixpaste.app

import com.destroyedteam.nemessixpaste.net.ResourcesClient
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals

class NemessixPasteWebServiceTest {

    @Test
    fun `fork repository home does not receive upstream locale routes`() {
        val repositoryUrl = "https://github.com/DestroyedTeam/NemessixPaste"
        val appUrls =
            object : AppUrls {
                override val homeUrl = repositoryUrl
                override val changeLogUrl = "$repositoryUrl/blob/main/CHANGELOG.md"
                override val checkMetadataUrl = "$repositoryUrl/releases/latest/download/metadata.properties"
                override val issueTrackerUrl = "$repositoryUrl/issues"
                override val supportEmail = "vincentadamnemessis@gmail.com"
            }
        val service = NemessixPasteWebService(appUrls, mockk<ResourcesClient>())

        assertEquals(repositoryUrl, service.getWebUrl(language = "zh", path = "download"))
        assertEquals(repositoryUrl, service.getWebUrl(language = "en", path = "tutorial/pasteboard"))
    }
}

package com.destroyedteam.nemessixpaste.headless

import com.destroyedteam.nemessixpaste.app.NemessixPasteWebService
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.ui.base.UISupport
import io.github.oshai.kotlinlogging.KotlinLogging
import okio.Path

class HeadlessUISupport(
    override val nemessixPasteWebService: NemessixPasteWebService,
) : UISupport {

    private val logger = KotlinLogging.logger {}

    override fun openUrlInBrowser(url: String) {
        logger.info { "Headless mode: cannot open URL in browser: $url" }
    }

    override fun getNemessixPasteWebUrl(path: String): String = nemessixPasteWebService.getWebUrl("en", path)

    override fun openEmailClient(email: String?) {
        logger.info { "Headless mode: cannot open email client" }
    }

    override fun openHtml(
        id: Long,
        html: String,
    ) {
        logger.info { "Headless mode: cannot open HTML viewer" }
    }

    override fun browseFile(filePath: Path) {
        logger.info { "Headless mode: cannot browse file: $filePath" }
    }

    override fun openColorPicker(pasteData: PasteData) {
        logger.info { "Headless mode: cannot open color picker" }
    }

    override fun openFile(filePath: Path) {
        logger.info { "Headless mode: cannot open file: $filePath" }
    }

    override fun openText(pasteData: PasteData) {
        logger.info { "Headless mode: cannot open text viewer" }
    }

    override fun openRtf(pasteData: PasteData) {
        logger.info { "Headless mode: cannot open RTF viewer" }
    }

    override fun openPasteData(
        pasteData: PasteData,
        index: Int,
    ) {
        logger.info { "Headless mode: cannot open paste data viewer" }
    }

    override fun jumpPrivacyAccessibility() {
        logger.info { "Headless mode: cannot open privacy accessibility settings" }
    }

    override fun jumpPrivacyInputMonitoring() {
        logger.info { "Headless mode: cannot open privacy input monitoring settings" }
    }

    override fun revealAppInFinder() {
        logger.info { "Headless mode: cannot reveal application bundle in Finder" }
    }
}

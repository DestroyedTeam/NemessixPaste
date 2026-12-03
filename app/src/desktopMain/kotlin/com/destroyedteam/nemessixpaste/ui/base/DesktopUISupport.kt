package com.destroyedteam.nemessixpaste.ui.base

import com.destroyedteam.nemessixpaste.app.AppFileType
import com.destroyedteam.nemessixpaste.app.DesktopAppWindowManager
import com.destroyedteam.nemessixpaste.app.NemessixPasteWebService
import com.destroyedteam.nemessixpaste.i18n.GlobalCopywriter
import com.destroyedteam.nemessixpaste.notification.MessageType
import com.destroyedteam.nemessixpaste.notification.NotificationManager
import com.destroyedteam.nemessixpaste.paste.PasteData
import com.destroyedteam.nemessixpaste.paste.PasteType
import com.destroyedteam.nemessixpaste.paste.item.ColorPasteItem
import com.destroyedteam.nemessixpaste.paste.item.PasteFiles
import com.destroyedteam.nemessixpaste.paste.item.RtfPasteItem
import com.destroyedteam.nemessixpaste.paste.item.UpdatePasteItemHelper
import com.destroyedteam.nemessixpaste.paste.item.UrlPasteItem
import com.destroyedteam.nemessixpaste.paste.item.getFilePaths
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.macos.MacAppUtils
import com.destroyedteam.nemessixpaste.platform.macos.MacosPermissionGuide
import com.destroyedteam.nemessixpaste.utils.extension
import com.destroyedteam.nemessixpaste.utils.getFileUtils
import com.destroyedteam.nemessixpaste.utils.getHtmlUtils
import com.destroyedteam.nemessixpaste.utils.ioDispatcher
import com.destroyedteam.nemessixpaste.utils.isVideoFile
import com.destroyedteam.nemessixpaste.utils.namedScope
import com.destroyedteam.nemessixpaste.utils.normalizeUrl
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okio.Path
import java.awt.Color
import java.awt.Desktop
import java.awt.EventQueue
import java.io.File
import java.net.URI
import javax.swing.JColorChooser

class DesktopUISupport(
    override val nemessixPasteWebService: NemessixPasteWebService,
    private val copywriter: GlobalCopywriter,
    private val notificationManager: NotificationManager,
    private val platform: Platform,
    private val updatePasteItemHelper: UpdatePasteItemHelper,
    private val userDataPathProvider: UserDataPathProvider,
    private val appWindowManager: DesktopAppWindowManager,
    private val actionScope: CoroutineScope = namedScope(ioDispatcher, "DesktopUISupport"),
) : UISupport {

    private val logger = KotlinLogging.logger {}

    private val fileUtils = getFileUtils()

    private val htmlUtils = getHtmlUtils()

    init {
        actionScope.launch {
            nemessixPasteWebService.refresh()
        }
    }

    override fun openUrlInBrowser(url: String) {
        val normalized = normalizeUrl(url)
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            runCatching {
                Desktop.getDesktop().browse(URI(normalized))
            }.onFailure { e ->
                if (platform.isLinux() && openWithXdgOpen(normalized)) {
                    return
                }
                logger.warn(e) { "Failed to open url: $url" }
                notificationManager.sendNotification(
                    title = { it.getText("error_open_link_failed") },
                    message = { url },
                    messageType = MessageType.Error,
                )
            }
        } else if (platform.isLinux() && openWithXdgOpen(normalized)) {
            return
        } else {
            notificationManager.sendNotification(
                title = { it.getText("failed_to_open_browser") },
                message = { url },
                messageType = MessageType.Error,
            )
        }
    }

    override fun getNemessixPasteWebUrl(path: String): String =
        nemessixPasteWebService.getWebUrl(copywriter.language(), path)

    override fun openEmailClient(email: String?) {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.MAIL)) {
            email?.let {
                val uriText = "mailto:$email"
                val mailURI = URI(uriText)
                Desktop.getDesktop().mail(mailURI)
            } ?: run {
                Desktop.getDesktop().mail()
            }
        } else {
            notificationManager.sendNotification(
                title = { it.getText("cant_open_email_client") },
                message = email?.let { email -> { email } },
                messageType = MessageType.Error,
            )
        }
    }

    override fun openHtml(
        id: Long,
        html: String,
    ) {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            actionScope.launch {
                val fileName = "$id.html"
                val filePath = userDataPathProvider.resolve(fileName, AppFileType.TEMP)
                if (!fileUtils.existFile(filePath)) {
                    val utf8Html = htmlUtils.ensureHtmlCharsetUtf8(html)
                    fileUtils.writeFile(filePath) { sink ->
                        sink.writeUtf8(utf8Html)
                    }
                }
                Desktop.getDesktop().browse(filePath.toFile().toURI())
            }
        } else {
            notificationManager.sendNotification(
                title = { it.getText("failed_to_open_html_pasteboard") },
                messageType = MessageType.Error,
            )
        }
    }

    override fun browseFile(filePath: Path) {
        if (fileUtils.existFile(filePath)) {
            val file = filePath.toFile()
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE_FILE_DIR)) {
                val desktop = Desktop.getDesktop()
                desktop.browseFileDirectory(file)
            } else {
                if (platform.isWindows() && openFileInExplorer(file)) {
                    return
                }
                if (platform.isLinux()) {
                    actionScope.launch {
                        if (!openFileInLinuxFileManager(file)) {
                            notificationManager.sendNotification(
                                title = { it.getText("failed_to_browse_file_pasteboard") },
                                messageType = MessageType.Error,
                            )
                        }
                    }
                    return
                }
                notificationManager.sendNotification(
                    title = { it.getText("failed_to_browse_file_pasteboard") },
                    messageType = MessageType.Error,
                )
            }
        } else {
            notificationManager.sendNotification(
                title = { it.getText("file_not_found") },
                messageType = MessageType.Error,
            )
        }
    }

    override fun openColorPicker(pasteData: PasteData) {
        pasteData.getPasteItem(ColorPasteItem::class)?.let { pasteItem ->
            val initialColor = Color(pasteItem.color)
            EventQueue.invokeLater {
                val result =
                    JColorChooser.showDialog(
                        null,
                        copywriter.getText("color_picker"),
                        initialColor,
                    )

                if (result != null) {
                    val rgbColor = result.rgb
                    val alpha = result.alpha

                    val newColor =
                        ((alpha.toLong() and 0xFF) shl 24) or
                            ((result.red.toLong() and 0xFF) shl 16) or
                            ((result.green.toLong() and 0xFF) shl 8) or
                            (result.blue.toLong() and 0xFF)

                    logger.info { "Selected color: $rgbColor" }
                    actionScope.launch {
                        updatePasteItemHelper
                            .updateColor(
                                pasteData,
                                newColor,
                                pasteItem,
                            ).onFailure {
                                notificationManager.sendNotification(
                                    title = { copywriter.getText("save_failed") },
                                    messageType = MessageType.Error,
                                )
                            }
                    }
                }
            }
        }
    }

    private fun openFileInExplorer(file: File): Boolean =
        runCatching {
            val filePath = file.absolutePath
            val command = listOf("explorer.exe", "/select,\"$filePath\"")
            ProcessBuilder(command).start()
            true
        }.onFailure { e ->
            logger.error(e) { "Failed to open file in explorer" }
        }.getOrElse { false }

    private fun openFileInLinuxFileManager(file: File): Boolean {
        val showItemsCmd = linuxShowItemsCommand(file)
        val showedItem =
            runCatching {
                val process =
                    ProcessBuilder(showItemsCmd)
                        .redirectErrorStream(true)
                        .start()
                process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS) && process.exitValue() == 0
            }.getOrDefault(false)
        if (showedItem) return true

        val directory = if (file.isDirectory) file else (file.parentFile ?: file)
        return openWithXdgOpen(directory.absolutePath)
    }

    private fun openWithXdgOpen(target: String): Boolean =
        runCatching {
            ProcessBuilder("xdg-open", target)
                .redirectErrorStream(true)
                .start()
            true
        }.onFailure { e ->
            logger.warn(e) { "Failed to launch xdg-open for $target" }
        }.getOrDefault(false)

    override fun openFile(filePath: Path) {
        if (fileUtils.existFile(filePath)) {
            val file = filePath.toFile()
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                runCatching {
                    Desktop.getDesktop().open(file)
                }.onFailure { e ->
                    if (platform.isLinux() && openWithXdgOpen(file.absolutePath)) {
                        return
                    }
                    logger.warn(e) { "Failed to open file: $filePath" }
                    notificationManager.sendNotification(
                        title = { it.getText("failed_to_open_file") },
                        messageType = MessageType.Error,
                    )
                }
            } else if (platform.isLinux() && openWithXdgOpen(file.absolutePath)) {
                return
            } else {
                notificationManager.sendNotification(
                    title = { it.getText("failed_to_open_file") },
                    messageType = MessageType.Error,
                )
            }
        } else {
            notificationManager.sendNotification(
                title = { it.getText("file_not_found") },
                messageType = MessageType.Error,
            )
        }
    }

    override fun openText(pasteData: PasteData) {
        appWindowManager.showBubbleWindow(pasteData.id)
    }

    override fun openRtf(pasteData: PasteData) {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            actionScope.launch {
                val rtfPasteItem = pasteData.getPasteItem(RtfPasteItem::class)
                val rtfdBytes = rtfPasteItem?.let { DesktopRtfTypePlugin.resolveRtfdBytes(it) }
                if (rtfdBytes != null && platform.isMacos()) {
                    val extracted =
                        com.destroyedteam.nemessixpaste.core.nativecore.NemessixCoreBridge
                            .extractFlatRtfd(rtfdBytes)
                            .getOrNull()
                    if (extracted != null) {
                        val bundleDir =
                            userDataPathProvider
                                .resolve("${pasteData.id}.rtfd", AppFileType.TEMP)
                                .toFile()
                        bundleDir.deleteRecursively()
                        bundleDir.mkdirs()
                        extracted.rtfText?.let { java.io.File(bundleDir, "TXT.rtf").writeText(it, Charsets.UTF_8) }
                        val decoder = java.util.Base64.getDecoder()
                        extracted.attachments.forEach { att ->
                            java.io.File(bundleDir, att.displayName).writeBytes(decoder.decode(att.dataBase64))
                        }
                        Desktop.getDesktop().open(bundleDir)
                        return@launch
                    }
                }
                val fileName = "${pasteData.id}.rtf"
                val filePath = userDataPathProvider.resolve(fileName, AppFileType.TEMP)
                rtfPasteItem?.let { item ->
                    // Rewrite on every open: the paste item may have been edited since a temp
                    // file with the same paste-data id was first created.
                    fileUtils.writeFile(filePath) { sink ->
                        sink.write(DesktopRtfTypePlugin.resolveTransportBytes(item))
                    }
                }
                Desktop.getDesktop().browse(filePath.toFile().toURI())
            }
        } else {
            notificationManager.sendNotification(
                title = { it.getText("failed_to_open_rtf_pasteboard") },
                messageType = MessageType.Error,
            )
        }
    }

    override fun openPasteData(
        pasteData: PasteData,
        index: Int,
    ) {
        pasteData.pasteAppearItem?.let { item ->
            val pasteType = pasteData.getType()
            when (pasteType) {
                PasteType.TEXT_TYPE -> openText(pasteData)
                PasteType.COLOR_TYPE -> openColorPicker(pasteData)
                PasteType.URL_TYPE -> openUrlInBrowser((item as UrlPasteItem).url)
                PasteType.HTML_TYPE -> appWindowManager.showBubbleWindow(pasteData.id)
                PasteType.RTF_TYPE -> openRtf(pasteData)
                PasteType.FILE_TYPE -> {
                    item as PasteFiles
                    val pathList = item.getFilePaths(userDataPathProvider)
                    if (pathList.isNotEmpty()) {
                        val filepath = pathList[index]
                        if (fileUtils.canPreviewImage(filepath.extension) || filepath.isVideoFile) {
                            openFile(filepath)
                        } else {
                            browseFile(filepath)
                        }
                    }
                }
                PasteType.IMAGE_TYPE -> {
                    item as PasteFiles
                    val pathList = item.getFilePaths(userDataPathProvider)
                    if (pathList.isNotEmpty()) {
                        if (pathList.size == 1) {
                            openFile(pathList[0])
                        } else {
                            browseFile(pathList[index])
                        }
                    }
                }
            }
        }
    }

    override fun jumpPrivacyAccessibility() {
        if (platform.isMacos()) {
            appWindowManager.showPermissionGuideHud(DesktopAppWindowManager.PermissionGuideStep.APP_CONTROL)
            // Register NemessixPaste in System & App Protection Override / Accessibility first so
            // the entry appears immediately when System Settings opens.
            MacAppUtils.requestAccessibilityPermissions()
        }
        openSystemSettingsUri(MacosPermissionGuide.PRIVACY_ACCESSIBILITY_URI)
    }

    override fun jumpPrivacyInputMonitoring() {
        if (platform.isMacos()) {
            appWindowManager.showPermissionGuideHud(DesktopAppWindowManager.PermissionGuideStep.INPUT_MONITORING)
            // Register NemessixPaste in Input Monitoring (ListenEvent) first so the user does not
            // have to manually hunt for the app bundle unless an older entry is stale.
            MacAppUtils.requestInputMonitoringPermissions()
        }
        openSystemSettingsUri(MacosPermissionGuide.PRIVACY_INPUT_MONITORING_URI)
    }

    override fun revealAppInFinder() {
        if (!platform.isMacos()) return
        if (MacAppUtils.revealAppBundleInFinder()) return
        val installed = File("/Applications/NemessixPaste.app")
        if (installed.exists()) {
            runCatching {
                ProcessBuilder("/usr/bin/open", "-R", installed.absolutePath).start()
            }.onFailure { e ->
                logger.warn(e) { "Failed to reveal NemessixPaste.app in Finder" }
            }
        }
    }

    private fun openSystemSettingsUri(uriString: String) {
        val opened =
            runCatching {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(URI(uriString))
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
        if (!opened && platform.isMacos()) {
            runCatching {
                ProcessBuilder("/usr/bin/open", uriString).start()
            }.onFailure { e ->
                logger.warn(e) { "Failed to open macOS System Settings URI: $uriString" }
            }
        }
    }
}

internal fun linuxShowItemsCommand(file: File): List<String> {
    val safeUri =
        file
            .toPath()
            .toAbsolutePath()
            .normalize()
            .toUri()
            .toASCIIString()
            .replace("'", "%27")
    return listOf(
        "gdbus",
        "call",
        "--session",
        "--dest",
        "org.freedesktop.FileManager1",
        "--object-path",
        "/org/freedesktop/FileManager1",
        "--method",
        "org.freedesktop.FileManager1.ShowItems",
        "['$safeUri']",
        "",
    )
}

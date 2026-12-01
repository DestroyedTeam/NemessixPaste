package com.destroyedteam.nemessixpaste.paste

import com.destroyedteam.nemessixpaste.app.AppInfo
import com.destroyedteam.nemessixpaste.config.AppConfig
import com.destroyedteam.nemessixpaste.config.CommonConfigManager
import com.destroyedteam.nemessixpaste.db.paste.PasteDao
import com.destroyedteam.nemessixpaste.image.DesktopImageHandler
import com.destroyedteam.nemessixpaste.paste.item.PasteItem
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopHtmlTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopImageTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.DesktopRtfTypePlugin
import com.destroyedteam.nemessixpaste.paste.plugin.type.PasteTypePlugin
import com.destroyedteam.nemessixpaste.path.PlatformUserDataPathProvider
import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import com.destroyedteam.nemessixpaste.platform.Platform
import com.destroyedteam.nemessixpaste.platform.macos.api.MacosApi
import com.sun.jna.ptr.IntByReference
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.SystemFlavorMap
import java.io.File
import java.nio.file.Files

/** Opt-in CLI contract test, not an unattended UI test or a default JUnit test. No key/mouse events. */
object MacNativeClipboardProbe {
    @JvmStatic
    fun main(args: Array<String>): Unit =
        runBlocking {
            require(args.size in 1..2)
            val root = File(args.first())
            val kinds = args.getOrNull(1)?.split(',') ?: listOf("png", "rtfd")
            require(kinds.isNotEmpty() && kinds.all { it in setOf("png", "rtfd", "html") })
            val helper = File(root, "clipboard-control")

            fun control(command: String) {
                val process =
                    ProcessBuilder("rtk", "proxy", helper.absolutePath, root.absolutePath, command)
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start()
                val output = process.inputStream.bufferedReader().readText()
                File(root, "system-$command.stdout").writeText(output)
                println("NATIVE_CONTROL $command\n$output")
                check(process.waitFor() == 0) { "Native QA control failed: $command" }
            }
            val storageRoot = Files.createTempDirectory(root.toPath(), "native-collector-")
            val config = mockk<CommonConfigManager>()
            val appConfig = mockk<AppConfig>()
            every { appConfig.useDefaultStoragePath } returns true
            every { config.getCurrentConfig() } returns appConfig
            val paths = mockk<PlatformUserDataPathProvider>()
            every { paths.getUserDefaultStoragePath() } returns storageRoot.toOkioPath()
            val storage = UserDataPathProvider(config, paths)
            val app = AppInfo("native-format-probe", "0.0.1", "qa", "qa")
            val image =
                DesktopImageTypePlugin(app, DesktopImageHandler, Platform(Platform.MACOS, "aarch64", 64, "qa"), storage)
            val rtf = DesktopRtfTypePlugin()
            val html = DesktopHtmlTypePlugin(Platform(Platform.MACOS, "aarch64", 64, "qa"))
            val plugins = mapOf("png" to image, "rtfd" to rtf, "html" to html)
            val clipboard = Toolkit.getDefaultToolkit().systemClipboard
            MacosNativeTransferable.registerNativeFormats()
            val marker = DataFlavor("application/x-nemessixpaste-qa;class=java.io.InputStream", "QA marker")
            (SystemFlavorMap.getDefaultFlavorMap() as SystemFlavorMap)
                .setNativesForFlavor(marker, arrayOf("com.destroyedteam.nemessixpaste"))
            try {
                control("backup")
                for (kind in kinds) {
                    val plugin = requireNotNull(plugins[kind])
                    control(kind)
                    val generation = MacosApi.INSTANCE.getPasteboardChangeCount(-1, IntByReference(), IntByReference())
                    val frozen = MacosNativeTransferable.capture(clipboard.getContents(null), generation)
                    val dao = mockk<PasteDao>(relaxed = true)
                    coEvery { dao.createPasteData(any()) } returns 1L
                    val release = mockk<PasteReleaseService>(relaxed = true)
                    DesktopTransferableConsumer(app, dao, release, listOf<PasteTypePlugin>(plugin))
                        .consume(
                            DesktopReadTransferable(frozen),
                            PasteSourceContext("Native format QA", false),
                        ).getOrThrow()
                    val items = slot<List<PasteItem>>()
                    coVerify { release.releaseLocalPasteData(1L, capture(items), null) }
                    val restored = requireNotNull(PasteItem.fromStoredJson(items.captured.single().toStoredJson()))
                    File(root, "$kind-stored-item.json").writeText(restored.toStoredJson())
                    val produced = requireNotNull(DesktopTransferableProducer(listOf(plugin)).produce(restored, false))
                    produced.putPrivateTransferData(marker) { "NP-QA-NATIVE-FIX-20261019".byteInputStream() }
                    val beforeReplay =
                        MacosApi.INSTANCE.getPasteboardChangeCount(generation, IntByReference(), IntByReference())
                    check(beforeReplay == generation) {
                        "Clipboard changed before QA replay; do not overwrite it"
                    }
                    clipboard.setContents(produced, null)
                    control("verify-$kind")
                }
            } finally {
                if (File(root, "private-clipboard-backup.json").exists()) control("restore")
                // QA payload/history files are retained; no user files or application settings touched.
            }
            println("NATIVE_FORMAT_CAPTURE_STORAGE_REPLAY_PASSED")
            kotlin.system.exitProcess(0)
        }
}

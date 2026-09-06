package com.destroyedteam.nemessixpaste.module.ocr

import com.destroyedteam.nemessixpaste.config.DesktopAppConfig
import com.destroyedteam.nemessixpaste.config.DesktopConfigManager
import com.destroyedteam.nemessixpaste.path.AppPathProvider
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import org.bytedeco.javacpp.Pointer
import org.bytedeco.tesseract.TessBaseAPI
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DesktopOCRModuleTest {
    // MockK cannot intercept JNI-native methods. Use a no-allocation subclass
    // with explicit lifetime counters rather than calling End on a null native pointer.
    private class FakeApi : TessBaseAPI(null as Pointer?) {
        var ended = 0
        var disposed = 0

        override fun End() {
            ended++
        }

        override fun deallocate() {
            disposed++
        }
    }

    private class Fixture(
        factory: (String) -> TessBaseAPI?,
    ) {
        val root = Files.createTempDirectory("nemessix-ocr-test").toOkioPath()
        var config = DesktopAppConfig(language = "en")
        private val manager =
            mockk<DesktopConfigManager> {
                every { getCurrentConfig() } answers { this@Fixture.config }
                every { updateConfig("ocrLanguage", any()) } answers {
                    this@Fixture.config = this@Fixture.config.copy(key = "ocrLanguage", value = secondArg<String>())
                }
            }
        private val paths =
            mockk<AppPathProvider>(relaxed = true) {
                every { resolve(fileName = any(), appFileType = any()) } returns root
            }
        val module =
            DesktopOCRModule(
                paths,
                mockk(relaxed = true),
                manager,
                mockk(relaxed = true),
                mockk(relaxed = true),
                factory,
            )
    }

    @Test
    fun `failed model load does not persist a loaded language and same language can retry`() =
        runBlocking {
            val api = FakeApi()
            var attempts = 0
            val fixture = Fixture { if (++attempts == 1) null else api }
            assertFailsWith<IllegalStateException> { fixture.module.addLanguage("en") }
            assertEquals("", fixture.config.ocrLanguage)
            fixture.module.addLanguage("en")
            assertEquals("eng", fixture.config.ocrLanguage)
            assertEquals(2, attempts)
        }

    @Test
    fun `failed replacement preserves existing recognizer and language selection`() =
        runBlocking {
            val api = FakeApi()
            val fixture = Fixture { if (it == "eng") api else null }
            fixture.module.addLanguage("en")
            assertFailsWith<IllegalStateException> { fixture.module.addLanguage("zh") }
            assertEquals("eng", fixture.config.ocrLanguage)
            assertEquals(0, api.ended)
            fixture.module.removeLanguage("en")
            assertEquals("", fixture.config.ocrLanguage)
            assertEquals(1, api.ended)
            assertEquals(1, api.disposed)
        }

    @Test
    fun `extraction with unusable persisted model returns failure instead of throwing`() =
        runBlocking {
            val fixture = Fixture { null }
            fixture.config = fixture.config.copy(key = "ocrLanguage", value = "eng")
            val model = fixture.root.resolve("OCR/eng.traineddata").toFile()
            model.parentFile.mkdirs()
            model.writeText("invalid model fixture")
            assertTrue(fixture.module.extractText(fixture.root.resolve("unused.png")).isFailure)
        }
}

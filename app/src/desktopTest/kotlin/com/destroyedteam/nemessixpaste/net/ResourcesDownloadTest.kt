package com.destroyedteam.nemessixpaste.net

import com.destroyedteam.nemessixpaste.path.UserDataPathProvider
import io.github.oshai.kotlinlogging.KotlinLogging
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import java.nio.file.Files
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ResourcesDownloadTest {
    private class Listener : DownloadProgressListener {
        var completed = false
        var failure: Throwable? = null

        override fun onProgress(
            bytesRead: Long,
            contentLength: Long?,
        ) = Unit

        override fun onSuccess() {
            completed = true
        }

        override fun onFailure(
            httpStatusCode: HttpStatusCode,
            throwable: Throwable?,
        ) {
            failure = throwable ?: IllegalStateException("HTTP ${httpStatusCode.value}")
        }
    }

    private class Client(
        client: HttpClient,
        paths: UserDataPathProvider,
    ) : AbstractResourcesClient(paths) {
        private val client = client
        override val logger = KotlinLogging.logger {}

        override fun getHttpClient(): HttpClient = client

        override suspend fun clientRequest(
            url: String,
            client: HttpClient,
        ): HttpResponse = client.get(url)

        override fun close() = client.close()
    }

    private fun checkDownload(
        body: ByteReadChannel,
        invalidDestination: Boolean = false,
        verify: (Listener, java.io.File, java.io.File) -> Unit,
    ) {
        val root = Files.createTempDirectory("nemessix-download-io-test").toFile()
        try {
            val temporary = root.resolve("temporary")
            val destination = root.resolve("model.traineddata")
            if (invalidDestination) {
                destination.mkdirs()
                destination.resolve("keep").writeText("existing data")
            } else {
                destination.writeText("existing model")
            }
            val paths =
                mockk<UserDataPathProvider> {
                    every { resolve(fileName = any(), appFileType = any()) } returns temporary.toPath().toOkioPath()
                }
            val http = HttpClient(MockEngine { respond(body, HttpStatusCode.OK) }) { install(HttpTimeout) }
            val client = Client(http, paths)
            try {
                val listener = Listener()
                runBlocking {
                    client.download(
                        "https://example.test/model",
                        destination.toPath().toOkioPath(),
                        listener,
                    )
                }
                verify(listener, destination, temporary)
            } finally {
                client.close()
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `successful body commits the model and removes temporary file`() {
        checkDownload(ByteReadChannel("complete model")) { result, destination, temporary ->
            assertTrue(result.completed)
            assertEquals("complete model", destination.readText())
            assertFalse(temporary.exists())
        }
    }

    @Test
    fun `timed out closed channel cannot replace an existing model with truncated data`() {
        val channel = ByteReadChannel("partial model")
        channel.cancel(CancellationException("Request is timed out"))
        checkDownload(channel) { result, destination, temporary ->
            assertFalse(result.completed)
            assertNotNull(result.failure)
            assertEquals("existing model", destination.readText())
            assertFalse(temporary.exists())
        }
    }

    @Test
    fun `failed atomic commit is failure not completed and leaves destination intact`() {
        checkDownload(ByteReadChannel("new model"), invalidDestination = true) { result, destination, temporary ->
            assertFalse(result.completed)
            assertNotNull(result.failure)
            assertEquals("existing data", destination.resolve("keep").readText())
            assertFalse(temporary.exists())
        }
    }
}

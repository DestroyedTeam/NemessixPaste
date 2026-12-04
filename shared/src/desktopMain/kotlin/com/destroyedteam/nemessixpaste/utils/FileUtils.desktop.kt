package com.destroyedteam.nemessixpaste.utils

import com.destroyedteam.nemessixpaste.presist.FileInfoTree
import com.destroyedteam.nemessixpaste.presist.FilesChunk
import io.ktor.utils.io.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.EOFException
import okio.FileSystem
import okio.Path
import java.io.RandomAccessFile

actual fun getFileUtils(): FileUtils = DesktopFileUtils

object DesktopFileUtils : FileUtils {

    override val fileSystem: FileSystem = FileSystem.SYSTEM

    override val fileBufferSize: Int = 8192 * 10

    /**
     * Optional native Rust accelerators registered by `app` (`nemessix-core`).
     * Keeping these hooks behind `@Volatile` keeps `shared` free of JNA dependencies
     * while letting desktop hashing and directory traversal run with zero JVM heap churn.
     */
    @Volatile
    var nativeFileHasher: ((String) -> String?)? = null

    @Volatile
    var nativeFileInfoTreeBuilder: ((String) -> FileInfoTree?)? = null

    @Volatile
    var nativeTotalSizeWithLimit: ((List<String>, Long) -> Long?)? = null

    override fun getFileHash(path: Path): String {
        nativeFileHasher?.invoke(path.toString())?.let { return it }
        return super.getFileHash(path)
    }

    override fun getFileInfoTree(path: Path): FileInfoTree {
        nativeFileInfoTreeBuilder?.invoke(path.toString())?.let { return it }
        return super.getFileInfoTree(path)
    }

    override fun calculateTotalSizeWithLimit(
        paths: List<Path>,
        limit: Long,
    ): Long {
        if (paths.isEmpty()) return 0L
        nativeTotalSizeWithLimit?.invoke(paths.map { it.toString() }, limit)?.let { return it }
        return super.calculateTotalSizeWithLimit(paths, limit)
    }

    override fun createEmptyPasteFile(
        path: Path,
        length: Long,
    ): Result<Unit> =
        runCatching {
            RandomAccessFile(path.toFile(), "rw").use { file ->
                file.setLength(length)
            }
        }

    override suspend fun writeFile(
        path: Path,
        byteReadChannel: ByteReadChannel,
    ) {
        val buffer = ByteArray(fileBufferSize)
        val context = currentCoroutineContext()
        path.toFile().outputStream().use { outputStream ->
            while (!byteReadChannel.isClosedForRead) {
                context.ensureActive()
                val readSize = byteReadChannel.readAvailable(buffer)
                if (readSize == -1) {
                    break
                }
                outputStream.write(buffer, 0, readSize)
            }
            outputStream.flush()
        }
    }

    override suspend fun writeFilesChunk(
        filesChunk: FilesChunk,
        byteReadChannel: ByteReadChannel,
    ) {
        try {
            val buffer = ByteArray(fileBufferSize)
            filesChunk.fileChunks.forEach { fileChunk ->
                val file = fileChunk.path.toFile()
                val offset = fileChunk.offset
                val size = fileChunk.size
                RandomAccessFile(file, "rw").use { randomAccessFile ->
                    randomAccessFile.seek(offset)
                    var remaining = size
                    while (remaining > 0) {
                        val toRead = minOf(buffer.size, remaining.toInt())
                        val readSize = byteReadChannel.readAvailable(buffer, 0, toRead)
                        if (readSize == -1) {
                            throw EOFException(
                                "Unexpected EOF while writing ${fileChunk.path.name}: " +
                                    "${size - remaining} of $size bytes",
                            )
                        }
                        randomAccessFile.write(buffer, 0, readSize)
                        remaining -= readSize
                    }
                }
            }
        } catch (e: Exception) {
            byteReadChannel.cancel(e)
            throw e
        }
    }

    override suspend fun readFilesChunk(
        filesChunk: FilesChunk,
        byteWriteChannel: ByteWriteChannel,
    ) {
        val buffer = ByteArray(fileBufferSize)
        filesChunk.fileChunks.forEach { fileChunk ->
            val file = fileChunk.path.toFile()
            val offset = fileChunk.offset
            val size = fileChunk.size
            RandomAccessFile(file, "r").use { randomAccessFile ->
                randomAccessFile.seek(offset)
                var remaining = size
                while (remaining > 0) {
                    val toRead = minOf(buffer.size, remaining.toInt())
                    val readSize = randomAccessFile.read(buffer, 0, toRead)
                    if (readSize == -1) {
                        throw EOFException(
                            "Unexpected EOF while reading ${fileChunk.path.name}: " +
                                "${size - remaining} of $size bytes",
                        )
                    }
                    byteWriteChannel.writeFully(buffer, 0, readSize)
                    remaining -= readSize
                }
            }
        }
    }

    override suspend fun readFile(
        path: Path,
        byteWriteChannel: ByteWriteChannel,
    ) {
        val buffer = ByteArray(fileBufferSize)
        path.toFile().inputStream().use { inputStream ->
            while (true) {
                val readSize = inputStream.read(buffer)
                if (readSize == -1) {
                    break
                }
                byteWriteChannel.writeFully(buffer, 0, readSize)
            }
        }
    }
}

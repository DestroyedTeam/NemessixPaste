package com.crosspaste.ui.paste.side.preview

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Broken_image
import com.crosspaste.ui.base.SmartImageDisplayStrategy
import com.crosspaste.ui.theme.AppUISize.gigantic
import com.crosspaste.ui.theme.AppUISize.tiny
import com.crosspaste.ui.theme.LocalSearchShelfReducedMotion
import com.crosspaste.utils.extension
import com.crosspaste.utils.ioDispatcher
import io.github.oshai.kotlinlogging.KotlinLogging
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okio.Path
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Codec
import org.jetbrains.skia.Data
import kotlin.time.Duration.Companion.milliseconds

private val logger = KotlinLogging.logger {}

// Many GIFs declare 0ms per frame; browsers clamp to ~100ms. 20ms (~50fps) is
// a conservative floor that still respects intentionally fast animations.
internal const val MIN_FRAME_DURATION_MS = 20

// Extensions whose animation Coil 3 cannot play on desktop, so we route them
// through Skia's Codec instead. Add new entries here when extending support
// (e.g. "apng", "webp" for animated WebP, "heic" for HEIF sequences).
private val animatedImageExtensions: Set<String> = setOf("gif")

fun Path.isAnimatedImage(): Boolean = extension.lowercase() in animatedImageExtensions

internal data class AnimatedImageDecoderKey(
    val path: Path,
    val pasteHash: String,
    val pasteSize: Long,
)

internal fun animatedImageDecoderKey(
    path: Path,
    pasteHash: String,
    pasteSize: Long,
): AnimatedImageDecoderKey = AnimatedImageDecoderKey(path, pasteHash, pasteSize)

internal fun frameDurationMs(rawDurationMs: Int?): Int =
    (rawDurationMs ?: MIN_FRAME_DURATION_MS).coerceAtLeast(MIN_FRAME_DURATION_MS)

internal fun skiaCodecFromBytes(bytes: ByteArray): Codec =
    Data.makeFromBytes(bytes).use { encodedData ->
        // Codec retains the encoded SkData it needs. Close this temporary JVM/native wrapper
        // deterministically instead of leaving an entire GIF payload for the Cleaner to reclaim.
        Codec.makeFromData(encodedData)
    }

// Abstraction over Skia's Codec so [runAnimationLoop] can be exercised in tests
// without a real GIF on disk. Production wires it to [SkiaCodecDecoder].
//
// Contract: decodeFrame must NOT throw — return false on failure. Implementations
// own any native pixel buffers and release them in [close].
internal interface FrameDecoder {
    val frameCount: Int
    val srcSize: Size

    fun frameDelayMs(index: Int): Int

    fun newBuffer(): FrameBuffer

    suspend fun decodeFrame(
        into: FrameBuffer,
        index: Int,
    ): Boolean

    fun close()
}

internal interface FrameBuffer {
    fun asImageBitmap(): ImageBitmap

    fun close()
}

// Regression guard: see commit bb9a3819. readPixels is a synchronous JNI call
// that ignores coroutine cancellation. close() on the codec or any bitmap must
// run only AFTER an in-flight decodeFrame returns, otherwise the JNI call frees
// pixel buffers under its own feet and crashes the process.
//
// This is enforced structurally:
//  - decoder + buffers are owned by THIS suspend function
//  - finally blocks run after the last suspension point returns, so
//    cancellation cannot race with an active decode
//
// Do NOT split decoder/buffer ownership across a sibling DisposableEffect or
// produceState.awaitDispose — those run concurrently with this function's
// withContext(ioDispatcher) and reintroduce the UAF.
internal suspend fun runAnimationLoop(
    decoder: FrameDecoder,
    isPlaying: () -> Boolean,
    awaitPlaying: suspend () -> Unit,
    onReady: (ImageBitmap, Size) -> Unit,
    onFailed: () -> Unit = {},
) {
    try {
        val bitmaps = Array(2) { decoder.newBuffer() }
        try {
            // Prime frame 0 before publishing Ready so the first paint is the
            // real first frame, not an empty bitmap.
            if (!decoder.decodeFrame(bitmaps[0], 0)) {
                onFailed()
                return
            }

            var frameIndex = 0
            var frontIndex = 0
            onReady(bitmaps[frontIndex].asImageBitmap(), decoder.srcSize)

            if (decoder.frameCount <= 1) awaitCancellation()

            while (true) {
                if (!isPlaying()) {
                    // Suspend until isPlaying flips back to true instead of
                    // polling, so a hidden preview costs no wake-ups.
                    awaitPlaying()
                    continue
                }
                val durationMs = decoder.frameDelayMs(frameIndex)
                delay(durationMs.milliseconds)
                if (!isPlaying()) continue
                val nextIndex = (frameIndex + 1) % decoder.frameCount
                val backIndex = 1 - frontIndex
                val success = decoder.decodeFrame(bitmaps[backIndex], nextIndex)
                if (success) {
                    frameIndex = nextIndex
                    frontIndex = backIndex
                    onReady(bitmaps[frontIndex].asImageBitmap(), decoder.srcSize)
                }
            }
        } finally {
            bitmaps.forEach { it.close() }
        }
    } finally {
        decoder.close()
    }
}

/**
 * Acquires a decoder without leaving a cancellation gap between native allocation and
 * [runAnimationLoop]'s ownership `finally`.
 *
 * `withContext` normally has prompt cancellation when dispatching its result back to the caller.
 * A decoder created on the IO dispatcher could therefore be discarded if the tile leaves the
 * viewport at exactly that boundary. The non-cancellable acquisition records the native resource
 * in [unownedDecoder], then the caller context is checked before ownership is transferred to
 * [runAnimationLoop].
 *
 * Returns false only when [loadDecoder] could not create a decoder. A successfully started
 * animation normally runs until its coroutine is cancelled.
 */
internal suspend fun loadAndRunAnimationLoop(
    loadDecoder: suspend () -> FrameDecoder?,
    isPlaying: () -> Boolean,
    awaitPlaying: suspend () -> Unit,
    onReady: (ImageBitmap, Size) -> Unit,
    onFailed: () -> Unit,
): Boolean {
    var unownedDecoder: FrameDecoder? = null
    try {
        withContext(NonCancellable) {
            unownedDecoder = loadDecoder()
        }
        currentCoroutineContext().ensureActive()

        val decoder = unownedDecoder ?: return false
        // No suspension occurs between this transfer and runAnimationLoop entering its outer
        // try/finally, so exactly one owner is responsible for close().
        unownedDecoder = null
        runAnimationLoop(
            decoder = decoder,
            isPlaying = isPlaying,
            awaitPlaying = awaitPlaying,
            onReady = onReady,
            onFailed = onFailed,
        )
        return true
    } finally {
        // Covers cancellation/failure after native construction but before ownership transfer.
        unownedDecoder?.close()
    }
}

private sealed interface FrameState {
    data object Loading : FrameState

    data object Failed : FrameState

    data class Ready(
        val imageBitmap: ImageBitmap,
        val srcSize: Size,
    ) : FrameState
}

@Composable
fun SkiaAnimatedImageView(
    path: Path,
    pasteHash: String,
    pasteSize: Long,
    targetSizePx: Size,
    smartImageDisplayStrategy: SmartImageDisplayStrategy,
    isPlaying: Boolean,
    shouldStartDecoder: Boolean,
    modifier: Modifier = Modifier,
) {
    val decoderKey =
        remember(path, pasteHash, pasteSize) {
            animatedImageDecoderKey(path, pasteHash, pasteSize)
        }
    var frameState by remember(decoderKey) { mutableStateOf<FrameState>(FrameState.Loading) }
    val playing by rememberUpdatedState(isPlaying)
    val startDecoder by rememberUpdatedState(shouldStartDecoder)

    LaunchedEffect(decoderKey) {
        // LazyRow can compose offscreen or while scrolling. Do not read the GIF
        // bytes, allocate a Codec, or decode frame 0 until this tile is actually
        // eligible to start. Once loaded, this effect is kept alive for scroll
        // changes and [playing] pauses the frame loop instead of destroying it.
        snapshotFlow { startDecoder }.first { it }

        val decoderLoaded =
            loadAndRunAnimationLoop(
                loadDecoder = {
                    withContext(ioDispatcher) {
                        runCatching { SkiaCodecDecoder.load(decoderKey.path) }
                            .onFailure {
                                logger.warn(it) { "Failed to decode animated image: ${decoderKey.path}" }
                            }.getOrNull()
                    }
                },
                isPlaying = { playing },
                awaitPlaying = { snapshotFlow { playing }.first { it } },
                onReady = { bitmap, size -> frameState = FrameState.Ready(bitmap, size) },
                onFailed = { frameState = FrameState.Failed },
            )

        if (!decoderLoaded) {
            frameState = FrameState.Failed
        }
    }

    when (val current = frameState) {
        FrameState.Loading -> LoadingIndicator()
        FrameState.Failed -> BrokenIcon(path.name)
        is FrameState.Ready -> {
            val displayResult =
                remember(current.srcSize, targetSizePx) {
                    smartImageDisplayStrategy.compute(
                        srcSize = current.srcSize,
                        dstSize = targetSizePx,
                    )
                }
            Image(
                bitmap = current.imageBitmap,
                contentDescription = path.name,
                contentScale = displayResult.contentScale,
                alignment = displayResult.alignment,
                modifier = modifier,
            )
        }
    }
}

private class SkiaCodecDecoder(
    private val codec: Codec,
) : FrameDecoder {
    private val framesInfo = codec.framesInfo

    override val frameCount: Int = codec.frameCount.coerceAtLeast(1)

    override val srcSize: Size =
        Size(codec.imageInfo.width.toFloat(), codec.imageInfo.height.toFloat())

    override fun frameDelayMs(index: Int): Int = frameDurationMs(framesInfo.getOrNull(index)?.duration)

    override fun newBuffer(): FrameBuffer = SkiaBitmapBuffer(Bitmap().apply { allocPixels(codec.imageInfo) })

    override suspend fun decodeFrame(
        into: FrameBuffer,
        index: Int,
    ): Boolean =
        withContext(ioDispatcher) {
            require(into is SkiaBitmapBuffer) { "Expected SkiaBitmapBuffer, got ${into::class}" }
            runCatching { codec.readPixels(into.bitmap, index) }
                .onFailure { logger.warn(it) { "Failed to decode frame $index" } }
                .isSuccess
        }

    override fun close() = codec.close()

    companion object {
        fun load(path: Path): SkiaCodecDecoder {
            val bytes = path.toFile().readBytes()
            return SkiaCodecDecoder(skiaCodecFromBytes(bytes))
        }
    }
}

private class SkiaBitmapBuffer(
    val bitmap: Bitmap,
) : FrameBuffer {
    override fun asImageBitmap(): ImageBitmap = bitmap.asComposeImageBitmap()

    override fun close() = bitmap.close()
}

@Composable
private fun LoadingIndicator() {
    val reducedMotion = LocalSearchShelfReducedMotion.current
    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (reducedMotion) {
            Box(
                modifier =
                    Modifier
                        .size(gigantic)
                        .border(tiny, MaterialTheme.colorScheme.primary, CircleShape),
            )
        } else {
            CircularProgressIndicator(
                modifier = Modifier.size(gigantic),
                strokeWidth = tiny,
            )
        }
    }
}

@Composable
private fun BrokenIcon(name: String) {
    Icon(
        imageVector = MaterialSymbols.Rounded.Broken_image,
        contentDescription = name,
        modifier = Modifier.size(gigantic),
        tint = MaterialTheme.colorScheme.onBackground,
    )
}

package com.destroyedteam.nemessixpaste.ui.paste.side

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.isFunctionPressed
import androidx.compose.ui.input.pointer.isShiftPressed
import io.github.oshai.kotlinlogging.KotlinLogging
import java.awt.event.MouseEvent

/** Opt-in receiver-only diagnostics. No body, filename, URL, title, coordinates or global keys. */
internal enum class ShelfGestureStage {
    CONFIG,
    POINTER_PRESS,
    POINTER_RELEASE,
    GESTURE_PRESS,
    PRESS_RELEASED,
    PRESS_CANCELLED,
    DOUBLE_TAP,
    SINGLE_TAP,
    RECOGNIZER_CANCELLED,
}

internal data class ShelfGestureTraceSample(
    val stage: ShelfGestureStage,
    val cardToken: Long,
    val composeUptimeMillis: Long? = null,
    val awtWhenMillis: Long? = null,
    val awtClickCount: Int? = null,
    val awtButton: Int? = null,
    val awtModifiersEx: Int? = null,
    val composeShift: Boolean? = null,
    val composeFunction: Boolean? = null,
    val effectiveDoubleTapMinMillis: Long? = null,
    val effectiveDoubleTapTimeoutMillis: Long? = null,
)

/** At most 128 samples and log records per explicit QA process, even when left running. */
@OptIn(ExperimentalComposeUiApi::class)
internal class ShelfGestureTraceRecorder(
    private val sink: (ShelfGestureTraceSample) -> Unit = {},
) {
    private val samples = ArrayList<ShelfGestureTraceSample>(MAX_SAMPLES)
    private var nextToken = 0L
    private var dropped = 0

    @Synchronized
    fun nextCardToken(): Long = ++nextToken

    fun record(sample: ShelfGestureTraceSample): Boolean {
        val accepted =
            synchronized(this) {
                if (samples.size == MAX_SAMPLES) {
                    if (dropped < Int.MAX_VALUE) dropped++
                    false
                } else {
                    samples.add(sample)
                    true
                }
            }
        // A diagnostic sink failure must not change recognition, cancellation or paste behavior.
        if (accepted) runCatching { sink(sample) }
        return accepted
    }

    fun recordStage(
        stage: ShelfGestureStage,
        cardToken: Long,
    ) {
        record(ShelfGestureTraceSample(stage, cardToken))
    }

    fun recordPointer(
        stage: ShelfGestureStage,
        cardToken: Long,
        event: PointerEvent,
    ) {
        val native = event.nativeEvent as? MouseEvent
        record(
            ShelfGestureTraceSample(
                stage = stage,
                cardToken = cardToken,
                composeUptimeMillis = event.changes.minOfOrNull { it.uptimeMillis },
                awtWhenMillis = native?.getWhen(),
                awtClickCount = native?.clickCount,
                awtButton = native?.button,
                awtModifiersEx = native?.modifiersEx,
                composeShift = event.keyboardModifiers.isShiftPressed,
                composeFunction = event.keyboardModifiers.isFunctionPressed,
            ),
        )
    }

    @Synchronized
    fun snapshot(): List<ShelfGestureTraceSample> = samples.toList()

    @Synchronized
    fun droppedCount(): Int = dropped

    companion object {
        const val MAX_SAMPLES = 128
    }
}

internal fun shelfGestureTraceEnabled(value: String?): Boolean = value == "true"

internal object ShelfGestureDiagnostics {
    val recorder: ShelfGestureTraceRecorder? by lazy {
        if (shelfGestureTraceEnabled(System.getProperty("nemessixpaste.qa.shelfGestureTrace"))) {
            val logger = KotlinLogging.logger("ShelfGestureReceiverQA")
            ShelfGestureTraceRecorder { sample -> logger.info { sample.toString() } }
        } else {
            null
        }
    }
}

package com.destroyedteam.nemessixpaste.listener

import com.github.kwhat.jnativehook.NativeInputEvent
import io.github.oshai.kotlinlogging.KotlinLogging
import java.lang.reflect.Field
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Marks a JNativeHook event as non-propagating on platforms whose native hook
 * supports it (macOS and Windows in JNativeHook 2.2.x).
 *
 * JNativeHook intentionally keeps this compatibility flag private because X11
 * cannot implement it.  Its own consuming-events contract exposes the flag via
 * reflection, and the native dispatcher reads it immediately after the synchronous
 * Java listener returns.
 */
fun interface NativeInputEventSuppressor {
    fun suppress(event: NativeInputEvent): Boolean
}

object ReflectiveNativeInputEventSuppressor : NativeInputEventSuppressor {
    private val logger = KotlinLogging.logger {}
    private val failureLogged = AtomicBoolean(false)

    private val reservedField: Field? =
        runCatching {
            NativeInputEvent::class.java
                .getDeclaredField("reserved")
                .apply { isAccessible = true }
        }.onFailure(::logFailureOnce).getOrNull()

    override fun suppress(event: NativeInputEvent): Boolean {
        val field = reservedField ?: return false
        return runCatching {
            field.setShort(event, CONSUME_EVENT_FLAG)
            true
        }.onFailure(::logFailureOnce).getOrDefault(false)
    }

    private fun logFailureOnce(error: Throwable) {
        if (failureLogged.compareAndSet(false, true)) {
            logger.error(error) { "Unable to suppress an exclusive global shortcut" }
        }
    }

    private const val CONSUME_EVENT_FLAG: Short = 0x01
}

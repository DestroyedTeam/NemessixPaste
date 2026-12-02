@file:Suppress("FunctionName")

package com.destroyedteam.nemessixpaste.platform.linux.portal

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import io.github.oshai.kotlinlogging.KotlinLogging
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

/** Private session-bus connection and GLib context; never pumps or blocks the AWT thread. */
internal class GioSessionBus(
    private val destination: String = DESTINATION,
) : AutoCloseable {
    private val logger = KotlinLogging.logger {}
    private val gio = Native.load("gio-2.0", Gio::class.java)
    private val glib = Native.load("glib-2.0", Glib::class.java)
    private val objects = Native.load("gobject-2.0", Objects::class.java)
    private val tasks = ConcurrentLinkedQueue<() -> Unit>()
    private val pending = ConcurrentHashMap<String, CompletableFuture<Map<String, Any?>>>()
    private val ready = CompletableFuture<String>()
    val disconnected = CompletableFuture<Unit>()
    private val contextLock = Any()
    private var context: Pointer? = null
    private var connection: Pointer? = null
    private val subscriptions = mutableListOf<Int>()
    private val callbacks = mutableListOf<SignalCallback>()

    @Volatile private var stopped = false

    private val thread =
        Thread({ run() }, "NemessixPaste-portal").apply {
            isDaemon = true
            start()
        }
    val uniqueName: String =
        try {
            ready.get(10, TimeUnit.SECONDS)
        } catch (e: Exception) {
            close()
            throw e
        }

    private fun checked(block: (PointerByReference) -> Pointer?): Pointer {
        val error = PointerByReference()
        val result = block(error)
        val message = error.value?.let { it.getPointer(8)?.getString(0, "UTF-8") }
        error.value?.let(glib::g_error_free)
        return result ?: throw IllegalStateException(message ?: "Desktop portal call failed")
    }

    private fun run() {
        val ctx = glib.g_main_context_new()
        synchronized(contextLock) { context = ctx }
        glib.g_main_context_push_thread_default(ctx)
        try {
            val address = checked { gio.g_dbus_address_get_for_bus_sync(2, null, it) }
            try {
                connection =
                    checked { gio.g_dbus_connection_new_for_address_sync(address.getString(0), 9, null, null, it) }
            } finally {
                glib.g_free(address)
            }
            gio.g_dbus_connection_set_exit_on_close(connection!!, 0)
            subscribeOnThread("org.freedesktop.DBus", "NameOwnerChanged", "org.freedesktop.DBus") { _, values ->
                if (values.firstOrNull() == destination && (values.getOrNull(1) as? String).orEmpty().isNotEmpty()) {
                    // A restarted portal loses all sessions even though the session bus
                    // itself is still connected. Surface this loss and allow a retry.
                    stopped = true
                }
            }
            subscribeOnThread("org.freedesktop.portal.Request", "Response") { path, values ->
                val promise = pending.remove(path) ?: return@subscribeOnThread
                val response = (values.firstOrNull() as? Number)?.toInt()
                @Suppress("UNCHECKED_CAST")
                if (response == 0) {
                    promise.complete(values.getOrNull(1) as? Map<String, Any?> ?: emptyMap())
                } else {
                    promise.completeExceptionally(
                        PortalDeniedException(
                            response,
                            values.getOrNull(1) as? Map<String, Any?> ?: emptyMap(),
                        ),
                    )
                }
            }
            ready.complete(gio.g_dbus_connection_get_unique_name(connection!!))
            while (!stopped && gio.g_dbus_connection_is_closed(connection!!) == 0) {
                while (true) (tasks.poll() ?: break).invoke()
                if (!stopped) glib.g_main_context_iteration(ctx, 1)
            }
        } catch (e: Throwable) {
            ready.completeExceptionally(e)
            logger.warn(e) { "Desktop portal connection stopped" }
        } finally {
            stopped = true
            disconnected.complete(Unit)
            pending.values.forEach { it.completeExceptionally(IllegalStateException("Desktop portal disconnected")) }
            pending.clear()
            connection?.let { bus ->
                subscriptions.forEach { gio.g_dbus_connection_signal_unsubscribe(bus, it) }
                val error = PointerByReference()
                gio.g_dbus_connection_close_sync(bus, null, error)
                error.value?.let(glib::g_error_free)
                objects.g_object_unref(bus)
            }
            connection = null
            // Run rejected tasks so their callers fail instead of waiting indefinitely.
            while (true) (tasks.poll() ?: break).invoke()
            glib.g_main_context_pop_thread_default(ctx)
            synchronized(contextLock) {
                context = null
                glib.g_main_context_unref(ctx)
            }
        }
    }

    private fun <T> submit(block: () -> T): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        val task = {
            if (stopped) {
                result.completeExceptionally(IllegalStateException("Desktop portal is closed"))
            } else {
                runCatching(block).fold(result::complete, result::completeExceptionally)
            }
            Unit
        }
        synchronized(contextLock) {
            if (stopped) {
                task()
            } else {
                tasks.add(task)
                context?.let(glib::g_main_context_wakeup)
            }
        }
        return result
    }

    fun call(
        iface: String,
        method: String,
        parameters: String,
        path: String = ROOT,
        destination: String = this.destination,
    ): CompletableFuture<List<Any?>> =
        submit {
            val input = checked { glib.g_variant_parse(null, parameters, null, null, it) }
            try {
                val output =
                    checked {
                        gio.g_dbus_connection_call_sync(
                            connection!!,
                            destination,
                            path,
                            iface,
                            method,
                            input,
                            null,
                            0,
                            3000,
                            null,
                            it,
                        )
                    }
                try {
                    @Suppress("UNCHECKED_CAST")
                    (decode(output) as? List<Any?>).orEmpty()
                } finally {
                    glib.g_variant_unref(output)
                }
            } finally {
                glib.g_variant_unref(input)
            }
        }

    /** Must precede any portal method: otherwise the peer's empty ID is cached. */
    fun registerHostApp(appId: String): CompletableFuture<List<Any?>> =
        call("org.freedesktop.host.portal.Registry", "Register", "(${variantString(appId)}, @a{sv} {})")
            .exceptionally { error ->
                // Older portals and sandboxed launchers derive identity themselves.
                // Do not hide other errors (including malformed IDs).
                val message = (error.cause ?: error).message.orEmpty()
                if (message.contains("UnknownMethod") ||
                    message.contains("UnknownInterface") ||
                    message.contains("already registered") ||
                    message.contains("sandboxed")
                ) {
                    logger.debug { "Portal host registry unavailable; using launcher identity" }
                    emptyList()
                } else {
                    throw error
                }
            }

    fun request(
        iface: String,
        method: String,
        parameters: (String) -> String,
    ): CompletableFuture<Map<String, Any?>> {
        val token = "np_" + UUID.randomUUID().toString().replace("-", "")
        val path = "$ROOT/request/${uniqueName.removePrefix(":").replace('.', '_')}/$token"
        val response = CompletableFuture<Map<String, Any?>>()
        pending[path] = response
        call(iface, method, parameters(token)).whenComplete { value, error ->
            if (error != null) {
                response.completeExceptionally(error)
            } else if (value.firstOrNull() !=
                path
            ) {
                response.completeExceptionally(IllegalStateException("Unexpected portal request identity"))
            }
        }
        response.whenComplete { _, _ ->
            pending.remove(path)
            if (response.isCancelled) call("org.freedesktop.portal.Request", "Close", "()", path)
        }
        return response
    }

    fun subscribe(
        iface: String,
        member: String,
        arg0: String? = null,
        callback: (String, List<Any?>) -> Unit,
    ): CompletableFuture<Int> = submit { subscribeOnThread(iface, member, arg0 = arg0, callback = callback) }

    private fun subscribeOnThread(
        iface: String,
        member: String,
        sender: String = DESTINATION,
        arg0: String? = null,
        callback: (String, List<Any?>) -> Unit,
    ): Int {
        val native =
            SignalCallback { _, _, path, _, _, parameters, _ ->
                runCatching {
                    @Suppress("UNCHECKED_CAST")
                    callback(path, decode(parameters) as List<Any?>)
                }.onFailure { logger.warn(it) { "Invalid desktop portal signal" } }
            }
        callbacks.add(native) // Strong reference until unsubscribe on the same dispatch thread.
        return gio
            .g_dbus_connection_signal_subscribe(
                connection!!,
                sender,
                iface,
                member,
                null,
                arg0,
                0,
                native,
                null,
                null,
            ).also(subscriptions::add)
    }

    private fun decode(
        value: Pointer,
        depth: Int = 0,
    ): Any? {
        require(depth < 12) { "Portal value too deeply nested" }
        val type = glib.g_variant_get_type_string(value)

        fun child(index: Long): Any? {
            val part = glib.g_variant_get_child_value(value, index)
            return try {
                decode(part, depth + 1)
            } finally {
                glib.g_variant_unref(part)
            }
        }
        return when (type) {
            "s", "o", "g" -> glib.g_variant_get_string(value, null).getString(0, "UTF-8")
            "i" -> glib.g_variant_get_int32(value)
            "x" -> glib.g_variant_get_int64(value)
            "u" -> glib.g_variant_get_uint32(value).toLong() and 0xffffffffL
            "t" -> glib.g_variant_get_uint64(value)
            "d" -> glib.g_variant_get_double(value)
            "y" -> glib.g_variant_get_byte(value).toInt() and 0xff
            "b" -> glib.g_variant_get_boolean(value) != 0
            "v" -> {
                val unboxed = glib.g_variant_get_variant(value)
                try {
                    decode(unboxed, depth + 1)
                } finally {
                    glib.g_variant_unref(unboxed)
                }
            }
            else -> {
                require(
                    type.startsWith("a") || type.startsWith("(") || type.startsWith("{"),
                ) { "Unsupported portal value $type" }
                val count = glib.g_variant_n_children(value)
                require(count <= 1024) { "Portal array too large" }
                val children = (0 until count).map(::child)
                if (type.startsWith("a{")) {
                    children.associate { entry ->
                        val pair = entry as List<*>
                        pair[0].toString() to pair[1]
                    }
                } else {
                    children
                }
            }
        }
    }

    override fun close() {
        stopped = true
        synchronized(contextLock) { context?.let(glib::g_main_context_wakeup) }
        if (Thread.currentThread() != thread) thread.join(4000)
    }

    companion object {
        const val ROOT = "/org/freedesktop/portal/desktop"
        const val DESTINATION = "org.freedesktop.portal.Desktop"
        const val SHORTCUTS = "org.freedesktop.portal.GlobalShortcuts"
    }
}

internal class PortalDeniedException(
    val response: Int?,
    val results: Map<String, Any?> = emptyMap(),
) : IllegalStateException("Desktop portal authorization response: $response")

internal fun variantString(value: String): String =
    "'" +
        value
            .replace(
                "\\",
                "\\\\",
            ).replace("'", "\\'")
            .replace("\n", "\\n")
            .replace("\r", "\\r")
            .replace("\t", "\\t") +
        "'"

private fun interface SignalCallback : Callback {
    fun invoke(
        connection: Pointer,
        sender: String,
        path: String,
        iface: String,
        signal: String,
        parameters: Pointer,
        data: Pointer?,
    )
}

private interface Gio : Library {
    fun g_dbus_address_get_for_bus_sync(
        type: Int,
        cancellable: Pointer?,
        error: PointerByReference,
    ): Pointer?

    fun g_dbus_connection_new_for_address_sync(
        address: String,
        flags: Int,
        observer: Pointer?,
        cancellable: Pointer?,
        error: PointerByReference,
    ): Pointer?

    fun g_dbus_connection_get_unique_name(connection: Pointer): String

    fun g_dbus_connection_set_exit_on_close(
        connection: Pointer,
        exit: Int,
    )

    fun g_dbus_connection_is_closed(connection: Pointer): Int

    fun g_dbus_connection_close_sync(
        connection: Pointer,
        cancellable: Pointer?,
        error: PointerByReference,
    ): Int

    fun g_dbus_connection_call_sync(
        connection: Pointer,
        destination: String,
        path: String,
        iface: String,
        method: String,
        parameters: Pointer,
        replyType: Pointer?,
        flags: Int,
        timeout: Int,
        cancellable: Pointer?,
        error: PointerByReference,
    ): Pointer?

    fun g_dbus_connection_signal_subscribe(
        connection: Pointer,
        sender: String,
        iface: String,
        member: String,
        path: String?,
        arg0: String?,
        flags: Int,
        callback: SignalCallback,
        data: Pointer?,
        destroy: Pointer?,
    ): Int

    fun g_dbus_connection_signal_unsubscribe(
        connection: Pointer,
        id: Int,
    )
}

private interface Glib : Library {
    fun g_main_context_new(): Pointer

    fun g_main_context_unref(context: Pointer)

    fun g_main_context_push_thread_default(context: Pointer)

    fun g_main_context_pop_thread_default(context: Pointer)

    fun g_main_context_iteration(
        context: Pointer,
        mayBlock: Int,
    ): Int

    fun g_main_context_wakeup(context: Pointer)

    fun g_variant_parse(
        type: Pointer?,
        text: String,
        limit: Pointer?,
        end: Pointer?,
        error: PointerByReference,
    ): Pointer?

    fun g_variant_get_type_string(value: Pointer): String

    fun g_variant_get_child_value(
        value: Pointer,
        index: Long,
    ): Pointer

    fun g_variant_n_children(value: Pointer): Long

    fun g_variant_get_string(
        value: Pointer,
        length: Pointer?,
    ): Pointer

    fun g_variant_get_int32(value: Pointer): Int

    fun g_variant_get_int64(value: Pointer): Long

    fun g_variant_get_uint32(value: Pointer): Int

    fun g_variant_get_uint64(value: Pointer): Long

    fun g_variant_get_double(value: Pointer): Double

    fun g_variant_get_byte(value: Pointer): Byte

    fun g_variant_get_boolean(value: Pointer): Int

    fun g_variant_get_variant(value: Pointer): Pointer

    fun g_variant_unref(value: Pointer)

    fun g_free(value: Pointer)

    fun g_error_free(error: Pointer)
}

private interface Objects : Library {
    fun g_object_unref(value: Pointer)
}

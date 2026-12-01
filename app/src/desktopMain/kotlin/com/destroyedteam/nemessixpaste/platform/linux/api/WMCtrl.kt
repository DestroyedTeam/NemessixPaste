package com.destroyedteam.nemessixpaste.platform.linux.api

import com.destroyedteam.nemessixpaste.platform.linux.api.X11Api.Companion.INSTANCE
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.platform.unix.X11
import com.sun.jna.platform.unix.X11.Atom
import com.sun.jna.platform.unix.X11.AtomByReference
import com.sun.jna.platform.unix.X11.XClientMessageEvent
import com.sun.jna.platform.unix.X11.XEvent
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.NativeLongByReference
import com.sun.jna.ptr.PointerByReference
import io.github.oshai.kotlinlogging.KotlinLogging
import java.awt.image.BufferedImage

object WMCtrl {

    private const val MAX_PROPERTY_VALUE_LEN: Long = 8 * 1024 * 1024

    private val logger = KotlinLogging.logger {}

    fun findWindowByTitle(
        display: X11.Display,
        rootWindow: X11.Window,
        title: String,
    ): X11.Window? {
        // Check EWMH _NET_CLIENT_LIST first so reparenting X11 window managers
        // (i3, Openbox, XFWM4, KWin, Mutter X11) find our top-level windows reliably.
        findWindowInClientList(display, rootWindow, title)?.let { return it }

        val x11 = INSTANCE

        val windowRef = X11.WindowByReference()
        val parentRef = X11.WindowByReference()
        val childrenRef = PointerByReference()
        val childCountRef = IntByReference()

        x11.XQueryTree(display, rootWindow, windowRef, parentRef, childrenRef, childCountRef)
        val children = childrenRef.value ?: return null

        val childrenCount = childCountRef.value
        if (childrenCount == 0) {
            free(children)
            return null
        }

        try {
            val ids = readNativeLongArray(children, childrenCount)
            return findWindowInIds(display, ids, title)
        } finally {
            free(children)
        }
    }

    private fun findWindowInClientList(
        display: X11.Display,
        rootWindow: X11.Window,
        title: String,
    ): X11.Window? {
        val sizeRef = NativeLongByReference()
        val prop = getProperty(display, rootWindow, X11.XA_WINDOW, "_NET_CLIENT_LIST", sizeRef) ?: return null
        return try {
            val count = (sizeRef.value.toLong() / Native.LONG_SIZE).toInt()
            if (count <= 0) return null
            findWindowInIds(display, readNativeLongArray(prop, count), title)
        } finally {
            free(prop)
        }
    }

    private fun readNativeLongArray(
        pointer: Pointer,
        count: Int,
    ): LongArray =
        when (Native.LONG_SIZE) {
            java.lang.Long.BYTES -> pointer.getLongArray(0, count)
            Integer.BYTES -> {
                val intIds = pointer.getIntArray(0, count)
                LongArray(intIds.size) { i -> intIds[i].toLong() }
            }
            else -> throw IllegalStateException("Unexpected size for Native.LONG_SIZE" + Native.LONG_SIZE)
        }

    private fun findWindowInIds(
        display: X11.Display,
        ids: LongArray,
        title: String,
    ): X11.Window? {
        for (id in ids) {
            if (id == 0L) {
                continue
            }
            val window = X11.Window(id)

            val namePtr = PointerByReference()
            if (INSTANCE.XFetchName(display, window, namePtr) != 0 && namePtr.value != null) {
                val name = namePtr.value.getString(0)
                free(namePtr.value)
                if (title == name) {
                    return window
                }
            } else {
                free(namePtr.value)
            }
        }
        return null
    }

    fun switchDesktop(
        display: X11.Display,
        target: Long,
    ): Boolean {
        if (target < 0) {
            logger.error { "Invalid desktop ID." }
            return false
        }
        if (clientMsg(
                display,
                INSTANCE.XDefaultRootWindow(display),
                "_NET_CURRENT_DESKTOP",
                data0 = NativeLong(target),
            )
        ) {
            INSTANCE.XFlush(display)
            return true
        }
        return false
    }

    fun windowToDesktop(
        display: X11.Display,
        win: X11.Window,
    ): Boolean = windowToDesktop(display, win, -1)

    private fun windowToDesktop(
        display: X11.Display,
        win: X11.Window,
        desktop: Int = -1,
    ): Boolean {
        var currentDesktop = desktop
        if (currentDesktop < 0) {
            currentDesktop = getCurrentDesktop(display)
            if (currentDesktop < 0) {
                logger.error {
                    "Cannot get current desktop properties. (_NET_CURRENT_DESKTOP or _WIN_WORKSPACE property)"
                }
                return false
            }
        }

        return clientMsg(display, win, "_NET_WM_DESKTOP", data0 = NativeLong(currentDesktop.toLong()))
    }

    private fun getCurrentDesktop(display: X11.Display): Int {
        val root: X11.Window = INSTANCE.XDefaultRootWindow(display)
        var curDesktop: Int?
        if ((
                getPropertyAsInt(
                    display,
                    root,
                    "_NET_CURRENT_DESKTOP",
                ).also { curDesktop = it }
            ) == null
        ) {
            if ((
                    getPropertyAsInt(
                        display,
                        root,
                        "_WIN_WORKSPACE",
                    ).also { curDesktop = it }
                ) == null
            ) {
                logger.error {
                    "Cannot get current desktop properties. (_NET_CURRENT_DESKTOP or _WIN_WORKSPACE property)"
                }
            }
        }

        return curDesktop ?: -1
    }

    fun activeWindow(
        display: X11.Display,
        win: X11.Window,
        source: NativeLong,
        xServerTime: NativeLong,
    ): Boolean {
        INSTANCE.XMapRaised(display, win)

        INSTANCE.XFlush(display)

        clientMsg(
            display,
            win,
            "_NET_ACTIVE_WINDOW",
            data0 = source, // NativeLong(2),
            data1 = xServerTime, // xServerTime?.let { NativeLong(it) } ?: NativeLong(X11.CurrentTime.toLong()),
        )

        INSTANCE.XFlush(display)

        return true
    }

    fun iconifyWindow(
        display: X11.Display?,
        win: X11.Window?,
    ): Boolean = X11Ext.INSTANCE.XIconifyWindow(display, win, INSTANCE.XDefaultScreen(display)) == 1

    fun closeWindow(
        display: X11.Display?,
        win: X11.Window?,
    ): Boolean = clientMsg(display, win, "_NET_CLOSE_WINDOW")

    fun getWindowIconName(
        display: X11.Display,
        win: X11.Window,
    ): String? {
        val iconNameReturn = PointerByReference()

        if (X11Ext.INSTANCE.XGetIconName(display, win, iconNameReturn) == 0) {
            return null
        }

        val namePointer = iconNameReturn.value ?: return null
        val name = getString(namePointer)
        free(namePointer)
        return name
    }

    fun getActiveWindowInstanceAndClass(display: X11.Display): Pair<String?, String?>? {
        return getActiveWindow(display)?.let {
            return getWindowClass(display, it)
        }
    }

    internal fun parseWmClassBytes(bytes: ByteArray): Pair<String, String>? {
        if (bytes.isEmpty()) return null
        val firstNul = bytes.indexOf(0.toByte())
        if (firstNul < 0) {
            val single = bytes.decodeToString()
            return if (single.isEmpty()) null else Pair(single, single)
        }
        val instanceName = bytes.copyOfRange(0, firstNul).decodeToString()
        val classStart = firstNul + 1
        val className =
            if (classStart < bytes.size) {
                val secondNul = bytes.indexOfFrom(0.toByte(), classStart)
                val classEnd = if (secondNul >= 0) secondNul else bytes.size
                bytes.copyOfRange(classStart, classEnd).decodeToString()
            } else {
                instanceName
            }
        if (instanceName.isEmpty() && className.isEmpty()) return null
        return Pair(instanceName, className.ifEmpty { instanceName })
    }

    private fun ByteArray.indexOfFrom(
        target: Byte,
        startIndex: Int,
    ): Int {
        for (i in startIndex until size) {
            if (this[i] == target) return i
        }
        return -1
    }

    fun getWindowClass(
        display: X11.Display,
        win: X11.Window,
    ): Pair<String, String>? {
        val size = NativeLongByReference()
        val pointer =
            getProperty(
                display,
                win,
                X11.XA_STRING,
                "WM_CLASS",
                size,
            ) ?: return null
        return try {
            val byteLen =
                size.value
                    .toLong()
                    .coerceAtMost(4096L)
                    .toInt()
            if (byteLen <= 0) return null
            parseWmClassBytes(pointer.getByteArray(0, byteLen))
        } finally {
            free(pointer)
        }
    }

    fun getActiveWindowId(display: X11.Display): Long =
        getActiveWindow(display)?.let {
            getWindowId(it)
        } ?: -1

    private fun getWindowId(win: X11.Window): Long = win.toLong()

    fun getActiveWindowPid(display: X11.Display): Int =
        getActiveWindow(display)?.let {
            getWindowPid(display, it)
        } ?: -1

    private fun getWindowPid(
        display: X11.Display,
        win: X11.Window,
    ): Int =
        getPropertyAsInt(
            display,
            win,
            "_NET_WM_PID",
        ) ?: -1

    fun getProperty(
        display: X11.Display,
        win: X11.Window,
        xaPropType: Atom,
        propName: String?,
    ): Pointer? = getProperty(display, win, xaPropType, propName, null)

    fun getActiveWindow(display: X11.Display): X11.Window? =
        getPropertyAsWindow(
            display,
            INSTANCE.XDefaultRootWindow(display),
        )

    fun getPropertyAsIcon(
        display: X11.Display,
        window: X11.Window,
    ): BufferedImage? {
        val sizeRef = NativeLongByReference()
        val prop =
            getProperty(
                display,
                window,
                X11.XA_CARDINAL,
                "_NET_WM_ICON",
                sizeRef,
            ) ?: return null
        return try {
            val longSize = Native.LONG_SIZE.toLong()
            val byteSize = sizeRef.value.toLong()
            if (byteSize < longSize * 2) return null
            val width = prop.getNativeLong(0).toLong().toInt()
            val height = prop.getNativeLong(longSize).toLong().toInt()
            if (width !in 1..1024 || height !in 1..1024) return null
            val numPixels = width.toLong() * height.toLong()
            if (byteSize < (2L + numPixels) * longSize) return null

            val buffer = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
            var offset = longSize * 2
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val argb = prop.getNativeLong(offset).toLong().toInt()
                    buffer.setRGB(x, y, argb)
                    offset += longSize
                }
            }
            buffer
        } finally {
            free(prop)
        }
    }

    private fun getPropertyAsWindow(
        display: X11.Display,
        window: X11.Window,
    ): X11.Window? =
        getPropertyAs(
            display,
            window,
            X11.XA_WINDOW,
            "_NET_ACTIVE_WINDOW",
        ) { pointer ->
            X11.Window(pointer.getLong(0))
        }

    private fun getPropertyAsInt(
        display: X11.Display,
        window: X11.Window,
        propName: String,
    ): Int? =
        getPropertyAs(
            display,
            window,
            X11.XA_CARDINAL,
            propName,
        ) { pointer ->
            pointer.getInt(0)
        }

    private fun <T> getPropertyAs(
        display: X11.Display,
        window: X11.Window,
        xaPropType: Atom,
        propName: String,
        convertTo: (Pointer) -> T,
    ): T? =
        getProperty(
            display,
            window,
            xaPropType,
            propName,
            null,
        )?.let { pointer ->
            val result = convertTo(pointer)
            free(pointer)
            result
        }

    fun getProperty(
        display: X11.Display,
        window: X11.Window,
        xaPropType: Atom,
        propName: String?,
        size: NativeLongByReference?,
    ): Pointer? {
        val xaRetType = AtomByReference()
        val retFormat = IntByReference()
        val retNitems = NativeLongByReference()
        val retBytesAfter = NativeLongByReference()
        val retProp = PointerByReference()

        val xaPropName = INSTANCE.XInternAtom(display, propName, false)

        /*
         * MAX_PROPERTY_VALUE_LEN / 4 explanation (XGetWindowProperty manpage):
         *
         * long_length = Specifies the length in 32-bit multiples of the data to
         * be retrieved.
         *
         * NOTE: see
         * http://mail.gnome.org/archives/wm-spec-list/2003-March/msg00067.html
         * In particular:
         *
         * When the X window system was ported to 64-bit architectures, a rather
         * peculiar design decision was made, 32-bit quantities such as Window
         * IDs, atoms, etc, were kept as longs in the client side APIs, even
         * when long was changed to 64 bit.
         */
        if (INSTANCE.XGetWindowProperty(
                display,
                window,
                xaPropName,
                NativeLong(0),
                NativeLong(MAX_PROPERTY_VALUE_LEN / 4),
                false,
                xaPropType,
                xaRetType,
                retFormat,
                retNitems,
                retBytesAfter,
                retProp,
            ) != X11.Success
        ) {
            logger.error { "Cannot get $propName property." }
            return null
        }

        if ((xaRetType.value == null) ||
            (
                xaRetType.value.toLong() !=
                    xaPropType
                        .toLong()
            )
        ) {
            if (xaRetType.value == null || xaRetType.value.toLong() == 0L) {
                logger.debug { "Property $propName absent on window." }
            } else {
                logger.debug { "Unexpected type ${xaRetType.value.toLong()} for $propName property." }
            }
            free(retProp.value)
            return null
        }

        if (size != null) {
            var tmp_size = (
                (retFormat.value / 8) *
                    retNitems.value.toLong()
            )
            // Correct 64 Architecture implementation of 32 bit data
            if (retFormat.value == 32) {
                tmp_size *= (NativeLong.SIZE / 4).toLong()
            }
            size.value = NativeLong(tmp_size)
        }

        return retProp.value
    }

    private fun clientMsg(
        display: X11.Display?,
        win: X11.Window?,
        msg: String?,
        data0: NativeLong = NativeLong(2),
        data1: NativeLong = NativeLong(X11.CurrentTime.toLong()),
        data2: NativeLong = NativeLong(0),
        data3: NativeLong = NativeLong(0),
        data4: NativeLong = NativeLong(0),
    ): Boolean {
        val xclient = XClientMessageEvent()
        xclient.type = X11.ClientMessage
        xclient.serial = NativeLong(0)
        xclient.send_event = 1
        xclient.message_type = INSTANCE.XInternAtom(display, msg, false)
        xclient.window = win
        xclient.format = 32
        xclient.data.setType(Array<NativeLong>::class.java)
        xclient.data.l[0] = data0
        xclient.data.l[1] = data1
        xclient.data.l[2] = data2
        xclient.data.l[3] = data3
        xclient.data.l[4] = data4

        val event = XEvent()
        event.setTypedValue(xclient)

        val mask =
            NativeLong(
                (
                    X11.SubstructureRedirectMask
                        or X11.SubstructureNotifyMask
                ).toLong(),
            )

        return if (INSTANCE.XSendEvent(
                display,
                INSTANCE.XDefaultRootWindow(display),
                0,
                mask,
                event,
            ) != 0
        ) {
            INSTANCE.XFlush(display)
            true
        } else {
            logger.error { "Cannot send $msg event." }
            false
        }
    }

    private fun getString(pointer: Pointer): String = pointer.getString(0)

    private fun free(pointer: Pointer?) {
        if (pointer != null) {
            INSTANCE.XFree(pointer)
        }
    }
}

private interface X11Ext : Library {

    fun XGetIconName(
        display: X11.Display?,
        win: X11.Window?,
        icon_name_return: PointerByReference?,
    ): Int

    fun XIconifyWindow(
        display: X11.Display?,
        win: X11.Window?,
        screen: Int,
    ): Int

    fun XSetInputFocus(
        display: X11.Display,
        window: X11.Window,
        revertTo: Int,
        time: Int,
    ): Int

    companion object {
        val INSTANCE: X11Ext = Native.load("X11", X11Ext::class.java)
    }
}

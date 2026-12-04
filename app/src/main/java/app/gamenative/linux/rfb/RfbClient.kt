package app.gamenative.linux.rfb

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater
import timber.log.Timber

/**
 * A minimal RFB (VNC) client, enough to present one local X server.
 *
 * Only raw and copy-rectangle encodings are decoded: the server is a process on this
 * device, so the compressing encodings would trade CPU for bandwidth that costs nothing.
 * A full frame at 1280x800 is about 4MB over loopback, and only damaged rectangles are
 * sent after the first one.
 *
 * Not thread-safe for reads: [pumpUpdate] is expected to run on one thread. Writes are
 * synchronized, so input and resize requests may come from another.
 */
class RfbClient(
    private val host: String = "127.0.0.1",
    private val port: Int,
) {

    interface Observer {
        /** Pixels changed within this rectangle of the framebuffer. */
        fun onFramebufferUpdate(x: Int, y: Int, width: Int, height: Int)

        /** The desktop changed size; the framebuffer has been reallocated. */
        fun onResize(width: Int, height: Int)

        /**
         * Guest clipboard text. Classic ServerCutText is Latin-1; Extended Clipboard
         * PROVIDE delivers UTF-8 (already normalized to `\n` line endings).
         */
        fun onServerCutText(text: String) {}

        /**
         * Server REQUEST under Extended Clipboard: reply with [sendClipboardProvide]
         * when Android has text to share, otherwise ignore.
         */
        fun onClipboardRequest() {}

        /** Server PEEK: reply with [sendClipboardNotify] for current Android availability. */
        fun onClipboardPeek() {}
    }

    private lateinit var socket: Socket
    private lateinit var input: DataInputStream
    private lateinit var output: DataOutputStream
    private val writeLock = Any()

    var width = 0
        private set
    var height = 0
        private set

    /** The framebuffer, one opaque ARGB_8888 pixel per entry, row-major. */
    var pixels = IntArray(0)
        private set

    var desktopName = ""
        private set

    @Volatile
    var isConnected = false
        private set

    private var observer: Observer? = null

    /** Server Extended Clipboard flags from the last CAPS message (0 = classic only). */
    @Volatile
    private var serverClipboardFlags = 0

    /** Scratch for decoding a rectangle, grown as needed rather than per update. */
    private var rowBuffer = ByteArray(0)

    /** Reused LE view of [rowBuffer] for bulk Raw→ARGB conversion. */
    private var rowInts: java.nio.IntBuffer? = null

    /** Bytes of Raw payload decoded since the last metrics reset (for FPS HUD). */
    var rawBytesSinceReset = 0L
        private set

    /** Wall-ns spent in Raw decode since the last metrics reset. */
    var rawDecodeNsSinceReset = 0L
        private set

    fun resetRawMetrics() {
        rawBytesSinceReset = 0L
        rawDecodeNsSinceReset = 0L
    }

    /** True once the server has advertised Extended Clipboard CAPS. */
    val supportsExtendedClipboard: Boolean
        get() = serverClipboardFlags != 0

    fun connect(observer: Observer) {
        this.observer = observer
        // Resolved outside the apply block below, where `port` would otherwise mean the
        // socket's own port -- zero until it is connected.
        val address = InetSocketAddress(host, port)
        socket = Socket().apply {
            tcpNoDelay = true          // input latency matters more than packet efficiency
            connect(address, CONNECT_TIMEOUT_MS)
            soTimeout = READ_TIMEOUT_MS
        }
        input = DataInputStream(socket.getInputStream().buffered(256 * 1024))
        output = DataOutputStream(socket.getOutputStream().buffered())

        handshake()
        isConnected = true
        Timber.i("[RfbClient]: connected to %s:%d, %dx%d %s", host, port, width, height, desktopName)
    }

    private fun handshake() {
        val version = ByteArray(12).also { input.readFully(it) }.decodeToString().trim()
        // 3.8 is what TigerVNC speaks and the only version whose SecurityResult carries a
        // reason string, which makes failures diagnosable.
        output.write("RFB 003.008\n".toByteArray())
        output.flush()

        val types = ByteArray(input.readUnsignedByte()).also { input.readFully(it) }
        if (types.isEmpty()) throw IOException("Server rejected the connection during handshake")
        if (types.none { it.toInt() == SECURITY_NONE }) {
            throw IOException("Server requires authentication (offered ${types.joinToString()})")
        }
        output.writeByte(SECURITY_NONE)
        output.flush()

        val result = input.readInt()
        if (result != 0) throw IOException("Authentication failed: reason ${readString()}")

        output.writeByte(1)   // shared: do not disconnect other clients
        output.flush()

        width = input.readUnsignedShort()
        height = input.readUnsignedShort()
        readPixelFormat()
        desktopName = readString()
        allocate(width, height)

        setEncodings()
        Timber.i("[RfbClient]: server version %s", version)
    }

    /**
     * Asks for exactly the format the framebuffer already uses, rather than adapting to
     * whatever the server prefers: 32bpp true colour with red high and blue low is what an
     * Android ARGB_8888 bitmap wants, so decoding is a copy plus an alpha fill.
     */
    private fun readPixelFormat() {
        input.skipBytes(16)
        synchronized(writeLock) {
            output.writeByte(0)          // SetPixelFormat
            output.write(ByteArray(3))   // padding
            output.writeByte(32)         // bits per pixel
            output.writeByte(24)         // depth
            output.writeByte(0)          // little endian
            output.writeByte(1)          // true colour
            output.writeShort(255); output.writeShort(255); output.writeShort(255)
            output.writeByte(16); output.writeByte(8); output.writeByte(0)
            output.write(ByteArray(3))   // padding
            output.flush()
        }
    }

    private fun setEncodings() {
        // Extended Clipboard (0xC0A1E5CE) makes TigerVNC send CAPS/NOTIFY/PROVIDE instead of
        // classic Latin-1 ServerCutText — required for guest → Android paste.
        val encodings = intArrayOf(
            ENCODING_COPY_RECT,
            ENCODING_RAW,
            ENCODING_EXTENDED_DESKTOP_SIZE,
            ENCODING_DESKTOP_SIZE,
            ENCODING_EXTENDED_CLIPBOARD,
        )
        synchronized(writeLock) {
            output.writeByte(2)
            output.writeByte(0)
            output.writeShort(encodings.size)
            encodings.forEach { output.writeInt(it) }
            output.flush()
        }
    }

    private fun readString(): String {
        val length = input.readInt()
        if (length !in 0..MAX_STRING) throw IOException("Implausible string length $length")
        return ByteArray(length).also { input.readFully(it) }.decodeToString()
    }

    private fun allocate(width: Int, height: Int) {
        this.width = width
        this.height = height
        pixels = IntArray(width * height)
    }

    /** Asks for the whole screen, or only what changed since the last update. */
    fun requestUpdate(incremental: Boolean) {
        synchronized(writeLock) {
            output.writeByte(3)
            output.writeByte(if (incremental) 1 else 0)
            output.writeShort(0); output.writeShort(0)
            output.writeShort(width); output.writeShort(height)
            output.flush()
        }
    }

    /**
     * Reads one server message, decoding it into [pixels] and notifying the observer.
     *
     * Returns false when the read timed out with nothing pending, which is normal: the
     * server sends nothing while the screen is idle.
     */
    fun pumpUpdate(): Boolean {
        val type = try {
            input.readUnsignedByte()
        } catch (e: java.net.SocketTimeoutException) {
            return false
        }

        when (type) {
            MSG_FRAMEBUFFER_UPDATE -> readFramebufferUpdate()
            MSG_SET_COLOUR_MAP -> skipColourMap()
            MSG_BELL -> Unit
            MSG_SERVER_CUT_TEXT -> {
                input.skipBytes(3)
                // Extended Clipboard uses a negative signed length; abs(length) is the
                // payload size. Classic cut-text keeps a non-negative Latin-1 length.
                val length = input.readInt()
                if (length < 0) {
                    handleExtendedClipboard(-length)
                } else {
                    if (length > MAX_STRING) throw IOException("Implausible cut-text length $length")
                    val cut = String(ByteArray(length).also { input.readFully(it) }, Charsets.ISO_8859_1)
                    Timber.i("[RfbClient]: ServerCutText %d chars", cut.length)
                    observer?.onServerCutText(cut)
                }
            }
            else -> throw IOException("Unknown server message type $type")
        }
        return true
    }

    /**
     * Handles an Extended Clipboard payload of [payloadLen] bytes after the length field.
     * See https://github.com/rfbproto/rfbproto/blob/master/rfbproto.rst#extended-clipboard-pseudo-encoding
     */
    private fun handleExtendedClipboard(payloadLen: Int) {
        if (payloadLen < 4) throw IOException("Invalid extended clipboard message ($payloadLen)")
        if (payloadLen > MAX_STRING) {
            Timber.w("[RfbClient]: Extended clipboard too long (%d) — skipping", payloadLen)
            input.skipBytes(payloadLen)
            return
        }
        val flags = input.readInt()
        val action = flags and CLIPBOARD_ACTION_MASK
        val remaining = payloadLen - 4

        when {
            action and CLIPBOARD_CAPS != 0 -> {
                var formatCount = 0
                for (i in 0 until 16) {
                    if (flags and (1 shl i) != 0) formatCount++
                }
                val expected = 4 * formatCount
                if (remaining < expected) {
                    throw IOException("Invalid extended clipboard CAPS (need $expected, have $remaining)")
                }
                // Sizes are ignored; we advertise 0 so the server always NOTIFYs.
                input.skipBytes(remaining)
                serverClipboardFlags = flags
                Timber.i("[RfbClient]: Extended Clipboard CAPS 0x%08x", flags)
                sendClipboardCaps()
            }
            action == CLIPBOARD_PROVIDE -> {
                val compressed = ByteArray(remaining).also { input.readFully(it) }
                val text = decodeClipboardProvide(flags, compressed)
                if (text != null) {
                    Timber.i("[RfbClient]: Extended Clipboard PROVIDE %d chars", text.length)
                    observer?.onServerCutText(text)
                } else {
                    Timber.w("[RfbClient]: Extended Clipboard PROVIDE had no text")
                }
            }
            action == CLIPBOARD_NOTIFY -> {
                Timber.i("[RfbClient]: Extended Clipboard NOTIFY 0x%08x", flags)
                if (flags and CLIPBOARD_TEXT != 0) {
                    sendClipboardRequest()
                }
            }
            action == CLIPBOARD_REQUEST -> {
                Timber.i("[RfbClient]: Extended Clipboard REQUEST 0x%08x", flags)
                if (flags and CLIPBOARD_TEXT != 0) {
                    observer?.onClipboardRequest()
                }
            }
            action == CLIPBOARD_PEEK -> {
                observer?.onClipboardPeek()
            }
            else -> {
                Timber.w("[RfbClient]: Unknown extended clipboard action 0x%08x — skipping %d", action, remaining)
                if (remaining > 0) input.skipBytes(remaining)
            }
        }
    }

    private fun decodeClipboardProvide(flags: Int, compressed: ByteArray): String? {
        val inflated = inflate(compressed) ?: return null
        var offset = 0
        for (i in 0 until 16) {
            if (flags and (1 shl i) == 0) continue
            if (offset + 4 > inflated.size) return null
            val size = ByteBuffer.wrap(inflated, offset, 4).order(ByteOrder.BIG_ENDIAN).int
            offset += 4
            if (size < 0 || offset + size > inflated.size) return null
            if (i == 0) {
                // UTF-8 text must include a trailing NUL in the length.
                val usable = if (size > 0 && inflated[offset + size - 1] == 0.toByte()) size - 1 else size
                val text = String(inflated, offset, usable, Charsets.UTF_8)
                return text.replace("\r\n", "\n").replace("\r", "\n")
            }
            offset += size
        }
        return null
    }

    private fun inflate(compressed: ByteArray): ByteArray? {
        val inflater = Inflater()
        return try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream(compressed.size * 2)
            val buf = ByteArray(8 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0) {
                    if (inflater.needsInput()) break
                    if (inflater.needsDictionary()) return null
                } else {
                    out.write(buf, 0, n)
                }
            }
            out.toByteArray()
        } catch (e: DataFormatException) {
            Timber.w(e, "[RfbClient]: Extended clipboard zlib inflate failed")
            null
        } finally {
            inflater.end()
        }
    }

    /** Advertise our Extended Clipboard caps (text only; size 0 → notify-driven). */
    private fun sendClipboardCaps() {
        // One format bit (TEXT) → one size word.
        val sizes = intArrayOf(0)
        synchronized(writeLock) {
            output.writeByte(MSG_CLIENT_CUT_TEXT)
            output.write(ByteArray(3))
            output.writeInt(-(4 + 4 * sizes.size))
            output.writeInt(
                CLIPBOARD_TEXT or CLIPBOARD_REQUEST or CLIPBOARD_PEEK or
                    CLIPBOARD_NOTIFY or CLIPBOARD_PROVIDE or CLIPBOARD_CAPS,
            )
            sizes.forEach { output.writeInt(it) }
            output.flush()
        }
    }

    private fun sendClipboardRequest() {
        if (serverClipboardFlags and CLIPBOARD_REQUEST == 0) return
        synchronized(writeLock) {
            output.writeByte(MSG_CLIENT_CUT_TEXT)
            output.write(ByteArray(3))
            output.writeInt(-4)
            output.writeInt(CLIPBOARD_TEXT or CLIPBOARD_REQUEST)
            output.flush()
        }
    }

    /** Tell the server whether we currently have text (Extended Clipboard NOTIFY). */
    fun sendClipboardNotify(available: Boolean) {
        if (!isConnected) return
        if (serverClipboardFlags and CLIPBOARD_NOTIFY == 0) return
        synchronized(writeLock) {
            output.writeByte(MSG_CLIENT_CUT_TEXT)
            output.write(ByteArray(3))
            output.writeInt(-4)
            output.writeInt((if (available) CLIPBOARD_TEXT else 0) or CLIPBOARD_NOTIFY)
            output.flush()
        }
    }

    /**
     * Extended Clipboard PROVIDE of UTF-8 [text]. Used when the server REQUESTs after we
     * NOTIFYed, or for an unsolicited push when the server advertised a non-zero text size.
     */
    fun sendClipboardProvide(text: String) {
        if (!isConnected) return
        if (serverClipboardFlags and CLIPBOARD_PROVIDE == 0) return
        val crlf = text.replace("\r\n", "\n").replace("\n", "\r\n")
        val payload = (crlf + "\u0000").toByteArray(Charsets.UTF_8)
        val mos = ByteArrayOutputStream()
        // Big-endian U32 length + bytes, then zlib-deflate the whole stream.
        val raw = ByteBuffer.allocate(4 + payload.size).order(ByteOrder.BIG_ENDIAN)
        raw.putInt(payload.size)
        raw.put(payload)
        val deflater = Deflater()
        try {
            deflater.setInput(raw.array())
            deflater.finish()
            val buf = ByteArray(8 * 1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                if (n > 0) mos.write(buf, 0, n)
            }
        } finally {
            deflater.end()
        }
        val compressed = mos.toByteArray()
        synchronized(writeLock) {
            output.writeByte(MSG_CLIENT_CUT_TEXT)
            output.write(ByteArray(3))
            output.writeInt(-(4 + compressed.size))
            output.writeInt(CLIPBOARD_TEXT or CLIPBOARD_PROVIDE)
            output.write(compressed)
            output.flush()
        }
    }

    private fun skipColourMap() {
        input.skipBytes(3)
        val count = input.readUnsignedShort()
        input.skipBytes(count * 6)
    }

    private fun readFramebufferUpdate() {
        input.skipBytes(1)
        val rectangles = input.readUnsignedShort()
        for (i in 0 until rectangles) {
            val x = input.readUnsignedShort()
            val y = input.readUnsignedShort()
            val w = input.readUnsignedShort()
            val h = input.readUnsignedShort()
            when (val encoding = input.readInt()) {
                ENCODING_RAW -> readRaw(x, y, w, h)
                ENCODING_COPY_RECT -> readCopyRect(x, y, w, h)
                // Carries the new size in the rectangle header and no pixel data. The
                // server answers the first request after a resize with this alone, so a
                // client that assumes every update brings pixels waits forever.
                ENCODING_EXTENDED_DESKTOP_SIZE -> {
                    val screens = input.readUnsignedByte()
                    input.skipBytes(3 + screens * 16)
                    resized(w, h)
                }
                ENCODING_DESKTOP_SIZE -> resized(w, h)
                else -> throw IOException("Unsupported encoding $encoding")
            }
        }
    }

    private fun resized(width: Int, height: Int) {
        if (width == this.width && height == this.height) return
        Timber.i("[RfbClient]: desktop resized to %dx%d", width, height)
        allocate(width, height)
        observer?.onResize(width, height)
    }

    private fun readRaw(x: Int, y: Int, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val stride = w * 4
        val total = stride * h
        if (rowBuffer.size < total) {
            rowBuffer = ByteArray(total)
            rowInts = null
        }
        val started = System.nanoTime()
        input.readFully(rowBuffer, 0, total)

        // Wire format is LE BGRX with R/G/B shifts 16/8/0 → int 0x00RRGGBB; force opaque alpha.
        val ints = rowInts ?: ByteBuffer.wrap(rowBuffer).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().also {
            rowInts = it
        }
        ints.rewind()
        ints.limit(w * h)
        val opaque = 0xFF000000.toInt()
        if (x == 0 && w == width) {
            // Contiguous strip: one tight loop instead of per-row indexing.
            var dst = y * width
            val end = dst + w * h
            while (dst < end) {
                pixels[dst++] = ints.get() or opaque
            }
        } else {
            for (row in 0 until h) {
                var dst = (y + row) * width + x
                val rowEnd = dst + w
                while (dst < rowEnd) {
                    pixels[dst++] = ints.get() or opaque
                }
            }
        }
        rawBytesSinceReset += total.toLong()
        rawDecodeNsSinceReset += System.nanoTime() - started
        observer?.onFramebufferUpdate(x, y, w, h)
    }

    /** Scrolling and window movement, sent as "these pixels are already on screen". */
    private fun readCopyRect(x: Int, y: Int, w: Int, h: Int) {
        val srcX = input.readUnsignedShort()
        val srcY = input.readUnsignedShort()
        if (w <= 0 || h <= 0) return

        // Copy in the direction that does not overwrite the source when they overlap.
        val rows = if (srcY < y) (h - 1) downTo 0 else 0 until h
        for (row in rows) {
            val from = (srcY + row) * width + srcX
            val to = (y + row) * width + x
            System.arraycopy(pixels, from, pixels, to, w)
        }
        observer?.onFramebufferUpdate(x, y, w, h)
    }

    fun sendPointer(x: Int, y: Int, buttonMask: Int) {
        if (!isConnected) return
        synchronized(writeLock) {
            output.writeByte(5)
            output.writeByte(buttonMask)
            output.writeShort(x.coerceIn(0, width - 1))
            output.writeShort(y.coerceIn(0, height - 1))
            output.flush()
        }
    }

    fun sendKey(keysym: Int, down: Boolean) {
        if (!isConnected) return
        synchronized(writeLock) {
            output.writeByte(4)
            output.writeByte(if (down) 1 else 0)
            output.writeShort(0)
            output.writeInt(keysym)
            output.flush()
        }
    }

    /**
     * Pushes [text] into the guest clipboard (classic ClientCutText).
     * RFB 3.8 cut-text is Latin-1; characters outside that range become '?'.
     *
     * Classic remains preferred for Android → guest: TigerVNC still accepts it after
     * Extended Clipboard CAPS, and it avoids the NOTIFY→REQUEST round-trip.
     */
    fun sendClientCutText(text: String) {
        if (!isConnected) return
        val bytes = text.toByteArray(Charsets.ISO_8859_1)
        synchronized(writeLock) {
            output.writeByte(MSG_CLIENT_CUT_TEXT)
            output.write(ByteArray(3))
            output.writeInt(bytes.size)
            output.write(bytes)
            output.flush()
        }
    }

    /**
     * Asks the server to resize the desktop. The reply arrives as a rectangle in a later
     * update, so callers should keep pumping rather than wait here.
     */
    fun requestDesktopSize(width: Int, height: Int) {
        if (!isConnected) return
        synchronized(writeLock) {
            output.writeByte(251)
            output.writeByte(0)
            output.writeShort(width)
            output.writeShort(height)
            output.writeByte(1)          // one screen
            output.writeByte(0)
            output.writeInt(0)           // screen id
            output.writeShort(0); output.writeShort(0)
            output.writeShort(width); output.writeShort(height)
            output.writeInt(0)           // flags
            output.flush()
        }
    }

    fun close() {
        isConnected = false
        observer = null
        serverClipboardFlags = 0
        runCatching { socket.close() }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000
        /** Long enough that an idle screen is not mistaken for a dead one. */
        private const val READ_TIMEOUT_MS = 2_000
        private const val MAX_STRING = 1 shl 20
        private const val SECURITY_NONE = 1

        private const val MSG_FRAMEBUFFER_UPDATE = 0
        private const val MSG_SET_COLOUR_MAP = 1
        private const val MSG_BELL = 2
        private const val MSG_SERVER_CUT_TEXT = 3
        private const val MSG_CLIENT_CUT_TEXT = 6

        private const val ENCODING_RAW = 0
        private const val ENCODING_COPY_RECT = 1
        private const val ENCODING_DESKTOP_SIZE = -223
        private const val ENCODING_EXTENDED_DESKTOP_SIZE = -308
        /** UltraVNC / TigerVNC Extended Clipboard pseudo-encoding (0xC0A1E5CE). */
        private const val ENCODING_EXTENDED_CLIPBOARD = 0xC0A1E5CE.toInt()

        private const val CLIPBOARD_TEXT = 1 shl 0
        private const val CLIPBOARD_CAPS = 1 shl 24
        private const val CLIPBOARD_REQUEST = 1 shl 25
        private const val CLIPBOARD_PEEK = 1 shl 26
        private const val CLIPBOARD_NOTIFY = 1 shl 27
        private const val CLIPBOARD_PROVIDE = 1 shl 28
        private const val CLIPBOARD_ACTION_MASK = -0x1000000 // 0xff000000
    }
}

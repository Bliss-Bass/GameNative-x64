package com.winlator.xserver

import android.app.Application
import com.winlator.xconnector.XInputStream
import com.winlator.xconnector.XOutputStream
import com.winlator.xconnector.XStreamLock
import com.winlator.xserver.extensions.RandRExtension
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(
    application = Application::class,
    sdk = [35],
    shadows = [InputDeviceManagerButtonReleaseTest.HeadlessDrawable::class],
)
class RandRExtensionTest {
    @Test
    fun `Android X advertises RANDR`() {
        val server = XServer(ScreenInfo(2160, 1440), false)
        val extension = server.getExtensionByName("RANDR")
        assertNotNull(extension)
        assertEquals(RandRExtension.MAJOR_OPCODE, extension.majorOpcode)
        assertTrue(RandRExtension.MAJOR_OPCODE < 0)
    }

    @Test
    fun `QueryVersion reports RANDR 1_5`() {
        val reply = request(opcode = 0, body = ints(1, 5))
        assertEquals(1, reply.get(0).toInt())
        assertEquals(1, reply.getInt(8))
        assertEquals(5, reply.getInt(12))
    }

    @Test
    fun `GetScreenResources reports the current screen mode`() {
        val reply = request(opcode = 8, body = ints(1))
        assertEquals(1, reply.get(0).toInt())
        assertEquals(1, reply.getShort(16).toInt())
        assertEquals(1, reply.getShort(18).toInt())
        assertEquals(1, reply.getShort(20).toInt())
        assertEquals(RandRExtension.CRTC_ID, reply.getInt(32))
        assertEquals(RandRExtension.OUTPUT_ID, reply.getInt(36))
        assertEquals(RandRExtension.MODE_ID, reply.getInt(40))
        assertEquals(2160, reply.getShort(44).toInt() and 0xffff)
        assertEquals(1440, reply.getShort(46).toInt() and 0xffff)
    }

    @Test
    fun `GetOutputInfo names the connected default output`() {
        val reply = request(opcode = 9, body = ints(RandRExtension.OUTPUT_ID, 0))
        assertEquals(1, reply.get(0).toInt())
        assertEquals(0, reply.get(1).toInt())
        assertEquals(RandRExtension.CRTC_ID, reply.getInt(12))
        assertEquals(0, reply.get(24).toInt())
        assertEquals(7, reply.getShort(34).toInt())
        assertEquals(RandRExtension.CRTC_ID, reply.getInt(36))
        assertEquals(RandRExtension.MODE_ID, reply.getInt(40))
        val name = ByteArray(7)
        reply.position(44)
        reply.get(name)
        assertEquals("default", String(name, Charsets.ISO_8859_1))
    }

    @Test
    fun `GetCrtcInfo uses the current screen size`() {
        val reply = request(opcode = 20, body = ints(RandRExtension.CRTC_ID, 0))
        assertEquals(1, reply.get(0).toInt())
        assertEquals(2160, reply.getShort(16).toInt() and 0xffff)
        assertEquals(1440, reply.getShort(18).toInt() and 0xffff)
        assertEquals(RandRExtension.MODE_ID, reply.getInt(20))
        assertEquals(RandRExtension.OUTPUT_ID, reply.getInt(32))
    }

    @Test
    fun `GetMonitors reports one primary monitor`() {
        val reply = request(opcode = 42, body = ints(1, 1))
        assertEquals(1, reply.get(0).toInt())
        assertEquals(1, reply.getInt(12))
        assertEquals(1, reply.getInt(16))
        assertEquals(2160, reply.getShort(44).toInt() and 0xffff)
        assertEquals(1440, reply.getShort(46).toInt() and 0xffff)
        assertEquals(RandRExtension.OUTPUT_ID, reply.getInt(56))
    }

    private fun request(opcode: Int, body: ByteArray): ByteBuffer {
        val server = XServer(ScreenInfo(2160, 1440), false)
        val input = XInputStream(64)
        val output = RecordingOutput()
        val client = XClient(server, input, output)
        feed(input, body)
        client.setRequestData(opcode.toByte())
        client.setRequestLength(body.size)
        client.generateSequenceNumber()
        server.getExtension<RandRExtension>(RandRExtension.MAJOR_OPCODE.toInt())
            .handleRequest(client, input, output)
        val reply = output.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        reply.flip()
        return reply
    }

    private fun ints(vararg values: Int): ByteArray {
        val buffer = ByteBuffer.allocate(values.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { buffer.putInt(it) }
        return buffer.array()
    }

    private fun feed(input: XInputStream, body: ByteArray) {
        input.setByteOrder(ByteOrder.LITTLE_ENDIAN)
        val buffer = ByteBuffer.allocateDirect(body.size.coerceAtLeast(4)).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(body)
        buffer.flip()
        val stream = XInputStream::class.java
        stream.getDeclaredField("buffer").apply { isAccessible = true }.set(input, buffer)
        stream.getDeclaredField("activeBuffer").apply { isAccessible = true }
            .set(input, buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN))
    }

    private class RecordingOutput : XOutputStream(1024) {
        init {
            setByteOrder(ByteOrder.LITTLE_ENDIAN)
        }

        override fun lock(): XStreamLock = XStreamLock {}
    }
}

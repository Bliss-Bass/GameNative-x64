package com.winlator.xserver

import android.app.Application
import com.winlator.xconnector.XInputStream
import com.winlator.xconnector.XOutputStream
import com.winlator.xconnector.XStreamLock
import com.winlator.xserver.extensions.XkbExtension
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
class XkbExtensionTest {
    @Test
    fun `Android X advertises XKEYBOARD`() {
        val server = XServer(ScreenInfo(2160, 1440), false)
        val extension = server.getExtensionByName(XkbExtension.NAME)
        assertNotNull(extension)
        assertEquals(XkbExtension.MAJOR_OPCODE, extension.majorOpcode)
        assertTrue(XkbExtension.MAJOR_OPCODE < 0)
    }

    @Test
    fun `UseExtension reports XKB 1_0 supported`() {
        val reply = request(opcode = 0, body = shorts(1, 0))
        assertEquals(1, reply.get(0).toInt())
        assertEquals(1, reply.get(1).toInt())
        assertEquals(1, reply.getShort(8).toInt())
        assertEquals(0, reply.getShort(10).toInt())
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
        server.getExtension<XkbExtension>(XkbExtension.MAJOR_OPCODE.toInt())
            .handleRequest(client, input, output)
        val reply = output.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        reply.flip()
        return reply
    }

    private fun shorts(vararg values: Int): ByteArray {
        val buffer = ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        values.forEach { buffer.putShort(it.toShort()) }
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

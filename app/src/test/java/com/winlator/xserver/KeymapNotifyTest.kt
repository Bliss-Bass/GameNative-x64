package com.winlator.xserver

import android.app.Application
import com.winlator.xconnector.XOutputStream
import com.winlator.xconnector.XStreamLock
import com.winlator.xserver.events.KeymapNotify
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class KeymapNotifyTest {
    @Test
    fun `KeymapNotify is event 11 and 32 bytes`() {
        val output = RecordingOutput()
        KeymapNotify().send(7, output)
        val reply = output.buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        reply.flip()
        assertEquals(32, reply.remaining())
        assertEquals(11, reply.get(0).toInt() and 0xff)
    }

    private class RecordingOutput : XOutputStream(64) {
        init {
            setByteOrder(ByteOrder.LITTLE_ENDIAN)
        }

        override fun lock(): XStreamLock = XStreamLock {}
    }
}

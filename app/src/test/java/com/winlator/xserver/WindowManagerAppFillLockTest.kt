package com.winlator.xserver

import android.app.Application
import org.junit.Assert.assertFalse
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
class WindowManagerAppFillLockTest {
    @Test
    fun steamUpdateDialogKeepsItsOwnSize() {
        val window = appWindow()
        assertFalse(WindowManager.keepAppDialogSize(window))

        window.addProperty(
            Property(
                Atom.getId("WM_TRANSIENT_FOR"),
                Atom.getId("WINDOW"),
                Property.Format.INT_ARRAY,
                intBytes(1),
            ),
        )
        assertTrue(WindowManager.keepAppDialogSize(window))
    }

    @Test
    fun dialogAndSplashTypesKeepTheirOwnSize() {
        val dialog = appWindow()
        dialog.addProperty(
            Property(
                Atom.getId("_NET_WM_WINDOW_TYPE"),
                Atom.getId("ATOM"),
                Property.Format.INT_ARRAY,
                intBytes(Atom.getId("_NET_WM_WINDOW_TYPE_DIALOG")),
            ),
        )
        assertTrue(WindowManager.keepAppDialogSize(dialog))

        val splash = appWindow()
        splash.addProperty(
            Property(
                Atom.getId("_NET_WM_WINDOW_TYPE"),
                Atom.getId("ATOM"),
                Property.Format.INT_ARRAY,
                intBytes(Atom.getId("_NET_WM_WINDOW_TYPE_SPLASH")),
            ),
        )
        assertTrue(WindowManager.keepAppDialogSize(splash))
    }

    private fun appWindow(): Window {
        val server = XServer(ScreenInfo(2160, 1440), false)
        val client = XClient(server, null, null)
        return server.windowManager.createWindow(
            42,
            server.windowManager.rootWindow,
            840,
            632,
            480,
            176,
            WindowAttributes.WindowClass.INPUT_OUTPUT,
            null,
            0,
            client,
        )
    }

    private fun intBytes(value: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
}

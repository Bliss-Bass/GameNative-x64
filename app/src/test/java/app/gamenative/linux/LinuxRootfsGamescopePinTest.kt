package app.gamenative.linux

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxRootfsGamescopePinTest {
    @Test
    fun gamescopePinPrefersTheNobleBackportOnlyForNeededPackages() {
        val rootfs = File.createTempFile("gamescope-pin", "rootfs").apply {
            delete()
            mkdirs()
        }
        try {
            LinuxRootfs.writeGamescopePin(rootfs)
            val pin = File(rootfs, "etc/apt/preferences.d/gamenative-gamescope").readText()
            assertTrue(pin.contains("Pin: release o=LP-PPA-3v1n0-gamescope"))
            assertTrue(pin.contains("Pin-Priority: 100"))
            assertTrue(pin.contains("Package: gamescope libwlroots-0.18 libwlroots-0.19 libpixman-1-0"))
            assertTrue(pin.contains("libwayland-client0"))
            assertTrue(pin.contains("Pin-Priority: 600"))
        } finally {
            rootfs.deleteRecursively()
        }
    }
}

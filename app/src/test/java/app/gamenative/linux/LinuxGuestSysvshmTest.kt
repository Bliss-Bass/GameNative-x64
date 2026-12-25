package app.gamenative.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LinuxGuestSysvshmTest {
    @Test
    fun brokerSocketLivesOnARootfsPathHostnsCanSee() {
        assertEquals("/run/gamenative-sysvshm/SM0", LinuxGuestSysvshm.GUEST_SOCKET_PATH)
        assertEquals("run/gamenative-sysvshm/SM0", LinuxGuestSysvshm.SOCKET_RELATIVE_PATH)
        assertFalse(LinuxGuestSysvshm.GUEST_SOCKET_PATH.startsWith("/tmp/"))
        val rootfs = File("/tmp/linux-guest-sysvshm-root")
        assertEquals(
            File(rootfs, "run/gamenative-sysvshm/SM0"),
            LinuxGuestSysvshm.socketFile(rootfs),
        )
    }

    @Test
    fun guestEnvPreloadsTheGlibcInterposer() {
        val env = LinuxGuestSysvshm.env()
        assertEquals(LinuxGuestSysvshm.GUEST_LIB_PATH, env["LD_PRELOAD"])
        assertEquals(LinuxGuestSysvshm.GUEST_SOCKET_PATH, env["ANDROID_SYSVSHM_SERVER"])
        assertTrue(LinuxGuestSysvshm.ASSET_NAME.contains("glibc"))
    }

    @Test
    fun glibcInterposerAssetExistsForGuestPreload() {
        val asset = File("src/modernX64/assets/libgamenative-sysvshm-glibc-x86_64.so")
        val fallback = File("app/src/modernX64/assets/libgamenative-sysvshm-glibc-x86_64.so")
        assertTrue(asset.isFile || fallback.isFile)
    }
}

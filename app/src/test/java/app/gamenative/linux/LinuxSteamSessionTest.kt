package app.gamenative.linux

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxSteamSessionTest {

    @Test
    fun steamClientLaunchesAreTheDeckUi() {
        assertTrue(LinuxSteamSession.isUiSession("/usr/games/steam", "steam"))
        assertTrue(LinuxSteamSession.isUiSession("/root/.local/share/Steam/steam.sh", null))
        assertTrue(LinuxSteamSession.isUiSession("gamescope -- steam", "ubuntu:steam"))
        assertTrue(LinuxSteamSession.isUiSession(null, "steam"))
    }

    @Test
    fun steamUiUsesHostRootNamespacesWhenAvailable() {
        assertTrue(LinuxSteamSession.needsHostRootNamespaces(hostnsAvailable = true))
        assertFalse(LinuxSteamSession.needsHostRootNamespaces(hostnsAvailable = false))
    }

    @Test
    fun ordinaryLinuxSessionsStayFreeform() {
        assertFalse(LinuxSteamSession.isUiSession("/usr/bin/openbox", "desktop"))
        assertFalse(LinuxSteamSession.isUiSession("firefox", "firefox"))
        assertFalse(LinuxSteamSession.isUiSession("/root/gnx64-steam-install.sh", "steam-install"))
        assertFalse(LinuxSteamSession.isUiSession(null, null))
    }
}

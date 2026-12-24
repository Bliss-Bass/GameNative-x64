package app.gamenative.utils

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostGamescopeTest {

    @Test
    fun armHostKeepsUpstreamGamescopeChoice() {
        assertTrue(HostGamescope.usesArmGamescope(HostCpu.ARM64))
        assertFalse(HostGamescope.forceX11Session(HostCpu.ARM64, userEnabled = false, presentReady = false))
        assertFalse(HostGamescope.x86ModeAvailable(HostCpu.ARM64, presentReady = true))
    }

    @Test
    fun x86HostStaysOnX11WhilePresentPathIsMissing() {
        assertFalse(HostGamescope.usesArmGamescope(HostCpu.X86_64))
        assertFalse(HostGamescope.x86ModeAvailable(HostCpu.X86_64, presentReady = false))
        assertTrue(HostGamescope.forceX11Session(HostCpu.X86_64, userEnabled = false, presentReady = false))
        assertTrue(HostGamescope.forceX11Session(HostCpu.X86_64, userEnabled = true, presentReady = false))
    }

    @Test
    fun x86HostUsesGamescopeOnlyWhenEnabledAndPresentPathIsReady() {
        assertTrue(HostGamescope.x86ModeAvailable(HostCpu.X86_64, presentReady = true))
        assertTrue(HostGamescope.forceX11Session(HostCpu.X86_64, userEnabled = false, presentReady = true))
        assertFalse(HostGamescope.forceX11Session(HostCpu.X86_64, userEnabled = true, presentReady = true))
    }

    @Test
    fun defaultPresentPathStaysClosed() {
        assertFalse(HostGamescope.PRESENT_PATH_READY)
        assertTrue(HostGamescope.forceX11Session(HostCpu.X86_64))
    }
}

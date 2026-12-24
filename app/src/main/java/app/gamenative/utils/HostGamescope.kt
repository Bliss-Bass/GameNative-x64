package app.gamenative.utils

/**
 * Host gate for gamescope display sessions.
 *
 * ARM keeps upstream's gamescope path. x86_64 stays on the in-app X11 server
 * until our nested present path can import dma-bufs, and even then only when
 * the user turns the optional Steam Deck-like mode on.
 */
object HostGamescope {
    /**
     * Nested x86 present is not ready. Leave this false so a Settings toggle
     * cannot start gamescope before dma-buf import works.
     */
    const val PRESENT_PATH_READY: Boolean = false

    /** Upstream ARM gamescope, including the ARM daemon and ICD. */
    @JvmStatic
    fun usesArmGamescope(host: HostCpu = HostCpu.current()): Boolean = !host.isX86_64

    /** Whether x86 may offer the optional nested gamescope mode. */
    @JvmStatic
    fun x86ModeAvailable(
        host: HostCpu = HostCpu.current(),
        presentReady: Boolean = PRESENT_PATH_READY,
    ): Boolean = host.isX86_64 && presentReady

    /**
     * True when this host must stay on X11 for the current launch.
     * ARM returns false so the container's display-server choice still applies.
     */
    @JvmStatic
    fun forceX11Session(
        host: HostCpu = HostCpu.current(),
        userEnabled: Boolean = false,
        presentReady: Boolean = PRESENT_PATH_READY,
    ): Boolean {
        if (!host.isX86_64) return false
        return !(userEnabled && presentReady)
    }
}

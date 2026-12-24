package app.gamenative.linux

/**
 * The Deck-like Linux Steam UI. Regular Linux apps stay freeform; this session
 * opens fullscreen the same way a Wine game does.
 */
object LinuxSteamSession {
    /**
     * Steam's pressure-vessel runtime needs real user namespaces. PRoot cannot
     * create bwrap's newroot, and HOSTNS drops to an unprivileged guest login
     * that Android will not let create those namespaces. Bass HOSTNS as root can.
     */
    fun needsHostRootNamespaces(hostnsAvailable: Boolean): Boolean = hostnsAvailable

    fun isUiSession(argv: String?, entryId: String?): Boolean {
        if (!entryId.isNullOrBlank() && LinuxAppIds.entryOf(entryId).equals("steam", ignoreCase = true)) {
            return true
        }
        return argv.orEmpty()
            .trim()
            .split(WHITESPACE)
            .any { token ->
                val name = token.substringAfterLast('/')
                name.equals("steam", ignoreCase = true) || name.equals("steam.sh", ignoreCase = true)
            }
    }

    private val WHITESPACE = Regex("\\s+")
}

package app.gamenative.gamefixes

/** Input compatibility choices that must be active while a game is running. */
object GameInputCompatibility {
    private val mouseDragCompatibilityGames = setOf(
        "STEAM_3858650", // Crushed in Time
    )

    /**
     * Enables per-game mouse-drag compatibility for titles whose Windows pointer
     * state diverges from the visible X11 cursor. XGE is advertised for every
     * Bionic XI2 session so libXi can initialize clicks and raw motion.
     */
    fun needsMouseDragCompatibility(appId: String, useGlibcContainer: Boolean): Boolean =
        !useGlibcContainer && appId in mouseDragCompatibilityGames
}

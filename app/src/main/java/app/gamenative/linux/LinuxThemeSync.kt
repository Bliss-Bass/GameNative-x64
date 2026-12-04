package app.gamenative.linux

import android.content.Context
import android.content.res.Configuration
import java.io.File
import timber.log.Timber

/**
 * Propagates Android light/dark into the Linux guest.
 *
 * GTK and many Qt apps follow XSETTINGS (`Net/ThemeName`, prefer-dark) plus `GTK_THEME`.
 * The shared `~/.xsettingsd` file is rewritten and running `xsettingsd` processes are HUPed
 * so open sessions pick up a host theme change without restarting the X server.
 */
object LinuxThemeSync {

    private val THEME_KEYS = setOf(
        "Net/ThemeName",
        "Net/IconThemeName",
        "Gtk/ApplicationPreferDarkTheme",
    )

    fun isNight(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    fun gtkThemeName(night: Boolean): String = if (night) "Adwaita-dark" else "Adwaita"

    /** Environment variables for new guest processes. */
    fun env(context: Context): Map<String, String> {
        val night = isNight(context)
        return mapOf(
            "GTK_THEME" to gtkThemeName(night),
            // libadwaita / GTK4 colour scheme when the desktop theme name alone is ignored.
            "ADW_DEBUG_COLOR_SCHEME" to if (night) "prefer-dark" else "prefer-light",
        )
    }

    fun themeXsettingsLines(night: Boolean): List<String> = listOf(
        """Net/ThemeName "${gtkThemeName(night)}"""",
        """Net/IconThemeName "Adwaita"""",
        "Gtk/ApplicationPreferDarkTheme ${if (night) 1 else 0}",
    )

    /**
     * Keeps DPI and other keys, replaces theme keys so a density rewrite does not drop the
     * host colour scheme (and the reverse).
     */
    fun mergeThemeIntoXsettings(text: String, night: Boolean): String {
        val kept = text.lineSequence()
            .map { it.trimEnd() }
            .filter { line ->
                if (line.isBlank()) return@filter false
                val key = line.substringBefore(' ')
                key !in THEME_KEYS
            }
            .toList()
        return (kept + themeXsettingsLines(night)).joinToString("\n", postfix = "\n")
    }

    /** Writes theme keys into the shared xsettings file used by new sessions. */
    fun applyToRootfs(context: Context, rootfs: File = LinuxRootfs.rootfsDir(context)) {
        if (!rootfs.isDirectory) return
        val night = isNight(context)
        val file = File(rootfs, "root/.xsettingsd")
        val previous = file.takeIf { it.isFile }?.readText().orEmpty()
        val base = previous.ifBlank {
            val dpi = LinuxDisplayScale.xdpi(context.resources.displayMetrics.densityDpi)
            """
            Xft/DPI ${dpi * 1024}
            Xft/Antialias 1
            Xft/Hinting 1
            Xft/HintStyle "hintslight"
            Xft/RGBA "rgb"
            Gdk/WindowScalingFactor 1
            """.trimIndent()
        }
        val updated = mergeThemeIntoXsettings(base, night)
        if (updated == previous) return
        file.parentFile?.mkdirs()
        file.writeText(updated)
        Timber.i(
            "[LinuxThemeSync]: host %s → Net/ThemeName %s",
            if (night) "night" else "day",
            gtkThemeName(night),
        )
    }

    /**
     * Refresh shared settings and ask running xsettingsd daemons to reread. New processes also
     * need [env]; already-running GTK apps that ignore XSETTINGS still need a restart.
     */
    fun applyToRunningGuests(context: Context) {
        if (!LinuxRootfs.isInstalled(context)) return
        applyToRootfs(context)
        LinuxProgramLauncher.exec(
            context = context,
            // Quoted -c body; HostnsLauncher.tokenize must keep it as one argument.
            argv = "/bin/sh -c 'pkill -HUP xsettingsd || true'",
            extraEnv = emptyMap(),
            displaySocketDir = null,
            rootfs = LinuxRootfs.rootfsDir(context),
        )
    }
}

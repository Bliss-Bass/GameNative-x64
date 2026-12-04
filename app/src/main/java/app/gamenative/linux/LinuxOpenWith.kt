package app.gamenative.linux

import android.content.Context
import android.net.Uri
import app.gamenative.R
import app.gamenative.ui.LinuxSessionActivity
import java.io.File
import timber.log.Timber

/**
 * Opens http(s) URLs and generic files inside a Linux guest app (browser / xdg-open).
 *
 * Complements [LinuxFileAssociations] (package installers / Wine). Prefer an installed
 * Firefox/Chrome/Chromium stub command; fall back to `xdg-open`.
 */
object LinuxOpenWith {

    fun isHttp(uri: Uri): Boolean {
        val scheme = uri.scheme?.lowercase() ?: return false
        return scheme == "http" || scheme == "https"
    }

    fun openUrl(context: Context, uri: Uri): Boolean {
        val url = uri.toString()
        if (!isHttp(uri)) return false
        val distroId = browserDistro(context) ?: run {
            Timber.w("[LinuxOpenWith]: no supported distro for browser")
            return false
        }
        val rootfs = LinuxDistros.installedRootfs(context, distroId) ?: return false
        val browser = browserExec(rootfs) ?: "xdg-open"
        val argv = "$browser ${shellQuote(url)}"
        LinuxSessionActivity.open(
            context,
            argv,
            entryId = LinuxAppIds.qualify(distroId, "open-url"),
            label = context.getString(R.string.linux_open_with_browser_label),
        )
        return true
    }

    /**
     * Stages [file] into the guest and opens it with `xdg-open` (file manager / MIME handler).
     */
    fun openFile(context: Context, file: File): Boolean {
        val distroId = LinuxDistros.defaultId(context).takeIf {
            LinuxDistros.isIntegrated(context, it)
        } ?: LinuxDistros.integrated(context).firstOrNull()?.id ?: return false
        val guest = LinuxFileAssociations.stageInGuest(context, file, distroId) ?: return false
        val argv = "xdg-open ${shellQuote(guest)}"
        LinuxSessionActivity.open(
            context,
            argv,
            entryId = LinuxAppIds.qualify(distroId, "open-file"),
            label = file.name,
        )
        return true
    }

    private fun browserDistro(context: Context): String? {
        val ubuntu = LinuxDistroCatalog.UBUNTU
        if (LinuxDistros.isIntegrated(context, ubuntu)) return ubuntu
        return LinuxDistros.integrated(context).firstOrNull { it.supported }?.id
    }

    /** Guest command for the preferred browser, relative argv start (absolute guest path). */
    fun browserExec(rootfs: File): String? {
        val candidates = listOf(
            "usr/local/bin/firefox",
            "usr/bin/firefox",
            "usr/bin/google-chrome-stable",
            "usr/bin/google-chrome",
            "usr/bin/chromium",
            "usr/bin/chromium-browser",
        )
        return candidates.firstOrNull { File(rootfs, it).exists() }?.let { "/$it" }
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}

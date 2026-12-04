package app.gamenative.linux

import android.content.Context
import java.io.File

/**
 * How Linux guests are spawned.
 *
 * [PROOT] is the portable default (Googlebook / stock). [HOSTNS] uses the Bass setuid helper
 * (`/system/bin/gamenative-hostns`) and is offered only when [isHostnsAvailable] passes.
 */
enum class LinuxBackend {
    PROOT,
    HOSTNS,
    ;

    companion object {
        private const val PREFS = "linux_backend"
        private const val KEY = "backend"

        const val HELPER = "/system/bin/gamenative-hostns"

        fun prefs(context: Context) =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        fun current(context: Context): LinuxBackend {
            val raw = prefs(context).getString(KEY, PROOT.name) ?: PROOT.name
            val wanted = runCatching { valueOf(raw) }.getOrDefault(PROOT)
            if (wanted != HOSTNS) return PROOT
            // Prefer attempting hostns when the helper is on the image. A failed probe must not
            // silently keep PRoot while Distros shows "Native namespaces" selected.
            if (!currentHelperPresent()) {
                timber.log.Timber.w("[LinuxBackend]: HOSTNS selected but hostnsd/client missing")
                return PROOT
            }
            return HOSTNS
        }

        fun set(context: Context, backend: LinuxBackend) {
            prefs(context).edit().putString(KEY, backend.name).apply()
            timber.log.Timber.i("[LinuxBackend]: set %s", backend)
        }

        /** Hard probe for Distros UI: root daemon answers probe (Bass images only). */
        fun isHostnsAvailable(): Boolean {
            val out = HostnsLauncher.daemonProbe() ?: return File("/system/bin/gamenative-hostnsd").isFile
            return out.contains("ok euid=0")
        }

        fun currentHelperPresent(): Boolean =
            File("/system/bin/gamenative-hostns-client").canExecute() &&
                File("/dev/socket/gamenative_hostns").exists()

        fun overlayDir(context: Context, distroId: String): File =
            File(LinuxRootfs.rootDir(context), "hostns-overlay/$distroId").apply { mkdirs() }
    }
}

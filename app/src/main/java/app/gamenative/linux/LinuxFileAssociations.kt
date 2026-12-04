package app.gamenative.linux

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import app.gamenative.MainActivity
import app.gamenative.R
import app.gamenative.ui.LinuxSessionActivity
import java.io.File
import java.io.IOException
import timber.log.Timber

/**
 * Android VIEW of Linux/Wine package files: `.deb`, `.AppImage`, `.exe`.
 *
 * Resolves the URI to a host file (copying content:// into cache when needed), then either
 * installs/runs it in a guest session or hands an `.exe`'s folder to the custom-game importer.
 */
object LinuxFileAssociations {

    const val ACTION_IMPORT_CUSTOM_GAME = "app.gamenative.action.IMPORT_CUSTOM_GAME"
    const val EXTRA_CUSTOM_GAME_FOLDER = "custom_game_folder"

    private const val APPIMAGE_EXTRACT_FLAG = "--appimage-extract-and-run"

    enum class Kind {
        DEB,
        APPIMAGE,
        EXE,
        UNKNOWN,
    }

    fun kindOf(fileName: String): Kind {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".deb") -> Kind.DEB
            lower.endsWith(".appimage") -> Kind.APPIMAGE
            lower.endsWith(".exe") -> Kind.EXE
            else -> Kind.UNKNOWN
        }
    }

    /**
     * Handles a VIEW [uri]. Returns false when the type is unsupported or nothing useful can
     * be done (caller may finish without toasting again).
     */
    fun open(context: Context, uri: Uri): Boolean {
        val app = context.applicationContext
        if (LinuxOpenWith.isHttp(uri)) {
            return LinuxOpenWith.openUrl(app, uri)
        }
        val local = resolveToFile(app, uri) ?: run {
            Timber.w("[LinuxFileAssociations]: could not resolve %s", uri)
            return false
        }
        return when (kindOf(local.name)) {
            Kind.DEB -> openDeb(app, local)
            Kind.APPIMAGE -> openAppImage(app, local)
            Kind.EXE -> openExe(app, local)
            Kind.UNKNOWN -> LinuxOpenWith.openFile(app, local)
        }
    }

    private fun openDeb(context: Context, file: File): Boolean {
        val distroId = aptDistroId(context) ?: run {
            Timber.w("[LinuxFileAssociations]: no apt distro installed for %s", file.name)
            return false
        }
        val guest = stageInGuest(context, file, distroId) ?: return false
        val quoted = shellQuote(guest)
        val command =
            "xterm -e bash -lc " +
                shellQuote(
                    "set -e; " +
                        "echo Installing $quoted …; " +
                        "apt-get install -y $quoted || dpkg -i $quoted; " +
                        "echo; read -r -p 'Press Enter to close…'",
                )
        LinuxSessionActivity.open(
            context,
            command,
            entryId = LinuxAppIds.qualify(distroId, "deb-install"),
            label = context.getString(R.string.linux_file_open_deb_label),
        )
        return true
    }

    private fun openAppImage(context: Context, file: File): Boolean {
        val distroId = LinuxDistroCatalog.UBUNTU
        if (!LinuxDistros.isIntegrated(context, distroId)) {
            Timber.w("[LinuxFileAssociations]: Ubuntu is required for AppImages")
            return false
        }
        val guest = stageInGuest(context, file, distroId) ?: return false
        // Match LinuxAppScanner: backslash-escape spaces for ProcessHelper word splitting.
        val command = guest.replace(" ", "\\ ") + " $APPIMAGE_EXTRACT_FLAG"
        LinuxSessionActivity.open(
            context,
            command,
            entryId = LinuxAppIds.qualify(distroId, "appimage-${file.nameWithoutExtension}"),
            label = file.nameWithoutExtension.ifBlank { file.name },
        )
        return true
    }

    private fun openExe(context: Context, file: File): Boolean {
        val folder = file.parentFile?.absolutePath ?: return false
        val intent = Intent(context, MainActivity::class.java).apply {
            action = ACTION_IMPORT_CUSTOM_GAME
            putExtra(EXTRA_CUSTOM_GAME_FOLDER, folder)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        context.startActivity(intent)
        return true
    }

    /** First integrated apt-based distro (Ubuntu, Debian, …). */
    fun aptDistroId(context: Context): String? =
        LinuxDistros.integrated(context)
            .firstOrNull { it.packageManager == LinuxPackageManager.APT }
            ?.id

    /**
     * Guest path for [file]: bind path when it sits on shared storage, else a copy under
     * `/root/.cache/gamenative-open` in [distroId]'s rootfs.
     *
     * Do not stage into `/root/Downloads`: that is a symlink to the Android volume bind and only
     * resolves inside PRoot, so a host-side [File.copyTo] would get ENOENT.
     */
    fun stageInGuest(context: Context, file: File, distroId: String): String? {
        guestPathForHost(context, file)?.let { return it }
        val rootfs = LinuxDistros.installedRootfs(context, distroId) ?: return null
        val destDir = File(rootfs, "root/.cache/gamenative-open").apply { mkdirs() }
        val dest = File(destDir, file.name)
        return try {
            if (dest.canonicalFile != file.canonicalFile) {
                file.copyTo(dest, overwrite = true)
            }
            "/root/.cache/gamenative-open/${file.name}"
        } catch (e: IOException) {
            Timber.e(e, "[LinuxFileAssociations]: copy to guest failed")
            null
        }
    }

    /** Maps a host file under an Android volume to its `/mnt/storage/…` guest path. */
    fun guestPathForHost(context: Context, file: File): String? {
        if (!LinuxStorage.isGranted(context)) return null
        val canonical = runCatching { file.canonicalFile }.getOrElse { file }
        val primary = Environment.getExternalStorageDirectory()
        val primaryCanon = runCatching { primary.canonicalFile }.getOrElse { primary }
        val relative = canonical.absolutePath.removePrefix(primaryCanon.absolutePath)
        if (relative != canonical.absolutePath && (relative.isEmpty() || relative.startsWith("/"))) {
            return LinuxStorage.GUEST_PRIMARY + relative
        }
        return null
    }

    fun resolveToFile(context: Context, uri: Uri): File? {
        if (uri.scheme.equals("file", ignoreCase = true)) {
            return uri.path?.let { File(it) }?.takeIf { it.isFile }
        }
        if (!uri.scheme.equals("content", ignoreCase = true)) return null
        // Prefer the MediaStore path so staging can use the shared-storage bind when allowed.
        mediaStorePath(context, uri)?.let { path ->
            File(path).takeIf { it.isFile }?.let { return it }
        }
        val name = displayName(context, uri) ?: "open.bin"
        val dest = File(context.cacheDir, "linux-open").apply { mkdirs() }.let { File(it, sanitize(name)) }
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            dest.takeIf { it.isFile }
        } catch (e: IOException) {
            Timber.e(e, "[LinuxFileAssociations]: failed reading %s", uri)
            null
        }
    }

    private fun mediaStorePath(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { c ->
                if (!c.moveToFirst()) return null
                val idx = c.getColumnIndex("_data")
                if (idx < 0) null else c.getString(idx)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun displayName(context: Context, uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) return c.getString(idx)
                }
            }
        return uri.lastPathSegment
    }

    private fun sanitize(name: String): String =
        name.map { if (it.isLetterOrDigit() || it in "._-+") it else '_' }.joinToString("").ifBlank { "open.bin" }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}

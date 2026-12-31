package app.gamenative.linux

import android.content.Context
import android.content.Intent
import app.gamenative.ui.LinuxAppImageOpenActivity
import app.gamenative.ui.LinuxSessionActivity
import java.io.File
import java.io.IOException
import timber.log.Timber

/**
 * AppImages can be run in place or installed into the Ubuntu guest.
 *
 * Standalone stages an executable copy and launches it. Install copies the AppImage into
 * `/root/Applications`, reads the embedded desktop name when extract works, and lists that
 * copy in Linux Apps.
 */
object LinuxAppImageLaunch {

    const val EXTRACT_FLAG = "--appimage-extract-and-run"
    const val APPLICATIONS_GUEST = "/root/Applications"

    fun isAppImage(app: LinuxAppScanner.LinuxApp): Boolean =
        app.comment.equals("AppImage", ignoreCase = true) ||
            app.exec.contains("--appimage", ignoreCase = true)

    fun guestPathOf(app: LinuxAppScanner.LinuxApp): String? {
        if (!isAppImage(app)) return null
        return LinuxAppScanner.unescapeExecWord(app.exec.substringBefore(" --appimage").trim())
            .takeIf { it.isNotBlank() }
    }

    fun isInstalledGuestPath(guestPath: String): Boolean =
        guestPath.startsWith("$APPLICATIONS_GUEST/")

    fun needsPrompt(app: LinuxAppScanner.LinuxApp): Boolean {
        val guest = guestPathOf(app) ?: return false
        return !isInstalledGuestPath(guest)
    }

    fun prompt(context: Context, hostFile: File) {
        context.startActivity(
            Intent(context, LinuxAppImageOpenActivity::class.java).apply {
                putExtra(LinuxAppImageOpenActivity.EXTRA_HOST_PATH, hostFile.absolutePath)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        )
    }

    fun promptForApp(context: Context, app: LinuxAppScanner.LinuxApp): Boolean {
        val guest = guestPathOf(app) ?: return false
        val host = hostFileForGuest(context, guest) ?: return false
        prompt(context, host)
        return true
    }

    fun installedHostFile(context: Context, fileName: String): File? {
        val names = linkedSetOf(fileName, sanitize(fileName).ifBlank { fileName })
        for (name in names) {
            hostFileForGuest(context, "$APPLICATIONS_GUEST/$name")?.let { return it }
        }
        return null
    }

    fun launchStandalone(context: Context, hostFile: File): Boolean {
        val distroId = LinuxDistroCatalog.UBUNTU
        if (!LinuxDistros.isIntegrated(context, distroId)) return false
        val installedGuest = installedGuestPathIfHostFile(context, hostFile)
        val guest = installedGuest
            ?: LinuxFileAssociations.stageExecutableAppImage(context, hostFile, distroId)
            ?: return false
        val command = guest.replace(" ", "\\ ") + " $EXTRACT_FLAG"
        LinuxSessionActivity.open(
            context,
            command,
            entryId = LinuxAppIds.qualify(distroId, "appimage-${hostFile.nameWithoutExtension}"),
            label = hostFile.nameWithoutExtension.ifBlank { hostFile.name },
        )
        return true
    }

    private fun installedGuestPathIfHostFile(context: Context, hostFile: File): String? {
        val rootfs = LinuxDistros.installedRootfs(context, LinuxDistroCatalog.UBUNTU) ?: return null
        val applications = File(rootfs, "root/Applications")
        val canonical = runCatching { hostFile.canonicalFile }.getOrElse { hostFile }
        if (canonical.parentFile?.canonicalFile != applications.canonicalFile) return null
        return "$APPLICATIONS_GUEST/${canonical.name}"
    }

    fun launchInstalled(context: Context, installed: InstalledAppImage): Boolean {
        val command = installed.guestPath.replace(" ", "\\ ") + " $EXTRACT_FLAG"
        LinuxSessionActivity.open(
            context,
            command,
            entryId = LinuxAppIds.qualify(LinuxDistroCatalog.UBUNTU, "appimage-${installed.displayName}"),
            label = installed.displayName,
        )
        return true
    }

    fun installAndLaunch(context: Context, hostFile: File): Boolean {
        val installed = install(context, hostFile) ?: return false
        return launchInstalled(context, installed)
    }

    data class InstalledAppImage(
        val guestPath: String,
        val displayName: String,
    )

    fun install(context: Context, hostFile: File): InstalledAppImage? {
        val rootfs = LinuxDistros.installedRootfs(context, LinuxDistroCatalog.UBUNTU) ?: return null
        return install(rootfs, hostFile) { guestPath ->
            runCatching {
                LinuxProgramLauncher.runWithOutput(
                    context,
                    "${guestPath.replace(" ", "\\ ")} --appimage-extract",
                    cwd = extractCwd(hostFile.nameWithoutExtension),
                    timeoutSeconds = 60,
                    rootfs = rootfs,
                )
            }.getOrNull()
        }
    }

    fun install(
        rootfs: File,
        hostFile: File,
        extract: ((String) -> String?)? = null,
    ): InstalledAppImage? {
        val destDir = File(rootfs, "root/Applications").apply { mkdirs() }
        val safeName = sanitize(hostFile.name).ifBlank { "app.AppImage" }
        val dest = File(destDir, safeName)
        return try {
            if (dest.canonicalFile != hostFile.canonicalFile) {
                hostFile.copyTo(dest, overwrite = true)
            }
            dest.setReadable(true, false)
            dest.setWritable(true, true)
            dest.setExecutable(true, false)
            val guestPath = "$APPLICATIONS_GUEST/$safeName"
            File(rootfs, extractCwd(hostFile.nameWithoutExtension).removePrefix("/")).mkdirs()
            extract?.invoke(guestPath)
            val identity = readExtractedIdentity(rootfs, hostFile.nameWithoutExtension)
            val displayName = identity?.name ?: hostFile.nameWithoutExtension.ifBlank { hostFile.name }
            writeInstalledDesktop(rootfs, safeName, displayName, guestPath, identity?.iconGuest)
            InstalledAppImage(guestPath, displayName)
        } catch (e: IOException) {
            Timber.e(e, "[LinuxAppImageLaunch]: install failed for %s", hostFile.name)
            null
        }
    }

    fun hostFileForGuest(context: Context, guestPath: String): File? {
        val rootfs = LinuxDistros.installedRootfs(context, LinuxDistroCatalog.UBUNTU)
        if (guestPath.startsWith("/") && !guestPath.startsWith(LinuxStorage.GUEST_PRIMARY) && rootfs != null) {
            File(rootfs, guestPath.removePrefix("/")).takeIf { it.isFile }?.let { return it }
        }
        if (guestPath.startsWith(LinuxStorage.GUEST_PRIMARY)) {
            val relative = guestPath.removePrefix(LinuxStorage.GUEST_PRIMARY)
            File(android.os.Environment.getExternalStorageDirectory(), relative.removePrefix("/"))
                .takeIf { it.isFile }?.let { return it }
        }
        return null
    }

    internal fun extractCwd(stem: String): String {
        val safe = sanitize(stem).ifBlank { "app" }
        return "/tmp/gn-appimage-$safe"
    }

    private data class ExtractedIdentity(val name: String, val iconGuest: String?)

    private fun readExtractedIdentity(rootfs: File, stem: String): ExtractedIdentity? {
        val squash = File(rootfs, extractCwd(stem).removePrefix("/") + "/squashfs-root")
        if (!squash.isDirectory) return null
        val desktop = squash.listFiles { file -> file.isFile && file.extension == "desktop" }?.firstOrNull()
            ?: File(squash, "usr/share/applications").listFiles { file -> file.extension == "desktop" }?.firstOrNull()
        val name = desktop?.let { desktopName(it.readText()) }
            ?: return null
        val iconGuest = findExtractedIcon(rootfs, squash, desktop.readText())
        return ExtractedIdentity(name, iconGuest)
    }

    internal fun desktopName(text: String): String? =
        text.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("Name=") && !it.startsWith("Name[") }
            ?.substringAfter("=")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    private fun findExtractedIcon(rootfs: File, squash: File, desktopText: String): String? {
        val iconKey = desktopText.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.startsWith("Icon=") }
            ?.substringAfter("=")
            ?.trim()
            .orEmpty()
        val candidates = buildList {
            if (iconKey.isNotEmpty()) {
                add(File(squash, iconKey))
                add(File(squash, "$iconKey.png"))
                add(File(squash, ".DirIcon"))
            }
            squash.listFiles { file -> file.extension.equals("png", ignoreCase = true) }?.let { addAll(it) }
        }
        val icon = candidates.firstOrNull { it.isFile } ?: return null
        val destDir = File(rootfs, "root/.local/share/icons").apply { mkdirs() }
        val dest = File(destDir, icon.name)
        return try {
            icon.copyTo(dest, overwrite = true)
            "/root/.local/share/icons/${dest.name}"
        } catch (_: IOException) {
            null
        }
    }

    private fun writeInstalledDesktop(
        rootfs: File,
        fileName: String,
        displayName: String,
        guestPath: String,
        iconGuest: String?,
    ) {
        val dir = File(rootfs, "root/.local/share/applications").apply { mkdirs() }
        val desktopName = installedDesktopName(fileName)
        val iconLine = iconGuest?.let { "Icon=$it\n" }.orEmpty()
        File(dir, desktopName).writeText(
            """
            [Desktop Entry]
            Type=Application
            Name=$displayName
            Exec="${guestPath.replace("\"", "\\\"")}" $EXTRACT_FLAG
            ${iconLine}Comment=AppImage
            Categories=AppImage;
            """.trimIndent() + "\n",
        )
    }

    internal fun sanitize(name: String): String =
        name.map { if (it.isLetterOrDigit() || it in "._-+") it else '_' }.joinToString("").ifBlank { "app" }

    internal fun installedDesktopName(fileName: String): String =
        "gn-appimage-installed-${sanitize(fileName)}.desktop"
}

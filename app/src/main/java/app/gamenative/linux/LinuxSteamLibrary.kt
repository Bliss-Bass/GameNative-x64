package app.gamenative.linux

import android.content.Context
import app.gamenative.PrefManager
import app.gamenative.service.DownloadService
import app.gamenative.service.SteamService
import com.winlator.xenvironment.ImageFs
import timber.log.Timber
import java.io.File

/**
 * Makes GameNative installs visible to Linux Steam as non-Steam shortcuts.
 *
 * Game trees stay where the downloader wrote them. PRoot binds each library
 * into the guest. Linux Steam then lists the titles the way Heroic does:
 * shortcuts.vdf entries, not Steam-owned appmanifests. HOSTNS guests still
 * need the OS inner script to grow the same bind.
 */
object LinuxSteamLibrary {
    const val GUEST_INTERNAL = "/mnt/gamenative-steam"
    const val LAUNCHER_GUEST = "/usr/local/bin/gamenative-launch"

    data class Library(
        val hostRoot: File,
        val guestRoot: String,
    )

    data class Game(
        val appId: Int,
        val name: String,
        val installDir: String,
        val library: Library,
        val source: String = "steam",
    )

    @JvmStatic
    fun prepare(context: Context, rootfs: File) {
        val libraries = libraries(context)
        libraries.forEach { library ->
            File(rootfs, library.guestRoot.trimStart('/')).mkdirs()
        }
        val games = installedGames(context, libraries)
        writeLauncher(rootfs)
        writeShortcuts(rootfs, games)
        Timber.i(
            "[LinuxSteamLibrary]: %d librar%s, %d shortcut%s",
            libraries.size,
            if (libraries.size == 1) "y" else "ies",
            games.size,
            if (games.size == 1) "" else "s",
        )
    }

    /** `--bind host:guest` arguments for every GameNative Steam library that exists. */
    @JvmStatic
    fun binds(context: Context, rootfs: File): List<String> {
        prepare(context, rootfs)
        return libraries(context).map { library ->
            Timber.i("[LinuxSteamLibrary]: binding %s at %s", library.hostRoot, library.guestRoot)
            "${library.hostRoot.absolutePath}:${library.guestRoot}"
        }
    }

    internal fun libraries(context: Context): List<Library> {
        val roots = linkedSetOf<File>()
        roots += File(context.dataDir, "Steam")
        val external = runCatching { PrefManager.externalStoragePath }.getOrDefault("")
        if (external.isNotBlank()) roots += File(external, "Steam")
        DownloadService.externalVolumePaths.forEach { volume ->
            if (volume.isNotBlank()) roots += File(volume, "Steam")
        }
        return librariesFrom(roots.filter { File(it, "steamapps/common").isDirectory })
    }

    internal fun librariesFrom(hostRoots: List<File>): List<Library> =
        hostRoots.distinctBy { it.absolutePath }.mapIndexed { index, root ->
            Library(
                hostRoot = root,
                guestRoot = if (index == 0) GUEST_INTERNAL else "$GUEST_INTERNAL-${index + 1}",
            )
        }

    internal fun installedGames(context: Context, libraries: List<Library>): List<Game> {
        val hints = appIdHints(context)
        return libraries.flatMap { library ->
            gamesIn(library, hints)
        }
    }

    internal fun gamesIn(library: Library, hints: Map<String, Pair<Int, String>>): List<Game> {
        val common = File(library.hostRoot, "steamapps/common")
        val dirs = common.listFiles { file -> file.isDirectory && !file.name.startsWith(".") }.orEmpty()
        return dirs.mapNotNull { dir ->
            val hint = hints[dir.name] ?: hints[dir.absolutePath]
            val appId = hint?.first ?: readAppId(dir) ?: return@mapNotNull null
            val name = hint?.second?.ifBlank { null } ?: dir.name
            Game(appId, name, dir.name, library)
        }.sortedBy { it.appId }
    }

    internal fun shortcutsFor(games: List<Game>): List<SteamShortcutVdf.Shortcut> {
        val exe = "\"$LAUNCHER_GUEST\""
        val startDir = "\"/usr/local/bin\""
        return games.map { game ->
            SteamShortcutVdf.Shortcut(
                appName = game.name,
                exe = exe,
                startDir = startDir,
                launchOptions = "${SteamShortcutVdf.LAUNCH_PREFIX}launch?source=${game.source}&id=${game.appId}",
                appId = SteamShortcutVdf.shortcutAppId(exe, game.name),
            )
        }
    }

    internal fun writeShortcuts(rootfs: File, games: List<Game>) {
        val generated = shortcutsFor(games)
        val steamRoot = File(rootfs, "root/.local/share/Steam").apply { mkdirs() }
        val staging = File(steamRoot, "gamenative/shortcuts.vdf")
        writeBytesIfChanged(staging, SteamShortcutVdf.write(generated))

        val userdata = File(steamRoot, "userdata")
        val users = userdata.listFiles { file -> file.isDirectory && file.name.all(Char::isDigit) }.orEmpty()
        users.forEach { user ->
            val config = File(user, "config").apply { mkdirs() }
            val file = File(config, "shortcuts.vdf")
            val existing = if (file.isFile) SteamShortcutVdf.read(file.readBytes()) else emptyList()
            writeBytesIfChanged(file, SteamShortcutVdf.write(SteamShortcutVdf.merge(existing, generated)))
        }

        val steamHome = File(rootfs, "root/.steam").apply { mkdirs() }
        linkIfMissing(File(steamHome, "steam"), "/root/.local/share/Steam")
        linkIfMissing(File(steamHome, "root"), "/root/.local/share/Steam")
    }

    internal fun writeLauncher(rootfs: File) {
        val launcher = File(rootfs, LAUNCHER_GUEST.trimStart('/'))
        launcher.parentFile?.mkdirs()
        val text = """
            |#!/bin/sh
            |# GameNative non-Steam shortcut target. Play handoff is a later slice.
            |echo "GameNative shortcut: ${'$'}*" >&2
            |exit 1
            |
        """.trimMargin()
        if (runCatching { launcher.readText() }.getOrNull() != text) {
            launcher.writeText(text)
        }
        launcher.setExecutable(true, false)
    }

    private fun appIdHints(context: Context): Map<String, Pair<Int, String>> {
        val hints = mutableMapOf<String, Pair<Int, String>>()
        wineManifestHints(context).forEach { (key, value) -> hints[key] = value }
        runCatching {
            SteamService.getAllInstalledApps().orEmpty().forEach { app ->
                if (!app.isDownloaded && !app.isImported) return@forEach
                val dir = File(SteamService.getAppDirPath(app.id))
                if (!dir.isDirectory) return@forEach
                val name = SteamService.getAppInfoOf(app.id)?.name?.ifBlank { null } ?: dir.name
                hints[dir.name] = app.id to name
                hints[dir.absolutePath] = app.id to name
            }
        }.onFailure {
            Timber.w(it, "[LinuxSteamLibrary]: installed-app lookup failed")
        }
        return hints
    }

    private fun wineManifestHints(context: Context): Map<String, Pair<Int, String>> {
        val steamapps = File(
            ImageFs.find(context).wineprefix,
            "drive_c/Program Files (x86)/Steam/steamapps",
        )
        val manifests = steamapps.listFiles { file ->
            file.isFile && file.name.startsWith("appmanifest_") && file.name.endsWith(".acf")
        }.orEmpty()
        return buildMap {
            manifests.forEach { file ->
                val text = runCatching { file.readText() }.getOrNull() ?: return@forEach
                val appId = vdfValue(text, "appid")?.toIntOrNull() ?: return@forEach
                val installDir = vdfValue(text, "installdir") ?: return@forEach
                val name = vdfValue(text, "name") ?: installDir
                put(installDir, appId to name)
            }
        }
    }

    private fun readAppId(dir: File): Int? {
        val marker = File(dir, "steam_appid.txt")
        if (!marker.isFile) return null
        return marker.readText().trim().toIntOrNull()
    }

    private fun vdfValue(text: String, key: String): String? {
        val match = Regex("\"$key\"\\s+\"([^\"]*)\"").find(text) ?: return null
        return match.groupValues[1]
    }

    private fun writeBytesIfChanged(file: File, bytes: ByteArray) {
        if (file.isFile && file.readBytes().contentEquals(bytes)) return
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
    }

    private fun linkIfMissing(link: File, target: String) {
        // Guest-absolute targets such as /root/.local/share/Steam do not resolve on the
        // Android host, so File.exists() follows the link and reports a missing file.
        if (java.nio.file.Files.exists(link.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
        runCatching { android.system.Os.symlink(target, link.absolutePath) }
            .onFailure { Timber.w("[LinuxSteamLibrary]: could not link %s: %s", link.name, it.message) }
    }
}

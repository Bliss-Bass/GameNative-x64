package app.gamenative.utils

import android.content.Context
import com.winlator.container.Container
import java.io.File
import timber.log.Timber

/**
 * Custom-game EXE launches are either a portable program or a Windows installer.
 * The choice is stored in the folder's .gamenative metadata so Play can ask once.
 */
object CustomExeLaunch {

    enum class Mode(val stored: String) {
        PORTABLE("portable"),
        INSTALLER("installer"),
        ;

        companion object {
            fun fromStored(value: String?): Mode? =
                entries.firstOrNull { it.stored.equals(value, ignoreCase = true) }
        }
    }

    data class InstallerResult(
        val executablePath: String?,
        val candidates: List<String>,
        val displayName: String? = null,
    )

    data class PreparedExe(
        val folder: File,
        val exeName: String,
    )

    fun modeOf(folder: File): Mode? = Mode.fromStored(GameMetadataManager.read(folder)?.exeMode)

    fun openedExe(folder: File): String? =
        GameMetadataManager.read(folder)?.openedExe?.takeIf { it.isNotBlank() }

    fun rememberOpenedExe(folder: File, exeName: String?) {
        val name = exeName?.substringAfterLast('/')?.substringAfterLast('\\')?.trim().orEmpty()
        if (name.isEmpty()) return
        val appId = GameMetadataManager.getAppId(folder) ?: return
        GameMetadataManager.update(folder, appId = appId, openedExe = name)
    }

    fun displayNameOf(folder: File): String? =
        GameMetadataManager.read(folder)?.displayName?.takeIf { it.isNotBlank() }

    /**
     * Place an Android-opened EXE in a library folder. A lone installer sitting in
     * Downloads should not import the whole Download directory as the game.
     */
    fun prepareOpenedExe(context: Context, source: File): PreparedExe? {
        if (!source.isFile) return null
        val parent = source.parentFile ?: return null
        val folder = if (shouldIsolateOpenedExe(parent, source)) {
            dedicatedFolder(context, source).also { destDir ->
                destDir.mkdirs()
                val dest = File(destDir, source.name)
                if (dest.canonicalFile != source.canonicalFile) {
                    source.copyTo(dest, overwrite = true)
                }
            }
        } else {
            parent
        }
        return PreparedExe(folder, source.name)
    }

    fun hostFileForLaunchExe(container: Container, folder: File, exePath: String): File? {
        if (exePath.isBlank()) return null
        if (ContainerUtils.isAbsoluteWindowsPath(exePath)) {
            val drive = exePath.substring(0, 1).uppercase()
            val rest = exePath.substring(2).trimStart('\\', '/').replace('\\', '/')
            return when (drive) {
                "C" -> File(container.rootDir, ".wine/drive_c/$rest")
                "A" -> File(folder, rest)
                else -> null
            }?.takeIf { it.isFile }
        }
        return File(folder, exePath.replace('/', File.separatorChar)).takeIf { it.isFile }
    }

    fun setMode(folder: File, mode: Mode) {
        val appId = GameMetadataManager.getAppId(folder) ?: return
        GameMetadataManager.update(folder, appId = appId, exeMode = mode.stored)
    }

    fun launchExeFor(folder: File, container: Container): String {
        openedExe(folder)?.let { name ->
            val file = File(folder, name)
            if (file.isFile) return name
        }
        val configured = container.executablePath
        if (configured.isNotBlank()) return configured
        return CustomGameScanner.findUniqueExeRelativeToFolder(folder).orEmpty()
    }

    fun applyPortable(folder: File, container: Container) {
        setMode(folder, Mode.PORTABLE)
        val exe = launchExeFor(folder, container)
        if (exe.isNotBlank()) {
            container.executablePath = exe
            container.saveData()
        }
    }

    fun applyInstaller(folder: File, container: Container) {
        setMode(folder, Mode.INSTALLER)
        val exe = launchExeFor(folder, container)
        if (exe.isNotBlank()) {
            container.executablePath = exe
            container.saveData()
        }
    }

    fun snapshotExecutables(container: Container): Set<String> =
        collectExecutables(container).map { it.lowercase() }.toSet()

    /**
     * After an installer exits, prefer a newly appeared game EXE on C: or A:.
     * Returns the chosen Windows path, or the candidate list when the choice is ambiguous.
     */
    fun finishInstaller(container: Container, before: Set<String>): InstallerResult {
        val installerName = container.executablePath
            .substringAfterLast('/')
            .substringAfterLast('\\')
        val after = collectExecutables(container)
        val fresh = after.filter { path ->
            path.lowercase() !in before && isGameCandidate(path, installerName)
        }
        val pool = fresh.ifEmpty {
            after.filter { path -> isGameCandidate(path, installerName) }
        }
        val chosen = when {
            pool.size == 1 -> pool.first()
            pool.isEmpty() -> null
            else -> pool.minByOrNull { rank(it) }
        }
        if (chosen != null && pool.size == 1) {
            container.executablePath = chosen
            container.saveData()
            Timber.i("[CustomExeLaunch]: installer finished, launch exe now %s", chosen)
            return InstallerResult(chosen, pool, displayNameForWindowsPath(chosen))
        }
        if (chosen != null && pool.size > 1) {
            container.executablePath = chosen
            container.saveData()
            Timber.i("[CustomExeLaunch]: installer finished, picked %s from %s", chosen, pool)
            return InstallerResult(chosen, pool, displayNameForWindowsPath(chosen))
        }
        return InstallerResult(null, pool)
    }

    fun finishInstallerIfNeeded(context: Context, appId: String, before: Set<String>?): InstallerResult? {
        if (!appId.startsWith("CUSTOM_GAME_")) return null
        val folderPath = CustomGameScanner.getFolderPathFromAppId(appId) ?: return null
        val folder = File(folderPath)
        if (modeOf(folder) != Mode.INSTALLER) return null
        val container = ContainerUtils.getOrCreateContainer(context, appId)
        val current = container.executablePath
        if (ContainerUtils.isAbsoluteWindowsPath(current) && current.startsWith("C:", ignoreCase = true)) {
            if (displayNameOf(folder).isNullOrBlank()) {
                applyInstalledIdentity(folder, container, current)
            }
            return null
        }
        val result = finishInstaller(container, before ?: emptySet())
        result.executablePath?.let { chosen ->
            applyInstalledIdentity(folder, container, chosen, result.displayName)
        }
        return result
    }

    fun applyInstalledIdentity(
        folder: File,
        container: Container,
        windowsPath: String,
        displayName: String? = displayNameForWindowsPath(windowsPath),
    ) {
        val appId = GameMetadataManager.getAppId(folder) ?: return
        val name = displayName?.takeIf { it.isNotBlank() } ?: return
        GameMetadataManager.update(folder, appId = appId, displayName = name)
        val host = hostFileForLaunchExe(container, folder, windowsPath) ?: return
        val outIco = File(folder, "installed.extracted.ico")
        runCatching { ExeIconExtractor.tryExtractMainIcon(host, outIco) }
        CustomGameScanner.invalidateCache()
    }

    internal fun displayNameForWindowsPath(windowsPath: String): String {
        val fileName = windowsPath.substringAfterLast('/').substringAfterLast('\\')
        return fileName.substringBeforeLast('.').ifBlank { fileName }
    }

    internal fun shouldIsolateOpenedExe(parent: File, exe: File): Boolean {
        if (parent.name.equals("linux-open", ignoreCase = true)) return true
        val dropNames = setOf("download", "downloads", "documents")
        return parent.name.lowercase() in dropNames
    }

    private fun dedicatedFolder(context: Context, source: File): File {
        val stem = source.nameWithoutExtension.ifBlank { "exe" }
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
        val root = File(CustomGameScanner.importRootPath).apply { mkdirs() }
        return File(root, stem)
    }

    internal fun isGameCandidate(path: String, installerName: String): Boolean {
        val fileName = path.substringAfterLast('/').substringAfterLast('\\')
        if (!fileName.endsWith(".exe", ignoreCase = true)) return false
        if (fileName.startsWith("unins", ignoreCase = true)) return false
        if (installerName.isNotBlank() && fileName.equals(installerName, ignoreCase = true)) return false
        val lower = fileName.lowercase()
        if (lower.contains("vcredist") || lower.contains("vc_redist") ||
            lower.contains("dxsetup") || lower.contains("unitycrash")
        ) {
            return false
        }
        return true
    }

    private fun collectExecutables(container: Container): List<String> {
        val found = linkedSetOf<String>()
        ContainerUtils.scanExecutablesInADrive(container.drives).forEach { rel ->
            found += rel.replace('/', '\\')
        }
        val driveC = File(container.rootDir, ".wine/drive_c")
        listOf("Program Files", "Program Files (x86)").forEach { rootName ->
            val root = File(driveC, rootName)
            scanExe(root, driveC, 0).forEach { file ->
                val rel = file.relativeTo(driveC).invariantSeparatorsPath.replace('/', '\\')
                found += "C:\\$rel"
            }
        }
        return found.toList()
    }

    private fun scanExe(dir: File, base: File, depth: Int): List<File> {
        if (depth > 6 || !dir.isDirectory) return emptyList()
        val out = mutableListOf<File>()
        dir.listFiles()?.forEach { child ->
            when {
                child.isDirectory -> out += scanExe(child, base, depth + 1)
                child.isFile && child.name.endsWith(".exe", ignoreCase = true) -> out += child
            }
        }
        return out
    }

    private fun rank(path: String): Int {
        val name = path.substringAfterLast('/').substringAfterLast('\\').lowercase()
        return when {
            name.contains("game") -> 0
            name.contains("start") -> 1
            name.contains("launcher") -> 2
            else -> 3
        }
    }
}

package app.gamenative.linux

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * The desktops the "Linux desktop" window can run, and which one it runs.
 *
 * The picker lists whatever is installed: Ubuntu's built-in Openbox session, plus every
 * `.desktop` entry under `/usr/share/xsessions` (and `/usr/local/share/xsessions`) in the
 * distro. Optional [Session] packs remain only as one-tap installs for common desktops; they
 * are not a second picker.
 *
 * Full desktops run over Xtigervnc: the Android X server lacks the extensions a compositing
 * window manager probes for. None of them may start systemd or a compositor: there is no init
 * under PRoot, and a compositor has no GPU path through RFB ([prepare] / [prepareEntry]).
 */
object LinuxDesktopSessions {

    /**
     * One-tap install packs for common desktops. The live picker uses [DesktopEntry] discovery
     * instead of this enum.
     */
    enum class Session(
        val id: String,
        val displayName: String,
        /** Guest path proving it is installed. */
        val binary: String,
        /** The session command, run under dbus-launch; null for openbox, which GameNative assembles itself. */
        val command: String?,
    ) {
        OPENBOX("openbox", "Openbox", "usr/bin/openbox", null),
        KDE("kde", "KDE Plasma", "usr/bin/startplasma-x11", "/usr/bin/startplasma-x11"),
        XFCE("xfce", "Xfce", "usr/bin/startxfce4", "/usr/bin/startxfce4"),
        LXQT("lxqt", "LXQt", "usr/bin/startlxqt", "/usr/bin/startlxqt"),
        ;

        companion object {
            fun byId(id: String?): Session? = entries.firstOrNull { it.id == id }
        }
    }

    /**
     * A desktop the user can open: either Ubuntu's built-in Openbox path, or a discovered
     * xsessions entry (Plasma, Xfce, MATE, a custom `.desktop`, …).
     */
    data class DesktopEntry(
        val id: String,
        val displayName: String,
        /** Guest command from the `.desktop` Exec= line; null for built-in Openbox. */
        val exec: String?,
        val isBuiltInOpenbox: Boolean = false,
    ) {
        companion object {
            val OPENBOX = DesktopEntry("openbox", "Openbox", exec = null, isBuiltInOpenbox = true)
        }
    }

    /** What the session window opens: [distroId]'s rootfs running [entry]. */
    data class Target(val distroId: String, val entry: DesktopEntry) {
        /** Whether this is the original desktop, which keeps the user's display backend choice. */
        val isBuiltIn: Boolean
            get() = distroId == LinuxDistroCatalog.UBUNTU && entry.isBuiltInOpenbox
    }

    private val XSESSIONS_DIRS = listOf("usr/share/xsessions", "usr/local/share/xsessions")

    private const val PREFS = "linux_desktop_sessions"
    private const val KEY_DISTRO = "distro"
    private const val KEY_AT_BOOT = "at_boot"

    /**
     * Seconds linux-services waits after boot before opening the desktop when [atBoot] is on.
     * Gives the UI and displays time to settle; keeps idle cost off the critical boot path.
     */
    const val AT_BOOT_DELAY_SEC = 20

    /** X server binaries by name: Debian's packaging renames TigerVNC's Xvnc. */
    val X_SERVERS = listOf("usr/bin/Xtigervnc", "usr/bin/Xvnc")

    private val lock = Mutex()

    /**
     * Packages every desktop needs besides itself in a distro other than Ubuntu: the X server,
     * a session bus, xsetroot, and the fonts nothing else pulls in with recommends off. Alpine
     * also lacks zone data, without which the panel clock ignores TZ and shows UTC.
     */
    private fun basePackages(packageManager: LinuxPackageManager): List<String> = when (packageManager) {
        LinuxPackageManager.APT ->
            listOf("tigervnc-standalone-server", "dbus-x11", "x11-xserver-utils", "xfonts-base", "fonts-dejavu-core")
        LinuxPackageManager.PACMAN -> listOf("tigervnc", "dbus", "xorg-xsetroot", "xorg-fonts-misc", "ttf-dejavu")
        LinuxPackageManager.DNF ->
            listOf("tigervnc-server-minimal", "dbus-x11", "xsetroot", "xorg-x11-fonts-misc", "dejavu-sans-fonts")
        LinuxPackageManager.APK -> listOf("tigervnc", "dbus-x11", "xsetroot", "font-misc-misc", "font-dejavu", "tzdata")
    }

    /** The session's own packages, which are what removing it takes away. */
    fun packages(session: Session, packageManager: LinuxPackageManager): List<String> = when (session) {
        Session.OPENBOX -> listOf("openbox", "tint2", "xterm")
        Session.KDE -> when (packageManager) {
            // plasma-workspace carries startplasma-x11 and the session scripts; plasma-desktop
            // alone can leave a half install that looks present (kwin) but never reaches a shell.
            LinuxPackageManager.APT ->
                listOf("plasma-desktop", "plasma-workspace", "kwin-x11", "konsole", "dbus-x11")
            LinuxPackageManager.PACMAN -> listOf("plasma-desktop", "kwin", "konsole")
            LinuxPackageManager.DNF -> listOf("plasma-workspace-x11", "kwin-x11", "konsole")
            LinuxPackageManager.APK -> listOf("plasma-desktop", "kwin", "konsole", "dbus-x11")
        }
        Session.XFCE -> when (packageManager) {
            LinuxPackageManager.APT, LinuxPackageManager.APK -> listOf("xfce4", "xfce4-terminal")
            LinuxPackageManager.PACMAN -> listOf("xfce4")
            LinuxPackageManager.DNF ->
                listOf("xfce4-session", "xfwm4", "xfce4-panel", "xfdesktop", "xfce4-settings", "xfce4-terminal", "Thunar")
        }
        Session.LXQT -> when (packageManager) {
            LinuxPackageManager.APT -> listOf("lxqt-core", "openbox", "qterminal")
            LinuxPackageManager.PACMAN -> listOf("lxqt", "openbox")
            LinuxPackageManager.DNF ->
                listOf("lxqt-session", "lxqt-panel", "lxqt-config", "pcmanfm-qt", "qterminal", "openbox")
            LinuxPackageManager.APK -> listOf("lxqt-desktop", "openbox", "qterminal")
        }
    }

    /**
     * The distro the desktop window opens in: the user's choice while it is installed and supported,
     * else the default distro.
     */
    fun desktopDistro(context: Context): String =
        prefs(context).getString(KEY_DISTRO, null)
            ?.takeIf { LinuxDistros.isIntegrated(context, it) }
            ?: LinuxDistros.defaultId(context)

    fun setDesktopDistro(context: Context, distroId: String) {
        prefs(context).edit().putString(KEY_DISTRO, distroId).apply()
    }

    /**
     * Whether linux-services should open the chosen Linux desktop once per boot.
     * Off by default: a full desktop holds an X server and session for the whole boot.
     */
    fun atBoot(context: Context): Boolean = prefs(context).getBoolean(KEY_AT_BOOT, false)

    fun setAtBoot(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AT_BOOT, enabled).apply()
    }

    /** [distroId]'s session pack id while that pack is installed; used by install helpers. */
    fun selected(context: Context, distroId: String): Session =
        Session.byId(prefs(context).getString(sessionKey(distroId), null))
            ?.takeIf { isInstalled(context, distroId, it) }
            ?: Session.OPENBOX

    fun select(context: Context, distroId: String, session: Session) {
        selectEntry(context, distroId, session.id)
    }

    /** Installed desktops for [distroId]: Ubuntu's built-in Openbox plus xsessions. */
    fun installedEntries(context: Context, distroId: String): List<DesktopEntry> {
        val out = linkedMapOf<String, DesktopEntry>()
        if (distroId == LinuxDistroCatalog.UBUNTU && LinuxRootfs.hasDisplaySession(context)) {
            out[DesktopEntry.OPENBOX.id] = DesktopEntry.OPENBOX
        }
        val rootfs = LinuxDistros.installedRootfs(context, distroId) ?: return out.values.toList()
        for (rel in XSESSIONS_DIRS) {
            val dir = File(rootfs, rel)
            if (!dir.isDirectory) continue
            dir.listFiles()?.sortedBy { it.name }?.forEach { file ->
                if (!file.isFile || !file.name.endsWith(".desktop")) return@forEach
                parseXsession(file)?.let { out.putIfAbsent(it.id, it) }
            }
        }
        return out.values.toList()
    }

    /** [distroId]'s chosen desktop while it is still installed, else the first available entry. */
    fun selectedEntry(context: Context, distroId: String): DesktopEntry {
        val installed = installedEntries(context, distroId)
        val preferred = prefs(context).getString(sessionKey(distroId), null)
        return installed.firstOrNull { it.id == preferred }
            ?: installed.firstOrNull { it.isBuiltInOpenbox }
            ?: installed.firstOrNull()
            ?: DesktopEntry.OPENBOX
    }

    fun selectEntry(context: Context, distroId: String, entryId: String) {
        prefs(context).edit().putString(sessionKey(distroId), entryId).apply()
    }

    /** Drops [distroId]'s desktop choices once it is removed, so a reinstall starts from the defaults. */
    fun forget(context: Context, distroId: String) {
        val prefs = prefs(context)
        prefs.edit().apply {
            remove(sessionKey(distroId))
            if (prefs.getString(KEY_DISTRO, null) == distroId) remove(KEY_DISTRO)
        }.apply()
    }

    fun target(context: Context): Target {
        val distroId = desktopDistro(context)
        return Target(distroId, selectedEntry(context, distroId))
    }

    fun isInstalled(context: Context, distroId: String, session: Session): Boolean {
        if (distroId == LinuxDistroCatalog.UBUNTU && session == Session.OPENBOX) {
            return LinuxRootfs.hasDisplaySession(context)
        }
        val rootfs = LinuxDistros.installedRootfs(context, distroId) ?: return false
        return File(rootfs, session.binary).exists() && X_SERVERS.any { File(rootfs, it).exists() }
    }

    fun isEntryAvailable(context: Context, distroId: String, entry: DesktopEntry): Boolean =
        installedEntries(context, distroId).any { it.id == entry.id }

    private fun parseXsession(file: File): DesktopEntry? {
        var name: String? = null
        var exec: String? = null
        var hidden = false
        var noDisplay = false
        try {
            file.bufferedReader().useLines { lines ->
                for (raw in lines) {
                    val line = raw.trim()
                    when {
                        line.startsWith("#") || line.isEmpty() || line.startsWith("[") -> Unit
                        line.startsWith("Name=") && !line.startsWith("Name[") ->
                            name = line.substringAfter('=').trim().ifEmpty { null }
                        line.startsWith("Exec=") ->
                            exec = stripDesktopFieldCodes(line.substringAfter('=').trim()).ifEmpty { null }
                        line.equals("Hidden=true", ignoreCase = true) -> hidden = true
                        line.equals("NoDisplay=true", ignoreCase = true) -> noDisplay = true
                    }
                }
            }
        } catch (e: IOException) {
            Timber.w(e, "Failed reading xsession %s", file)
            return null
        }
        if (hidden || noDisplay || exec == null) return null
        val id = file.name.removeSuffix(".desktop")
        return DesktopEntry(id = id, displayName = name ?: id, exec = exec)
    }

    /** Drop FreeDesktop Exec field codes (`%f`, `%U`, …) so the command is shell-safe. */
    private fun stripDesktopFieldCodes(exec: String): String =
        exec.replace(Regex("""%(?:[fFuUdDnNickvm]|%[a-zA-Z])"""), "").trim()

    /** Installs [session] into [distroId], with the X server and session bus it needs. */
    suspend fun install(
        context: Context,
        distroId: String,
        session: Session,
        onProgress: (LinuxRootfs.Progress) -> Unit = {},
    ): Result<Unit> = withContext(Dispatchers.IO) {
        lock.withLock {
            runCatching {
                val distro = LinuxDistroCatalog.byId(distroId) ?: throw IOException("Unknown distro $distroId")
                val rootfs = LinuxDistros.installedRootfs(context, distroId)
                    ?: throw IOException("${distro.displayName} is not installed")
                val pm = distro.packageManager
                // Ubuntu's graphical session already brought the X server and bus in.
                val wanted = packages(session, pm) +
                    if (distroId == LinuxDistroCatalog.UBUNTU) emptyList() else basePackages(pm)

                val label = "Installing ${session.displayName} in ${distro.displayName}"
                onProgress(LinuxRootfs.Progress(label, -1f))
                pm.refresh?.let { LinuxDistros.runPackageManager(context, rootfs, pm, it) }
                val output = LinuxDistros.runPackageManager(context, rootfs, pm, pm.install + wanted)
                // Judged by what landed: the launcher folds the exit status into the output.
                if (!isInstalled(context, distroId, session)) {
                    Timber.w("[LinuxDesktopSessions]: %s output:\n%s", label, output.takeLast(4_000))
                    throw IOException("$label failed: ${lastLine(output)}")
                }
                prepare(rootfs, session)
                Timber.i("[LinuxDesktopSessions]: %s installed in %s", session.id, distroId)
            }.onFailure { Timber.e(it, "[LinuxDesktopSessions]: %s install in %s failed", session.id, distroId) }
        }
    }

    /**
     * Removes [session]'s own packages from [distroId]. Openbox stays in Ubuntu, where it is part
     * of the graphical session the app windows need.
     */
    suspend fun remove(context: Context, distroId: String, session: Session): Result<Unit> = withContext(Dispatchers.IO) {
        lock.withLock {
            runCatching {
                require(!(distroId == LinuxDistroCatalog.UBUNTU && session == Session.OPENBOX)) {
                    "Openbox is part of Ubuntu's graphical session"
                }
                val distro = LinuxDistroCatalog.byId(distroId) ?: throw IOException("Unknown distro $distroId")
                val rootfs = LinuxDistros.installedRootfs(context, distroId)
                    ?: throw IOException("${distro.displayName} is not installed")
                val output = LinuxDistros.runPackageManager(
                    context, rootfs, distro.packageManager,
                    distro.packageManager.remove + packages(session, distro.packageManager),
                )
                if (File(rootfs, session.binary).exists()) {
                    Timber.w("[LinuxDesktopSessions]: removing %s:\n%s", session.id, output.takeLast(4_000))
                    throw IOException("Removing ${session.displayName} failed: ${lastLine(output)}")
                }
                val preferred = prefs(context).getString(sessionKey(distroId), null)
                val preferredMatches = preferred != null && (
                    preferred == session.id ||
                        installedEntries(context, distroId)
                            .firstOrNull { it.id == preferred }
                            ?.let { matchingPack(it) == session } == true
                    )
                if (preferredMatches) {
                    prefs(context).edit().remove(sessionKey(distroId)).apply()
                }
            }.onFailure { Timber.e(it, "[LinuxDesktopSessions]: %s removal from %s failed", session.id, distroId) }
        }
    }

    fun lastLine(output: String): String = output.lines().lastOrNull { it.isNotBlank() }.orEmpty()

    /**
     * Turns off what cannot work under PRoot, before every start: a compositor (no GPU path over
     * RFB) and Plasma's systemd boot (no init).
     *
     * Non-KDE desktops still use write-if-absent so an in-desktop preference sticks. Plasma's
     * required keys are forced every start: a prior Plasma run often writes
     * {@code systemdBoot=true} / compositing on, and leave-if-absent then never recovers.
     */
    fun prepare(rootfs: File, session: Session) {
        fun writeIfAbsent(path: String, text: String) {
            val file = File(rootfs, path)
            if (file.exists()) return
            file.parentFile?.mkdirs()
            file.writeText(text)
        }
        when (session) {
            Session.OPENBOX -> LinuxDesktopConfig.writeWindowManagerConfigs(rootfs)
            Session.KDE -> {
                upsertIni(
                    File(rootfs, "root/.config/startkderc"),
                    "General",
                    mapOf("systemdBoot" to "false"),
                )
                upsertIni(
                    File(rootfs, "root/.config/kwinrc"),
                    "Compositing",
                    mapOf(
                        "Enabled" to "false",
                        // XRender/QPainter path; OpenGL fails without a real GPU over RFB.
                        "Backend" to "XRender",
                    ),
                )
            }
            Session.XFCE -> writeIfAbsent(
                "root/.config/xfce4/xfconf/xfce-perchannel-xml/xfwm4.xml",
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <channel name="xfwm4" version="1.0">
                  <property name="general" type="empty">
                    <property name="use_compositing" type="bool" value="false"/>
                  </property>
                </channel>
                """.trimIndent() + "\n",
            )
            Session.LXQT -> writeIfAbsent("root/.config/lxqt/session.conf", "[General]\nwindow_manager=openbox\n")
        }
    }

    /** The session command line and environment, for a desktop other than openbox. */
    fun launch(session: Session): Pair<String, Map<String, String>> {
        val command = checkNotNull(session.command) { "openbox is started by the display session" }
        return launchCommand(command, sessionHint = session, desktopSessionId = session.id)
    }

    /** Adapts [entry] the same way as its matching install pack, when we recognize it. */
    fun prepareEntry(rootfs: File, entry: DesktopEntry) {
        sessionHintFor(entry)?.let { prepare(rootfs, it) }
            ?: run {
                // Unknown DE: still seed openbox configs if Exec looks like a WM-only session.
                if (entry.exec?.contains("openbox", ignoreCase = true) == true) {
                    prepare(rootfs, Session.OPENBOX)
                }
            }
    }

    /** Session command + env for a discovered xsessions entry (not the built-in Openbox path). */
    fun launchEntry(entry: DesktopEntry): Pair<String, Map<String, String>> {
        val command = checkNotNull(entry.exec) { "openbox is started by the display session" }
        return launchCommand(command, sessionHint = sessionHintFor(entry), desktopSessionId = entry.id)
    }

    private fun launchCommand(
        command: String,
        sessionHint: Session?,
        desktopSessionId: String,
    ): Pair<String, Map<String, String>> {
        val desktop = when (sessionHint) {
            Session.KDE -> "KDE"
            Session.XFCE -> "XFCE"
            Session.LXQT -> "LXQt"
            Session.OPENBOX -> "Openbox"
            null -> desktopSessionId
        }
        val env = mutableMapOf(
            "XDG_SESSION_TYPE" to "x11",
            "XDG_CURRENT_DESKTOP" to desktop,
            "KWIN_COMPOSE" to "N",
            "DESKTOP_SESSION" to desktopSessionId,
        )
        if (sessionHint == Session.KDE) {
            // startplasma still probes OpenGL; without a GPU path kwin must stay on X11 software.
            env["KDEWM"] = "kwin_x11"
            env["KWIN_COMPOSE"] = "N"
            env["QT_XCB_GL_INTEGRATION"] = "none"
            env["QT_QPA_PLATFORM"] = "xcb"
        }
        return "/usr/bin/dbus-launch --exit-with-session $command" to env
    }

    /**
     * Install pack that matches [entry], when Exec/id looks like KDE/Xfce/LXQt/Openbox.
     * Used to remove the right packages after picking a discovered xsession.
     */
    fun matchingPack(entry: DesktopEntry): Session? = sessionHintFor(entry)

    /** Maps a discovered entry onto an install pack when Exec/id looks familiar. */
    private fun sessionHintFor(entry: DesktopEntry): Session? {
        if (entry.isBuiltInOpenbox) return Session.OPENBOX
        Session.byId(entry.id)?.let { return it }
        val haystack = "${entry.id} ${entry.exec.orEmpty()}".lowercase()
        return when {
            "startplasma" in haystack || "plasma" in haystack -> Session.KDE
            "startxfce" in haystack || "xfce" in haystack -> Session.XFCE
            "startlxqt" in haystack || "lxqt" in haystack -> Session.LXQT
            "openbox" in haystack -> Session.OPENBOX
            else -> null
        }
    }

    /** After installing [session], the xsessions entry that should become the selection. */
    fun entryAfterInstall(context: Context, distroId: String, session: Session): DesktopEntry? {
        val installed = installedEntries(context, distroId)
        return installed.firstOrNull { matchingPack(it) == session && !it.isBuiltInOpenbox }
            ?: installed.firstOrNull { it.id == session.id }
    }

    /**
     * Ensures [values] exist under [section] in a minimal INI file. Other sections and unknown
     * keys are preserved. Creates the file when missing.
     */
    internal fun upsertIni(file: File, section: String, values: Map<String, String>) {
        file.parentFile?.mkdirs()
        val sectionHeader = "[$section]"
        val lines = if (file.isFile) file.readLines().toMutableList() else mutableListOf()
        var index = lines.indexOfFirst { it.trim() == sectionHeader }
        if (index < 0) {
            if (lines.isNotEmpty() && lines.last().isNotBlank()) lines.add("")
            lines.add(sectionHeader)
            index = lines.lastIndex
            values.forEach { (k, v) -> lines.add("$k=$v") }
            file.writeText(lines.joinToString("\n", postfix = "\n"))
            return
        }
        var cursor = index + 1
        val present = mutableSetOf<String>()
        while (cursor < lines.size) {
            val trimmed = lines[cursor].trim()
            if (trimmed.startsWith("[")) break
            val key = trimmed.substringBefore('=', missingDelimiterValue = "").trim()
            if (key in values) {
                lines[cursor] = "$key=${values.getValue(key)}"
                present += key
            }
            cursor++
        }
        val missing = values.keys - present
        if (missing.isNotEmpty()) {
            val insertAt = cursor
            missing.forEachIndexed { i, key ->
                lines.add(insertAt + i, "$key=${values.getValue(key)}")
            }
        }
        file.writeText(lines.joinToString("\n", postfix = "\n"))
    }

    private fun sessionKey(distroId: String) = "session.$distroId"

    private fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

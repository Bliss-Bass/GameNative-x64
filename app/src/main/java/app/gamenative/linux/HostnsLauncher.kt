package app.gamenative.linux

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import timber.log.Timber

/**
 * Spawns guests via Bass `gamenative-hostnsd` (root init daemon) through the unprivileged
 * `/system/bin/gamenative-hostns-client` proxy. App processes have NO_NEW_PRIVS, so the
 * setuid wrapper cannot elevate.
 */
object HostnsLauncher {

    private const val CLIENT = "/system/bin/gamenative-hostns-client"
    private const val SOCK = "gamenative_hostns"

    private val directPids = ConcurrentHashMap<Int, Process>()

    fun start(
        context: Context,
        argv: String,
        tag: String,
        cwd: String = LinuxProgramLauncher.GUEST_HOME,
        extraEnv: Map<String, String> = emptyMap(),
        rootfs: File = LinuxRootfs.rootfsDir(context),
        display: String? = null,
        displaySocketDir: File? = null,
    ): Process? {
        val tokens = tokenize(LinuxProgramLauncher.argvForRootGuest(argv))
        if (tokens.isEmpty()) return null
        if (!File(CLIENT).canExecute()) {
            Timber.e("[HostnsLauncher]: %s missing", CLIENT)
            return null
        }

        val overlay = LinuxBackend.overlayDir(context, distroIdFor(rootfs, context))
        val sound = LinuxPulse.hostSocketDir(context).apply { mkdirs() }
        val cmd = buildList {
            add(CLIENT)
            add("exec")
            add("--rootfs"); add(rootfs.absolutePath)
            add("--overlay"); add(overlay.absolutePath)
            add("--cwd"); add(cwd)
            val disp = display ?: extraEnv["DISPLAY"]
            if (!disp.isNullOrBlank()) {
                add("--display"); add(disp)
            }
            // Android-X / Wine ImageFs sockets; TigerVNC uses sockets inside the overlay instead.
            if (displaySocketDir != null && displaySocketDir.isDirectory) {
                add("--x11-unix"); add(displaySocketDir.absolutePath)
            }
            add("--sound"); add(sound.absolutePath)
            add("--")
            addAll(tokens)
        }

        Timber.i("[HostnsLauncher]: start %s", cmd.joinToString(" "))
        val process = runCatching {
            ProcessBuilder(cmd).redirectErrorStream(true).start()
        }.onFailure { Timber.e(it, "[HostnsLauncher]: start failed") }.getOrNull()
            ?: return null

        val pid = LinuxProgramLauncher.pidOf(process)
        if (pid > 0) directPids[pid] = process
        drain(process, tag)
        return process
    }

    fun exec(
        context: Context,
        argv: String,
        cwd: String = LinuxProgramLauncher.GUEST_HOME,
        rootfs: File = LinuxRootfs.rootfsDir(context),
        display: String? = null,
        displaySocketDir: File? = null,
        onTerminated: ((Int) -> Unit)? = null,
    ): Int {
        val process = start(
            context, argv, tag = "hostns-exec", cwd = cwd, rootfs = rootfs,
            display = display, displaySocketDir = displaySocketDir,
        ) ?: return -1
        val pid = LinuxProgramLauncher.pidOf(process)
        Thread({
            val code = runCatching { process.waitFor() }.getOrDefault(-1)
            directPids.remove(pid)
            onTerminated?.invoke(code)
        }, "hostns-wait-$pid").apply { isDaemon = true }.start()
        return pid
    }

    fun stopPid(pid: Int): Boolean {
        val p = directPids.remove(pid) ?: return false
        p.destroy()
        runCatching { p.destroyForcibly() }
        return true
    }

    fun trackedPids(): Set<Int> = directPids.keys.toSet()

    fun daemonProbe(): String? = runCatching {
        val sock = LocalSocket()
        sock.connect(LocalSocketAddress(SOCK, LocalSocketAddress.Namespace.RESERVED))
        sock.outputStream.write("probe\n".toByteArray())
        sock.outputStream.flush()
        sock.inputStream.bufferedReader().readText().also { sock.close() }
    }.onFailure {
        Timber.w(it, "[HostnsLauncher]: daemon probe failed")
    }.getOrNull()

    private fun tokenize(argv: String): List<String> =
        argv.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    private fun distroIdFor(rootfs: File, context: Context): String {
        val ubuntu = LinuxRootfs.rootfsDir(context).absolutePath
        if (rootfs.absolutePath == ubuntu) return LinuxDistroCatalog.UBUNTU
        return rootfs.parentFile?.name ?: "unknown"
    }

    private fun drain(process: Process, tag: String) {
        Thread({
            runCatching {
                process.inputStream.bufferedReader().forEachLine { Timber.i("[%s]: %s", tag, it) }
            }
        }, "drain-hostns-$tag").apply { isDaemon = true }.start()
    }
}

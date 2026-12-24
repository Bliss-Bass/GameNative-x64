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
        keepRoot: Boolean = false,
        drainOutput: Boolean = true,
    ): Process? {
        val tokens = tokenize(LinuxProgramLauncher.argvForRootGuest(argv))
        if (tokens.isEmpty()) return null
        if (!File(CLIENT).canExecute()) {
            Timber.e("[HostnsLauncher]: %s missing", CLIENT)
            return null
        }

        val overlay = LinuxBackend.overlayDir(context, distroIdFor(rootfs, context))
        LinuxSteamLibrary.prepare(context, rootfs)
        val sound = LinuxPulse.hostSocketDir(context).apply { mkdirs() }
        val envFile = writeEnvFile(overlay, extraEnv, displaySocketDir != null)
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
            if (envFile != null) {
                add("--env-file"); add(envFile.absolutePath)
            }
            if (keepRoot) add("--keep-root")
            add("--")
            addAll(tokens)
        }

        Timber.i("[HostnsLauncher]: start %s", cmd.joinToString(" "))
        val process = runCatching {
            ProcessBuilder(cmd).redirectErrorStream(true).start()
        }.onFailure {
            Timber.e(it, "[HostnsLauncher]: start failed")
            envFile?.delete()
        }.getOrNull()
            ?: return null

        val pid = LinuxProgramLauncher.pidOf(process)
        if (pid > 0) directPids[pid] = process
        if (drainOutput) drain(process, tag)
        return process
    }

    fun exec(
        context: Context,
        argv: String,
        cwd: String = LinuxProgramLauncher.GUEST_HOME,
        rootfs: File = LinuxRootfs.rootfsDir(context),
        display: String? = null,
        displaySocketDir: File? = null,
        keepRoot: Boolean = false,
        onTerminated: ((Int) -> Unit)? = null,
    ): Int {
        val process = start(
            context, argv, tag = "hostns-exec", cwd = cwd, rootfs = rootfs,
            display = display, displaySocketDir = displaySocketDir, keepRoot = keepRoot,
        ) ?: return -1
        val pid = LinuxProgramLauncher.pidOf(process)
        Thread({
            val code = runCatching { process.waitFor() }.getOrDefault(-1)
            directPids.remove(pid)
            onTerminated?.invoke(code)
        }, "hostns-wait-$pid").apply { isDaemon = true }.start()
        return pid
    }

    /**
     * Runs [argv] to completion (optionally as real root) and returns the exit code.
     * Does not log stdout line-by-line — callers that must not leak secrets use this.
     */
    fun runAwait(
        context: Context,
        argv: String,
        cwd: String = LinuxProgramLauncher.GUEST_HOME,
        rootfs: File = LinuxRootfs.rootfsDir(context),
        keepRoot: Boolean = false,
        timeoutSeconds: Int = 60,
    ): Int {
        val process = start(
            context = context,
            argv = argv,
            tag = "hostns-await",
            cwd = cwd,
            rootfs = rootfs,
            keepRoot = keepRoot,
            drainOutput = false,
        ) ?: return -1
        val pid = LinuxProgramLauncher.pidOf(process)
        // Discard stdout without Timber (callers may be applying secrets).
        Thread({
            runCatching {
                val buf = ByteArray(4096)
                while (process.inputStream.read(buf) >= 0) {
                    // drop
                }
            }
        }, "hostns-await-drain").apply { isDaemon = true }.start()
        return try {
            val finished = process.waitFor(timeoutSeconds.toLong(), java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                -1
            } else {
                process.exitValue()
            }
        } finally {
            directPids.remove(pid)
        }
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

    /**
     * Split an argv string into tokens, honouring simple single/double quotes so
     * `/bin/sh -c 'pkill -HUP xsettingsd || true'` stays one `-c` argument. Naive
     * whitespace split was feeding `pkill` broken argv and logging "Unterminated quoted string".
     */
    internal fun tokenize(argv: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        for (c in argv.trim()) {
            when {
                c == '\'' && !inDouble -> inSingle = !inSingle
                c == '"' && !inSingle -> inDouble = !inDouble
                c.isWhitespace() && !inSingle && !inDouble -> {
                    if (cur.isNotEmpty()) {
                        out.add(cur.toString())
                        cur.clear()
                    }
                }
                else -> cur.append(c)
            }
        }
        if (cur.isNotEmpty()) out.add(cur.toString())
        return out
    }

    private fun distroIdFor(rootfs: File, context: Context): String {
        val ubuntu = LinuxRootfs.rootfsDir(context).absolutePath
        if (rootfs.absolutePath == ubuntu) return LinuxDistroCatalog.UBUNTU
        return rootfs.parentFile?.name ?: "unknown"
    }

    /**
     * Guest KEY=VAL lines for [gamenative-hostns-inner.sh]. Skips DISPLAY (passed as
     * --display) and blanks. Values must not contain spaces or newlines.
     */
    private fun writeEnvFile(
        overlay: File,
        extraEnv: Map<String, String>,
        graphical: Boolean,
    ): File? {
        val env = linkedMapOf<String, String>()
        if (graphical) {
            env.putAll(LinuxProgramLauncher.mesaEnv())
            env["MOZ_DISABLE_CONTENT_SANDBOX"] = "1"
            env["MOZ_DISABLE_GMP_SANDBOX"] = "1"
            env["MOZ_DISABLE_RDD_SANDBOX"] = "1"
            env["MOZ_SHM_NO_SEALS"] = "1"
            env["MOZ_DISABLE_UTILITY_SANDBOX"] = "1"
        }
        extraEnv.forEach { (k, v) ->
            if (k == "DISPLAY" || k == "PATH" || k == "HOME" || k == "TERM" || k == "LANG" ||
                k == "XDG_RUNTIME_DIR" || k == "TMPDIR" || k == "PULSE_SERVER"
            ) {
                return@forEach
            }
            if (v.isNotEmpty() && !v.contains('\n') && !v.contains(' ')) env[k] = v
        }
        if (env.isEmpty()) return null
        return runCatching {
            File(overlay, "hn-env-${System.nanoTime()}.env").apply {
                overlay.mkdirs()
                writeText(env.entries.joinToString("\n") { "${it.key}=${it.value}" } + "\n")
            }
        }.onFailure {
            Timber.w(it, "[HostnsLauncher]: env-file write failed")
        }.getOrNull()
    }

    private fun drain(process: Process, tag: String) {
        Thread({
            runCatching {
                process.inputStream.bufferedReader().forEachLine { Timber.i("[%s]: %s", tag, it) }
            }
        }, "drain-hostns-$tag").apply { isDaemon = true }.start()
    }
}

package app.gamenative.linux

import app.gamenative.BuildConfig
import app.gamenative.PrefManager
import java.io.File
import java.io.RandomAccessFile
import timber.log.Timber

/**
 * Extra Linux-session diagnostics for ax86 [BuildConfig.BLISS_PORT_DEBUG] builds.
 *
 * Off unless Extra debug logging is on, or `debug.gamenative.linuxdebug=1`. Release
 * flavors leave [BuildConfig.BLISS_PORT_DEBUG] false, so this stays quiet there.
 */
object LinuxSessionDebug {
    const val TAG = "LinuxSessionDebug"
    const val ENV = "GAMENATIVE_LINUX_DEBUG"
    const val PROP = "debug.gamenative.linuxdebug"
    const val STALL_MS = 20_000L

    private val INTERESTING = Regex(
        "no such file|can.?t open|cannot open|failed|error|permission denied|" +
            "glx|assertion|dlmopen|steamui|exiting|broken",
        RegexOption.IGNORE_CASE,
    )

    fun isActive(
        portDebug: Boolean = BuildConfig.BLISS_PORT_DEBUG,
        extraLogging: Boolean = extraLoggingPref(),
        prop: String = systemProperty(PROP),
    ): Boolean = portDebug && (extraLogging || propEnabled(prop))

    fun launchEnv(
        portDebug: Boolean = BuildConfig.BLISS_PORT_DEBUG,
        extraLogging: Boolean = extraLoggingPref(),
        prop: String = systemProperty(PROP),
    ): Map<String, String> =
        if (isActive(portDebug, extraLogging, prop)) mapOf(ENV to "1") else emptyMap()

    fun steamConsole(rootfs: File): File =
        File(rootfs, "root/.local/share/Steam/logs/console-linux.txt")

    fun steamBootstrap(rootfs: File): File =
        File(rootfs, "root/.local/share/Steam/logs/bootstrap_log.txt")

    fun isInteresting(line: String): Boolean = INTERESTING.containsMatchIn(line)

    fun stallMessage(key: String, idleMs: Long, lastLine: String?): String =
        "[$TAG]: $key console stalled ${idleMs}ms last=${lastLine ?: "(none)"}"

    fun log(message: String, vararg args: Any?) {
        if (!isActive()) return
        Timber.tag(TAG).i(message, *args)
    }

    /**
     * Reads complete lines appended after [offset]. A trailing partial line stays
     * unread so the next poll can finish it. A shrink means the file rotated.
     */
    fun readAppended(file: File, offset: Long, leftover: String = ""): Appended {
        if (!file.isFile) return Appended(offset, leftover, emptyList())
        val length = file.length()
        val start = if (length < offset) 0L else offset
        if (length == start && leftover.isEmpty()) return Appended(start, leftover, emptyList())
        val chunk = leftover + readRange(file, start, length)
        val parts = chunk.split('\n')
        val complete = if (chunk.endsWith('\n')) parts.dropLast(1) else parts.dropLast(1)
        val nextLeftover = if (chunk.endsWith('\n')) "" else parts.last()
        val lines = complete.map { it.trimEnd('\r') }.filter { it.isNotEmpty() }
        return Appended(length, nextLeftover, lines)
    }

    data class Appended(
        val offset: Long,
        val leftover: String,
        val lines: List<String>,
    )

    internal fun propEnabled(prop: String): Boolean =
        prop == "1" || prop.equals("true", ignoreCase = true)

    private fun extraLoggingPref(): Boolean =
        runCatching { PrefManager.extraDebugLogging }.getOrDefault(false)

    private fun systemProperty(key: String): String {
        return try {
            val clazz = Class.forName("android.os.SystemProperties")
            clazz.getMethod("get", String::class.java, String::class.java)
                .invoke(null, key, "") as? String ?: ""
        } catch (_: Throwable) {
            ""
        }
    }

    private fun readRange(file: File, start: Long, end: Long): String {
        if (end <= start) return ""
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val bytes = ByteArray((end - start).toInt())
            raf.readFully(bytes)
            return bytes.toString(Charsets.UTF_8)
        }
    }
}

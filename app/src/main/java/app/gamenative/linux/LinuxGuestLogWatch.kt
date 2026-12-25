package app.gamenative.linux

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import timber.log.Timber

/**
 * Tails guest Steam logs into logcat while [LinuxSessionDebug] is on.
 *
 * Starts at the current file length so an earlier crash is not replayed as this
 * launch. A Steam UI session that stays alive without new console lines gets a
 * stall line, which is how a silent bootstrap hang shows up.
 */
object LinuxGuestLogWatch {
    private val watches = ConcurrentHashMap<String, Watch>()

    fun start(key: String, rootfs: File, steamUi: Boolean, alive: () -> Boolean) {
        if (!LinuxSessionDebug.isActive()) return
        stop(key)
        val watch = Watch(key, rootfs, steamUi, alive)
        watches[key] = watch
        watch.thread.start()
        LinuxSessionDebug.log("[$LinuxSessionDebug.TAG]: watching %s steamUi=%s", key, steamUi)
    }

    fun stop(key: String) {
        watches.remove(key)?.stop()
    }

    fun stopAll() {
        watches.keys.toList().forEach { stop(it) }
    }

    private class Watch(
        val key: String,
        val rootfs: File,
        val steamUi: Boolean,
        val alive: () -> Boolean,
    ) {
        @Volatile private var running = true
        private var consoleOffset = LinuxSessionDebug.steamConsole(rootfs).takeIf { it.isFile }?.length() ?: 0L
        private var bootstrapOffset = LinuxSessionDebug.steamBootstrap(rootfs).takeIf { it.isFile }?.length() ?: 0L
        private var consoleLeftover = ""
        private var bootstrapLeftover = ""
        private var lastLine: String? = null
        private var lastAdvanceMs = System.currentTimeMillis()
        private var lastStallLogMs = 0L

        val thread = Thread({ loop() }, "linux-guest-log-$key").apply { isDaemon = true }

        fun stop() {
            running = false
            thread.interrupt()
        }

        private fun loop() {
            while (running) {
                if (!alive()) break
                drain("console", LinuxSessionDebug.steamConsole(rootfs), console = true)
                drain("bootstrap", LinuxSessionDebug.steamBootstrap(rootfs), console = false)
                maybeStall()
                try {
                    Thread.sleep(500)
                } catch (_: InterruptedException) {
                    break
                }
            }
        }

        private fun drain(label: String, file: File, console: Boolean) {
            val offset = if (console) consoleOffset else bootstrapOffset
            val leftover = if (console) consoleLeftover else bootstrapLeftover
            val appended = LinuxSessionDebug.readAppended(file, offset, leftover)
            if (console) {
                consoleOffset = appended.offset
                consoleLeftover = appended.leftover
            } else {
                bootstrapOffset = appended.offset
                bootstrapLeftover = appended.leftover
            }
            if (appended.lines.isEmpty()) return
            lastAdvanceMs = System.currentTimeMillis()
            appended.lines.forEach { line ->
                lastLine = line
                val interesting = LinuxSessionDebug.isInteresting(line)
                if (interesting) {
                    Timber.tag(LinuxSessionDebug.TAG).w("%s %s: %s", key, label, line)
                } else {
                    Timber.tag(LinuxSessionDebug.TAG).i("%s %s: %s", key, label, line)
                }
            }
        }

        private fun maybeStall() {
            if (!steamUi) return
            val idle = System.currentTimeMillis() - lastAdvanceMs
            if (idle < LinuxSessionDebug.STALL_MS) return
            val now = System.currentTimeMillis()
            if (now - lastStallLogMs < LinuxSessionDebug.STALL_MS) return
            lastStallLogMs = now
            Timber.tag(LinuxSessionDebug.TAG).w(LinuxSessionDebug.stallMessage(key, idle, lastLine))
        }
    }
}

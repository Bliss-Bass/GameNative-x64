package app.gamenative.linux

import android.content.Context
import com.winlator.core.ProcessHelper
import java.io.File
import java.io.IOException
import timber.log.Timber

/**
 * Guest account helpers for hostns (and PRoot). Passwords are applied with [chpasswd] and
 * never stored in app prefs — only `/etc/shadow` holds the hash.
 */
object LinuxGuestIdentity {

    private const val STAGE_REL = "root/.cache/gamenative/chpasswd.in"
    private const val STAGE_GUEST = "/root/.cache/gamenative/chpasswd.in"

    /**
     * Sets the guest `root` password for [distroId]'s rootfs. Empty passwords and passwords
     * containing newlines are rejected. Does not log the secret.
     */
    fun setRootPassword(context: Context, distroId: String, password: String): Result<Unit> {
        if (password.isEmpty()) {
            return Result.failure(IllegalArgumentException("Password must not be empty"))
        }
        if (password.contains('\n') || password.contains('\u0000')) {
            return Result.failure(IllegalArgumentException("Password contains invalid characters"))
        }
        if (!LinuxDistros.isInstalled(context, distroId)) {
            return Result.failure(IOException("Distro not installed: $distroId"))
        }
        val rootfs = LinuxDistros.rootfsOf(context, distroId)
        val stage = File(rootfs, STAGE_REL)
        return runCatching {
            stage.parentFile?.mkdirs()
                ?: throw IOException("Cannot create staging directory")
            // chpasswd line format: user:password
            stage.writeText("root:$password\n")
            stage.setReadable(false, false)
            stage.setWritable(false, false)
            stage.setReadable(true, true)
            stage.setWritable(true, true)

            val argv =
                "/bin/sh -c 'chpasswd < $STAGE_GUEST; ec=$?; rm -f $STAGE_GUEST; exit \$ec'"
            Timber.i("[LinuxGuestIdentity]: setting root password for %s", distroId)
            val code = applyChpasswd(context, rootfs, argv)
            if (stage.exists()) {
                stage.delete()
            }
            if (code != 0) {
                throw IOException("chpasswd failed (exit $code)")
            }
        }.onFailure {
            runCatching { stage.delete() }
            Timber.w(it, "[LinuxGuestIdentity]: setRootPassword failed for %s", distroId)
        }
    }

    private fun applyChpasswd(context: Context, rootfs: File, argv: String): Int {
        return if (LinuxBackend.current(context) == LinuxBackend.HOSTNS &&
            LinuxBackend.isHostnsAvailable()
        ) {
            HostnsLauncher.runAwait(
                context = context,
                argv = argv,
                rootfs = rootfs,
                keepRoot = true,
                timeoutSeconds = 60,
            )
        } else {
            val command = LinuxProgramLauncher.buildCommand(
                context = context,
                argv = argv,
                displaySocketDir = null,
                rootfs = rootfs,
            )
            val process = ProcessHelper.startProcess(
                command,
                LinuxProgramLauncher.prootEnv(context, rootfs).toStringArray(),
                rootfs,
            ) ?: return -1
            // Discard pipes without Timber so the child cannot block on a full pipe.
            discardQuietly(process.inputStream)
            discardQuietly(process.errorStream)
            val finished = process.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                -1
            } else {
                process.exitValue()
            }
        }
    }

    private fun discardQuietly(stream: java.io.InputStream) {
        Thread({
            runCatching {
                val buf = ByteArray(4096)
                while (stream.read(buf) >= 0) {
                    // drop
                }
            }
        }, "chpasswd-drain").apply { isDaemon = true }.start()
    }
}

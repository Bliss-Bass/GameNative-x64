package app.gamenative.linux

import android.content.Context
import java.io.File
import timber.log.Timber

/**
 * MIT-SHM for Ubuntu guests on Android X.
 *
 * The X server only attaches ashmem ids from the SM0 broker. HOSTNS hides the
 * session `/tmp` behind a private tmpfs, so the broker listens on a rootfs
 * `/run` path the chroot can still see. Guests LD_PRELOAD a glibc interposer;
 * the APK's bionic `libandroid-sysvshm.so` cannot load in Ubuntu.
 */
object LinuxGuestSysvshm {
    const val ASSET_NAME = "libgamenative-sysvshm-glibc-x86_64.so"
    const val GUEST_LIB_PATH = "/usr/lib/gamenative/libgamenative-sysvshm.so"
    const val GUEST_SOCKET_DIR = "/run/gamenative-sysvshm"
    const val GUEST_SOCKET_PATH = "$GUEST_SOCKET_DIR/SM0"
    const val SOCKET_RELATIVE_PATH = "run/gamenative-sysvshm/SM0"

    fun socketFile(rootfs: File): File = File(rootfs, SOCKET_RELATIVE_PATH.removePrefix("/"))

    fun install(context: Context, rootfs: File) {
        val dest = File(rootfs, GUEST_LIB_PATH.removePrefix("/"))
        dest.parentFile?.mkdirs()
        dest.parentFile?.setReadable(true, false)
        dest.parentFile?.setExecutable(true, false)
        val copied = runCatching {
            context.assets.open(ASSET_NAME).use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            dest.setReadable(true, false)
            dest.setExecutable(true, false)
            true
        }.getOrDefault(false)
        if (!copied) {
            Timber.w("[LinuxGuestSysvshm]: %s missing from this APK; Linux MIT-SHM stays off", ASSET_NAME)
        }
        File(rootfs, GUEST_SOCKET_DIR.removePrefix("/")).mkdirs()
    }

    fun env(): Map<String, String> = mapOf(
        "LD_PRELOAD" to GUEST_LIB_PATH,
        "ANDROID_SYSVSHM_SERVER" to GUEST_SOCKET_PATH,
    )

    fun available(rootfs: File): Boolean = File(rootfs, GUEST_LIB_PATH.removePrefix("/")).isFile
}

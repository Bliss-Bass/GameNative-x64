package app.gamenative.utils

import android.content.Context
import com.winlator.core.TarCompressorUtils
import timber.log.Timber
import java.io.File

/**
 * Stages the nested x86_64 gamescope payload from the modernX64 APK.
 *
 * This extract does not start a gamescope session. X11 stays the default until
 * [HostGamescope.PRESENT_PATH_READY] is true. The ARM `filesDir/gamescope`
 * tree and `gamescope-gamenative-*.tzst` download stay untouched.
 */
object HostGamescopePayload {
    private const val STAMP = ".asset_version"

    @JvmStatic
    fun directory(filesDir: File): File = File(filesDir, HostGamescope.X86_PAYLOAD_DIR)

    @JvmStatic
    fun binary(filesDir: File): File = File(directory(filesDir), "bin/gamescope")

    @JvmStatic
    fun libDir(filesDir: File): File = File(directory(filesDir), "lib")

    @JvmStatic
    fun isReady(filesDir: File): Boolean {
        val root = directory(filesDir)
        val stamp = File(root, STAMP)
        return binary(filesDir).isFile &&
            File(libDir(filesDir), "libc++_shared.so").isFile &&
            stamp.isFile &&
            stamp.readText().trim() == HostGamescope.X86_PAYLOAD_ASSET
    }

    /**
     * Extract once per asset name. Missing APK payload is not fatal: X11 launches
     * continue, and a later assemble can ship the archive.
     */
    @JvmStatic
    fun ensure(context: Context) {
        if (!HostCpu.current().isX86_64) return
        val filesDir = context.filesDir
        if (isReady(filesDir)) return

        val asset = HostGamescope.X86_PAYLOAD_ASSET
        val present = runCatching { context.assets.open(asset).close() }.isSuccess
        if (!present) {
            Timber.w("HostGamescopePayload: %s missing from this APK; nested gamescope not staged", asset)
            return
        }

        val root = directory(filesDir)
        val tmp = File(root.parentFile, "${root.name}.tmp")
        AssetUtils.deleteTree(tmp)
        tmp.mkdirs()

        val ok = TarCompressorUtils.extract(
            TarCompressorUtils.Type.ZSTD, context.assets, asset, tmp,
        )
        if (!ok) {
            Timber.e("HostGamescopePayload: failed to extract %s", asset)
            AssetUtils.deleteTree(tmp)
            return
        }

        markRunnable(tmp)
        File(tmp, STAMP).writeText(asset)
        AssetUtils.deleteTree(root)
        if (!tmp.renameTo(root)) {
            Timber.e("HostGamescopePayload: failed to promote %s", asset)
            AssetUtils.deleteTree(tmp)
            return
        }
        Timber.i("HostGamescopePayload: staged %s -> %s", asset, root.absolutePath)
    }

    private fun markRunnable(root: File) {
        root.walkTopDown().forEach { file ->
            if (!file.isFile) return@forEach
            file.setReadable(true, false)
            val parent = file.parentFile?.name
            if (parent == "bin" || file.name.contains(".so")) {
                file.setExecutable(true, false)
            }
        }
    }
}

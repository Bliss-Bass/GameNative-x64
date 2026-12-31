package app.gamenative.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import app.gamenative.R
import app.gamenative.linux.LinuxAppImageLaunch
import app.gamenative.ui.util.SnackbarManager
import java.io.File
import kotlin.concurrent.thread
import timber.log.Timber

/**
 * Asks whether an AppImage should run in place or be installed into Linux Apps.
 *
 * Deb packages skip this screen: those always install. AppImages live on the Linux
 * backend, so this prompt is separate from the Windows EXE installer dialog.
 */
class LinuxAppImageOpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val path = intent.getStringExtra(EXTRA_HOST_PATH).orEmpty()
        val file = File(path)
        if (!file.isFile) {
            Timber.w("[LinuxAppImageOpenActivity]: missing AppImage %s", path)
            SnackbarManager.show(getString(R.string.linux_file_open_failed))
            finish()
            return
        }
        val installed = LinuxAppImageLaunch.installedHostFile(this, file.name)
        if (installed != null) {
            LinuxAppImageLaunch.launchStandalone(this, installed)
            finish()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.appimage_launch_mode_title)
            .setMessage(getString(R.string.appimage_launch_mode_message, file.name))
            .setPositiveButton(R.string.appimage_launch_mode_standalone) { _, _ ->
                LinuxAppImageLaunch.launchStandalone(this, file)
                finish()
            }
            .setNeutralButton(R.string.appimage_launch_mode_install) { _, _ ->
                thread {
                    val installedApp = LinuxAppImageLaunch.install(this, file)
                    runOnUiThread {
                        val ok = installedApp != null &&
                            LinuxAppImageLaunch.launchInstalled(this, installedApp)
                        if (!ok) SnackbarManager.show(getString(R.string.linux_file_open_failed))
                        finish()
                    }
                }
            }
            .setNegativeButton(R.string.appimage_launch_mode_cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    companion object {
        const val EXTRA_HOST_PATH = "appimage_host_path"
    }
}

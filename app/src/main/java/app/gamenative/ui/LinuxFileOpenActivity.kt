package app.gamenative.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import app.gamenative.R
import app.gamenative.linux.LinuxFileAssociations
import app.gamenative.ui.util.SnackbarManager
import timber.log.Timber

/**
 * Trampoline for Android VIEW of packages, AppImages, Wine exes, http(s), and generic files.
 *
 * No UI of its own: resolves the URI and either opens a Linux session (browser / xdg-open /
 * installers) or forwards an `.exe` folder to [app.gamenative.MainActivity] for custom-game import.
 */
class LinuxFileOpenActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        if (uri == null) {
            Timber.w("[LinuxFileOpenActivity]: missing data in %s", intent)
            finish()
            return
        }
        val ok = runCatching { LinuxFileAssociations.open(this, uri) }
            .onFailure { Timber.e(it, "[LinuxFileOpenActivity]: open failed for %s", uri) }
            .getOrDefault(false)
        if (!ok) {
            // NoDisplay trampoline: Snackbar shows if MainActivity is (or becomes) visible.
            SnackbarManager.show(getString(R.string.linux_file_open_failed))
        }
        finish()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }
}

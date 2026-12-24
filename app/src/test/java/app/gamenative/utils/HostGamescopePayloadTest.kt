package app.gamenative.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class HostGamescopePayloadTest {

    @Test
    fun extractDirIsNotTheArmGamescopeTree() {
        val filesDir = File("/data/user/0/app.gamenative/files")
        assertEquals(File(filesDir, "gamescope_x86_64"), HostGamescopePayload.directory(filesDir))
        assertEquals(File(filesDir, "gamescope_x86_64/bin/gamescope"), HostGamescopePayload.binary(filesDir))
        assertFalse(HostGamescopePayload.directory(filesDir).name == "gamescope")
    }

    @Test
    fun unreadTreeIsNotReady() {
        val filesDir = File("/tmp/gamenative-missing-gamescope-payload")
        assertFalse(HostGamescopePayload.isReady(filesDir))
    }
}

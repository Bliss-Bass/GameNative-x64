package app.gamenative.utils

import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomExeLaunchTest {

    @Test
    fun metadataRoundTripKeepsExeModeAndOpenedExe() {
        val folder = createTempDirectory("gn-exe-mode").toFile()
        try {
            GameMetadataManager.write(folder, GameMetadata(appId = 42))
            CustomExeLaunch.rememberOpenedExe(folder, "GnxRunnerTest.exe")
            CustomExeLaunch.setMode(folder, CustomExeLaunch.Mode.PORTABLE)

            val metadata = GameMetadataManager.read(folder)
            assertEquals(42, metadata?.appId)
            assertEquals("portable", metadata?.exeMode)
            assertEquals("GnxRunnerTest.exe", metadata?.openedExe)
            assertEquals(CustomExeLaunch.Mode.PORTABLE, CustomExeLaunch.modeOf(folder))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun installerCandidatesSkipSetupAndUninstallers() {
        assertFalse(CustomExeLaunch.isGameCandidate("setup.exe", "setup.exe"))
        assertFalse(CustomExeLaunch.isGameCandidate("unins000.exe", "setup.exe"))
        assertFalse(CustomExeLaunch.isGameCandidate("VC_redist.x64.exe", "setup.exe"))
        assertTrue(CustomExeLaunch.isGameCandidate("C:\\Program Files\\Game\\Play.exe", "setup.exe"))
    }

    @Test
    fun unknownModeStaysUnset() {
        val folder = createTempDirectory("gn-exe-unset").toFile()
        try {
            GameMetadataManager.write(folder, GameMetadata(appId = 7))
            assertNull(CustomExeLaunch.modeOf(folder))
            assertNull(CustomExeLaunch.openedExe(folder))
        } finally {
            folder.deleteRecursively()
        }
    }
}

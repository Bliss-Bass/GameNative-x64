package app.gamenative.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class LinuxSessionDebugTest {

    @Test
    fun extraLoggingStaysOffUnlessThePortDebugBuildOptsIn() {
        assertFalse(LinuxSessionDebug.isActive(portDebug = false, extraLogging = true, prop = "1"))
        assertFalse(LinuxSessionDebug.isActive(portDebug = true, extraLogging = false, prop = ""))
        assertTrue(LinuxSessionDebug.isActive(portDebug = true, extraLogging = true, prop = ""))
        assertTrue(LinuxSessionDebug.isActive(portDebug = true, extraLogging = false, prop = "1"))
        assertEquals(emptyMap<String, String>(), LinuxSessionDebug.launchEnv(true, false, ""))
        assertEquals(mapOf(LinuxSessionDebug.ENV to "1"), LinuxSessionDebug.launchEnv(true, true, ""))
    }

    @Test
    fun interestingLinesCatchSteamUiAndLoaderFailures() {
        assertTrue(LinuxSessionDebug.isInteresting("dlmopen steamui.so failed: libstdc++.so.6: cannot open shared object file: No such file or directory"))
        assertTrue(LinuxSessionDebug.isInteresting("Failed to load steamui.so - dlerror(): (null)"))
        assertTrue(LinuxSessionDebug.isInteresting("libstdc++.so.6: cannot open shared object file: Permission denied"))
        assertTrue(LinuxSessionDebug.isInteresting("OpenGL GLX extension not supported by display"))
        assertTrue(LinuxSessionDebug.isInteresting("XOpenIM() failed, LANG = C.UTF-8"))
        assertTrue(LinuxSessionDebug.isInteresting("ReexecSteamLinux: exiting"))
        assertFalse(LinuxSessionDebug.isInteresting("Updating symlink: /root/.steam/steam -> /root/.local/share/Steam/"))
        assertFalse(LinuxSessionDebug.isInteresting("Verification complete"))
    }

    @Test
    fun appendedReadsSkipHistoryAndKeepAPartialLastLine() {
        val file = Files.createTempFile("steam-console", ".txt").toFile()
        try {
            file.writeText("old crash: Failed to load steamui.so\n")
            val start = file.length()
            file.appendText("Updating symlink: steam\n")
            file.appendText("dlmopen steamui.so failed")
            val first = LinuxSessionDebug.readAppended(file, start)
            assertEquals(listOf("Updating symlink: steam"), first.lines)
            assertEquals("dlmopen steamui.so failed", first.leftover)
            file.appendText(": libstdc++.so.6: No such file or directory\n")
            val second = LinuxSessionDebug.readAppended(file, first.offset, first.leftover)
            assertEquals(
                listOf("dlmopen steamui.so failed: libstdc++.so.6: No such file or directory"),
                second.lines,
            )
            assertEquals("", second.leftover)
        } finally {
            file.delete()
        }
    }

    @Test
    fun stallMessageNamesTheLastConsoleLine() {
        assertEquals(
            "[LinuxSessionDebug]: steam console stalled 20000ms last=Updating symlink",
            LinuxSessionDebug.stallMessage("steam", 20_000L, "Updating symlink"),
        )
    }

    @Test
    fun pvHelperLogsStagingWhenLinuxDebugIsOn() {
        val script = LinuxSteamSession.pvHelperScript()
        assertTrue(script.contains("GAMENATIVE_LINUX_DEBUG"))
        assertTrue(script.contains("steam-ui-pv:"))
        assertTrue(script.contains("libstdc++.so.6"))
    }
}

package app.gamenative.linux

import org.junit.Assert.assertEquals
import org.junit.Test

class LinuxFileAssociationsTest {

    @Test
    fun kindOfRecognizesExtensions() {
        assertEquals(LinuxFileAssociations.Kind.DEB, LinuxFileAssociations.kindOf("pkg.deb"))
        assertEquals(LinuxFileAssociations.Kind.APPIMAGE, LinuxFileAssociations.kindOf("Thing.AppImage"))
        assertEquals(LinuxFileAssociations.Kind.EXE, LinuxFileAssociations.kindOf("setup.EXE"))
        assertEquals(LinuxFileAssociations.Kind.UNKNOWN, LinuxFileAssociations.kindOf("readme.txt"))
    }

    @Test
    fun stagedAppImageIsExecutable() {
        val rootfs = kotlin.io.path.createTempDirectory("gn-rootfs").toFile()
        val source = kotlin.io.path.createTempFile("GnxRunnerTest", ".AppImage").toFile()
        try {
            source.writeText("appimage")
            source.setExecutable(false, false)
            val guest = LinuxFileAssociations.stageExecutableAppImage(rootfs, source, "GnxRunnerTest.AppImage")
            assertEquals("/root/.cache/gamenative-appimage/GnxRunnerTest.AppImage", guest)
            val staged = java.io.File(rootfs, "root/.cache/gamenative-appimage/GnxRunnerTest.AppImage")
            org.junit.Assert.assertTrue(staged.canExecute())
        } finally {
            source.delete()
            rootfs.deleteRecursively()
        }
    }
}

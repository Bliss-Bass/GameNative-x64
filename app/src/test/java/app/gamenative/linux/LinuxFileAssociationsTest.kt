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
}

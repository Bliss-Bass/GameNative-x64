package app.gamenative.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class LinuxSteamLibraryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun firstLibraryBindsAtTheInternalGuestPath() {
        val root = tmp.newFolder("Steam")
        val libraries = LinuxSteamLibrary.librariesFrom(listOf(root, tmp.newFolder("SteamExt")))
        assertEquals(LinuxSteamLibrary.GUEST_INTERNAL, libraries[0].guestRoot)
        assertEquals("${LinuxSteamLibrary.GUEST_INTERNAL}-2", libraries[1].guestRoot)
    }

    @Test
    fun discoversGamesFromSteamAppIdAndHints() {
        val root = tmp.newFolder("Steam")
        val hl2 = File(root, "steamapps/common/Half-Life 2").apply { mkdirs() }
        File(hl2, "steam_appid.txt").writeText("220\n")
        val prodeus = File(root, "steamapps/common/Prodeus").apply { mkdirs() }
        File(prodeus, ".download_complete").writeText("")
        val library = LinuxSteamLibrary.Library(root, LinuxSteamLibrary.GUEST_INTERNAL)

        val games = LinuxSteamLibrary.gamesIn(
            library,
            mapOf("Prodeus" to (964800 to "Prodeus")),
        )

        assertEquals(listOf(220, 964800), games.map { it.appId })
        assertEquals("Half-Life 2", games[0].installDir)
        assertEquals("Prodeus", games[1].name)
    }

    @Test
    fun shortcutsPointAtTheGameNativeLauncher() {
        val library = LinuxSteamLibrary.Library(tmp.newFolder("Steam"), LinuxSteamLibrary.GUEST_INTERNAL)
        val games = listOf(
            LinuxSteamLibrary.Game(220, "Half-Life 2", "Half-Life 2", library),
            LinuxSteamLibrary.Game(964800, "Prodeus", "Prodeus", library),
        )

        val shortcuts = LinuxSteamLibrary.shortcutsFor(games)
        assertEquals(2, shortcuts.size)
        assertEquals("\"${LinuxSteamLibrary.LAUNCHER_GUEST}\"", shortcuts[0].exe)
        assertTrue(shortcuts[0].launchOptions.startsWith(SteamShortcutVdf.LAUNCH_PREFIX))
        assertTrue(shortcuts[0].launchOptions.contains("id=220"))
        assertTrue(shortcuts[0].tags.contains(SteamShortcutVdf.TAG))
    }

    @Test
    fun shortcutFileRoundTripsAndKeepsForeignEntries() {
        val library = LinuxSteamLibrary.Library(tmp.newFolder("Steam"), LinuxSteamLibrary.GUEST_INTERNAL)
        val generated = LinuxSteamLibrary.shortcutsFor(
            listOf(LinuxSteamLibrary.Game(220, "Half-Life 2", "Half-Life 2", library)),
        )
        val foreign = SteamShortcutVdf.Shortcut(
            appName = "Heroic Game",
            exe = "\"/usr/bin/heroic\"",
            startDir = "\"/usr/bin\"",
            launchOptions = "heroic://launch?appName=1",
            appId = 1,
            tags = listOf("Heroic"),
        )

        val merged = SteamShortcutVdf.merge(listOf(foreign), generated)
        val parsed = SteamShortcutVdf.read(SteamShortcutVdf.write(merged))

        assertEquals(listOf("Heroic Game", "Half-Life 2"), parsed.map { it.appName })
        assertEquals(generated[0].launchOptions, parsed[1].launchOptions)
        assertFalse(File(library.hostRoot, "steamapps/appmanifest_220.acf").exists())
    }

    @Test
    fun writesStagingShortcutsWithoutSteamOwnedManifests() {
        val rootfs = tmp.newFolder("rootfs")
        val library = LinuxSteamLibrary.Library(tmp.newFolder("Steam"), LinuxSteamLibrary.GUEST_INTERNAL)
        File(library.hostRoot, "steamapps/common/Half-Life 2").mkdirs()
        val game = LinuxSteamLibrary.Game(220, "Half-Life 2", "Half-Life 2", library)

        LinuxSteamLibrary.writeLauncher(rootfs)
        LinuxSteamLibrary.writeShortcuts(rootfs, listOf(game))

        val staging = File(rootfs, "root/.local/share/Steam/gamenative/shortcuts.vdf")
        val parsed = SteamShortcutVdf.read(staging.readBytes())
        assertEquals("Half-Life 2", parsed.single().appName)
        assertTrue(File(rootfs, "usr/local/bin/gamenative-launch").canExecute())
        assertFalse(File(library.hostRoot, "steamapps/appmanifest_220.acf").exists())
        assertFalse(File(rootfs, "root/.local/share/Steam/steamapps/libraryfolders.vdf").exists())

        // Guest-absolute Steam home links look dangling on the host filesystem.
        val steamHome = File(rootfs, "root/.steam").apply { mkdirs() }
        val steamLink = File(steamHome, "steam")
        val rootLink = File(steamHome, "root")
        if (!java.nio.file.Files.exists(steamLink.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            java.nio.file.Files.createSymbolicLink(
                steamLink.toPath(),
                java.nio.file.Path.of("/root/.local/share/Steam"),
            )
        }
        if (!java.nio.file.Files.exists(rootLink.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            java.nio.file.Files.createSymbolicLink(
                rootLink.toPath(),
                java.nio.file.Path.of("/root/.local/share/Steam"),
            )
        }
        LinuxSteamLibrary.writeShortcuts(rootfs, listOf(game))
        assertTrue(java.nio.file.Files.isSymbolicLink(steamLink.toPath()))
        assertTrue(java.nio.file.Files.isSymbolicLink(rootLink.toPath()))
        assertEquals("Half-Life 2", SteamShortcutVdf.read(staging.readBytes()).single().appName)
    }
}

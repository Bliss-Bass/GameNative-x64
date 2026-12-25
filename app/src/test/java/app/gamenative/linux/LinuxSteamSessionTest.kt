package app.gamenative.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinuxSteamSessionTest {

    @Test
    fun steamClientLaunchesAreTheDeckUi() {
        assertTrue(LinuxSteamSession.isUiSession("/usr/games/steam", "steam"))
        assertTrue(LinuxSteamSession.isUiSession("/root/.local/share/Steam/steam.sh", null))
        assertTrue(LinuxSteamSession.isUiSession("gamescope -- steam", "ubuntu:steam"))
        assertTrue(LinuxSteamSession.isUiSession(null, "steam"))
    }

    @Test
    fun steamUiUsesHostRootNamespacesWhenAvailable() {
        assertTrue(LinuxSteamSession.needsHostRootNamespaces(hostnsAvailable = true))
        assertFalse(LinuxSteamSession.needsHostRootNamespaces(hostnsAvailable = false))
    }

    @Test
    fun ordinaryLinuxSessionsStayFreeform() {
        assertFalse(LinuxSteamSession.isUiSession("/usr/bin/openbox", "desktop"))
        assertFalse(LinuxSteamSession.isUiSession("firefox", "firefox"))
        assertFalse(LinuxSteamSession.isUiSession("/root/gnx64-steam-install.sh", "steam-install"))
        assertFalse(LinuxSteamSession.isUiSession(null, null))
    }

    @Test
    fun steamUiRuntimeMatchesTheDeckHostLibraries() {
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("libgtk2.0-0t64"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("libpipewire-0.3-0t64"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("libxcb-res0"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("locales-all"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("bubblewrap"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("libnss3"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("xwayland"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("gamescope"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("mesa-utils"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("weston"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("mesa-vulkan-drivers"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("fonts-noto-core"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("fonts-noto-color-emoji"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("xdg-utils"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("pulseaudio-utils"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("libxcb-keysyms1"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("libopengl0"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("libarchive-tools"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("zstd"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("python3-zstandard"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("strace"))
        assertTrue(LinuxSteamSession.RUNTIME_PACKAGES.contains("libwlroots-0.19"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/bin/Xwayland"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/games/gamescope"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/bin/glxinfo"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/bin/weston"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/share/vulkan/icd.d/intel_icd.json"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/share/fonts/truetype/noto/NotoSans-Regular.ttf"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/share/fonts/truetype/noto/NotoColorEmoji.ttf"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/bin/xdg-open"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/bin/pactl"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/bin/bsdtar"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/bin/zstd"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/bin/strace"))
        assertTrue(LinuxSteamSession.RUNTIME_MARKERS.contains("usr/lib/x86_64-linux-gnu/libwlroots-0.19.so"))
    }

    @Test
    fun steamUiRuntimeIsMissingUntilTheHostLibrariesExist() {
        val rootfs = java.nio.file.Files.createTempDirectory("steam-ui-runtime").toFile()
        try {
            assertFalse(LinuxSteamSession.hasRuntime(rootfs))
            LinuxSteamSession.RUNTIME_MARKERS.forEach { marker ->
                val file = java.io.File(rootfs, marker)
                file.parentFile?.mkdirs()
                file.writeText("")
            }
            assertTrue(LinuxSteamSession.hasRuntime(rootfs))
        } finally {
            rootfs.deleteRecursively()
        }
    }

    @Test
    fun steamUiLaunchSkipsTheChildUpdateUiAndStartsThePvHelper() {
        val wrapped = LinuxSteamSession.wrapUiLaunch("/usr/games/steam")
        assertTrue(wrapped.startsWith("/bin/sh ${LinuxSteamSession.GLX_HELPER_GUEST_PATH} "))
        assertTrue(wrapped.contains("-no-child-update-ui"))
        assertTrue(LinuxSteamSession.isUiSession(wrapped, null))
        assertEquals(
            wrapped,
            LinuxSteamSession.wrapUiLaunch(wrapped),
        )
    }

    @Test
    fun pvHelperStagesHostLibsIntoThePressureVesselUnpack() {
        val script = LinuxSteamSession.pvHelperScript()
        assertTrue(script.contains("pv-runtime/steam-runtime-steamrt/var"))
        assertTrue(script.contains("copy_missing \"\$HOST_LIB\""))
        assertTrue(script.contains("umask 022"))
        assertTrue(script.contains("chmod 644"))
        assertTrue(script.contains("libz.so.1"))
        assertTrue(script.contains("libstdc++.so.6"))
        assertTrue(script.contains("libresolv.so.2"))
        assertTrue(script.contains("libjpeg.so.8"))
        assertTrue(script.contains("stage_sonames \"\$STAGE_ROOT\""))
        assertTrue(script.contains("stage_sonames \"\$lib\""))
        assertTrue(script.contains("inject_container_preload"))
        assertTrue(script.contains("[ ! -e \"\$lib/libresolv.so.2\" ]"))
        assertTrue(script.contains("stage_unpack_fast"))
        assertTrue(script.contains("pressure-vessel-wrap"))
        assertTrue(script.contains("libresolv-2.31.so"))
        assertTrue(script.contains("rm -rf \"\$PV\"/tmp-*"))
        assertTrue(script.contains("sleep 0.01"))
        assertTrue(script.contains("*.so*"))
        assertTrue(script.contains("/proc/[0-9]*"))
        assertTrue(script.contains("retarget_glib_sonames"))
        assertTrue(script.contains("libgmodule-2.0.so.0"))
        assertTrue(script.contains("rm -f /etc/ld.so.preload"))
        assertTrue(script.contains("CONTAINER_PRELOAD.tmp"))
        assertTrue(script.contains("SSL_CERT_FILE"))
        assertTrue(script.contains("/tmp/dumps"))
        assertTrue(script.contains("fix_steam_perms"))
        assertTrue(script.contains("fix_sysv_sems"))
        assertTrue(script.contains("/proc/sysvipc/sem"))
        assertTrue(script.contains("chmod 1777 /tmp /dev/shm"))
        assertTrue(script.contains("/etc/ssl/cert.pem"))
        assertTrue(script.contains("/dev/shm/*"))
        assertTrue(script.contains("/root/.steam/steam.token"))
        assertTrue(script.contains("GAMENATIVE_LINUX_DEBUG"))
        assertTrue(script.contains("libgamenative-sysvshm.so"))
        assertTrue(script.contains("LD_PRELOAD="))
        assertTrue(script.contains("/etc/ld.so.preload"))
        assertFalse(script.contains("echo \"\$CONTAINER_PRELOAD\" > /etc/ld.so.preload"))
        assertTrue(script.contains("unset ANDROID_SYSVSHM_SERVER"))
        assertTrue(script.contains("prefer_steamrt_sonames"))
        assertTrue(script.contains("STAGE_ROOT"))
        assertTrue(script.contains("exec \"\$@\""))
    }

    @Test
    fun installPvHelperWritesAnExecutableGuestScript() {
        val rootfs = java.nio.file.Files.createTempDirectory("steam-ui-helper").toFile()
        try {
            LinuxSteamSession.installPvHelper(rootfs)
            val script = java.io.File(rootfs, LinuxSteamSession.PV_HELPER_GUEST_PATH.removePrefix("/"))
            assertTrue(script.isFile)
            assertTrue(script.canExecute())
            assertTrue(script.readText().contains("stage_unpack"))
            val glx = java.io.File(rootfs, LinuxSteamSession.GLX_HELPER_GUEST_PATH.removePrefix("/"))
            assertTrue(glx.isFile)
            assertTrue(glx.canExecute())
            assertTrue(glx.readText().contains("/usr/bin/weston"))
            assertTrue(glx.readText().contains("--idle-time=0"))
            val glxText = glx.readText()
            assertTrue(glxText.contains("listening on display"))
            assertTrue(glxText.contains("awk '/listening on display/"))
            assertTrue(glxText.contains("glxinfo -B"))
            assertTrue(glxText.contains("xhost +local:"))
            assertTrue(glxText.contains("GLX probe failed"))
            assertFalse(glxText.contains("/tmp/.X11-unix/X\$d"))
            assertTrue(glx.readText().contains(LinuxSteamSession.PV_HELPER_GUEST_PATH))
        } finally {
            rootfs.deleteRecursively()
        }
    }
}

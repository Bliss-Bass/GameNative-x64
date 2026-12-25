package app.gamenative.linux

import java.io.File

/**
 * The Deck-like Linux Steam UI. Regular Linux apps stay freeform; this session
 * opens fullscreen the same way a Wine game does.
 */
object LinuxSteamSession {
    /**
     * Host libraries DroidDeck's Ubuntu runtime already ships for Steam UI.
     * Ubuntu 24.04 names the time_t64 packages; the sonames Steam loads are the same.
     */
    val RUNTIME_PACKAGES = listOf(
        "libgtk2.0-0t64",
        "libpipewire-0.3-0t64",
        "libxcb-res0",
        "libxcb-keysyms1",
        "libopengl0",
        "locales-all",
        "bubblewrap",
        "libnss3",
        "fonts-noto-core",
        "fonts-noto-color-emoji",
        "xdg-utils",
        "pulseaudio-utils",
        "xwayland",
        "gamescope",
        "mesa-utils",
        "weston",
        "mesa-vulkan-drivers",
        "libarchive-tools",
        "zstd",
        "python3-zstandard",
        "strace",
        "libwlroots-0.19",
    )

    /** Guest paths that prove [RUNTIME_PACKAGES] landed. */
    val RUNTIME_MARKERS = listOf(
        "usr/bin/bwrap",
        "usr/lib/x86_64-linux-gnu/libgtk-x11-2.0.so.0",
        "usr/lib/x86_64-linux-gnu/libpipewire-0.3.so.0",
        "usr/lib/x86_64-linux-gnu/libxcb-res.so.0",
        "usr/lib/x86_64-linux-gnu/libnss3.so",
        "usr/lib/locale/en_US.utf8",
        "usr/bin/Xwayland",
        // Ubuntu ships gamescope in /usr/games, which is not on the HOSTNS PATH.
        "usr/games/gamescope",
        "usr/bin/glxinfo",
        "usr/bin/weston",
        "usr/share/vulkan/icd.d/intel_icd.json",
        "usr/lib/x86_64-linux-gnu/libxcb-keysyms.so.1",
        "usr/lib/x86_64-linux-gnu/libOpenGL.so.0",
        "usr/share/fonts/truetype/noto/NotoSans-Regular.ttf",
        "usr/share/fonts/truetype/noto/NotoColorEmoji.ttf",
        "usr/bin/xdg-open",
        "usr/bin/pactl",
        "usr/bin/bsdtar",
        "usr/bin/zstd",
        "usr/lib/python3/dist-packages/zstandard",
        "usr/bin/strace",
        "usr/lib/x86_64-linux-gnu/libwlroots-0.19.so",
    )

    /**
     * Steam's pressure-vessel runtime needs real user namespaces. PRoot cannot
     * create bwrap's newroot, and HOSTNS drops to an unprivileged guest login
     * that Android will not let create those namespaces. Bass HOSTNS as root can.
     */
    fun needsHostRootNamespaces(hostnsAvailable: Boolean): Boolean = hostnsAvailable

    fun hasRuntime(rootfs: File): Boolean =
        RUNTIME_MARKERS.all { File(rootfs, it).exists() }

    fun isUiSession(argv: String?, entryId: String?): Boolean {
        if (!entryId.isNullOrBlank() && LinuxAppIds.entryOf(entryId).equals("steam", ignoreCase = true)) {
            return true
        }
        return argv.orEmpty()
            .trim()
            .split(WHITESPACE)
            .any { token ->
                val name = token.substringAfterLast('/')
                name.equals("steam", ignoreCase = true) || name.equals("steam.sh", ignoreCase = true)
            }
    }

    /** Guest path of the HOSTNS-root helper that unlocks pressure-vessel before steamui loads. */
    const val PV_HELPER_GUEST_PATH = "/root/.config/gamenative/steam-ui-pv.sh"

    /**
     * Weston pixman on Android X, with Xwayland for Steam. Guest gamescope has no
     * x11 backend, and Android X has no GLX.
     */
    const val GLX_HELPER_GUEST_PATH = "/root/.config/gamenative/steam-ui-glx.sh"

    /**
     * Steam's child-update UI holds `steam.pipe` after a crash. The Deck session
     * always skips that UI so the SteamRT reexec can start the real client.
     */
    fun withChildUpdateUiDisabled(argv: String): String {
        val trimmed = argv.trim()
        if (trimmed.split(WHITESPACE).any { it == "-no-child-update-ui" }) return trimmed
        return "$trimmed -no-child-update-ui"
    }

    /**
     * HOSTNS keep-root starts this helper, which stages omitted host libs into
     * the pressure-vessel unpack and then execs Steam. The app uid cannot chmod
     * the root-owned 0700 unpack dirs.
     */
    fun wrapUiLaunch(argv: String): String {
        val command = withChildUpdateUiDisabled(argv)
        if (command.split(WHITESPACE).any { it == GLX_HELPER_GUEST_PATH || it == PV_HELPER_GUEST_PATH }) {
            return command
        }
        return "/bin/sh $GLX_HELPER_GUEST_PATH $command"
    }

    fun installPvHelper(rootfs: File) {
        val script = File(rootfs, PV_HELPER_GUEST_PATH.removePrefix("/"))
        script.parentFile?.mkdirs()
        script.writeText(pvHelperScript())
        script.setExecutable(true, false)
        val glx = File(rootfs, GLX_HELPER_GUEST_PATH.removePrefix("/"))
        glx.writeText(glxHelperScript())
        glx.setExecutable(true, false)
    }

    internal fun pvHelperScript(): String = """
        |#!/bin/sh
        |# Pressure-vessel copies SteamRT into var/tmp-* and drops host GL/X/glibc
        |# libs that the runtime does not ship. After Steam drops to the app uid,
        |# those unpack dirs are 0700 root and steamui.so cannot load libstdc++.
        |# HOSTNS root often has umask 077; staged libs must stay world-readable.
        |umask 022
        |STAGE_ROOT=/root/.local/share/Steam/steamrt64
        |PV=${'$'}STAGE_ROOT/pv-runtime/steam-runtime-steamrt/var
        |HOST_LIB=/usr/lib/x86_64-linux-gnu
        |HOST_LIB2=/lib/x86_64-linux-gnu
        |APP_UID=${'$'}(stat -c %u /root)
        |APP_GID=${'$'}(stat -c %g /root)
        |
        |# HOSTNS keep-root starts Steam as uid 0. Steam then drops to the app
        |# uid and asserts Permission denied if a root-owned semaphore or token
        |# is still sitting in /dev/shm or ~/.steam. Pressure-vessel also strips
        |# LD_PRELOAD, so the helper rewrites SysV semaphore modes itself.
        |fix_sysv_sems() {
        |  [ -r /proc/sysvipc/sem ] || return 0
        |  python3 - <<'PY' 2>/dev/null || true
        |import ctypes
        |libc = ctypes.CDLL("libc.so.6", use_errno=True)
        |IPC_STAT = 2
        |IPC_SET = 1
        |
        |class ipc_perm(ctypes.Structure):
        |    _fields_ = [
        |        ("key", ctypes.c_int),
        |        ("uid", ctypes.c_uint),
        |        ("gid", ctypes.c_uint),
        |        ("cuid", ctypes.c_uint),
        |        ("cgid", ctypes.c_uint),
        |        ("mode", ctypes.c_ushort),
        |        ("seq", ctypes.c_ushort),
        |        ("pad2", ctypes.c_ushort),
        |        ("unused1", ctypes.c_ulong),
        |        ("unused2", ctypes.c_ulong),
        |    ]
        |
        |class semid_ds(ctypes.Structure):
        |    _fields_ = [
        |        ("sem_perm", ipc_perm),
        |        ("sem_otime", ctypes.c_long),
        |        ("sem_ctime", ctypes.c_long),
        |        ("sem_nsems", ctypes.c_ulong),
        |        ("unused3", ctypes.c_ulong),
        |        ("unused4", ctypes.c_ulong),
        |    ]
        |
        |class semun(ctypes.Union):
        |    _fields_ = [("buf", ctypes.POINTER(semid_ds)), ("val", ctypes.c_int)]
        |
        |libc.semctl.argtypes = [ctypes.c_int, ctypes.c_int, ctypes.c_int, semun]
        |try:
        |    rows = open("/proc/sysvipc/sem").read().splitlines()[1:]
        |except OSError:
        |    rows = []
        |for row in rows:
        |    parts = row.split()
        |    if len(parts) < 3:
        |        continue
        |    semid = int(parts[1])
        |    mode = int(parts[2], 8)
        |    if mode & 0o666 == 0o666:
        |        continue
        |    buf = semid_ds()
        |    arg = semun(buf=ctypes.pointer(buf))
        |    if libc.semctl(semid, 0, IPC_STAT, arg) != 0:
        |        continue
        |    buf.sem_perm.mode = (buf.sem_perm.mode & ~0o777) | 0o666
        |    libc.semctl(semid, 0, IPC_SET, arg)
        |PY
        |}
        |
        |fix_steam_perms() {
        |  chown "${'$'}APP_UID:${'$'}APP_GID" /root/.steam/registry.vdf /root/.steam/steam.token 2>/dev/null || true
        |  chmod 644 /root/.steam/registry.vdf 2>/dev/null || true
        |  chmod 600 /root/.steam/steam.token 2>/dev/null || true
        |  for f in /dev/shm/* /dev/shm/sem.* /tmp/steam* /tmp/ValveIPC* /tmp/u0-ValveIPC*; do
        |    [ -e "${'$'}f" ] || continue
        |    chown "${'$'}APP_UID:${'$'}APP_GID" "${'$'}f" 2>/dev/null || true
        |  done
        |  fix_sysv_sems
        |}
        |
        |debug() {
        |  [ "${'$'}{GAMENATIVE_LINUX_DEBUG:-}" = 1 ] || return 0
        |  echo "steam-ui-pv: ${'$'}*" >&2
        |}
        |
        |copy_missing() {
        |  srcdir="${'$'}1"
        |  dest="${'$'}2"
        |  [ -d "${'$'}srcdir" ] || return
        |  for src in "${'$'}srcdir"/*.so*; do
        |    [ -e "${'$'}src" ] || continue
        |    name=${'$'}(basename "${'$'}src")
        |    [ -e "${'$'}dest/${'$'}name" ] && continue
        |    real=${'$'}(readlink -f "${'$'}src")
        |    [ -f "${'$'}real" ] || continue
        |    base=${'$'}(basename "${'$'}real")
        |    [ -e "${'$'}dest/${'$'}base" ] || cp -f "${'$'}real" "${'$'}dest/${'$'}base"
        |    chmod 644 "${'$'}dest/${'$'}base" 2>/dev/null || true
        |    [ "${'$'}base" = "${'$'}name" ] || ln -sfn "${'$'}base" "${'$'}dest/${'$'}name"
        |  done
        |}
        |
        |prefer_steamrt_sonames() {
        |  dest="${'$'}1"
        |  [ -d "${'$'}dest" ] || return 0
        |  # Helper copies newer steamrt/host libs into the unpack, but the
        |  # runtime sonames still point at the older sniper builds. Retarget
        |  # those sonames so steamwebhelper does not mix the two ABIs.
        |  for src in "${'$'}STAGE_ROOT"/*.so*; do
        |    [ -e "${'$'}src" ] || continue
        |    name=${'$'}(basename "${'$'}src")
        |    if [ -L "${'$'}src" ]; then
        |      target=${'$'}(basename "${'$'}(readlink "${'$'}src")")
        |      if [ ! -e "${'$'}dest/${'$'}target" ]; then
        |        real=${'$'}(readlink -f "${'$'}src")
        |        [ -f "${'$'}real" ] || continue
        |        cp -f "${'$'}real" "${'$'}dest/${'$'}target"
        |        chmod 644 "${'$'}dest/${'$'}target" 2>/dev/null || true
        |      fi
        |      ln -sfn "${'$'}target" "${'$'}dest/${'$'}name"
        |    elif [ -f "${'$'}src" ] && [ ! -e "${'$'}dest/${'$'}name" ]; then
        |      cp -f "${'$'}src" "${'$'}dest/${'$'}name"
        |      chmod 644 "${'$'}dest/${'$'}name" 2>/dev/null || true
        |    fi
        |  done
        |}
        |
        |stage_sonames() {
        |  dest="${'$'}1"
        |  [ -d "${'$'}dest" ] || return 1
        |  # steamui loads host gdk-pixbuf, which needs libjpeg.so.8. The unpack
        |  # only ships sniper libjpeg.so.62, so stage jpeg even when libresolv
        |  # is already present.
        |  for soname in libjpeg.so.8 libz.so.1 libstdc++.so.6 libgcc_s.so.1 libffi.so.8 libresolv.so.2 libnss_dns.so.2 libnss_files.so.2; do
        |    [ -e "${'$'}dest/${'$'}soname" ] && continue
        |    for srcdir in "${'$'}HOST_LIB" "${'$'}HOST_LIB2" "${'$'}STAGE_ROOT"; do
        |      [ -e "${'$'}srcdir/${'$'}soname" ] || continue
        |      real=${'$'}(readlink -f "${'$'}srcdir/${'$'}soname")
        |      [ -f "${'$'}real" ] || continue
        |      base=${'$'}(basename "${'$'}real")
        |      [ -e "${'$'}dest/${'$'}base" ] || cp -f "${'$'}real" "${'$'}dest/${'$'}base"
        |      chmod 644 "${'$'}dest/${'$'}base" 2>/dev/null || true
        |      [ "${'$'}base" = "${'$'}soname" ] || ln -sfn "${'$'}base" "${'$'}dest/${'$'}soname"
        |      break
        |    done
        |  done
        |  [ -e "${'$'}dest/libresolv.so.2" ] && [ -e "${'$'}dest/libstdc++.so.6" ]
        |}
        |
        |wrap_running() {
        |  ps -A 2>/dev/null | grep -q '[p]ressure-vessel-wrap'
        |}
        |
        |retarget_glib_sonames() {
        |  dest="${'$'}1"
        |  [ -d "${'$'}dest" ] || return 0
        |  # steamui loads steamrt64 libgio, which needs g_module_open_full from
        |  # libgmodule 2.80. The unpack soname can still point at sniper 2.66.
        |  for soname in libgio-2.0.so.0 libglib-2.0.so.0 libgobject-2.0.so.0 libgmodule-2.0.so.0 libfreetype.so.6; do
        |    src="${'$'}STAGE_ROOT/${'$'}soname"
        |    [ -e "${'$'}src" ] || continue
        |    target=${'$'}(basename "${'$'}(readlink -f "${'$'}src")")
        |    [ -n "${'$'}target" ] || continue
        |    if [ ! -e "${'$'}dest/${'$'}target" ]; then
        |      real=${'$'}(readlink -f "${'$'}src")
        |      [ -f "${'$'}real" ] || continue
        |      cp -f "${'$'}real" "${'$'}dest/${'$'}target"
        |      chmod 644 "${'$'}dest/${'$'}target" 2>/dev/null || true
        |    fi
        |    ln -sfn "${'$'}target" "${'$'}dest/${'$'}soname"
        |  done
        |}
        |
        |stage_unpack_fast() {
        |  unpack="${'$'}1"
        |  lib="${'$'}unpack/usr/lib/x86_64-linux-gnu"
        |  [ -d "${'$'}lib" ] || return 1
        |  # Writing host libs while pressure-vessel-wrap is still creating
        |  # runtime symlinks makes wrap abort with "File exists".
        |  wrap_running && return 1
        |  chmod 755 "${'$'}unpack" "${'$'}unpack/usr" "${'$'}lib" 2>/dev/null || true
        |  retarget_glib_sonames "${'$'}lib"
        |  retarget_glib_sonames "${'$'}unpack/lib/x86_64-linux-gnu"
        |  if [ ! -e "${'$'}lib/libresolv.so.2" ]; then
        |    if [ -e "${'$'}lib/libresolv-2.31.so" ]; then
        |      ln -sfn libresolv-2.31.so "${'$'}lib/libresolv.so.2"
        |    elif [ -e "${'$'}HOST_LIB/libresolv.so.2" ]; then
        |      cp -f "${'$'}HOST_LIB/libresolv.so.2" "${'$'}lib/libresolv.so.2"
        |      chmod 644 "${'$'}lib/libresolv.so.2" 2>/dev/null || true
        |    fi
        |  fi
        |  stage_sonames "${'$'}lib"
        |  prefer_steamrt_sonames "${'$'}lib"
        |}
        |
        |stage_unpack_full() {
        |  unpack="${'$'}1"
        |  lib="${'$'}unpack/usr/lib/x86_64-linux-gnu"
        |  [ -d "${'$'}lib" ] || return 1
        |  wrap_running && return 1
        |  chmod 755 "${'$'}unpack" "${'$'}unpack/usr" "${'$'}lib" \
        |    "${'$'}unpack/usr/lib/pressure-vessel" \
        |    "${'$'}unpack/usr/lib/pressure-vessel/overrides" \
        |    "${'$'}unpack/usr/lib/pressure-vessel/overrides/lib/x86_64-linux-gnu" \
        |    "${'$'}unpack/usr/lib/pressure-vessel/overrides/lib/x86_64-linux-gnu/aliases" \
        |    2>/dev/null || true
        |  stage_unpack_fast "${'$'}unpack" || true
        |  copy_missing "${'$'}HOST_LIB2" "${'$'}lib"
        |  copy_missing "${'$'}HOST_LIB" "${'$'}lib"
        |  copy_missing "${'$'}STAGE_ROOT" "${'$'}lib"
        |  if [ -e "${'$'}lib/libstdc++.so.6" ]; then
        |    debug "staged ${'$'}unpack libstdc++=${'$'}(ls -l "${'$'}lib/libstdc++.so.6" 2>/dev/null)"
        |  else
        |    debug "staged ${'$'}unpack libstdc++=missing"
        |  fi
        |}
        |
        |INTERPOSER=/usr/lib/gamenative/libgamenative-sysvshm.so
        |CONTAINER_PRELOAD=/root/.config/gamenative/libgamenative-sysvshm.so
        |# Host /etc/ld.so.preload is visible to Weston and Xwayland. A leftover
        |# or a rewrite while those processes have the interposer mapped aborts
        |# Xwayland. Inner Steam gets the lib from the container preload instead.
        |rm -f /etc/ld.so.preload
        |if [ -e "${'$'}INTERPOSER" ]; then
        |  mkdir -p /root/.config/gamenative
        |  cp -f "${'$'}INTERPOSER" "${'$'}CONTAINER_PRELOAD.tmp"
        |  chmod 755 "${'$'}CONTAINER_PRELOAD.tmp"
        |  mv -f "${'$'}CONTAINER_PRELOAD.tmp" "${'$'}CONTAINER_PRELOAD"
        |fi
        |inject_container_preload() {
        |  [ -e "${'$'}CONTAINER_PRELOAD" ] || return 0
        |  for proc in /proc/[0-9]*; do
        |    [ -d "${'$'}proc/root/run/host" ] || continue
        |    [ -d "${'$'}proc/root/etc" ] || continue
        |    mkdir -p "${'$'}proc/root/root/.config/gamenative"
        |    if [ ! -e "${'$'}proc/root/root/.config/gamenative/libgamenative-sysvshm.so" ]; then
        |      cp -f "${'$'}CONTAINER_PRELOAD" "${'$'}proc/root/root/.config/gamenative/libgamenative-sysvshm.so.tmp" 2>/dev/null || true
        |      mv -f "${'$'}proc/root/root/.config/gamenative/libgamenative-sysvshm.so.tmp" "${'$'}proc/root/root/.config/gamenative/libgamenative-sysvshm.so" 2>/dev/null || true
        |    fi
        |    if [ ! -e "${'$'}proc/root/etc/ssl/cert.pem" ] && [ -e "${'$'}proc/root/etc/ssl/certs/ca-certificates.crt" ]; then
        |      ln -sfn /etc/ssl/certs/ca-certificates.crt "${'$'}proc/root/etc/ssl/cert.pem" 2>/dev/null || true
        |    fi
        |    echo "${'$'}CONTAINER_PRELOAD" > "${'$'}proc/root/etc/ld.so.preload" 2>/dev/null || true
        |  done
        |}
        |# Inner Steam can exec as soon as the pressure-vessel container appears.
        |# Keep this watcher off the slower staging/python loops so ld.so.preload
        |# is in place before the client starts.
        |(
        |  while true; do
        |    inject_container_preload
        |    sleep 0.01
        |  done
        |) &
        |# Drop leftover unpacks so the watcher does not spend the SteamRT reexec
        |# window copying host libs into a dead tmp-* tree.
        |rm -rf "${'$'}PV"/tmp-* 2>/dev/null || true
        |chmod 1777 /tmp /dev/shm 2>/dev/null || true
        |if [ ! -e /etc/ssl/cert.pem ] && [ -e /etc/ssl/certs/ca-certificates.crt ]; then
        |  ln -sfn /etc/ssl/certs/ca-certificates.crt /etc/ssl/cert.pem 2>/dev/null || true
        |fi
        |# Steam starts as root and refuses a dumps dir owned by the app uid.
        |# HOSTNS /tmp is often 0755, so recreate dumps only after making /tmp sticky.
        |chmod 1777 /tmp /dev/shm 2>/dev/null || true
        |rm -rf /tmp/dumps /tmp/dumps[0-9] /tmp/dumps[0-9][0-9] 2>/dev/null || true
        |mkdir -p /tmp/dumps
        |chmod 1777 /tmp/dumps 2>/dev/null || true
        |fix_steam_perms
        |stage_sonames "${'$'}STAGE_ROOT" || true
        |prefer_steamrt_sonames "${'$'}STAGE_ROOT"
        |retarget_glib_sonames "${'$'}STAGE_ROOT"
        |debug "steamrt64 libresolv=${'$'}(ls -l "${'$'}STAGE_ROOT/libresolv.so.2" 2>/dev/null || echo missing)"
        |
        |(
        |  while true; do
        |    for unpack in "${'$'}PV"/tmp-*; do
        |      [ -d "${'$'}unpack" ] || continue
        |      lib="${'$'}unpack/usr/lib/x86_64-linux-gnu"
        |      if [ -d "${'$'}lib" ] && ! wrap_running; then
        |        retarget_glib_sonames "${'$'}lib"
        |        retarget_glib_sonames "${'$'}unpack/lib/x86_64-linux-gnu"
        |        stage_sonames "${'$'}lib" || true
        |        if [ ! -e "${'$'}lib/libresolv.so.2" ]; then
        |          debug "unpack ${'$'}unpack"
        |          stage_unpack_fast "${'$'}unpack" || true
        |        else
        |          prefer_steamrt_sonames "${'$'}lib"
        |        fi
        |      fi
        |    done
        |    mkdir -p /tmp/dumps
        |    chmod 1777 /tmp /tmp/dumps 2>/dev/null || true
        |    # After the uid drop the dumps dir has to belong to the app user.
        |    if [ -d /tmp/dumps ]; then
        |      chown "${'$'}APP_UID:${'$'}APP_GID" /tmp/dumps 2>/dev/null || true
        |    fi
        |    fix_steam_perms
        |    sleep 0.01
        |  done
        |) &
        |(
        |  last=
        |  ticks=0
        |  while true; do
        |    unpack=${'$'}(ls -td "${'$'}PV"/tmp-* 2>/dev/null | head -1)
        |    if [ -n "${'$'}unpack" ] && [ "${'$'}unpack" != "${'$'}last" ] && [ -d "${'$'}unpack/usr/lib/x86_64-linux-gnu" ] && ! wrap_running; then
        |      stage_unpack_full "${'$'}unpack" || true
        |      last="${'$'}unpack"
        |    fi
        |    ticks=${'$'}((ticks+1))
        |    if [ "${'$'}ticks" -ge 10 ]; then
        |      ticks=0
        |      for proc in /proc/[0-9]*; do
        |        [ -d "${'$'}proc/root/run/host" ] || continue
        |        chmod 755 "${'$'}proc/root/run" "${'$'}proc/root/run/host" 2>/dev/null || true
        |      done
        |    fi
        |    sleep 0.2
        |  done
        |) &
        |# Pressure-vessel strips LD_PRELOAD. The container-visible copy is planted
        |# on the container ld.so.preload so GTK2 still sees a completed uid drop.
        |if [ -e "${'$'}CONTAINER_PRELOAD" ]; then
        |  export LD_PRELOAD="${'$'}CONTAINER_PRELOAD"
        |fi
        |# Steam's OpenSSL looks for cert.pem; the container CA bundle is enough.
        |export SSL_CERT_FILE="${'$'}{SSL_CERT_FILE:-/etc/ssl/certs/ca-certificates.crt}"
        |# Xwayland uses real SysV shm. Leave the Android X broker to Weston.
        |unset ANDROID_SYSVSHM_SERVER
        |exec "${'$'}@"
        |""".trimMargin()

    internal fun glxHelperScript(): String = """
        |#!/bin/sh
        |# Android X has no GLX. Weston pixman presents to that display; Xwayland
        |# gives Steam a real GLX server. Keep the session env on Android X for
        |# Weston, then point Steam at Xwayland.
        |umask 022
        |export DISPLAY="${'$'}{DISPLAY:-:0}"
        |mkdir -p /tmp/gamenative-weston
        |chmod 700 /tmp/gamenative-weston
        |export XDG_RUNTIME_DIR=/tmp/gamenative-weston
        |/usr/bin/weston --backend=x11 --renderer=pixman --xwayland --width=2160 --height=1440 --idle-time=0 --no-config --log=/tmp/gamenative-weston/weston.log &
        |WPID=${'$'}!
        |i=0
        |XW=
        |while [ "${'$'}i" -lt 40 ]; do
        |  # Weston starts Xwayland on demand. "listening on display :N" is the
        |  # socket Steam must use. On this guest N is often 0: HOSTNS private
        |  # /tmp has no .X0-lock, so Xwayland claims :0 after Android X is bound.
        |  XW=${'$'}(awk '/listening on display/{d=${'$'}NF} END{print d}' /tmp/gamenative-weston/weston.log 2>/dev/null)
        |  [ -n "${'$'}XW" ] && break
        |  if ! kill -0 "${'$'}WPID" 2>/dev/null; then
        |    echo "steam-ui-glx: weston exited before Xwayland listened" >&2
        |    cat /tmp/gamenative-weston/weston.log >&2 || true
        |    exit 1
        |  fi
        |  i=${'$'}((i+1))
        |  sleep 0.25
        |done
        |if [ -z "${'$'}XW" ]; then
        |  echo "steam-ui-glx: Xwayland did not listen" >&2
        |  cat /tmp/gamenative-weston/weston.log >&2 || true
        |  kill "${'$'}WPID" 2>/dev/null || true
        |  exit 1
        |fi
        |export DISPLAY="${'$'}XW"
        |echo "steam-ui-glx: Xwayland DISPLAY=${'$'}XW" >&2
        |# The first X client can spawn lazy Xwayland; retry until GLX answers.
        |j=0
        |GLX_OK=
        |while [ "${'$'}j" -lt 20 ]; do
        |  if glxinfo -B >/tmp/gamenative-weston/glxinfo.txt 2>&1; then
        |    GLX_OK=1
        |    break
        |  fi
        |  j=${'$'}((j+1))
        |  sleep 0.25
        |done
        |if [ -z "${'$'}GLX_OK" ]; then
        |  echo "steam-ui-glx: GLX probe failed on ${'$'}XW" >&2
        |  cat /tmp/gamenative-weston/glxinfo.txt >&2 || true
        |  cat /tmp/gamenative-weston/weston.log >&2 || true
        |  ls -l /tmp/.X11-unix >&2 || true
        |  kill "${'$'}WPID" 2>/dev/null || true
        |  exit 1
        |fi
        |# Xwayland is started by root. After Steam drops to the app uid, local
        |# connections without a cookie are rejected unless local users are allowed.
        |xhost +local: >/tmp/gamenative-weston/xhost.txt 2>&1 || true
        |exec /bin/sh $PV_HELPER_GUEST_PATH "${'$'}@"
        |""".trimMargin()

    private val WHITESPACE = Regex("\\s+")
}

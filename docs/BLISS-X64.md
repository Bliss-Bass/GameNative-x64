# Bliss x86_64 Android host port

Branch **`bliss-x64`** tracks GameNative changes for Bass:Lineout x86_64 tablets
(ax86). Upstream default remains ARM64 + Box64/FEX.

## Build (ax86)

```bash
./gradlew :app:assembleModernX64Release
```

JNI prebuilts for `x86_64` are staged under `app/src/modernX64/jniLibs/x86_64/`.
Build open-source libs with `./scripts/build-x86_64-jni.sh` (see README there).
1.4 X sessions load `libahbimage.so` at start; that x86_64 prebuilt has to be in the APK.
PulseAudio and x86_64 bionic libs (FreeType/fontconfig, **X11 client libs** for
`winex11.drv`, and a `libvulkan.so.1` → `/system/lib64/libvulkan.so` symlink) use
`./scripts/build-x86_64-pulse.sh` and `./scripts/build-x86_64-bionic-libs.sh`;
assets land in `app/src/modernX64/assets/`.

**Blockers for full runtime:** proprietary ARM-only `libredirect-bionic-wx.so`,
`libhook_impl.so`, `libmain_hook.so`, plus `libevshim.so` (SDL2 headers) and
`libwinlator_11.so`. Modern Bionic skips redirect preload on x86_64 until upstream
ships x86_64 redirect binaries.

## ax86 graphics

See [ax86-graphics.md](ax86-graphics.md) for Mesa/Vulkan boot props on Lineout images.

## LSFG-VK (frame generation) on x86_64

Bionic containers can arm Lossless Scaling FG on Mesa (Intel/AMD). Rebuild the layer with
`./scripts/build-x86_64-lsfg.sh` (submodule `lsfg-vk-android` at **v1.0.4-android**); the
APK ships `liblsfg-vk-layer.so` under `modernX64/jniLibs/x86_64/` plus
`assets/lsfg_vk/android_x86_64/`.

Requirements: Bionic container, Graphics → enable LSFG, Steam app **993090**
(`Lossless.dll`) installed. Launch logs `LsfgVkManager: LSFG armed…`; live proof is
`~/.config/lsfg-vk/stats.txt` (`fps` ≈ `base` × multiplier). Prefer DRI3 presents
(`debug.gamenative.presentation=dri3`) so FG frames stay cheap.

## Linux Apps and browsers

Ubuntu's archive `firefox` / `chromium-browser` packages are **snap transitional stubs**
(`NoDisplay` desktop entries, `/usr/bin/firefox` only wraps `/snap/bin/firefox`). Snap does
not work under our PRoot session, so those installs never appear in Linux Apps.

The rootfs therefore ships Mozilla's APT source (`packages.mozilla.org`) by default, pins
it above Ubuntu, and holds `snapd` / the transitional stubs at priority -10. `ca-certificates`
is installed with the graphical session packages before that HTTPS source is enabled.
Opening a Linux session applies the policy once (stamp `.apt_policy_version`) and installs
the real Firefox `.deb` so it shows up in the Apps list. Chromium has no equivalent
Mozilla/Ubuntu deb — use Firefox, or install a third-party Chromium/Chrome deb yourself.

Browsing under PRoot also needs Firefox's content sandbox off: user namespaces / seccomp are
not available, and content processes otherwise SIGSEGV (`MOZ_DISABLE_CONTENT_SANDBOX=1` is set
in the guest env). `dbus-x11` is installed so `dbus-launch` exists for GTK/Firefox session bus
setup.

Audio for Linux apps uses the same bionic PulseAudio + AAudio sink as games: the daemon's
socket is created at `{rootfs}/tmp/.sound/PS0`, `PULSE_SERVER` is set in the guest, and
`libpulse0` is installed so Cubeb can connect. Without that bridge, YouTube and similar sites
open but never start playback. `ffmpeg` is installed so Firefox can decode AAC
(`audio/mp4a-latm`) and other codecs it does not ship itself. Firefox children also need
`MOZ_DISABLE_UTILITY_SANDBOX=1` and libavcodec symlinks under `/usr/lib/firefox` — otherwise
the utility sandbox blocks dlopen of system ffmpeg and tabs still report no AAC decoder.
Audio must remain in the utility process; disabling it makes play fail with
`NS_ERROR_DOM_MEDIA_DENIED_IN_NON_UTILITY` (RDD cannot decode audio).

Widevine/EME is enabled by default via `distribution/policies.json`
(`EncryptedMediaExtensions`) and `defaults/pref/gamenative-media.js`. Firefox still
downloads the proprietary CDM on first use; until then DRM sites may show as unsupported.

Graphical session packages also include `librsvg2-common` (SVG gdk-pixbuf loader). Without
it, GTK apps that ship SVG assets — notably Pitivi — crash at import and leave a black
session. OpenShot 4.x needs its package dir on `PYTHONPATH` for `from qt_api import …`;
`configureSession` writes a `/usr/local/bin/openshot-qt` shim when the real binary is
installed so drawer stubs keep working.

When the Bliss stub-installer addon is on the device, Linux apps discovered by a scan and
installed games are published into the Android app drawer automatically. A scan also runs when
leaving the Linux terminal or stopping a Linux session (so apt installs appear without opening
Linux Apps). Removing an entry from Linux Apps (or the game menu) suppresses auto-publish until
the user adds it again.

To start over: **Linux Apps → trash icon (Reset Linux environment)**, or
`adb shell rm -rf /data/data/app.gamenative/files/linux` then reopen the terminal to reinstall.

## Linux app session internals

- `LinuxSessions` registry + `LinuxSessionService` foreground service
  (`foregroundServiceType specialUse`), keyed by entry id
- `LinuxSession` interface - display, run, stop; Xvnc/RFB path behind it
- Teardown - `GuestProcesses` kills the whole guest process group
- Liveness-aware stale display lock, so sessions do not collide on a display
- `LinuxSessionActivity` with a per-app document URI (`gamenative://linux/<entryId>`) -
  one freeform task per Linux app
- Entry id in stub metadata + trampoline extras; a fingerprint change triggers an
  automatic reconcile/republish
- Session mode pref (`CLOSE_WITH_APP` / `KEEP_RUNNING`), per-app stop/restart, Stop all
  header and notification actions
- GTK4 window fill - the `fit-windows.sh` watcher maximizes windows after their size hints
  relax (openbox's map-time rule alone misses the GTK4 hint window)
- `LinuxDisplayScale` converts Android DPI (160 baseline) to X DPI (96 baseline), fixing a
  ~1.7x overshoot on ax86 displays
- Launcher entries are kept even when Android cannot decode their icon at scan time
- Drawer-launched Linux apps get the app list as their task parent
- Extra debug logging (Linux Apps, or `debug.gamenative.linuxdebug=1`) tails the
  guest Steam console to logcat tag `LinuxSessionDebug` and reports a 20s stall

## Host-namespace Linux backend (Bass-only)

PRoot remains the default everywhere. On Bass images that ship the linux-services hostns
stack, Distros → **Linux runtime** can switch to **Native namespaces**. Guests run via a
root init daemon (`gamenative-hostnsd`) and an unprivileged client
(`/system/bin/gamenative-hostns-client`): app processes have `NO_NEW_PRIVS`, so the setuid
wrapper alone cannot elevate. The daemon `unshare`s a mount namespace and chroots into the
Ubuntu rootfs (overlay under `files/linux/hostns-overlay/`). It never bind-mounts the host's
whole `/dev` (that wiped binder nodes in early spikes).

**Identity:** sessions drop to a guest login (`gnx`) whose uid/gid match the Android app
that owns the rootfs, so `$HOME=/root` stays writable for both GNX `configureSession` and
the guest (Firefox no longer hits the “running as root” refusal). Real root remains for
admin; that user has passwordless `sudo`. Set `HN_KEEP_ROOT=1` or pass `--keep-root` only
for bootstrap helpers (e.g. `chpasswd`) that must stay euid 0. PRoot is still fake-root
only and cannot use this model.

**Root password:** Distros → Guest identity (and Settings → System → Linux Services → Set
root password) write the guest `root` hash via `chpasswd`. The plaintext is never stored in
app prefs. Use it for `su`; day-to-day sessions still start as `gnx`.

- Binaries/scripts: `vendor/ax86-lite/addons/linux-services/.../hostns/`
- Socket: `/dev/socket/gamenative_hostns`
- AIDL: `org.ax86.linuxservices.ILinuxRuntime` (optional; GNX prefers the client binary)
- Jobs: optional `"backend":"hostns"` in the job JSON
- Stock Googlebook / Play installs: client/daemon absent → UI stays on PRoot only

## Wine menu clicks after an upstream merge

After an upstream merge, Wine/Proton menu clicks can die even though the cursor still moves.
That has happened before. Check a real guest menu click after every merge slice.

- Shift+Esc Quick Menu is Compose, not the guest X path. Overlay mouse working does not prove
  guest clicks work.
- Captured clicks can reach `XServer.injectPointerButtonPress` and still never become a Wine
  core ButtonPress.
- Wine ClipCursor uses `XGrabPointer` on a clip window that does not SelectInput ButtonPress.
  Motion already used the grab mask; buttons used `Window.sendEvent`, which only sees SelectInput.
- Proton 10 `winex11` ignores `XI_ButtonPress` for menus. Core ButtonPress is required.
- Fix: `32b1ed1f` on `merge/upstream-1.3.0`. `InputDeviceManager.deliverPointerButton` delivers
  grabbed press/release through the grab listener/mask, matching motion.
- Proven on Lineout Prodeus: deliver logged; PRESS TO START and User Name click worked.
- 1.4 also needs `libahbimage.so` in `modernX64/jniLibs/x86_64/`. Without it the app crashes on
  launch with `UnsatisfiedLinkError` before any guest click can happen.
- 1.4 Lineout smoke after packaging that library: Prodeus reached the login dialog and a USB
  mouse click focused User Name; Half-Life 2 reached the main menu and a guest click opened the
  Keyboard options tab. Shift+Esc Quick Menu opened in both sessions.

This is not a guarantee for every mouse game. Relative mouse goes to `WinHandler`. Android may
fail to inject. Raw/relative readers are separate. Linux sessions already had uncaptured-button
forwarding.

Photosensitivity Warning: cursor motion may not register until Return. Device driving that
worked: keyboard Return, then virtual touchpad.

## Roadmap

- **R8 minification** - fix the Compose recomposition loop ANR so release builds can drop
  `-PnoMinify=true`

## Upstream

Contribute `HostCpu`, launcher branches, and CI in small PRs to
[utkarshdalal/GameNative](https://github.com/utkarshdalal/GameNative).

Product integration (preinstall APK): Bliss-Bass `gamenative` addon in
`vendor/ax86-lite/addons/gamenative/`.

## Port debug builds (`BLISS_PORT_DEBUG`)

The `modernX64` flavor sets `BuildConfig.BLISS_PORT_DEBUG = true`. All other
flavors leave it `false`.

When the flag is **true** (ax86 port / dev builds):

- PostHog is not initialized; `Telemetry.capture()` is a no-op
- Game-run / compatibility API submissions are skipped (`GameFeedbackUtils`)
- Automatic exit-feedback prompts after a game session are suppressed
- Guest launches enable `WINEDEBUG=+seh,+module,+d3d9,+dxgi,+vulkan`, `PROTON_LOG=1`,
  and `DXVK_LOG_LEVEL=info`; Wine stderr is forwarded to logcat as `WineGuest`

## x86_64 system Vulkan (`HostGraphicsEnv`)

On x86_64 hosts with graphics driver **System**, `HostGraphicsEnv` strips ARM
Turnip/Wrapper env vars (`TU_DEBUG`, `ZINK_*`, `VK_LAYER_PATH`, `WRAPPER_*`, …)
so DXVK uses the device Mesa ICD (`ro.hardware.vulkan=intel` on ax86). It also
ensures `WINEDLLOVERRIDES` includes native DXVK DLLs for D3D9–D3D11.

## x86_64 X11 display (`HostDisplayEnv`)

Without ARM `libredirect-bionic-wx.so`, guest libX11 cannot reach `/tmp/.X11-unix`
when `DISPLAY=:0`. `HostDisplayEnv` points `DISPLAY` at the absolute in-app
socket (`{imagefs}/tmp/.X11-unix/X0`), aligns `TMPDIR`/`XDG_RUNTIME_DIR` with
that tree, and unsets `WINE_X11FORCEGLX` (no GLX on the Android X server).

X11 stays the default game display on x86_64. Direct DRI3 presents can import a
guest dma-buf as an `AHardwareBuffer` and, with Native Rendering+, scan it out
without the compositor shader. That path is the performance baseline.

## Optional x86 gamescope

`HostGamescope` is the x86 gate. Until `PRESENT_PATH_READY` is true, every x86
launch stays on X11 even if a container still says gamescope.

Keep upstream ARM gamescope gated: do not ship or rebuild `libgamenative_drm.so`
or `libadrenotools_gamescope.so` for x86. A later optional x86 display server is
our own sidestep, updated apart from upstream's ARM daemon.

Locked plan for that optional mode:

- The Deck-like UI is the **Linux Steam client** in the Ubuntu guest, not
  Windows Steam Big Picture and not GameNative's library UI.
- GameNative Steam installs stay in one library. Internal installs live under
  `{dataDir}/Steam/steamapps/common`; external libraries stay on their volumes.
  Bind those roots into the Linux guest. Do not copy game trees into the rootfs.
- Linux Steam lists those installs as **non-Steam shortcuts**, the same way
  Heroic Games Launcher adds Epic/GOG titles: `shortcuts.vdf` entries whose
  `Exe` is a GameNative launch stub and whose `LaunchOptions` name the game.
  Do not write `appmanifest_*.acf` / `libraryfolders.vdf` for them. Linux Steam
  did not install these depots, and treating them as Steam-owned apps would
  make the client try to validate or re-download.
- Those installs are the Windows depots GameNative already downloaded
  (`hl2.exe`, and so on). Library visibility is the bind plus the shortcut.
  Play from that UI still needs a runner: guest Proton/Wine, or a handoff
  back into GameNative's existing Wine session. Native Linux depots would be
  a second download.
- Default Wine game launches and the Linux desktop/apps stay on Android X with
  the current DRI3 present path. Gamescope is the display server only for this
  optional mode.
- Nested x86 gamescope + Xwayland is the compositor. Present its output to the
  GameNative `Surface`, preferring dma-buf import. A per-frame CPU copy is not
  acceptable as the first enabled path.
- The Steam UI session defaults to fullscreen, the same way a Wine game leaves
  freeform. Drag down twice from the top of the screen to restore freeform.
- Order: bind the library and publish GameNative titles as non-Steam
  shortcuts; finish nested gamescope + Xwayland; present that session; then
  launch from the Deck UI through the chosen runner.

Already landed:

- PRoot binds each GameNative Steam library into Ubuntu at
  `/mnt/gamenative-steam` (and `-2`…). `LinuxSteamLibrary` writes Heroic-style
  `shortcuts.vdf` entries for installed titles and a `/usr/local/bin/gamenative-launch`
  stub. Shortcuts land in `root/.local/share/Steam/gamenative/shortcuts.vdf` and
  merge into existing `userdata/<id>/config/shortcuts.vdf` files. Host
  `steamapps` stays without GameNative-written ACFs or `libraryfolders.vdf`.
  Lineout's Ubuntu guest can see the bound Half-Life 2 and Prodeus trees.
  HOSTNS still needs the OS inner script to grow the same bind. Lineout has the
  Linux Steam client installed; listing still needs a logged-in Steam UI.
- The Linux Steam UI session requests fullscreen windowing on launch. Other
  Linux apps stay freeform. Drag down twice from the top of the screen to make
  the Steam window freeform.
- Steam's pressure-vessel runtime needs user namespaces. PRoot fails that check
  (`bwrap: Creating newroot failed`), and HOSTNS as the unprivileged `gnx` login
  cannot create those namespaces. On Bass the Steam UI therefore starts through
  HOSTNS as root. `STEAM_RUNTIME=0` skips the check but then misses the runtime's
  32-bit libraries.
- Build bionic x86_64 nested gamescope with `scripts/build-x86_64-gamescope.sh`.
  The script stages a local binary under gitignored
  `native/gamescope-x86_64/stage/bin/gamescope` and packs
  `app/src/modernX64/assets/gamescope-x86_64-20261224.tzst`. `--pack` rebuilds
  that archive from an existing stage. `--self-test` checks that the staged ELF
  is x86-64 Android and does not link `libgamenative_drm.so`,
  `libadrenotools_gamescope.so`, or `libandroid.so`. `HostGamescopePayload`
  extracts the archive to `filesDir/gamescope_x86_64` on x86; it does not start
  a gamescope session. Lineout can run that binary. The Ubuntu guest also
  installs distro `xwayland`, `gamescope`, `mesa-utils`, `weston`, and
  `mesa-vulkan-drivers` for the Steam UI runtime, plus the DroidDeck host
  extras Steam UI still needed on x86: Noto fonts, `xdg-utils`,
  `pulseaudio-utils`, `libxcb-keysyms1`, `libopengl0`, `libarchive-tools`,
  `zstd`, `python3-zstandard`, `strace`, and `libwlroots-0.19`. Noble has no gamescope
  package, so that install uses the 24.04 backport PPA, which also supplies
  wlroots 0.19 and the newer pixman it needs. Steam UI starts
  guest Weston pixman on Android X and points Steam at Xwayland for GLX.
  Linux guests LD_PRELOAD a glibc sysvshm interposer so Weston can present
  through MIT-SHM. Settings gamescope and `PRESENT_PATH_READY` stay off.
- Leave `GameNativeDrm.kt` and the ARM JNI names alone. Gate the x86 path with
  `HostGamescope` so merge hooks stay one-liners. `XServerScreen` already asks
  `HostGamescope.forceX11Session()` instead of hard-coding the x86 X11 force.
- First enabled slice needs present, input, and FPS/refresh. HDR, ReShade, KMS
  LSFG, and the neural scaler can stub.
- Offer it as an optional mode, off by default. Put the global default in
  Settings → Performance, next to Frame presentation. Put a per-game override
  on the container Graphics tab. The in-game Quick Menu is a launch-time
  display choice, so it stays out of that sidebar.

Until that present path exists, x86 sessions stay on X11.

## Game session memory (`GameSessionMemory`)

While a container is running, `GameManager.setGameState(MODE_GAME_PLAYING)` is
set and Coil bitmap caches are dropped on memory pressure. This improves survival
under moderate pressure but does not override lmkd when RAM is critically low.

When the flag is **false** (normal upstream builds), behavior is unchanged:
user opt-out via Settings still applies to PostHog; compatibility reporting works
as shipped.

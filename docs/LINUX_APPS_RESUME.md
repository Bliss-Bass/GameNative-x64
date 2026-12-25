# Linux apps in GameNative — working notes

Running notes for the Linux userland work. Not a design doc; the plan lives with the task
list.

## Where the work stands

Tagged `linux-apps-phase4-app-entries` in both this repo and `vendor_ax86-lite`.

Committed: PRoot for x86_64, the Ubuntu rootfs installer, the Termux-based terminal
screen, graphical session packages (openbox + xsettingsd from apt; default X server is
the in-process Android/Winlator X with DRI3/Present, with Xtigervnc+RFB kept as a
Settings opt-in compatibility backend on Linux Apps), the Linux session screen with
both an app and a minimal-desktop profile, `.desktop` scanning with a Linux Apps
screen, shared-storage binding into the guest, and app-drawer entries for both Linux
apps and installed games.

Verified: freeform Firefox on Android X fills the task, touchscreen mode maps taps, and
Wine games keep their own ImageFs `:0` untouched. Switch **Linux display backend** on
Linux Apps to **Xtigervnc (compatibility)** if Android X has input or graphics issues;
sessions stop on change so the next launch uses the selected transport.

Remaining, in rough order: presentation latency (see
`X86_64_VULKAN_PROVISIONING.md` — the missing x86_64 SysV interposer is the near-term
item), repointing the ROM `linuxwindow` addon and deleting the dead Debian/Wayland
scaffolding, then the userland gaps that have no bridge yet at all: audio, GL for demanding
apps, camera and Bluetooth. Session polish is queued separately (double cursor, colours
arriving lighter than sent, panel noise, a wallpaper, and the app's own name and icon in
Android's title bar).

The optional Steam Deck-like mode is locked in `docs/BLISS-X64.md`: Linux Steam in
this Ubuntu guest, with GameNative's existing Steam libraries bound in rather than
copied, and those titles listed as non-Steam shortcuts. PRoot already binds the
libraries and writes the shortcut file. Default Linux desktop and app sessions
stay on Android X. Gamescope is only the display server for that optional mode.
The Steam UI session defaults to fullscreen like a game. Drag down twice from
the top of the screen to restore freeform. Steam needs user namespaces, so on Bass that session uses
HOSTNS as root. Lineout got past that check. HOSTNS does not yet see the extra
Steam library bind.

2026-12-25: RANDR is on Android X. Live Lineout copies of the host libs that
SteamRT omits (`libstdc++`, `libffi.so.8`, `libresolv.so.2`, …) into the
pressure-vessel unpack `usr/lib/x86_64-linux-gnu` got `steamui.so` loaded.
Steam then logged `OpenGL GLX extension not supported by display` and exited.
Android X still has no GLX. Product helper
`/root/.config/gamenative/steam-ui-pv.sh` stages those libs as HOSTNS root.
The RANDR + runtime-package + helper APK still needs a device smoke.
Steam UI runtime packages now also pull guest `xwayland`, `gamescope`, and
`mesa-utils` (`glxinfo`). Noble dropped gamescope, so the guest adds
`ppa:3v1n0/gamescope` and pins only the newer wlroots/wayland/libliftoff
packages that backport needs. Ubuntu installs the gamescope binary at
`/usr/games/gamescope`. Lineout `ldd` of Xwayland, gamescope, and glxinfo
found no missing shared libraries. Installing those bins does not start a
gamescope session or turn on `PRESENT_PATH_READY`.

The 15:01 APK installed those packages, then crashed with
`Steam UI runtime install incomplete, missing: usr/bin/gamescope`.
The marker is now `usr/games/gamescope`. The 15:10 APK launched Steam UI
without that crash. Steam still paints nothing (MIT-SHM attach fails),
then after taps steamui loaded and the client exited on
`OpenGL GLX extension not supported by display`. Guest Xwayland is
installed, but this session is still talking to Android X.

Fullscreen Steam UI hid the update and fatal dialogs. Dragging down twice
from the top of the screen restored freeform on Lineout and showed
`Steam - Fatal Error` / `Failed to load steamui.so`. This launch's console
said `dlmopen steamui.so failed: libz.so.1: cannot open shared object file`.
Unpack `tmp-PY5X03` appeared at 15:13:04, steamui failed at 15:13:07, and
the helper finished staging at 15:13:11. The helper now copies `libz.so.1`
with the other critical sonames before the slower full host-lib copy.
The 15:45 APK relaunch loaded steamui with no `libz.so.1` miss, then
Steam exited again on `OpenGL GLX extension not supported by display`.

GLX probe on Lineout: guest gamescope has no x11 backend. Headless
gamescope plus Xwayland gave accelerated Intel GLX after installing
`mesa-vulkan-drivers`, with `XDG_RUNTIME_DIR` and a root-owned
`/tmp/.X11-unix`. Nested `--backend sdl` on Android X hung after script
load. During the weston x11 probe, userdata remounted `emergency_ro`
after `dm-0` I/O errors, so device writes stopped.

After reboot, Steam verified and restarted, then exited on GLX. The
Android side never painted that restart: Linux guests used real SysV
shmids the X server cannot attach, and weston x11 died because Android X
did not advertise XKEYBOARD (`libxcb` then closed the connection). The
Steam UI launch now starts guest Weston pixman + Xwayland, preloads a
glibc sysvshm interposer, and talks to a broker socket on
`/run/gamenative-sysvshm/SM0`. Settings gamescope and
`PRESENT_PATH_READY` stay off.

2026-12-25: Lineout guest now also has the remaining DroidDeck x86 host
packages that were still missing: `fonts-noto-core`,
`fonts-noto-color-emoji`, `xdg-utils`, `pulseaudio-utils`,
`libxcb-keysyms1`, `libopengl0`, plus debug/file extras `libarchive-tools`,
`zstd`, `python3-zstandard`, `strace`, and `libwlroots-0.19`. Noble's
gamescope PPA supplies wlroots 0.19 after pinning `libpixman-1-0` to that
PPA. `libc-gconv-modules-extra` is not a Noble package; the guest already
has libc6 gconv modules. Live `ldd` of steam/steamui/steamwebhelper was
already clean. The restarted client is still hitting the uid-drop IPC
assertions after those packages landed.

Linux session extra logging is off unless Extra debug logging is on, or
`adb shell setprop debug.gamenative.linuxdebug 1`. modernX64 keeps
`BLISS_PORT_DEBUG`; other flavors stay quiet. When it is on, logcat tag
`LinuxSessionDebug` tails `console-linux.txt` and `bootstrap_log.txt` from
the current length, marks lines with failed/error/No such file/dlmopen/GLX,
and warns if a Steam UI console sits still for 20s. The PV helper then
prints unpack and `libstdc++` staging to stderr.

What Lineout showed:
- Fullscreen stays white until a tap/click expose. Then the small Steam dialog
  is visible top-left on the dark APP background. Loading-bar / "Checking for
  available updates" / "Verifying installation" is SteamUpdateUI. The bar looks
  frozen because MIT-SHM attach fails `BadAccess` and later frames never present.
- `WindowManager.configureWindow` APP fill-lock stretched sizable top-levels,
  including `WM_TRANSIENT_FOR` dialogs, to 2160x1440. `fitTopLevel` already
  centers those transients; fill-lock undoes that. 2026-12-25 Lineout: Steam
  bootstrap sat 30 min on `Updating symlink` with a white screen; one tap
  exposed the 480x176 update dialog and the console immediately continued.
  Fill-lock now leaves transients and DIALOG/SPLASH at their own size.
- After that expose, inner Steam still failed `dlmopen steamui.so`:
  `libstdc++.so.6: No such file or directory`. The PV helper had been killed
  during diagnosis, so unpack `tmp-94JI03` stayed `0700` with no staged
  `libstdc++`.
- X opcodes 24 `ConvertSelection`, 31 `GrabKeyboard`, and 32 `UngrabKeyboard`
  are unimplemented and return `BadRequest`.
- Launch that reaches steamui: `am start --user 0 -n app.gamenative/.MainActivity
  -a app.gamenative.action.LINUX_DESKTOP --es linux_argv '/usr/games/steam
  -no-child-update-ui' --es linux_label Steam`. Stub `entryId=steam` drops extra
  argv. After unclean stop, bootstrap can sit ~1–3 min after "Verification
  complete" before SteamRT reexec. Wait for the console, then `input tap 1080 720`.
- `-no-child-update-ui` is required. Without it, leftover `child-update-ui`
  holds `steam.pipe` and the reexec'd client says Steam is already running.
- Inner Steam starts uid 0, then drops euid to the app uid `10194`. Pressure-
  vessel leaves container `/run`, `/run/host`, and `/usr` `0700 root`. After the
  drop, `dlmopen steamui.so` failed `libstdc++.so.6: Permission denied` because
  the override symlink is `/run/host/lib/x86_64-linux-gnu/libstdc++.so.6.0.33`.
- Live unlock plus copies into PV aliases were not enough: aliases are searched
  only when `LD_LIBRARY_PATH` is honoured, and the unpack default lib dir still
  had no `libstdc++.so.6`. Copying omitted ELF64 host libs into that default dir
  walked steamui from libstdc++ → libffi → libresolv → loaded. Next failure is
  missing GLX on Android X, then `XOpenIM()`.
- Also still open: OpenSSL "unable to load trusted SSL root certificates"
  (`/etc/ssl/certs/ca-certificates.crt` exists, `/etc/ssl/cert.pem` does not),
  registry Permission denied after the uid drop, HOSTNS extra Steam library
  bind, login, then shortcut listing. Do not enable gamescope Settings or
  `PRESENT_PATH_READY`.

## Things that cost time, so they are worth remembering

- **`Socket().apply { connect(InetSocketAddress(host, port), …) }` connects to port 0.**
  Inside `apply` the receiver is the socket, so `port` means `Socket.getPort()`, which is
  zero until connected. Resolve the address outside the block.
- **Steam UI white screen is two bugs.** Fill-lock plus failed SHM present leave a
  fullscreen white until expose. steamui load then fails unless the dropped app
  uid can search pressure-vessel `/run/host` and the runtime libs are actually
  findable. Screenshot-only checks miss the dialog; tap the surface.
- **PRoot's `--link2symlink` corrupts the rootfs.** It writes host-absolute targets into
  the `.l2s` symlinks it creates, which do not resolve inside the guest; dpkg's
  unpack-and-rename left `perl` dangling, which broke debconf and every postinst after it.
  `/data` is ext4 and takes real hardlinks, so the flag is gone. An install made under it
  cannot be repaired in place -- hence the layout version bump.
- **`ProcessHelper.exec` never drains the child's pipes.** A server that logs will
  eventually block in `write()`, and its own account of a failed start is lost. Use
  `LinuxProgramLauncher.start`, which logs under a tag.
- **A bare TCP connect is not proof the X server started.** A dying server from an earlier
  session can still hold the port while the new one, unable to bind, has already exited.
  Readiness reads the `RFB 003.008` greeting.
- **`DisposableEffect(session)` tears the session down as it is created**, because
  assigning the session is itself a key change. Key it on `Unit`.
- **The window caption covers the top of the surface.** Before the inset fix, xterm's
  prompt was invisible while everything else rendered, which looked like a decode bug for
  far too long. A centred marker rectangle showing while a corner one did not is what
  finally identified it.
- **xterm takes about five seconds to map.** Sampling the framebuffer before that shows an
  empty black root and proves nothing.
- **Signing with an AndroidKeyStore key depends on provider order, which is not stable.**
  `Signature.getInstance("SHA256withRSA")` picked the bundled Bouncy Castle provider, which
  rejects a keystore-backed key outright (`not a RSAPrivateKey instance`). It worked for
  Linux app stubs and failed for game stubs purely because other libraries had loaded by
  then and shifted the order. `ApkSigner.signerFor` now walks the providers and takes the
  first that accepts the key.
- **A `sharedUserId="android.uid.system"` app signed with the wrong key bootloops the
  device**, and needs a full OS reinstall to recover. Incremental builds silently used AOSP
  test-keys unless `TARGET_USE_CUSTOM_KEYS=true`. Verify certs match before pushing to
  `/system`; there is no soft failure mode here.
- **`USER_ACTION_NOT_REQUIRED` does not skip Play Protect.** It suppresses the confirmation
  prompt, not verification, so installs still stall on a scan. Only running as system uid
  and calling the hidden `disableVerificationForUid` makes it genuinely silent.
- **A `PendingIntent` for a non-exported receiver has to name the class.** An implicit one
  never arrives, and the session then looks like it committed into nothing.
- **An asset called `classes.dex` is silently dropped from the APK.** It collides with the
  app's own dex; the trampoline ships as `stub/trampoline.dex` instead.
- **`am broadcast` from a shell is not equivalent to a system broadcast.** Simulated
  `PACKAGE_FULLY_REMOVED` never reached the receiver even with
  `FLAG_INCLUDE_STOPPED_PACKAGES`; a real `adb uninstall` did. Test removal paths for real.
- **A custom game's icon is a local `.ico`, and only the app's own Coil loader can decode
  it** — the ICO decoder is registered there. Building a throwaway `ImageLoader(context)`
  per call, as `loadGameArtwork` used to, cannot read it and shares none of the caches.
- **`canRead()` on the storage root returns true without `MANAGE_EXTERNAL_STORAGE`**, which
  yields a bind mount that exists and reads nothing. `isExternalStorageManager()` is the
  only honest check. Granting it via `appops` takes effect without an app restart, but the
  banner needs a window-focus trigger to notice.
- **tint2 resolves background ids while parsing**, so a config that references one before
  defining it segfaults rather than complaining. Ordering is load-bearing.
- **`adb shell input` coordinates are device pixels, not screenshot pixels** — the trap
  already noted under Testing, hit again while driving HL2's menu. Taps land silently
  nowhere and read as the app ignoring input. Multiply by 2.109 on this panel, or read
  bounds straight out of `uiautomator dump`.
- **Chromium closing at once had two causes, and only the first was visible.** As fake root
  it refuses to start without `--no-sandbox`. With that, it still died with SIGTRAP and no
  message: PRoot's fake_id0 turned `openat("/proc/self/fd/N", O_RDONLY)` into `dup(N)`, so
  the read-only shared memory Chromium makes from a memfd came back writable and its IPC
  layer aborted. Bisecting PRoot options with a small Python memfd test found it in
  minutes; release Chromium prints nothing, and the PPA's `chromium-dbgsym` gave the
  stack. Fixed in `scripts/patches/proot-linux/0002`.
- **The freeform frame ignores `setTaskDescription`.** WM Shell's header
  (`WindowDecorTaskResourceLoaderImpl`) labels a task from its base activity's package and
  caches it, so every Linux window said GameNativeX64. A Linux app's stub now stays underneath as
  the task's root (`stub/LaunchActivity.java`, stub format 2), opening the window through
  `LinuxWindowEntryActivity`, which only lets in the stub registered for the entry. Older stubs
  hand back to MainActivity, so `LinuxSessionActivity.open` only routes through format 2 ones.

## Testing notes

- Screenshots from `adb exec-out screencap` are full resolution (2160x1440 here) even
  though the chat renders them about 1024 wide. Read coordinates off a 1024-wide preview
  and multiply by 2.109; assuming the preview matches whatever width the file was resized
  to puts every tap ~5% off, which still hits wide text buttons and reliably misses icon
  buttons, so it looks like the app ignoring input rather than a bad aim.

- Injected taps do reach the app once the coordinates are right. Drive the desktop with:

```
adb shell am start -n app.gamenative/.MainActivity \
  -a app.gamenative.action.LINUX_DESKTOP --es linux_argv xterm
adb shell am start -n app.gamenative/.MainActivity \
  -a app.gamenative.action.LINUX_TERMINAL
```

  Either works from a cold start now: the request is held and replayed once the UI is
  composed, the way game launches already were. Before that it was emitted into an event bus
  nobody was collecting from yet and silently dropped, which a launcher shortcut would have
  hit every time.

- A screen that tears something down on leaving composition reports it through its exit
  callback, which arrives after its replacement is showing. That is what popped the desktop
  ~20s after launching it over an open terminal: the terminal's shell died, and its `onBack`
  called `navigateUp` on whatever was now on top. Exit callbacks go through
  `navigateUpFrom(entry)`, which pops only while that entry is still current.

- Build and install: `./gradlew :app:assembleModernX64Debug` then
  `adb install -r app/build/outputs/apk/modernX64/debug/app-modernX64-debug.apk`.

- To check the guest's pixels independently of the presenter, forward the port and grab a
  frame: `adb forward tcp:15950 tcp:5950`. The throwaway scripts used for this were
  `/tmp/rfbgrab.py` (one full frame to a PPM) and `/tmp/rfbkey.py` (click, type, report
  damage); both are small enough to rewrite when needed.

- A clean install has been re-validated from a wiped userland: download, unpack, apt, and a
  live prompt, with `perl` a real hardlink, no `.l2s` leftovers, and no half-configured
  packages. `man-db` is silent now that its index rebuild is preseeded off -- the postinst
  drops privileges with `setpriv`, which PRoot's fake root cannot do.

- `xterm` and the fonts are shipped rather than installed by hand, and a userland missing
  them is repaired in place instead of re-downloaded, so the package list can grow without
  a layout bump. The session's config files are rewritten on every start for the same
  reason.

- The X server is told the panel's density. Without it every Xft client draws at about half
  size, and xterm ignores dpi entirely until a scalable font is named in `~/.Xdefaults`.

- Edit source only through the editor's tools. Shell edits (`sed`, heredocs) were silently
  reverted by stale IDE buffers earlier in this work.

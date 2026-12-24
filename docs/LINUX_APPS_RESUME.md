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
The Steam UI session defaults to fullscreen like a game; Android window controls
can restore freeform. Steam needs user namespaces, so on Bass that session uses
HOSTNS as root. Lineout got past that check. HOSTNS does not yet see the extra
Steam library bind.

Paused 2026-12-24 night: Steam UI still does not paint a usable client. Resume
from here tomorrow. Installed APK is still `6d1d47f0` (1.2.2 / 167). No
GameNative source edits landed for the white screen. Device guest was mutated.

What Lineout showed:
- Fullscreen stays white until a tap/click expose. Then the small Steam dialog
  is visible top-left on the dark APP background. Loading-bar / "Checking for
  available updates" / "Verifying installation" is SteamUpdateUI. The bar looks
  frozen because MIT-SHM attach fails `BadAccess` and later frames never present.
- `WindowManager.configureWindow` APP fill-lock stretches sizable top-levels,
  including `WM_TRANSIENT_FOR` dialogs, to 2160x1440. `fitTopLevel` already
  centers those transients; fill-lock undoes that.
- X opcodes 24 `ConvertSelection`, 31 `GrabKeyboard`, and 32 `UngrabKeyboard`
  are unimplemented and return `BadRequest`.
- Launch that reaches steamui: `am start --user 0 -n app.gamenative/.MainActivity
  -a app.gamenative.action.LINUX_DESKTOP --es linux_argv '/usr/games/steam
  -no-child-update-ui' --es linux_label Steam`. Stub `entryId=steam` drops extra
  argv. After unclean stop, bootstrap can sit ~1–3 min after "Verification
  complete" before SteamRT reexec. Inner client then stalls ~15–90s after
  `Xlib: RANDR missing`. Wait for the console, then `input tap 1080 720`.
- `-no-child-update-ui` is required. Without it, leftover `child-update-ui`
  holds `steam.pipe` and the reexec'd client says Steam is already running.
- Inner Steam starts uid 0, then drops euid to the app uid `10194`. Pressure-
  vessel leaves container `/run`, `/run/host`, and `/usr` `0700 root`. After the
  drop, `dlmopen steamui.so` failed `libstdc++.so.6: Permission denied` because
  the override symlink is `/run/host/lib/x86_64-linux-gnu/libstdc++.so.6.0.33`.
- Live unlock: chmod container `/run` and `/run/host` 755 via
  `/proc/<inner>/root`, and chmod the writable unpack dir
  `steamrt64/pv-runtime/.../var/tmp-*/usr` because the container `/usr` bind is
  read-only. Helper left on device: `/data/local/tmp/steam-runtime-unlock.sh`.
  After that unlock, the same load failed `libstdc++.so.6: No such file or
  directory` and Steam exited. Next job is to make steamui's ELF64 deps visible
  on a searchable path (`$ORIGIN` / steamrt64, or a working runtime search),
  without staging i386 copies or shadowing compiler runtime with unreadable
  files. Earlier live copies into steamrt64 walked librt → gobject → pipewire →
  ELFCLASS32 → libstdc++ Permission denied.
- Also still open: OpenSSL "unable to load trusted SSL root certificates"
  (`/etc/ssl/certs/ca-certificates.crt` exists, `/etc/ssl/cert.pem` does not),
  `/tmp/dumps` perms, HOSTNS extra Steam library bind, login, then shortcut
  listing. Do not enable gamescope Settings or `PRESENT_PATH_READY`.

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

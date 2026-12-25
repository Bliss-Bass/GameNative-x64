# Merging upstream GameNative into bliss-x64

`bliss-x64` is GameNative x64, the x86_64 port. `origin` is upstream
(`utkarshdalal/GameNative`), `bliss` is our fork (`Bliss-Bass/GameNative-x64`).

The rule that keeps merges cheap: **gate, do not remove**. Upstream features that do not apply on
x86_64 stay in the tree and are switched off by a host or flavor check. Our own behaviour lives in
our own files and is reached through small hooks in upstream's files.

## Before a merge

```bash
git fetch origin
git merge-base HEAD origin/master                 # last merge point
git rev-list --count $(git merge-base HEAD origin/master)..origin/master
# Preview without touching the tree:
git merge-tree --write-tree --name-only --no-messages HEAD origin/master
```

Merge in slices on a `merge/upstream-<version>` branch (each slice a merge commit at an upstream
release or large refactor), build and smoke-test each slice, then fast-forward `bliss-x64`.

After resolving:

- Rebuild `libvulkan_renderer.so` (`cmake --build app/.cxx-bliss-x64/x86_64 --target vulkan_renderer`)
  if `app/src/main/cpp/winlator/` changed; never pick either side's prebuilt binary.
- Rebuild and stage `libahbimage.so` if `app/src/main/cpp/asurfacerenderer/ahbimage.c` changed.
  1.4 `XServerScreen` loads that library when an X session starts.
- Inventory packaged binaries against the last known-good modernX64 APK:
  `./scripts/check-apk-binaries.sh`. That compares jniLibs `.so` files and native assets
  (`.tzst`, `.dll`, `.exe`, LSFG) in the current tree, so it can run before a new APK exists.
  After `assembleModernX64Release`, rerun with `--current` pointing at the new APK for a full
  APK-to-APK compare. Missing baseline payloads fail the check unless they are listed in
  `scripts/check-apk-binaries.allow-missing`. Default baseline is the last local
  `app/build/outputs/apk/modernX64/release/app-modernX64-release.apk`; pass `--baseline` with
  the signed GitHub release APK (`v1.2.0-x64.*` or later) when that file is the known-good.
- Check `.github/workflows`: ours stay (see below), upstream's release workflows stay deleted.
- Run the unit tests, then launch Boltgun, Selaco and Half-Life 2 on an Intel device with a mouse
  (in-game mouse look), check Automatic and Software copy presentation, run `scripts/linux-test`
  A to G, a Linux Services job, and a stub app launch.
- After an upstream merge, verify Wine/Proton menu clicks, not just cursor motion. Hover can work
  while clicks die if `InputDeviceManager` stops delivering grabbed ButtonPress/Release through
  the grab mask (`deliverPointerButton`). Shift+Esc Quick Menu mouse is Compose and does not
  prove the guest X path. See [BLISS-X64.md](BLISS-X64.md#wine-menu-clicks-after-an-upstream-merge).

## Where we diverge, and how it is gated

| Area | Ours | Gate / hook |
|---|---|---|
| Build flavor | `modernX64` in `app/build.gradle.kts`: `HOST_CPU`, `BLISS_PORT_DEBUG`, `PROJECT_REPO`, x86_64 ABI | Flavor fields only |
| Channels (help, issues, updates, source) | `utils/ProjectChannels.kt`, flavor strings in `app/src/modernX64/res/` | `ProjectChannels.isOwnProject` (`PROJECT_REPO` set); call sites use `ProjectChannels.supportUrl` / `sourceUrl` |
| Support relay, Discord, AI support, paywall | Not used on x64 | Debug report Send opens a GitHub issue; membership pitches suppressed by `BLISS_PORT_DEBUG` |
| Telemetry (PostHog, session and compatibility reports) | Off on x64 | `utils/Telemetry.kt`; `PluviaApp` skips PostHog setup, so upstream's direct `PostHog.capture` calls are no-ops |
| Strings | `res/values/strings_x64.xml`; renames as flavor overrides (`app_name`, LSFG wording, every locale) | upstream's `strings.xml` files stay identical to upstream |
| Host graphics | `HostBionicLibs`, `HostDisplayEnv`, `HostGraphicsEnv`, `HostGamescope`, `HostGamescopePayload`, `PresentationFallback`, `enums/PresentationPath` | `HostCpu.current().isX86_64`; x86 gamescope stays off until `HostGamescope.PRESENT_PATH_READY` |
| X server | `DRI3Extension` import listener (read by `PresentationFallback`); `PresentExtension` does not give windows an AHB on x86 | `HostCpu` check in `PresentExtension.selectInput` |
| Input | `PointerCaptureCompat`, `PointerCaptureDispatchLayout`, `TouchpadView` capture and raw deltas, input switching in `XServerScreen` | x86-only parts check `HostCpu`; the rest is generic |
| Linux apps, distros, services | `app/gamenative/linux/**`, Linux Services AIDL, stubs | Our own packages |
| Native payloads | `scripts/build-x86_64-*.sh`, `scripts/provision-x86_64-vulkan.sh`, `scripts/patches/mesa/`, `scripts/patches/proot-linux/`, `.github/actions/x64-payload` | Built in the pinned container; CI caches key on the scripts and patches |
| Assets | `app/src/modernX64/assets/bionic-libs-x86_64-*.tzst` (committed), `vulkan-x86_64-*.tzst` (built by CI) | Names in `HostBionicLibs`; a new name restages on devices |
| CI | `create_release.yml`, `compile_*_apk.yml` and `verify_build.yml` (our versions), `issue-triage.yml`; issue form in `.github/ISSUE_TEMPLATE/` | Keep ours on conflict. Upstream's `adhoc-signed-build`, `app-release-signed`, `issues-contributors-only`, `pluvia-pr-check`, `tagged-release` are deleted on purpose |
| Release tooling | `vendor/ax86-lite/addons/gamenative/tools/update_addon.sh` | Bumps, tags, waits for CI, pins and stages the addon |

## Known hot spots

These files carry both large upstream changes and our additions, so expect conflicts there:
`ui/screen/xserver/XServerScreen.kt`, `ui/PluviaMain.kt`, `utils/ContainerUtils.kt`,
`xenvironment/components/BionicProgramLauncherComponent.java`, `cpp/winlator/VulkanRendererContext.cpp`,
`MainActivity.kt`, `PluviaApp.kt`. When resolving, move our blocks into our own files behind a hook
rather than re-weaving them into upstream's code.

Upstream features that are ARM-only and should stay gated off on x86_64 rather than removed:
the ARM gamescope stack (display server choice, payloads, `libgamenative_drm.so`,
`libadrenotools_gamescope.so`, shims), Turnip and Adreno driver defaults, FEX and
Box64 options, ColorOS and Samsung-specific hints.

x86_64 keeps the in-app X11 server as the default game display. A later optional
x86 gamescope path is ours, not a rebuild of upstream's ARM daemon: nested
gamescope + Xwayland, our own Surface present, and hooks in our files.
`scripts/build-x86_64-gamescope.sh` stages the nested x86_64 binary locally and
packs `gamescope-x86_64-*.tzst` into modernX64 assets. `HostGamescopePayload`
extracts that archive on x86 without starting a gamescope session.

Locked optional-mode plan: Linux Steam in the Ubuntu guest is the Deck-like UI.
Bind GameNative's existing Steam libraries into that guest; do not copy game
trees. Linux Steam lists those titles as non-Steam shortcuts, the same way
Heroic adds Epic/GOG games. PRoot already binds those libraries and writes the
shortcut file. Play still needs guest Proton/Wine or a handoff to GameNative
Wine, because the installs are Windows depots. Default Wine launches and Linux
desktop sessions stay on Android X. The Steam UI session defaults to fullscreen
like a game. Drag down twice from the top of the screen to restore freeform. On Bass that session
uses HOSTNS as root so Steam's user-namespace check can pass. Users can turn the
Steam Deck-like mode on in Settings or per container later; X11 stays the
default. Do not enable it until that present can import dma-bufs without a
per-frame copy.

Upstream content services (best configs, compatibility stats, recommendations, component
manifests) are consumed as-is. Best configs come from ARM devices, so review how they apply on
x86_64 when upstream changes them.

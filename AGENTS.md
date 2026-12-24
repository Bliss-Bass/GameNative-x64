# GameNative-x64 agent context

Read [docs/UPSTREAM_MERGE.md](docs/UPSTREAM_MERGE.md) before merging upstream, and
[docs/BLISS-X64.md](docs/BLISS-X64.md) for port internals.

After an upstream merge, Wine/Proton menu clicks can die even though the cursor still
moves. Shift+Esc Quick Menu is Compose and is not the guest X path. Overlay mouse working
does not prove guest clicks work. Grabbed ButtonPress/Release must go through the grab
listener/mask (`InputDeviceManager.deliverPointerButton`, commit `32b1ed1f`). Details:
[Wine menu clicks](docs/BLISS-X64.md#wine-menu-clicks-after-an-upstream-merge).

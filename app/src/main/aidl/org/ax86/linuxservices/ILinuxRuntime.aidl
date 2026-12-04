// Host-namespace Linux runtime (Bass-only). GameNative binds this to spawn guests without PRoot.
//
// Bind with action "org.ax86.linuxservices.ILinuxRuntime" and package "org.ax86.linuxservices".
// Only app.gamenative (and this process) may call — see RuntimeCallerPolicy.
// Keep identical to the copy under vendor_ax86-lite/addons/linux-services.
package org.ax86.linuxservices;

interface ILinuxRuntime {

    /** 1 = probe/exec/stop/status. */
    int apiVersion();

    /**
     * Whether this device can run hostns: helper present, probe ok, overlayfs available.
     * JSON: {"available":bool,"reason":string,"helper":string,"overlayfs":bool,"euidProbe":string}
     */
    String probe();

    /**
     * Starts [argvJson] (JSON string array) inside [rootfs] with optional overlay/cwd/display.
     * Returns a handle id, or null on failure. stdout/stderr are drained by the service.
     *
     * optionsJson keys: rootfs, overlay (optional), cwd (default "/"), display (optional),
     * tag (log tag), env (optional object of string→string).
     */
    String exec(String optionsJson, String argvJson);

    /** Stops a handle from exec(), and its process group when possible. */
    boolean stop(String handle);

    /** Live handles as a JSON array of {id,pid,tag,rootfs,running}. */
    String status();
}

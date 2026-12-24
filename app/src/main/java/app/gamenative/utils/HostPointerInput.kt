package app.gamenative.utils

import android.os.Build
import android.view.InputDevice
import android.view.MotionEvent

/**
 * Shared mouse-source checks and the default runtime mode for a session.
 *
 * Captured mice report [InputDevice.SOURCE_MOUSE_RELATIVE], which does not
 * include the SOURCE_MOUSE bits. Combo keyboard receivers also advertise
 * SOURCE_TOUCHPAD, so a guard that only looks for SOURCE_MOUSE sends those
 * clicks down the finger path and drops them.
 */
object HostPointerInput {
    @JvmStatic
    fun isMousePointerSource(source: Int): Boolean {
        return sourceContains(source, InputDevice.SOURCE_MOUSE) ||
            sourceContains(source, InputDevice.SOURCE_MOUSE_RELATIVE)
    }

    @JvmStatic
    fun isMousePointerEvent(event: MotionEvent): Boolean = isMousePointerSource(event.source)

    @JvmStatic
    fun isTouchpadFingerEvent(event: MotionEvent): Boolean {
        return event.isFromSource(InputDevice.SOURCE_TOUCHPAD) && !isMousePointerEvent(event)
    }

    @JvmStatic
    fun hasHostPointerDevice(): Boolean {
        return InputDevice.getDeviceIds().any { id ->
            val device = InputDevice.getDevice(id) ?: return@any false
            isHostPointerDevice(device)
        }
    }

    @JvmStatic
    fun isHostPointerDevice(device: InputDevice): Boolean {
        if (device.isVirtual) return false
        val pointer = device.supportsSource(InputDevice.SOURCE_MOUSE) ||
            device.supportsSource(InputDevice.SOURCE_MOUSE_RELATIVE) ||
            device.supportsSource(InputDevice.SOURCE_TOUCHPAD)
        if (!pointer) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return true
        return device.isExternal || HostCpu.current().isX86_64
    }

    /**
     * Shooter sticks stay available in the overlay, but a session that already
     * has a mouse or touchpad starts in cursor mode. Touch-only devices keep
     * the container default.
     */
    @JvmStatic
    fun defaultShooterRuntime(
        containerShooterMode: Boolean,
        hasPointerDevice: Boolean,
        touchscreenMode: Boolean,
        userChoseRuntime: Boolean?,
    ): Boolean {
        if (userChoseRuntime != null) return userChoseRuntime
        if (!containerShooterMode || touchscreenMode) return false
        return !hasPointerDevice
    }

    private fun sourceContains(source: Int, flag: Int): Boolean = (source and flag) == flag
}

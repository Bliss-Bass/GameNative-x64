package app.gamenative.utils

import android.view.InputDevice
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class HostPointerInputTest {
    @Test
    fun capturedRelativeMouseCountsAsMouse() {
        assertTrue(HostPointerInput.isMousePointerSource(InputDevice.SOURCE_MOUSE_RELATIVE))
        assertFalse(
            (InputDevice.SOURCE_MOUSE_RELATIVE and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE,
        )
    }

    @Test
    fun comboTouchpadMouseCountsAsMouse() {
        val combo = InputDevice.SOURCE_MOUSE or InputDevice.SOURCE_TOUCHPAD
        assertTrue(HostPointerInput.isMousePointerSource(combo))
        val capturedCombo = InputDevice.SOURCE_MOUSE_RELATIVE or InputDevice.SOURCE_TOUCHPAD
        assertTrue(HostPointerInput.isMousePointerSource(capturedCombo))
    }

    @Test
    fun fingerTouchpadIsNotMouse() {
        assertFalse(HostPointerInput.isMousePointerSource(InputDevice.SOURCE_TOUCHPAD))
    }

    @Test
    fun mousePresentStartsInCursorMode() {
        assertFalse(
            HostPointerInput.defaultShooterRuntime(
                containerShooterMode = true,
                hasPointerDevice = true,
                touchscreenMode = false,
                userChoseRuntime = null,
            ),
        )
    }

    @Test
    fun touchOnlyKeepsContainerShooterDefault() {
        assertTrue(
            HostPointerInput.defaultShooterRuntime(
                containerShooterMode = true,
                hasPointerDevice = false,
                touchscreenMode = false,
                userChoseRuntime = null,
            ),
        )
    }

    @Test
    fun userChoiceOverridesAutoMode() {
        assertTrue(
            HostPointerInput.defaultShooterRuntime(
                containerShooterMode = true,
                hasPointerDevice = true,
                touchscreenMode = false,
                userChoseRuntime = true,
            ),
        )
        assertFalse(
            HostPointerInput.defaultShooterRuntime(
                containerShooterMode = true,
                hasPointerDevice = false,
                touchscreenMode = false,
                userChoseRuntime = false,
            ),
        )
    }
}

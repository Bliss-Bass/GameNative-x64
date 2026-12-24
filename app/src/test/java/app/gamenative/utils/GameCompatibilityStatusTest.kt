package app.gamenative.utils

import app.gamenative.data.GameCompatibilityStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class GameCompatibilityStatusTest {
    @Test
    fun missingHardwareScope_isUnknown() {
        val response = GameCompatibilityService.GameCompatibilityResponse(
            gameName = "Half-Life 2",
            state = "Works",
            tier = "all",
            tiers = mapOf(
                "all" to GameCompatibilityService.CompatibilityTierMetrics(
                    key = "",
                    sessions = 12,
                    playable = 10,
                ),
            ),
        )
        assertEquals(
            GameCompatibilityStatus.UNKNOWN,
            GameCompatibilityService.statusFor(response),
        )
    }

    @Test
    fun gpuScopeWithHardwareKey_mapsWorksToGpuCompatible() {
        val response = GameCompatibilityService.GameCompatibilityResponse(
            gameName = "Half-Life 2",
            state = "Works",
            tier = "gpu",
            tiers = mapOf(
                "gpu" to GameCompatibilityService.CompatibilityTierMetrics(
                    key = "Intel UHD",
                    sessions = 8,
                    playable = 7,
                    playableRate = 0.87,
                    ratedDevices = 4,
                    okDevices = 4,
                ),
            ),
        )
        assertEquals(
            GameCompatibilityStatus.GPU_COMPATIBLE,
            GameCompatibilityService.statusFor(response),
        )
    }

    @Test
    fun gpuScopeBroken_mapsToNotCompatible() {
        val response = GameCompatibilityService.GameCompatibilityResponse(
            gameName = "Half-Life 2",
            state = "Broken",
            tier = "gpu",
            tiers = mapOf(
                "gpu" to GameCompatibilityService.CompatibilityTierMetrics(
                    key = "Intel UHD",
                    sessions = 8,
                    playable = 1,
                    ratedDevices = 4,
                    okDevices = 0,
                ),
            ),
        )
        assertEquals(
            GameCompatibilityStatus.NOT_COMPATIBLE,
            GameCompatibilityService.statusFor(response),
        )
    }
}

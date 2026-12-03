package dev.personal.tv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceTierTest {
    @Test
    fun classifiesLowEndDevicesByRamCoresOrOldSdk() {
        assertTrue(DeviceTier.classify(isLowRam = true, memoryClassMb = 512, cpuCores = 8, sdkInt = 34))
        assertTrue(DeviceTier.classify(isLowRam = false, memoryClassMb = 128, cpuCores = 4, sdkInt = 30))
        assertTrue(DeviceTier.classify(isLowRam = false, memoryClassMb = 192, cpuCores = 4, sdkInt = 30))
        assertTrue(DeviceTier.classify(isLowRam = false, memoryClassMb = 512, cpuCores = 2, sdkInt = 30))
        assertTrue(DeviceTier.classify(isLowRam = false, memoryClassMb = 256, cpuCores = 4, sdkInt = 25))
    }

    @Test
    fun keepsModernMidHighDevicesStandard() {
        assertFalse(DeviceTier.classify(isLowRam = false, memoryClassMb = 256, cpuCores = 4, sdkInt = 28))
        assertFalse(DeviceTier.classify(isLowRam = false, memoryClassMb = 512, cpuCores = 8, sdkInt = 34))
    }

    @Test
    fun adjustsAnimationDurationsByTier() {
        DeviceTier.overrideForTest(true)
        assertEquals(90, DeviceTier.focusAnimMs)
        assertEquals(110, DeviceTier.crossfadeMs)
        DeviceTier.overrideForTest(false)
        assertEquals(150, DeviceTier.focusAnimMs)
        assertEquals(200, DeviceTier.crossfadeMs)
    }
}

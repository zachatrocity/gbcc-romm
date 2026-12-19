package com.philj56.gbcc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenLayoutHelperTest {
    @Test
    fun landscape20by9GbaFillsSafeAreaAt3To2() {
        // Simulated 20:9 phone at 2x density: 1710x822 px with 312px side margins, 40px vertical margins
        val dims = ScreenLayoutHelper.computeScreenSize(
            availWidth = 1710 - 624,
            availHeight = 822 - 80,
            aspectWidth = 240,
            aspectHeight = 160,
            integerScale = false
        )
        assertEquals(1086, dims.width)
        assertEquals(724, dims.height)
    }

    @Test
    fun landscape16by9GbaFitsWithoutClipping() {
        // Simulated 16:9 phone at 2x density: 1280x720 px with 312px side margins, 40px vertical margins
        val dims = ScreenLayoutHelper.computeScreenSize(
            availWidth = 1280 - 624,
            availHeight = 720 - 80,
            aspectWidth = 240,
            aspectHeight = 160,
            integerScale = false
        )
        assertEquals(656, dims.width)
        assertEquals(437, dims.height)
        assertTrue(dims.width <= 1280 - 624)
        assertTrue(dims.height <= 720 - 80)
    }

    @Test
    fun landscapeGbcPreservesIntegerScaling() {
        val dims = ScreenLayoutHelper.computeScreenSize(
            availWidth = 1086,
            availHeight = 742,
            aspectWidth = 160,
            aspectHeight = 144,
            integerScale = true
        )
        // 742 / 144 = 5 -> 800x720
        assertEquals(800, dims.width)
        assertEquals(720, dims.height)
    }

    @Test
    fun portraitGbaUsesFullAvailableWidth() {
        // Simulated 20:9 phone portrait at 2.625x density: 1080x2240 px, 20dp (~53px) side margins
        val dims = ScreenLayoutHelper.computeScreenSize(
            availWidth = 1080 - 106,
            availHeight = (2240 * 0.48f).toInt() - 63,
            aspectWidth = 240,
            aspectHeight = 160,
            integerScale = false
        )
        assertEquals(974, dims.width)
        assertEquals(649, dims.height)
    }
}

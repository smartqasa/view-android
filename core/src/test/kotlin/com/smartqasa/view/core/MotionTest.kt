package com.smartqasa.view.core

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MotionTest {
    private fun sample(motion: Motion, t: Long, base: Int, count: Int = 0, contrast: Int = 0): Boolean {
        val frame = ByteArray(16 * 12) { (base + if (it < count) contrast else 0).toByte() }
        return motion.update(ByteBuffer.wrap(frame), 16, 12, 16, 1, t)
    }

    @Test fun sensitivityChangesMinimumAreaAndContrast() {
        fun detects(level: Motion.Sensitivity, cells: Int, contrast: Int): Boolean {
            val motion = Motion(level)
            assertFalse(sample(motion, 0, 70))
            assertFalse(sample(motion, 200, 70, cells, contrast))
            return sample(motion, 400, 70)
        }
        assertFalse(detects(Motion.Sensitivity.HIGH, 7, 80))
        assertTrue(detects(Motion.Sensitivity.HIGH, 8, 80))
        assertFalse(detects(Motion.Sensitivity.NORMAL, 13, 80))
        assertTrue(detects(Motion.Sensitivity.NORMAL, 14, 80))
        assertFalse(detects(Motion.Sensitivity.LOW, 23, 80))
        assertTrue(detects(Motion.Sensitivity.LOW, 24, 80))
        assertTrue(detects(Motion.Sensitivity.HIGH, 24, 22))
        assertFalse(detects(Motion.Sensitivity.NORMAL, 24, 22))
        assertTrue(detects(Motion.Sensitivity.NORMAL, 24, 32))
        assertFalse(detects(Motion.Sensitivity.LOW, 24, 32))
    }

    @Test fun allLevelsIgnoreGlobalLightChangesSmallNoiseAndIsolatedMovement() {
        for (level in Motion.Sensitivity.entries) {
            val motion = Motion(level)
            assertFalse(sample(motion, 0, 10))
            assertFalse(sample(motion, 200, 160, 90, 6))
            assertFalse(sample(motion, 400, 40))
            assertFalse(sample(motion, 600, 70, 48, 80))
            assertFalse(sample(motion, 800, 70, 48, 80))
            assertFalse(sample(motion, 1000, 70))
            assertFalse(sample(motion, 3000, 70, 48, 80))
        }
    }

    @Test fun motionNeedsTwoSpatialChangesAndIgnoresExposureAndTooFastFrames() {
        val motion = Motion()
        fun frame(t: Long, base: Int, offset: Int = -20): Boolean {
            val bytes = ByteBuffer.allocate(20 * 12)
            for (y in 0..11) for (x in 0..15)
                bytes.put(y * 20 + x, (base + if (x in offset..offset + 2) 80 else 0).toByte())
            return motion.update(bytes, 16, 12, 20, 1, t)
        }
        assertFalse(frame(0, 40))
        assertFalse(frame(200, 120))
        assertFalse(frame(400, 120, 3))
        assertFalse(frame(450, 120, 4))
        assertTrue(frame(600, 120, 5))
        assertFalse(frame(800, 120, 5))
        assertFalse(motion.update(ByteBuffer.allocate(1), 16, 12, 20, 1, 1100))
    }
}

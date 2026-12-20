package com.smartqasa.view.core

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MotionTest {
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

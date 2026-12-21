package com.smartqasa.view.core

import java.nio.ByteBuffer
import kotlin.math.abs

/** Sample a coarse brightness grid at 5 Hz. Compensate for whole-frame exposure changes. */
class Motion(private val sensitivity: Sensitivity = Sensitivity.NORMAL) {
    // Count changed samples out of 192 after subtracting the global exposure shift.
    enum class Sensitivity(val contrast: Int, val minCells: Int) {
        LOW(32, 24),
        NORMAL(24, 14),
        HIGH(16, 8),
    }

    private var last: IntArray? = null
    private var time = Long.MIN_VALUE
    private var streak = 0

    fun update(y: ByteBuffer, width: Int, height: Int, row: Int, pixel: Int, now: Long): Boolean {
        if (time != Long.MIN_VALUE && now - time < 200) return false
        if (width < 16 || height < 12 || row <= 0 || pixel <= 0) return false
        val cells = IntArray(192)
        for (i in cells.indices) {
            val x = (2 * (i % 16) + 1) * width / 32
            val line = (2 * (i / 16) + 1) * height / 24
            val offset = y.position() + line * row + x * pixel
            if (offset !in y.position() until y.limit()) return false
            cells[i] = y.get(offset).toInt() and 255
        }
        val previous = last
        last = cells
        if (time == Long.MIN_VALUE || now - time > 1500) streak = 0
        time = now
        if (previous == null) return false
        val shift = (cells.sum() - previous.sum()) / cells.size
        val changed = cells.indices.count {
            abs(cells[it] - previous[it] - shift) > sensitivity.contrast
        }
        streak = if (changed >= sensitivity.minCells) streak + 1 else 0
        return streak >= 2
    }
}

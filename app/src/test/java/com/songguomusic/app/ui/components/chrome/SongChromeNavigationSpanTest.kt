package com.songguomusic.app.ui.components.chrome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SongChromeNavigationSpanTest {

    @Test
    fun `tab centers and lens width move monotonically without mid-flight reversal during expand`() {
        val expandedWidth = 1080f
        val compactWidth = 216f
        val expandedInset = 16f
        val compactInset = 12f
        val slotCount = 4
        val steps = 40

        val slotWidths = mutableListOf<Float>()
        val centersBySlot = Array(slotCount) { mutableListOf<Float>() }
        for (i in 0..steps) {
            // Simulate expanding from compact (c = 1.0) to full (c = 0.0)
            val c = 1f - i.toFloat() / steps
            val w = expandedWidth + (compactWidth - expandedWidth) * c
            val span = songChromeNavigationSpan(
                widthPx = w,
                expandedWidthPx = expandedWidth,
                compactWidthPx = compactWidth,
                slotCount = slotCount,
                collapse = c,
                expandedInsetPx = expandedInset,
                compactInsetPx = compactInset,
            )
            slotWidths += span.slotWidth
            for (slot in 0 until slotCount) {
                val left = span.slotLeft(slot.toFloat(), c)
                centersBySlot[slot] += left + span.slotWidth * .5f
            }
        }

        // Slot width must grow strictly monotonically from compactInnerW -> cell (never bulge!)
        for (i in 1 until slotWidths.size) {
            assertTrue(
                "slotWidth reversed at step $i: ${slotWidths[i - 1]} -> ${slotWidths[i]}",
                slotWidths[i] >= slotWidths[i - 1] - 1e-4f,
            )
        }

        // Every tab center must travel strictly monotonically toward its expanded resting x
        for (slot in 0 until slotCount) {
            val centers = centersBySlot[slot]
            val movingRight = centers.last() >= centers.first()
            for (i in 1 until centers.size) {
                if (movingRight) {
                    assertTrue(
                        "slot $slot reversed left at step $i: ${centers[i - 1]} -> ${centers[i]}",
                        centers[i] >= centers[i - 1] - 1e-4f,
                    )
                } else {
                    assertTrue(
                        "slot $slot reversed right at step $i: ${centers[i - 1]} -> ${centers[i]}",
                        centers[i] <= centers[i - 1] + 1e-4f,
                    )
                }
            }
        }

        // Resting endpoints at c = 0 must match exact expanded cell geometry
        val expanded = songChromeNavigationSpan(
            widthPx = expandedWidth,
            expandedWidthPx = expandedWidth,
            compactWidthPx = compactWidth,
            slotCount = slotCount,
            collapse = 0f,
            expandedInsetPx = expandedInset,
            compactInsetPx = compactInset,
        )
        assertEquals(expandedInset, expanded.slotLeft(0f, 0f), 1e-3f)
        assertEquals(expandedWidth - expandedInset, expanded.slotLeft(3f, 0f) + expanded.slotWidth, 1e-3f)
    }
}

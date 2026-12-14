package com.songguomusic.app.ui.motion

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnchoredSearchCardTest {
    private val source = SurfaceAnchor(Rect(16f, 42f, 344f, 86f), 22f)
    private val card = Rect(16f, 40f, 344f, 740f)

    @Test fun endpointsAndIntermediateTravelStayAttachedToTheSearchField() {
        for (destination in listOf(card, card.copy(bottom = 136f))) {
            fun bounds(progress: Float) = anchoredSearchCardBounds(source, destination, progress, 1f)
            assertEquals(source.bounds, bounds(0f))
            assertEquals(destination, bounds(1f))
            var previous = source.bounds
            for (step in 1..100) {
                val current = bounds(step / 100f)
                assertEquals(destination.left, current.left, .001f)
                assertEquals(destination.right, current.right, .001f)
                assertTrue(current.top in destination.top..source.bounds.top)
                assertTrue(current.bottom > previous.bottom)
                previous = current
            }
        }
    }

    @Test fun tallCardsKeepMovingAtThePeakAndCompressGentlyOnReturn() {
        for (density in listOf(1f, 2.75f, 4f)) {
            fun Rect.scaled() = Rect(left * density, top * density, right * density, bottom * density)
            val anchor = SurfaceAnchor(source.bounds.scaled(), source.radius * density)
            val target = card.scaled()
            fun bounds(progress: Float) = anchoredSearchCardBounds(anchor, target, progress, density)
            val peak = bounds(1.04f)
            assertEquals(target.top, peak.top, .001f)
            assertTrue(peak.bottom > bounds(1.03f).bottom)
            assertTrue(peak.bottom <= target.bottom + 12f * density)
            val compressed = bounds(-.015f)
            assertEquals(anchor.bounds.top, compressed.top, .001f)
            assertTrue(compressed.bottom < bounds(-.005f).bottom)
            assertTrue(compressed.bottom >= anchor.bounds.bottom - 2.4f * density)
        }
    }
}

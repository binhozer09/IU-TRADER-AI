package com.iutraderai

import com.iutraderai.analysis.CandleDirection
import com.iutraderai.analysis.MovementTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MovementTrackerTest {
    @Test fun sharpDropAccumulatedAcrossFramesMeansBuyForRise() {
        val tracker = MovementTracker()
        tracker.onPriceY(200, 1_000)
        tracker.onPriceY(207, 1_100)
        tracker.onPriceY(215, 1_200)
        tracker.onPriceY(224, 1_300)

        assertTrue(tracker.isBrusque)
        assertEquals(CandleDirection.BAIXA, tracker.brusqueDirection)
    }

    @Test fun sharpRiseAccumulatedAcrossFramesMeansSellForFall() {
        val tracker = MovementTracker()
        tracker.onPriceY(224, 1_000)
        tracker.onPriceY(217, 1_100)
        tracker.onPriceY(209, 1_200)
        tracker.onPriceY(200, 1_300)

        assertTrue(tracker.isBrusque)
        assertEquals(CandleDirection.ALTA, tracker.brusqueDirection)
    }

    @Test fun largeSceneJumpDoesNotBecomeSharpPriceSignal() {
        val tracker = MovementTracker()
        tracker.onPriceY(200, 1_000)
        tracker.onPriceY(350, 1_100)

        assertFalse(tracker.isBrusque)
        assertEquals(null, tracker.brusqueDirection)
    }
}

package com.iutraderai

import com.iutraderai.analysis.CandleDirection
import com.iutraderai.analysis.MovementTracker
import org.junit.Assert.assertEquals
import org.junit.Test

class MovementTrackerTest {
    @Test fun displayFollowsPriceNowFrameByFrame() {
        val tracker = MovementTracker()
        tracker.instantDisplayOnPriceY(200, 1_000)
        tracker.instantDisplayOnPriceY(199, 1_033)
        assertEquals(CandleDirection.ALTA, tracker.currentInstantDisplay(1_033))
        tracker.instantDisplayOnPriceY(200, 1_066)
        assertEquals(CandleDirection.BAIXA, tracker.currentInstantDisplay(1_066))
    }

    @Test fun formingCandleMovesDisplayWhenPriceLineStaysOnSamePixel() {
        val tracker = MovementTracker()
        tracker.instantDisplay(200, 0.50, 1_000)
        tracker.instantDisplay(200, 0.49, 1_033)
        assertEquals(CandleDirection.BAIXA, tracker.currentInstantDisplay(1_033))
        tracker.instantDisplay(null, 0.48, 1_066)
        assertEquals(CandleDirection.BAIXA, tracker.currentInstantDisplay(1_066))
        tracker.instantDisplay(null, 0.49, 1_099)
        assertEquals(CandleDirection.ALTA, tracker.currentInstantDisplay(1_099))
    }

    @Test fun displayDoesNotHoldOldDirectionWhenPriceStops() {
        val tracker = MovementTracker()
        tracker.instantDisplayOnPriceY(200, 1_000)
        tracker.instantDisplayOnPriceY(190, 1_100)
        assertEquals(CandleDirection.ALTA, tracker.currentInstantDisplay(1_100))
        tracker.instantDisplayOnPriceY(190, 2_000)
        tracker.instantDisplayOnPriceY(190, 2_950)
        assertEquals(CandleDirection.NEUTRO, tracker.currentInstantDisplay(2_950))
    }

    @Test fun largeSceneJumpDoesNotBecomeSharpPriceSignal() {
        val tracker = MovementTracker()
        tracker.instantDisplayOnPriceY(200, 1_000)
        tracker.instantDisplayOnPriceY(350, 1_100)
        assertEquals(CandleDirection.NEUTRO, tracker.currentInstantDisplay(1_100))
        assertEquals(null, tracker.brusqueDirection)
    }
}

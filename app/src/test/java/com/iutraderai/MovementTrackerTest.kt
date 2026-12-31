package com.iutraderai

import com.iutraderai.analysis.CandleDirection
import com.iutraderai.analysis.MovementTracker
import org.junit.Assert.assertEquals
import org.junit.Test

class MovementTrackerTest {
    @Test fun displayFollowsPriceNowAndReversesFast() {
        val tracker = MovementTracker()
        tracker.instantDisplayOnPriceY(200, 1_000)
        tracker.instantDisplayOnPriceY(196, 1_100)
        assertEquals(CandleDirection.ALTA, tracker.currentInstantDisplay(1_100))
        tracker.instantDisplayOnPriceY(195, 1_200)
        // Tick isolado de volta não inverte: no conjunto ainda está subindo.
        tracker.instantDisplayOnPriceY(198, 1_300)
        assertEquals(CandleDirection.ALTA, tracker.currentInstantDisplay(1_300))
        tracker.instantDisplayOnPriceY(205, 1_500)
        assertEquals(CandleDirection.BAIXA, tracker.currentInstantDisplay(1_500))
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

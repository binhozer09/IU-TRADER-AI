package com.iutraderai

import com.iutraderai.analysis.CandleDirection
import com.iutraderai.analysis.MovementTracker
import org.junit.Assert.assertEquals
import org.junit.Test

class MovementTrackerTest {
    @Test fun displayFollowsPriceNowAndReversesFast() {
        val tracker = MovementTracker()
        tracker.onPriceY(200, 1_000)
        tracker.onPriceY(196, 1_100)
        assertEquals(CandleDirection.ALTA, tracker.currentDisplay(1_100))
        tracker.onPriceY(195, 1_200)
        tracker.onPriceY(198, 1_300)
        assertEquals(CandleDirection.BAIXA, tracker.currentDisplay(1_300))
    }

    @Test fun displayDoesNotHoldOldDirectionWhenPriceStops() {
        val tracker = MovementTracker()
        tracker.onPriceY(200, 1_000)
        tracker.onPriceY(190, 1_100)
        assertEquals(CandleDirection.ALTA, tracker.currentDisplay(1_100))
        tracker.onPriceY(190, 2_000)
        tracker.onPriceY(190, 2_950)
        assertEquals(CandleDirection.NEUTRO, tracker.currentDisplay(2_950))
    }

    @Test fun largeSceneJumpDoesNotBecomeSharpPriceSignal() {
        val tracker = MovementTracker()
        tracker.onPriceY(200, 1_000)
        tracker.onPriceY(350, 1_100)
        assertEquals(null, tracker.brusqueDirection)
    }
}

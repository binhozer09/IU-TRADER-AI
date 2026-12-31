package com.iutraderai

import com.iutraderai.analysis.CandleDirection
import com.iutraderai.analysis.MovementTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MovementTrackerTest {
    @Test fun gifDropPatternTriggersAt51PixelsWithin6300ms() {
        val tracker = MovementTracker()
        assertFalse(tracker.onGifDropPatternPriceY(200, 1_000))
        assertFalse(tracker.onGifDropPatternPriceY(220, 2_000))
        assertFalse(tracker.onGifDropPatternPriceY(240, 4_000))
        assertTrue(tracker.onGifDropPatternPriceY(251, 7_000))
    }

    @Test fun gifDropPatternDoesNotTriggerBelow51Pixels() {
        val tracker = MovementTracker()
        tracker.onGifDropPatternPriceY(200, 1_000)
        tracker.onGifDropPatternPriceY(220, 2_000)
        assertFalse(tracker.onGifDropPatternPriceY(250, 7_000))
    }

    @Test fun gifDropPatternExpiresAfter6300ms() {
        val tracker = MovementTracker()
        tracker.onGifDropPatternPriceY(200, 1_000)
        tracker.onGifDropPatternPriceY(220, 2_000)
        assertFalse(tracker.onGifDropPatternPriceY(251, 7_301))
    }

    @Test fun gifDropPatternDoesNotRepeatUntilPriceReturnsNearOrigin() {
        val tracker = MovementTracker()
        tracker.onGifDropPatternPriceY(200, 1_000)
        assertTrue(tracker.onGifDropPatternPriceY(251, 2_000))
        assertTrue(tracker.onGifDropPatternPriceY(260, 2_500))
        assertFalse(tracker.onGifDropPatternPriceY(204, 3_000))
        assertFalse(tracker.onGifDropPatternPriceY(220, 3_500))
    }


    @Test fun gifRisePatternTriggersAt51PixelsWithin6300ms() {
        val tracker = MovementTracker()
        assertFalse(tracker.onGifRisePatternPriceY(300, 1_000))
        assertFalse(tracker.onGifRisePatternPriceY(280, 2_000))
        assertFalse(tracker.onGifRisePatternPriceY(260, 4_000))
        assertTrue(tracker.onGifRisePatternPriceY(249, 7_000))
    }

    @Test fun gifRisePatternDoesNotTriggerBelow51Pixels() {
        val tracker = MovementTracker()
        tracker.onGifRisePatternPriceY(300, 1_000)
        tracker.onGifRisePatternPriceY(280, 2_000)
        assertFalse(tracker.onGifRisePatternPriceY(250, 7_000))
    }

    @Test fun gifRisePatternDoesNotRepeatUntilPriceReturnsNearOrigin() {
        val tracker = MovementTracker()
        tracker.onGifRisePatternPriceY(300, 1_000)
        assertTrue(tracker.onGifRisePatternPriceY(249, 2_000))
        assertTrue(tracker.onGifRisePatternPriceY(240, 2_500))
        assertFalse(tracker.onGifRisePatternPriceY(296, 3_000))
        assertFalse(tracker.onGifRisePatternPriceY(280, 3_500))
    }

    @Test fun displayFollowsPriceNowAndReversesFast() {
        val tracker = MovementTracker()
        tracker.onPriceY(200, 1_000)
        tracker.onPriceY(196, 1_100) // subiu
        assertEquals(CandleDirection.ALTA, tracker.currentDisplay(1_100))
        tracker.onPriceY(195, 1_200) // ainda subindo devagar
        tracker.onPriceY(198, 1_300) // já descendo: troca na hora
        assertEquals(CandleDirection.BAIXA, tracker.currentDisplay(1_300))
    }

    @Test fun displayDoesNotHoldOldDirectionWhenPriceStops() {
        val tracker = MovementTracker()
        tracker.onPriceY(200, 1_000)
        tracker.onPriceY(190, 1_100) // subiu forte
        assertEquals(CandleDirection.ALTA, tracker.currentDisplay(1_100))
        // Quadros parados não renovam o tempo: vira SEM MOVIMENTO.
        tracker.onPriceY(190, 2_000)
        tracker.onPriceY(190, 2_950)
        assertEquals(CandleDirection.NEUTRO, tracker.currentDisplay(2_950))
    }

    @Test fun largeSceneJumpDoesNotBecomeSharpPriceSignal() {
        val tracker = MovementTracker()
        tracker.onPriceY(200, 1_000)
        tracker.onPriceY(350, 1_100)

        assertFalse(tracker.isBrusque)
        assertEquals(null, tracker.brusqueDirection)
    }
}

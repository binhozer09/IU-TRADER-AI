package com.iutraderai.analysis

/**
 * Keeps the latest candle being drawn and emits it only when a candle with a
 * new horizontal center appears. A missing frame does not close the candle.
 */
class CandleCloseTracker {
    private var forming: Candle? = null

    @Synchronized
    fun observe(current: Candle?): Candle? {
        if (current == null) return null
        val previous = forming
        if (previous == null) {
            forming = current
            return null
        }
        if (current.centerX == previous.centerX) {
            // Refresh the live snapshot while the same candle is still forming.
            forming = current
            return null
        }
        // The chart advanced to a new candle: the last snapshot is now final.
        forming = current
        return previous
    }

    @Synchronized
    fun reset() {
        forming = null
    }
}

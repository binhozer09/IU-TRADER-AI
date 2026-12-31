package com.iutraderai.analysis

/** Calibração silenciosa da escala visual usando a largura mediana dos candles. */
class CandleScaleCalibrator {
    private var referenceMedianWidth: Double? = null
    private var scale = 1.0
    private var observations = 0

    @Synchronized
    fun observe(candles: List<Candle>): Double {
        val widths = candles.map { it.widthPx }.filter { it in 6..64 }.sorted()
        if (widths.size < 5) return scale
        val middle = widths.size / 2
        val median = if (widths.size % 2 == 0) (widths[middle - 1] + widths[middle]) / 2.0 else widths[middle].toDouble()
        val baseline = referenceMedianWidth
        if (baseline == null) {
            referenceMedianWidth = median
            observations = 1
            scale = 1.0
            return scale
        }
        val target = (median / baseline).coerceIn(MIN_SCALE, MAX_SCALE)
        if (kotlin.math.abs(target - scale) >= 0.035) {
            observations++
            val alpha = if (observations < 3) 0.5 else 0.25
            scale += (target - scale) * alpha
        }
        return scale
    }

    @Synchronized fun currentScale(): Double = scale

    @Synchronized
    fun reset() {
        referenceMedianWidth = null
        scale = 1.0
        observations = 0
    }

    companion object {
        private const val MIN_SCALE = 0.6
        private const val MAX_SCALE = 1.8
        fun scaledHeight(referenceHeight: Int, scaleFactor: Double): Int =
            kotlin.math.round(referenceHeight * scaleFactor.coerceIn(MIN_SCALE, MAX_SCALE)).toInt()
    }
}

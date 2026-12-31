package com.iutraderai.analysis

/**
 * Reconhece somente os três tamanhos de corpo definidos para o gráfico em
 * paisagem. A cor define a direção visual do candle; a entrada é contrária.
 */
object CandleSizePatternDetector {
    private val allowedHeights = setOf(51, 69, 97)
    private const val EXPECTED_WIDTH_PX = 19

    data class Match(val heightPx: Int, val widthPx: Int, val color: CandleDirection,
                     val signal: TradeSignal)

    fun detectCurrent(candles: List<Candle>): Match? {
        val current = candles.maxByOrNull { it.centerX } ?: return null
        val height = current.bodyBottomPx - current.bodyTopPx + 1
        if (current.widthPx != EXPECTED_WIDTH_PX || height !in allowedHeights) return null
        val signal = when (current.direction) {
            CandleDirection.ALTA -> TradeSignal.VENDA
            CandleDirection.BAIXA -> TradeSignal.COMPRA
            CandleDirection.NEUTRO -> return null
        }
        return Match(height, current.widthPx, current.direction, signal)
    }
}

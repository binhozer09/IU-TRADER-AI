package com.iutraderai.analysis

/**
 * Reconhece os três tamanhos de corpo somente pela ALTURA.
 * A largura é mantida apenas como informação; não bloqueia o reconhecimento.
 * A cor define a direção visual do candle; a entrada é contrária.
 */
object CandleSizePatternDetector {
    private val allowedHeights = setOf(51, 69, 97)

    data class Match(
        val heightPx: Int,
        val widthPx: Int,
        val color: CandleDirection,
        val signal: TradeSignal
    )

    fun detectCurrent(candles: List<Candle>): Match? {
        val current = candles.maxByOrNull { it.centerX } ?: return null
        val height = current.bodyBottomPx - current.bodyTopPx + 1
        if (height !in allowedHeights) return null
        val signal = when (current.direction) {
            CandleDirection.ALTA -> TradeSignal.VENDA
            CandleDirection.BAIXA -> TradeSignal.COMPRA
            CandleDirection.NEUTRO -> return null
        }
        return Match(height, current.widthPx, current.direction, signal)
    }
}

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
        val signal: TradeSignal,
        val referenceHeightPx: Int = heightPx
    )

    data class Interpretation(
        val signal: TradeSignal,
        val reason: String,
        val confidence: Int
    )

    /**
     * Progressively keeps the still-reachable reference sizes under comparison
     * while the live candle grows. Final authorization is done only after close.
     */
    fun progressTargets(candle: Candle, scaleFactor: Double = 1.0): List<Int> {
        val liveHeight = candle.bodyBottomPx - candle.bodyTopPx + 1
        return allowedHeights.filter { scaledHeight(it, scaleFactor) >= liveHeight }
    }

    fun detectCurrent(candles: List<Candle>, scaleFactor: Double = 1.0): Match? {
        val current = candles.maxByOrNull { it.centerX } ?: return null
        // O padrão usa somente a altura do corpo. Pavios não alteram a medida.
        val height = current.bodyBottomPx - current.bodyTopPx + 1
        val referenceHeight = allowedHeights.firstOrNull {
            scaledHeight(it, scaleFactor) == height
        } ?: return null
        val signal = when (current.direction) {
            CandleDirection.ALTA -> TradeSignal.VENDA
            CandleDirection.BAIXA -> TradeSignal.COMPRA
            CandleDirection.NEUTRO -> return null
        }
        return Match(height, current.widthPx, current.direction, signal, referenceHeight)
    }

    private fun scaledHeight(referenceHeight: Int, scaleFactor: Double): Int =
        kotlin.math.round(referenceHeight * scaleFactor.coerceIn(0.6, 1.8)).toInt()

    fun interpret(match: Match?, trend: Trend, movement: CandleDirection?): Interpretation {
        if (match == null) return Interpretation(TradeSignal.AGUARDAR, "BOT: AGUARDANDO UMA ENTRADA — nenhum padrão reconhecido.", 0)
        val trendDirection = when (trend) {
            Trend.ALTA -> CandleDirection.ALTA
            Trend.BAIXA -> CandleDirection.BAIXA
            Trend.LATERAL, Trend.INSUFICIENTE -> CandleDirection.NEUTRO
        }
        if (trendDirection == CandleDirection.NEUTRO || movement == null || movement == CandleDirection.NEUTRO) {
            return Interpretation(TradeSignal.AGUARDAR, "PADRÃO ${match.heightPx}px detectado, mas aguardando confirmação da tendência e do movimento.", 0)
        }
        if (trendDirection != match.color || movement != match.color) {
            return Interpretation(TradeSignal.AGUARDAR, "PADRÃO ${match.heightPx}px detectado, mas tendência/movimento estão divergentes. Aguardando.", 0)
        }
        val colorLabel = if (match.color == CandleDirection.ALTA) "VERDE" else "VERMELHO"
        val directionLabel = if (match.color == CandleDirection.ALTA) "ALTA / SUBINDO" else "BAIXA / DESCENDO"
        val operation = if (match.signal == TradeSignal.VENDA) "VENDA para DESCER" else "COMPRA para SUBIR"
        return Interpretation(match.signal, "PADRÃO $colorLabel ${match.referenceHeightPx}px (medido ${match.heightPx}px) + tendência e movimento confirmam $directionLabel: $operation.", 95)
    }
}

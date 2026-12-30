package com.iutraderai.analysis

import kotlin.math.abs
import kotlin.math.max

/**
 * Estratégia exclusiva de reversão por impulso:
 * - queda brusca -> COMPRA (espera reação para cima);
 * - alta brusca -> VENDA (espera reação para baixo).
 *
 * Não usa tendência, médias móveis, RSI, MACD ou continuação de tendência.
 * Os valores dos candles são normalizados pela detecção visual.
 */
object SpikeReversalEngine {
    private const val MIN_CANDLES = 12
    private const val BASELINE_COUNT = 10
    private const val MAX_IMPULSE_CANDLES = 3
    private const val MIN_BODY_RATIO = 0.65
    // Critério inspirado no ATR: impulso precisa superar 2x a amplitude
    // média recente. Não é um parâmetro oficial publicado pela IQ Option.

    fun evaluate(candles: List<Candle>): TradeSignalDecision {
        fun wait(reason: String) = TradeSignalDecision(TradeSignal.AGUARDAR, reason, 0)
        if (candles.size < MIN_CANDLES) {
            return wait("aguardando pelo menos $MIN_CANDLES candles para medir um impulso brusco")
        }

        // Mede a volatilidade normal antes do possível impulso, sem deixar
        // que o próprio candle extremo aumente a referência.
        val candidates = (1..MAX_IMPULSE_CANDLES).mapNotNull { count ->
            val baselineEnd = candles.size - count
            val baselineStart = (baselineEnd - BASELINE_COUNT).coerceAtLeast(0)
            if (baselineEnd <= baselineStart) return@mapNotNull null
            val baseline = candles.subList(baselineStart, baselineEnd)
            val averageRange = baseline.map { max(it.high - it.low, 0.000001) }.average()
            val impulse = candles.takeLast(count)
            val start = impulse.first().open
            val end = impulse.last().close
            val displacement = end - start
            val totalRange = impulse.sumOf { max(it.high - it.low, 0.000001) }
            val totalBody = impulse.sumOf { it.close - it.open }
            val bodyRatio = abs(totalBody) / totalRange
            val threshold = averageRange * 2.0
            Triple(count, displacement, if (bodyRatio >= MIN_BODY_RATIO && abs(displacement) >= threshold) {
                abs(displacement) / threshold
            } else 0.0)
        }.filter { it.third > 0.0 }

        val strongest = candidates.maxByOrNull { it.third }
            ?: return wait("sem impulso brusco: aguardando; movimentos normais não geram entrada")

        val count = strongest.first
        val displacement = strongest.second
        val quality = (65 + ((strongest.third - 1.0) * 20.0).toInt()).coerceIn(65, 95)
        return if (displacement < 0.0) {
            TradeSignalDecision(
                TradeSignal.COMPRA,
                "QUEDA BRUSCA: deslocamento >= 2x ATR médio em $count candle(s); reversão para SUBIR",
                quality
            )
        } else {
            TradeSignalDecision(
                TradeSignal.VENDA,
                "SUBIDA BRUSCA: deslocamento >= 2x ATR médio em $count candle(s); reversão para DESCER",
                quality
            )
        }
    }
}

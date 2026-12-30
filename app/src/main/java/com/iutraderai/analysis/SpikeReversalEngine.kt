package com.iutraderai.analysis

import kotlin.math.abs
import kotlin.math.max

/**
 * Estratégia exclusiva de reversão por impulso extremo.
 * Queda até a região inferior -> COMPRA; subida até a região superior -> VENDA.
 * Usa pavios (high/low) e posição do fechamento; não usa indicadores antigos.
 *
 * Os preços são coordenadas normalizadas do gráfico, não cotações reais.
 * O limiar é relativo à amplitude recente (ATR simplificado), não uma regra
 * oficial publicada pela IQ Option.
 */
object SpikeReversalEngine {
    private const val MIN_CANDLES = 12
    private const val BASELINE_COUNT = 10
    private const val MAX_IMPULSE_CANDLES = 3
    private const val IMPULSE_MULTIPLIER = 2.0
    private const val MIN_BODY_RATIO = 0.45
    private const val EXTREME_CLOSE_ZONE = 0.45

    private data class Candidate(
        val count: Int,
        val direction: TradeSignal,
        val strength: Double,
        val closeNearExtreme: Boolean
    )

    fun evaluate(candles: List<Candle>): TradeSignalDecision {
        fun wait(reason: String) = TradeSignalDecision(TradeSignal.AGUARDAR, reason, 0)
        if (candles.size < MIN_CANDLES) {
            return wait("aguardando pelo menos $MIN_CANDLES candles para medir um impulso brusco")
        }

        val candidates = (1..MAX_IMPULSE_CANDLES).mapNotNull { count ->
            val baselineEnd = candles.size - count
            val baselineStart = (baselineEnd - BASELINE_COUNT).coerceAtLeast(0)
            if (baselineEnd <= baselineStart) return@mapNotNull null

            val baseline = candles.subList(baselineStart, baselineEnd)
            val averageRange = baseline.map { max(it.high - it.low, 0.000001) }.average()
            val impulse = candles.takeLast(count)
            val start = impulse.first().open
            val lowest = impulse.minOf { it.low }
            val highest = impulse.maxOf { it.high }
            val downMove = start - lowest
            val upMove = highest - start
            val totalRange = impulse.sumOf { max(it.high - it.low, 0.000001) }
            val totalBody = impulse.sumOf { it.close - it.open }
            val bodyRatio = abs(totalBody) / totalRange
            val threshold = averageRange * IMPULSE_MULTIPLIER
            val last = impulse.last()
            val lastRange = max(last.high - last.low, 0.000001)

            val downAtExtreme = (last.close - last.low) / lastRange <= EXTREME_CLOSE_ZONE
            val upAtExtreme = (last.high - last.close) / lastRange <= EXTREME_CLOSE_ZONE

            val downValid = downMove >= threshold && totalBody < 0.0 &&
                bodyRatio >= MIN_BODY_RATIO && downAtExtreme
            val upValid = upMove >= threshold && totalBody > 0.0 &&
                bodyRatio >= MIN_BODY_RATIO && upAtExtreme

            when {
                downValid && (!upValid || downMove >= upMove) ->
                    Candidate(count, TradeSignal.COMPRA, downMove / threshold, true)
                upValid ->
                    Candidate(count, TradeSignal.VENDA, upMove / threshold, true)
                else -> null
            }
        }

        val strongest = candidates.maxByOrNull { it.strength }
            ?: return wait("sem extremo confirmado: movimento normal ou preço ainda não está na região de fundo/topo")

        val quality = (65 + ((strongest.strength - 1.0) * 20.0).toInt()).coerceIn(65, 95)
        return when (strongest.direction) {
            TradeSignal.COMPRA -> TradeSignalDecision(
                TradeSignal.COMPRA,
                "QUEDA BRUSCA: preço chegou à região inferior do impulso em ${strongest.count} candle(s); procurar reversão para SUBIR",
                quality
            )
            TradeSignal.VENDA -> TradeSignalDecision(
                TradeSignal.VENDA,
                "SUBIDA BRUSCA: preço chegou à região superior do impulso em ${strongest.count} candle(s); procurar reversão para DESCER",
                quality
            )
            TradeSignal.AGUARDAR -> wait("sem extremo confirmado")
        }
    }
}

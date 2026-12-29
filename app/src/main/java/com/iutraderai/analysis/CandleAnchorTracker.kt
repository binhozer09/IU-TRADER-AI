package com.iutraderai.analysis

import kotlin.math.abs
import kotlin.math.max

/**
 * Identidade visual do candle em que a entrada foi marcada.
 * A posição horizontal absoluta não é usada, pois o zoom/rolagem pode movê-la.
 * A assinatura combina direção, corpo, pavios e sequência de candles vizinhos.
 */
data class CandleAnchor(
    val direction: CandleDirection,
    val bodyRatio: Double,
    val upperWickRatio: Double,
    val lowerWickRatio: Double,
    val widthRatio: Double,
    val neighbors: List<CandleDirection>,
    val entryWickFraction: Double
)

object CandleAnchorTracker {
    fun capture(candles: List<Candle>, entryY: Int): CandleAnchor? {
        if (candles.isEmpty()) return null
        val ordered = candles.sortedBy { it.centerX }
        // O candle mais à direita é o candle ativo/mais recente do gráfico.
        val index = ordered.lastIndex
        val candle = ordered[index]
        val range = (candle.wickBottomPx - candle.wickTopPx).coerceAtLeast(1).toDouble()
        val entryFraction = ((entryY - candle.wickTopPx) / range).coerceIn(0.0, 1.0)
        val priceRange = (candle.high - candle.low).coerceAtLeast(0.000001)
        val body = abs(candle.close - candle.open)
        val upper = (candle.high - max(candle.open, candle.close)).coerceAtLeast(0.0)
        val lower = (minOf(candle.open, candle.close) - candle.low).coerceAtLeast(0.0)
        val widths = ordered.map { it.widthPx.toDouble() }.sorted()
        val medianWidth = widths.getOrNull(widths.size / 2)?.coerceAtLeast(1.0) ?: 1.0
        val neighbors = (-2..2).mapNotNull { offset ->
            ordered.getOrNull(index + offset)?.direction
        }
        return CandleAnchor(
            direction = candle.direction,
            bodyRatio = (body / priceRange).coerceIn(0.0, 1.0),
            upperWickRatio = (upper / priceRange).coerceIn(0.0, 1.0),
            lowerWickRatio = (lower / priceRange).coerceIn(0.0, 1.0),
            widthRatio = (candle.widthPx / medianWidth).coerceIn(0.1, 10.0),
            neighbors = neighbors,
            entryWickFraction = entryFraction
        )
    }

    /**
     * Procura a mesma assinatura no novo quadro depois de zoom/escala.
     * Retorna a coordenada Y da entrada dentro do candle reencontrado.
     */
    fun locate(anchor: CandleAnchor, candles: List<Candle>): Int? {
        if (candles.isEmpty()) return null
        val ordered = candles.sortedBy { it.centerX }
        val widths = ordered.map { it.widthPx.toDouble() }.sorted()
        val medianWidth = widths.getOrNull(widths.size / 2)?.coerceAtLeast(1.0) ?: 1.0
        var best: Candle? = null
        var bestIndex = -1
        var bestScore = Double.POSITIVE_INFINITY
        for (index in ordered.indices) {
            val c = ordered[index]
            val range = (c.high - c.low).coerceAtLeast(0.000001)
            val body = abs(c.close - c.open) / range
            val upper = (c.high - max(c.open, c.close)).coerceAtLeast(0.0) / range
            val lower = (minOf(c.open, c.close) - c.low).coerceAtLeast(0.0) / range
            val width = (c.widthPx / medianWidth).coerceIn(0.1, 10.0)
            var score = if (c.direction == anchor.direction) 0.0 else 0.30
            score += abs(body - anchor.bodyRatio) * 0.22
            score += abs(upper - anchor.upperWickRatio) * 0.18
            score += abs(lower - anchor.lowerWickRatio) * 0.18
            score += abs(width - anchor.widthRatio).coerceAtMost(2.0) * 0.08
            val offsets = (-2..2).toList()
            var compared = 0
            var matched = 0
            for ((neighborIndex, offset) in offsets.withIndex()) {
                val expected = anchor.neighbors.getOrNull(neighborIndex) ?: continue
                val actual = ordered.getOrNull(index + offset)?.direction ?: continue
                compared++
                if (expected == actual) matched++
            }
            if (compared > 0) score += (1.0 - matched.toDouble() / compared) * 0.16
            if (score < bestScore) {
                bestScore = score
                best = c
                bestIndex = index
            }
        }
        // Não reposiciona em candle parecido por acaso; espera uma assinatura confiável.
        val matched = best ?: return null
        if (bestScore > 0.34 || bestIndex < 0) return null
        val span = (matched.wickBottomPx - matched.wickTopPx).coerceAtLeast(1)
        return (matched.wickTopPx + span * anchor.entryWickFraction).toInt()
    }
}

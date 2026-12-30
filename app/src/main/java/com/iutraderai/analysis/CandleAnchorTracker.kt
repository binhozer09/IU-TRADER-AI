package com.iutraderai.analysis

import kotlin.math.abs
import kotlin.math.max

/**
 * Âncora visual do candle atravessado pela linha de entrada.
 * Não presume que o último candle seja o candle da entrada: a linha precisa
 * cruzar o pavio do candle escolhido, caso contrário não cria uma âncora falsa.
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
        val index = ordered.indexOfLast {
            entryY >= it.wickTopPx && entryY <= it.wickBottomPx &&
                it.wickBottomPx > it.wickTopPx
        }
        if (index < 0) return null
        return captureAt(ordered, index, entryY)
    }

    /** Captura um candle específico mantendo o contexto dos vizinhos do gráfico. */
    private fun captureAt(ordered: List<Candle>, index: Int, entryY: Int): CandleAnchor? {
        val candle = ordered.getOrNull(index) ?: return null
        if (entryY < candle.wickTopPx || entryY > candle.wickBottomPx ||
            candle.wickBottomPx <= candle.wickTopPx) return null
        val rangePx = (candle.wickBottomPx - candle.wickTopPx).toDouble()
        val entryFraction = ((entryY - candle.wickTopPx) / rangePx).coerceIn(0.0, 1.0)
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

    /** Reencontra a mesma assinatura; rejeita correspondências ambíguas. */
    fun locate(anchor: CandleAnchor, candles: List<Candle>): Int? {
        if (candles.isEmpty()) return null
        val ordered = candles.sortedBy { it.centerX }
        val widths = ordered.map { it.widthPx.toDouble() }.sorted()
        val medianWidth = widths.getOrNull(widths.size / 2)?.coerceAtLeast(1.0) ?: 1.0
        val scores = ordered.mapIndexed { index, c ->
            val range = (c.high - c.low).coerceAtLeast(0.000001)
            val body = abs(c.close - c.open) / range
            val upper = (c.high - max(c.open, c.close)).coerceAtLeast(0.0) / range
            val lower = (minOf(c.open, c.close) - c.low).coerceAtLeast(0.0) / range
            val width = (c.widthPx / medianWidth).coerceIn(0.1, 10.0)
            var score = if (c.direction == anchor.direction) 0.0 else 0.45
            score += abs(body - anchor.bodyRatio) * 0.20
            score += abs(upper - anchor.upperWickRatio) * 0.17
            score += abs(lower - anchor.lowerWickRatio) * 0.17
            score += abs(width - anchor.widthRatio).coerceAtMost(2.0) * 0.08
            var compared = 0
            var matched = 0
            for (offset in -2..2) {
                val expected = anchor.neighbors.getOrNull(offset + 2) ?: continue
                val actual = ordered.getOrNull(index + offset)?.direction ?: continue
                compared++
                if (expected == actual) matched++
            }
            if (compared >= 3) score += (1.0 - matched.toDouble() / compared) * 0.24
            score
        }
        val ranked = scores.withIndex().sortedBy { it.value }
        val best = ranked.firstOrNull() ?: return null
        val second = ranked.getOrNull(1)?.value ?: Double.POSITIVE_INFINITY
        // Exige boa semelhança E diferença clara para o segundo candidato.
        if (best.value > 0.27 || second - best.value < 0.035) return null
        val matched = ordered[best.index]
        val span = (matched.wickBottomPx - matched.wickTopPx).coerceAtLeast(1)
        return (matched.wickTopPx + span * anchor.entryWickFraction).toInt()
    }
    /** Captura as assinaturas de todos os candles atravessados pela linha de entrada. */
    fun captureAll(candles: List<Candle>, entryY: Int): List<CandleAnchor> {
        if (candles.isEmpty()) return emptyList()
        val ordered = candles.sortedBy { it.centerX }
        return ordered.indices.mapNotNull { index -> captureAt(ordered, index, entryY) }
    }

    /** Localiza cada assinatura e usa a mediana para reduzir saltos por uma correspondência isolada. */
    fun locateMedian(anchors: List<CandleAnchor>, candles: List<Candle>): Int? {
        if (anchors.isEmpty() || candles.isEmpty()) return null
        val positions = anchors.mapNotNull { locate(it, candles) }.sorted()
        if (positions.isEmpty()) return null
        val middle = positions.size / 2
        return if (positions.size % 2 == 1) positions[middle]
        else ((positions[middle - 1].toLong() + positions[middle].toLong()) / 2L).toInt()
    }

}

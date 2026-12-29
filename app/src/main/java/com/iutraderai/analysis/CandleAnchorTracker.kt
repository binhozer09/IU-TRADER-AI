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
        // A linha horizontal pode atravessar vários candles. Usamos o mais
        // recente cujo pavio realmente contém o preço de entrada.
        val candle = ordered.lastOrNull {
            entryY >= it.wickTopPx && entryY <= it.wickBottomPx &&
                it.wickBottomPx > it.wickTopPx
        } ?: return null
        val index = ordered.indexOf(candle)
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

    /**
     * Âncoras de vários candles fechados recentes (1.25): a linha fica
     * GRUDADA no nível/candle da compra mesmo se o gráfico mudar de
     * posição, escala ou zoom. Cada âncora guarda onde o Y da compra
     * fica em relação ao pavio daquele candle (fração pode sair de
     * 0..1 para candles que a linha não atravessa). Reencontrando os
     * mesmos candles no quadro atual, cada um implica o Y atual do
     * nível da compra; a mediana é o Y grudado no gráfico.
     * O candle em formação fica fora: ele muda de forma a cada quadro.
     */
    fun captureAll(candles: List<Candle>, entryY: Int, maxAnchors: Int = 10): List<CandleAnchor> {
        if (candles.isEmpty()) return emptyList()
        val ordered = candles.sortedBy { it.centerX }
        val pool = if (ordered.size >= 4) ordered.dropLast(1) else ordered
        val widths = ordered.map { it.widthPx.toDouble() }.sorted()
        val medianWidth = widths.getOrNull(widths.size / 2)?.coerceAtLeast(1.0) ?: 1.0
        return pool.takeLast(maxAnchors).mapNotNull { candle ->
            val span = candle.wickBottomPx - candle.wickTopPx
            if (span < 8) return@mapNotNull null
            // 1.26: só âncoras perto do nível da compra. Extrapolar de
            // candle longe amplifica erro de pavio e deslocava a linha
            // sistematicamente (acima do nível) e fazia oscilar.
            val frac = (entryY - candle.wickTopPx).toDouble() / span.toDouble()
            if (frac < -1.0 || frac > 2.0) return@mapNotNull null
            val index = ordered.indexOf(candle)
            val priceRange = (candle.high - candle.low).coerceAtLeast(0.000001)
            val body = abs(candle.close - candle.open)
            val upper = (candle.high - max(candle.open, candle.close)).coerceAtLeast(0.0)
            val lower = (minOf(candle.open, candle.close) - candle.low).coerceAtLeast(0.0)
            CandleAnchor(
                direction = candle.direction,
                bodyRatio = (body / priceRange).coerceIn(0.0, 1.0),
                upperWickRatio = (upper / priceRange).coerceIn(0.0, 1.0),
                lowerWickRatio = (lower / priceRange).coerceIn(0.0, 1.0),
                widthRatio = (candle.widthPx / medianWidth).coerceIn(0.1, 10.0),
                neighbors = (-2..2).mapNotNull { offset ->
                    ordered.getOrNull(index + offset)?.direction
                },
                // Sem clamp: extrapola o nível da compra a partir
                // deste candle mesmo se a linha não o atravessa.
                entryWickFraction = frac
            )
        }
    }

    /**
     * Y atual do nível da compra pela mediana das âncoras reencontradas.
     * Exige pelo menos 2 âncoras concordando (ou 1 se só havia 1);
     * senão null e quem chama mantém o último Y / usa a fração da região.
     */
    fun locateMedian(anchors: List<CandleAnchor>, candles: List<Candle>): Int? {
        if (anchors.isEmpty() || candles.isEmpty()) return null
        val ys = anchors.mapNotNull { locate(it, candles) }.sorted()
        if (ys.isEmpty()) return null
        if (anchors.size >= 3 && ys.size < 3) return null
        val median = ys[ys.size / 2]
        // 1.26: descarta âncoras discrepantes (candle errado/ruído) e
        // tira a média das que concordam: sem deslocamento sistemático.
        val inliers = ys.filter { kotlin.math.abs(it - median) <= 12 }
        if (inliers.size < 2 && ys.size >= 3) return null
        return inliers.average().toInt()
    }
}

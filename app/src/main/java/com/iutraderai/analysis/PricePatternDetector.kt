package com.iutraderai.analysis

import kotlin.math.abs

enum class PricePattern {
    REJEICAO_TOPO, REJEICAO_FUNDO, REVERSAO_V, PERDA_FORCA, CONSOLIDACAO, NENHUM
}

data class PatternAssessment(
    val pattern: PricePattern,
    /** +1 comprador, -1 vendedor, 0 sem direção confirmada. */
    val direction: Int,
    /** Força estrutural do padrão; não é probabilidade de acerto. */
    val strength: Double,
    val description: String
)

/**
 * Reconhece estruturas simples em candles FECHADOS. Não cria entrada sozinho:
 * padrões de reversão fortes apenas bloqueiam temporariamente uma direção
 * contrária; consolidação/perda de força pedem cautela e não viram sinal.
 */
object PricePatternDetector {
    fun analyze(candles: List<Candle>): PatternAssessment {
        val closed = ClosedCandles.split(CandleDedup.dedupe(candles).first).first
            .filter { it.open.isFinite() && it.close.isFinite() &&
                it.high.isFinite() && it.low.isFinite() && it.high > it.low }
            .takeLast(12)
        if (closed.size < 7) return none("Aguardando candles fechados suficientes para padrões.")

        val ranges = closed.map { it.high - it.low }
        val avgRange = ranges.average().coerceAtLeast(0.0001)
        val prior = closed.dropLast(2)
        val lastTwo = closed.takeLast(2)
        val last = closed.last()
        val previous = closed[closed.lastIndex - 1]
        val priorMove = prior.last().close - prior.first().close
        val push = (priorMove / (avgRange * (prior.size - 1).coerceAtLeast(1)))
        val body = abs(last.close - last.open) / (last.high - last.low).coerceAtLeast(0.0001)
        val upperWick = (last.high - maxOf(last.open, last.close)) /
            (last.high - last.low).coerceAtLeast(0.0001)
        val lowerWick = (minOf(last.open, last.close) - last.low) /
            (last.high - last.low).coerceAtLeast(0.0001)

        // Rejeição exige deslocamento anterior e pavio grande com fechamento
        // afastado da extremidade rejeitada; pavio isolado não basta.
        if (push > 0.45 && upperWick >= 0.48 && last.close < last.open &&
            last.close <= last.low + (last.high - last.low) * 0.55) {
            return PatternAssessment(PricePattern.REJEICAO_TOPO, -1,
                (upperWick * 0.65 + push.coerceIn(0.0, 1.0) * 0.35).coerceIn(0.0, 1.0),
                "Rejeição no topo após avanço: possível pressão vendedora.")
        }
        if (push < -0.45 && lowerWick >= 0.48 && last.close > last.open &&
            last.close >= last.low + (last.high - last.low) * 0.45) {
            return PatternAssessment(PricePattern.REJEICAO_FUNDO, 1,
                (lowerWick * 0.65 + abs(push).coerceIn(0.0, 1.0) * 0.35).coerceIn(0.0, 1.0),
                "Rejeição no fundo após queda: possível pressão compradora.")
        }

        // Reversão em V requer impulso anterior e dois fechamentos consecutivos
        // contrários, com deslocamento agregado relevante.
        val priorThree = closed.dropLast(2).takeLast(3)
        val reversalMove = last.close - priorThree.first().close
        if (priorThree.size == 3) {
            val priorDirection = priorThree.last().close - priorThree.first().open
            val reversalStrength = abs(reversalMove) / (avgRange * 2.0)
            if (priorDirection < -avgRange * 1.6 &&
                lastTwo.all { it.close > it.open } && reversalMove > avgRange * 0.65) {
                return PatternAssessment(PricePattern.REVERSAO_V, 1,
                    reversalStrength.coerceIn(0.0, 1.0),
                    "Reversão em V para cima: queda anterior seguida por dois candles compradores.")
            }
            if (priorDirection > avgRange * 1.6 &&
                lastTwo.all { it.close < it.open } && reversalMove < -avgRange * 0.65) {
                return PatternAssessment(PricePattern.REVERSAO_V, -1,
                    reversalStrength.coerceIn(0.0, 1.0),
                    "Reversão em V para baixo: avanço anterior seguido por dois candles vendedores.")
            }
        }

        val recentBodies = closed.takeLast(4).map {
            abs(it.close - it.open) / (it.high - it.low).coerceAtLeast(0.0001)
        }
        val earlierBodies = closed.dropLast(4).takeLast(4).map {
            abs(it.close - it.open) / (it.high - it.low).coerceAtLeast(0.0001)
        }
        val recentMove = closed.takeLast(4).last().close - closed.takeLast(4).first().open
        val earlierMove = closed.dropLast(4).takeLast(4).let {
            if (it.size < 2) 0.0 else it.last().close - it.first().open
        }
        if (earlierBodies.isNotEmpty() && earlierBodies.average() > 0.55 &&
            recentBodies.average() < earlierBodies.average() * 0.55 &&
            abs(recentMove) < abs(earlierMove) * 0.55) {
            return PatternAssessment(PricePattern.PERDA_FORCA, 0, 0.45,
                "Perda de força: o impulso recente está enfraquecendo; aguardar confirmação.")
        }

        val recent = closed.takeLast(6)
        val width = recent.maxOf { it.high } - recent.minOf { it.low }
        if (width <= avgRange * 3.2 && recentBodies.average() < 0.42) {
            return PatternAssessment(PricePattern.CONSOLIDACAO, 0, 0.40,
                "Consolidação: preço comprimido e sem direção confirmada.")
        }
        return none("Nenhum padrão de reversão/continuação suficientemente definido.")
    }

    private fun none(description: String) =
        PatternAssessment(PricePattern.NENHUM, 0, 0.0, description)
}

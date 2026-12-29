package com.iutraderai.analysis

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Dez leituras descritivas SÓ PARA EXIBIÇÃO (1.33), resumidas numa
 * linha curta mínima na janelinha. NÃO alimenta tendência geral,
 * movimento atual nem o bot: o que vai pro bot continua igual.
 * Isto aqui é só texto pra ele ver.
 *
 * 1 peso nos recentes, 2 candle em formação, 3 topos/fundos,
 * 4 força do corpo, 5 rejeição por pavio, 6 suporte/resistência,
 * 7 sequência, 8 divergência RSI, 9 posição na faixa, 10 aceleração.
 */
object TenReadingsDisplay {

    fun describe(candles: List<Candle>): String {
        if (candles.size < 6) return "Leituras: aguardando candles"
        val ordered = candles.sortedBy { it.centerX }
        val forming = ordered.last()
        val closed = ordered.dropLast(1).takeLast(30)

        val recent = arrow(weightedRecentScore(closed))
        val formingArrow = when (forming.direction) {
            CandleDirection.ALTA -> "↑"
            CandleDirection.BAIXA -> "↓"
            CandleDirection.NEUTRO -> "→"
        }
        val structure = arrow(structureScore(closed))
        val body = bodyStrength(closed)
        val wick = wickRejection(closed.lastOrNull())
        val level = levelProximity(closed)
        val streak = streakLabel(closed)
        val rsi = rsiDivergence(closed)
        val range = rangePositionPct(closed)
        val accel = arrow(acceleration(closed))

        return "Leituras: rec$recent form$formingArrow T/F$structure " +
            "corpo $body pavio $wick $level seq $streak RSI $rsi " +
            "faixa $range% acel$accel"
    }

    private fun arrow(score: Double): String = when {
        score > 0.08 -> "↑"
        score < -0.08 -> "↓"
        else -> "→"
    }

    /** 1) Fechados com peso maior pros recentes (decaimento 0.85/candle). */
    private fun weightedRecentScore(closed: List<Candle>): Double {
        var weighted = 0.0
        var weightSum = 0.0
        closed.forEachIndexed { i, c ->
            val recency = 0.85.pow((closed.size - 1 - i).toDouble())
            val body = abs(c.close - c.open).coerceAtLeast(0.0001)
            val sign = when (c.direction) {
                CandleDirection.ALTA -> 1.0
                CandleDirection.BAIXA -> -1.0
                CandleDirection.NEUTRO -> 0.0
            }
            weighted += sign * recency * body
            weightSum += recency * body
        }
        return if (weightSum > 0) (weighted / weightSum).coerceIn(-1.0, 1.0) else 0.0
    }

    /** 3) Topos e fundos da segunda metade vs primeira. */
    private fun structureScore(closed: List<Candle>): Double {
        if (closed.size < 6) return 0.0
        val half = closed.size / 2
        val first = closed.take(half)
        val second = closed.drop(half)
        val scale = closed.map { (it.high - it.low).coerceAtLeast(0.0001) }.average()
        val highShift = (second.maxOf { it.high } - first.maxOf { it.high }) / (scale * 5.0)
        val lowShift = (second.minOf { it.low } - first.minOf { it.low }) / (scale * 5.0)
        return ((highShift + lowShift) / 2.0).coerceIn(-1.0, 1.0)
    }

    /** 4) Corpo médio vs pavio total nos últimos 5 fechados. */
    private fun bodyStrength(closed: List<Candle>): String {
        val recent = closed.takeLast(5)
        if (recent.isEmpty()) return "—"
        val ratio = recent.map {
            val range = (it.high - it.low).coerceAtLeast(0.0001)
            abs(it.close - it.open) / range
        }.average()
        return when {
            ratio >= 0.65 -> "forte"
            ratio >= 0.40 -> "médio"
            else -> "fraco"
        }
    }

    /** 5) Pavio longo de rejeição no último fechado, contra a direção dele. */
    private fun wickRejection(last: Candle?): String {
        if (last == null) return "—"
        val range = (last.high - last.low).coerceAtLeast(0.0001)
        val upper = last.high - maxOf(last.open, last.close)
        val lower = minOf(last.open, last.close) - last.low
        return when {
            upper / range >= 0.45 -> "topo"
            lower / range >= 0.45 -> "fundo"
            else -> "—"
        }
    }

    /** 6) Perto do suporte, perto da resistência ou no meio. */
    private fun levelProximity(closed: List<Candle>): String {
        val support = Indicators.support(closed) ?: return "nível —"
        val resistance = Indicators.resistance(closed) ?: return "nível —"
        val range = (resistance - support).coerceAtLeast(0.0001)
        val close = closed.last().close
        return when {
            (resistance - close) / range <= 0.12 -> "perto resist."
            (close - support) / range <= 0.12 -> "perto suporte"
            else -> "meio dos níveis"
        }
    }

    /** 7) Sequência atual de fechados na mesma direção. */
    private fun streakLabel(closed: List<Candle>): String {
        val lastDir = closed.lastOrNull()?.direction ?: return "—"
        if (lastDir == CandleDirection.NEUTRO) return "0"
        var count = 0
        for (c in closed.asReversed()) {
            if (c.direction == lastDir) count++ else break
        }
        val arrow = if (lastDir == CandleDirection.ALTA) "↑" else "↓"
        return "$count$arrow"
    }

    /** 8) Divergência descritiva preço x RSI entre as duas metades. */
    private fun rsiDivergence(closed: List<Candle>): String {
        if (closed.size < 16) return "—"
        val closes = closed.map { it.close }
        val half = closed.size / 2
        val rsiFirst = Indicators.rsi(closes.subList(0, half), 7) ?: return "—"
        val rsiLast = Indicators.rsi(closes, 7) ?: return "—"
        val first = closed.take(half)
        val second = closed.drop(half)
        val priceHigherHigh = second.maxOf { it.high } > first.maxOf { it.high }
        val priceLowerLow = second.minOf { it.low } < first.minOf { it.low }
        return when {
            priceHigherHigh && rsiLast < rsiFirst - 3.0 -> "diverg. topo"
            priceLowerLow && rsiLast > rsiFirst + 3.0 -> "diverg. fundo"
            else -> "sem diverg."
        }
    }

    /** 9) Posição do último fechamento na faixa recente, em %. */
    private fun rangePositionPct(closed: List<Candle>): Int {
        val hi = closed.maxOf { it.high }
        val lo = closed.minOf { it.low }
        val range = (hi - lo).coerceAtLeast(0.0001)
        return (((closed.last().close - lo) / range) * 100.0)
            .roundToInt().coerceIn(0, 100)
    }

    /** 10) Inclinação dos últimos 5 fechamentos vs os 5 anteriores. */
    private fun acceleration(closed: List<Candle>): Double {
        if (closed.size < 10) return 0.0
        val closes = closed.map { it.close }
        val recentSlope = closes.takeLast(5).last() - closes.takeLast(5).first()
        val prior = closes.dropLast(5).takeLast(5)
        val priorSlope = prior.last() - prior.first()
        val scale = closed.map { (it.high - it.low).coerceAtLeast(0.0001) }.average()
        return ((recentSlope - priorSlope) / (scale * 5.0)).coerceIn(-1.0, 1.0)
    }
}

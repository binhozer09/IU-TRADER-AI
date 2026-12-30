package com.iutraderai.analysis

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Dez leituras calculadas para a janelinha e convertidas em sinais
 * numéricos que também alimentam o preditor do bot.
 *
 * 1 peso nos recentes, 2 candle em formação, 3 topos/fundos,
 * 4 força do corpo, 5 rejeição por pavio, 6 suporte/resistência,
 * 7 sequência, 8 divergência RSI, 9 posição na faixa, 10 aceleração.
 */
data class TenReadingSignals(
    val score: Double, val recent: Double, val forming: Double, val structure: Double,
    val body: Double, val wick: Double, val level: Double, val streak: Double,
    val rsiDivergence: Double, val rangePosition: Double, val acceleration: Double
)

object TenReadingsDisplay {

    /** Converte as dez leituras visuais em sinais numéricos para o preditor. */
    fun analyze(candles: List<Candle>): TenReadingSignals? {
        if (candles.size < 6) return null
        val ordered = candles.sortedBy { it.centerX }
        // Usa a mesma separação do analisador principal e do preditor:
        // candles fechados formam o histórico; o último é acompanhado à parte.
        val (closedFrame, formingInfo) = ClosedCandles.split(ordered)
        val formingCandle = ordered.lastOrNull().takeIf { formingInfo != null }
        val closed = closedFrame.takeLast(30)
        val recent = weightedRecentScore(closed)
        val forming = formingCandle?.let { live ->
            when (live.direction) {
                CandleDirection.ALTA -> ((live.close - live.open) /
                    (live.high - live.low).coerceAtLeast(0.0001)).coerceIn(0.0, 1.0)
                CandleDirection.BAIXA -> ((live.close - live.open) /
                    (live.high - live.low).coerceAtLeast(0.0001)).coerceIn(-1.0, 0.0)
                CandleDirection.NEUTRO -> 0.0
            }
        } ?: 0.0
        val structure = structureScore(closed)
        val body = closed.takeLast(5).map {
            ((it.close - it.open) / (it.high - it.low).coerceAtLeast(0.0001)).coerceIn(-1.0, 1.0)
        }.average().takeIf { it.isFinite() }?.coerceIn(-1.0, 1.0) ?: 0.0
        val last = closed.lastOrNull()
        val wick = if (last == null) 0.0 else {
            val range = (last.high - last.low).coerceAtLeast(0.0001)
            val upper = (last.high - maxOf(last.open, last.close)) / range
            val lower = (minOf(last.open, last.close) - last.low) / range
            when { upper >= 0.45 -> -upper.coerceIn(0.0, 1.0)
                lower >= 0.45 -> lower.coerceIn(0.0, 1.0); else -> 0.0 }
        }
        val support = Indicators.support(closed)
        val resistance = Indicators.resistance(closed)
        val level = if (support != null && resistance != null && resistance > support) {
            val pos = ((closed.last().close - support) / (resistance - support)).coerceIn(0.0, 1.0)
            when { pos <= 0.12 -> 0.45; pos >= 0.88 -> -0.45; else -> 0.0 }
        } else 0.0
        val lastDir = closed.lastOrNull()?.direction
        var streakCount = 0
        if (lastDir != null && lastDir != CandleDirection.NEUTRO) {
            for (c in closed.asReversed()) { if (c.direction == lastDir) streakCount++ else break }
        }
        val streak = (streakCount / 5.0).coerceAtMost(1.0) *
            when (lastDir) { CandleDirection.ALTA -> 1.0; CandleDirection.BAIXA -> -1.0; else -> 0.0 }
        val rsiSignal = when (rsiDivergence(closed)) { "divT" -> -0.65; "divF" -> 0.65; else -> 0.0 }
        val rangePosition = ((rangePositionPct(closed) - 50) / 50.0).coerceIn(-1.0, 1.0)
        val accel = acceleration(closed)
        val score = (recent * 0.18 + forming * 0.08 + structure * 0.16 +
            body * 0.14 + wick * 0.10 + level * 0.08 + streak * 0.06 +
            rsiSignal * 0.06 + rangePosition * 0.04 + accel * 0.10).coerceIn(-1.0, 1.0)
        return TenReadingSignals(score, recent, forming, structure, body, wick,
            level, streak, rsiSignal, rangePosition, accel)
    }

    fun describe(candles: List<Candle>): String {
        if (candles.size < 6) return "Leituras: aguardando"
        val ordered = candles.sortedBy { it.centerX }
        val (closedFrame, formingInfo) = ClosedCandles.split(ordered)
        val forming = ordered.lastOrNull().takeIf { formingInfo != null }
        val closed = closedFrame.takeLast(30)

        val recent = arrow(weightedRecentScore(closed))
        val formingArrow = when (forming?.direction ?: CandleDirection.NEUTRO) {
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
            "corpo $body pav$wick $level seq$streak RSI$rsi " +
            "faixa$range% acel$accel"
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
        val support = Indicators.support(closed) ?: return "nível—"
        val resistance = Indicators.resistance(closed) ?: return "nível—"
        val range = (resistance - support).coerceAtLeast(0.0001)
        val close = closed.last().close
        return when {
            (resistance - close) / range <= 0.12 -> "resist."
            (close - support) / range <= 0.12 -> "suporte"
            else -> "meio"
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
            priceHigherHigh && rsiLast < rsiFirst - 3.0 -> "divT"
            priceLowerLow && rsiLast > rsiFirst + 3.0 -> "divF"
            else -> "—"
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

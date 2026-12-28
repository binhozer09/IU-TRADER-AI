package com.iutraderai.analysis

import kotlin.math.abs
import kotlin.math.sqrt

object Indicators {

    fun sma(values: List<Double>, period: Int): Double? {
        if (period <= 0 || values.size < period) return null
        return values.takeLast(period).average()
    }

    fun emaSeries(values: List<Double>, period: Int): List<Double> {
        if (values.isEmpty() || period <= 0) return emptyList()
        val k = 2.0 / (period + 1)
        val out = ArrayList<Double>(values.size)
        var prev = values.first()
        out += prev
        for (i in 1 until values.size) {
            prev = values[i] * k + prev * (1 - k)
            out += prev
        }
        return out
    }

    fun ema(values: List<Double>, period: Int): Double? =
        if (values.size < period) null else emaSeries(values, period).lastOrNull()

    /** RSI de Wilder. Null se dados insuficientes. */
    fun rsi(closes: List<Double>, period: Int = 14): Double? {
        if (closes.size < period + 1) return null
        var gain = 0.0; var loss = 0.0
        for (i in 1..period) {
            val d = closes[i] - closes[i - 1]
            if (d > 0) gain += d else loss -= d
        }
        gain /= period; loss /= period
        for (i in period + 1 until closes.size) {
            val d = closes[i] - closes[i - 1]
            gain = (gain * (period - 1) + maxOf(d, 0.0)) / period
            loss = (loss * (period - 1) + maxOf(-d, 0.0)) / period
        }
        if (loss == 0.0) return if (gain == 0.0) 50.0 else 100.0
        val rs = gain / loss
        return 100.0 - 100.0 / (1.0 + rs)
    }

    data class Macd(val macd: Double, val signal: Double, val histogram: Double)

    fun macd(closes: List<Double>, fast: Int = 12, slow: Int = 26, signalPeriod: Int = 9): Macd? {
        if (closes.size < slow + signalPeriod) return null
        val ef = emaSeries(closes, fast)
        val es = emaSeries(closes, slow)
        val line = closes.indices.map { ef[it] - es[it] }
        val sig = emaSeries(line, signalPeriod).last()
        val m = line.last()
        return Macd(m, sig, m - sig)
    }

    fun support(candles: List<Candle>): Double? =
        candles.takeLast(30).minOfOrNull { it.low }

    fun resistance(candles: List<Candle>): Double? =
        candles.takeLast(30).maxOfOrNull { it.high }

    /** Níveis de retração de Fibonacci entre mínima e máxima recentes. */
    fun fibonacci(candles: List<Candle>): List<Double> {
        if (candles.size < 5) return emptyList()
        val hi = resistance(candles) ?: return emptyList()
        val lo = support(candles) ?: return emptyList()
        val range = hi - lo
        return listOf(0.0, 0.236, 0.382, 0.5, 0.618, 0.786, 1.0).map { hi - range * it }
    }

    /** Rompimento descritivo do último fechamento vs. faixa anterior. */
    fun breakout(candles: List<Candle>): String? {
        if (candles.size < 11) return null
        val prior = candles.dropLast(1).takeLast(20)
        val hi = prior.maxOf { it.high }
        val lo = prior.minOf { it.low }
        val last = candles.last().close
        return when {
            last > hi -> "fechamento acima da máxima anterior (rompimento para cima da faixa)"
            last < lo -> "fechamento abaixo da mínima anterior (rompimento para baixo da faixa)"
            else -> null
        }
    }

    /** Consolidação: faixa estreita e volatilidade baixa nos últimos candles. */
    fun isConsolidation(candles: List<Candle>): Boolean {
        if (candles.size < 10) return false
        val recent = candles.takeLast(10)
        val range = recent.maxOf { it.high } - recent.minOf { it.low }
        val avgBody = recent.map { abs(it.close - it.open) }.average()
        return range < 0.12 && avgBody < 0.03
    }

    fun volatility(closes: List<Double>): Double? {
        if (closes.size < 5) return null
        val diffs = closes.zipWithNext { a, b -> b - a }
        val mean = diffs.average()
        return sqrt(diffs.map { (it - mean) * (it - mean) }.average())
    }
}

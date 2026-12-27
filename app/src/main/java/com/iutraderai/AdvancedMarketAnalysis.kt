package com.iutraderai

import android.content.Context
import kotlin.math.abs
import kotlin.math.max

/**
 * Camada complementar calculada sobre candles VISUAIS estimados.
 * Não substitui OHLC oficial e não promete rentabilidade.
 */
object AdvancedMarketAnalysis {
    data class Levels(val support: Double, val resistance: Double, val supportTouches: Int, val resistanceTouches: Int)
    data class Fib(val direction: String, val r382: Double, val r500: Double, val r618: Double)
    data class Breakout(val direction: String, val confirmed: Boolean, val level: Double, val description: String)
    data class Backtest(val trades: Int, val wins: Int, val losses: Int, val rate: Double, val expiry: Int)

    fun levels(candles: List<TechnicalAnalysisEngine.Candle>): Levels? {
        if (candles.size < 12) return null
        val w = candles.takeLast(80)
        val pivotsLow = mutableListOf<Double>()
        val pivotsHigh = mutableListOf<Double>()
        for (i in 2 until w.size - 2) {
            val c = w[i]
            if ((i-2..i+2).all { it == i || c.low <= w[it].low }) pivotsLow.add(c.low)
            if ((i-2..i+2).all { it == i || c.high >= w[it].high }) pivotsHigh.add(c.high)
        }
        val price = w.last().close
        val span = (w.maxOf { it.high } - w.minOf { it.low }).coerceAtLeast(1e-9)
        val tolerance = span * .012
        fun cluster(values: List<Double>, fallback: Double, below: Boolean): Pair<Double,Int> {
            val eligible = values.filter { if (below) it <= price else it >= price }
            if (eligible.isEmpty()) return fallback to 0
            val groups = eligible.groupBy { kotlin.math.round(it / tolerance).toLong() }
            val best = groups.values.maxByOrNull { it.size } ?: eligible
            return best.average() to best.size
        }
        val s = cluster(pivotsLow, w.minOf { it.low }, true)
        val r = cluster(pivotsHigh, w.maxOf { it.high }, false)
        return Levels(s.first, r.first, s.second, r.second)
    }

    fun fibonacci(candles: List<TechnicalAnalysisEngine.Candle>): Fib? {
        if (candles.size < 10) return null
        val w = candles.takeLast(80)
        val high = w.maxOf { it.high }; val low = w.minOf { it.low }
        val range = (high-low).coerceAtLeast(1e-9)
        val up = w.last().close >= w.first().open
        return if (up) Fib("Alta", high-range*.382, high-range*.5, high-range*.618)
        else Fib("Baixa", low+range*.382, low+range*.5, low+range*.618)
    }

    fun breakout(candles: List<TechnicalAnalysisEngine.Candle>): Breakout {
        if (candles.size < 32) return Breakout("Nenhum", false, 0.0, "Rompimento: histórico insuficiente")
        val prior = candles.takeLast(31).dropLast(1)
        val last = candles.last()
        val range = (last.high-last.low).coerceAtLeast(1e-9)
        val bodyRatio = last.body/range
        val hi = prior.maxOf { it.high }; val lo = prior.minOf { it.low }
        return when {
            last.close > hi -> Breakout("CALL", last.bullish && bodyRatio >= .55, hi,
                if (last.bullish && bodyRatio >= .55) "Rompimento de alta com corpo forte" else "Possível falso rompimento de alta")
            last.close < lo -> Breakout("PUT", !last.bullish && bodyRatio >= .55, lo,
                if (!last.bullish && bodyRatio >= .55) "Rompimento de baixa com corpo forte" else "Possível falso rompimento de baixa")
            else -> Breakout("Nenhum", false, 0.0, "Sem rompimento confirmado")
        }
    }

    fun backtest(candles: List<TechnicalAnalysisEngine.Candle>, expiry: Int = 1): Backtest {
        val horizon = expiry.coerceIn(1, 10)
        if (candles.size < TechnicalAnalysisEngine.MIN_CANDLES + horizon)
            return Backtest(0,0,0,0.0,horizon)
        var wins=0; var losses=0
        for (i in TechnicalAnalysisEngine.MIN_CANDLES-1 until candles.size-horizon) {
            val result=TechnicalAnalysisEngine.analyze(candles.subList(0,i+1))
            val entry=candles[i].close
            val exit=candles[i+horizon].close
            if (result.signal.startsWith("CALL")) { if(exit>entry) wins++ else losses++ }
            if (result.signal.startsWith("PUT")) { if(exit<entry) wins++ else losses++ }
        }
        val n=wins+losses
        return Backtest(n,wins,losses,if(n==0) 0.0 else wins*100.0/n,horizon)
    }

    fun trainAndPredict(context: Context, signal: String, rsi: Double, trend: String): Double? =
        MarketResearchEngine.adaptiveProbability(context, signal, rsi, trend)}
